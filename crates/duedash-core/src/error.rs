use thiserror::Error;

/// Typed errors that cross the UniFFI boundary. Messages are safe to show to the user.
#[derive(Debug, Clone, PartialEq, Eq, Error, uniffi::Error)]
pub enum CoreError {
    #[error("{detail}")]
    Validation { field: String, detail: String },
    #[error("{detail}")]
    Stale { detail: String },
    #[error("{detail}")]
    NotFound { detail: String },
    #[error("{detail}")]
    Conflict { detail: String },
    #[error("{detail}")]
    Parse { detail: String },
    #[error("Could not save your change. {detail}")]
    Storage { detail: String },
    #[error("{detail}")]
    Restore { detail: String },
}

impl CoreError {
    pub fn validation(field: impl Into<String>, detail: impl Into<String>) -> Self {
        Self::Validation {
            field: field.into(),
            detail: detail.into(),
        }
    }

    pub fn stale(detail: impl Into<String>) -> Self {
        Self::Stale {
            detail: detail.into(),
        }
    }

    pub fn not_found(detail: impl Into<String>) -> Self {
        Self::NotFound {
            detail: detail.into(),
        }
    }

    pub fn conflict(detail: impl Into<String>) -> Self {
        Self::Conflict {
            detail: detail.into(),
        }
    }

    pub fn parse(detail: impl Into<String>) -> Self {
        Self::Parse {
            detail: detail.into(),
        }
    }

    pub fn storage(detail: impl Into<String>) -> Self {
        Self::Storage {
            detail: detail.into(),
        }
    }

    pub fn restore(detail: impl Into<String>) -> Self {
        Self::Restore {
            detail: detail.into(),
        }
    }
}

pub type CoreResult<T> = Result<T, CoreError>;
