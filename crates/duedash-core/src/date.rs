use std::fmt;

use serde::{Deserialize, Serialize};
use time::{Date, Month};

use crate::error::{CoreError, CoreResult};

pub const MIN_YEAR: i32 = 1900;
pub const MAX_YEAR: i32 = 9999;

/// A timezone-free Gregorian calendar date. All date business logic lives here and in
/// `model`; Kotlin only supplies "today" as one of these values.
#[derive(
    Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize, uniffi::Record,
)]
pub struct CivilDate {
    pub year: i32,
    pub month: i32,
    pub day: i32,
}

impl CivilDate {
    pub fn new(year: i32, month: i32, day: i32) -> CoreResult<Self> {
        let candidate = Self { year, month, day };
        candidate.validate()?;
        Ok(candidate)
    }

    pub fn validate(&self) -> CoreResult<()> {
        if !(MIN_YEAR..=MAX_YEAR).contains(&self.year) {
            return Err(CoreError::validation(
                "date",
                "Date year must be between 1900 and 9999.",
            ));
        }
        if !(1..=12).contains(&self.month) {
            return Err(CoreError::validation("date", "Date month is not valid."));
        }
        if !(1..=days_in_month(self.year, self.month)).contains(&self.day) {
            return Err(CoreError::validation(
                "date",
                "That day does not exist in that month.",
            ));
        }
        Ok(())
    }

    pub fn parse_iso(input: &str) -> CoreResult<Self> {
        let text = input.trim();
        let mut parts = text.split('-');
        let (Some(y), Some(m), Some(d), None) =
            (parts.next(), parts.next(), parts.next(), parts.next())
        else {
            return Err(CoreError::parse(format!(
                "'{text}' is not an ISO date (YYYY-MM-DD)."
            )));
        };
        if y.len() != 4 || m.len() != 2 || d.len() != 2 {
            return Err(CoreError::parse(format!(
                "'{text}' is not an ISO date (YYYY-MM-DD)."
            )));
        }
        let year: i32 = y
            .parse()
            .map_err(|_| CoreError::parse(format!("'{text}' has an invalid year.")))?;
        let month: i32 = m
            .parse()
            .map_err(|_| CoreError::parse(format!("'{text}' has an invalid month.")))?;
        let day: i32 = d
            .parse()
            .map_err(|_| CoreError::parse(format!("'{text}' has an invalid day.")))?;
        Self::new(year, month, day)
            .map_err(|_| CoreError::parse(format!("'{text}' is not a real date.")))
    }

    /// Parses the sheet's strict M/D/YYYY form (one or two digits for month and day).
    pub fn parse_mdy(input: &str) -> CoreResult<Self> {
        let text = input.trim();
        let parts: Vec<&str> = text.split('/').collect();
        if parts.len() != 3 || parts.iter().any(|p| p.is_empty()) {
            return Err(CoreError::parse(format!(
                "'{text}' is not a M/D/YYYY date."
            )));
        }
        if parts[0].len() > 2 || parts[1].len() > 2 || parts[2].len() != 4 {
            return Err(CoreError::parse(format!(
                "'{text}' is not a M/D/YYYY date."
            )));
        }
        if !parts.iter().all(|p| p.chars().all(|c| c.is_ascii_digit())) {
            return Err(CoreError::parse(format!(
                "'{text}' is not a M/D/YYYY date."
            )));
        }
        let month: i32 = parts[0]
            .parse()
            .map_err(|_| CoreError::parse(format!("'{text}' is not a valid date.")))?;
        let day: i32 = parts[1]
            .parse()
            .map_err(|_| CoreError::parse(format!("'{text}' is not a valid date.")))?;
        let year: i32 = parts[2]
            .parse()
            .map_err(|_| CoreError::parse(format!("'{text}' is not a valid date.")))?;
        Self::new(year, month, day)
            .map_err(|_| CoreError::parse(format!("'{text}' is not a real date.")))
    }

    pub fn to_iso(self) -> String {
        format!("{:04}-{:02}-{:02}", self.year, self.month, self.day)
    }

    pub fn to_mdy(self) -> String {
        format!("{}/{}/{}", self.month, self.day, self.year)
    }

    fn to_time_date(self) -> Date {
        let month = Month::try_from(self.month as u8).expect("validated month");
        Date::from_calendar_date(self.year, month, self.day as u8).expect("validated date")
    }

    pub fn add_days(self, days: i64) -> CoreResult<Self> {
        let date = self.to_time_date();
        let moved = date
            .checked_add(time::Duration::days(days))
            .ok_or_else(|| CoreError::validation("date", "The resulting date is out of range."))?;
        let next = Self {
            year: moved.year(),
            month: i32::from(u8::from(moved.month())),
            day: i32::from(moved.day()),
        };
        next.validate()
            .map_err(|_| CoreError::validation("date", "The resulting date is out of range."))?;
        Ok(next)
    }

