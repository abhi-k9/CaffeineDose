package io.github.abhik9.caffeinedose.widget

import android.app.AlarmManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT
import android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH
import android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT
import android.appwidget.AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration.ORIENTATION_PORTRAIT
import android.os.Build.VERSION.SDK_INT
import android.os.Build.VERSION_CODES.S
import android.os.Bundle
import android.os.SystemClock
import android.util.SizeF
import android.widget.RemoteViews
import androidx.annotation.ColorRes
import androidx.annotation.IdRes
import androidx.annotation.RequiresApi
import io.github.abhik9.caffeinedose.R
import io.github.abhik9.caffeinedose.awake.AwakeState
import io.github.abhik9.caffeinedose.core.Timer
import io.github.abhik9.caffeinedose.core.WidgetLayout
import io.github.abhik9.caffeinedose.diagnostics.diagnostics
import io.github.abhik9.caffeinedose.settings.SettingsStore
import io.github.abhik9.caffeinedose.system.endTime

/**
 * The home screen widget: like the Quick Settings tile, it shows whether the screen is kept on and until when, and a tap
 * toggles the timer (see [WidgetToggleReceiver]). It adapts to its size with the [WidgetLayout]s.
 *
 * The widgets are updated after every timer operation, and at the deadline of the timer by an alarm: the end of the timer
 * otherwise goes unnoticed if the app process died in the meantime.
 */
internal object AwakeWidget {

    /** Refresh every installed widget from the latest requested timer. */
    fun updateAll(context: Context) {
        val manager = context.getSystemService(AppWidgetManager::class.java) ?: return
        update(context, manager) {
            manager.getAppWidgetIds(ComponentName(context, AwakeWidgetProvider::class.java))
        }
    }

    /**
     * Refreshes the widgets within [REFRESH_WINDOW] after the deadline of [timer], or cancels the refresh when `null`.
     * Not exact, which would need a permission, and non-waking: the widgets can't be seen before the device wakes up.
     */
    private fun scheduleRefresh(context: Context, timer: Timer?) {
        if (timer == null) {
            cancelRefresh(context)
        } else {
            val alarms = context.getSystemService(AlarmManager::class.java) ?: return
            // A second after the deadline, so that the timer has ended by then.
            val start = maxOf(timer.deadline, SystemClock.elapsedRealtime()) + 1_000L
            alarms.setWindow(AlarmManager.ELAPSED_REALTIME, start, REFRESH_WINDOW, WidgetToggleReceiver.refreshIntent(context))
        }
    }

    fun cancelRefresh(context: Context) {
        val refresh = WidgetToggleReceiver.existingRefreshIntent(context) ?: return
        context.getSystemService(AlarmManager::class.java)?.cancel(refresh)
    }

    /** The shortest window the system allows (since Android 12), in milliseconds. */
    private const val REFRESH_WINDOW = 10 * 60 * 1_000L

    /**
     * Shows the current timer on the widgets [ids]. Widgets are updated after every timer operation, which must not
     * fail because of them.
     */
    fun update(context: Context, manager: AppWidgetManager, ids: () -> IntArray) {
        try {
            val widgetIds = ids()
            if (widgetIds.isEmpty()) return
            val timer = AwakeState.timer
            val content = WidgetContent(context, timer)
            if (SDK_INT >= S) {
                manager.updateAppWidget(widgetIds, content.responsiveViews())
            } else {
                for (id in widgetIds) {
                    val layout = layoutOf(context, manager.getAppWidgetOptions(id))
                    manager.updateAppWidget(id, content.views(layout))
                }
            }
            // Includes the first widget added mid-timer and the 24-hour safety deadline of charging timers.
            scheduleRefresh(context, timer)
        } catch (e: RuntimeException) {
            context.diagnostics.warn("widget: update failed", e)
        }
    }

    /**
     * Before Android 12, the layout that fits the current size: in portrait, the widget is as wide as its minimum width
     * and as high as its maximum height, and conversely in landscape.
     */
    private fun layoutOf(context: Context, options: Bundle): WidgetLayout {
        val portrait = context.resources.configuration.orientation == ORIENTATION_PORTRAIT
        val width = options.getInt(if (portrait) OPTION_APPWIDGET_MIN_WIDTH else OPTION_APPWIDGET_MAX_WIDTH)
        val height = options.getInt(if (portrait) OPTION_APPWIDGET_MAX_HEIGHT else OPTION_APPWIDGET_MIN_HEIGHT)
        // Not known yet, e.g. right after the widget has been added: its default size.
        if (width == 0 || height == 0) return WidgetLayout.STACKED
        return WidgetLayout.forSize(width.toFloat(), height.toFloat())
    }

    /** One tap token and formatted end time per update, shared by every widget and responsive layout. */
    private class WidgetContent(private val context: Context, timer: Timer?) {
        private val tap = WidgetToggleReceiver.pendingIntent(context)
        private val content = if (timer != null) R.color.widget_on_content else R.color.widget_off_content
        private val background = if (timer != null) R.drawable.widget_background_on else R.drawable.widget_background_off
        private val state: String
        private val description: String

        init {
            when {
                timer == null -> {
                    state = context.getString(R.string.shortcut_idle)
                    description = context.getString(R.string.widget_description_off)
                }
                timer.untilUnplugged -> {
                    state = context.getString(R.string.until_unplugged)
                    description = context.getString(R.string.widget_description_unplugged)
                }
                else -> {
                    val end = context.endTime(timer)
                    state = context.getString(R.string.until, end)
                    val cycle = SettingsStore.from(context).cycleEnabled
                    description = context.getString(if (cycle) R.string.widget_description_cycle else R.string.widget_description_on, end)
                }
            }
        }

        /** The launcher chooses the largest layout that fits, including during a resize. */
        @RequiresApi(S)
        fun responsiveViews() = RemoteViews(WidgetLayout.entries.associate { SizeF(it.minWidthDp, it.minHeightDp) to views(it) })

        fun views(layout: WidgetLayout) = RemoteViews(context.packageName, layout.resource).apply {
            setInt(android.R.id.background, "setBackgroundResource", background)
            setThemeColor(context, R.id.widget_icon, "setColorFilter", content)
            if (layout.showsTitle) setThemeColor(context, R.id.widget_title, "setTextColor", content)
            if (layout.showsState) {
                setTextViewText(R.id.widget_state, state)
                setThemeColor(context, R.id.widget_state, "setTextColor", content)
            }
            setContentDescription(android.R.id.background, description)
            setOnClickPendingIntent(android.R.id.background, tap)
        }
    }

    private val WidgetLayout.resource: Int
        get() = when (this) {
            WidgetLayout.ICON -> R.layout.widget_icon
            WidgetLayout.STACKED -> R.layout.widget_stacked
            WidgetLayout.ROW -> R.layout.widget_row
        }

    /**
     * Since Android 12, the launcher resolves [color] itself, so that dynamic colors and dark mode follow the system.
     * Before, the app resolves it: its night mode is then the system one.
     */
    private fun RemoteViews.setThemeColor(context: Context, @IdRes viewId: Int, method: String, @ColorRes color: Int) {
        if (SDK_INT >= S) setColor(viewId, method, color) else setInt(viewId, method, context.getColor(color))
    }
}
