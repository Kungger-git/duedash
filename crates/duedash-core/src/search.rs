//! Search ranking, palette command parsing, highlights and recent actions.
//!
//! All matching/ordering rules live here so the Compose palette only renders what the
//! core returns. Names rank prefix → substring → fuzzy; type keywords match type labels.

use serde::{Deserialize, Serialize};

use crate::date::CivilDate;
use crate::error::{CoreError, CoreResult};
use crate::model::ItemType;
use crate::store::{get_preference, set_preference};
use crate::view::{RowView, build_row};

const RECENT_ACTIONS_KEY: &str = "recent_actions";
const MAX_RECENT_ACTIONS: usize = 5;
const MAX_SEARCH_RESULTS: usize = 100;

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum SearchMatchKind {
    Prefix,
    Substring,
    Fuzzy,
    Type,
    Suggested,
}

impl SearchMatchKind {
    fn rank(self) -> u8 {
        match self {
            Self::Prefix => 0,
            Self::Substring => 1,
            Self::Fuzzy => 2,
            Self::Type => 3,
            Self::Suggested => 4,
        }
    }
}

/// Character-index highlight span (end exclusive) in the item name or type label.
#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct HighlightSpan {
    pub start: i64,
    pub end: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct SearchHit {
    pub row: RowView,
    pub match_kind: SearchMatchKind,
    pub score: i64,
    pub name_highlights: Vec<HighlightSpan>,
    pub type_highlight: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, uniffi::Enum)]
