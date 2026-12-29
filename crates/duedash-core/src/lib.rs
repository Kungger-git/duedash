//! DueDash core — all business rules and storage for the DueDash Android app.

uniffi::setup_scaffolding!();

/// Returns the core library version. Kept tiny while the repository skeleton is verified.
#[uniffi::export]
pub fn core_version() -> String {
    env!("CARGO_PKG_VERSION").to_string()
}
