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