pub enum PaletteCommandKind {
    Pay,
    Add,
    Theme,
    Import,
    Export,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct PaletteCommand {
    pub kind: PaletteCommandKind,
    pub argument: String,
    /// Human-readable action label; for a payable item this includes name and amount.
    pub label: String,
    pub detail: String,
    pub can_execute: bool,
    pub requires_choice: bool,
    pub target_item_id: Option<String>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum RecentActionKind {
    Paid,
    Added,
    Theme,
    Import,
    Export,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct RecentAction {
    pub kind: RecentActionKind,
    pub label: String,
    pub detail: String,
    pub query: String,
    pub item_id: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq, uniffi::Record)]
pub struct PaletteResponse {
    pub query: String,
    pub command: Option<PaletteCommand>,
    /// Ranked item matches (for a pay command, the candidate items).
    pub results: Vec<SearchHit>,
    /// Empty-query shortcuts.
    pub overdue: Vec<SearchHit>,
    pub next_due: Option<SearchHit>,
    pub recent_actions: Vec<RecentAction>,
    pub message: Option<String>,
}

fn lower_chars(text: &str) -> Vec<char> {
    text.chars()
        .map(|c| c.to_lowercase().next().unwrap_or(c))
        .collect()
}

fn merge_spans(indices: &[usize]) -> Vec<HighlightSpan> {
    let mut spans: Vec<HighlightSpan> = Vec::new();
    for &index in indices {
        let start = index as i64;
        let end = start + 1;
        match spans.last_mut() {
            Some(last) if last.end == start => last.end = end,
            _ => spans.push(HighlightSpan { start, end }),
        }
    }
    spans
}

fn substring_positions(hay: &[char], needle: &[char]) -> Vec<usize> {
    if needle.is_empty() || needle.len() > hay.len() {
        return Vec::new();
    }
    let mut positions = Vec::new();
    let last_start = hay.len() - needle.len();
    let mut i = 0;
    while i <= last_start {
        if hay[i..i + needle.len()] == *needle {
            positions.extend(i..i + needle.len());
            i += needle.len();
        } else {
            i += 1;
        }
    }
    positions
}

fn fuzzy_positions(hay: &[char], needle: &[char]) -> Option<(Vec<usize>, i64)> {
    if needle.is_empty() || needle.len() > hay.len() {
        return None;
    }
    let mut positions = Vec::with_capacity(needle.len());
    let mut hi = 0;
    for &target in needle {
        let found = (hi..hay.len()).find(|&i| hay[i] == target)?;
        positions.push(found);
        hi = found + 1;
    }
    let first = positions[0] as i64;
    let last = positions[positions.len() - 1] as i64;
    let gap = (last - first + 1) - needle.len() as i64;
    let trailing = (hay.len() - positions[positions.len() - 1] - 1) as i64;
    let score = first * 100 + gap * 10 + trailing;
    Some((positions, score))
}

fn type_matches(item_type: ItemType, query: &str) -> bool {
    match item_type {
        ItemType::Credit => matches!(query, "credit" | "credits" | "card" | "cards"),
        ItemType::Bill => matches!(query, "bill" | "bills"),
        ItemType::Loan => matches!(query, "loan" | "loans"),
    }
}

struct NameMatch {
    kind: SearchMatchKind,
    score: i64,
    highlights: Vec<HighlightSpan>,
}

fn match_name(name: &str, query_lower: &[char]) -> Option<NameMatch> {
    if query_lower.is_empty() {
        return None;
    }
    let hay = lower_chars(name);
    if hay.starts_with(query_lower) {
        let count = query_lower.len() as i64;
        return Some(NameMatch {
            kind: SearchMatchKind::Prefix,
            score: (hay.len() as i64 - count) * 10,
            highlights: vec![HighlightSpan {
                start: 0,
                end: count,
            }],
        });
    }
    let substring = substring_positions(&hay, query_lower);
    if !substring.is_empty() {
        let first = substring[0] as i64;
        let extra = (hay.len().saturating_sub(query_lower.len())) as i64;
        return Some(NameMatch {
            kind: SearchMatchKind::Substring,
            score: first * 100 + extra * 10,
            highlights: merge_spans(&substring),
        });
    }
    if let Some((positions, fuzzy_score)) = fuzzy_positions(&hay, query_lower) {
        return Some(NameMatch {
            kind: SearchMatchKind::Fuzzy,
            score: fuzzy_score,
            highlights: merge_spans(&positions),
        });
    }
    None
}

fn match_item(
    item: &crate::model::Item,
    query_lower: &[char],
) -> Option<(SearchMatchKind, i64, Vec<HighlightSpan>, bool)> {
    if let Some(name_match) = match_name(&item.name, query_lower) {
        return Some((
            name_match.kind,
            name_match.score,
            name_match.highlights,
            false,
        ));
    }
    let query: String = query_lower.iter().collect();
    if type_matches(item.item_type, &query) {
        let label = item.item_type.label();
        let highlight = HighlightSpan {
            start: 0,
            end: label.chars().count() as i64,
        };
        return Some((
            SearchMatchKind::Type,
            item.name.chars().count() as i64,
            vec![highlight],
            true,
        ));
    }
    None
}

fn ranked_hits(items: &[crate::model::Item], today: CivilDate, query: &str) -> Vec<SearchHit> {
    let query_lower = lower_chars(query.trim());
    if query_lower.is_empty() {
        return Vec::new();
    }
    let mut matches: Vec<(
        &crate::model::Item,
        SearchMatchKind,
        i64,
        Vec<HighlightSpan>,
        bool,
    )> = Vec::new();
    for item in items {
        if item.deleted {
            continue;
        }
        if let Some((kind, score, highlights, type_highlight)) = match_item(item, &query_lower) {
            matches.push((item, kind, score, highlights, type_highlight));
        }
    }
    matches.sort_by(|a, b| {
        a.1.rank()
            .cmp(&b.1.rank())
            .then_with(|| a.2.cmp(&b.2))
            .then_with(|| a.0.due_date.cmp(&b.0.due_date))
            .then_with(|| lower_chars(&a.0.name).cmp(&lower_chars(&b.0.name)))
            .then_with(|| a.0.name.cmp(&b.0.name))
            .then_with(|| a.0.id.cmp(&b.0.id))
    });
    matches
        .into_iter()
        .take(MAX_SEARCH_RESULTS)
        .map(
            |(item, kind, score, highlights, type_highlight)| SearchHit {
                row: build_row(item, today),
                match_kind: kind,
                score,
                name_highlights: highlights,
                type_highlight,
            },
        )
        .collect()
}

fn suggested_hit(item: &crate::model::Item, today: CivilDate) -> SearchHit {
    SearchHit {
        row: build_row(item, today),
        match_kind: SearchMatchKind::Suggested,
        score: 0,
        name_highlights: Vec::new(),
        type_highlight: false,
    }
}

fn sorted_active(items: &[crate::model::Item]) -> Vec<&crate::model::Item> {
    let mut active: Vec<&crate::model::Item> = items
        .iter()
        .filter(|item| !item.deleted && !item.archived && item.amount_cents > 0)
        .collect();
    active.sort_by(|a, b| {
        a.due_date
            .cmp(&b.due_date)
            .then_with(|| lower_chars(&a.name).cmp(&lower_chars(&b.name)))
            .then_with(|| a.name.cmp(&b.name))
            .then_with(|| a.id.cmp(&b.id))
    });
    active
}

fn empty_shortcuts(
    items: &[crate::model::Item],
    today: CivilDate,
) -> (Vec<SearchHit>, Option<SearchHit>) {
    let active = sorted_active(items);
    let overdue = active
        .iter()
        .filter(|item| item.due_date < today)
        .map(|item| suggested_hit(item, today))
        .collect();
    let next_due = active
        .iter()
        .find(|item| item.due_date >= today)
        .map(|item| suggested_hit(item, today));
    (overdue, next_due)
}

fn parsed_command_keyword(raw: &str) -> Option<(String, String)> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let mut parts = trimmed.splitn(2, char::is_whitespace);
    let keyword = parts.next().unwrap_or("").to_ascii_lowercase();
    let rest = parts.next().unwrap_or("").trim().to_string();
    match keyword.as_str() {
        "pay" | "add" => Some((keyword, rest)),
        "theme" | "import" | "export" if rest.is_empty() => Some((keyword, rest)),
        _ => None,
    }
}

fn command_for(
    keyword: &str,
    argument: &str,
    items: &[crate::model::Item],
    today: CivilDate,
) -> (PaletteCommand, Vec<SearchHit>, Option<String>) {
    match keyword {
        "pay" => {
            let hits = ranked_hits(items, today, argument);
            if argument.is_empty() {
                return (
                    PaletteCommand {
                        kind: PaletteCommandKind::Pay,
                        argument: String::new(),
                        label: "Pay an item".to_string(),
                        detail: "Type a name after pay".to_string(),
                        can_execute: false,
                        requires_choice: false,
                        target_item_id: None,
                    },
                    hits,
                    Some("Type a name after pay.".to_string()),
                );
            }
            if hits.is_empty() {
                return (
                    PaletteCommand {
                        kind: PaletteCommandKind::Pay,
                        argument: argument.to_string(),
                        label: format!("Pay {argument}"),
                        detail: "No matching item".to_string(),
                        can_execute: false,
                        requires_choice: false,
                        target_item_id: None,
                    },
                    hits,
                    Some(format!("No item matches \"{argument}\".")),
                );
            }
            if hits.len() > 1 {
                let detail = format!("{} matches — choose an item", hits.len());
                return (
                    PaletteCommand {
                        kind: PaletteCommandKind::Pay,
                        argument: argument.to_string(),
                        label: format!("Pay {argument}"),
                        detail,
                        can_execute: false,
                        requires_choice: true,
                        target_item_id: None,
                    },
                    hits,
                    Some("Multiple items match — choose one; nothing was paid.".to_string()),
                );
            }
            let hit = &hits[0];
            let name = &hit.row.item.name;
            let amount = &hit.row.amount_text;
            let payable = hit.row.can_pay;
            let (detail, can_execute, message) = if payable {
                (hit.row.status_text.clone(), true, None)
            } else {
                (
                    "Nothing to pay".to_string(),
                    false,
                    Some("That item has nothing to pay.".to_string()),
                )
            };
            (
                PaletteCommand {
                    kind: PaletteCommandKind::Pay,
                    argument: argument.to_string(),
                    label: format!("Pay {name} · {amount}"),
                    detail,
                    can_execute,
                    requires_choice: false,
                    target_item_id: if payable {
                        Some(hit.row.item.id.clone())
                    } else {
                        None
                    },
                },
                hits,
                message,
            )
        }
        "add" => {
            let can_execute = !argument.is_empty();
            let command = PaletteCommand {
                kind: PaletteCommandKind::Add,
                argument: argument.to_string(),
                label: if can_execute {
                    format!("Add \"{argument}\"")
                } else {
                    "Add an item".to_string()
                },
                detail: if can_execute {
                    "Open the Add form with this name".to_string()
                } else {
                    "Type a name after add".to_string()
                },
                can_execute,
                requires_choice: false,
                target_item_id: None,
            };
            let message = if can_execute {
                None
            } else {
                Some("Type a name after add.".to_string())
            };
            (command, Vec::new(), message)
        }
        "theme" => (
            PaletteCommand {
                kind: PaletteCommandKind::Theme,
                argument: String::new(),
                label: "Toggle theme".to_string(),
                detail: "Switch between dark and light".to_string(),
                can_execute: true,
                requires_choice: false,
                target_item_id: None,
            },
            Vec::new(),
            None,
        ),
        "import" => (
            PaletteCommand {
                kind: PaletteCommandKind::Import,
                argument: String::new(),
                label: "Import CSV".to_string(),
                detail: "Choose a spreadsheet to preview".to_string(),
                can_execute: true,
                requires_choice: false,
                target_item_id: None,
            },
            Vec::new(),
            None,
        ),
        "export" => (
            PaletteCommand {
                kind: PaletteCommandKind::Export,
                argument: String::new(),
                label: "Export CSV".to_string(),
                detail: "Save all items as a spreadsheet".to_string(),
                can_execute: true,
                requires_choice: false,
                target_item_id: None,
            },
            Vec::new(),
            None,
        ),
        _ => unreachable!("keyword was filtered by parser"),
    }
}

/// Builds the complete palette response for a query. Pure and deterministic.
pub fn build_palette(
    items: &[crate::model::Item],
    today: CivilDate,
    query: &str,
    recent_actions: Vec<RecentAction>,
) -> CoreResult<PaletteResponse> {
    today.validate()?;
    if query.trim().is_empty() {
        let (overdue, next_due) = empty_shortcuts(items, today);
        return Ok(PaletteResponse {
            query: query.to_string(),
            command: None,
            results: Vec::new(),
            overdue,
            next_due,
            recent_actions,
            message: None,
        });
    }
    if let Some((keyword, argument)) = parsed_command_keyword(query) {
        let (command, results, message) = command_for(&keyword, &argument, items, today);
        return Ok(PaletteResponse {
            query: query.to_string(),
            command: Some(command),
            results,
            overdue: Vec::new(),
            next_due: None,
            recent_actions,
            message,
        });
    }
    let results = ranked_hits(items, today, query);
    let message = if results.is_empty() {
        Some(format!("No matches for \"{}\".", query.trim()))
    } else {
        None
    };
    Ok(PaletteResponse {
        query: query.to_string(),
        command: None,
        results,
        overdue: Vec::new(),
        next_due: None,
        recent_actions,
        message,
    })
}

pub fn recent_action_for(
    kind: RecentActionKind,
    item: Option<&crate::model::Item>,
    today: CivilDate,
) -> Option<RecentAction> {
    match kind {
        RecentActionKind::Paid => {
            let item = item?;
            let row = build_row(item, today);
            Some(RecentAction {
                kind,
                label: format!("Paid {}", row.item.name),
                detail: row.amount_text,
                query: format!("pay {}", row.item.name),
                item_id: Some(row.item.id),
            })
        }
        RecentActionKind::Added => {
            let item = item?;
            let row = build_row(item, today);
            Some(RecentAction {
                kind,
                label: format!("Added {}", row.item.name),
                detail: format!("{} · due {}", row.amount_text, row.due_text),
                query: row.item.name,
                item_id: Some(row.item.id),
            })
        }
        RecentActionKind::Theme => Some(RecentAction {
            kind,
            label: "Toggle theme".to_string(),
            detail: "Switch dark or light appearance".to_string(),
            query: "theme".to_string(),
            item_id: None,
        }),
        RecentActionKind::Import => Some(RecentAction {
            kind,
            label: "Import CSV".to_string(),
            detail: "Pick a spreadsheet to preview".to_string(),
            query: "import".to_string(),
            item_id: None,
        }),
        RecentActionKind::Export => Some(RecentAction {
            kind,
            label: "Export CSV".to_string(),
            detail: "Save all items as a spreadsheet".to_string(),
            query: "export".to_string(),
            item_id: None,
        }),
    }
}

pub fn load_recent_actions(conn: &rusqlite::Connection) -> CoreResult<Vec<RecentAction>> {
    let Some(raw) = get_preference(conn, RECENT_ACTIONS_KEY)? else {
        return Ok(Vec::new());
    };
    let Ok(mut actions) = serde_json::from_str::<Vec<RecentAction>>(&raw) else {
        return Ok(Vec::new());
    };
    actions.truncate(MAX_RECENT_ACTIONS);
    Ok(actions)
}

pub fn store_recent_action(conn: &rusqlite::Connection, action: &RecentAction) -> CoreResult<()> {
    let mut actions = load_recent_actions(conn)?;
    actions.retain(|existing| !(existing.kind == action.kind && existing.query == action.query));
    actions.insert(0, action.clone());
    actions.truncate(MAX_RECENT_ACTIONS);
    let json = serde_json::to_string(&actions)
        .map_err(|error| CoreError::storage(format!("Could not store recent actions: {error}")))?;
    set_preference(conn, RECENT_ACTIONS_KEY, &json)
}

#[cfg(test)]
mod tests {
    use std::time::Instant;

