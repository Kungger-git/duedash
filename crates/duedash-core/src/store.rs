use std::collections::HashMap;
use std::collections::hash_map::DefaultHasher;
use std::hash::{Hash, Hasher};
use std::time::Duration;

use rusqlite::{Connection, OptionalExtension, Row, TransactionBehavior, params};

use crate::command::{Command, UndoOffer};
use crate::date::{CivilDate, format_long_date};
use crate::error::{CoreError, CoreResult};
use crate::model::{
    AmountMode, Item, ItemType, RepeatRule, Suggestion, build_item, suggest_from_name,
    validate_anchor, validate_installments,
};
use crate::money::format_php;
use crate::transition::{
    PaymentKind, PaymentRecord, apply_payment, apply_undo_payment, payment_amount,
    restore_completed_item,
};
use crate::view::{
    HistoryPage, ItemDetails, PaymentView, PaymentView as HistoryPayment, amount_mode_description,
    build_row, repeat_detail,
};

pub const SCHEMA_VERSION: i64 = 2;

/// Soft-deleted items stay restorable for 30 local calendar days.
pub const RECENTLY_DELETED_DAYS: i64 = 30;

const MIGRATION_1: &str = r#"
CREATE TABLE items (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    item_type TEXT NOT NULL CHECK(item_type IN ('credit','bill','loan')),
    amount_cents INTEGER NOT NULL CHECK(amount_cents >= 0 AND amount_cents <= 99999999999999),
    full_amount_cents INTEGER NOT NULL CHECK(full_amount_cents >= amount_cents AND full_amount_cents <= 99999999999999),
    due_date TEXT NOT NULL,
    repeat_rule TEXT NOT NULL CHECK(repeat_rule IN ('monthly','weekly','yearly','once')),
    anchor_day INTEGER NOT NULL CHECK(anchor_day BETWEEN 1 AND 31),
    installments_paid INTEGER,
    installments_total INTEGER,
    amount_mode TEXT NOT NULL CHECK(amount_mode IN ('fixed','estimate','statement')),
    amount_is_estimate INTEGER NOT NULL CHECK(amount_is_estimate IN (0,1)),
    archived INTEGER NOT NULL CHECK(archived IN (0,1)),
    deleted INTEGER NOT NULL CHECK(deleted IN (0,1)),
    revision INTEGER NOT NULL CHECK(revision >= 1),
    CHECK (
        (installments_paid IS NULL AND installments_total IS NULL)
        OR (installments_paid IS NOT NULL AND installments_total IS NOT NULL
            AND installments_total > 0 AND installments_paid >= 0
            AND installments_paid <= installments_total)
    )
);
CREATE TABLE payments (
    seq INTEGER PRIMARY KEY AUTOINCREMENT,
    id TEXT NOT NULL UNIQUE,
    item_id TEXT NOT NULL REFERENCES items(id),
    amount_cents INTEGER NOT NULL CHECK(amount_cents > 0 AND amount_cents <= 99999999999999),
    paid_on TEXT NOT NULL,
    settled_due_date TEXT NOT NULL,
    kind TEXT NOT NULL CHECK(kind IN ('full','partial')),
    item_before TEXT NOT NULL,
    command_id TEXT NOT NULL UNIQUE,
    undone INTEGER NOT NULL DEFAULT 0 CHECK(undone IN (0,1))
);
CREATE INDEX payments_item_seq ON payments(item_id, seq DESC);
CREATE TABLE commands (
    command_id TEXT PRIMARY KEY,
    kind TEXT NOT NULL,
    payload_hash TEXT NOT NULL,
    item_id TEXT,
    payment_id TEXT
);
CREATE TABLE preferences (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL
);
"#;

const MIGRATION_2: &str = r#"
ALTER TABLE items ADD COLUMN deleted_at TEXT;
CREATE INDEX items_deleted_at ON items(deleted_at);
"#;

pub fn open_database(path: &str) -> CoreResult<Connection> {
    let mut conn = Connection::open(path).map_err(db_err)?;
    conn.busy_timeout(Duration::from_secs(5)).map_err(db_err)?;
    conn.pragma_update(None, "foreign_keys", "ON")
        .map_err(db_err)?;
    migrate(&mut conn)?;
    if path != ":memory:" {
        let _ = conn.execute_batch("PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL;");
    }
    Ok(conn)
}

pub fn migrate(conn: &mut Connection) -> CoreResult<()> {
    let migrations: [&str; 2] = [MIGRATION_1, MIGRATION_2];
    loop {
        // Read the version inside the immediate transaction so two connections opening a
        // brand-new database at the same time cannot both apply the same migration.
        let tx = conn
            .transaction_with_behavior(TransactionBehavior::Immediate)
            .map_err(db_err)?;
        let version: i64 = tx
            .query_row("PRAGMA user_version", [], |row| row.get(0))
            .map_err(db_err)?;
        if version > SCHEMA_VERSION {
            return Err(CoreError::storage(
                "This database was created by a newer DueDash version.",
            ));
        }
        if version < 0 {
            return Err(CoreError::storage(
                "The database schema version is invalid.",
            ));
        }
        let index = version as usize;
        if index >= migrations.len() {
            tx.commit().map_err(db_err)?;
            return Ok(());
        }
        tx.execute_batch(migrations[index]).map_err(db_err)?;
        tx.pragma_update(None, "user_version", (index + 1) as i64)
            .map_err(db_err)?;
        tx.commit().map_err(db_err)?;
    }
}

pub fn db_err(error: rusqlite::Error) -> CoreError {
    CoreError::storage(error.to_string())
}

#[derive(Debug)]
struct RawItem {
    id: String,
    name: String,
    item_type: String,
    amount_cents: i64,
    full_amount_cents: i64,
    due_date: String,
    repeat_rule: String,
    anchor_day: i64,
    installments_paid: Option<i64>,
    installments_total: Option<i64>,
    amount_mode: String,
    amount_is_estimate: i64,
    archived: i64,
    deleted: i64,
    deleted_at: Option<String>,
    revision: i64,
}

impl RawItem {
    fn into_item(self) -> CoreResult<Item> {
        let item_type = ItemType::from_db(&self.item_type)?;
        let repeat_rule = RepeatRule::from_db(&self.repeat_rule)?;
        let amount_mode = AmountMode::from_db(&self.amount_mode)?;
        let due_date =
            CivilDate::parse_iso(&self.due_date).map_err(|e| CoreError::storage(e.to_string()))?;
        let deleted_at = match self.deleted_at {
            Some(text) => {
                Some(CivilDate::parse_iso(&text).map_err(|e| CoreError::storage(e.to_string()))?)
            }
            None => None,
        };
        validate_installments(
            self.installments_paid.unwrap_or(0),
            self.installments_total.unwrap_or(1),
        )
        .map_err(|e| CoreError::storage(e.to_string()))?;
        validate_anchor(self.anchor_day, repeat_rule)?;
        Ok(Item {
            id: self.id,
            name: self.name,
            item_type,
            amount_cents: self.amount_cents,
            full_amount_cents: self.full_amount_cents,
            due_date,
            repeat_rule,
            anchor_day: self.anchor_day,
            installments_paid: self.installments_paid,
            installments_total: self.installments_total,
            amount_mode,
            amount_is_estimate: self.amount_is_estimate != 0,
            archived: self.archived != 0,
            deleted: self.deleted != 0,
            deleted_at,
            revision: self.revision,
        })
    }
}

