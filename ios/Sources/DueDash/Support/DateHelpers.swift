import Foundation
import DueDashCore

extension CivilDate {
    init(date: Date, calendar: Calendar = .current) {
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        self.init(
            year: Int32(parts.year ?? 2000),
            month: Int32(parts.month ?? 1),
            day: Int32(parts.day ?? 1)
        )
    }

    /// Local noon on this calendar day; avoids DST edges when used as a DatePicker value.
    func date(calendar: Calendar = .current) -> Date {
        var parts = DateComponents()
        parts.year = Int(year)
        parts.month = Int(month)
        parts.day = Int(day)
        parts.hour = 12
        return calendar.date(from: parts) ?? Date()
    }

    var isoText: String {
        String(format: "%04d-%02d-%02d", year, month, day)
    }

    static func today(calendar: Calendar = .current) -> CivilDate {
        CivilDate(date: Date(), calendar: calendar)
    }
}

extension Date {
    static func civil(_ date: CivilDate, hour: Int = 0, minute: Int = 0, calendar: Calendar = .current) -> Date {
        var parts = DateComponents()
        parts.year = Int(date.year)
        parts.month = Int(date.month)
        parts.day = Int(date.day)
        parts.hour = hour
        parts.minute = minute
        parts.second = 0
        return calendar.date(from: parts) ?? Date()
    }
}

enum DeviceCalendar {
    static func today() -> CivilDate {
        CivilDate.today()
    }

    static func exportFileStamp(_ date: Date = Date()) -> String {
        let parts = Calendar.current.dateComponents([.year, .month, .day], from: date)
        return String(
            format: "%04d-%02d-%02d",
            parts.year ?? 2000,
            parts.month ?? 1,
            parts.day ?? 1
        )
    }
}
