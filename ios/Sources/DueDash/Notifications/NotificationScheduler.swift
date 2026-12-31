import Foundation
import UserNotifications
import UIKit
import DueDashCore

enum DueDashNotificationAction {
    case markPaid(itemId: String, commandId: String)
    case undoPayment(paymentId: String, itemId: String?)
}

/// Buffers notification actions until the app model has attached its handler, so an
/// action that launches the process is never dropped.
final class NotificationActionInbox {
    static let shared = NotificationActionInbox()

    private let lock = NSLock()
    private var pending: [DueDashNotificationAction] = []
    private var handler: (@MainActor (DueDashNotificationAction) -> Void)?

    func setHandler(_ handler: @escaping @MainActor (DueDashNotificationAction) -> Void) {
        lock.lock()
        self.handler = handler
        let queued = pending
        pending.removeAll()
        lock.unlock()
        for action in queued {
            Task { @MainActor in handler(action) }
        }
    }

    func deliver(_ action: DueDashNotificationAction) {
        lock.lock()
        if let handler {
            lock.unlock()
            Task { @MainActor in handler(action) }
        } else {
            pending.append(action)
            lock.unlock()
        }
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        let center = UNUserNotificationCenter.current()
        center.delegate = self
        NotificationScheduler.registerCategories()
        // Ensure the shared model exists early so a cold-launch notification action
        // finds its handler ready. Debug QA self-check uses isolated scratch storage.
        #if DEBUG
        let isQASelfCheck = QASelfCheck.isRequested
        #else
        let isQASelfCheck = false
        #endif
        if !isQASelfCheck {
            Task { @MainActor in
                _ = AppEnvironment.shared
            }
        }
        return true
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        completionHandler([.banner, .list, .sound])
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        let info = response.notification.request.content.userInfo
        if response.actionIdentifier == NotificationScheduler.markPaidAction {
            if let itemId = info["item_id"] as? String {
                let commandId = (info["command_id"] as? String) ?? response.notification.request.identifier
                NotificationActionInbox.shared.deliver(.markPaid(itemId: itemId, commandId: commandId))
            }
        } else if response.actionIdentifier == NotificationScheduler.undoPaymentAction {
            if let paymentId = info["payment_id"] as? String {
                NotificationActionInbox.shared.deliver(
                    .undoPayment(paymentId: paymentId, itemId: info["item_id"] as? String)
                )
            }
        }
        completionHandler()
    }
}

/// Schedules local due reminders at 09:00 local time (three days before and on the due
/// day), capped at 64 pending requests, and posts the "marked paid" Undo confirmation.
enum NotificationScheduler {
    static let reminderPrefix = "duedash.reminder."
    static let paidPrefix = "duedash.paid."
    static let reminderCategory = "DUEDASH_REMINDER"
    static let paidCategory = "DUEDASH_PAID"
    static let markPaidAction = "DUEDASH_MARK_PAID"
    static let undoPaymentAction = "DUEDASH_UNDO_PAYMENT"
    static let triggerHour = 9
    static let maxPending = 64

    static func registerCategories() {
        let markPaid = UNNotificationAction(
            identifier: markPaidAction,
            title: "Mark paid",
            options: [.foreground]
        )
        let reminder = UNNotificationCategory(
            identifier: reminderCategory,
            actions: [markPaid],
            intentIdentifiers: [],
            options: []
        )
        let undo = UNNotificationAction(
            identifier: undoPaymentAction,
            title: "Undo",
            options: [.foreground]
        )
        let paid = UNNotificationCategory(
            identifier: paidCategory,
            actions: [undo],
            intentIdentifiers: [],
            options: []
        )
        UNUserNotificationCenter.current().setNotificationCategories([reminder, paid])
    }

    private struct ScheduledReminder {
        let event: ReminderEvent
        let fireDate: Date
        let identifier: String
        let commandId: String
    }