    use super::*;
    use crate::model::{AmountMode, Item, ItemType, RepeatRule};

    fn d(y: i32, m: i32, day: i32) -> CivilDate {
        CivilDate::new(y, m, day).unwrap()
    }

    fn item(id: &str, name: &str, amount_cents: i64, due: CivilDate, item_type: ItemType) -> Item {
        Item {
            id: id.to_string(),
            name: name.to_string(),
            item_type,
            amount_cents,
            full_amount_cents: amount_cents,
            due_date: due,
            repeat_rule: RepeatRule::Monthly,
            anchor_day: due.day as i64,
            installments_paid: None,
            installments_total: None,
            amount_mode: AmountMode::Fixed,
            amount_is_estimate: false,
            archived: false,
            deleted: false,
            deleted_at: None,
            revision: 1,
        }
    }

    #[test]
    fn ranking_is_prefix_then_substring_then_fuzzy_then_type() {
        let today = d(2027, 1, 20);
        let items = vec![
            item("fuzzy", "Rnnt", 10, d(2027, 2, 1), ItemType::Bill),
            item("sub", "My Rent", 10, d(2027, 2, 1), ItemType::Bill),
            item("prefix", "Rent", 10, d(2027, 2, 1), ItemType::Bill),
            item("prefix2", "Rental", 10, d(2027, 2, 1), ItemType::Bill),
        ];
        let response = build_palette(&items, today, "rent", Vec::new()).unwrap();
        let names: Vec<&str> = response
            .results
            .iter()
            .map(|hit| hit.row.item.name.as_str())
            .collect();
        assert_eq!(names[0], "Rent");
        assert_eq!(names[1], "Rental");
        assert_eq!(names[2], "My Rent");
        assert_eq!(names.len(), 3); // "Rnnt" does not contain an 'e' for fuzzy "rent"

        let fuzzy = build_palette(&items, today, "rnt", Vec::new()).unwrap();
        let kinds: Vec<SearchMatchKind> = fuzzy.results.iter().map(|hit| hit.match_kind).collect();
        assert!(kinds.contains(&SearchMatchKind::Fuzzy));
        let fuzzy_hit = fuzzy
            .results
            .iter()
            .find(|hit| hit.row.item.id == "fuzzy")
            .unwrap();
        assert_eq!(fuzzy_hit.match_kind, SearchMatchKind::Fuzzy);
        assert!(!fuzzy_hit.name_highlights.is_empty());
    }

