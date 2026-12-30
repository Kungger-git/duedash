use std::collections::{BTreeMap, HashSet};

use rusqlite::{Connection, TransactionBehavior};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use crate::date::CivilDate;
use crate::error::{CoreError, CoreResult};
use crate::import::ensure_unique_ids;
use crate::model::{AmountMode, Item, ItemType, validate_anchor, validate_installments};
use crate::money::MAX_AMOUNT_CENTS;
use crate::store::{
    all_payment_records, db_err, insert_command, insert_item, insert_payment, load_all_items,
    set_preference,
};
use crate::transition::{PaymentKind, PaymentRecord};
use crate::view::HomeView;

pub const BACKUP_FORMAT: &str = "duedash-backup";
pub const BACKUP_VERSION: i64 = 1;

/// Counts shown in the restore confirmation sheet before replacing local data.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct BackupSummary {
    pub items_count: i64,
    pub payments_count: i64,
    pub completed_count: i64,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct BackupPayment {
    id: String,
    item_id: String,
    amount_cents: i64,
    paid_on: CivilDate,
    settled_due_date: CivilDate,
    kind: PaymentKind,
    before: Item,
    command_id: String,
    undone: bool,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct BackupPayload {
    items: Vec<Item>,
    /// Ascending payment order (oldest first). Restore inserts them in this order so
    /// `seq` and "latest payment" semantics are preserved exactly.
    payments: Vec<BackupPayment>,
    /// App-level preferences only. Theme and biometric lock are device-local DataStore
    /// settings and are intentionally not part of a backup.
    preferences: BTreeMap<String, String>,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct BackupEnvelope {
    format: String,
    version: i64,
    checksum: String,
    payload: BackupPayload,
}

fn sha256_hex(text: &str) -> String {
    let digest = Sha256::digest(text.as_bytes());
    let mut out = String::with_capacity(digest.len() * 2);
    for byte in digest {
        use std::fmt::Write as _;
        let _ = write!(out, "{byte:02x}");
    }
    out
}

fn payload_checksum(payload: &BackupPayload) -> CoreResult<String> {
    let canonical = serde_json::to_string(payload)
        .map_err(|error| CoreError::restore(format!("Could not encode the backup: {error}")))?;
    Ok(sha256_hex(&canonical))
}

fn validate_backup_item(item: &Item, label: &str) -> CoreResult<()> {
    if item.id.is_empty() || item.id.len() > 128 {
        return Err(CoreError::restore(format!(
            "The backup contains an item with an invalid ID ({label})."
        )));
    }
    let trimmed = item.name.trim();
    if trimmed.is_empty()
        || trimmed != item.name
        || trimmed.chars().count() > 200
        || crate::mask::mask_sensitive_digits(trimmed) != item.name
    {
        return Err(CoreError::restore(format!(
            "The backup contains an item with an invalid name ({label})."
        )));
    }
    if item.deleted {
        return Err(CoreError::restore(
            "The backup contains a deleted item and cannot be restored.",
        ));
    }
    if item.deleted_at.is_some() {
        return Err(CoreError::restore(format!(
            "The backup contains an item with a deletion timestamp ({label})."
        )));
    }
    item.due_date.validate().map_err(|_| {
        CoreError::restore(format!(
            "The backup contains an item with an invalid due date ({label})."
        ))
    })?;
    validate_anchor(item.anchor_day, item.repeat_rule).map_err(|_| {
        CoreError::restore(format!(
            "The backup contains an item with an invalid repeat anchor ({label})."
        ))
    })?;
    if !(0..=MAX_AMOUNT_CENTS).contains(&item.amount_cents)
        || !(0..=MAX_AMOUNT_CENTS).contains(&item.full_amount_cents)
        || item.full_amount_cents < item.amount_cents
    {
        return Err(CoreError::restore(format!(
            "The backup contains an item with an invalid amount ({label})."
        )));
    }
    match (item.installments_paid, item.installments_total) {
        (None, None) => {}
        (Some(paid), Some(total)) => validate_installments(paid, total).map_err(|_| {
            CoreError::restore(format!(
                "The backup contains an item with invalid installments ({label})."
            ))
        })?,
        _ => {
            return Err(CoreError::restore(format!(
                "The backup contains an item with incomplete installment fields ({label})."
            )));
        }
    }
    if item.amount_is_estimate && item.amount_mode != AmountMode::Estimate {
        return Err(CoreError::restore(format!(
            "The backup contains an item with an inconsistent estimate flag ({label})."
        )));
    }
    if item.revision < 1 {
        return Err(CoreError::restore(format!(
            "The backup contains an item with an invalid revision ({label})."
        )));
    }
    Ok(())
}

fn validate_payload(payload: &BackupPayload) -> CoreResult<()> {
    ensure_unique_ids(payload.items.iter().map(|item| item.id.as_str()), "item")?;
    for (index, item) in payload.items.iter().enumerate() {
        validate_backup_item(item, &format!("item {index}"))?;
    }

    let item_ids: HashSet<&str> = payload.items.iter().map(|item| item.id.as_str()).collect();
    ensure_unique_ids(
        payload.payments.iter().map(|payment| payment.id.as_str()),
        "payment",
    )?;
    ensure_unique_ids(
        payload
            .payments
            .iter()
            .map(|payment| payment.command_id.as_str()),
        "command",
    )?;
    for (index, payment) in payload.payments.iter().enumerate() {
        let label = format!("payment {index}");
        if payment.id.is_empty() || payment.id.len() > 128 {
            return Err(CoreError::restore(format!(
                "The backup contains a payment with an invalid ID ({label})."
            )));
        }
        if payment.command_id.is_empty() || payment.command_id.len() > 128 {
            return Err(CoreError::restore(format!(
                "The backup contains a payment with an invalid command ID ({label})."
            )));
        }
        if !item_ids.contains(payment.item_id.as_str()) {
            return Err(CoreError::restore(format!(
                "The backup contains a payment for an item that is not in the backup ({label})."
            )));
        }
        if !(1..=MAX_AMOUNT_CENTS).contains(&payment.amount_cents) {
            return Err(CoreError::restore(format!(
                "The backup contains a payment with an invalid amount ({label})."
            )));
        }
        payment.paid_on.validate().map_err(|_| {
            CoreError::restore(format!(
                "The backup contains a payment with an invalid paid date ({label})."
            ))
        })?;
        payment.settled_due_date.validate().map_err(|_| {
            CoreError::restore(format!(
                "The backup contains a payment with an invalid due date ({label})."
            ))
        })?;
        validate_backup_item(&payment.before, &format!("{label} snapshot"))?;
        if payment.before.id != payment.item_id {
            return Err(CoreError::restore(format!(
                "The backup contains a payment snapshot for a different item ({label})."
            )));
        }
    }

    for (key, value) in &payload.preferences {
        if key.is_empty() || key.len() > 128 || value.len() > 1024 {
            return Err(CoreError::restore(
                "The backup contains an invalid preference.",
            ));
        }
        if key == "last_used_type" {
            ItemType::from_db(value).map_err(|_| {
                CoreError::restore("The backup contains an invalid last-used type preference.")
            })?;
        }
    }
    Ok(())
}

fn decode_backup(backup: &str) -> CoreResult<BackupPayload> {
    let envelope: BackupEnvelope = serde_json::from_str(backup)
        .map_err(|_| CoreError::restore("This file is not a valid DueDash backup."))?;
    if envelope.format != BACKUP_FORMAT {
        return Err(CoreError::restore(
            "This file was not created by DueDash backup.",
        ));
    }
    if envelope.version != BACKUP_VERSION {
        return Err(CoreError::restore(format!(
            "Backup version {} is not supported by this version of DueDash.",
            envelope.version
        )));
    }
    let checksum = payload_checksum(&envelope.payload)?;
    if checksum != envelope.checksum {
        return Err(CoreError::restore(
            "The backup failed its integrity check. The file may be damaged or edited.",
        ));
    }
    validate_payload(&envelope.payload)?;
    Ok(envelope.payload)
}

fn summarize(payload: &BackupPayload) -> BackupSummary {
    BackupSummary {
        items_count: payload.items.len() as i64,
        payments_count: payload.payments.len() as i64,
        completed_count: payload.items.iter().filter(|item| item.archived).count() as i64,
    }
}

/// Validates a backup without changing the database. The UI shows these counts in the
/// restore confirmation dialog (restore is not covered by Undo).
pub fn inspect_backup(backup: &str) -> CoreResult<BackupSummary> {
    let payload = decode_backup(backup)?;
    Ok(summarize(&payload))
}

/// UniFFI entry point for the restore confirmation sheet.
#[uniffi::export]
pub fn preview_backup_restore(backup: String) -> CoreResult<BackupSummary> {
    inspect_backup(&backup)
}

/// Produces a pretty-printed, checksummed JSON backup of all live items, their payment
/// history and app preferences.
pub fn export_backup(conn: &Connection) -> CoreResult<String> {
    let items: Vec<Item> = load_all_items(conn)?
        .into_iter()
        .filter(|item| !item.deleted)
        .collect();
    let live_ids: HashSet<String> = items.iter().map(|item| item.id.clone()).collect();

    let mut records: Vec<PaymentRecord> = all_payment_records(conn)?
        .into_iter()
        .filter(|payment| live_ids.contains(&payment.item_id))
        .collect();
    // `all_payment_records` returns newest first; backups store oldest first so restore
    // preserves the exact "latest payment" ordering.
    records.sort_by_key(|payment| payment.seq);
    let payments: Vec<BackupPayment> = records
        .into_iter()
        .map(|payment| BackupPayment {
            id: payment.id,
            item_id: payment.item_id,
            amount_cents: payment.amount_cents,
            paid_on: payment.paid_on,
            settled_due_date: payment.settled_due_date,
            kind: payment.kind,
            before: payment.before,
            command_id: payment.command_id,
            undone: payment.undone,
        })
        .collect();

    let mut preferences = BTreeMap::new();
    {
        let mut stmt = conn
            .prepare("SELECT key, value FROM preferences ORDER BY key")
            .map_err(db_err)?;
        let rows = stmt
            .query_map([], |row| {
                Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
            })
            .map_err(db_err)?;
        for row in rows {
            let (key, value) = row.map_err(db_err)?;
            preferences.insert(key, value);
        }
    }

    let payload = BackupPayload {
        items,
        payments,
        preferences,
    };
    validate_payload(&payload)
        .map_err(|error| CoreError::storage(format!("Could not create backup: {error}")))?;
    let checksum = payload_checksum(&payload)?;
    let envelope = BackupEnvelope {
        format: BACKUP_FORMAT.to_string(),
        version: BACKUP_VERSION,
        checksum,
        payload,
    };
    serde_json::to_string_pretty(&envelope)
        .map_err(|error| CoreError::storage(format!("Could not encode backup: {error}")))
}

/// Replaces all local data with the backup in one immediate transaction. The backup is
/// fully validated first; any failure leaves the existing database untouched.
pub fn restore_backup(conn: &mut Connection, backup: &str) -> CoreResult<BackupSummary> {
    let payload = decode_backup(backup)?;
    let tx = conn
        .transaction_with_behavior(TransactionBehavior::Immediate)
        .map_err(db_err)?;

    tx.execute("DELETE FROM payments", []).map_err(db_err)?;
    tx.execute("DELETE FROM commands", []).map_err(db_err)?;
    tx.execute("DELETE FROM items", []).map_err(db_err)?;
    tx.execute("DELETE FROM preferences", []).map_err(db_err)?;
    // Ordering only needs to be increasing; resetting keeps restored sequence numbers
    // tidy and deterministic.
    let _ = tx.execute("DELETE FROM sqlite_sequence WHERE name = 'payments'", []);

    for item in &payload.items {
        insert_item(&tx, item)?;
    }
    for payment in &payload.payments {
        let record = PaymentRecord {
            seq: 0,
            id: payment.id.clone(),
            item_id: payment.item_id.clone(),
            amount_cents: payment.amount_cents,
            paid_on: payment.paid_on,
            settled_due_date: payment.settled_due_date,
            kind: payment.kind,
            before: payment.before.clone(),
            command_id: payment.command_id.clone(),
            undone: payment.undone,
        };
        insert_payment(&tx, &record)?;
        // Block a stale background action from re-applying a payment that is already in
        // the restored history. Any reuse of the command ID is rejected as a conflict.
        insert_command(
            &tx,
            &payment.command_id,
            "mark_paid",
            "restored",
            Some(&payment.item_id),
            Some(&payment.id),
        )?;
    }
    for (key, value) in &payload.preferences {
        set_preference(&tx, key, value)?;
    }
    tx.commit().map_err(db_err)?;
    Ok(summarize(&payload))
}

/// Session helper returning the refreshed view after a restore.
pub fn restore_and_build_view(
    conn: &mut Connection,
    backup: &str,
    query: &crate::view::HomeQuery,
) -> CoreResult<HomeView> {
    restore_backup(conn, backup)?;
    let items = load_all_items(conn)?;
    crate::view::build_home(&items, query)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::command::Command;
    use crate::import::preview;
    use crate::model::{InstallmentInput, ItemDraft, ItemType, RepeatRule, TypeFilter};
    use crate::store::{
        CommitRequest, all_payment_records, commit_request, load_all_items, load_item,
        open_database,
    };
    use crate::view::{HomeQuery, build_home};

    fn d(y: i32, m: i32, day: i32) -> CivilDate {
        CivilDate::new(y, m, day).unwrap()
    }

    fn seeded() -> Connection {
        let mut conn = open_database(":memory:").unwrap();
        let today = d(2027, 1, 20);
        for (id, name, amount, due, item_type, repeat, installments, mode) in [
            (
                "rent",
                "Rent",
                "15000",
                d(2027, 1, 6),
                ItemType::Bill,
                RepeatRule::Monthly,
                None,
                None,
            ),
            (
                "car",
                "Car Loan 4111 1111 1111 9876",
                "20000",
                d(2027, 1, 25),
                ItemType::Loan,
                RepeatRule::Monthly,
                Some(InstallmentInput {
                    paid: 35,
                    total: 36,
                }),
                None,
            ),
            (
                "card",
                "Card",
                "500",
                d(2027, 1, 31),
                ItemType::Credit,
                RepeatRule::Monthly,
                None,
                None,
            ),
            (
                "yearly",
                "Insurance",
                "1000",
                d(2027, 6, 1),
                ItemType::Bill,
                RepeatRule::Yearly,
                None,
                None,
            ),
        ] {
            let req = CommitRequest {
                command: Command::AddItem {
                    draft: ItemDraft {
                        name: name.into(),
                        amount_input: amount.into(),
                        due_date: due,
                        item_type,
                        repeat_rule: repeat,
                        installments,
                        amount_mode: mode,
                    },
                },
                command_id: format!("add-{id}"),
                new_item_id: Some(id.into()),
                new_payment_id: None,
                expected_revision: None,
                today,
            };
            commit_request(&mut conn, &req).unwrap();
        }
        // Rent: partial then full, then undo the full (leaves an undone payment in history).
        let partial = CommitRequest {
            command: Command::MarkPaid {
                item_id: "rent".into(),
                amount_input: Some("5000".into()),
                command_id: Some("rent-p1".into()),
            },
            command_id: "rent-p1".into(),
            new_item_id: None,
            new_payment_id: Some("pay-rent-1".into()),
            expected_revision: Some(1),
            today,
        };
        commit_request(&mut conn, &partial).unwrap();
        let full = CommitRequest {
            command: Command::MarkPaid {
                item_id: "rent".into(),
                amount_input: None,
                command_id: Some("rent-p2".into()),
            },
            command_id: "rent-p2".into(),
            new_item_id: None,
            new_payment_id: Some("pay-rent-2".into()),
            expected_revision: Some(2),
            today,
        };
        commit_request(&mut conn, &full).unwrap();
        let undo = CommitRequest {
            command: Command::UndoPayment {
                payment_id: "pay-rent-2".into(),
            },
            command_id: "undo-rent-2".into(),
            new_item_id: None,
            new_payment_id: None,
            expected_revision: Some(3),
            today,
        };
        commit_request(&mut conn, &undo).unwrap();

        // Car: final installment archives.
        let pay_car = CommitRequest {
            command: Command::MarkPaid {
                item_id: "car".into(),
                amount_input: None,
                command_id: Some("car-p1".into()),
            },
            command_id: "car-p1".into(),
            new_item_id: None,
            new_payment_id: Some("pay-car-1".into()),
            expected_revision: Some(1),
            today,
        };
        commit_request(&mut conn, &pay_car).unwrap();

        // Card: statement payment resets to zero, stays active.
        let pay_card = CommitRequest {
            command: Command::MarkPaid {
                item_id: "card".into(),
                amount_input: None,
                command_id: Some("card-p1".into()),
            },
            command_id: "card-p1".into(),
            new_item_id: None,
            new_payment_id: Some("pay-card-1".into()),
            expected_revision: Some(1),
            today,
        };
        commit_request(&mut conn, &pay_card).unwrap();

        // A soft-deleted item must not be part of a backup.
        let temp = CommitRequest {
            command: Command::AddItem {
                draft: ItemDraft {
                    name: "Temp".into(),
                    amount_input: "10".into(),
                    due_date: d(2027, 1, 2),
                    item_type: ItemType::Bill,
                    repeat_rule: RepeatRule::Once,
                    installments: None,
                    amount_mode: None,
                },
            },
            command_id: "add-temp".into(),
            new_item_id: Some("temp".into()),
            new_payment_id: None,
            expected_revision: None,
            today,
        };
        commit_request(&mut conn, &temp).unwrap();
        let del = CommitRequest {
            command: Command::DeleteItem {
                item_id: "temp".into(),
            },
            command_id: "delete-temp".into(),
            new_item_id: None,
            new_payment_id: None,
            expected_revision: Some(1),
            today,
        };
        commit_request(&mut conn, &del).unwrap();
        conn
    }

    fn dump_domain(conn: &Connection) -> Vec<String> {
        let mut items: Vec<Item> = load_all_items(conn)
            .unwrap()
            .into_iter()
            .filter(|item| !item.deleted)
            .collect();
        items.sort_by(|a, b| a.id.cmp(&b.id));
        items
            .iter()
            .map(|item| serde_json::to_string(item).unwrap())
            .collect()
    }

    fn dump_payments(conn: &Connection) -> Vec<String> {
        // Include the ordering sequence number and every snapshot field.
        let mut stmt = conn
            .prepare("SELECT seq, id, item_id, amount_cents, paid_on, settled_due_date, kind, item_before, command_id, undone FROM payments ORDER BY seq")
            .unwrap();
        let rows = stmt
            .query_map([], |row| {
                Ok(format!(
                    "{}|{}|{}|{}|{}|{}|{}|{}|{}|{}",
                    row.get::<_, i64>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, String>(2)?,
                    row.get::<_, i64>(3)?,
                    row.get::<_, String>(4)?,
                    row.get::<_, String>(5)?,
                    row.get::<_, String>(6)?,
                    row.get::<_, String>(7)?,
                    row.get::<_, String>(8)?,
                    row.get::<_, i64>(9)?,
                ))
            })
            .unwrap();
        rows.map(|row| row.unwrap()).collect()
    }

    #[test]
    fn backup_round_trip_preserves_every_table_exactly() {
        let source = seeded();
        let backup = export_backup(&source).unwrap();
        assert!(backup.contains("\"format\": \"duedash-backup\""));
        assert!(backup.contains("\"version\": 1"));
        // Masked name only; raw card digits never reach the backup.
        assert!(backup.contains("Car Loan ••9876"));
        // Soft-deleted item is excluded.
        assert!(!backup.contains("\"Temp\""));

        let summary = inspect_backup(&backup).unwrap();
        assert_eq!(summary.items_count, 4);
        assert_eq!(summary.payments_count, 4);
        assert_eq!(summary.completed_count, 1);

        let before_items = dump_domain(&source);
        let before_payments = dump_payments(&source);

        let mut target = open_database(":memory:").unwrap();
        // Pre-existing data must be replaced, not merged.
        let existing = CommitRequest {
            command: Command::AddItem {
                draft: ItemDraft {
                    name: "Existing".into(),
                    amount_input: "1".into(),
                    due_date: d(2027, 1, 1),
                    item_type: ItemType::Bill,
                    repeat_rule: RepeatRule::Monthly,
                    installments: None,
                    amount_mode: None,
                },
            },
            command_id: "existing-add".into(),
            new_item_id: Some("existing".into()),
            new_payment_id: None,
            expected_revision: None,
            today: d(2027, 1, 1),
        };
        commit_request(&mut target, &existing).unwrap();

        let restored = restore_backup(&mut target, &backup).unwrap();
        assert_eq!(restored, summary);
        assert_eq!(dump_domain(&target), before_items);
        assert_eq!(dump_payments(&target), before_payments);
        assert!(load_item(&target, "existing").unwrap().is_none());
        assert!(load_item(&target, "temp").unwrap().is_none());
        assert_eq!(
            crate::store::last_used_type(&target).unwrap(),
            crate::store::last_used_type(&source).unwrap()
        );
        // History/latest-undo semantics still work after restore.
        let history = crate::store::list_history(&target, None).unwrap();
        assert_eq!(history.total_count, 4);
        assert!(history.payments.iter().any(|p| p.undone));
        let details = crate::store::get_item_details(&target, "rent", d(2027, 1, 20)).unwrap();
        // Newest first: the undone full payment is listed above the partial payment,
        // which is now the latest non-undone payment and can be undone.
        assert!(details.payments[0].undone);
        assert!(!details.payments[0].can_undo);
        assert!(!details.payments[1].undone);
        assert!(details.payments[1].can_undo);
        // Card's statement cycle is still zero and active; car is archived.
        let card = load_item(&target, "card").unwrap().unwrap();
        assert_eq!(card.amount_cents, 0);
        assert!(!card.archived);
        let car = load_item(&target, "car").unwrap().unwrap();
        assert!(car.archived);
        assert_eq!(car.installments_paid, Some(36));
        // Legacy notification command IDs are blocked, not replayed.
        let replay = CommitRequest {
            command: Command::MarkPaid {
                item_id: "card".into(),
                amount_input: None,
                command_id: Some("card-p1".into()),
            },
            command_id: "card-p1".into(),
            new_item_id: None,
            new_payment_id: Some("new-pay".into()),
            expected_revision: Some(1),
            today: d(2027, 1, 20),
        };
        assert!(commit_request(&mut target, &replay).is_err());
    }

    #[test]
    fn backup_is_deterministic_for_identical_state() {
        let a = seeded();
        let b = seeded();
        assert_eq!(export_backup(&a).unwrap(), export_backup(&b).unwrap());
    }

    #[test]
    fn tampered_payload_fails_checksum_and_leaves_database_untouched() {
        let source = seeded();
        let backup = export_backup(&source).unwrap();
        let tampered = backup.replace("\"amount_cents\": 1500000", "\"amount_cents\": 1");
        assert_ne!(backup, tampered);
        let mut target = seeded();
        let before = dump_domain(&target);
        let error = restore_backup(&mut target, &tampered).unwrap_err();
        assert!(matches!(error, CoreError::Restore { .. }));
        assert!(error.to_string().contains("integrity check"));
        assert_eq!(dump_domain(&target), before);
        assert!(inspect_backup(&tampered).is_err());
    }

    #[test]
    fn wrong_format_version_and_garbage_are_rejected() {
        let backup = export_backup(&seeded()).unwrap();
        let wrong_format =
            backup.replace("\"format\": \"duedash-backup\"", "\"format\": \"other\"");
        assert!(restore_error(&wrong_format).contains("not created by DueDash"));

        let wrong_version = backup.replace("\"version\": 1", "\"version\": 2");
        assert!(restore_error(&wrong_version).contains("version 2"));

        assert!(restore_error("not json").contains("not a valid DueDash backup"));
        assert!(restore_error("{}").contains("not a valid DueDash backup"));
        // Unknown field is rejected by strict envelope parsing.
        let extra = backup.replacen("{\n", "{\n  \"extra\": 1,\n", 1);
        assert!(restore_error(&extra).contains("not a valid DueDash backup"));
    }

    fn restore_error(backup: &str) -> String {
        let mut conn = open_database(":memory:").unwrap();
        restore_backup(&mut conn, backup).unwrap_err().to_string()
    }

    #[test]
    fn invalid_payload_references_and_fields_are_rejected_with_recomputed_checksum() {
        let backup = export_backup(&seeded()).unwrap();
        let mut envelope: serde_json::Value = serde_json::from_str(&backup).unwrap();

        // Payment referencing a missing item.
        let mut broken = envelope.clone();
        broken["payload"]["payments"][0]["item_id"] = "missing".into();
        resign(&mut broken);
        let mut conn = open_database(":memory:").unwrap();
        let error = restore_backup(&mut conn, &serde_json::to_string(&broken).unwrap())
            .unwrap_err()
            .to_string();
        assert!(error.contains("item that is not in the backup"), "{error}");

        // Duplicate item IDs.
        let mut duplicate = envelope.clone();
        let first = duplicate["payload"]["items"][0].clone();
        duplicate["payload"]["items"]
            .as_array_mut()
            .unwrap()
            .push(first);
        resign(&mut duplicate);
        let error = restore_backup(&mut conn, &serde_json::to_string(&duplicate).unwrap())
            .unwrap_err()
            .to_string();
        assert!(error.contains("more than one item"), "{error}");

        // Deleted item in backup payload.
        let mut deleted = envelope.clone();
        deleted["payload"]["items"][0]["deleted"] = true.into();
        resign(&mut deleted);
        let error = restore_backup(&mut conn, &serde_json::to_string(&deleted).unwrap())
            .unwrap_err()
            .to_string();
        assert!(error.contains("deleted item"), "{error}");

        // Snapshot for a different item.
        let mut snapshot = envelope.clone();
        snapshot["payload"]["payments"][0]["before"]["id"] = "other".into();
        resign(&mut snapshot);
        let error = restore_backup(&mut conn, &serde_json::to_string(&snapshot).unwrap())
            .unwrap_err()
            .to_string();
        assert!(error.contains("snapshot for a different item"), "{error}");

        // Invalid installment progress.
        let mut installments = envelope.clone();
        installments["payload"]["items"][0]["installments_paid"] = 37.into();
        resign(&mut installments);
        let error = restore_backup(&mut conn, &serde_json::to_string(&installments).unwrap())
            .unwrap_err()
            .to_string();
        assert!(error.contains("invalid installments"), "{error}");

        // Nothing was written by any failed restore.
        assert!(load_all_items(&conn).unwrap().is_empty());
        assert!(all_payment_records(&conn).unwrap().is_empty());

        // Sanity: original envelope still restores.
        envelope["format"] = "duedash-backup".into();
        assert!(restore_backup(&mut conn, &backup).is_ok());
    }

    fn resign(envelope: &mut serde_json::Value) {
        // Recompute the checksum over the edited payload to exercise payload validation,
        // not just checksum rejection.
        let payload: BackupPayload = serde_json::from_value(envelope["payload"].clone()).unwrap();
        let checksum = payload_checksum(&payload).unwrap();
        envelope["checksum"] = checksum.into();
    }

    #[test]
    fn soft_deleted_item_payments_are_excluded_from_backup() {
        let mut conn = seeded();
        let today = d(2027, 1, 20);
        let del = CommitRequest {
            command: Command::DeleteItem {
                item_id: "card".into(),
            },
            command_id: "delete-card".into(),
            new_item_id: None,
            new_payment_id: None,
            expected_revision: Some(2),
            today,
        };
        commit_request(&mut conn, &del).unwrap();
        let backup = export_backup(&conn).unwrap();
        let summary = inspect_backup(&backup).unwrap();
        assert_eq!(summary.items_count, 3);
        // card-p1 belongs to a deleted item and must not be left dangling.
        assert_eq!(summary.payments_count, 3);
        assert!(!backup.contains("pay-card-1"));
        let payload: BackupPayload = serde_json::from_str::<serde_json::Value>(&backup)
            .map(|value| serde_json::from_value(value["payload"].clone()).unwrap())
            .unwrap();
        let mut restored = open_database(":memory:").unwrap();
        restore_backup(&mut restored, &backup).unwrap();
        assert_eq!(
            restored_payment_count(&restored),
            payload.payments.len() as i64
        );
    }

    fn restored_payment_count(conn: &Connection) -> i64 {
        conn.query_row("SELECT COUNT(*) FROM payments", [], |row| row.get(0))
            .unwrap()
    }

    #[test]
    fn backup_excludes_theme_and_biometric_preferences_by_design() {
        let conn = seeded();
        // Device-local prefs live in DataStore, but even if similar keys appeared in the
        // SQLite preferences table only app-level keys are documented here; verify the
        // backup contains only current app preference keys (last_used_type).
        let backup = export_backup(&conn).unwrap();
        let value: serde_json::Value = serde_json::from_str(&backup).unwrap();
        let prefs = value["payload"]["preferences"].as_object().unwrap();
        assert_eq!(prefs.len(), 1);
        assert!(prefs.contains_key("last_used_type"));
        assert!(!backup.to_lowercase().contains("biometric"));
        assert!(!backup.to_lowercase().contains("theme"));
    }

    #[test]
    fn restore_empty_backup_clears_database() {
        let source = open_database(":memory:").unwrap();
        let backup = export_backup(&source).unwrap();
        assert_eq!(inspect_backup(&backup).unwrap().items_count, 0);
        let mut target = seeded();
        let summary = restore_backup(&mut target, &backup).unwrap();
        assert_eq!(summary.items_count, 0);
        assert!(load_all_items(&target).unwrap().is_empty());
        assert!(all_payment_records(&target).unwrap().is_empty());
        // Preferences are replaced by the backup too, so last-used type returns to Bill.
        assert_eq!(
            crate::store::last_used_type(&target).unwrap(),
            ItemType::Bill
        );
        let _ = preview("Name,Amount,Due Date,Type\n");
    }

    #[test]
    fn restore_and_build_view_uses_current_query() {
        let backup = export_backup(&seeded()).unwrap();
        let mut target = open_database(":memory:").unwrap();
        let query = HomeQuery::new(d(2027, 1, 20), TypeFilter::All);
        let view = restore_and_build_view(&mut target, &backup, &query).unwrap();
        assert_eq!(view.totals.outstanding_cents, 1_100_000); // rent remainder + zero card + yearly
        assert_eq!(
            build_home(&load_all_items(&target).unwrap(), &query).unwrap(),
            view
        );
    }
}