    /// Replaces all pending reminder requests with the nearest future events. Immediate
    /// paid confirmations already pending are counted against the system's 64 limit.
    /// Delivered reminders whose item/due-date/revision is no longer active are removed.
    static func reschedule(
        events: [ReminderEvent],
        activeAgenda: [AgendaEntry],
        hideAmounts: Bool,
        now: Date = Date()
    ) async {
        let calendar = Calendar.current
        let mapped: [ScheduledReminder] = events.compactMap { event in
            let fireDate = Date.civil(event.triggerDate, hour: triggerHour, calendar: calendar)
            guard fireDate > now else { return nil }
            let commandId = UUID().uuidString
            let kind = event.kind == .dueToday ? "today" : "in3"
            let identifier = "\(reminderPrefix)\(event.itemId).\(kind).\(event.triggerDate.isoText).\(commandId)"
            return ScheduledReminder(event: event, fireDate: fireDate, identifier: identifier, commandId: commandId)
        }.sorted { lhs, rhs in
            if lhs.fireDate != rhs.fireDate { return lhs.fireDate < rhs.fireDate }
            if lhs.event.dueDate.isoText != rhs.event.dueDate.isoText {
                return lhs.event.dueDate.isoText < rhs.event.dueDate.isoText
            }
            return lhs.event.name.localizedCaseInsensitiveCompare(rhs.event.name) == .orderedAscending
        }

        let center = UNUserNotificationCenter.current()
        let pending = await center.pendingNotificationRequests()
        let oldReminderIds = pending
            .filter { $0.identifier.hasPrefix(reminderPrefix) }
            .map(\.identifier)
        if !oldReminderIds.isEmpty {
            center.removePendingNotificationRequests(withIdentifiers: oldReminderIds)
        }
        let reserved = pending.filter { !$0.identifier.hasPrefix(reminderPrefix) }.count
        let capacity = max(0, maxPending - reserved)

        for item in mapped.prefix(capacity) {
            let content = UNMutableNotificationContent()
            content.title = item.event.title
            content.body = hideAmounts ? item.event.bodyHidden : item.event.bodyWithAmount
            content.sound = .default
            content.categoryIdentifier = reminderCategory
            content.userInfo = [
                "item_id": item.event.itemId,
                "command_id": item.commandId,
                "due_date": item.event.dueDate.isoText,
                "revision": item.event.revision,
            ]
            var parts = calendar.dateComponents([.year, .month, .day], from: item.fireDate)
            parts.hour = triggerHour
            parts.minute = 0
            parts.second = 0
            let trigger = UNCalendarNotificationTrigger(dateMatching: parts, repeats: false)
            let request = UNNotificationRequest(identifier: item.identifier, content: content, trigger: trigger)
            try? await center.add(request)
        }
        await syncDeliveredReminders(activeAgenda: activeAgenda)
    }

    private static func reminderKey(itemId: String, dueDate: String, revision: Int64) -> String {
        "\(itemId)|\(dueDate)|\(revision)"
    }

    /// Drops delivered reminder notifications whose item was paid, deleted or edited,
    /// mirroring Android `NotificationPublisher.syncReminders`.
    private static func syncDeliveredReminders(activeAgenda: [AgendaEntry]) async {
        let validKeys = Set(activeAgenda.map {
            reminderKey(itemId: $0.itemId, dueDate: $0.dueDate.isoText, revision: $0.revision)
        })
        let center = UNUserNotificationCenter.current()
        let delivered = await center.deliveredNotifications()
        let staleIds = delivered.compactMap { notification -> String? in
            guard notification.request.identifier.hasPrefix(reminderPrefix) else { return nil }
            let info = notification.request.content.userInfo
            let itemId = info["item_id"] as? String ?? ""
            let dueDate = info["due_date"] as? String ?? ""
            let revision = (info["revision"] as? NSNumber)?.int64Value ?? -1
            let key = reminderKey(itemId: itemId, dueDate: dueDate, revision: revision)
            return validKeys.contains(key) ? nil : notification.request.identifier
        }
        if !staleIds.isEmpty {
            center.removeDeliveredNotifications(withIdentifiers: staleIds)
        }
    }

