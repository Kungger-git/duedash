//! DueDash core — all business rules, date/money math, persistence and import/export.

pub mod api;
pub mod backup;
pub mod command;
pub mod date;
pub mod error;
pub mod import;
pub mod mask;
pub mod model;
pub mod money;
pub mod search;
pub mod store;
pub mod transition;
pub mod view;

uniffi::setup_scaffolding!();

/// Pure helper exposed so the keypad sheet can validate/format without business logic in Kotlin.
#[uniffi::export]
pub fn format_php(cents: i64) -> String {
    money::format_php(cents)
}

/// Parses user keypad text. Returns centavos or a validation error.
#[uniffi::export]
pub fn parse_amount_text(input: String) -> Result<i64, error::CoreError> {
    money::parse_amount(&input)
}

/// Default amount mode for a new item. The form uses this to show which mode is active
/// while the draft's explicit override stays `None`.
#[uniffi::export]
pub fn default_amount_mode_for(
    item_type: model::ItemType,
    has_installments: bool,
) -> model::AmountMode {
    model::default_amount_mode(has_installments, item_type)
}

/// Anchor day stored for a date/repeat pair (day of month, or ISO weekday for weekly).
#[uniffi::export]
pub fn anchor_day_for(
    due_date: date::CivilDate,
    repeat_rule: model::RepeatRule,
) -> Result<i64, error::CoreError> {
    due_date.validate()?;
    Ok(model::anchor_for(due_date, repeat_rule))
}

/// Human date label used by the form and date picker, identical to row due dates.
#[uniffi::export]
pub fn format_date_long(date: date::CivilDate) -> String {
    date::format_long_date(date)
}

/// Short explanation of an amount mode for the form hint and inline disclosure.
#[uniffi::export]
pub fn amount_mode_hint(mode: model::AmountMode) -> String {
    view::amount_mode_description(mode)
}
