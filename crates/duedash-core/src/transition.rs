use serde::{Deserialize, Serialize};

use crate::date::CivilDate;
use crate::error::{CoreError, CoreResult};
use crate::model::{AmountMode, Item, RepeatRule, validate_installments};
use crate::money::{MAX_AMOUNT_CENTS, parse_amount};

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum PaymentKind {
    Full,
    Partial,
}

impl PaymentKind {
    pub fn label(self) -> &'static str {
        match self {
            Self::Full => "Full payment",
            Self::Partial => "Partial payment",
        }
    }

    pub fn as_db(self) -> &'static str {
        match self {
            Self::Full => "full",
            Self::Partial => "partial",
        }
    }

    pub fn from_db(value: &str) -> CoreResult<Self> {
        match value {
            "full" => Ok(Self::Full),
            "partial" => Ok(Self::Partial),
            other => Err(CoreError::storage(format!(
                "Unknown payment kind '{other}'."
            ))),
        }
    }
}

/// Internal payment row including the full undo snapshot. Not exposed directly over FFI.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct PaymentRecord {
    pub seq: i64,
    pub id: String,
    pub item_id: String,
    pub amount_cents: i64,
    pub paid_on: CivilDate,
    pub settled_due_date: CivilDate,
    pub kind: PaymentKind,
    pub before: Item,
    pub command_id: String,
    pub undone: bool,
}

/// Parses optional keypad input for a payment: `None` means the full outstanding amount.
/// Returns a positive centavos amount; if it equals the outstanding balance it settles the
/// item in full, otherwise it is a partial payment.
pub fn payment_amount(item: &Item, amount_input: Option<&str>) -> CoreResult<i64> {
    let amount = match amount_input {
        None => item.amount_cents,
        Some(input) => parse_amount(input)?,
    };
    if amount <= 0 {
        return Err(CoreError::validation(
            "amount",
            "Enter an amount greater than zero.",
        ));
    }
    if amount > item.amount_cents {
        return Err(CoreError::validation(
            "amount",
            format!(
                "Payment cannot exceed the {} outstanding.",
                crate::money::format_php(item.amount_cents)
            ),
        ));
    }
    if amount > MAX_AMOUNT_CENTS {
        return Err(CoreError::validation("amount", "Amount is too large."));
    }
    Ok(amount)
}

/// Applies one payment atomically in memory. The caller writes both returned item and
/// payment in the same SQLite transaction. Paying early or late advances exactly one
/// cycle from the item's due date, never from the paid date.
pub fn apply_payment(
    item: &Item,
    payment_id: String,
    amount_cents: i64,
    paid_on: CivilDate,
    command_id: String,
) -> CoreResult<(Item, PaymentRecord)> {
    paid_on.validate()?;
    item.due_date.validate()?;
    if item.deleted {
        return Err(CoreError::not_found("That item no longer exists."));
    }
    if item.archived {
        return Err(CoreError::conflict("That item is already completed."));
    }
    if item.amount_cents <= 0 {
        return Err(CoreError::conflict("Nothing is due on that item."));
    }
    if amount_cents <= 0 {
        return Err(CoreError::validation(
            "amount",
            "Enter an amount greater than zero.",
        ));
    }
    if amount_cents > item.amount_cents {
        return Err(CoreError::validation(
            "amount",
            format!(
                "Payment cannot exceed the {} outstanding.",
                crate::money::format_php(item.amount_cents)
            ),
        ));
    }
    if let Some(paid) = item.installments_paid {
        validate_installments(paid, item.installments_total.unwrap_or(0))?;
        if paid >= item.installments_total.unwrap_or(0) {
            return Err(CoreError::conflict(
                "All installments on that item are already paid.",
            ));
        }
    }

    let before = item.clone();
    let mut after = item.clone();
    let cycle_amount = item.full_amount_cents.max(item.amount_cents);
    let kind = if amount_cents < item.amount_cents {
        PaymentKind::Partial
    } else {
        PaymentKind::Full
    };

    match kind {
        PaymentKind::Partial => {
            // Remainder stays due on the same date. Nothing advances and installments do
            // not increment.
            after.amount_cents = item.amount_cents - amount_cents;
        }
        PaymentKind::Full => {
            // 2. Increment installment progress if present.
            if let Some(paid) = after.installments_paid {
                after.installments_paid = Some(paid + 1);
            }

            // 3. Move due date one cycle forward from the due date, using the anchor.
            after.due_date = match item.repeat_rule {
                RepeatRule::Once => item.due_date,
                RepeatRule::Weekly => item.due_date.add_days(7)?,
                RepeatRule::Monthly => item.due_date.add_months_anchored(1, item.anchor_day)?,
                RepeatRule::Yearly => item.due_date.add_years_anchored(1, item.anchor_day)?,
            };

            // 4. Apply amount mode to the new cycle. Estimate carries the paid amount
            // forward and marks the new cycle as an estimate again.
            match item.amount_mode {
                AmountMode::Fixed => {
                    after.amount_cents = cycle_amount;
                    after.full_amount_cents = cycle_amount;
                    after.amount_is_estimate = false;
                }
                AmountMode::Estimate => {
                    after.amount_cents = cycle_amount;
                    after.full_amount_cents = cycle_amount;
                    after.amount_is_estimate = true;
                }
                AmountMode::Statement => {
                    after.amount_cents = 0;
                    after.full_amount_cents = 0;
                    after.amount_is_estimate = false;
                }
            }

            // 5. Archive when the final installment is paid or the item repeats once.
            let installments_complete =
                after.has_installments() && after.installments_paid == after.installments_total;
            if installments_complete || item.repeat_rule == RepeatRule::Once {
                after.archived = true;
            }
        }
    }
    after.revision = item.revision.saturating_add(1);

    let record = PaymentRecord {
        seq: 0,
        id: payment_id,
        item_id: item.id.clone(),
        amount_cents,
        paid_on,
        settled_due_date: item.due_date,
        kind,
        before,
        command_id,
        undone: false,
    };
    Ok((after, record))
}

