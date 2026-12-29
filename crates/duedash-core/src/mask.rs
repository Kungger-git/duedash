/// Masks every run of 8+ digits, with spaces allowed inside the run, to `••` plus the
/// final four digits. Runs shorter than eight digits are untouched. This is applied at
/// every write boundary before a name is stored, so card-like numbers never reach SQLite
/// or a payment snapshot in clear text.
pub fn mask_sensitive_digits(input: &str) -> String {
    let chars: Vec<char> = input.chars().collect();
    let mut out = String::with_capacity(input.len());
    let mut i = 0;
    while i < chars.len() {
        if !chars[i].is_ascii_digit() {
            out.push(chars[i]);
            i += 1;
            continue;
        }
        // Consume digits and single spaces between digits, but never trailing spaces.
        let mut j = i;
        let mut last_digit = i;
        let mut digits = String::new();
        while j < chars.len() {
            let c = chars[j];
            if c.is_ascii_digit() {
                digits.push(c);
                last_digit = j;
                j += 1;
            } else if c == ' ' && j + 1 < chars.len() && chars[j + 1].is_ascii_digit() {
                j += 1;
            } else {
                break;
            }
        }
        if digits.len() >= 8 {
            out.push_str("••");
            let start = digits.len() - 4;
            out.push_str(&digits[start..]);
        } else {
            for ch in &chars[i..=last_digit] {
                out.push(*ch);
            }
        }
        i = last_digit + 1;
    }
    out.trim().to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn masks_contiguous_eight_digit_or_longer_runs() {
        assert_eq!(mask_sensitive_digits("Card 12345678"), "Card ••5678");
        assert_eq!(mask_sensitive_digits("1234567890123456"), "••3456");
        assert_eq!(mask_sensitive_digits("Loan 000012345"), "Loan ••2345");
    }

    #[test]
    fn masks_space_separated_runs_and_keeps_last_four_digits() {
        assert_eq!(
            mask_sensitive_digits("BDO Card 4111 1111 1111 1234 (billing)"),
            "BDO Card ••1234 (billing)"
        );
        assert_eq!(
            mask_sensitive_digits("synthetic 1234 5678 9012 3456"),
            "synthetic ••3456"
        );
        assert_eq!(mask_sensitive_digits("x 12 34 56 78 y"), "x ••5678 y");
    }

    #[test]
    fn leaves_short_runs_and_masked_text_untouched() {
        assert_eq!(mask_sensitive_digits("1234567"), "1234567");
        assert_eq!(
            mask_sensitive_digits("Car Loan (31/36)"),
            "Car Loan (31/36)"
        );
        assert_eq!(mask_sensitive_digits("already ••1234"), "already ••1234");
        assert_eq!(mask_sensitive_digits("  12345678  "), "••5678");
        assert_eq!(mask_sensitive_digits("12345678 12345678"), "••5678");
        assert_eq!(
            mask_sensitive_digits("12345678 and 87654321"),
            "••5678 and ••4321"
        );
    }

    #[test]
    fn masking_is_idempotent() {
        for input in [
            "4111 1111 1111 1234",
            "12345678",
            "no digits",
            "Car Loan (31/36)",
        ] {
            let once = mask_sensitive_digits(input);
            assert_eq!(mask_sensitive_digits(&once), once);
        }
    }
}