fn raw_item_from_row(row: &Row<'_>) -> rusqlite::Result<RawItem> {
    Ok(RawItem {
        id: row.get("id")?,
        name: row.get("name")?,
        item_type: row.get("item_type")?,
        amount_cents: row.get("amount_cents")?,
        full_amount_cents: row.get("full_amount_cents")?,
        due_date: row.get("due_date")?,
        repeat_rule: row.get("repeat_rule")?,
        anchor_day: row.get("anchor_day")?,
        installments_paid: row.get("installments_paid")?,
        installments_total: row.get("installments_total")?,
        amount_mode: row.get("amount_mode")?,
        amount_is_estimate: row.get("amount_is_estimate")?,
        archived: row.get("archived")?,
        deleted: row.get("deleted")?,
        deleted_at: row.get("deleted_at")?,
        revision: row.get("revision")?,
    })
}

pub fn load_all_items(conn: &Connection) -> CoreResult<Vec<Item>> {
    let mut stmt = conn
        .prepare("SELECT * FROM items ORDER BY id")
        .map_err(db_err)?;
    let rows = stmt.query_map([], raw_item_from_row).map_err(db_err)?;
    let mut items = Vec::new();
    for row in rows {
        items.push(row.map_err(db_err)?.into_item()?);
    }
    Ok(items)
}

pub fn load_item(conn: &Connection, id: &str) -> CoreResult<Option<Item>> {
    let raw = conn
        .query_row(
            "SELECT * FROM items WHERE id = ?1",
            params![id],
            raw_item_from_row,
        )
        .optional()
        .map_err(db_err)?;
    raw.map(RawItem::into_item).transpose()
}

pub(crate) fn insert_item(conn: &Connection, item: &Item) -> CoreResult<()> {
    let deleted_at = item.deleted_at.as_ref().map(|date| date.to_iso());
    conn.execute(
        "INSERT INTO items (id, name, item_type, amount_cents, full_amount_cents, due_date,
             repeat_rule, anchor_day, installments_paid, installments_total, amount_mode,
             amount_is_estimate, archived, deleted, deleted_at, revision)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16)",
        params![
            item.id,
            item.name,
            item.item_type.as_db(),
            item.amount_cents,
            item.full_amount_cents,
            item.due_date.to_iso(),
            item.repeat_rule.as_db(),
            item.anchor_day,
            item.installments_paid,
            item.installments_total,
            item.amount_mode.as_db(),
            i64::from(item.amount_is_estimate),
            i64::from(item.archived),
            i64::from(item.deleted),
            deleted_at,
            item.revision,
        ],
    )
    .map_err(db_err)?;
    Ok(())
}

/// Updates an item only if its stored revision still equals `expected_revision`.
fn update_item_at_revision(
    conn: &Connection,
    item: &Item,
    expected_revision: i64,
) -> CoreResult<()> {
    let changed = conn
        .execute(
            "UPDATE items SET name = ?1, item_type = ?2, amount_cents = ?3,
                 full_amount_cents = ?4, due_date = ?5, repeat_rule = ?6, anchor_day = ?7,
                 installments_paid = ?8, installments_total = ?9, amount_mode = ?10,
                 amount_is_estimate = ?11, archived = ?12, deleted = ?13, deleted_at = ?14,
                 revision = ?15
             WHERE id = ?16 AND revision = ?17",
            params![
                item.name,
                item.item_type.as_db(),
                item.amount_cents,
                item.full_amount_cents,
                item.due_date.to_iso(),
                item.repeat_rule.as_db(),
                item.anchor_day,
                item.installments_paid,
                item.installments_total,
                item.amount_mode.as_db(),
                i64::from(item.amount_is_estimate),
                i64::from(item.archived),
                i64::from(item.deleted),
                item.deleted_at.as_ref().map(|date| date.to_iso()),
                item.revision,
                item.id,
                expected_revision,
            ],
        )
        .map_err(db_err)?;
    if changed != 1 {
        return Err(CoreError::stale(
            "That item changed while saving. The latest version has been restored.",
        ));
    }
    Ok(())
}

fn check_revision(item: &Item, expected: Option<i64>) -> CoreResult<i64> {
    let expected = expected.ok_or_else(|| CoreError::storage("Missing expected revision."))?;
    if item.revision != expected {
        return Err(CoreError::stale(
            "That item changed while saving. The latest version has been restored.",
        ));
    }
    Ok(expected)
}

pub(crate) fn insert_command(
    conn: &Connection,
    command_id: &str,
    kind: &str,
    payload_hash: &str,
    item_id: Option<&str>,
    payment_id: Option<&str>,
) -> CoreResult<()> {
    conn.execute(
        "INSERT INTO commands (command_id, kind, payload_hash, item_id, payment_id)
         VALUES (?1, ?2, ?3, ?4, ?5)",
        params![command_id, kind, payload_hash, item_id, payment_id],
    )
    .map_err(db_err)?;
    Ok(())
}

fn payload_hash(command: &Command) -> CoreResult<String> {
    let mut hasher = DefaultHasher::new();
    serde_json::to_string(command)
        .map_err(|e| CoreError::storage(e.to_string()))?
        .hash(&mut hasher);
    Ok(format!("{:016x}", hasher.finish()))
}

fn prior_command(
    conn: &Connection,
    command_id: &str,
) -> CoreResult<Option<(String, String, Option<String>)>> {
    conn.query_row(
        "SELECT kind, payload_hash, payment_id FROM commands WHERE command_id = ?1",
        params![command_id],
        |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
    )
    .optional()
    .map_err(db_err)
}

pub(crate) fn set_preference(conn: &Connection, key: &str, value: &str) -> CoreResult<()> {
    conn.execute(
        "INSERT INTO preferences (key, value) VALUES (?1, ?2)
         ON CONFLICT(key) DO UPDATE SET value = excluded.value",
        params![key, value],
    )
    .map_err(db_err)?;
    Ok(())
}

pub(crate) fn get_preference(conn: &Connection, key: &str) -> CoreResult<Option<String>> {
    conn.query_row(
        "SELECT value FROM preferences WHERE key = ?1",
        params![key],
        |row| row.get(0),
    )
    .optional()
    .map_err(db_err)
}

