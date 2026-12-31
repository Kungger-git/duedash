//! Static-library shell around `duedash-core` for iOS. Keeping this in its own crate
//! lets the Android build continue to produce a cdylib while iOS gets a static archive.
pub use duedash_core::*;
