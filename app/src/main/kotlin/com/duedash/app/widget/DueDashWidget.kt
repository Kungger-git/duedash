package com.duedash.app.widget

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.duedash.app.MainActivity
import com.duedash.app.background.BackgroundActions
import com.duedash.app.background.NotificationPublisher
import com.duedash.app.background.RefreshCoordinator
import com.duedash.app.data.SettingsRepository
import com.duedash.app.data.ThemeMode
import com.duedash.app.data.coreDatabasePath
import com.duedash.core.AgendaEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** One widget row; [amount] is null when app lock is on so peso figures stay hidden. */
data class WidgetRow(
    val itemId: String,
    val name: String,
    val status: String,
    val amount: String?,
    val revision: Long,
    val overdue: Boolean,
)

data class WidgetData(val rows: List<WidgetRow>, val hideAmounts: Boolean)

/** Pure projection from core agenda entries to widget rows (max 3). */
fun buildWidgetRows(entries: List<AgendaEntry>, hideAmounts: Boolean): List<WidgetRow> =
    entries.take(3).map { entry ->
        WidgetRow(
            itemId = entry.itemId,
            name = entry.name,
            status = entry.statusText,
            amount = if (hideAmounts) null else entry.amountText,
            revision = entry.revision,
            overdue = entry.daysUntil < 0,
        )
    }

class DueDashWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appContext = context.applicationContext
        val settings = SettingsRepository(appContext)
        val hideAmounts = runCatching { settings.appLockEnabled.first() }.getOrDefault(false)
        val themeMode = runCatching { settings.themeMode.first() }.getOrDefault(ThemeMode.DARK)
        val entries = withContext(Dispatchers.IO) {
            runCatching { BackgroundActions(coreDatabasePath(appContext)).agenda(limit = 3) }
                .getOrElse { emptyList() }
        }
        val data = WidgetData(buildWidgetRows(entries, hideAmounts), hideAmounts)
        val dark = resolveDark(appContext, themeMode)
        provideContent {
            DueDashWidgetContent(data, dark)
        }
    }
}

private fun resolveDark(context: Context, mode: ThemeMode): Boolean = when (mode) {
    ThemeMode.DARK -> true
    ThemeMode.LIGHT -> false
    ThemeMode.SYSTEM ->
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
}

private object WidgetColors {
    val darkBackground = Color(0xFF0B0D10)
    val darkSurface = Color(0xFF12151A)
    val darkText = Color(0xFFECEFF4)
    val darkMuted = Color(0xFFA6AEBB)
    val darkOverdue = Color(0xFFFF7B72)
    val darkAccent = Color(0xFFF2C14E)
    val darkOnAccent = Color(0xFF1A1408)

    val lightBackground = Color(0xFFF5F2EB)
    val lightSurface = Color(0xFFFFFFFF)
    val lightText = Color(0xFF1B1A17)
    val lightMuted = Color(0xFF63605A)
    val lightOverdue = Color(0xFFB3261E)
    val lightAccent = Color(0xFF7A5200)
    val lightOnAccent = Color(0xFFFFFFFF)
}

@Composable
private fun DueDashWidgetContent(data: WidgetData, dark: Boolean) {
    val background = ColorProvider(if (dark) WidgetColors.darkBackground else WidgetColors.lightBackground)
    val text = ColorProvider(if (dark) WidgetColors.darkText else WidgetColors.lightText)
    val muted = ColorProvider(if (dark) WidgetColors.darkMuted else WidgetColors.lightMuted)
    val overdue = ColorProvider(if (dark) WidgetColors.darkOverdue else WidgetColors.lightOverdue)
    val accent = ColorProvider(if (dark) WidgetColors.darkAccent else WidgetColors.lightAccent)
    val onAccent = ColorProvider(if (dark) WidgetColors.darkOnAccent else WidgetColors.lightOnAccent)
    val card = ColorProvider(if (dark) WidgetColors.darkSurface else WidgetColors.lightSurface)

    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(background)
            .cornerRadius(16.dp)
            .appWidgetBackground()
            .padding(12.dp),
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "DueDash",
                style = TextStyle(color = text, fontWeight = FontWeight.Bold, fontSize = 14.sp),
                modifier = GlanceModifier.defaultWeight(),
            )
            Text(
                text = "Open",
                style = TextStyle(color = accent, fontWeight = FontWeight.Medium, fontSize = 12.sp),
                modifier = GlanceModifier.clickable(actionStartActivity<MainActivity>()),
            )
        }
        Spacer(GlanceModifier.height(6.dp))
        if (data.rows.isEmpty()) {
            Text(
                text = "Nothing due",
                style = TextStyle(color = muted, fontSize = 13.sp),
            )
        } else {
            data.rows.forEachIndexed { index, row ->
                if (index > 0) Spacer(GlanceModifier.height(4.dp))
                Row(
                    modifier = GlanceModifier
                        .fillMaxWidth()
                        .background(card)
                        .cornerRadius(10.dp)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = GlanceModifier.defaultWeight()) {
                        Text(
                            text = row.name,
                            maxLines = 1,
                            style = TextStyle(
                                color = text,
                                fontWeight = FontWeight.Medium,
                                fontSize = 13.sp,
                            ),
                        )
                        Text(
                            text = row.status,
                            maxLines = 1,
                            style = TextStyle(
                                color = if (row.overdue) overdue else muted,
                                fontSize = 11.sp,
                            ),
                        )
                    }
                    if (row.amount != null) {
                        Spacer(GlanceModifier.width(6.dp))
                        Text(
                            text = row.amount,
                            maxLines = 1,
                            style = TextStyle(
                                color = text,
                                fontWeight = FontWeight.Medium,
                                fontSize = 12.sp,
                            ),
                        )
                    }
                    Spacer(GlanceModifier.width(8.dp))
                    Text(
                        text = "Pay",
                        style = TextStyle(
                            color = onAccent,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                        ),
                        modifier = GlanceModifier
                            .background(accent)
                            .cornerRadius(8.dp)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .clickable(
                                actionRunCallback<PayItemAction>(
                                    actionParametersOf(
                                        ItemIdKey to row.itemId,
                                        RevisionKey to row.revision,
                                    ),
                                ),
                            ),
                    )
                }
            }
        }
    }
}

val ItemIdKey = ActionParameters.Key<String>("item_id")
val RevisionKey = ActionParameters.Key<Long>("revision")

/** Widget Pay button: full payment via the Rust core, then refresh notifications and widgets. */
class PayItemAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val itemId = parameters[ItemIdKey] ?: return
        val revision = parameters[RevisionKey] ?: return
        WidgetActions.pay(context, itemId, revision)
    }
}

object WidgetActions {
    suspend fun pay(context: Context, itemId: String, revision: Long) {
        val appContext = context.applicationContext
        val actions = BackgroundActions(coreDatabasePath(appContext))
        val result = withContext(Dispatchers.IO) {
            actions.markPaid(itemId, "widget:$itemId:$revision")
        }
        if (result.paymentId != null) {
            NotificationPublisher.cancelReminder(appContext, itemId)
        }
        RefreshCoordinator.refreshAll(appContext)
    }
}