pub fn suggest(conn: &Connection, name: &str) -> CoreResult<Suggestion> {
    let last_used = get_preference(conn, "last_used_type")?
        .and_then(|value| ItemType::from_db(&value).ok())
        .unwrap_or(ItemType::Bill);
    Ok(suggest_from_name(name, last_used))
}

#[derive(Debug)]
struct RawPayment {
    seq: i64,
    id: String,
    item_id: String,
    amount_cents: i64,
    paid_on: String,
    settled_due_date: String,
    kind: String,
    item_before: String,
    command_id: String,
    undone: i64,
}

fn raw_payment_from_row(row: &Row<'_>) -> rusqlite::Result<RawPayment> {
    Ok(RawPayment {
        seq: row.get("seq")?,
        id: row.get("id")?,
        item_id: row.get("item_id")?,
        amount_cents: row.get("amount_cents")?,
        paid_on: row.get("paid_on")?,
        settled_due_date: row.get("settled_due_date")?,
        kind: row.get("kind")?,
        item_before: row.get("item_before")?,
        command_id: row.get("command_id")?,
        undone: row.get("undone")?,
    })
}

impl RawPayment {
    fn into_record(self) -> CoreResult<PaymentRecord> {
        let parse_date =
            |text: &str| CivilDate::parse_iso(text).map_err(|e| CoreError::storage(e.to_string()));
        let before: Item = serde_json::from_str(&self.item_before)
            .map_err(|e| CoreError::storage(format!("Invalid payment snapshot: {e}")))?;
        Ok(PaymentRecord {
            seq: self.seq,
            id: self.id,
            item_id: self.item_id,
            amount_cents: self.amount_cents,
            paid_on: parse_date(&self.paid_on)?,
            settled_due_date: parse_date(&self.settled_due_date)?,
            kind: PaymentKind::from_db(&self.kind)?,
            before,
            command_id: self.command_id,
            undone: self.undone != 0,
        })
    }
}

pub(crate) fn insert_payment(conn: &Connection, payment: &PaymentRecord) -> CoreResult<()> {
    let before =
        serde_json::to_string(&payment.before).map_err(|e| CoreError::storage(e.to_string()))?;
    conn.execute(
        "INSERT INTO payments (id, item_id, amount_cents, paid_on, settled_due_date, kind,
             item_before, command_id, undone)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)",
        params![
            payment.id,
            payment.item_id,
            payment.amount_cents,
            payment.paid_on.to_iso(),
            payment.settled_due_date.to_iso(),
            payment.kind.as_db(),
            before,
            payment.command_id,
            i64::from(payment.undone),
        ],
    )
    .map_err(db_err)?;
    Ok(())
}

fn load_payments(conn: &Connection, item_id: Option<&str>) -> CoreResult<Vec<PaymentRecord>> {
    let mut payments = Vec::new();
    if let Some(item_id) = item_id {
        let mut stmt = conn
            .prepare("SELECT * FROM payments WHERE item_id = ?1 ORDER BY seq DESC")
            .map_err(db_err)?;
        let rows = stmt
            .query_map(params![item_id], raw_payment_from_row)
            .map_err(db_err)?;
        for row in rows {
            payments.push(row.map_err(db_err)?.into_record()?);
        }
    } else {
        let mut stmt = conn
            .prepare("SELECT * FROM payments ORDER BY seq DESC")
            .map_err(db_err)?;
        let rows = stmt.query_map([], raw_payment_from_row).map_err(db_err)?;
        for row in rows {
            payments.push(row.map_err(db_err)?.into_record()?);
        }
    }
    Ok(payments)
}

pub fn load_payment(conn: &Connection, payment_id: &str) -> CoreResult<Option<PaymentRecord>> {
    let raw = conn
        .query_row(
            "SELECT * FROM payments WHERE id = ?1",
            params![payment_id],
            raw_payment_from_row,
        )
        .optional()
        .map_err(db_err)?;
    raw.map(RawPayment::into_record).transpose()
}

fn latest_non_undone_payment(conn: &Connection, item_id: &str) -> CoreResult<Option<String>> {
    conn.query_row(
        "SELECT id FROM payments WHERE item_id = ?1 AND undone = 0 ORDER BY seq DESC LIMIT 1",
        params![item_id],
        |row| row.get(0),
    )
    .optional()
    .map_err(db_err)
}

fn latest_non_undone_by_item(conn: &Connection) -> CoreResult<HashMap<String, String>> {
    let mut stmt = conn
        .prepare(
            "SELECT p.item_id, p.id FROM payments p
             WHERE p.undone = 0
               AND p.seq = (SELECT MAX(p2.seq) FROM payments p2
                            WHERE p2.item_id = p.item_id AND p2.undone = 0)",
        )
        .map_err(db_err)?;
    let rows = stmt
        .query_map([], |row| {
            Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
        })
        .map_err(db_err)?;
    let mut map = HashMap::new();
    for row in rows {
        let (item_id, payment_id) = row.map_err(db_err)?;
        map.insert(item_id, payment_id);
    }
    Ok(map)
}

fn payment_views(conn: &Connection, item_id: Option<&str>) -> CoreResult<Vec<PaymentView>> {
    let payments = load_payments(conn, item_id)?;
    let items: HashMap<String, Item> = load_all_items(conn)?
        .into_iter()
        .map(|item| (item.id.clone(), item))
        .collect();
    let latest = latest_non_undone_by_item(conn)?;
    let mut views = Vec::with_capacity(payments.len());
    for payment in payments {
        let current = items.get(&payment.item_id);
        let item_name = current
            .map(|item| item.name.clone())
            .unwrap_or_else(|| payment.before.name.clone());
        let can_undo = !payment.undone
            && current.is_some_and(|item| !item.deleted)
            && latest.get(&payment.item_id).map(String::as_str) == Some(payment.id.as_str());
        views.push(HistoryPayment {
            id: payment.id.clone(),
            item_id: payment.item_id.clone(),
            item_name,
            amount_cents: payment.amount_cents,
            amount_text: format_php(payment.amount_cents),
            paid_on: payment.paid_on,
            paid_on_text: format_long_date(payment.paid_on),
            settled_due_date: payment.settled_due_date,
            settled_due_text: format_long_date(payment.settled_due_date),
            kind: payment.kind,
            kind_label: payment.kind.label().to_string(),
            undone: payment.undone,
            can_undo,
        });
    }
    Ok(views)
}

pub fn list_history(conn: &Connection, item_id: Option<String>) -> CoreResult<HistoryPage> {
    let payments = payment_views(conn, item_id.as_deref())?;
    Ok(HistoryPage {
        total_count: payments.len() as i64,
        payments,
    })
}