    /// Immediate confirmation with an Undo action after a reminder's Mark paid action.
    static func postPaidConfirmation(
        itemId: String,
        itemName: String,
        amountText: String?,
        paymentId: String,
        hideAmounts: Bool
    ) async {
        let center = UNUserNotificationCenter.current()
        let content = UNMutableNotificationContent()
        content.title = "\(itemName) marked paid"
        let detail: String
        if hideAmounts || amountText?.isEmpty != false {
            detail = "Payment recorded"
        } else {
            detail = "Payment recorded · \(amountText ?? "")"
        }
        content.body = detail
        content.sound = .default
        content.categoryIdentifier = paidCategory
        content.userInfo = ["item_id": itemId, "payment_id": paymentId]
        let request = UNNotificationRequest(
            identifier: "\(paidPrefix)\(itemId)",
            content: content,
            trigger: nil
        )
        try? await center.add(request)
    }

    /// Removes pending and delivered reminders for one item after it is paid.
    static func cancelReminders(itemId: String) async {
        let center = UNUserNotificationCenter.current()
        let itemPrefix = "\(reminderPrefix)\(itemId)."
        let pending = await center.pendingNotificationRequests()
        let pendingIds = pending
            .filter {
                $0.identifier.hasPrefix(itemPrefix)
                    || (($0.content.userInfo["item_id"] as? String) == itemId
                        && $0.identifier.hasPrefix(reminderPrefix))
            }
            .map(\.identifier)
        if !pendingIds.isEmpty {
            center.removePendingNotificationRequests(withIdentifiers: pendingIds)
        }
        await clearDeliveredReminders(itemId: itemId)
    }

    /// Removes already-delivered reminder notifications for an item after it is paid.
    static func clearDeliveredReminders(itemId: String) async {
        let center = UNUserNotificationCenter.current()
        let delivered = await center.deliveredNotifications()
        let ids = delivered
            .filter {
                $0.request.identifier.hasPrefix(reminderPrefix)
                    && ($0.request.content.userInfo["item_id"] as? String) == itemId
            }
            .map(\.request.identifier)
        if !ids.isEmpty {
            center.removeDeliveredNotifications(withIdentifiers: ids)
        }
    }

    static func cancelPaid(itemId: String) async {
        let center = UNUserNotificationCenter.current()
        let identifier = "\(paidPrefix)\(itemId)"
        center.removePendingNotificationRequests(withIdentifiers: [identifier])
        center.removeDeliveredNotifications(withIdentifiers: [identifier])
    }

    static func cancelAllReminders() async {
        let center = UNUserNotificationCenter.current()
        let pending = await center.pendingNotificationRequests()
        let pendingIds = pending
            .filter { $0.identifier.hasPrefix(reminderPrefix) }
            .map(\.identifier)
        if !pendingIds.isEmpty {
            center.removePendingNotificationRequests(withIdentifiers: pendingIds)
        }
        let delivered = await center.deliveredNotifications()
        let deliveredIds = delivered
            .filter { $0.request.identifier.hasPrefix(reminderPrefix) }
            .map(\.request.identifier)
        if !deliveredIds.isEmpty {
            center.removeDeliveredNotifications(withIdentifiers: deliveredIds)
        }
    }

    static func authorizationStatus() async -> UNAuthorizationStatus {
        await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
    }

    static func requestAuthorization() async -> Bool {
        (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge])) ?? false
    }

    static func openSystemSettings() {
        DispatchQueue.main.async {
            if let url = URL(string: UIApplication.openSettingsURLString) {
                UIApplication.shared.open(url)
            }
        }
    }
}
