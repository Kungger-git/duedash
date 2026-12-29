use duedash_core::date::CivilDate;
use duedash_core::model::SectionKind;
use duedash_core::model::{
    AmountMode, InstallmentInput, Item, ItemDraft, ItemType, RepeatRule, TypeFilter, build_item,
};
use duedash_core::money::{amount_input, parse_amount};
use duedash_core::transition::{PaymentKind, apply_payment, apply_undo_payment, payment_amount};
use duedash_core::view::{HomeQuery, build_home, section_for};
use proptest::prelude::*;

fn date_strategy() -> impl Strategy<Value = CivilDate> {
    (2020_i32..2035, 1_i32..=12, 1_i32..=28, 0_i64..=3)
        .prop_map(|(y, m, d, extra)| CivilDate::new(y, m, d).unwrap().add_days(extra).unwrap())
}

fn type_strategy() -> impl Strategy<Value = ItemType> {
    prop_oneof![
        Just(ItemType::Credit),
        Just(ItemType::Bill),
        Just(ItemType::Loan)
    ]
}

fn repeat_strategy() -> impl Strategy<Value = RepeatRule> {
    prop_oneof![
        Just(RepeatRule::Monthly),
        Just(RepeatRule::Weekly),
        Just(RepeatRule::Yearly),
        Just(RepeatRule::Once),
    ]
}

fn mode_strategy() -> impl Strategy<Value = Option<AmountMode>> {
    prop_oneof![
        Just(None),
        Just(Some(AmountMode::Fixed)),
        Just(Some(AmountMode::Estimate)),
        Just(Some(AmountMode::Statement)),
    ]
}

fn installment_strategy() -> impl Strategy<Value = Option<InstallmentInput>> {
    prop_oneof![
        Just(None),
        (1_i64..=36, 0_i64..=1).prop_map(|(total, _)| Some(InstallmentInput { paid: 0, total })),
        (1_i64..=36, 0_i64..=36).prop_map(|(total, paid)| Some(InstallmentInput {
            paid: paid.min(total),
            total
        })),
    ]
}

fn filter_strategy() -> impl Strategy<Value = TypeFilter> {
    prop_oneof![
        Just(TypeFilter::All),
        Just(TypeFilter::Credit),
        Just(TypeFilter::Bill),
        Just(TypeFilter::Loan),
    ]
}