    /// ISO weekday: Monday = 1, Sunday = 7.
    pub fn weekday(self) -> i64 {
        i64::from(self.to_time_date().weekday().number_from_monday())
    }

    /// Signed whole days from `self` to `other` (positive when `other` is later).
    pub fn days_until(self, other: Self) -> i64 {
        i64::from(other.to_time_date().to_julian_day() - self.to_time_date().to_julian_day())
    }

    /// Adds calendar months while honouring the original anchor day and clamping to the
    /// target month's length. Jan 31 + 1 month -> Feb 28/29; Mar 31 + 1 month -> Apr 30.
    pub fn add_months_anchored(self, months: i64, anchor_day: i64) -> CoreResult<Self> {
        let index = i64::from(self.year) * 12 + i64::from(self.month - 1) + months;
        let year = index.div_euclid(12) as i32;
        let month = index.rem_euclid(12) as i32 + 1;
        let day = anchor_day.min(i64::from(days_in_month(year, month)));
        Self::new(year, month, day as i32)
    }

    /// Adds years using the original anchor day. A 29 February anchor clamps to the 28th
    /// in common years and returns to the 29th in leap years.
    pub fn add_years_anchored(self, years: i32, anchor_day: i64) -> CoreResult<Self> {
        let year = self.year + years;
        let day = anchor_day.min(i64::from(days_in_month(year, self.month)));
        Self::new(year, self.month, day as i32)
    }

    /// Next occurrence of a day-of-month anchor on or after `self`, clamping short months.
    pub fn next_monthly_anchor_on_or_after(self, anchor_day: i64) -> CoreResult<Self> {
        let day = anchor_day.min(i64::from(days_in_month(self.year, self.month))) as i32;
        let this_month = Self::new(self.year, self.month, day)?;
        if this_month >= self {
            Ok(this_month)
        } else {
            self.add_months_anchored(1, anchor_day)
        }
    }

    /// Next occurrence of an ISO weekday on or after `self`.
    pub fn next_weekday_on_or_after(self, iso_weekday: i64) -> CoreResult<Self> {
        let delta = (iso_weekday - self.weekday()).rem_euclid(7);
        self.add_days(delta)
    }

    /// Next occurrence of a month/day anchor on or after `self`.
    pub fn next_yearly_anchor_on_or_after(
        self,
        anchor_month: i32,
        anchor_day: i64,
    ) -> CoreResult<Self> {
        let day = anchor_day.min(i64::from(days_in_month(self.year, anchor_month))) as i32;
        let candidate = Self::new(self.year, anchor_month, day)?;
        if candidate >= self {
            Ok(candidate)
        } else {
            let year = self.year + 1;
            let day = anchor_day.min(i64::from(days_in_month(year, anchor_month))) as i32;
            Self::new(year, anchor_month, day)
        }
    }
}

pub fn is_leap_year(year: i32) -> bool {
    (year % 4 == 0 && year % 100 != 0) || year % 400 == 0
}

pub fn days_in_month(year: i32, month: i32) -> i32 {
    match month {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 if is_leap_year(year) => 29,
        2 => 28,
        _ => 30,
    }
}

pub fn month_name(month: i32) -> &'static str {
    match month {
        1 => "Jan",
        2 => "Feb",
        3 => "Mar",
        4 => "Apr",
        5 => "May",
        6 => "Jun",
        7 => "Jul",
        8 => "Aug",
        9 => "Sep",
        10 => "Oct",
        11 => "Nov",
        12 => "Dec",
        _ => "",
    }
}

pub fn format_long_date(date: CivilDate) -> String {
    format!("{} {}, {}", month_name(date.month), date.day, date.year)
}

