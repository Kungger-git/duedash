use std::collections::HashSet;

use csv::{ReaderBuilder, Terminator, Trim};
use rusqlite::{Connection, TransactionBehavior};
use uuid::Uuid;

use crate::date::{CivilDate, format_long_date};
use crate::error::{CoreError, CoreResult};
use crate::mask::mask_sensitive_digits;
use crate::model::{
    InstallmentInput, Item, ItemDraft, ItemType, RepeatRule, build_item, sanitize_name,
    validate_installments,
};
use crate::money::{amount_input, format_php, parse_amount};
use crate::store::{insert_item, load_all_items};

/// One parsed CSV row. The preview never writes anything; malformed rows are kept in the
/// list with `valid = false` and a human-readable `error` so the user can see exactly
/// which sheet rows will be skipped.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct ImportRow {
    /// 1-based record number in the file (a header row counts as row 1).
    pub row_number: i64,
    pub name: String,
    pub amount_cents: i64,
    pub amount_text: String,
    pub due_date: Option<CivilDate>,
    pub due_date_text: String,
    pub item_type: ItemType,
    pub installments: Option<InstallmentInput>,
    pub valid: bool,
    pub error: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct ImportPreview {
    pub rows: Vec<ImportRow>,
    pub valid_count: i64,
    pub invalid_count: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct ImportFailure {
    pub row_number: i64,
    pub message: String,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct ImportResult {
    pub imported_count: i64,
    pub skipped_count: i64,
    pub errors: Vec<ImportFailure>,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct ImportOutcome {
    pub result: ImportResult,
    pub view: crate::view::HomeView,
}

struct ParsedRow {
    view: ImportRow,
    draft: Option<ItemDraft>,
}

struct ParsedCsv {
    rows: Vec<ParsedRow>,
}

fn row_error(message: impl Into<String>) -> ParsedRow {
    ParsedRow {
        view: ImportRow {
            row_number: 0,
            name: String::new(),
            amount_cents: 0,
            amount_text: "₱0.00".into(),
            due_date: None,
            due_date_text: String::new(),
            item_type: ItemType::Bill,
            installments: None,
            valid: false,
            error: Some(message.into()),
        },
        draft: None,
    }
}

/// A header is recognised when the first three cells name the sheet columns. Data rows
/// are always read positionally as Name, Amount, Due Date, Type.
fn looks_like_header(record: &csv::StringRecord) -> bool {
    if record.len() < 3 {
        return false;
    }
    let cell = |index: usize| record.get(index).unwrap_or("").trim().to_ascii_lowercase();
    cell(0).contains("name") && cell(1).contains("amount") && cell(2).contains("date")
}

/// Splits a trailing `(paid/total)` installment suffix from a sheet name. Parentheses
/// without a slash are left alone so ordinary names like `Fee (monthly)` keep working.
fn split_installment_suffix(raw: &str) -> (String, Option<InstallmentInput>, Option<String>) {
    let trimmed = raw.trim();
    if !trimmed.ends_with(')') {
        return (trimmed.to_string(), None, None);
    }
    let Some(open) = trimmed.rfind('(') else {
        return (trimmed.to_string(), None, None);
    };
    let inside = &trimmed[open + 1..trimmed.len() - 1];
    if !inside.contains('/') {
        return (trimmed.to_string(), None, None);
    }
    let Some((paid_text, total_text)) = inside.split_once('/') else {
        return (
            trimmed.to_string(),
            None,
            Some("Installment suffix should look like (paid/total).".into()),
        );
    };
    let paid_text = paid_text.trim();
    let total_text = total_text.trim();
    if paid_text.is_empty()
        || total_text.is_empty()
        || !paid_text.chars().all(|c| c.is_ascii_digit())
        || !total_text.chars().all(|c| c.is_ascii_digit())
    {
        return (
            trimmed.to_string(),
            None,
            Some("Installment suffix should look like (paid/total).".into()),
        );
    }
    let (Ok(paid), Ok(total)) = (paid_text.parse::<i64>(), total_text.parse::<i64>()) else {
        return (
            trimmed.to_string(),
            None,
            Some("Installment suffix should look like (paid/total).".into()),
        );
    };
    let base = trimmed[..open].trim().to_string();
    if let Err(error) = validate_installments(paid, total) {
        return (
            base,
            None,
            Some(format!("Installment suffix is invalid: {error}")),
        );
    }
    if base.is_empty() {
        return (base, None, Some("Enter a name.".into()));
    }
    (base, Some(InstallmentInput { paid, total }), None)
}

fn parse_type(text: &str) -> CoreResult<ItemType> {
    if text.trim().is_empty() {
        return Ok(ItemType::Bill);
    }
    ItemType::parse(text)
}

fn parse_record(row_number: i64, record: &csv::StringRecord) -> Option<ParsedRow> {
    let fields: Vec<&str> = record.iter().map(str::trim).collect();
    if fields.iter().all(|field| field.is_empty()) {
        return None;
    }
    if fields.len() < 4 {
        let mut row = row_error("Expected 4 columns: Name, Amount, Due Date, Type.");
        row.view.row_number = row_number;
        row.view.name = fields.first().copied().unwrap_or("").to_string();
        return Some(row);
    }
    if fields[4..].iter().any(|field| !field.is_empty()) {
        let mut row = row_error("Expected 4 columns: Name, Amount, Due Date, Type.");
        row.view.row_number = row_number;
        row.view.name = fields[0].to_string();
        return Some(row);
    }

    let mut errors: Vec<String> = Vec::new();
    let raw_name = fields[0];
    let (base_name, installments, suffix_error) = split_installment_suffix(raw_name);
    if let Some(error) = suffix_error {
        errors.push(error);
    }
    let clean_name = match sanitize_name(&base_name) {
        Ok(name) => name,
        Err(error) => {
            errors.push(error.to_string());
            mask_sensitive_digits(base_name.trim())
        }
    };

    let raw_amount = fields[1];
    let (amount_cents, amount_text) = match parse_amount(raw_amount) {
        Ok(cents) => (cents, format_php(cents)),
        Err(error) => {
            errors.push(error.to_string());
            (0, raw_amount.to_string())
        }
    };

    let raw_due = fields[2];
    let (due_date, due_date_text) = match CivilDate::parse_mdy(raw_due) {
        Ok(date) => (Some(date), format_long_date(date)),
        Err(error) => {
            errors.push(error.to_string());
            (None, raw_due.to_string())
        }
    };

    let raw_type = fields[3];
    let item_type = match parse_type(raw_type) {
        Ok(item_type) => item_type,
        Err(error) => {
            errors.push(error.to_string());
            ItemType::Bill
        }
    };

    let mut draft = None;
    let mut final_error = None;
    if errors.is_empty()
        && let Some(due_date) = due_date
    {
        let candidate = ItemDraft {
            name: clean_name.clone(),
            amount_input: amount_input(amount_cents),
            due_date,
            item_type,
            repeat_rule: RepeatRule::Monthly,
            installments: installments.clone(),
            amount_mode: None,
        };
        match build_item("preview".into(), &candidate) {
            Ok(_) => draft = Some(candidate),
            Err(error) => final_error = Some(error.to_string()),
        }
    }

    let error = if !errors.is_empty() {
        Some(errors.join(" "))
    } else {
        final_error
    };

    let valid = error.is_none();
    Some(ParsedRow {
        view: ImportRow {
            row_number,
            name: clean_name,
            amount_cents,
            amount_text,
            due_date,
            due_date_text,
            item_type,
            installments,
            valid,
            error,
        },
        draft: if valid { draft } else { None },
    })
}

fn parse_csv(csv_text: &str) -> CoreResult<ParsedCsv> {
    let mut reader = ReaderBuilder::new()
        .has_headers(false)
        .flexible(true)
        .trim(Trim::All)
        .from_reader(csv_text.as_bytes());
    let mut rows = Vec::new();
    let mut record_index = 0_i64;
    let mut first = true;
    for record in reader.records() {
        let record = record
            .map_err(|error| CoreError::parse(format!("Could not read the CSV file: {error}")))?;
        record_index += 1;
        if first {
            first = false;
            if looks_like_header(&record) {
                continue;
            }
        }
        if let Some(row) = parse_record(record_index, &record) {
            rows.push(row);
        }
    }
    Ok(ParsedCsv { rows })
}

/// Parses and validates the sheet CSV without writing anything. The UI shows this preview
/// before the user confirms the import.
pub fn preview(csv_text: &str) -> CoreResult<ImportPreview> {
    let parsed = parse_csv(csv_text)?;
    let views: Vec<ImportRow> = parsed.rows.iter().map(|row| row.view.clone()).collect();
    let valid_count = views.iter().filter(|row| row.valid).count() as i64;
    let invalid_count = views.len() as i64 - valid_count;
    Ok(ImportPreview {
        rows: views,
        valid_count,
        invalid_count,
    })
}

/// UniFFI entry point for the import preview sheet.
#[uniffi::export]
pub fn preview_csv_import(csv_text: String) -> CoreResult<ImportPreview> {
    preview(&csv_text)
}

/// Appends every valid row in one transaction. Malformed rows are skipped and returned
/// with their row number and message; duplicates are intentionally not removed.
pub fn commit_import(conn: &mut Connection, csv_text: &str) -> CoreResult<ImportResult> {
    let parsed = parse_csv(csv_text)?;
    let mut errors = Vec::new();
    for row in &parsed.rows {
        if let Some(error) = &row.view.error {
            errors.push(ImportFailure {
                row_number: row.view.row_number,
                message: error.clone(),
            });
        }
    }
    let tx = conn
        .transaction_with_behavior(TransactionBehavior::Immediate)
        .map_err(crate::store::db_err)?;
    let mut imported_count = 0_i64;
    for row in &parsed.rows {
        let Some(draft) = &row.draft else {
            continue;
        };
        let mut item = build_item(Uuid::new_v4().to_string(), draft)?;
        item.revision = 1;
        insert_item(&tx, &item)?;
        imported_count += 1;
    }
    tx.commit().map_err(crate::store::db_err)?;
    Ok(ImportResult {
        imported_count,
        skipped_count: errors.len() as i64,
        errors,
    })
}

fn export_sort_key(item: &Item) -> (CivilDate, String, String) {
    (item.due_date, item.name.to_lowercase(), item.id.clone())
}

/// Exports every non-deleted item (including completed ones) as a sheet-compatible CSV.
/// Installment progress is written as a `(paid/total)` suffix so the file round-trips.
pub fn export_csv(conn: &Connection) -> CoreResult<String> {
    let mut items: Vec<Item> = load_all_items(conn)?
        .into_iter()
        .filter(|item| !item.deleted)
        .collect();
    items.sort_by_key(export_sort_key);

    let mut writer = csv::WriterBuilder::new()
        .terminator(Terminator::Any(b'\n'))
        .from_writer(Vec::new());
    writer
        .write_record(["Name", "Amount", "Due Date", "Type"])
        .map_err(|error| CoreError::storage(error.to_string()))?;
    for item in &items {
        let name = match (item.installments_paid, item.installments_total) {
            (Some(paid), Some(total)) => format!("{} ({paid}/{total})", item.name),
            _ => item.name.clone(),
        };
        writer
            .write_record([
                name.as_str(),
                amount_input(item.amount_cents).as_str(),
                item.due_date.to_mdy().as_str(),
                item.item_type.label(),
            ])
            .map_err(|error| CoreError::storage(error.to_string()))?;
    }
    let bytes = writer
        .into_inner()
        .map_err(|error| CoreError::storage(error.to_string()))?;
    String::from_utf8(bytes).map_err(|error| CoreError::storage(error.to_string()))
}

/// Used by backup validation and tests to check that a set of items has unique IDs.
pub(crate) fn ensure_unique_ids<'a>(
    ids: impl Iterator<Item = &'a str>,
    label: &str,
) -> CoreResult<()> {
    let mut seen = HashSet::new();
    for id in ids {
        if !seen.insert(id) {
            return Err(CoreError::restore(format!(
                "The backup contains more than one {label} with the same ID."
            )));
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::command::Command;
    use crate::model::{AmountMode, TypeFilter};
    use crate::store::{CommitRequest, commit_request, load_all_items, load_item, open_database};
    use crate::view::{HomeQuery, build_home};

    fn memory() -> Connection {
        open_database(":memory:").unwrap()
    }

    fn d(y: i32, m: i32, day: i32) -> CivilDate {
        CivilDate::new(y, m, day).unwrap()
    }

    #[test]
    fn preview_parses_sheet_rows_with_currency_commas_and_installments() {
        let csv = "Name,Amount,Due Date,Type\n\
Rent,\"₱15,000.00\",1/6/2027,Bill\n\
Car Loan (31/36),\"₱20,000\",1/25/2027,Loan\n\
Card 4111 1111 1111 9876,500,2/1/2027,Credit\n";
        let preview = preview(csv).unwrap();
        assert_eq!(preview.valid_count, 3);
        assert_eq!(preview.invalid_count, 0);
        assert_eq!(preview.rows.len(), 3);

        let rent = &preview.rows[0];
        assert_eq!(rent.row_number, 2);
        assert_eq!(rent.name, "Rent");
        assert_eq!(rent.amount_cents, 1_500_000);
        assert_eq!(rent.amount_text, "₱15,000.00");
        assert_eq!(rent.due_date, Some(d(2027, 1, 6)));
        assert_eq!(rent.due_date_text, "Jan 6, 2027");
        assert_eq!(rent.item_type, ItemType::Bill);
        assert!(rent.installments.is_none());

        let car = &preview.rows[1];
        assert_eq!(car.name, "Car Loan");
        assert_eq!(
            car.installments,
            Some(InstallmentInput {
                paid: 31,
                total: 36
            })
        );
        assert_eq!(car.item_type, ItemType::Loan);

        // Sensitive digit runs are masked already in the preview.
        assert_eq!(preview.rows[2].name, "Card ••9876");
        assert_eq!(preview.rows[2].item_type, ItemType::Credit);
    }

    #[test]
    fn preview_works_without_header_and_keeps_parentheses_that_are_not_installments() {
        let csv = "Fee (monthly),100,1/31/2027,Bill\n";
        let preview = preview(csv).unwrap();
        assert_eq!(preview.valid_count, 1);
        let row = &preview.rows[0];
        assert_eq!(row.row_number, 1);
        assert_eq!(row.name, "Fee (monthly)");
        assert!(row.installments.is_none());
    }

    #[test]
    fn malformed_rows_are_reported_individually_and_do_not_block_valid_rows() {
        let csv = "Name,Amount,Due Date,Type\n\
,100,1/1/2027,Bill\n\
Good,abc,1/1/2027,Bill\n\
Bad Date,10,2/29/2027,Bill\n\
Bad Type,10,1/1/2027,Other\n\
Bad Installment (36/31),10,1/1/2027,Loan\n\
Bad Installment (x/3),10,1/1/2027,Loan\n\
Valid,\"₱1,234.56\",12/31/2027,Credit\n";
        let preview = preview(csv).unwrap();
        assert_eq!(preview.valid_count, 1);
        assert_eq!(preview.invalid_count, 6);
        assert_eq!(preview.rows.last().unwrap().row_number, 8);
        assert_eq!(preview.rows.last().unwrap().amount_cents, 123_456);
        for row in &preview.rows[..6] {
            assert!(!row.valid);
            assert!(row.error.is_some());
        }
        assert!(
            preview.rows[0]
                .error
                .as_ref()
                .unwrap()
                .contains("Enter a name")
        );
        assert!(
            preview.rows[1]
                .error
                .as_ref()
                .unwrap()
                .contains("peso amount")
        );
        assert!(
            preview.rows[2]
                .error
                .as_ref()
                .unwrap()
                .contains("real date")
        );
        assert!(
            preview.rows[3]
                .error
                .as_ref()
                .unwrap()
                .contains("Unknown type")
        );
        assert!(
            preview.rows[4]
                .error
                .as_ref()
                .unwrap()
                .contains("cannot exceed")
        );
        assert!(
            preview.rows[5]
                .error
                .as_ref()
                .unwrap()
                .contains("paid/total")
        );
    }

    #[test]
    fn wrong_column_count_and_extra_columns_are_reported() {
        let csv = "Only Name,10\nExtra,10,1/1/2027,Bill,Unused\nGood,10,1/1/2027,Bill\n";
        let preview = preview(csv).unwrap();
        assert_eq!(preview.valid_count, 1);
        assert_eq!(preview.invalid_count, 2);
        assert!(
            preview.rows[0]
                .error
                .as_ref()
                .unwrap()
                .contains("4 columns")
        );
        assert!(
            preview.rows[1]
                .error
                .as_ref()
                .unwrap()
                .contains("4 columns")
        );
    }

    #[test]
    fn quoted_names_with_commas_and_blank_lines_parse() {
        let csv = "Name,Amount,Due Date,Type\n\"Internet, Home\",\"1,234.50\",1/5/2027,Bill\n\n";
        let preview = preview(csv).unwrap();
        assert_eq!(preview.rows.len(), 1);
        assert_eq!(preview.rows[0].name, "Internet, Home");
        assert_eq!(preview.rows[0].amount_cents, 123_450);
    }

    #[test]
    fn preview_does_not_write_and_commit_appends_all_valid_rows_without_dedupe() {
        let mut conn = memory();
        let csv = "Name,Amount,Due Date,Type\n\
Rent,15000,1/6/2027,Bill\n\
Rent,15000,1/6/2027,Bill\n\
Car Loan (31/36),20000,1/25/2027,Loan\n\
Broken,oops,1/1/2027,Bill\n";
        let preview = preview(csv).unwrap();
        assert_eq!(preview.valid_count, 3);
        assert_eq!(preview.invalid_count, 1);
        assert!(load_all_items(&conn).unwrap().is_empty());

        let result = commit_import(&mut conn, csv).unwrap();
        assert_eq!(result.imported_count, 3);
        assert_eq!(result.skipped_count, 1);
        assert_eq!(result.errors[0].row_number, 5);
        assert!(result.errors[0].message.contains("peso amount"));

        let items = load_all_items(&conn).unwrap();
        assert_eq!(items.len(), 3);
        // Duplicate sheet rows are both appended.
        assert_eq!(items.iter().filter(|item| item.name == "Rent").count(), 2);
        let car = items.iter().find(|item| item.name == "Car Loan").unwrap();
        assert_eq!(car.installments_paid, Some(31));
        assert_eq!(car.installments_total, Some(36));
        assert_eq!(car.repeat_rule, RepeatRule::Monthly);
        assert_eq!(car.amount_mode, AmountMode::Fixed);
        assert_eq!(car.revision, 1);
        assert_eq!(car.due_date, d(2027, 1, 25));

        let credit = items.iter().find(|item| item.name == "Rent").unwrap();
        assert_eq!(credit.amount_mode, AmountMode::Estimate);
        assert!(!credit.amount_is_estimate);

        // Import does not change the manual entry default type.
        let last = crate::store::last_used_type(&conn).unwrap();
        assert_eq!(last, ItemType::Bill);
    }

    #[test]
    fn import_masks_sensitive_digits_before_storage() {
        let mut conn = memory();
        let csv = "Name,Amount,Due Date,Type\nCard 4111 1111 1111 9876,500,2/1/2027,Credit\n";
        commit_import(&mut conn, csv).unwrap();
        let items = load_all_items(&conn).unwrap();
        assert_eq!(items[0].name, "Card ••9876");
        let dumped: String = conn
            .query_row("SELECT group_concat(name, '') FROM items", [], |row| {
                row.get(0)
            })
            .unwrap();
        assert!(!dumped.contains("4111"));
        assert!(!dumped.contains("9876 "));
    }

    #[test]
    fn import_rolls_back_everything_if_a_write_fails() {
        let mut conn = memory();
        // A missing items table makes the transaction fail after parsing.
        conn.execute_batch("DROP TABLE items").unwrap();
        let csv = "Name,Amount,Due Date,Type\nRent,100,1/1/2027,Bill\n";
        assert!(commit_import(&mut conn, csv).is_err());
        let payments: i64 = conn
            .query_row("SELECT COUNT(*) FROM payments", [], |row| row.get(0))
            .unwrap();
        assert_eq!(payments, 0);
    }

    #[test]
    fn header_only_and_empty_files_are_harmless() {
        let mut conn = memory();
        assert_eq!(preview("").unwrap().rows.len(), 0);
        assert_eq!(
            preview("Name,Amount,Due Date,Type\n").unwrap().rows.len(),
            0
        );
        let result = commit_import(&mut conn, "Name,Amount,Due Date,Type\n").unwrap();
        assert_eq!(result.imported_count, 0);
        assert_eq!(result.skipped_count, 0);
    }

    #[test]
    fn export_round_trips_names_amounts_dates_types_and_installment_suffix() {
        let csv = "Name,Amount,Due Date,Type\n\
Rent,\"₱15,000.00\",1/6/2027,Bill\n\
Car Loan (31/36),\"₱20,000\",1/25/2027,Loan\n\
Card 4111 1111 1111 9876,500,2/1/2027,Credit\n\
Zero,0,3/2/2027,Bill\n";
        let mut source = memory();
        commit_import(&mut source, csv).unwrap();
        let exported = export_csv(&source).unwrap();
        assert!(exported.starts_with("Name,Amount,Due Date,Type\n"));
        assert!(exported.contains("Car Loan (31/36),20000.00,1/25/2027,Loan"));
        assert!(exported.contains("Card ••9876,500.00,2/1/2027,Credit"));
        assert!(exported.contains("Rent,15000.00,1/6/2027,Bill"));
        assert!(exported.contains("Zero,0.00,3/2/2027,Bill"));
        // Currency symbols and masking must never leak into the export.
        assert!(!exported.contains('₱'));
        assert!(!exported.contains("4111"));

        let mut target = memory();
        let result = commit_import(&mut target, &exported).unwrap();
        assert_eq!(result.imported_count, 4);
        assert_eq!(result.skipped_count, 0);

        let original = sorted_items(&load_all_items(&source).unwrap());
        let restored = sorted_items(&load_all_items(&target).unwrap());
        assert_eq!(original.len(), restored.len());
        for (a, b) in original.iter().zip(restored.iter()) {
            assert_eq!(a.name, b.name);
            assert_eq!(a.amount_cents, b.amount_cents);
            assert_eq!(a.due_date, b.due_date);
            assert_eq!(a.item_type, b.item_type);
            assert_eq!(a.installments_paid, b.installments_paid);
            assert_eq!(a.installments_total, b.installments_total);
            assert_eq!(a.amount_mode, b.amount_mode);
            assert_eq!(a.archived, b.archived);
        }
    }

    fn sorted_items(items: &[Item]) -> Vec<Item> {
        let mut sorted = items.to_vec();
        sorted.sort_by_key(export_sort_key);
        sorted
    }

    #[test]
    fn export_excludes_soft_deleted_items_and_csv_with_quotes_round_trips() {
        let mut conn = memory();
        let csv = "Name,Amount,Due Date,Type\n\"Power, \"\"Meralco\"\"\",\"1,234.56\",1/10/2027,Bill\nTemp,10,1/11/2027,Bill\n";
        commit_import(&mut conn, csv).unwrap();
        let temp = load_all_items(&conn)
            .unwrap()
            .into_iter()
            .find(|item| item.name == "Temp")
            .unwrap();
        let delete = CommitRequest {
            command: Command::DeleteItem { item_id: temp.id },
            command_id: "del".into(),
            new_item_id: None,
            new_payment_id: None,
            expected_revision: Some(1),
            today: d(2027, 1, 1),
        };
        commit_request(&mut conn, &delete).unwrap();
        let exported = export_csv(&conn).unwrap();
        assert!(exported.contains("Power"));
        assert!(!exported.contains("Temp"));
        assert_eq!(preview(&exported).unwrap().valid_count, 1);
        assert_eq!(
            preview(&exported).unwrap().rows[0].name,
            "Power, \"Meralco\""
        );
    }

    #[test]
    fn preview_matches_home_view_after_commit() {
        let mut conn = memory();
        let csv = "Name,Amount,Due Date,Type\nRent,15000,1/6/2027,Bill\nCar Loan (31/36),20000,1/25/2027,Loan\nBills,0,1/2/2027,Bill\n";
        commit_import(&mut conn, csv).unwrap();
        let items = load_all_items(&conn).unwrap();
        let view = build_home(&items, &HomeQuery::new(d(2027, 1, 20), TypeFilter::All)).unwrap();
        assert_eq!(view.totals.outstanding_cents, 3_500_000);
        assert_eq!(view.totals.overdue_cents, 1_500_000);
        let _ = load_item(&conn, &items[0].id).unwrap().unwrap();
    }
}
