use serde::{Deserialize, Serialize};

use crate::error::CoreError;
use crate::model::{ItemDraft, ItemPatch};

/// User intent crossing the bridge. Kotlin never supplies revisions, generated IDs or
/// computed dates; the core session attaches those when a command is submitted.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum Command {
    AddItem {
        draft: ItemDraft,
    },
    UpdateItem {
        item_id: String,
        patch: ItemPatch,
    },
    /// `amount_input = None` settles the full outstanding balance. A value is parsed by
    /// the core: below the balance it is a partial payment, equal to it settles in full.
    MarkPaid {
        item_id: String,
        amount_input: Option<String>,
        /// Optional caller-chosen idempotency key for notification/widget actions.
        command_id: Option<String>,
    },
    UndoPayment {
        payment_id: String,
    },
    DeleteItem {
        item_id: String,
    },
    UndoDelete {
        item_id: String,
    },
    /// Reopens a completed (archived) item so it returns to the active list.
    RestoreCompleted {
        item_id: String,
    },
}

impl Command {
    pub fn kind(&self) -> &'static str {
        match self {
            Self::AddItem { .. } => "add_item",
            Self::UpdateItem { .. } => "update_item",
            Self::MarkPaid { .. } => "mark_paid",
            Self::UndoPayment { .. } => "undo_payment",
            Self::DeleteItem { .. } => "delete_item",
            Self::UndoDelete { .. } => "undo_delete",
            Self::RestoreCompleted { .. } => "restore_completed",
        }
    }

    pub fn target_item_id(&self) -> Option<&str> {
        match self {
            Self::AddItem { .. } => None,
            Self::UpdateItem { item_id, .. }
            | Self::MarkPaid { item_id, .. }
            | Self::DeleteItem { item_id }
            | Self::UndoDelete { item_id }
            | Self::RestoreCompleted { item_id } => Some(item_id),
            Self::UndoPayment { .. } => None,
        }
    }

    pub fn request_id(&self) -> Option<&str> {
        match self {
            Self::MarkPaid { command_id, .. } => command_id.as_deref(),
            _ => None,
        }
    }
}

/// Offers the single-tap Undo action after a successful commit.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct UndoOffer {
    /// Present for a payment undo.
    pub payment_id: Option<String>,
    /// The item affected by the payment or soft delete.
    pub item_id: Option<String>,
    pub message: String,
}

/// A domain/storage error after a failed optimistic commit. Returned inside the outcome so
/// the UI can both roll back to the rebuilt view and display the message.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct Failure {
    pub kind: String,
    pub message: String,
    pub field: Option<String>,
}

impl From<&CoreError> for Failure {
    fn from(error: &CoreError) -> Self {
        let (kind, field) = match error {
            CoreError::Validation { field, .. } => ("validation", Some(field.clone())),
            CoreError::Stale { .. } => ("stale", None),
            CoreError::NotFound { .. } => ("not_found", None),
            CoreError::Conflict { .. } => ("conflict", None),
            CoreError::Parse { .. } => ("parse", None),
            CoreError::Storage { .. } => ("storage", None),
            CoreError::Restore { .. } => ("restore", None),
        };
        Self {
            kind: kind.to_string(),
            message: error.to_string(),
            field,
        }
    }
}