    #[test]
    fn prefix_substring_and_fuzzy_highlights_are_char_spans() {
        let today = d(2027, 1, 20);
        let items = vec![
            item("prefix", "Internet", 10, d(2027, 2, 1), ItemType::Bill),
            item("sub", "My Internet", 10, d(2027, 2, 1), ItemType::Bill),
            item("fuzzy", "Ixnernet", 10, d(2027, 2, 1), ItemType::Bill),
        ];
        let prefix = build_palette(&items, today, "Int", Vec::new()).unwrap();
        assert_eq!(prefix.results[0].row.item.id, "prefix");
        assert_eq!(
            prefix.results[0].name_highlights,
            vec![HighlightSpan { start: 0, end: 3 }]
        );
        let substring = build_palette(&items, today, "net", Vec::new()).unwrap();
        let sub = substring
            .results
            .iter()
            .find(|hit| hit.row.item.id == "sub")
            .unwrap();
        assert_eq!(sub.match_kind, SearchMatchKind::Substring);
        assert!(
            sub.name_highlights
                .iter()
                .any(|span| span.start == 8 && span.end == 11)
        );
        let fuzzy = build_palette(&items, today, "int", Vec::new()).unwrap();
        let fuzzy_hit = fuzzy
            .results
            .iter()
            .find(|hit| hit.row.item.id == "fuzzy")
            .unwrap();
        assert_eq!(fuzzy_hit.match_kind, SearchMatchKind::Fuzzy);
        assert!(!fuzzy_hit.name_highlights.is_empty());
    }