pub fn get_item_details(
    conn: &Connection,
    item_id: &str,
    today: CivilDate,
) -> CoreResult<ItemDetails> {
    let item = load_item(conn, item_id)?
        .filter(|item| !item.deleted)
        .ok_or_else(|| CoreError::not_found("That item no longer exists."))?;
    let payments = payment_views(conn, Some(item_id))?;
    let total_paid_cents: i64 = payments
        .iter()
        .filter(|payment| !payment.undone)
        .map(|payment| payment.amount_cents)
        .sum();
    let payment_count = payments.len() as i64;
    Ok(ItemDetails {
        row: build_row(&item, today),
        payments,
        repeat_detail: repeat_detail(&item),
        amount_mode_detail: amount_mode_description(item.amount_mode),
        total_paid_cents,
        total_paid_text: format_php(total_paid_cents),
        payment_count,
    })
}

/// Physically removes soft-deleted items (and their payments) once the 30-day
/// restorable window has elapsed. Legacy deleted rows without a timestamp receive
/// `today` so they get a full window instead of disappearing unexpectedly.
pub fn purge_deleted(conn: &mut Connection, today: CivilDate) -> CoreResult<usize> {
    today.validate()?;
    let cutoff = today.add_days(-RECENTLY_DELETED_DAYS)?.to_iso();
    let tx = conn
        .transaction_with_behavior(TransactionBehavior::Immediate)
        .map_err(db_err)?;
    tx.execute(
        "UPDATE items SET deleted_at = ?1 WHERE deleted = 1 AND deleted_at IS NULL",
        params![today.to_iso()],
    )
    .map_err(db_err)?;
    tx.execute(
        "DELETE FROM payments WHERE item_id IN (
             SELECT id FROM items WHERE deleted = 1 AND deleted_at IS NOT NULL AND deleted_at <= ?1
         )",
        params![cutoff],
    )
    .map_err(db_err)?;
    let removed = tx
        .execute(
            "DELETE FROM items WHERE deleted = 1 AND deleted_at IS NOT NULL AND deleted_at <= ?1",
            params![cutoff],
        )
        .map_err(db_err)?;
    tx.commit().map_err(db_err)?;
    Ok(removed)
}

/// Internal write request generated by the session. `command_id`, item/payment IDs and
/// expected revision are attached by Rust, never computed in Kotlin.
#[derive(Clone, Debug)]
pub struct CommitRequest {
    pub command: Command,
    pub command_id: String,
    pub new_item_id: Option<String>,
    pub new_payment_id: Option<String>,
    pub expected_revision: Option<i64>,
    pub today: CivilDate,
}

#[derive(Clone, Debug)]
pub struct CommitEffect {
    pub applied: bool,
    pub undo: Option<UndoOffer>,
    pub payment_id: Option<String>,
    pub item_id: Option<String>,
}

/// Executes one command in a single immediate SQLite transaction. A repeated command ID
/// with the same payload is a successful no-op; a different payload is a conflict. The
/// revision check rejects a second tap or stale writer before any row changes.
pub fn commit_request(conn: &mut Connection, request: &CommitRequest) -> CoreResult<CommitEffect> {
    let hash = payload_hash(&request.command)?;
    let tx = conn
        .transaction_with_behavior(TransactionBehavior::Immediate)
        .map_err(db_err)?;

    if let Some((kind, old_hash, payment_id)) = prior_command(&tx, &request.command_id)? {
        if kind == request.command.kind() && old_hash == hash {
            tx.commit().map_err(db_err)?;
            return Ok(CommitEffect {
                applied: false,
                undo: None,
                payment_id,
                item_id: request.command.target_item_id().map(str::to_string),
            });
        }
        return Err(CoreError::conflict(
            "That action ID was already used for a different change.",
        ));
    }

    let effect = match &request.command {
        Command::AddItem { draft } => {
            let item_id = request
                .new_item_id
                .clone()
                .ok_or_else(|| CoreError::storage("Missing new item ID."))?;
            let mut item = build_item(item_id.clone(), draft)?;
            item.revision = 1;
            insert_item(&tx, &item)?;
            set_preference(&tx, "last_used_type", item.item_type.as_db())?;
            insert_command(
                &tx,
                &request.command_id,
                request.command.kind(),
                &hash,
                Some(&item_id),
                None,
            )?;
            CommitEffect {
                applied: true,
                undo: None,
                payment_id: None,
                item_id: Some(item_id),
            }
        }
        Command::UpdateItem { item_id, patch } => {
            let current = load_item(&tx, item_id)?
                .filter(|item| !item.deleted)
                .ok_or_else(|| CoreError::not_found("That item no longer exists."))?;
            let expected = check_revision(&current, request.expected_revision)?;
            let mut next = current.patched(patch, request.today)?;
            next.revision = current.revision + 1;
            update_item_at_revision(&tx, &next, expected)?;
            insert_command(
                &tx,
                &request.command_id,
                request.command.kind(),
                &hash,
                Some(item_id),
                None,
            )?;
            CommitEffect {
                applied: true,
                undo: None,
                payment_id: None,
                item_id: Some(item_id.clone()),
            }
        }
        Command::MarkPaid {
            item_id,
            amount_input,
            ..
        } => {
            let current = load_item(&tx, item_id)?
                .filter(|item| !item.deleted)
                .ok_or_else(|| CoreError::not_found("That item no longer exists."))?;
            let expected = check_revision(&current, request.expected_revision)?;
            let payment_id = request
                .new_payment_id
                .clone()
                .ok_or_else(|| CoreError::storage("Missing new payment ID."))?;
            let amount_cents = payment_amount(&current, amount_input.as_deref())?;
            let (next, payment) = apply_payment(
                &current,
                payment_id.clone(),
                amount_cents,
                request.today,
                request.command_id.clone(),
            )?;
            update_item_at_revision(&tx, &next, expected)?;
            insert_payment(&tx, &payment)?;
            insert_command(
                &tx,
                &request.command_id,
                request.command.kind(),
                &hash,
                Some(item_id),
                Some(&payment_id),
            )?;
            let message = if payment.kind == PaymentKind::Full {
                format!("Marked {} paid", current.name)
            } else {
                format!("Partial payment recorded for {}", current.name)
            };
            CommitEffect {
                applied: true,
                undo: Some(UndoOffer {
                    payment_id: Some(payment_id.clone()),
                    item_id: Some(item_id.clone()),
                    message,
                }),
                payment_id: Some(payment_id),
                item_id: Some(item_id.clone()),
            }
        }
        Command::UndoPayment { payment_id } => {
            let payment = load_payment(&tx, payment_id)?
                .ok_or_else(|| CoreError::not_found("That payment no longer exists."))?;
            if payment.undone {
                return Err(CoreError::conflict("That payment was already undone."));
            }
            let current = load_item(&tx, &payment.item_id)?
                .filter(|item| !item.deleted)
                .ok_or_else(|| {
                    CoreError::conflict("Restore that item before undoing its payment.")
                })?;
            let expected = check_revision(&current, request.expected_revision)?;
            if latest_non_undone_payment(&tx, &payment.item_id)?.as_deref()
                != Some(payment.id.as_str())
            {
                return Err(CoreError::conflict(
                    "Only the latest payment for an item can be undone. Undo newer payments first.",
                ));
            }
            let restored = apply_undo_payment(&current, &payment.before)?;
            update_item_at_revision(&tx, &restored, expected)?;
            let changed = tx
                .execute(
                    "UPDATE payments SET undone = 1 WHERE id = ?1 AND undone = 0",
                    params![payment_id],
                )
                .map_err(db_err)?;
            if changed != 1 {
                return Err(CoreError::conflict("That payment was already undone."));
            }
            insert_command(
                &tx,
                &request.command_id,
                request.command.kind(),
                &hash,
                Some(&payment.item_id),
                None,
            )?;
            CommitEffect {
                applied: true,
                undo: None,
                payment_id: None,
                item_id: Some(payment.item_id.clone()),
            }
        }
        Command::DeleteItem { item_id } => {
            let current = load_item(&tx, item_id)?
                .filter(|item| !item.deleted)
                .ok_or_else(|| CoreError::not_found("That item no longer exists."))?;
            let expected = check_revision(&current, request.expected_revision)?;
            let mut next = current.clone();
            next.deleted = true;
            next.deleted_at = Some(request.today);
            next.revision = current.revision + 1;
            update_item_at_revision(&tx, &next, expected)?;
            insert_command(
                &tx,
                &request.command_id,
                request.command.kind(),
                &hash,
                Some(item_id),
                None,
            )?;
            CommitEffect {
                applied: true,
                undo: Some(UndoOffer {
                    payment_id: None,
                    item_id: Some(item_id.clone()),
                    message: format!("Deleted {}", current.name),
                }),
                payment_id: None,
                item_id: Some(item_id.clone()),
            }
        }
        Command::UndoDelete { item_id } => {
            let current = load_item(&tx, item_id)?
                .ok_or_else(|| CoreError::not_found("That item no longer exists."))?;
            if !current.deleted {
                return Err(CoreError::conflict("That item is not deleted."));
            }
            let expected = check_revision(&current, request.expected_revision)?;
            let mut next = current.clone();
            next.deleted = false;
            next.deleted_at = None;
            next.revision = current.revision + 1;
            update_item_at_revision(&tx, &next, expected)?;
            insert_command(
                &tx,
                &request.command_id,
                request.command.kind(),
                &hash,
                Some(item_id),
                None,
            )?;
            CommitEffect {
                applied: true,
                undo: None,
                payment_id: None,
                item_id: Some(item_id.clone()),
            }
        }
        Command::RestoreCompleted { item_id } => {
            let current = load_item(&tx, item_id)?
                .filter(|item| !item.deleted)
                .ok_or_else(|| CoreError::not_found("That item no longer exists."))?;
            let expected = check_revision(&current, request.expected_revision)?;
            let next = restore_completed_item(&current)?;
            update_item_at_revision(&tx, &next, expected)?;
            insert_command(
                &tx,
                &request.command_id,
                request.command.kind(),
                &hash,
                Some(item_id),
                None,
            )?;
            CommitEffect {
                applied: true,
                undo: None,
                payment_id: None,
                item_id: Some(item_id.clone()),
            }
        }
    };

    tx.commit().map_err(db_err)?;
    Ok(effect)
}