impl fmt::Display for CivilDate {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{:04}-{:02}-{:02}", self.year, self.month, self.day)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn d(y: i32, m: i32, day: i32) -> CivilDate {
        CivilDate::new(y, m, day).unwrap()
    }

    #[test]
    fn rejects_impossible_calendar_dates() {
        assert!(CivilDate::new(2027, 2, 29).is_err());
        assert!(CivilDate::new(2028, 2, 30).is_err());
        assert!(CivilDate::new(2027, 4, 31).is_err());
        assert!(CivilDate::new(2027, 13, 1).is_err());
        assert!(CivilDate::new(1899, 12, 31).is_err());
        assert!(CivilDate::new(2028, 2, 29).is_ok());
    }

    #[test]
    fn parses_both_date_formats_strictly() {
        assert_eq!(CivilDate::parse_iso("2027-01-06").unwrap(), d(2027, 1, 6));
        assert_eq!(CivilDate::parse_mdy("1/6/2027").unwrap(), d(2027, 1, 6));
        assert_eq!(CivilDate::parse_mdy("12/31/2027").unwrap(), d(2027, 12, 31));
        assert!(CivilDate::parse_mdy("2027-01-06").is_err());
        assert!(CivilDate::parse_mdy("1/6/27").is_err());
        assert!(CivilDate::parse_mdy("2/29/2027").is_err());
        assert!(CivilDate::parse_mdy("1/6/2027 extra").is_err());
        assert!(CivilDate::parse_iso("2027-1-6").is_err());
    }

    #[test]
    fn weekday_is_iso() {
        assert_eq!(d(2027, 1, 4).weekday(), 1); // Monday
        assert_eq!(d(2027, 1, 10).weekday(), 7); // Sunday
    }

    #[test]
    fn monthly_anchor_clamps_across_short_months_and_recovers() {
        let jan31 = d(2027, 1, 31);
        let feb = jan31.add_months_anchored(1, 31).unwrap();
        assert_eq!(feb, d(2027, 2, 28));
        let mar = feb.add_months_anchored(1, 31).unwrap();
        assert_eq!(mar, d(2027, 3, 31));
        let apr = mar.add_months_anchored(1, 31).unwrap();
        assert_eq!(apr, d(2027, 4, 30));
        let may = apr.add_months_anchored(1, 31).unwrap();
        assert_eq!(may, d(2027, 5, 31));
    }

    #[test]
    fn monthly_anchor_handles_leap_february() {
        assert_eq!(
            d(2028, 1, 31).add_months_anchored(1, 31).unwrap(),
            d(2028, 2, 29)
        );
        assert_eq!(
            d(2028, 2, 29).add_months_anchored(1, 31).unwrap(),
            d(2028, 3, 31)
        );
        assert_eq!(
            d(2027, 1, 30).add_months_anchored(1, 30).unwrap(),
            d(2027, 2, 28)
        );
    }

    #[test]
    fn yearly_feb_29_returns_in_leap_years() {
        let anchor = 29;
        let y2028 = d(2028, 2, 29);
        let y2029 = y2028.add_years_anchored(1, anchor).unwrap();
        let y2030 = y2029.add_years_anchored(1, anchor).unwrap();
        let y2031 = y2030.add_years_anchored(1, anchor).unwrap();
        let y2032 = y2031.add_years_anchored(1, anchor).unwrap();
        assert_eq!(y2029, d(2029, 2, 28));
        assert_eq!(y2030, d(2030, 2, 28));
        assert_eq!(y2031, d(2031, 2, 28));
        assert_eq!(y2032, d(2032, 2, 29));
        // A leap day anchor returning to a century non-leap year must still clamp.
        assert_eq!(
            d(2096, 2, 29).add_years_anchored(4, 29).unwrap(),
            d(2100, 2, 28)
        );
    }

    #[test]
    fn next_anchor_on_or_after_clamps() {
        assert_eq!(
            d(2027, 2, 10).next_monthly_anchor_on_or_after(31).unwrap(),
            d(2027, 2, 28)
        );
        assert_eq!(
            d(2027, 2, 28).next_monthly_anchor_on_or_after(31).unwrap(),
            d(2027, 2, 28)
        );
        assert_eq!(
            d(2027, 3, 1).next_monthly_anchor_on_or_after(31).unwrap(),
            d(2027, 3, 31)
        );
        assert_eq!(
            d(2028, 2, 28).next_monthly_anchor_on_or_after(31).unwrap(),
            d(2028, 2, 29)
        );
        assert_eq!(
            d(2027, 2, 10).next_monthly_anchor_on_or_after(15).unwrap(),
            d(2027, 2, 15)
        );
        assert_eq!(
            d(2027, 2, 15).next_monthly_anchor_on_or_after(15).unwrap(),
            d(2027, 2, 15)
        );
        assert_eq!(
            d(2027, 2, 20).next_monthly_anchor_on_or_after(15).unwrap(),
            d(2027, 3, 15)
        );
    }

    #[test]
    fn next_weekday_and_yearly_anchor() {
        assert_eq!(
            d(2027, 1, 6).next_weekday_on_or_after(1).unwrap(),
            d(2027, 1, 11)
        );
        assert_eq!(
            d(2027, 1, 4).next_weekday_on_or_after(1).unwrap(),
            d(2027, 1, 4)
        );
        assert_eq!(
            d(2029, 3, 1).next_yearly_anchor_on_or_after(2, 29).unwrap(),
            d(2030, 2, 28)
        );
        assert_eq!(
            d(2031, 1, 1).next_yearly_anchor_on_or_after(2, 29).unwrap(),
            d(2031, 2, 28)
        );
        assert_eq!(
            d(2031, 3, 1).next_yearly_anchor_on_or_after(2, 29).unwrap(),
            d(2032, 2, 29)
        );
    }
}