    #[test]
    fn type_queries_match_singular_plural_and_flag_type_highlight() {
        let today = d(2027, 1, 20);
        let items = vec![
            item("loan", "Metro Bank", 100, d(2027, 2, 1), ItemType::Loan),
            item("bill", "Internet", 100, d(2027, 2, 1), ItemType::Bill),
            item("credit", "Visa", 0, d(2027, 2, 1), ItemType::Credit),
        ];
        for query in ["loan", "loans", "LOANS"] {
            let response = build_palette(&items, today, query, Vec::new()).unwrap();
            assert_eq!(response.results.len(), 1);
            assert_eq!(response.results[0].row.item.id, "loan");
            assert_eq!(response.results[0].match_kind, SearchMatchKind::Type);
            assert!(response.results[0].type_highlight);
        }
        let bills = build_palette(&items, today, "bills", Vec::new()).unwrap();
        assert_eq!(bills.results[0].row.item.id, "bill");
        let cards = build_palette(&items, today, "cards", Vec::new()).unwrap();
        assert_eq!(cards.results[0].row.item.id, "credit");
    }

    #[test]
    fn pay_command_shows_name_amount_and_requires_choice_when_ambiguous() {
        let today = d(2027, 1, 20);
        let items = vec![
            item(
                "a",
                "Metro Bank Loan A",
                150_000,
                d(2027, 2, 1),
                ItemType::Loan,
            ),
            item(
                "b",
                "Metro Bank Loan B",
                250_000,
                d(2027, 2, 2),
                ItemType::Loan,
            ),
            item("rent", "Rent", 1_000_000, d(2027, 2, 3), ItemType::Bill),
        ];
        let single = build_palette(&items, today, "pay Rent", Vec::new()).unwrap();
        let command = single.command.unwrap();
        assert_eq!(command.kind, PaletteCommandKind::Pay);
        assert!(command.can_execute);
        assert!(!command.requires_choice);
        assert_eq!(command.target_item_id.as_deref(), Some("rent"));
        assert!(command.label.contains("Rent"));
        assert!(command.label.contains("₱10,000.00"));

        let ambiguous = build_palette(&items, today, "pay Metro Bank", Vec::new()).unwrap();
        let command = ambiguous.command.unwrap();
        assert_eq!(command.kind, PaletteCommandKind::Pay);
        assert!(!command.can_execute);
        assert!(command.requires_choice);
        assert_eq!(command.target_item_id, None);
        assert_eq!(ambiguous.results.len(), 2);
        assert!(
            ambiguous
                .results
                .iter()
                .all(|hit| hit.row.item.name.contains("Metro Bank"))
        );
        assert!(ambiguous.message.unwrap().contains("choose one"));

        let empty = build_palette(&items, today, "pay", Vec::new()).unwrap();
        assert!(!empty.command.unwrap().can_execute);
        let missing = build_palette(&items, today, "pay Zzz", Vec::new()).unwrap();
        assert!(!missing.command.unwrap().can_execute);
    }