/// Reads the persisted last-used type (Bill before the first item).
pub fn last_used_type(conn: &Connection) -> CoreResult<ItemType> {
    Ok(get_preference(conn, "last_used_type")?
        .and_then(|value| ItemType::from_db(&value).ok())
        .unwrap_or(ItemType::Bill))
}

/// Helper used by backup/restore and tests to read every payment record.
pub fn all_payment_records(conn: &Connection) -> CoreResult<Vec<PaymentRecord>> {
    load_payments(conn, None)
}

/// Helper used by tests to count persisted commands.
#[cfg(test)]
fn command_count(conn: &Connection) -> i64 {
    conn.query_row("SELECT COUNT(*) FROM commands", [], |row| row.get(0))
        .unwrap()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{InstallmentInput, ItemDraft, ItemPatch};
    use tempfile::tempdir;

    fn d(y: i32, m: i32, day: i32) -> CivilDate {
        CivilDate::new(y, m, day).unwrap()
    }

    fn draft(name: &str, amount: &str, due: CivilDate, item_type: ItemType) -> ItemDraft {
        ItemDraft {
            name: name.into(),
            amount_input: amount.into(),
            due_date: due,
            item_type,
            repeat_rule: RepeatRule::Monthly,
            installments: None,
            amount_mode: None,
        }
    }

    fn add_request(
        command_id: &str,
        item_id: &str,
        draft: ItemDraft,
        today: CivilDate,
    ) -> CommitRequest {
        CommitRequest {
            command: Command::AddItem { draft },
            command_id: command_id.into(),
            new_item_id: Some(item_id.into()),
            new_payment_id: None,
            expected_revision: None,
            today,
        }
    }

    fn pay_request(
        command_id: &str,
        payment_id: &str,
        item_id: &str,
        amount: Option<&str>,
        expected_revision: i64,
        today: CivilDate,
    ) -> CommitRequest {
        CommitRequest {
            command: Command::MarkPaid {
                item_id: item_id.into(),
                amount_input: amount.map(str::to_string),
                command_id: Some(command_id.into()),
            },
            command_id: command_id.into(),
            new_item_id: None,
            new_payment_id: Some(payment_id.into()),
            expected_revision: Some(expected_revision),
            today,
        }
    }

    fn setup() -> Connection {
        open_database(":memory:").unwrap()
    }

    #[test]
    fn migration_creates_schema_and_is_idempotent() {
        let mut conn = Connection::open_in_memory().unwrap();
        migrate(&mut conn).unwrap();
        let version: i64 = conn
            .query_row("PRAGMA user_version", [], |r| r.get(0))
            .unwrap();
        assert_eq!(version, SCHEMA_VERSION);
        assert_eq!(version, 2);
        migrate(&mut conn).unwrap();
        let tables: i64 = conn
            .query_row(
                "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name IN ('items','payments','commands','preferences')",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(tables, 4);
        let columns: i64 = conn
            .query_row(
                "SELECT COUNT(*) FROM pragma_table_info('items') WHERE name = 'deleted_at'",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(columns, 1);
    }

    #[test]
    fn migration_v1_to_v2_adds_deleted_at_without_losing_items() {
        let mut conn = Connection::open_in_memory().unwrap();
        conn.execute_batch(MIGRATION_1).unwrap();
        conn.pragma_update(None, "user_version", 1_i64).unwrap();
        conn.execute(
            "INSERT INTO items (id, name, item_type, amount_cents, full_amount_cents, due_date,
                 repeat_rule, anchor_day, installments_paid, installments_total, amount_mode,
                 amount_is_estimate, archived, deleted, revision)
             VALUES ('i1','Rent','bill',10000,10000,'2027-01-06','monthly',6,NULL,NULL,
                 'estimate',0,0,0,1)",
            [],
        )
        .unwrap();
        migrate(&mut conn).unwrap();
        let item = load_item(&conn, "i1").unwrap().unwrap();
        assert_eq!(item.name, "Rent");
        assert_eq!(item.deleted_at, None);
        let version: i64 = conn
            .query_row("PRAGMA user_version", [], |r| r.get(0))
            .unwrap();
        assert_eq!(version, 2);
    }

    #[test]
    fn migration_refuses_a_newer_database() {
        let mut conn = Connection::open_in_memory().unwrap();
        conn.pragma_update(None, "user_version", 99_i64).unwrap();
        let err = migrate(&mut conn).unwrap_err();
        assert!(matches!(err, CoreError::Storage { .. }));
    }

    #[test]
    fn file_database_persists_and_migrates_on_reopen() {
        let dir = tempdir().unwrap();
        let path = dir.path().join("duedash.db");
        let path_str = path.to_str().unwrap();
        {
            let mut conn = open_database(path_str).unwrap();
            commit_request(
                &mut conn,
                &add_request(
                    "c1",
                    "i1",
                    draft("Rent", "100", d(2027, 1, 6), ItemType::Bill),
                    d(2027, 1, 1),
                ),
            )
            .unwrap();
        }
        let conn = open_database(path_str).unwrap();
        let version: i64 = conn
            .query_row("PRAGMA user_version", [], |r| r.get(0))
            .unwrap();
        assert_eq!(version, SCHEMA_VERSION);
        let item = load_item(&conn, "i1").unwrap().unwrap();
        assert_eq!(item.name, "Rent");
        assert_eq!(item.revision, 1);
    }

    #[test]
    fn add_update_and_last_used_type_round_trip() {
        let mut conn = setup();
        let today = d(2027, 1, 1);
        let effect = commit_request(
            &mut conn,
            &add_request(
                "c1",
                "i1",
                draft("Rent", "₱1,500.00", d(2027, 1, 6), ItemType::Bill),
                today,
            ),
        )
        .unwrap();
        assert!(effect.applied);
        let item = load_item(&conn, "i1").unwrap().unwrap();
        assert_eq!(item.amount_cents, 150_000);
        assert_eq!(item.amount_mode, AmountMode::Estimate);
        assert_eq!(item.revision, 1);
        assert_eq!(last_used_type(&conn).unwrap(), ItemType::Bill);
        assert_eq!(
            suggest(&conn, "Groceries").unwrap().item_type,
            ItemType::Bill
        );

        let patch = ItemPatch {
            name: Some("Apartment Rent".into()),
            amount_input: Some("1600".into()),
            item_type: Some(ItemType::Loan),
            ..Default::default()
        };
        let req = CommitRequest {
            command: Command::UpdateItem {
                item_id: "i1".into(),
                patch,
            },
            command_id: "c2".into(),
            new_item_id: None,
            new_payment_id: None,
            expected_revision: Some(1),
            today,
        };
        commit_request(&mut conn, &req).unwrap();
        let item = load_item(&conn, "i1").unwrap().unwrap();
        assert_eq!(item.name, "Apartment Rent");
        assert_eq!(item.amount_cents, 160_000);
        assert_eq!(item.revision, 2);
        assert_eq!(item.item_type, ItemType::Loan);
        // old mode (Estimate) was the default for Bill and follows the new Loan default (Fixed)
        assert_eq!(item.amount_mode, AmountMode::Fixed);
    }

    #[test]
    fn double_tap_same_command_records_one_payment() {
        let mut conn = setup();
        let today = d(2027, 1, 6);
        commit_request(
            &mut conn,
            &add_request(
                "add",
                "i1",
                draft("Rent", "15000", today, ItemType::Bill),
                today,
            ),
        )
        .unwrap();
        let req = pay_request("tap", "p1", "i1", None, 1, today);
        let first = commit_request(&mut conn, &req).unwrap();
        let second = commit_request(&mut conn, &req).unwrap();
        assert!(first.applied);
        assert!(!second.applied);
        assert!(second.undo.is_none());
        let payments = all_payment_records(&conn).unwrap();
        assert_eq!(payments.len(), 1);
        let item = load_item(&conn, "i1").unwrap().unwrap();
        assert_eq!(item.revision, 2);
        assert_eq!(item.due_date, d(2027, 2, 6));
    }

    #[test]
    fn double_tap_with_different_commands_and_same_revision_records_one_payment() {
        let mut conn = setup();
        let today = d(2027, 1, 6);
        commit_request(
            &mut conn,
            &add_request(
                "add",
                "i1",
                draft("Rent", "15000", today, ItemType::Bill),
                today,
            ),
        )
        .unwrap();
        let first = pay_request("tap-a", "p-a", "i1", None, 1, today);
        let second = pay_request("tap-b", "p-b", "i1", None, 1, today);
        commit_request(&mut conn, &first).unwrap();
        let err = commit_request(&mut conn, &second).unwrap_err();
        assert!(matches!(err, CoreError::Stale { .. }));
        assert_eq!(all_payment_records(&conn).unwrap().len(), 1);
        assert_eq!(load_item(&conn, "i1").unwrap().unwrap().revision, 2);
        assert_eq!(command_count(&conn), 2); // add + first tap only
    }

    #[test]
    fn concurrent_connections_double_tap_is_serialized_by_revision_and_transaction() {
        let dir = tempdir().unwrap();
        let path = dir.path().join("concurrent.db");
        let path_str = path.to_str().unwrap();
        let today = d(2027, 1, 6);
        {
            let mut conn = open_database(path_str).unwrap();
            commit_request(
                &mut conn,
                &add_request(
                    "add",
                    "i1",
                    draft("Rent", "15000", today, ItemType::Bill),
                    today,
                ),
            )
            .unwrap();
        }
        let mut a = open_database(path_str).unwrap();
        let mut b = open_database(path_str).unwrap();
        let req_a = pay_request("tap-a", "p-a", "i1", None, 1, today);
        let req_b = pay_request("tap-b", "p-b", "i1", None, 1, today);
        let res_a = commit_request(&mut a, &req_a);
        let res_b = commit_request(&mut b, &req_b);
        assert!(res_a.is_ok());
        assert!(matches!(res_b, Err(CoreError::Stale { .. })));
        assert_eq!(all_payment_records(&a).unwrap().len(), 1);
        assert_eq!(
            load_item(&a, "i1").unwrap().unwrap().due_date,
            d(2027, 2, 6)
        );
    }

    #[test]
    fn repeated_command_id_with_different_payload_is_a_conflict() {
        let mut conn = setup();
        let today = d(2027, 1, 6);
        commit_request(
            &mut conn,
            &add_request(
                "add",
                "i1",
                draft("Rent", "15000", today, ItemType::Bill),
                today,
            ),
        )
        .unwrap();
        commit_request(
            &mut conn,
            &pay_request("same-id", "p1", "i1", None, 1, today),
        )
        .unwrap();
        // Different payload (partial amount) reusing the same command ID must not pay again.
        let other = pay_request("same-id", "p2", "i1", Some("100"), 2, today);
        let err = commit_request(&mut conn, &other).unwrap_err();
        assert!(matches!(err, CoreError::Conflict { .. }));
        assert_eq!(all_payment_records(&conn).unwrap().len(), 1);
        assert_eq!(
            load_item(&conn, "i1").unwrap().unwrap().due_date,
            d(2027, 2, 6)
        );
    }

    #[test]
    fn duplicate_command_id_with_different_payload_hash_for_same_kind_is_conflict() {
        let mut conn = setup();
        let today = d(2027, 1, 6);
        commit_request(
            &mut conn,
            &add_request(
                "add",
                "i1",
                draft("Rent", "15000", today, ItemType::Bill),
                today,
            ),
        )
        .unwrap();
        commit_request(
            &mut conn,
            &pay_request("same-id", "p1", "i1", Some("100"), 1, today),
        )
        .unwrap();
        let other = pay_request("same-id", "p2", "i1", Some("200"), 2, today);
        assert!(matches!(
            commit_request(&mut conn, &other),
            Err(CoreError::Conflict { .. })
        ));
        assert_eq!(all_payment_records(&conn).unwrap().len(), 1);
    }

    #[test]
    fn partial_payment_persists_remainder_without_advancing_and_undo_restores() {
        let mut conn = setup();
        let today = d(2027, 1, 6);
        commit_request(
            &mut conn,
            &add_request(
                "add",
                "i1",
                draft("Rent", "1000", d(2027, 1, 25), ItemType::Loan),
                today,
            ),
        )
        .unwrap();
        let partial = pay_request("partial", "p1", "i1", Some("400"), 1, today);
        let effect = commit_request(&mut conn, &partial).unwrap();
        assert_eq!(
            effect.undo.as_ref().unwrap().payment_id.as_deref(),
            Some("p1")
        );
        let item = load_item(&conn, "i1").unwrap().unwrap();
        assert_eq!(item.amount_cents, 60_000);
        assert_eq!(item.due_date, d(2027, 1, 25));
        assert_eq!(item.revision, 2);
        let payment = all_payment_records(&conn).unwrap().remove(0);
        assert_eq!(payment.kind, PaymentKind::Partial);

        let undo = CommitRequest {
            command: Command::UndoPayment {
                payment_id: "p1".into(),
            },
            command_id: "undo".into(),
            new_item_id: None,
            new_payment_id: None,
            expected_revision: Some(2),
            today,
        };
        commit_request(&mut conn, &undo).unwrap();
        let item = load_item(&conn, "i1").unwrap().unwrap();
        assert_eq!(item.amount_cents, 100_000);
        assert_eq!(item.due_date, d(2027, 1, 25));
        assert_eq!(item.revision, 3);
        assert!(all_payment_records(&conn).unwrap()[0].undone);
    }

    #[test]
    fn pay_then_undo_restores_identical_state_and_only_latest_payment_is_undoable() {
        let mut conn = setup();
        let today = d(2027, 1, 6);
        commit_request(
            &mut conn,
            &add_request(
                "add",
                "i1",
                draft("Electric", "1234.56", d(2027, 1, 31), ItemType::Bill),
                today,
            ),
        )
        .unwrap();
        let original = load_item(&conn, "i1").unwrap().unwrap();

        commit_request(&mut conn, &pay_request("pay1", "p1", "i1", None, 1, today)).unwrap();
        let after_first = load_item(&conn, "i1").unwrap().unwrap();
        assert_eq!(after_first.due_date, d(2027, 2, 28));
        assert!(after_first.amount_is_estimate);

        // Make a second payment (partial is enough) to get two payments.
        commit_request(
            &mut conn,
            &pay_request("pay2", "p2", "i1", Some("100"), 2, today),
        )
        .unwrap();
        // Trying to undo the older payment is rejected.
        let old_undo = CommitRequest {
            command: Command::UndoPayment {
                payment_id: "p1".into(),
            },
            command_id: "undo-old".into(),
            new_item_id: None,
            new_payment_id: None,
            expected_revision: Some(3),
            today,
        };
        assert!(matches!(
            commit_request(&mut conn, &old_undo),
            Err(CoreError::Conflict { .. })
        ));

        // Undo the latest (partial) restores state after first full payment.
        let undo2 = CommitRequest {
            command: Command::UndoPayment {
                payment_id: "p2".into(),
            },
            command_id: "undo2".into(),
            new_item_id: None,
            new_payment_id: None,
            expected_revision: Some(3),
            today,
        };
        commit_request(&mut conn, &undo2).unwrap();
        let restored = load_item(&conn, "i1").unwrap().unwrap();
        let mut expected_after_first = after_first.clone();
        expected_after_first.revision = 4;
        assert_eq!(restored, expected_after_first);

        // Now p1 is the latest non-undone payment and can be undone back to the original.
        let undo1 = CommitRequest {
            command: Command::UndoPayment {
                payment_id: "p1".into(),
            },
            command_id: "undo1".into(),
            new_item_id: None,
            new_payment_id: None,
            expected_revision: Some(4),
            today,
        };
        commit_request(&mut conn, &undo1).unwrap();
        let restored = load_item(&conn, "i1").unwrap().unwrap();
        let mut expected = original;
        expected.revision = 5;
        assert_eq!(restored, expected);

        // Both payments remain in history, marked undone.
        let history = list_history(&conn, Some("i1".into())).unwrap();
        assert_eq!(history.total_count, 2);
        assert!(history.payments.iter().all(|p| p.undone && !p.can_undo));
        // Undoing the same payment again is rejected.
        let repeat = CommitRequest {
            command: Command::UndoPayment {
                payment_id: "p1".into(),
            },
            command_id: "undo1-again".into(),
            new_item_id: None,
            new_payment_id: None,
            expected_revision: Some(5),
            today,
        };
        assert!(matches!(
            commit_request(&mut conn, &repeat),
            Err(CoreError::Conflict { .. })
        ));
    }

    #[test]
    fn final_installment_archives_and_undo_returns_it() {
        let mut conn = setup();
        let today = d(2027, 1, 20);
        let mut car_draft = draft("Car Loan", "20000", d(2027, 1, 25), ItemType::Loan);
        car_draft.installments = Some(InstallmentInput {
            paid: 35,
            total: 36,
        });
        commit_request(&mut conn, &add_request("add", "car", car_draft, today)).unwrap();
        commit_request(&mut conn, &pay_request("pay", "p", "car", None, 1, today)).unwrap();
        let item = load_item(&conn, "car").unwrap().unwrap();
        assert_eq!(item.installments_paid, Some(36));
        assert!(item.archived);
        let details = get_item_details(&conn, "car", today).unwrap();
        assert!(details.payments[0].can_undo);

        let undo = CommitRequest {
            command: Command::UndoPayment {
                payment_id: "p".into(),
            },
            command_id: "undo".into(),
            new_item_id: None,
            new_payment_id: None,
            expected_revision: Some(2),
            today,
        };
        commit_request(&mut conn, &undo).unwrap();
        let item = load_item(&conn, "car").unwrap().unwrap();
        assert_eq!(item.installments_paid, Some(35));
        assert!(!item.archived);
        assert_eq!(item.due_date, d(2027, 1, 25));
    }

    #[test]
    fn delete_and_undo_delete_are_soft_and_keep_payments() {
        let mut conn = setup();
        let today = d(2027, 1, 6);
        commit_request(
            &mut conn,
            &add_request(
                "add",
                "i1",
                draft("Rent", "100", today, ItemType::Bill),
                today,
            ),
        )
        .unwrap();
        commit_request(&mut conn, &pay_request("pay", "p1", "i1", None, 1, today)).unwrap();
        let delete = CommitRequest {
            command: Command::DeleteItem {
                item_id: "i1".into(),
            },
            command_id: "del".into(),
            new_item_id: None,
            new_payment_id: None,
            expected_revision: Some(2),
            today,
        };
        let effect = commit_request(&mut conn, &delete).unwrap();
        assert_eq!(effect.undo.as_ref().unwrap().item_id.as_deref(), Some("i1"));
        let item = load_item(&conn, "i1").unwrap().unwrap();
        assert!(item.deleted);
        assert_eq!(item.revision, 3);
        assert!(get_item_details(&conn, "i1", today).is_err());
        let history = list_history(&conn, None).unwrap();
        assert_eq!(history.total_count, 1);
        assert!(!history.payments[0].can_undo);

        let undo = CommitRequest {
            command: Command::UndoDelete {
                item_id: "i1".into(),
            },
            command_id: "undel".into(),
            new_item_id: None,
            new_payment_id: None,
            expected_revision: Some(3),
            today,
        };
        commit_request(&mut conn, &undo).unwrap();
        let item = load_item(&conn, "i1").unwrap().unwrap();
        assert!(!item.deleted);
        assert_eq!(item.revision, 4);
        let history = list_history(&conn, None).unwrap();
        assert!(history.payments[0].can_undo);
    }

    #[test]
    fn failed_command_rolls_back_every_row_and_command() {
        let mut conn = setup();
        let today = d(2027, 1, 6);
        commit_request(
            &mut conn,
            &add_request(
                "add",
                "i1",
                draft("Rent", "100", today, ItemType::Bill),
                today,
            ),
        )
        .unwrap();
        // Overpayment is rejected inside the transaction before any write is committed.
        let bad = pay_request("bad", "p1", "i1", Some("100.01"), 1, today);
        assert!(matches!(
            commit_request(&mut conn, &bad),
            Err(CoreError::Validation { .. })
        ));
        assert_eq!(all_payment_records(&conn).unwrap().len(), 0);
        assert_eq!(load_item(&conn, "i1").unwrap().unwrap().revision, 1);
        assert_eq!(command_count(&conn), 1);

        // A failed update (empty name) must not overwrite anything either.
        let bad_update = CommitRequest {
            command: Command::UpdateItem {
                item_id: "i1".into(),
                patch: ItemPatch {
                    name: Some("   ".into()),
                    ..Default::default()
                },
            },
            command_id: "bad-update".into(),
            new_item_id: None,
            new_payment_id: None,
            expected_revision: Some(1),
            today,
        };
        assert!(matches!(
            commit_request(&mut conn, &bad_update),
            Err(CoreError::Validation { .. })
        ));
        assert_eq!(load_item(&conn, "i1").unwrap().unwrap().name, "Rent");
        assert_eq!(command_count(&conn), 1);
    }

    #[test]
    fn history_is_newest_first_and_item_details_disclose_mode_and_repeat() {
        let mut conn = setup();
        let today = d(2027, 1, 6);
        let mut monthly = draft("Rent", "100", d(2027, 1, 31), ItemType::Bill);
        monthly.repeat_rule = RepeatRule::Monthly;
        commit_request(&mut conn, &add_request("add", "i1", monthly, today)).unwrap();
        commit_request(
            &mut conn,
            &pay_request("p1", "pay1", "i1", Some("40"), 1, today),
        )
        .unwrap();
        commit_request(
            &mut conn,
            &pay_request("p2", "pay2", "i1", Some("60"), 2, today),
        )
        .unwrap();
        let history = list_history(&conn, None).unwrap();
        assert_eq!(history.payments.len(), 2);
        assert_eq!(history.payments[0].id, "pay2");
        assert!(history.payments[0].can_undo);
        assert!(!history.payments[1].can_undo);
        assert_eq!(history.payments[0].kind_label, "Full payment");
        assert_eq!(history.payments[1].kind_label, "Partial payment");

        let details = get_item_details(&conn, "i1", today).unwrap();
        assert!(details.repeat_detail.contains("day 31"));
        assert!(details.amount_mode_detail.contains("Estimate"));
        assert_eq!(details.payments.len(), 2);
    }

    #[test]
    fn card_number_in_added_name_is_masked_before_storage_and_snapshot() {
        let mut conn = setup();
        let today = d(2027, 1, 6);
        commit_request(
            &mut conn,
            &add_request(
                "add",
                "i1",
                draft("Card 4111 1111 1111 9876", "100", today, ItemType::Credit),
                today,
            ),
        )
        .unwrap();
        assert_eq!(load_item(&conn, "i1").unwrap().unwrap().name, "Card ••9876");
        commit_request(&mut conn, &pay_request("pay", "p1", "i1", None, 1, today)).unwrap();
        let before = serde_json::to_string(&all_payment_records(&conn).unwrap()[0].before).unwrap();
        assert!(!before.contains("4111"));
        let dumped: String = conn
            .query_row(
                "SELECT group_concat(item_before, '') FROM payments",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert!(!dumped.contains("4111"));
    }
}
