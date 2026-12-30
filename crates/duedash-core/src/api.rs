use std::collections::VecDeque;
use std::sync::Mutex;

use rusqlite::Connection;
use uuid::Uuid;

use crate::command::{Command, Failure, UndoOffer};
use crate::date::CivilDate;
use crate::error::{CoreError, CoreResult};
use crate::model::{Item, RepeatRule, Suggestion, build_item, suggest_from_name};
use crate::search::{
    PaletteResponse, RecentActionKind, build_palette, load_recent_actions, recent_action_for,
    store_recent_action,
};
use crate::store::{
    CommitRequest, commit_request, get_item_details, last_used_type, list_history, load_all_items,
    load_payment, open_database, purge_deleted,
};
use crate::transition::{
    apply_payment, apply_undo_payment, payment_amount, restore_completed_item,
};
use crate::view::{
    AgendaEntry, HistoryPage, HomeQuery, HomeView, ItemDetails, RecentlyDeletedPage, ReminderEvent,
    agenda_entries, build_home, recently_deleted_rows, reminder_events,
};

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct PendingView {
    /// Opaque token passed to `commit` after the predicted view has been painted.
    pub token: String,
    pub view: HomeView,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct CommitOutcome {
    /// Authoritative projection after the commit, still including any later optimistic
    /// overlays that have not committed yet. On failure the failed overlay is gone.
    pub view: HomeView,
    pub undo: Option<UndoOffer>,
    /// The payment created (or the original payment on an idempotent replay) for a
    /// MarkPaid command. Present even when no fresh UndoOffer is returned.
    pub payment_id: Option<String>,
    /// Item touched by the committed command (used by the UI to highlight an undo).
    pub item_id: Option<String>,
    /// Present when the write failed and the optimistic view was rolled back.
    pub failure: Option<Failure>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum QuickDateAction {
    PlusMonth,
    PlusWeek,
    AnchorDay,
}

/// Date-sheet quick chips. Calendar math stays in the core; the picker only displays the
/// returned date. `AnchorDay` jumps to the next occurrence of the item's saved anchor on
/// or after `today` (monthly/once: day of month; weekly: weekday; yearly: month/day).
#[uniffi::export]
pub fn quick_date(
    action: QuickDateAction,
    current_date: CivilDate,
    anchor_day: i64,
    repeat_rule: RepeatRule,
    today: CivilDate,
) -> CoreResult<CivilDate> {
    current_date.validate()?;
    today.validate()?;
    match action {
        QuickDateAction::PlusMonth => {
            let anchor = if repeat_rule == RepeatRule::Weekly || repeat_rule == RepeatRule::Once {
                i64::from(current_date.day)
            } else {
                anchor_day
            };
            current_date.add_months_anchored(1, anchor)
        }
        QuickDateAction::PlusWeek => current_date.add_days(7),
        QuickDateAction::AnchorDay => match repeat_rule {
            RepeatRule::Weekly => today.next_weekday_on_or_after(anchor_day),
            RepeatRule::Yearly => {
                today.next_yearly_anchor_on_or_after(current_date.month, anchor_day)
            }
            RepeatRule::Monthly | RepeatRule::Once => {
                today.next_monthly_anchor_on_or_after(anchor_day)
            }
        },
    }
}

struct Pending {
    token: String,
    request: CommitRequest,
}

struct Session {
    conn: Connection,
    query: HomeQuery,
    pending: VecDeque<Pending>,
}

/// The app-scoped core object. It owns the SQLite connection, the current query and a
/// queue of optimistic commands. `submit` predicts a view using the same Rust transitions
/// as `commit`; Kotlin paints it immediately and calls `commit` asynchronously.
#[derive(uniffi::Object)]
pub struct DueDash {
    session: Mutex<Session>,
}

#[uniffi::export]
impl DueDash {
    #[uniffi::constructor]
    pub fn new(db_path: String) -> CoreResult<Self> {
        let conn = open_database(&db_path)?;
        let default_today = CivilDate::new(2000, 1, 1).expect("static date is valid");
        Ok(Self {
            session: Mutex::new(Session {
                conn,
                query: HomeQuery::new(default_today, crate::model::TypeFilter::All),
                pending: VecDeque::new(),
            }),
        })
    }

    /// Sets the current local date and type filter, returning the projected home view.
    pub fn set_query(&self, query: HomeQuery) -> CoreResult<HomeView> {
        query.today.validate()?;
        let mut session = self.lock()?;
        let today = query.today;
        session.query = query;
        purge_deleted(&mut session.conn, today)?;
        session.view()
    }

    /// Returns the current projection for the existing query (authoritative + pending).
    pub fn refresh(&self) -> CoreResult<HomeView> {
        let mut session = self.lock()?;
        let today = session.query.today;
        purge_deleted(&mut session.conn, today)?;
        session.view()
    }

    /// Soft-deleted items still inside the 30-day restorable window.
    pub fn recently_deleted(&self) -> CoreResult<RecentlyDeletedPage> {
        let mut session = self.lock()?;
        let today = session.query.today;
        purge_deleted(&mut session.conn, today)?;
        let items = session.items_with_pending()?;
        Ok(recently_deleted_rows(&items, today))
    }

    /// Upcoming/overdue active dues ordered by due date then name, for the home widget.
    /// `limit` caps the returned rows (for example 3 for the widget).
    pub fn agenda(&self, today: CivilDate, limit: Option<i64>) -> CoreResult<Vec<AgendaEntry>> {
        today.validate()?;
        let session = self.lock()?;
        let items = session.items_with_pending()?;
        Ok(agenda_entries(&items, today, limit))
    }

    /// Reminder triggers (3 days before and on the due date) at or after `today` for
    /// all active dues with a positive balance, sorted earliest first.
    pub fn reminder_events(&self, today: CivilDate) -> CoreResult<Vec<ReminderEvent>> {
        today.validate()?;
        let session = self.lock()?;
        let items = session.items_with_pending()?;
        Ok(reminder_events(&items, today))
    }

    /// Predicts the result of a command without writing. The predicted view is painted
    /// immediately; the returned token must be committed in submission order.
    pub fn submit(&self, command: Command) -> CoreResult<PendingView> {
        let mut session = self.lock()?;
        let today = session.query.today;
        let mut items = session.items_with_pending()?;

        if let Command::MarkPaid { item_id, .. } = &command
            && session
                .pending
                .iter()
                .any(|p| matches!(&p.request.command, Command::MarkPaid { item_id: pending_id, .. } if pending_id == item_id))
        {
            return Err(CoreError::conflict("That payment is already being saved."));
        }

        let target_item: Option<String> = match &command {
            Command::AddItem { .. } => None,
            Command::UndoPayment { payment_id } => {
                let payment = load_payment(&session.conn, payment_id)?
                    .ok_or_else(|| CoreError::not_found("That payment no longer exists."))?;
                Some(payment.item_id)
            }
            other => other.target_item_id().map(str::to_string),
        };
        let expected_revision = target_item.as_ref().and_then(|item_id| {
            items
                .iter()
                .find(|item| &item.id == item_id)
                .map(|item| item.revision)
        });

        let command_id = command
            .request_id()
            .map(str::to_string)
            .unwrap_or_else(|| Uuid::new_v4().to_string());
        let new_item_id = match &command {
            Command::AddItem { .. } => Some(Uuid::new_v4().to_string()),
            _ => None,
        };
        let new_payment_id = match &command {
            Command::MarkPaid { .. } => Some(Uuid::new_v4().to_string()),
            _ => None,
        };
        let token = Uuid::new_v4().to_string();
        let request = CommitRequest {
            command,
            command_id,
            new_item_id,
            new_payment_id,
            expected_revision,
            today,
        };

        // Validate and predict with the exact pure transition. A validation error here
        // never enters the queue and never changes the view.
        simulate_command(&session.conn, &mut items, &request)?;
        session.pending.push_back(Pending {
            token: token.clone(),
            request,
        });
        let view = build_home(&items, &session.query)?;
        Ok(PendingView { token, view })
    }

    /// Commits the oldest pending command (matching `token`). Never throws for a domain
    /// or storage failure during the write: instead the failed overlay is dropped, the
    /// view is rebuilt, and `failure` explains the rollback to show to the user.
    pub fn commit(&self, token: String) -> CoreResult<CommitOutcome> {
        let mut session = self.lock()?;
        let front_token = session
            .pending
            .front()
            .map(|p| p.token.clone())
            .ok_or_else(|| CoreError::conflict("There is no change waiting to be saved."))?;
        if front_token != token {
            return Err(CoreError::conflict(
                "Save changes in the order they were made.",
            ));
        }
        let pending = session
            .pending
            .pop_front()
            .ok_or_else(|| CoreError::storage("Pending queue changed unexpectedly."))?;
        let result = commit_request(&mut session.conn, &pending.request);
        match result {
            Ok(effect) => {
                let view = session.view()?;
                Ok(CommitOutcome {
                    view,
                    undo: effect.undo,
                    payment_id: effect.payment_id,
                    item_id: effect.item_id,
                    failure: None,
                })
            }
            Err(error) => {
                let view = session.view()?;
                Ok(CommitOutcome {
                    view,
                    undo: None,
                    payment_id: None,
                    item_id: None,
                    failure: Some(Failure::from(&error)),
                })
            }
        }
    }

    /// Drops a pending optimistic overlay without writing it.
    pub fn discard(&self, token: String) -> CoreResult<HomeView> {
        let mut session = self.lock()?;
        session.pending.retain(|p| p.token != token);
        session.view()
    }

    /// Inline disclosure: full history, repeat rule and amount-mode explanation for an item.
    pub fn item_details(&self, item_id: String) -> CoreResult<ItemDetails> {
        let session = self.lock()?;
        get_item_details(&session.conn, &item_id, session.query.today)
    }

    /// Payment history, newest first. Pass `item_id = None` for all items.
    pub fn history(&self, item_id: Option<String>) -> CoreResult<HistoryPage> {
        let session = self.lock()?;
        list_history(&session.conn, item_id)
    }

    /// Suggests a type and repeat from the name. Type defaults to the last used type.
    pub fn suggest(&self, name: String) -> CoreResult<Suggestion> {
        let session = self.lock()?;
        Ok(suggest_from_name(&name, last_used_type(&session.conn)?))
    }

    /// Ranks item matches / parses palette commands for the search palette.
    pub fn search(&self, query: String) -> CoreResult<PaletteResponse> {
        let session = self.lock()?;
        let today = session.query.today;
        let items = session.items_with_pending()?;
        let recent = load_recent_actions(&session.conn)?;
        build_palette(&items, today, &query, recent)
    }

    /// Remembers a successfully completed palette/app action for the empty palette state.
    pub fn record_recent_action(
        &self,
        kind: RecentActionKind,
        item_id: Option<String>,
    ) -> CoreResult<()> {
        let session = self.lock()?;
        let today = session.query.today;
        let item = match item_id {
            Some(id) => session
                .items_with_pending()?
                .into_iter()
                .find(|item| item.id == id),
            None => None,
        };
        if let Some(action) = recent_action_for(kind, item.as_ref(), today) {
            store_recent_action(&session.conn, &action)?;
        }
        Ok(())
    }

    /// Parses and validates a sheet CSV without writing; shown before Import is confirmed.
    pub fn preview_import(&self, csv_text: String) -> CoreResult<crate::import::ImportPreview> {
        crate::import::preview(&csv_text)
    }

    /// Appends valid rows from the CSV in one transaction, then returns the refreshed view
    /// and the list of skipped rows.
    pub fn commit_import(&self, csv_text: String) -> CoreResult<crate::import::ImportOutcome> {
        let mut session = self.lock()?;
        if !session.pending.is_empty() {
            return Err(CoreError::conflict(
                "Finish saving your changes before importing.",
            ));
        }
        let result = crate::import::commit_import(&mut session.conn, &csv_text)?;
        let view = session.view()?;
        Ok(crate::import::ImportOutcome { result, view })
    }

    /// Sheet-compatible CSV of every live item (installments use a `(paid/total)` suffix).
    pub fn export_csv(&self) -> CoreResult<String> {
        let session = self.lock()?;
        crate::import::export_csv(&session.conn)
    }

    /// Checksummed logical JSON backup. Theme and biometric settings stay device-local.
    pub fn export_backup(&self) -> CoreResult<String> {
        let session = self.lock()?;
        crate::backup::export_backup(&session.conn)
    }

    /// Replaces all local data with a validated backup in one transaction. Device-local
    /// theme and biometric lock settings are left untouched.
    pub fn restore_backup(&self, backup: String) -> CoreResult<HomeView> {
        let mut session = self.lock()?;
        if !session.pending.is_empty() {
            return Err(CoreError::conflict(
                "Finish saving your changes before restoring.",
            ));
        }
        let query = session.query.clone();
        crate::backup::restore_and_build_view(&mut session.conn, &backup, &query)
    }
}

impl Session {
    fn view(&self) -> CoreResult<HomeView> {
        let items = self.items_with_pending()?;
        build_home(&items, &self.query)
    }

    /// Loads authoritative items and replays pending overlays on top. Any overlay that no
    /// longer applies (for example because an external writer changed its target) is
    /// skipped; its commit will fail its revision check and be reported then.
    fn items_with_pending(&self) -> CoreResult<Vec<Item>> {
        let mut items = load_all_items(&self.conn)?;
        for pending in &self.pending {
            let mut branch = items.clone();
            if simulate_command(&self.conn, &mut branch, &pending.request).is_ok() {
                items = branch;
            }
        }
        Ok(items)
    }
}

impl DueDash {
    fn lock(&self) -> CoreResult<std::sync::MutexGuard<'_, Session>> {
        self.session
            .lock()
            .map_err(|_| CoreError::storage("Core state is temporarily unavailable."))
    }

    #[cfg(test)]
    fn in_memory() -> Self {
        Self::new(":memory:".into()).unwrap()
    }
}

/// Pure in-memory application of a write request. Used both to predict optimistic views
/// and to replay overlays on top of fresh authoritative data. It never writes.
fn simulate_command(
    conn: &Connection,
    items: &mut Vec<Item>,
    request: &CommitRequest,
) -> CoreResult<()> {
    let index_of = |items: &[Item], id: &str| items.iter().position(|item| item.id == id);
    match &request.command {
        Command::AddItem { draft } => {
            let item_id = request
                .new_item_id
                .clone()
                .ok_or_else(|| CoreError::storage("Missing new item ID."))?;
            let mut item = build_item(item_id, draft)?;
            item.revision = 1;
            items.push(item);
        }
        Command::UpdateItem { item_id, patch } => {
            let index = index_of(items, item_id)
                .ok_or_else(|| CoreError::not_found("That item no longer exists."))?;
            let current = items[index].clone();
            if current.deleted {
                return Err(CoreError::not_found("That item no longer exists."));
            }
            let mut next = current.patched(patch, request.today)?;
            next.revision = current.revision + 1;
            items[index] = next;
        }
        Command::MarkPaid {
            item_id,
            amount_input,
            ..
        } => {
            let index = index_of(items, item_id)
                .ok_or_else(|| CoreError::not_found("That item no longer exists."))?;
            let current = items[index].clone();
            let payment_id = request
                .new_payment_id
                .clone()
                .ok_or_else(|| CoreError::storage("Missing new payment ID."))?;
            let amount = payment_amount(&current, amount_input.as_deref())?;
            let (next, _) = apply_payment(
                &current,
                payment_id,
                amount,
                request.today,
                request.command_id.clone(),
            )?;
            items[index] = next;
        }
        Command::UndoPayment { payment_id } => {
            let payment = load_payment(conn, payment_id)?
                .ok_or_else(|| CoreError::not_found("That payment no longer exists."))?;
            if payment.undone {
                return Err(CoreError::conflict("That payment was already undone."));
            }
            let index = index_of(items, &payment.item_id)
                .ok_or_else(|| CoreError::not_found("That item no longer exists."))?;
            let current = items[index].clone();
            if current.deleted {
                return Err(CoreError::conflict(
                    "Restore that item before undoing its payment.",
                ));
            }
            items[index] = apply_undo_payment(&current, &payment.before)?;
        }
        Command::DeleteItem { item_id } => {
            let index = index_of(items, item_id)
                .ok_or_else(|| CoreError::not_found("That item no longer exists."))?;
            let current = items[index].clone();
            if current.deleted {
                return Err(CoreError::not_found("That item no longer exists."));
            }
            let mut next = current.clone();
            next.deleted = true;
            next.deleted_at = Some(request.today);
            next.revision = current.revision + 1;
            items[index] = next;
        }
        Command::UndoDelete { item_id } => {
            let index = index_of(items, item_id)
                .ok_or_else(|| CoreError::not_found("That item no longer exists."))?;
            let current = items[index].clone();
            if !current.deleted {
                return Err(CoreError::conflict("That item is not deleted."));
            }
            let mut next = current.clone();
            next.deleted = false;
            next.deleted_at = None;
            next.revision = current.revision + 1;
            items[index] = next;
        }
        Command::RestoreCompleted { item_id } => {
            let index = index_of(items, item_id)
                .ok_or_else(|| CoreError::not_found("That item no longer exists."))?;
            let current = items[index].clone();
            if current.deleted {
                return Err(CoreError::not_found("That item no longer exists."));
            }
            items[index] = restore_completed_item(&current)?;
        }
    }
    Ok(())
}

/// Convenience for tests and platform background receivers: the current last-used type.
#[cfg(test)]
fn debug_counts(core: &DueDash) -> (usize, usize) {
    let session = core.lock().unwrap();
    (
        load_all_items(&session.conn).unwrap().len(),
        crate::store::all_payment_records(&session.conn)
            .unwrap()
            .len(),
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::command::Command;
    use crate::model::{
        InstallmentInput, InstallmentUpdate, ItemPatch, ItemType, RepeatRule, SectionKind,
        TypeFilter,
    };

    fn d(y: i32, m: i32, day: i32) -> CivilDate {
        CivilDate::new(y, m, day).unwrap()
    }

    fn core_at(today: CivilDate) -> DueDash {
        let core = DueDash::in_memory();
        core.set_query(HomeQuery::new(today, TypeFilter::All))
            .unwrap();
        core
    }

    fn add_rent(core: &DueDash) -> String {
        let pending = core
            .submit(Command::AddItem {
                draft: crate::model::ItemDraft {
                    name: "Rent".into(),
                    amount_input: "15000".into(),
                    due_date: d(2027, 1, 6),
                    item_type: ItemType::Bill,
                    repeat_rule: RepeatRule::Monthly,
                    installments: None,
                    amount_mode: None,
                },
            })
            .unwrap();
        let item_id = pending
            .view
            .sections
            .iter()
            .flat_map(|s| &s.rows)
            .next()
            .unwrap()
            .item
            .id
            .clone();
        let outcome = core.commit(pending.token.clone()).unwrap();
        assert!(outcome.failure.is_none());
        item_id
    }

    fn find_row<'a>(view: &'a HomeView, item_id: &str) -> &'a crate::view::RowView {
        view.sections
            .iter()
            .flat_map(|s| &s.rows)
            .find(|r| r.item.id == item_id)
            .expect("item row in view")
    }

    fn rows(view: &HomeView) -> Vec<(String, i64, String, SectionKind)> {
        view.sections
            .iter()
            .flat_map(|section| {
                section.rows.iter().map(move |row| {
                    (
                        row.item.name.clone(),
                        row.item.amount_cents,
                        row.item.due_date.to_iso(),
                        section.section,
                    )
                })
            })
            .collect()
    }

    #[test]
    fn submit_predicts_and_commit_authoritatively_matches_for_add() {
        let core = core_at(d(2027, 1, 1));
        let pending = core
            .submit(Command::AddItem {
                draft: crate::model::ItemDraft {
                    name: "Rent".into(),
                    amount_input: "15000".into(),
                    due_date: d(2027, 1, 6),
                    item_type: ItemType::Bill,
                    repeat_rule: RepeatRule::Monthly,
                    installments: None,
                    amount_mode: None,
                },
            })
            .unwrap();
        assert_eq!(rows(&pending.view).len(), 1);
        // Nothing has been written yet.
        assert_eq!(debug_counts(&core), (0, 0));
        let outcome = core.commit(pending.token).unwrap();
        assert!(outcome.failure.is_none());
        assert_eq!(debug_counts(&core), (1, 0));
        assert_eq!(rows(&outcome.view), rows(&pending.view));
    }

    #[test]
    fn mark_paid_moves_next_due_to_top_and_reorders_view() {
        let core = core_at(d(2027, 1, 20));
        let rent_id = add_rent(&core);
        for (name, amount, due) in [
            ("Internet", "1000", d(2027, 1, 25)),
            ("Car Loan", "20000", d(2027, 1, 28)),
        ] {
            let p = core
                .submit(Command::AddItem {
                    draft: crate::model::ItemDraft {
                        name: name.into(),
                        amount_input: amount.into(),
                        due_date: due,
                        item_type: ItemType::Bill,
                        repeat_rule: RepeatRule::Monthly,
                        installments: None,
                        amount_mode: None,
                    },
                })
                .unwrap();
            core.commit(p.token).unwrap();
        }
        let before = core.refresh().unwrap();
        // Today is 2027-01-20: Rent is overdue and the next two dues are in Due in 7 days.
        assert_eq!(
            before.sections[0]
                .rows
                .iter()
                .map(|r| r.item.name.as_str())
                .collect::<Vec<_>>(),
            vec!["Rent"]
        );
        assert_eq!(
            before.sections[1]
                .rows
                .iter()
                .map(|r| r.item.name.as_str())
                .collect::<Vec<_>>(),
            vec!["Internet"]
        );
        // Jan 20 + 7 days is Jan 27, so the Jan 28 car loan is already in Later.
        assert_eq!(
            before.sections[2]
                .rows
                .iter()
                .map(|r| r.item.name.as_str())
                .collect::<Vec<_>>(),
            vec!["Car Loan"]
        );

        let pending = core
            .submit(Command::MarkPaid {
                item_id: rent_id.clone(),
                amount_input: None,
                command_id: None,
            })
            .unwrap();
        // Optimistic view immediately clears Overdue and moves Rent (now Feb 6) into Later.
        assert!(pending.view.sections[0].rows.is_empty());
        assert_eq!(
            find_row(&pending.view, &rent_id).section,
            SectionKind::Later
        );
        assert_eq!(
            find_row(&pending.view, &rent_id).item.due_date,
            d(2027, 2, 6)
        );
        assert_eq!(
            pending.view.sections[1]
                .rows
                .iter()
                .map(|r| r.item.name.as_str())
                .collect::<Vec<_>>(),
            vec!["Internet"]
        );
        assert_eq!(
            pending.view.sections[2]
                .rows
                .iter()
                .map(|r| r.item.name.as_str())
                .collect::<Vec<_>>(),
            vec!["Car Loan", "Rent"]
        );
        // Active totals still include Rent's carried-forward estimate, but overdue is now zero.
        assert_eq!(pending.view.totals.outstanding_cents, 3_600_000);
        assert_eq!(pending.view.totals.overdue_cents, 0);
        let outcome = core.commit(pending.token).unwrap();
        assert!(outcome.failure.is_none());
        assert_eq!(rows(&outcome.view), rows(&pending.view));
        assert!(outcome.undo.is_some());
    }

    #[test]
    fn double_submit_before_commit_is_rejected_and_records_one_payment() {
        let core = core_at(d(2027, 1, 6));
        let item_id = add_rent(&core);
        let cmd = Command::MarkPaid {
            item_id: item_id.clone(),
            amount_input: None,
            command_id: None,
        };
        let first = core.submit(cmd.clone()).unwrap();
        let second = core.submit(cmd);
        assert!(matches!(second, Err(CoreError::Conflict { .. })));
        let outcome = core.commit(first.token).unwrap();
        assert!(outcome.failure.is_none());
        assert_eq!(debug_counts(&core), (1, 1));
        let moved = find_row(&outcome.view, &item_id);
        assert_eq!(moved.section, SectionKind::Later);
        assert_eq!(moved.item.due_date, d(2027, 2, 6));
    }

    #[test]
    fn two_core_instances_double_tap_only_one_wins() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("double.db");
        let path = path.to_str().unwrap().to_string();
        let a = DueDash::new(path.clone()).unwrap();
        let b = DueDash::new(path).unwrap();
        let today = d(2027, 1, 6);
        a.set_query(HomeQuery::new(today, TypeFilter::All)).unwrap();
        b.set_query(HomeQuery::new(today, TypeFilter::All)).unwrap();
        add_rent(&a);
        let view = a.refresh().unwrap();
        let item = view.sections[1].rows[0].item.clone();
        let pa = a
            .submit(Command::MarkPaid {
                item_id: item.id.clone(),
                amount_input: None,
                command_id: None,
            })
            .unwrap();
        let pb = b
            .submit(Command::MarkPaid {
                item_id: item.id,
                amount_input: None,
                command_id: None,
            })
            .unwrap();
        let oa = a.commit(pa.token).unwrap();
        assert!(oa.failure.is_none());
        let ob = b.commit(pb.token).unwrap();
        assert!(ob.failure.is_some());
        assert_eq!(ob.failure.unwrap().kind, "stale");
        let history = a.history(None).unwrap();
        assert_eq!(history.total_count, 1);
        // The losing overlay has been removed and the rebuilt view shows the winning state.
        assert_eq!(a.refresh().unwrap().totals.outstanding_cents, 1_500_000);
    }

    #[test]
    fn pay_then_optimistic_undo_via_snackbar_restores_identical_projection() {
        let core = core_at(d(2027, 1, 20));
        let rent_id = add_rent(&core);
        let before = core.refresh().unwrap();
        let item = find_row(&before, &rent_id).item.clone();
        let paid = core
            .submit(Command::MarkPaid {
                item_id: item.id.clone(),
                amount_input: None,
                command_id: None,
            })
            .unwrap();
        let paid_outcome = core.commit(paid.token).unwrap();
        let undo_offer = paid_outcome.undo.clone().unwrap();
        let payment_id = undo_offer.payment_id.clone().unwrap();

        let undo = core.submit(Command::UndoPayment { payment_id }).unwrap();
        let optimistic = rows(&undo.view);
        let outcome = core.commit(undo.token).unwrap();
        assert!(outcome.failure.is_none());
        assert_eq!(rows(&outcome.view), optimistic);
        // Domain row matches pre-payment state apart from the concurrency revision.
        let restored = outcome
            .view
            .sections
            .iter()
            .flat_map(|s| &s.rows)
            .find(|r| r.item.id == item.id)
            .unwrap();
        assert_eq!(restored.item.due_date, item.due_date);
        assert_eq!(restored.item.amount_cents, item.amount_cents);
        assert_eq!(restored.item.installments_paid, item.installments_paid);
        assert_eq!(restored.item.archived, item.archived);
        assert_eq!(restored.item.amount_is_estimate, item.amount_is_estimate);
        assert_eq!(restored.item.name, item.name);
    }

    #[test]
    fn submit_validation_error_does_not_change_view_or_queue() {
        let core = core_at(d(2027, 1, 6));
        let before = core.refresh().unwrap();
        let err = core
            .submit(Command::AddItem {
                draft: crate::model::ItemDraft {
                    name: "  ".into(),
                    amount_input: "100".into(),
                    due_date: d(2027, 1, 6),
                    item_type: ItemType::Bill,
                    repeat_rule: RepeatRule::Monthly,
                    installments: None,
                    amount_mode: None,
                },
            })
            .unwrap_err();
        assert!(matches!(err, CoreError::Validation { .. }));
        assert_eq!(rows(&core.refresh().unwrap()), rows(&before));
        let outcome = core.commit("nope".into());
        assert!(outcome.is_err());
    }

    #[test]
    fn stacking_two_optimistic_commands_and_rebasing_after_failure() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("rebase.db");
        let path = path.to_str().unwrap().to_string();
        let core = DueDash::new(path.clone()).unwrap();
        let today = d(2027, 1, 6);
        core.set_query(HomeQuery::new(today, TypeFilter::All))
            .unwrap();
        let item_id = add_rent(&core);

        // First overlay is valid in this session. A second writer changes the item in the DB
        // before this session commits, so the first commit loses its revision check.
        let pending_pay = core
            .submit(Command::MarkPaid {
                item_id: item_id.clone(),
                amount_input: None,
                command_id: None,
            })
            .unwrap();
        let pending_name = core
            .submit(Command::UpdateItem {
                item_id: item_id.clone(),
                patch: ItemPatch {
                    name: Some("Apartment".into()),
                    ..Default::default()
                },
            })
            .unwrap();
        assert_eq!(
            find_row(&pending_name.view, &item_id).item.due_date,
            d(2027, 2, 6)
        );
        assert_eq!(
            find_row(&pending_name.view, &item_id).item.name,
            "Apartment"
        );

        // Simulate an external writer by committing through a second connection while the
        // first session still has pending overlays.
        let mut other = open_database(&path).unwrap();
        let external = commit_request(
            &mut other,
            &CommitRequest {
                command: Command::UpdateItem {
                    item_id: item_id.clone(),
                    patch: ItemPatch {
                        name: Some("Rent (external)".into()),
                        ..Default::default()
                    },
                },
                command_id: "external".into(),
                new_item_id: None,
                new_payment_id: None,
                expected_revision: Some(1),
                today,
            },
        )
        .unwrap();
        assert!(external.applied);
        // A second external edit advances the revision again.
        let external2 = commit_request(
            &mut other,
            &CommitRequest {
                command: Command::UpdateItem {
                    item_id: item_id.clone(),
                    patch: ItemPatch {
                        name: Some("Rent (external 2)".into()),
                        ..Default::default()
                    },
                },
                command_id: "external-2".into(),
                new_item_id: None,
                new_payment_id: None,
                expected_revision: Some(2),
                today,
            },
        )
        .unwrap();
        assert!(external2.applied);

        let failed = core.commit(pending_pay.token).unwrap();
        assert!(failed.failure.is_some());
        assert_eq!(failed.failure.unwrap().kind, "stale");
        // The second overlay still shows its optimistic rename, but its expected revision is
        // stale too; committing it fails and rolls the rename back to the external state.
        let second = core.commit(pending_name.token).unwrap();
        assert!(second.failure.is_some());
        let final_view = core.refresh().unwrap();
        let final_row = find_row(&final_view, &item_id);
        assert_eq!(final_row.item.name, "Rent (external 2)");
        assert_eq!(final_row.item.due_date, d(2027, 1, 6));
        assert_eq!(a_history(&core), 0);
    }

    fn a_history(core: &DueDash) -> i64 {
        core.history(None).unwrap().total_count
    }

    #[test]
    fn discard_removes_optimistic_overlay_without_writing() {
        let core = core_at(d(2027, 1, 6));
        let rent_id = add_rent(&core);
        let item = find_row(&core.refresh().unwrap(), &rent_id).item.clone();
        let before = rows(&core.refresh().unwrap());
        let pending = core
            .submit(Command::DeleteItem { item_id: item.id })
            .unwrap();
        assert!(rows(&pending.view).is_empty());
        let view = core.discard(pending.token).unwrap();
        assert_eq!(rows(&view), before);
        assert_eq!(debug_counts(&core), (1, 0));
    }

    #[test]
    fn update_validate_and_undo_delete_flow_through_session() {
        let core = core_at(d(2027, 1, 6));
        let rent_id = add_rent(&core);
        let item = find_row(&core.refresh().unwrap(), &rent_id).item.clone();
        let renamed = core
            .submit(Command::UpdateItem {
                item_id: item.id.clone(),
                patch: ItemPatch {
                    name: Some("Apartment".into()),
                    ..Default::default()
                },
            })
            .unwrap();
        let outcome = core.commit(renamed.token).unwrap();
        let row = outcome
            .view
            .sections
            .iter()
            .flat_map(|s| &s.rows)
            .find(|r| r.item.id == item.id)
            .unwrap();
        assert_eq!(row.item.name, "Apartment");

        let deleted = core
            .submit(Command::DeleteItem {
                item_id: item.id.clone(),
            })
            .unwrap();
        let outcome = core.commit(deleted.token).unwrap();
        assert_eq!(
            outcome.undo.as_ref().unwrap().item_id.as_deref(),
            Some(item.id.as_str())
        );
        let restored = core
            .submit(Command::UndoDelete {
                item_id: item.id.clone(),
            })
            .unwrap();
        let outcome = core.commit(restored.token).unwrap();
        let row = outcome
            .view
            .sections
            .iter()
            .flat_map(|s| &s.rows)
            .find(|r| r.item.id == item.id)
            .unwrap();
        assert_eq!(row.item.name, "Apartment");
        assert!(!row.item.deleted);
    }

    #[test]
    fn date_quick_actions_use_core_calendar_math() {
        assert_eq!(
            quick_date(
                QuickDateAction::PlusMonth,
                d(2027, 1, 31),
                31,
                RepeatRule::Monthly,
                d(2027, 1, 1)
            )
            .unwrap(),
            d(2027, 2, 28)
        );
        assert_eq!(
            quick_date(
                QuickDateAction::PlusMonth,
                d(2028, 1, 31),
                31,
                RepeatRule::Monthly,
                d(2028, 1, 1)
            )
            .unwrap(),
            d(2028, 2, 29)
        );
        assert_eq!(
            quick_date(
                QuickDateAction::PlusWeek,
                d(2027, 1, 31),
                31,
                RepeatRule::Monthly,
                d(2027, 1, 1)
            )
            .unwrap(),
            d(2027, 2, 7)
        );
        assert_eq!(
            quick_date(
                QuickDateAction::AnchorDay,
                d(2027, 1, 10),
                31,
                RepeatRule::Monthly,
                d(2027, 2, 10)
            )
            .unwrap(),
            d(2027, 2, 28)
        );
        assert_eq!(
            quick_date(
                QuickDateAction::AnchorDay,
                d(2027, 1, 10),
                31,
                RepeatRule::Monthly,
                d(2027, 2, 28)
            )
            .unwrap(),
            d(2027, 2, 28)
        );
        assert_eq!(
            quick_date(
                QuickDateAction::AnchorDay,
                d(2027, 1, 4),
                5,
                RepeatRule::Weekly,
                d(2027, 1, 6)
            )
            .unwrap(),
            d(2027, 1, 8)
        );
        assert_eq!(
            quick_date(
                QuickDateAction::AnchorDay,
                d(2028, 2, 29),
                29,
                RepeatRule::Yearly,
                d(2029, 3, 1)
            )
            .unwrap(),
            d(2030, 2, 28)
        );
    }

    #[test]
    fn suggestions_default_to_last_used_type_after_first_add() {
        let core = core_at(d(2027, 1, 6));
        assert_eq!(
            core.suggest("Groceries".into()).unwrap().item_type,
            ItemType::Bill
        );
        let p = core
            .submit(Command::AddItem {
                draft: crate::model::ItemDraft {
                    name: "Car Loan".into(),
                    amount_input: "100".into(),
                    due_date: d(2027, 1, 6),
                    item_type: ItemType::Loan,
                    repeat_rule: RepeatRule::Monthly,
                    installments: Some(InstallmentInput { paid: 1, total: 2 }),
                    amount_mode: None,
                },
            })
            .unwrap();
        core.commit(p.token).unwrap();
        let suggestion = core.suggest("Groceries".into()).unwrap();
        assert_eq!(suggestion.item_type, ItemType::Loan);
        assert_eq!(suggestion.repeat_rule, RepeatRule::Monthly);
        assert_eq!(
            core.suggest("Weekly rent".into()).unwrap().item_type,
            ItemType::Bill
        );
        assert_eq!(
            core.suggest("Weekly rent".into()).unwrap().repeat_rule,
            RepeatRule::Weekly
        );
    }

    #[test]
    fn item_details_and_history_reflect_committed_state() {
        let core = core_at(d(2027, 1, 20));
        let rent_id = add_rent(&core);
        let item = find_row(&core.refresh().unwrap(), &rent_id).item.clone();
        let pay = core
            .submit(Command::MarkPaid {
                item_id: item.id.clone(),
                amount_input: Some("5000".into()),
                command_id: None,
            })
            .unwrap();
        let outcome = core.commit(pay.token).unwrap();
        let row = outcome
            .view
            .sections
            .iter()
            .flat_map(|s| &s.rows)
            .find(|r| r.item.id == item.id)
            .unwrap();
        assert_eq!(row.item.amount_cents, 1_000_000);
        assert_eq!(row.item.due_date, d(2027, 1, 6));

        let details = core.item_details(item.id.clone()).unwrap();
        assert_eq!(details.payments.len(), 1);
        assert!(details.payments[0].can_undo);
        assert!(details.repeat_detail.contains("day 6"));
        assert!(details.amount_mode_detail.contains("Estimate"));
        let history = core.history(None).unwrap();
        assert_eq!(history.total_count, 1);
        assert_eq!(history.payments[0].item_name, "Rent");
    }

    #[test]
    fn changing_installment_progress_through_update_archives_and_reopens() {
        let core = core_at(d(2027, 1, 20));
        let rent_id = add_rent(&core);
        let item = find_row(&core.refresh().unwrap(), &rent_id).item.clone();
        let set = core
            .submit(Command::UpdateItem {
                item_id: item.id.clone(),
                patch: ItemPatch {
                    installments: Some(InstallmentUpdate::Set(InstallmentInput {
                        paid: 1,
                        total: 1,
                    })),
                    ..Default::default()
                },
            })
            .unwrap();
        let outcome = core.commit(set.token).unwrap();
        let row = outcome
            .view
            .sections
            .iter()
            .flat_map(|s| &s.rows)
            .find(|r| r.item.id == item.id)
            .unwrap();
        assert!(row.item.archived);
        assert_eq!(row.section, SectionKind::Completed);
    }

    #[test]
    fn restore_completed_reopens_once_and_installment_items() {
        let core = core_at(d(2027, 1, 20));
        let once = core
            .submit(Command::AddItem {
                draft: crate::model::ItemDraft {
                    name: "Repair".into(),
                    amount_input: "500".into(),
                    due_date: d(2027, 1, 6),
                    item_type: ItemType::Bill,
                    repeat_rule: RepeatRule::Once,
                    installments: None,
                    amount_mode: None,
                },
            })
            .unwrap();
        let once_id = once
            .view
            .sections
            .iter()
            .flat_map(|s| &s.rows)
            .find(|r| r.item.name == "Repair")
            .unwrap()
            .item
            .id
            .clone();
        core.commit(once.token).unwrap();
        let paid = core
            .submit(Command::MarkPaid {
                item_id: once_id.clone(),
                amount_input: None,
                command_id: None,
            })
            .unwrap();
        let paid_outcome = core.commit(paid.token).unwrap();
        assert!(find_row(&paid_outcome.view, &once_id).item.archived);

        // The optimistic overlay and the committed state both reopen the item.
        let restore = core
            .submit(Command::RestoreCompleted {
                item_id: once_id.clone(),
            })
            .unwrap();
        let predicted = find_row(&restore.view, &once_id);
        assert!(!predicted.item.archived);
        assert_eq!(predicted.item.amount_cents, 50_000);
        assert!(predicted.can_pay);
        let outcome = core.commit(restore.token).unwrap();
        assert!(outcome.failure.is_none());
        let reopened = find_row(&outcome.view, &once_id);
        assert!(!reopened.item.archived);
        assert!(reopened.can_pay);
        // It can be completed again.
        let paid_again = core
            .submit(Command::MarkPaid {
                item_id: once_id.clone(),
                amount_input: None,
                command_id: None,
            })
            .unwrap();
        let paid_again_outcome = core.commit(paid_again.token).unwrap();
        assert!(find_row(&paid_again_outcome.view, &once_id).item.archived);

        let loan = core
            .submit(Command::AddItem {
                draft: crate::model::ItemDraft {
                    name: "Loan".into(),
                    amount_input: "20000".into(),
                    due_date: d(2027, 1, 25),
                    item_type: ItemType::Loan,
                    repeat_rule: RepeatRule::Monthly,
                    installments: Some(InstallmentInput { paid: 2, total: 2 }),
                    amount_mode: None,
                },
            })
            .unwrap();
        let loan_id = loan
            .view
            .sections
            .iter()
            .flat_map(|s| &s.rows)
            .find(|r| r.item.name == "Loan")
            .unwrap()
            .item
            .id
            .clone();
        core.commit(loan.token).unwrap();
        let restore_loan = core
            .submit(Command::RestoreCompleted {
                item_id: loan_id.clone(),
            })
            .unwrap();
        let outcome = core.commit(restore_loan.token).unwrap();
        let loan_row = find_row(&outcome.view, &loan_id);
        assert!(!loan_row.item.archived);
        assert_eq!(loan_row.item.installments_paid, Some(1));
        assert_eq!(loan_row.item.installments_total, Some(2));

        // Restoring a live item is rejected before it enters the pending queue.
        let err = core
            .submit(Command::RestoreCompleted { item_id: loan_id })
            .unwrap_err();
        assert!(err.to_string().contains("not completed"));
    }

    #[test]
    fn import_export_backup_restore_flow_through_session() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("flow.db");
        let path = path.to_str().unwrap().to_string();
        let core = DueDash::new(path).unwrap();
        core.set_query(HomeQuery::new(d(2027, 1, 20), TypeFilter::All))
            .unwrap();

        let csv = "Name,Amount,Due Date,Type\nRent,15000,1/6/2027,Bill\nCar Loan (31/36),20000,1/25/2027,Loan\nBroken,oops,1/1/2027,Bill\n";
        let preview = core.preview_import(csv.into()).unwrap();
        assert_eq!(preview.valid_count, 2);
        assert_eq!(preview.invalid_count, 1);
        assert_eq!(core.refresh().unwrap().totals.active_count, 0);

        let outcome = core.commit_import(csv.into()).unwrap();
        assert_eq!(outcome.result.imported_count, 2);
        assert_eq!(outcome.result.skipped_count, 1);
        assert_eq!(outcome.view.totals.outstanding_cents, 3_500_000);
        assert_eq!(outcome.view.totals.overdue_cents, 1_500_000);

        let item_id = outcome
            .view
            .sections
            .iter()
            .flat_map(|s| &s.rows)
            .find(|row| row.item.name == "Car Loan")
            .unwrap()
            .item
            .id
            .clone();
        let paid = core
            .submit(Command::MarkPaid {
                item_id: item_id.clone(),
                amount_input: None,
                command_id: None,
            })
            .unwrap();
        let paid_outcome = core.commit(paid.token).unwrap();
        assert!(paid_outcome.failure.is_none());
        assert_eq!(paid_outcome.view.totals.outstanding_cents, 3_500_000);

        let exported_csv = core.export_csv().unwrap();
        assert!(exported_csv.contains("Car Loan (32/36)"));
        assert_eq!(core.preview_import(exported_csv).unwrap().valid_count, 2);

        let backup = core.export_backup().unwrap();
        let summary = crate::backup::inspect_backup(&backup).unwrap();
        assert_eq!(summary.items_count, 2);
        assert_eq!(summary.payments_count, 1);

        let other_path_dir = tempfile::tempdir().unwrap();
        let other_path = other_path_dir.path().join("other.db");
        let other_path = other_path.to_str().unwrap().to_string();
        let other = DueDash::new(other_path).unwrap();
        other
            .set_query(HomeQuery::new(d(2027, 1, 20), TypeFilter::All))
            .unwrap();
        // Persistent query is set before restore and must be reused.
        let view = other.restore_backup(backup.clone()).unwrap();
        assert_eq!(view.totals.outstanding_cents, 3_500_000);
        assert!(
            view.sections
                .iter()
                .flat_map(|s| &s.rows)
                .any(|row| row.item.name == "Car Loan" && row.item.installments_paid == Some(32))
        );
        assert_eq!(other.history(None).unwrap().total_count, 1);

        // A second restore of the same backup is deterministic and matches.
        let view_again = other.restore_backup(backup).unwrap();
        assert_eq!(view_again, view);

        // Malformed backup leaves the current data untouched.
        let err = other
            .restore_backup("{\"format\":\"duedash-backup\"}".into())
            .unwrap_err();
        assert!(matches!(err, CoreError::Restore { .. }));
        assert_eq!(other.refresh().unwrap().totals.outstanding_cents, 3_500_000);
        let _ = core.export_backup().unwrap();
    }

    #[test]
    fn soft_delete_survives_reopen_and_recently_deleted_purges_after_30_days() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("retention.db");
        let path = path.to_str().unwrap().to_string();
        let today = d(2027, 1, 1);
        let (item_id, payment_id) = {
            let core = DueDash::new(path.clone()).unwrap();
            core.set_query(HomeQuery::new(today, TypeFilter::All))
                .unwrap();
            let id = add_rent(&core);
            let paid = core
                .submit(Command::MarkPaid {
                    item_id: id.clone(),
                    amount_input: None,
                    command_id: None,
                })
                .unwrap();
            core.commit(paid.token).unwrap();
            let deleted = core
                .submit(Command::DeleteItem {
                    item_id: id.clone(),
                })
                .unwrap();
            let outcome = core.commit(deleted.token).unwrap();
            assert_eq!(
                outcome.undo.as_ref().unwrap().item_id.as_deref(),
                Some(id.as_str())
            );
            assert!(outcome.view.sections.iter().all(|s| s.rows.is_empty()));
            let payment_id = core
                .history(None)
                .unwrap()
                .payments
                .first()
                .unwrap()
                .id
                .clone();
            (id, payment_id)
        };

        // Reopen the same SQLite file (process death) on day 9: the tombstone remains
        // and the payment is still in history but not undoable while deleted.
        let core = DueDash::new(path.clone()).unwrap();
        core.set_query(HomeQuery::new(d(2027, 1, 10), TypeFilter::All))
            .unwrap();
        let deleted = core.recently_deleted().unwrap();
        assert_eq!(deleted.rows.len(), 1);
        assert_eq!(deleted.rows[0].item_id, item_id);
        assert_eq!(deleted.rows[0].deleted_on, today);
        assert_eq!(deleted.rows[0].days_left, 21);
        assert!(deleted.rows[0].can_restore);
        let history = core.history(None).unwrap();
        assert_eq!(history.total_count, 1);
        assert!(!history.payments[0].can_undo);
        assert_eq!(history.payments[0].id, payment_id);

        // Restore from the recent list brings the row back with its history intact.
        let restore = core
            .submit(Command::UndoDelete {
                item_id: item_id.clone(),
            })
            .unwrap();
        let restored = core.commit(restore.token).unwrap();
        assert!(restored.failure.is_none());
        assert!(core.recently_deleted().unwrap().rows.is_empty());
        assert_eq!(restored.view.totals.outstanding_cents, 1_500_000);
        assert!(core.history(None).unwrap().payments[0].can_undo);

        // Delete again; day 30 is still inside the window, day 31 purges item + payments.
        let delete_again = core
            .submit(Command::DeleteItem {
                item_id: item_id.clone(),
            })
            .unwrap();
        core.commit(delete_again.token).unwrap();
        core.set_query(HomeQuery::new(d(2027, 2, 8), TypeFilter::All))
            .unwrap();
        assert_eq!(core.recently_deleted().unwrap().rows.len(), 1);
        core.set_query(HomeQuery::new(d(2027, 2, 9), TypeFilter::All))
            .unwrap();
        assert!(core.recently_deleted().unwrap().rows.is_empty());
        assert_eq!(debug_counts(&core), (0, 0));
    }

    #[test]
    fn restore_deleted_row_returns_to_its_sorted_place() {
        let core = core_at(d(2027, 1, 20));
        let rent_id = add_rent(&core);
        for (name, amount, due) in [
            ("Internet", "1000", d(2027, 1, 8)),
            ("Car Loan", "20000", d(2027, 1, 28)),
        ] {
            let p = core
                .submit(Command::AddItem {
                    draft: crate::model::ItemDraft {
                        name: name.into(),
                        amount_input: amount.into(),
                        due_date: due,
                        item_type: ItemType::Bill,
                        repeat_rule: RepeatRule::Monthly,
                        installments: None,
                        amount_mode: None,
                    },
                })
                .unwrap();
            core.commit(p.token).unwrap();
        }
        let before = rows(&core.refresh().unwrap());
        let deleted = core
            .submit(Command::DeleteItem {
                item_id: rent_id.clone(),
            })
            .unwrap();
        core.commit(deleted.token).unwrap();
        let restore = core
            .submit(Command::UndoDelete {
                item_id: rent_id.clone(),
            })
            .unwrap();
        let outcome = core.commit(restore.token).unwrap();
        assert_eq!(outcome.item_id.as_deref(), Some(rent_id.as_str()));
        assert_eq!(rows(&outcome.view), before);
    }

    #[test]
    fn import_and_restore_rejected_while_an_optimistic_change_is_pending() {
        let core = core_at(d(2027, 1, 6));
        let rent_id = add_rent(&core);
        let pending = core
            .submit(Command::MarkPaid {
                item_id: rent_id,
                amount_input: None,
                command_id: None,
            })
            .unwrap();
        let csv = "Name,Amount,Due Date,Type\nInternet,1000,1/8/2027,Bill\n";
        assert!(matches!(
            core.commit_import(csv.into()),
            Err(CoreError::Conflict { .. })
        ));
        let backup = core.export_backup().unwrap();
        assert!(matches!(
            core.restore_backup(backup),
            Err(CoreError::Conflict { .. })
        ));
        // The pending overlay is still intact and can commit normally.
        let outcome = core.commit(pending.token).unwrap();
        assert!(outcome.failure.is_none());
        assert_eq!(core.history(None).unwrap().total_count, 1);
    }

    #[test]
    fn palette_search_uses_live_items_and_remembers_recent_actions() {
        let core = core_at(d(2027, 1, 20));
        let rent_id = add_rent(&core);
        let empty = core.search(String::new()).unwrap();
        assert_eq!(empty.overdue.len(), 1);
        assert_eq!(empty.overdue[0].row.item.id, rent_id);

        let pay = core.search("pay Rent".into()).unwrap();
        let command = pay.command.unwrap();
        assert!(command.can_execute);
        assert_eq!(command.target_item_id.as_deref(), Some(rent_id.as_str()));

        core.record_recent_action(crate::search::RecentActionKind::Paid, Some(rent_id.clone()))
            .unwrap();
        let after_pay = core.search(String::new()).unwrap();
        assert_eq!(after_pay.recent_actions.len(), 1);
        assert!(after_pay.recent_actions[0].label.contains("Paid Rent"));
        assert!(after_pay.recent_actions[0].query.starts_with("pay "));

        let pending = core
            .submit(Command::DeleteItem {
                item_id: rent_id.clone(),
            })
            .unwrap();
        core.commit(pending.token).unwrap();
        assert!(core.search("Rent".into()).unwrap().results.is_empty());
    }
}