    #[test]
    fn commands_parse_add_theme_import_export() {
        let today = d(2027, 1, 20);
        let items = vec![item("rent", "Rent", 100, d(2027, 2, 1), ItemType::Bill)];

        let add = build_palette(&items, today, "add  Groceries ", Vec::new()).unwrap();
        let command = add.command.unwrap();
        assert_eq!(command.kind, PaletteCommandKind::Add);
        assert_eq!(command.argument, "Groceries");
        assert!(command.can_execute);
        assert!(command.label.contains("Groceries"));
        assert!(
            !build_palette(&items, today, "add", Vec::new())
                .unwrap()
                .command
                .unwrap()
                .can_execute
        );

        for (query, kind) in [
            ("theme", PaletteCommandKind::Theme),
            ("import", PaletteCommandKind::Import),
            ("export", PaletteCommandKind::Export),
        ] {
            let response = build_palette(&items, today, query, Vec::new()).unwrap();
            let command = response.command.unwrap();
            assert_eq!(command.kind, kind);
            assert!(command.can_execute);
            assert!(response.results.is_empty());
        }
    }

    #[test]
    fn empty_query_shows_overdue_next_due_and_recent_actions() {
        let today = d(2027, 1, 20);
        let mut items = vec![
            item("overdue", "Rent", 200, d(2027, 1, 6), ItemType::Bill),
            item("soon", "Internet", 100, d(2027, 1, 22), ItemType::Bill),
            item("later", "Loan", 300, d(2027, 3, 1), ItemType::Loan),
            item("done", "Done", 50, d(2027, 1, 2), ItemType::Bill),
        ];
        items[3].archived = true;
        let recent = vec![recent_action_for(RecentActionKind::Theme, None, today).unwrap()];
        let response = build_palette(&items, today, "   ", recent).unwrap();
        assert_eq!(response.overdue.len(), 1);
        assert_eq!(response.overdue[0].row.item.id, "overdue");
        assert_eq!(response.next_due.unwrap().row.item.id, "soon");
        assert_eq!(response.recent_actions.len(), 1);
        assert_eq!(response.recent_actions[0].label, "Toggle theme");
    }

