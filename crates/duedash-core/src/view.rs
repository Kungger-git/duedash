use crate::date::{CivilDate, format_long_date};
use crate::error::CoreResult;
use crate::model::{AmountMode, Item, SectionKind, TypeFilter};
use crate::money::checked_total;
use crate::transition::PaymentKind;

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct HomeQuery {
    pub today: CivilDate,
    pub filter: TypeFilter,
}

impl HomeQuery {
    pub fn new(today: CivilDate, filter: TypeFilter) -> Self {
        Self { today, filter }
    }
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct Totals {
    pub outstanding_cents: i64,
    pub overdue_cents: i64,
    pub due_7_cents: i64,
    pub outstanding_text: String,
    pub overdue_text: String,
    pub due_7_text: String,
    pub active_count: i64,
    pub overdue_count: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct RowView {
    pub item: Item,
    pub section: SectionKind,
    pub amount_text: String,
    pub amount_input: String,
    pub type_label: String,
    pub due_text: String,
    pub status_text: String,
    pub installment_text: Option<String>,
    pub repeat_text: String,
    pub amount_mode_text: String,
    pub can_pay: bool,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct SectionView {
    pub section: SectionKind,
    pub title: String,
    pub rows: Vec<RowView>,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct HomeView {
    pub today: CivilDate,
    pub filter: TypeFilter,
    pub totals: Totals,
    pub sections: Vec<SectionView>,
    /// True when at least one non-deleted item exists (ignoring filter), so the UI can
    /// distinguish the first-run empty state from an empty filter.
    pub has_any_items: bool,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct PaymentView {
    pub id: String,
    pub item_id: String,
    pub item_name: String,
    pub amount_cents: i64,
    pub amount_text: String,
    pub paid_on: CivilDate,
    pub paid_on_text: String,
    pub settled_due_date: CivilDate,
    pub settled_due_text: String,
    pub kind: PaymentKind,
    pub kind_label: String,
    pub undone: bool,
    pub can_undo: bool,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct HistoryPage {
    pub payments: Vec<PaymentView>,
    pub total_count: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct ItemDetails {
    pub row: RowView,
    pub payments: Vec<PaymentView>,
    pub repeat_detail: String,
    pub amount_mode_detail: String,
}

pub fn section_for(item: &Item, today: CivilDate) -> SectionKind {
    if item.archived {
        return SectionKind::Completed;
    }
    if item.amount_cents == 0 {
        return SectionKind::NothingDue;
    }
    if item.due_date < today {
        return SectionKind::Overdue;
    }
    let horizon = today.add_days(7).unwrap_or(CivilDate {
        year: 9999,
        month: 12,
        day: 31,
    });
    if item.due_date <= horizon {
        SectionKind::DueSoon
    } else {
        SectionKind::Later
    }
}

pub fn row_status(item: &Item, today: CivilDate) -> String {
    if item.archived {
        return "Completed".to_string();
    }
    if item.amount_cents == 0 {
        return "Nothing due".to_string();
    }
    let diff = today.days_until(item.due_date);
    match diff {
        d if d < 0 => {
            let n = -d;
            if n == 1 {
                "Overdue by 1 day".to_string()
            } else {
                format!("Overdue by {n} days")
            }
        }
        0 => "Due today".to_string(),
        1 => "Due tomorrow".to_string(),
        n @ 2..=7 => format!("Due in {n} days"),
        _ => format!("Due {}", format_long_date(item.due_date)),
    }
}

pub fn build_row(item: &Item, today: CivilDate) -> RowView {
    RowView {
        item: item.clone(),
        section: section_for(item, today),
        amount_text: item.amount_text(),
        amount_input: item.editable_amount_text(),
        type_label: item.item_type.label().to_string(),
        due_text: format_long_date(item.due_date),
        status_text: row_status(item, today),
        installment_text: item.installment_text(),
        repeat_text: item.repeat_rule.label().to_string(),
        amount_mode_text: item.amount_mode.label().to_string(),
        can_pay: !item.archived && item.amount_cents > 0,
    }
}

/// Builds the full home projection from all items (including tombstones). Pure and
/// deterministic: `today` is supplied by the caller.
pub fn build_home(items: &[Item], query: &HomeQuery) -> CoreResult<HomeView> {
    query.today.validate()?;
    let horizon = query.today.add_days(7)?;
    let has_any_items = items.iter().any(|item| !item.deleted);

    let mut outstanding = 0_i64;
    let mut overdue = 0_i64;
    let mut due7 = 0_i64;
    let mut active_count = 0_i64;
    let mut overdue_count = 0_i64;

    let mut buckets: [Vec<&Item>; 5] = Default::default();
    for item in items {
        if item.deleted || !query.filter.matches(item.item_type) {
            continue;
        }
        if !item.archived {
            outstanding = checked_total(outstanding, item.amount_cents, "outstanding")?;
            active_count += 1;
            if item.amount_cents > 0 && item.due_date < query.today {
                overdue = checked_total(overdue, item.amount_cents, "overdue")?;
                overdue_count += 1;
            }
            if item.amount_cents > 0 && item.due_date >= query.today && item.due_date <= horizon {
                due7 = checked_total(due7, item.amount_cents, "next 7 days")?;
            }
        }
        let index = match section_for(item, query.today) {
            SectionKind::Overdue => 0,
            SectionKind::DueSoon => 1,
            SectionKind::Later => 2,
            SectionKind::NothingDue => 3,
            SectionKind::Completed => 4,
        };
        buckets[index].push(item);
    }

    let kinds = [
        SectionKind::Overdue,
        SectionKind::DueSoon,
        SectionKind::Later,
        SectionKind::NothingDue,
        SectionKind::Completed,
    ];
    let mut sections = Vec::with_capacity(5);
    for (kind, bucket) in kinds.into_iter().zip(buckets.iter_mut()) {
        bucket.sort_by(|a, b| {
            a.due_date
                .cmp(&b.due_date)
                .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
                .then_with(|| a.name.cmp(&b.name))
                .then_with(|| a.id.cmp(&b.id))
        });
        sections.push(SectionView {
            section: kind,
            title: kind.label().to_string(),
            rows: bucket
                .iter()
                .map(|item| build_row(item, query.today))
                .collect(),
        });
    }

    Ok(HomeView {
        today: query.today,
        filter: query.filter,
        totals: Totals {
            outstanding_cents: outstanding,
            overdue_cents: overdue,
            due_7_cents: due7,
            outstanding_text: crate::money::format_php(outstanding),
            overdue_text: crate::money::format_php(overdue),
            due_7_text: crate::money::format_php(due7),
            active_count,
            overdue_count,
        },
        sections,
        has_any_items,
    })
}

/// The text used by the inline amount-mode row and edit sheets.
pub fn amount_mode_description(mode: AmountMode) -> String {
    format!("{} — {}", mode.label(), mode.description())
}

fn weekday_name(iso: i64) -> &'static str {
    match iso {
        1 => "Monday",
        2 => "Tuesday",
        3 => "Wednesday",
        4 => "Thursday",
        5 => "Friday",
        6 => "Saturday",
        7 => "Sunday",
        _ => "",
    }
}

pub fn repeat_detail(item: &Item) -> String {
    match item.repeat_rule {
        crate::model::RepeatRule::Monthly => {
            format!(
                "Monthly · day {} (clamped in short months)",
                item.anchor_day
            )
        }
        crate::model::RepeatRule::Weekly => {
            format!("Weekly · every {}", weekday_name(item.anchor_day))
        }
        crate::model::RepeatRule::Yearly => {
            format!(
                "Yearly · {} {}",
                crate::date::month_name(item.due_date.month),
                item.anchor_day
            )
        }
        crate::model::RepeatRule::Once => "Once · archives after payment".to_string(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{InstallmentInput, ItemDraft, RepeatRule, build_item};

    fn d(y: i32, m: i32, day: i32) -> CivilDate {
        CivilDate::new(y, m, day).unwrap()
    }

    fn item(
        id: &str,
        name: &str,
        amount: &str,
        due: CivilDate,
        item_type: crate::model::ItemType,
        repeat: RepeatRule,
    ) -> Item {
        let mut item = build_item(
            id.into(),
            &ItemDraft {
                name: name.into(),
                amount_input: amount.into(),
                due_date: due,
                item_type,
                repeat_rule: repeat,
                installments: None,
                amount_mode: None,
            },
        )
        .unwrap();
        item.revision = 1;
        item
    }

    fn row<'a>(home: &'a HomeView, id: &str) -> &'a RowView {
        home.sections
            .iter()
            .flat_map(|s| s.rows.iter())
            .find(|r| r.item.id == id)
            .unwrap()
    }

    fn ids(home: &HomeView, section: SectionKind) -> Vec<String> {
        home.sections
            .iter()
            .find(|s| s.section == section)
            .unwrap()
            .rows
            .iter()
            .map(|r| r.item.id.clone())
            .collect()
    }

    #[test]
    fn sections_order_and_sort_by_due_date_then_name() {
        let today = d(2027, 1, 6);
        let items = vec![
            item(
                "later",
                "Later",
                "10",
                d(2027, 2, 1),
                crate::model::ItemType::Bill,
                RepeatRule::Monthly,
            ),
            item(
                "soon-b",
                "Zeta",
                "20",
                d(2027, 1, 13),
                crate::model::ItemType::Bill,
                RepeatRule::Monthly,
            ),
            item(
                "soon-a",
                "alpha",
                "30",
                d(2027, 1, 13),
                crate::model::ItemType::Bill,
                RepeatRule::Monthly,
            ),
            item(
                "overdue",
                "Rent",
                "40",
                d(2027, 1, 5),
                crate::model::ItemType::Bill,
                RepeatRule::Monthly,
            ),
            item(
                "zero",
                "Card",
                "0",
                d(2027, 1, 1),
                crate::model::ItemType::Credit,
                RepeatRule::Monthly,
            ),
            item(
                "today",
                "Internet",
                "50",
                d(2027, 1, 6),
                crate::model::ItemType::Bill,
                RepeatRule::Monthly,
            ),
        ];
        let home = build_home(&items, &HomeQuery::new(today, TypeFilter::All)).unwrap();
        assert_eq!(ids(&home, SectionKind::Overdue), vec!["overdue"]);
        assert_eq!(
            ids(&home, SectionKind::DueSoon),
            vec!["today", "soon-a", "soon-b"]
        );
        assert_eq!(ids(&home, SectionKind::Later), vec!["later"]);
        assert_eq!(ids(&home, SectionKind::NothingDue), vec!["zero"]);
        assert!(ids(&home, SectionKind::Completed).is_empty());
        assert_eq!(row(&home, "soon-a").status_text, "Due in 7 days");
        assert_eq!(row(&home, "today").status_text, "Due today");
        assert_eq!(row(&home, "overdue").status_text, "Overdue by 1 day");
        assert_eq!(row(&home, "soon-b").type_label, "Bill");
        assert_eq!(row(&home, "zero").type_label, "Credit");
        // A zero amount is never overdue, even with a past date.
        assert_eq!(row(&home, "zero").section, SectionKind::NothingDue);
        assert!(!row(&home, "zero").can_pay);
    }

    #[test]
    fn seven_day_boundary_is_inclusive_and_day_eight_is_later() {
        let today = d(2027, 1, 6);
        let items = vec![
            item(
                "d7",
                "Seven",
                "1",
                d(2027, 1, 13),
                crate::model::ItemType::Bill,
                RepeatRule::Monthly,
            ),
            item(
                "d8",
                "Eight",
                "2",
                d(2027, 1, 14),
                crate::model::ItemType::Bill,
                RepeatRule::Monthly,
            ),
        ];
        let home = build_home(&items, &HomeQuery::new(today, TypeFilter::All)).unwrap();
        assert_eq!(ids(&home, SectionKind::DueSoon), vec!["d7"]);
        assert_eq!(ids(&home, SectionKind::Later), vec!["d8"]);
        assert_eq!(home.totals.due_7_cents, 100);
        assert_eq!(home.totals.outstanding_cents, 300);
    }

    #[test]
    fn totals_sum_only_active_items_and_apply_filter() {
        let today = d(2027, 1, 6);
        let mut completed = item(
            "done",
            "Old Loan",
            "999",
            d(2026, 12, 1),
            crate::model::ItemType::Loan,
            RepeatRule::Once,
        );
        completed.archived = true;
        let mut deleted = item(
            "gone",
            "Deleted",
            "500",
            d(2027, 1, 1),
            crate::model::ItemType::Bill,
            RepeatRule::Monthly,
        );
        deleted.deleted = true;
        let items = vec![
            item(
                "overdue-credit",
                "Card A",
                "100.25",
                d(2027, 1, 1),
                crate::model::ItemType::Credit,
                RepeatRule::Monthly,
            ),
            item(
                "soon-bill",
                "Rent",
                "200.50",
                d(2027, 1, 10),
                crate::model::ItemType::Bill,
                RepeatRule::Monthly,
            ),
            item(
                "later-loan",
                "Car",
                "300",
                d(2027, 3, 1),
                crate::model::ItemType::Loan,
                RepeatRule::Monthly,
            ),
            item(
                "zero-credit",
                "Card B",
                "0",
                d(2027, 1, 3),
                crate::model::ItemType::Credit,
                RepeatRule::Monthly,
            ),
            completed,
            deleted,
        ];

        let all = build_home(&items, &HomeQuery::new(today, TypeFilter::All)).unwrap();
        assert_eq!(all.totals.outstanding_cents, 60_075);
        assert_eq!(all.totals.overdue_cents, 10_025);
        assert_eq!(all.totals.due_7_cents, 20_050);
        assert_eq!(all.totals.outstanding_text, "₱600.75");
        assert_eq!(all.totals.active_count, 4);
        assert_eq!(all.totals.overdue_count, 1);
        assert_eq!(ids(&all, SectionKind::Completed), vec!["done"]);

        let credit = build_home(&items, &HomeQuery::new(today, TypeFilter::Credit)).unwrap();
        assert_eq!(credit.totals.outstanding_cents, 10_025);
        assert_eq!(credit.totals.overdue_cents, 10_025);
        assert_eq!(credit.totals.due_7_cents, 0);
        assert_eq!(ids(&credit, SectionKind::Overdue), vec!["overdue-credit"]);
        assert!(ids(&credit, SectionKind::DueSoon).is_empty());
        assert_eq!(ids(&credit, SectionKind::NothingDue), vec!["zero-credit"]);

        let loan = build_home(&items, &HomeQuery::new(today, TypeFilter::Loan)).unwrap();
        assert_eq!(loan.totals.outstanding_cents, 30_000);
        assert_eq!(ids(&loan, SectionKind::Later), vec!["later-loan"]);
    }

    #[test]
    fn empty_flag_reflects_all_items_not_filter() {
        let today = d(2027, 1, 6);
        let items = vec![item(
            "a",
            "Card",
            "10",
            d(2027, 1, 10),
            crate::model::ItemType::Credit,
            RepeatRule::Monthly,
        )];
        let view = build_home(&items, &HomeQuery::new(today, TypeFilter::Loan)).unwrap();
        assert!(view.has_any_items);
        assert!(view.sections.iter().all(|s| s.rows.is_empty()));
        assert_eq!(view.totals.outstanding_cents, 0);
        let empty = build_home(&[], &HomeQuery::new(today, TypeFilter::All)).unwrap();
        assert!(!empty.has_any_items);
    }

    #[test]
    fn estimate_marker_and_installment_text_are_displayed() {
        let today = d(2027, 1, 6);
        let mut utility = item(
            "u",
            "Electric",
            "1234.56",
            d(2027, 1, 10),
            crate::model::ItemType::Bill,
            RepeatRule::Monthly,
        );
        utility.amount_is_estimate = true;
        let mut car = item(
            "c",
            "Car Loan",
            "1000",
            d(2027, 1, 25),
            crate::model::ItemType::Loan,
            RepeatRule::Monthly,
        );
        car.installments_paid = Some(31);
        car.installments_total = Some(36);
        car.amount_mode = AmountMode::Fixed;
        let view = build_home(&[utility, car], &HomeQuery::new(today, TypeFilter::All)).unwrap();
        assert_eq!(row(&view, "u").amount_text, "₱1,234.56 est.");
        assert_eq!(row(&view, "c").amount_text, "₱1,000.00");
        assert_eq!(row(&view, "c").installment_text.as_deref(), Some("31/36"));
        assert_eq!(row(&view, "c").repeat_text, "Monthly");
        assert_eq!(row(&view, "c").amount_mode_text, "Fixed");
        assert!(row(&view, "c").can_pay);

        let done = build_item(
            "done".into(),
            &ItemDraft {
                name: "Done".into(),
                amount_input: "1".into(),
                due_date: today,
                item_type: crate::model::ItemType::Loan,
                repeat_rule: RepeatRule::Monthly,
                installments: Some(InstallmentInput {
                    paid: 36,
                    total: 36,
                }),
                amount_mode: None,
            },
        )
        .unwrap();
        let view = build_home(&[done], &HomeQuery::new(today, TypeFilter::All)).unwrap();
        assert_eq!(row(&view, "done").status_text, "Completed");
        assert!(!row(&view, "done").can_pay);
        assert_eq!(ids(&view, SectionKind::Completed), vec!["done"]);
    }
}