/// Reopens a completed item. An installment plan with every installment paid reopens
/// with one installment remaining; a once item keeps its cycle amount and can be paid
/// again. The revision always advances.
pub fn restore_completed_item(item: &Item) -> CoreResult<Item> {
    if item.deleted {
        return Err(CoreError::not_found("That item no longer exists."));
    }
    if !item.archived {
        return Err(CoreError::conflict("That item is not completed."));
    }
    let mut next = item.clone();
    next.archived = false;
    if item.has_installments() {
        let total = item.installments_total.unwrap_or(0);
        if total > 0 && item.installments_paid == Some(total) {
            next.installments_paid = Some(total - 1);
        }
    }
    if item.repeat_rule == RepeatRule::Once && next.amount_cents <= 0 && next.full_amount_cents > 0
    {
        next.amount_cents = next.full_amount_cents;
    }
    next.revision = item.revision.saturating_add(1);
    Ok(next)
}

/// Restores every domain field from the snapshot before the payment. The revision always
/// advances so a stale in-flight command cannot overwrite the restored state.
pub fn apply_undo_payment(current: &Item, before: &Item) -> CoreResult<Item> {
    if current.deleted {
        return Err(CoreError::conflict(
            "Restore that item before undoing its payment.",
        ));
    }
    if before.id != current.id {
        return Err(CoreError::storage(
            "Payment snapshot does not match its item.",
        ));
    }
    let mut restored = before.clone();
    restored.revision = current.revision.saturating_add(1);
    Ok(restored)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{InstallmentInput, ItemDraft, ItemType, build_item};

    fn d(y: i32, m: i32, day: i32) -> CivilDate {
        CivilDate::new(y, m, day).unwrap()
    }

    fn build(
        name: &str,
        amount: &str,
        due: CivilDate,
        item_type: ItemType,
        repeat: RepeatRule,
        installments: Option<(i64, i64)>,
        mode: Option<AmountMode>,
    ) -> Item {
        let mut item = build_item(
            "item-1".into(),
            &ItemDraft {
                name: name.into(),
                amount_input: amount.into(),
                due_date: due,
                item_type,
                repeat_rule: repeat,
                installments: installments.map(|(paid, total)| InstallmentInput { paid, total }),
                amount_mode: mode,
            },
        )
        .unwrap();
        item.revision = 3;
        item
    }

    fn pay(item: &Item, amount: &str, paid_on: CivilDate) -> (Item, PaymentRecord) {
        let cents = payment_amount(item, Some(amount)).unwrap();
        apply_payment(
            item,
            format!("pay-{}", item.revision),
            cents,
            paid_on,
            "cmd".into(),
        )
        .unwrap()
    }

    #[test]
    fn rent_due_jan_6_pays_to_feb_6() {
        let rent = build(
            "Rent",
            "15000",
            d(2027, 1, 6),
            ItemType::Bill,
            RepeatRule::Monthly,
            None,
            None,
        );
        let (after, payment) = pay(&rent, "15000", d(2027, 1, 2));
        assert_eq!(after.due_date, d(2027, 2, 6));
        // Early payment still advances from the due date, not the paid date.
        assert_eq!(payment.settled_due_date, d(2027, 1, 6));
        assert_eq!(payment.paid_on, d(2027, 1, 2));
        assert_eq!(payment.kind, PaymentKind::Full);
        assert_eq!(payment.amount_cents, 1_500_000);
        assert!(!after.has_installments());
        assert!(!after.archived);
    }

    #[test]
    fn late_payment_advances_one_cycle_from_old_due_date_only() {
        let rent = build(
            "Rent",
            "15000",
            d(2027, 1, 6),
            ItemType::Bill,
            RepeatRule::Monthly,
            None,
            None,
        );
        // Two cycles overdue (today is March): one tap settles only January's cycle.
        let (after, _) = pay(&rent, "15000", d(2027, 3, 10));
        assert_eq!(after.due_date, d(2027, 2, 6));
        let (after_two, _) = pay(&after, "15000", d(2027, 3, 10));
        assert_eq!(after_two.due_date, d(2027, 3, 6));
    }

    #[test]
    fn installment_31_of_36_advances_and_increments() {
        let car = build(
            "Car Loan",
            "20000",
            d(2027, 1, 25),
            ItemType::Loan,
            RepeatRule::Monthly,
            Some((31, 36)),
            None,
        );
        let (after, payment) = pay(&car, "20000", d(2027, 1, 20));
        assert_eq!(after.installments_paid, Some(32));
        assert_eq!(after.installments_total, Some(36));
        assert_eq!(after.due_date, d(2027, 2, 25));
        assert_eq!(after.amount_cents, 2_000_000); // Fixed
        assert_eq!(after.amount_mode, AmountMode::Fixed);
        assert_eq!(payment.kind, PaymentKind::Full);
    }

    #[test]
    fn final_installment_archives_and_undo_brings_it_back_exactly() {
        let car = build(
            "Car Loan",
            "20000",
            d(2027, 1, 25),
            ItemType::Loan,
            RepeatRule::Monthly,
            Some((35, 36)),
            None,
        );
        let (after, payment) = pay(&car, "20000", d(2027, 1, 20));
        assert_eq!(after.installments_paid, Some(36));
        assert!(after.archived);
        let restored = apply_undo_payment(&after, &payment.before).unwrap();
        assert_eq!(restored.installments_paid, Some(35));
        assert!(!restored.archived);
        assert_eq!(restored.due_date, car.due_date);
        assert_eq!(restored.amount_cents, car.amount_cents);
        assert_eq!(restored.amount_mode, car.amount_mode);
        assert_eq!(restored.anchor_day, car.anchor_day);
        assert_eq!(restored.name, car.name);
        assert_eq!(restored.revision, after.revision + 1);
    }

    #[test]
    fn pay_then_undo_restores_every_domain_field() {
        let cases = [
            build(
                "Utility",
                "1234.56",
                d(2027, 1, 31),
                ItemType::Bill,
                RepeatRule::Monthly,
                None,
                None,
            ),
            build(
                "Card",
                "500",
                d(2027, 1, 31),
                ItemType::Credit,
                RepeatRule::Monthly,
                None,
                None,
            ),
            build(
                "Loan",
                "1000",
                d(2027, 1, 31),
                ItemType::Loan,
                RepeatRule::Yearly,
                None,
                None,
            ),
        ];
        for original in cases {
            let (after, payment) = pay(
                &original,
                &crate::money::amount_input(original.amount_cents),
                d(2027, 2, 2),
            );
            let restored = apply_undo_payment(&after, &payment.before).unwrap();
            let mut expected = original.clone();
            expected.revision = after.revision + 1;
            assert_eq!(restored, expected);
        }
    }

    #[test]
    fn partial_payment_reduces_remainder_on_same_date_and_changes_nothing_else() {
        let mut car = build(
            "Car Loan",
            "1000",
            d(2027, 1, 25),
            ItemType::Loan,
            RepeatRule::Monthly,
            Some((31, 36)),
            None,
        );
        car.amount_is_estimate = true; // ensure partial leaves even an odd marker untouched
        let (after, payment) = pay(&car, "400", d(2027, 2, 1));
        assert_eq!(after.amount_cents, 60_000);
        assert_eq!(after.due_date, d(2027, 1, 25));
        assert_eq!(after.installments_paid, Some(31));
        assert!(!after.archived);
        assert!(after.amount_is_estimate);
        assert_eq!(payment.kind, PaymentKind::Partial);
        assert_eq!(payment.settled_due_date, d(2027, 1, 25));
        assert_eq!(payment.amount_cents, 40_000);

        // A later full payment of the remainder settles normally.
        let (settled, full) = pay(&after, "600", d(2027, 2, 2));
        assert_eq!(full.kind, PaymentKind::Full);
        assert_eq!(settled.due_date, d(2027, 2, 25));
        assert_eq!(settled.installments_paid, Some(32));
        assert_eq!(settled.amount_cents, 100_000);
    }

    #[test]
    fn entering_full_amount_through_partial_flow_settles_in_full() {
        let rent = build(
            "Rent",
            "15000",
            d(2027, 1, 6),
            ItemType::Bill,
            RepeatRule::Monthly,
            None,
            None,
        );
        let (after, payment) = pay(&rent, "15000.00", d(2027, 1, 6));
        assert_eq!(payment.kind, PaymentKind::Full);
        assert_eq!(after.due_date, d(2027, 2, 6));
    }

    #[test]
    fn payment_amount_validates_bounds() {
        let rent = build(
            "Rent",
            "15000",
            d(2027, 1, 6),
            ItemType::Bill,
            RepeatRule::Monthly,
            None,
            None,
        );
        assert_eq!(payment_amount(&rent, None).unwrap(), 1_500_000);
        assert_eq!(payment_amount(&rent, Some("1.00")).unwrap(), 100);
        assert!(payment_amount(&rent, Some("0")).is_err());
        assert!(payment_amount(&rent, Some("15000.01")).is_err());
        assert!(payment_amount(&rent, Some("-5")).is_err());
        assert!(payment_amount(&rent, Some("abc")).is_err());
    }

    #[test]
    fn amount_modes_apply_to_the_next_cycle() {
        // Fixed keeps the amount.
        let loan = build(
            "Loan",
            "1000",
            d(2027, 1, 25),
            ItemType::Loan,
            RepeatRule::Monthly,
            None,
            None,
        );
        let (after, _) = pay(&loan, "1000", d(2027, 1, 25));
        assert_eq!(after.amount_cents, 100_000);
        assert!(!after.amount_is_estimate);

        // Estimate carries forward and is marked est. for the new cycle.
        let utility = build(
            "Electric",
            "1234.56",
            d(2027, 1, 10),
            ItemType::Bill,
            RepeatRule::Monthly,
            None,
            None,
        );
        let (after, _) = pay(&utility, "1234.56", d(2027, 1, 10));
        assert_eq!(after.amount_cents, 123_456);
        assert_eq!(after.amount_mode, AmountMode::Estimate);
        assert!(after.amount_is_estimate);
        assert!(after.amount_text().ends_with(" est."));

        // Statement resets to zero on the next cycle.
        let card = build(
            "Card",
            "500",
            d(2027, 1, 31),
            ItemType::Credit,
            RepeatRule::Monthly,
            None,
            None,
        );
        let (after, _) = pay(&card, "500", d(2027, 1, 31));
        assert_eq!(after.amount_cents, 0);
        assert!(!after.amount_is_estimate);
        assert!(!after.archived);
        assert_eq!(after.due_date, d(2027, 2, 28));
    }

    #[test]
    fn once_items_archive_after_full_payment_and_undo_returns() {
        let once = build(
            "Repair",
            "500",
            d(2027, 1, 6),
            ItemType::Bill,
            RepeatRule::Once,
            None,
            None,
        );
        let (after, payment) = pay(&once, "500", d(2027, 1, 6));
        assert!(after.archived);
        assert_eq!(after.due_date, d(2027, 1, 6));
        assert_eq!(after.amount_cents, 50_000); // Estimate carries forward even though archived
        let restored = apply_undo_payment(&after, &payment.before).unwrap();
        assert!(!restored.archived);
        assert!(!restored.amount_is_estimate);
    }

    #[test]
    fn anchor_31_payments_clamp_and_recover_across_2027_and_2028() {
        let mut bill = build(
            "Housing",
            "100",
            d(2027, 1, 31),
            ItemType::Bill,
            RepeatRule::Monthly,
            None,
            Some(AmountMode::Fixed),
        );
        bill.anchor_day = 31;
        let (feb, _) = pay(&bill, "100", d(2027, 1, 31));
        assert_eq!(feb.due_date, d(2027, 2, 28));
        let (mar, _) = pay(&feb, "100", d(2027, 2, 28));
        assert_eq!(mar.due_date, d(2027, 3, 31));
        let mut leap_jan = bill.clone();
        leap_jan.due_date = d(2028, 1, 31);
        let (leap_feb, _) = pay(&leap_jan, "100", d(2028, 1, 31));
        assert_eq!(leap_feb.due_date, d(2028, 2, 29));
        let (leap_mar, _) = pay(&leap_feb, "100", d(2028, 2, 29));
        assert_eq!(leap_mar.due_date, d(2028, 3, 31));
    }

    #[test]
    fn yearly_feb_29_anchor_stays_feb_29_and_clamps() {
        let annual = build(
            "Insurance",
            "100",
            d(2028, 2, 29),
            ItemType::Bill,
            RepeatRule::Yearly,
            None,
            Some(AmountMode::Fixed),
        );
        let (y2029, _) = pay(&annual, "100", d(2028, 2, 29));
        assert_eq!(y2029.due_date, d(2029, 2, 28));
        assert_eq!(y2029.anchor_day, 29);
        let (y2030, _) = pay(&y2029, "100", d(2029, 2, 28));
        assert_eq!(y2030.due_date, d(2030, 2, 28));
        let (y2031, _) = pay(&y2030, "100", d(2030, 2, 28));
        let (y2032, _) = pay(&y2031, "100", d(2031, 2, 28));
        assert_eq!(y2032.due_date, d(2032, 2, 29));
    }

    #[test]
    fn weekly_payment_adds_seven_days() {
        let weekly = build(
            "Helper",
            "100",
            d(2027, 1, 6),
            ItemType::Bill,
            RepeatRule::Weekly,
            None,
            Some(AmountMode::Fixed),
        );
        let (after, _) = pay(&weekly, "100", d(2027, 1, 20));
        assert_eq!(after.due_date, d(2027, 1, 13));
    }

    #[test]
    fn archived_zero_or_deleted_items_cannot_be_paid() {
        let mut item = build(
            "Rent",
            "100",
            d(2027, 1, 6),
            ItemType::Bill,
            RepeatRule::Monthly,
            None,
            None,
        );
        item.amount_cents = 0;
        item.full_amount_cents = 0;
        assert!(apply_payment(&item, "p".into(), 100, d(2027, 1, 6), "c".into()).is_err());
        let item = build(
            "Rent",
            "100",
            d(2027, 1, 6),
            ItemType::Bill,
            RepeatRule::Monthly,
            None,
            None,
        );
        let mut archived = item.clone();
        archived.archived = true;
        assert!(apply_payment(&archived, "p".into(), 10_000, d(2027, 1, 6), "c".into()).is_err());
        let mut deleted = item.clone();
        deleted.deleted = true;
        assert!(apply_payment(&deleted, "p".into(), 10_000, d(2027, 1, 6), "c".into()).is_err());
    }

    #[test]
    fn double_application_is_not_inherently_idempotent_but_produces_two_cycles() {
        // The store's idempotency/revision guard is what turns a double tap into one
        // payment; the pure transition correctly models two distinct full payments.
        let rent = build(
            "Rent",
            "15000",
            d(2027, 1, 6),
            ItemType::Bill,
            RepeatRule::Monthly,
            None,
            None,
        );
        let (first, _) =
            apply_payment(&rent, "p1".into(), 1_500_000, d(2027, 1, 6), "c1".into()).unwrap();
        let (second, _) =
            apply_payment(&first, "p2".into(), 1_500_000, d(2027, 1, 6), "c2".into()).unwrap();
        assert_eq!(second.due_date, d(2027, 3, 6));
        assert_eq!(second.revision, rent.revision + 2);
    }
}
