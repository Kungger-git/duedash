use serde::{Deserialize, Serialize};

use crate::date::CivilDate;
use crate::error::{CoreError, CoreResult};
use crate::mask::mask_sensitive_digits;
use crate::money::{amount_input, format_php, parse_amount};

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum ItemType {
    Credit,
    Bill,
    Loan,
}

impl ItemType {
    pub fn label(self) -> &'static str {
        match self {
            Self::Credit => "Credit",
            Self::Bill => "Bill",
            Self::Loan => "Loan",
        }
    }

    pub fn as_db(self) -> &'static str {
        match self {
            Self::Credit => "credit",
            Self::Bill => "bill",
            Self::Loan => "loan",
        }
    }

    pub fn from_db(value: &str) -> CoreResult<Self> {
        match value {
            "credit" => Ok(Self::Credit),
            "bill" => Ok(Self::Bill),
            "loan" => Ok(Self::Loan),
            other => Err(CoreError::storage(format!("Unknown item type '{other}'."))),
        }
    }

    pub fn parse(input: &str) -> CoreResult<Self> {
        match input.trim().to_ascii_lowercase().as_str() {
            "credit" => Ok(Self::Credit),
            "bill" => Ok(Self::Bill),
            "loan" => Ok(Self::Loan),
            _ => Err(CoreError::parse(format!("Unknown type '{input}'."))),
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum RepeatRule {
    Monthly,
    Weekly,
    Yearly,
    Once,
}

impl RepeatRule {
    pub fn label(self) -> &'static str {
        match self {
            Self::Monthly => "Monthly",
            Self::Weekly => "Weekly",
            Self::Yearly => "Yearly",
            Self::Once => "Once",
        }
    }

    pub fn as_db(self) -> &'static str {
        match self {
            Self::Monthly => "monthly",
            Self::Weekly => "weekly",
            Self::Yearly => "yearly",
            Self::Once => "once",
        }
    }

    pub fn from_db(value: &str) -> CoreResult<Self> {
        match value {
            "monthly" => Ok(Self::Monthly),
            "weekly" => Ok(Self::Weekly),
            "yearly" => Ok(Self::Yearly),
            "once" => Ok(Self::Once),
            other => Err(CoreError::storage(format!(
                "Unknown repeat rule '{other}'."
            ))),
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum AmountMode {
    Fixed,
    Estimate,
    Statement,
}

impl AmountMode {
    pub fn label(self) -> &'static str {
        match self {
            Self::Fixed => "Fixed",
            Self::Estimate => "Estimate",
            Self::Statement => "Statement",
        }
    }

    pub fn description(self) -> &'static str {
        match self {
            Self::Fixed => "Same amount each cycle",
            Self::Estimate => "Last amount carries forward as an estimate",
            Self::Statement => "Resets to zero until the next statement",
        }
    }

    pub fn as_db(self) -> &'static str {
        match self {
            Self::Fixed => "fixed",
            Self::Estimate => "estimate",
            Self::Statement => "statement",
        }
    }

    pub fn from_db(value: &str) -> CoreResult<Self> {
        match value {
            "fixed" => Ok(Self::Fixed),
            "estimate" => Ok(Self::Estimate),
            "statement" => Ok(Self::Statement),
            other => Err(CoreError::storage(format!(
                "Unknown amount mode '{other}'."
            ))),
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum SectionKind {
    Overdue,
    DueSoon,
    Later,
    NothingDue,
    Completed,
}

impl SectionKind {
    pub fn label(self) -> &'static str {
        match self {
            Self::Overdue => "Overdue",
            Self::DueSoon => "Due in 7 days",
            Self::Later => "Later",
            Self::NothingDue => "Nothing due",
            Self::Completed => "Completed",
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Enum)]
pub enum TypeFilter {
    All,
    Credit,
    Bill,
    Loan,
}

impl TypeFilter {
    pub fn matches(self, item_type: ItemType) -> bool {
        match self {
            Self::All => true,
            Self::Credit => item_type == ItemType::Credit,
            Self::Bill => item_type == ItemType::Bill,
            Self::Loan => item_type == ItemType::Loan,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Self::All => "All",
            Self::Credit => "Credit",
            Self::Bill => "Bill",
            Self::Loan => "Loan",
        }
    }
}

/// The complete persisted domain state of one item. Snapshots clone this record.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct Item {
    pub id: String,
    pub name: String,
    pub item_type: ItemType,
    /// Outstanding amount currently due (the remainder after any partial payments).
    pub amount_cents: i64,
    /// The full amount of this cycle before partial payments. Fixed/Estimate modes carry
    /// this amount into the next cycle, so partial payments never shrink installments.
    pub full_amount_cents: i64,
    pub due_date: CivilDate,
    pub repeat_rule: RepeatRule,
    pub anchor_day: i64,
    pub installments_paid: Option<i64>,
    pub installments_total: Option<i64>,
    pub amount_mode: AmountMode,
    pub amount_is_estimate: bool,
    pub archived: bool,
    pub deleted: bool,
    /// Local calendar day the item was soft-deleted. Deleted items stay restorable
    /// for 30 days and are then purged. `None` for live items (and legacy rows).
    #[serde(default)]
    pub deleted_at: Option<CivilDate>,
    #[serde(default)]
    pub revision: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct InstallmentInput {
    pub paid: i64,
    pub total: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ItemDraft {
    pub name: String,
    pub amount_input: String,
    pub due_date: CivilDate,
    pub item_type: ItemType,
    pub repeat_rule: RepeatRule,
    /// `None` keeps installment fields hidden; `Some` enables them.
    pub installments: Option<InstallmentInput>,
    /// `None` chooses the default from installment state and type.
    pub amount_mode: Option<AmountMode>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum InstallmentUpdate {
    Clear,
    Set(InstallmentInput),
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct ItemPatch {
    pub name: Option<String>,
    pub amount_input: Option<String>,
    pub due_date: Option<CivilDate>,
    pub item_type: Option<ItemType>,
    pub repeat_rule: Option<RepeatRule>,
    pub installments: Option<InstallmentUpdate>,
    pub amount_mode: Option<AmountMode>,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct Suggestion {
    pub item_type: ItemType,
    pub repeat_rule: RepeatRule,
}

impl Item {
    pub fn has_installments(&self) -> bool {
        self.installments_paid.is_some() && self.installments_total.is_some()
    }

    pub fn installment_text(&self) -> Option<String> {
        match (self.installments_paid, self.installments_total) {
            (Some(paid), Some(total)) => Some(format!("{paid}/{total}")),
            _ => None,
        }
    }

    pub fn amount_text(&self) -> String {
        let base = format_php(self.amount_cents);
        if self.amount_mode == AmountMode::Estimate && self.amount_is_estimate {
            format!("{base} est.")
        } else {
            base
        }
    }

    pub fn editable_amount_text(&self) -> String {
        amount_input(self.amount_cents)
    }
}

pub fn default_amount_mode(has_installments: bool, item_type: ItemType) -> AmountMode {
    if has_installments {
        return AmountMode::Fixed;
    }
    match item_type {
        ItemType::Credit => AmountMode::Statement,
        ItemType::Bill => AmountMode::Estimate,
        ItemType::Loan => AmountMode::Fixed,
    }
}

pub fn anchor_for(date: CivilDate, repeat: RepeatRule) -> i64 {
    match repeat {
        RepeatRule::Weekly => date.weekday(),
        _ => i64::from(date.day),
    }
}

/// Trims, masks runs of 8+ digits, and bounds the length of a stored name.
pub fn sanitize_name(raw: &str) -> CoreResult<String> {
    let name = mask_sensitive_digits(raw.trim());
    if name.is_empty() {
        return Err(CoreError::validation("name", "Enter a name."));
    }
    if name.chars().count() > 200 {
        return Err(CoreError::validation(
            "name",
            "Name must be 200 characters or fewer.",
        ));
    }
    Ok(name)
}

pub fn validate_installments(paid: i64, total: i64) -> CoreResult<()> {
    if total <= 0 {
        return Err(CoreError::validation(
            "installments",
            "Total installments must be at least 1.",
        ));
    }
    if paid < 0 {
        return Err(CoreError::validation(
            "installments",
            "Installments paid cannot be negative.",
        ));
    }
    if paid > total {
        return Err(CoreError::validation(
            "installments",
            "Installments paid cannot exceed the total.",
        ));
    }
    Ok(())
}

pub fn validate_anchor(anchor_day: i64, repeat: RepeatRule) -> CoreResult<()> {
    let ok = match repeat {
        RepeatRule::Weekly => (1..=7).contains(&anchor_day),
        _ => (1..=31).contains(&anchor_day),
    };
    if !ok {
        return Err(CoreError::validation(
            "due_date",
            "The due-date anchor is not valid.",
        ));
    }
    Ok(())
}

pub fn build_item(id: String, draft: &ItemDraft) -> CoreResult<Item> {
    draft.due_date.validate()?;
    let name = sanitize_name(&draft.name)?;
    let amount_cents = parse_amount(&draft.amount_input)?;
    let installments = draft.installments.as_ref();
    if let Some(inst) = installments {
        validate_installments(inst.paid, inst.total)?;
    }
    let has_installments = installments.is_some();
    let amount_mode = draft
        .amount_mode
        .unwrap_or_else(|| default_amount_mode(has_installments, draft.item_type));
    let archived = installments.is_some_and(|i| i.paid == i.total);
    let item = Item {
        id,
        name,
        item_type: draft.item_type,
        amount_cents,
        full_amount_cents: amount_cents,
        due_date: draft.due_date,
        repeat_rule: draft.repeat_rule,
        anchor_day: anchor_for(draft.due_date, draft.repeat_rule),
        installments_paid: installments.map(|i| i.paid),
        installments_total: installments.map(|i| i.total),
        amount_mode,
        amount_is_estimate: false,
        archived,
        deleted: false,
        deleted_at: None,
        revision: 0,
    };
    validate_anchor(item.anchor_day, item.repeat_rule)?;
    Ok(item)
}

impl Item {
    /// Applies user edits. Handles anchor recalculation, amount-mode defaults and the
    /// zero-amount past-due rollover. Revision/transaction checks belong to the store.
    pub fn patched(&self, patch: &ItemPatch, today: CivilDate) -> CoreResult<Item> {
        today.validate()?;
        let mut next = self.clone();
        let old_type = self.item_type;
        let old_repeat = self.repeat_rule;
        let old_mode = self.amount_mode;
        let had_installments = self.has_installments();
        let old_amount = self.amount_cents;
        let completed_before = self.archived
            && self.has_installments()
            && self.installments_paid == self.installments_total;

        if let Some(name) = &patch.name {
            next.name = sanitize_name(name)?;
        }
        if let Some(input) = &patch.amount_input {
            let amount = parse_amount(input)?;
            next.amount_cents = amount;
            next.full_amount_cents = amount;
            next.amount_is_estimate = false;
        }
        let due_edited = if let Some(due) = patch.due_date {
            due.validate()?;
            next.due_date = due;
            true
        } else {
            false
        };
        if let Some(item_type) = patch.item_type {
            next.item_type = item_type;
        }
        if let Some(repeat) = patch.repeat_rule {
            next.repeat_rule = repeat;
        }
        match &patch.installments {
            Some(InstallmentUpdate::Clear) => {
                next.installments_paid = None;
                next.installments_total = None;
            }
            Some(InstallmentUpdate::Set(inst)) => {
                validate_installments(inst.paid, inst.total)?;
                next.installments_paid = Some(inst.paid);
                next.installments_total = Some(inst.total);
            }
            None => {}
        }
        let has_installments = next.has_installments();

        let mode_explicit = if let Some(mode) = patch.amount_mode {
            next.amount_mode = mode;
            true
        } else {
            false
        };

        // Follow the new default when installment state or type changes, unless the user
        // overrides the mode or had already chosen a non-default mode.
        let context_changed = has_installments != had_installments || next.item_type != old_type;
        if !mode_explicit
            && context_changed
            && old_mode == default_amount_mode(had_installments, old_type)
        {
            next.amount_mode = default_amount_mode(has_installments, next.item_type);
        }
        if next.amount_mode != AmountMode::Estimate {
            next.amount_is_estimate = false;
        }

        // Anchor updates: a new due date resets the anchor to that date; a repeat change
        // across the weekly boundary also needs a fresh anchor.
        if due_edited {
            next.anchor_day = anchor_for(next.due_date, next.repeat_rule);
        } else if next.repeat_rule != old_repeat {
            if next.repeat_rule == RepeatRule::Weekly {
                next.anchor_day = anchor_for(next.due_date, RepeatRule::Weekly);
            } else if old_repeat == RepeatRule::Weekly {
                next.anchor_day = anchor_for(next.due_date, next.repeat_rule);
            }
        }
        validate_anchor(next.anchor_day, next.repeat_rule)?;

        // A zero-amount item with a past date catches up to its next anchor when an amount
        // is entered. An explicitly picked date in the same edit is respected.
        let entered_amount_from_zero = !due_edited && old_amount == 0 && next.amount_cents > 0;
        if entered_amount_from_zero && next.due_date < today {
            next.due_date = roll_zero_amount_due(&next, today)?;
        }

        if has_installments {
            if next.installments_paid == next.installments_total {
                next.archived = true;
            } else if completed_before || (self.archived && !had_installments) {
                // Raising the total on a completed installment item reopens it.
                next.archived = false;
            }
        } else if completed_before {
            next.archived = false;
        }

        Ok(next)
    }
}

/// Next due date for a zero-amount item receiving its first positive amount.
pub fn roll_zero_amount_due(item: &Item, today: CivilDate) -> CoreResult<CivilDate> {
    if item.due_date >= today {
        return Ok(item.due_date);
    }
    match item.repeat_rule {
        RepeatRule::Weekly => today.next_weekday_on_or_after(item.anchor_day),
        RepeatRule::Yearly => {
            today.next_yearly_anchor_on_or_after(item.due_date.month, item.anchor_day)
        }
        RepeatRule::Monthly | RepeatRule::Once => {
            today.next_monthly_anchor_on_or_after(item.anchor_day)
        }
    }
}

/// A deterministic, offline suggestion from the item name. The last-used type is supplied
/// by the store when the name itself does not suggest a type.
pub fn suggest_from_name(name: &str, last_used_type: ItemType) -> Suggestion {
    let lower = name.to_ascii_lowercase();
    let item_type = if ["credit", "card", "visa", "mastercard"]
        .iter()
        .any(|k| lower.contains(k))
    {
        ItemType::Credit
    } else if ["loan", "mortgage", "amortization", "car ", "motor"]
        .iter()
        .any(|k| lower.contains(k))
    {
        ItemType::Loan
    } else if [
        "bill",
        "rent",
        "electric",
        "water",
        "internet",
        "phone",
        "utility",
        "insurance",
        "gym",
        "subscription",
        "association",
        "dues",
    ]
    .iter()
    .any(|k| lower.contains(k))
    {
        ItemType::Bill
    } else {
        last_used_type
    };
    let repeat_rule = if ["weekly", "every week", "per week"]
        .iter()
        .any(|k| lower.contains(k))
    {
        RepeatRule::Weekly
    } else if ["yearly", "annual", "annually", "per year"]
        .iter()
        .any(|k| lower.contains(k))
    {
        RepeatRule::Yearly
    } else if ["one-time", "one time", "once"]
        .iter()
        .any(|k| lower.contains(k))
    {
        RepeatRule::Once
    } else {
        RepeatRule::Monthly
    };
    Suggestion {
        item_type,
        repeat_rule,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn date(y: i32, m: i32, d: i32) -> CivilDate {
        CivilDate::new(y, m, d).unwrap()
    }

    fn base_item() -> Item {
        build_item(
            "item-1".into(),
            &ItemDraft {
                name: "Rent".into(),
                amount_input: "15000".into(),
                due_date: date(2027, 1, 6),
                item_type: ItemType::Bill,
                repeat_rule: RepeatRule::Monthly,
                installments: None,
                amount_mode: None,
            },
        )
        .unwrap()
    }

    #[test]
    fn defaults_follow_installments_then_type() {
        assert_eq!(
            default_amount_mode(true, ItemType::Credit),
            AmountMode::Fixed
        );
        assert_eq!(default_amount_mode(true, ItemType::Bill), AmountMode::Fixed);
        assert_eq!(
            default_amount_mode(false, ItemType::Credit),
            AmountMode::Statement
        );
        assert_eq!(
            default_amount_mode(false, ItemType::Bill),
            AmountMode::Estimate
        );
        assert_eq!(
            default_amount_mode(false, ItemType::Loan),
            AmountMode::Fixed
        );
    }

    #[test]
    fn build_applies_defaults_and_explicit_overrides() {
        let rent = base_item();
        assert_eq!(rent.amount_mode, AmountMode::Estimate);
        assert_eq!(rent.anchor_day, 6);
        assert!(!rent.archived);

        let custom = build_item(
            "item-2".into(),
            &ItemDraft {
                name: "  Card 4111 1111 1111 9876  ".into(),
                amount_input: "₱2,500.50".into(),
                due_date: date(2027, 1, 31),
                item_type: ItemType::Credit,
                repeat_rule: RepeatRule::Monthly,
                installments: Some(InstallmentInput {
                    paid: 31,
                    total: 36,
                }),
                amount_mode: Some(AmountMode::Estimate),
            },
        )
        .unwrap();
        assert_eq!(custom.name, "Card ••9876");
        assert_eq!(custom.amount_cents, 250_050);
        assert_eq!(custom.anchor_day, 31);
        assert_eq!(custom.amount_mode, AmountMode::Estimate);
        assert_eq!(custom.installment_text().as_deref(), Some("31/36"));
    }

    #[test]
    fn completed_installment_item_builds_archived_and_rejects_invalid_progress() {
        let completed = build_item(
            "i".into(),
            &ItemDraft {
                name: "Car Loan".into(),
                amount_input: "100".into(),
                due_date: date(2027, 1, 25),
                item_type: ItemType::Loan,
                repeat_rule: RepeatRule::Monthly,
                installments: Some(InstallmentInput {
                    paid: 36,
                    total: 36,
                }),
                amount_mode: None,
            },
        )
        .unwrap();
        assert!(completed.archived);
        for (paid, total) in [(37, 36), (-1, 36), (0, 0), (0, -2)] {
            assert!(
                validate_installments(paid, total).is_err(),
                "expected ({paid},{total}) to fail"
            );
        }
    }

    #[test]
    fn editing_due_date_resets_anchor_and_weekday() {
        let rent = base_item();
        let moved = rent
            .patched(
                &ItemPatch {
                    due_date: Some(date(2027, 2, 28)),
                    ..Default::default()
                },
                date(2027, 1, 1),
            )
            .unwrap();
        assert_eq!(moved.due_date, date(2027, 2, 28));
        assert_eq!(moved.anchor_day, 28);

        let weekly = rent
            .patched(
                &ItemPatch {
                    repeat_rule: Some(RepeatRule::Weekly),
                    ..Default::default()
                },
                date(2027, 1, 1),
            )
            .unwrap();
        assert_eq!(weekly.anchor_day, date(2027, 1, 6).weekday());

        let monthly_again = weekly
            .patched(
                &ItemPatch {
                    repeat_rule: Some(RepeatRule::Monthly),
                    ..Default::default()
                },
                date(2027, 1, 1),
            )
            .unwrap();
        assert_eq!(monthly_again.anchor_day, 6);
    }

    #[test]
    fn changing_type_follows_default_mode_but_preserves_overrides() {
        let rent = base_item(); // Bill + Estimate (default)
        let credit = rent
            .patched(
                &ItemPatch {
                    item_type: Some(ItemType::Credit),
                    ..Default::default()
                },
                date(2027, 1, 1),
            )
            .unwrap();
        assert_eq!(credit.amount_mode, AmountMode::Statement);

        let fixed_bill = rent
            .patched(
                &ItemPatch {
                    amount_mode: Some(AmountMode::Fixed),
                    ..Default::default()
                },
                date(2027, 1, 1),
            )
            .unwrap();
        let still_fixed = fixed_bill
            .patched(
                &ItemPatch {
                    item_type: Some(ItemType::Credit),
                    ..Default::default()
                },
                date(2027, 1, 1),
            )
            .unwrap();
        assert_eq!(still_fixed.amount_mode, AmountMode::Fixed);
    }

    #[test]
    fn adding_installments_switches_default_mode_to_fixed() {
        let rent = base_item(); // Bill + Estimate
        let with_inst = rent
            .patched(
                &ItemPatch {
                    installments: Some(InstallmentUpdate::Set(InstallmentInput {
                        paid: 1,
                        total: 12,
                    })),
                    ..Default::default()
                },
                date(2027, 1, 1),
            )
            .unwrap();
        assert_eq!(with_inst.amount_mode, AmountMode::Fixed);
        assert_eq!(with_inst.installments_paid, Some(1));

        let explicit_statement = rent
            .patched(
                &ItemPatch {
                    installments: Some(InstallmentUpdate::Set(InstallmentInput {
                        paid: 1,
                        total: 12,
                    })),
                    amount_mode: Some(AmountMode::Statement),
                    ..Default::default()
                },
                date(2027, 1, 1),
            )
            .unwrap();
        assert_eq!(explicit_statement.amount_mode, AmountMode::Statement);
    }

    #[test]
    fn editing_amount_clears_estimate_marker() {
        let mut rent = base_item();
        rent.amount_is_estimate = true;
        let edited = rent
            .patched(
                &ItemPatch {
                    amount_input: Some("1600.25".into()),
                    ..Default::default()
                },
                date(2027, 1, 1),
            )
            .unwrap();
        assert_eq!(edited.amount_cents, 160_025);
        assert!(!edited.amount_is_estimate);
    }

    #[test]
    fn zero_amount_past_due_rolls_to_next_anchor_on_or_after_today() {
        let due = date(2027, 1, 6);
        let credit = build_item(
            "c".into(),
            &ItemDraft {
                name: "Card".into(),
                amount_input: "0".into(),
                due_date: due,
                item_type: ItemType::Credit,
                repeat_rule: RepeatRule::Monthly,
                installments: None,
                amount_mode: None,
            },
        )
        .unwrap();
        assert_eq!(credit.amount_mode, AmountMode::Statement);
        assert_eq!(credit.amount_cents, 0);

        let entered = credit
            .patched(
                &ItemPatch {
                    amount_input: Some("500".into()),
                    ..Default::default()
                },
                date(2027, 2, 10),
            )
            .unwrap();
        assert_eq!(entered.due_date, date(2027, 3, 6));
    }

    #[test]
    fn zero_amount_roll_uses_clamped_anchor_and_respects_explicit_date() {
        let due = date(2027, 1, 31);
        let mut bill = base_item();
        bill.due_date = due;
        bill.anchor_day = 31;
        bill.amount_cents = 0;
        bill.full_amount_cents = 0;
        bill.amount_mode = AmountMode::Statement;
        let entered = bill
            .patched(
                &ItemPatch {
                    amount_input: Some("100".into()),
                    ..Default::default()
                },
                date(2027, 2, 10),
            )
            .unwrap();
        assert_eq!(entered.due_date, date(2027, 2, 28));

        let explicit = bill
            .patched(
                &ItemPatch {
                    amount_input: Some("100".into()),
                    due_date: Some(date(2027, 2, 2)),
                    ..Default::default()
                },
                date(2027, 2, 10),
            )
            .unwrap();
        assert_eq!(explicit.due_date, date(2027, 2, 2));
    }

    #[test]
    fn suggestions_cover_types_and_repeats_and_keep_last_type() {
        let s = suggest_from_name("Car Loan (31/36)", ItemType::Credit);
        assert_eq!(s.item_type, ItemType::Loan);
        assert_eq!(s.repeat_rule, RepeatRule::Monthly);

        let s = suggest_from_name("Credit card", ItemType::Bill);
        assert_eq!(s.item_type, ItemType::Credit);
        assert_eq!(s.repeat_rule, RepeatRule::Monthly);

        let s = suggest_from_name("Weekly rent", ItemType::Loan);
        assert_eq!(s.item_type, ItemType::Bill);
        assert_eq!(s.repeat_rule, RepeatRule::Weekly);

        let s = suggest_from_name("Annual insurance", ItemType::Loan);
        assert_eq!(s.item_type, ItemType::Bill);
        assert_eq!(s.repeat_rule, RepeatRule::Yearly);

        let s = suggest_from_name("One-time repair", ItemType::Loan);
        assert_eq!(s.repeat_rule, RepeatRule::Once);

        let s = suggest_from_name("Groceries", ItemType::Credit);
        assert_eq!(s.item_type, ItemType::Credit);
        assert_eq!(s.repeat_rule, RepeatRule::Monthly);
    }

    #[test]
    fn sanitize_name_masks_and_bounds() {
        assert_eq!(
            sanitize_name("  Card 1234 5678 9012 3456 ").unwrap(),
            "Card ••3456"
        );
        assert!(sanitize_name("   ").is_err());
        assert!(sanitize_name(&"x".repeat(201)).is_err());
        assert!(sanitize_name(&"x".repeat(200)).is_ok());
    }
}
