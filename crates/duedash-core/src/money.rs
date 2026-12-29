use crate::error::{CoreError, CoreResult};

/// Upper bound keeps any realistic ledger's totals well inside `i64`.
pub const MAX_AMOUNT_CENTS: i64 = 99_999_999_999_999;

/// Parses a peso amount without ever touching floating point. Accepts an optional leading
/// peso sign, optional comma grouping, and zero, one or two decimal places.
pub fn parse_amount(input: &str) -> CoreResult<i64> {
    let mut text = input.trim();
    if let Some(rest) = text.strip_prefix('₱') {
        text = rest.trim_start();
    } else if text.len() >= 3 && text[..3].eq_ignore_ascii_case("PHP") {
        text = text[3..].trim_start();
    }
    if text.is_empty() {
        return Err(CoreError::validation("amount", "Enter an amount."));
    }
    if text.starts_with('-') || text.starts_with('(') {
        return Err(CoreError::validation(
            "amount",
            "Amount cannot be negative.",
        ));
    }
    if text.starts_with('+') {
        text = &text[1..];
    }

    let mut whole = String::new();
    let mut frac = String::new();
    let mut seen_dot = false;
    let mut seen_digit = false;
    for ch in text.chars() {
        match ch {
            '0'..='9' => {
                seen_digit = true;
                if seen_dot {
                    frac.push(ch);
                } else {
                    whole.push(ch);
                }
            }
            ',' => {
                if seen_dot {
                    return Err(CoreError::validation(
                        "amount",
                        "Enter a valid peso amount.",
                    ));
                }
            }
            '.' => {
                if seen_dot {
                    return Err(CoreError::validation(
                        "amount",
                        "Enter a valid peso amount.",
                    ));
                }
                seen_dot = true;
            }
            ' ' | '\u{a0}' => {}
            _ => {
                return Err(CoreError::validation(
                    "amount",
                    "Enter a valid peso amount.",
                ));
            }
        }
    }
    if !seen_digit {
        return Err(CoreError::validation("amount", "Enter an amount."));
    }
    if frac.len() > 2 {
        return Err(CoreError::validation(
            "amount",
            "Amount can have at most two decimal places.",
        ));
    }
    if whole.is_empty() {
        whole.push('0');
    }
    let whole: i64 = whole
        .parse()
        .map_err(|_| CoreError::validation("amount", "Amount is too large."))?;
    let mut cents = whole
        .checked_mul(100)
        .ok_or_else(|| CoreError::validation("amount", "Amount is too large."))?;
    let frac_cents: i64 = match frac.len() {
        0 => 0,
        1 => frac.parse::<i64>().unwrap() * 10,
        2 => frac.parse::<i64>().unwrap(),
        _ => unreachable!(),
    };
    cents = cents
        .checked_add(frac_cents)
        .ok_or_else(|| CoreError::validation("amount", "Amount is too large."))?;
    if cents > MAX_AMOUNT_CENTS {
        return Err(CoreError::validation("amount", "Amount is too large."));
    }
    Ok(cents)
}

/// Formats centavos as Philippine pesos: `₱1,234.56`.
pub fn format_php(cents: i64) -> String {
    let sign = if cents < 0 { "-" } else { "" };
    let abs = cents.unsigned_abs();
    let pesos = abs / 100;
    let centavos = abs % 100;
    let digits = pesos.to_string();
    let mut grouped = String::new();
    for (i, ch) in digits.chars().enumerate() {
        if i > 0 && (digits.len() - i).is_multiple_of(3) {
            grouped.push(',');
        }
        grouped.push(ch);
    }
    format!("{sign}₱{grouped}.{centavos:02}")
}

/// Plain editable amount for prefilled keypad fields: `1234.56` (old value is selected).
pub fn amount_input(cents: i64) -> String {
    let sign = if cents < 0 { "-" } else { "" };
    let abs = cents.unsigned_abs();
    format!("{sign}{}.{:02}", abs / 100, abs % 100)
}

/// Adds centavos with an explicit user-facing error rather than overflowing.
pub fn checked_total(total: i64, add: i64, label: &str) -> CoreResult<i64> {
    total.checked_add(add).ok_or_else(|| {
        CoreError::validation(
            "amount",
            format!("The {label} total is too large to display."),
        )
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_plain_and_currency_amounts() {
        assert_eq!(parse_amount("0").unwrap(), 0);
        assert_eq!(parse_amount("1234.56").unwrap(), 123_456);
        assert_eq!(parse_amount("₱1,234.56").unwrap(), 123_456);
        assert_eq!(parse_amount("PHP 1,234").unwrap(), 123_400);
        assert_eq!(parse_amount(" ₱ 12.5 ").unwrap(), 1_250);
        assert_eq!(parse_amount(".50").unwrap(), 50);
        assert_eq!(parse_amount("1,000,000.00").unwrap(), 100_000_000);
    }

    #[test]
    fn rejects_invalid_amounts() {
        for bad in [
            "", " ", "abc", "-1", "(1.00)", "1.234", "1,23.4.5", "₱", "12x", "1.2.3",
        ] {
            assert!(parse_amount(bad).is_err(), "should reject {bad:?}");
        }
        assert!(parse_amount("999999999999999999999").is_err());
        assert!(parse_amount("1000000000000").is_err()); // above UI/business bound
    }

    #[test]
    fn formats_pesos_with_grouping_and_two_decimals() {
        assert_eq!(format_php(0), "₱0.00");
        assert_eq!(format_php(5), "₱0.05");
        assert_eq!(format_php(123_456), "₱1,234.56");
        assert_eq!(format_php(100_000_000), "₱1,000,000.00");
        assert_eq!(format_php(99_999_999_999_999), "₱999,999,999,999.99");
        assert_eq!(format_php(-123_456), "-₱1,234.56");
    }

    #[test]
    fn editable_input_matches_parse_amount() {
        for cents in [0, 5, 50, 123_456, MAX_AMOUNT_CENTS] {
            let text = amount_input(cents);
            assert_eq!(parse_amount(&text).unwrap(), cents);
        }
    }
}