    #[test]
    fn soft_deleted_items_are_never_returned() {
        let today = d(2027, 1, 20);
        let mut deleted = item(
            "deleted",
            "Deleted Rent",
            100,
            d(2027, 2, 1),
            ItemType::Bill,
        );
        deleted.deleted = true;
        let items = vec![
            deleted,
            item("live", "Live Rent", 100, d(2027, 2, 1), ItemType::Bill),
        ];
        let response = build_palette(&items, today, "rent", Vec::new()).unwrap();
        assert_eq!(response.results.len(), 1);
        assert_eq!(response.results[0].row.item.id, "live");
    }

    #[test]
    fn ranking_500_items_is_under_10ms() {
        let today = d(2027, 1, 20);
        let items: Vec<Item> = (0..500)
            .map(|index| {
                let name = if index % 5 == 0 {
                    format!("Metro Bank Loan {index}")
                } else {
                    format!("Bill Item {index}")
                };
                item(
                    &format!("id-{index}"),
                    &name,
                    100 + index,
                    d(2027, 2, 1),
                    if index % 5 == 0 {
                        ItemType::Loan
                    } else {
                        ItemType::Bill
                    },
                )
            })
            .collect();
        for query in ["met", "pay Metro Bank Loan 100", "loans", "bill 49"] {
            let start = Instant::now();
            let response = build_palette(&items, today, query, Vec::new()).unwrap();
            let elapsed = start.elapsed();
            assert!(elapsed.as_millis() < 10, "query {query:?} took {elapsed:?}");
            assert!(
                response.command.is_some() || !response.results.is_empty(),
                "query {query:?} returned nothing"
            );
        }
    }
}