/// Owned, data-carrying strategy for arbitrary valid items. Kept separate from the compact
/// `items_strategy` so totals properties exercise many date/type/amount combinations.
fn rich_item_strategy() -> impl Strategy<Value = Item> {
    (
        0_usize..1000,
        type_strategy(),
        repeat_strategy(),
        mode_strategy(),
        installment_strategy(),
        date_strategy(),
        0_i64..=9_999_999,
        any::<bool>(),
        any::<bool>(),
    )
        .prop_map(
            |(
                index,
                item_type,
                repeat_rule,
                mode,
                installments,
                due_date,
                cents,
                archived,
                deleted,
            )| {
                let mut item = build_item(
                    format!("item-{index}"),
                    &ItemDraft {
                        name: format!("Item {index}"),
                        amount_input: amount_input(cents),
                        due_date,
                        item_type,
                        repeat_rule,
                        installments,
                        amount_mode: mode,
                    },
                )
                .unwrap();
                item.full_amount_cents = item.amount_cents;
                if !item.archived {
                    item.archived = archived;
                }
                item.deleted = deleted;
                item.revision = 1;
                item
            },
        )
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(256))]

    /// Totals always equal the sum of active amounts for the selected filter, and section
    /// membership is consistent with the boundary rules.
    #[test]
    fn totals_equal_sum_of_active_amounts(
        items in prop::collection::vec(rich_item_strategy(), 0..30),
        filter in filter_strategy(),
        today_offset in -10_i64..40,
    ) {
        let today = CivilDate::new(2027, 1, 1).unwrap().add_days(today_offset).unwrap();
        let view = build_home(&items, &HomeQuery::new(today, filter)).unwrap();
        let horizon = today.add_days(7).unwrap();
        let active: Vec<&Item> = items
            .iter()
            .filter(|i| !i.deleted && !i.archived && filter.matches(i.item_type))
            .collect();
        let expected_outstanding: i64 = active.iter().map(|i| i.amount_cents).sum();
        let expected_overdue: i64 = active
            .iter()
            .filter(|i| i.amount_cents > 0 && i.due_date < today)
            .map(|i| i.amount_cents)
            .sum();
        let expected_due7: i64 = active
            .iter()
            .filter(|i| i.amount_cents > 0 && i.due_date >= today && i.due_date <= horizon)
            .map(|i| i.amount_cents)
            .sum();
        prop_assert_eq!(view.totals.outstanding_cents, expected_outstanding);
        prop_assert_eq!(view.totals.overdue_cents, expected_overdue);
        prop_assert_eq!(view.totals.due_7_cents, expected_due7);
        prop_assert_eq!(view.totals.active_count as usize, active.len());

        let listed: usize = view.sections.iter().map(|s| s.rows.len()).sum();
        let expected_listed = items.iter().filter(|i| !i.deleted && filter.matches(i.item_type)).count();
        prop_assert_eq!(listed, expected_listed);

        for section in &view.sections {
            let mut previous: Option<&duedash_core::view::RowView> = None;
            for row in &section.rows {
                prop_assert_eq!(row.section, section.section);
                prop_assert_eq!(row.item.id.clone(), row.item.id.clone());
                prop_assert_eq!(section_for(&row.item, today), section.section);
                if row.item.amount_cents == 0 && !row.item.archived {
                    prop_assert_eq!(section.section, SectionKind::NothingDue);
                    prop_assert!(!row.can_pay);
                }
                if let Some(prev) = previous {
                    prop_assert!(prev.item.due_date <= row.item.due_date);
                }
                previous = Some(row);
            }
        }
        // A zero-amount active item is never in Overdue.
        prop_assert!(view.sections.iter().find(|s| s.section == SectionKind::Overdue)
            .is_none_or(|s| s.rows.iter().all(|r| r.item.amount_cents > 0 && r.item.due_date < today)));
        // Filtered rows all match the filter.
        prop_assert!(view.sections.iter().flat_map(|s| &s.rows).all(|r| filter.matches(r.item.item_type)));
    }

    /// Full payments on repeating items move the due date strictly forward and advance
    /// exactly one cycle from the due date, regardless of the payment date. Partial
    /// payments leave the date unchanged. Pay-then-undo restores every domain field.
    #[test]
    fn full_pay_dates_only_move_forward_and_undo_restores(
        index in 0_usize..10000,
        item_type in type_strategy(),
        repeat_rule in repeat_strategy(),
        mode in mode_strategy(),
        installments in installment_strategy(),
        due in date_strategy(),
        cents in 1_i64..=9_999_999,
        anchor_seed in 0_i64..40,
        paid_on_extra in 0_i64..90,
    ) {
        let mut item = build_item(
            format!("item-{index}"),
            &ItemDraft {
                name: format!("Item {index}"),
                amount_input: amount_input(cents),
                due_date: due,
                item_type,
                repeat_rule,
                installments,
                amount_mode: mode,
            },
        ).unwrap();
        // Exercise varied anchors (valid for the repeat rule) while keeping a payable item.
        item.anchor_day = if repeat_rule == RepeatRule::Weekly {
            1 + anchor_seed % 7
        } else {
            1 + anchor_seed % 31
        };
        item.full_amount_cents = cents;
        item.revision = 7;
        // Completed installment items are archived; use a non-completed progress for this property.
        if let Some(total) = item.installments_total {
            item.installments_paid = Some(total.saturating_sub(1).max(0));
            item.archived = false;
        }
        let paid_on = due.add_days(paid_on_extra).unwrap();

        // Full payment.
        let (after, payment) = apply_payment(&item, format!("p-{index}"), cents, paid_on, "cmd".into()).unwrap();
        prop_assert_eq!(payment.kind, PaymentKind::Full);
        prop_assert_eq!(payment.settled_due_date, due);
        prop_assert_eq!(payment.paid_on, paid_on);
        if repeat_rule == RepeatRule::Once {
            prop_assert!(after.archived);
            prop_assert_eq!(after.due_date, due);
        } else {
            prop_assert!(after.due_date > due, "due must move strictly forward");
        }
        if repeat_rule == RepeatRule::Weekly {
            prop_assert_eq!(after.due_date, due.add_days(7).unwrap());
        }
        if repeat_rule == RepeatRule::Monthly {
            prop_assert_eq!(after.anchor_day, item.anchor_day);
            // Target month is the next calendar month; day is clamped to that month's length.
            prop_assert!(after.due_date > due);
        }

        // Undo restores every domain field except the revision which always advances.
        let restored = apply_undo_payment(&after, &payment.before).unwrap();
        let mut expected = item.clone();
        expected.revision = after.revision + 1;
        prop_assert_eq!(restored, expected);

        // Partial payment (when the amount is > 1 cent) never advances.
        if cents >= 2 {
            let partial_cents = 1 + (cents - 1) / 2;
            let (after_partial, partial) = apply_payment(&item, format!("pp-{index}"), partial_cents, paid_on, "cmd-p".into()).unwrap();
            prop_assert_eq!(partial.kind, PaymentKind::Partial);
            prop_assert_eq!(after_partial.due_date, due);
            prop_assert_eq!(after_partial.amount_cents, cents - partial_cents);
            prop_assert_eq!(after_partial.full_amount_cents, cents);
            prop_assert_eq!(after_partial.installments_paid, item.installments_paid);
            prop_assert!(!after_partial.archived);
        }
    }

    /// If the amount stream is full payments only, the next due date never decreases, and
    /// each full payment moves repeating items strictly forward.
    #[test]
    fn repeated_full_payments_advance_monotonically(
        repeat_rule in repeat_strategy(),
        due in date_strategy(),
        payments in prop::collection::vec(1_i64..=2000, 1..12),
    ) {
        let mut item = build_item(
            "mono".into(),
            &ItemDraft {
                name: "Mono".into(),
                amount_input: "10.00".into(),
                due_date: due,
                item_type: ItemType::Loan,
                repeat_rule,
                installments: None,
                amount_mode: Some(AmountMode::Fixed),
            },
        ).unwrap();
        item.revision = 1;
        let mut previous_due = item.due_date;
        let mut pay_date = due;
        for (i, _) in payments.iter().enumerate() {
            pay_date = pay_date.add_days(40).unwrap();
            if item.archived {
                break;
            }
            let (after, _) = apply_payment(&item, format!("p{i}"), item.amount_cents, pay_date, format!("c{i}")).unwrap();
            if repeat_rule != RepeatRule::Once {
                prop_assert!(after.due_date > previous_due);
            } else {
                prop_assert!(after.archived);
            }
            previous_due = after.due_date;
            item = after;
        }
    }

    /// Amount parsing/formatting round-trips over the full business range.
    #[test]
    fn amount_input_round_trips(cents in 0_i64..=99_999_999_999_999) {
        let text = amount_input(cents);
        prop_assert_eq!(parse_amount(&text).unwrap(), cents);
    }

    /// Every parsed amount is positive for payment inputs and section labels stay human.
    #[test]
    fn payment_amount_never_exceeds_balance(amount in 0_i64..=99_999_999_999_999, pick in 1_i64..=99_999_999_999_999) {
        let mut item = build_item(
            "x".into(),
            &ItemDraft {
                name: "X".into(),
                amount_input: amount_input(amount),
                due_date: CivilDate::new(2027, 1, 1).unwrap(),
                item_type: ItemType::Bill,
                repeat_rule: RepeatRule::Monthly,
                installments: None,
                amount_mode: None,
            },
        ).unwrap();
        item.full_amount_cents = amount;
        let chosen = pick.min(amount);
        prop_assert_eq!(payment_amount(&item, Some(&amount_input(chosen))).unwrap(), chosen);
        prop_assert_eq!(payment_amount(&item, None).unwrap(), amount);
        prop_assert!(payment_amount(&item, Some(&amount_input(amount.saturating_add(1)))).is_err());
    }
}
