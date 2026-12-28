package slop.miho.chumpy.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.VpnService
import android.os.Build
import android.util.TypedValue
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import slop.miho.chumpy.ChumpyApp
import slop.miho.chumpy.Graph
import slop.miho.chumpy.MainActivity
import slop.miho.chumpy.R
import slop.miho.chumpy.core.ChumpyVpnService
import slop.miho.chumpy.core.CoreConfigFile
import slop.miho.chumpy.core.TunnelState
import slop.miho.chumpy.data.ConnectionStore
import slop.miho.chumpy.data.SettingsStore
import slop.miho.chumpy.data.ThemeMode
import slop.miho.chumpy.db.SubscriptionEntity
import slop.miho.chumpy.ui.components.splitLeadingFlag
import slop.miho.chumpy.ui.theme.orbWidgetColors
import slop.miho.chumpy.xray.XrayConfigBuilder
import java.util.Locale

/** Shared broadcast coordinator for the three extended home-screen widgets. */
object ChumpyWidgets {
    const val ACTION_REPAINT = "slop.miho.chumpy.widget.REPAINT"
    const val ACTION_SPEED_TICK = "slop.miho.chumpy.widget.SPEED_TICK"
    internal const val ACTION_TOGGLE = "slop.miho.chumpy.widget.EXT_TOGGLE"
    internal const val ACTION_PING = "slop.miho.chumpy.widget.EXT_PING"

    private val extendedClasses = listOf(
        CompactWidget::class.java,
        StripWidget::class.java,
        ExpandedWidget::class.java,
    )

    private val speedClasses = listOf(
        StripWidget::class.java,
        ExpandedWidget::class.java,
    )

    /** Broadcasts a full repaint to the compact, strip, and expanded widgets. */
    fun tellExtended(context: Context) {
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app) ?: return
        extendedClasses.forEach { cls ->
            val ids = runCatching { manager.getAppWidgetIds(ComponentName(app, cls)) }.getOrDefault(IntArray(0))
            if (ids.isNotEmpty()) {
                app.sendBroadcast(Intent(app, cls).setAction(ACTION_REPAINT))
            }
        }
    }

    /** Broadcasts a full repaint to ALL widgets (orb + compact + strip + expanded). */
    fun tellAll(context: Context) {
        OrbWidget.tell(context)
    }

    /** Throttled live-speed refresh targeting only widgets that display real-time throughput. */
    fun tellSpeedWidgets(context: Context) {
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app) ?: return
        speedClasses.forEach { cls ->
            val ids = runCatching { manager.getAppWidgetIds(ComponentName(app, cls)) }.getOrDefault(IntArray(0))
            if (ids.isNotEmpty()) {
                app.sendBroadcast(Intent(app, cls).setAction(ACTION_SPEED_TICK))
            }
        }
    }

    /** True only when at least one speed-displaying widget (4×1 or 4×2) is placed on the launcher. */
    fun hasLiveSpeedWidgets(context: Context): Boolean {
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app) ?: return false
        return speedClasses.any { cls ->
            runCatching { manager.getAppWidgetIds(ComponentName(app, cls)).isNotEmpty() }.getOrDefault(false)
        }
    }

    /** Formats subscription-userinfo fields cleanly for widget rendering; pure JVM testable helper. */
    fun formatSubscriptionNumbers(
        uploadBytes: Long,
        downloadBytes: Long,
        totalBytes: Long,
        expireEpochSeconds: Long,
        nowEpochSeconds: Long,
        formatExpired: () -> String,
        formatInfinite: () -> String,
        formatDaysLeft: (Int) -> String,
        formatHoursLeft: (Long) -> String,
        formatUnlimited: () -> String,
        formatConsumed: (String, String) -> String,
    ): WidgetSubscriptionInfo {
        val used = (uploadBytes.coerceAtLeast(0L) + downloadBytes.coerceAtLeast(0L))
        val secondsLeft = if (expireEpochSeconds > 0L) expireEpochSeconds - nowEpochSeconds else Long.MAX_VALUE
        val isExpired = expireEpochSeconds > 0L && secondsLeft <= 0L
        val daysLabel = when {
            expireEpochSeconds <= 0L -> null
            secondsLeft <= 0L -> formatExpired()
            secondsLeft / 86_400L > 365L -> formatInfinite()
            secondsLeft / 86_400L >= 1L -> formatDaysLeft((secondsLeft / 86_400L).toInt())
            else -> formatHoursLeft((secondsLeft / 3_600L).coerceAtLeast(1L))
        }
        val trafficLabel = if (used > 0L || totalBytes > 0L) {
            formatConsumed(
                formatBytesBinary(used),
                if (totalBytes > 0L) formatBytesBinary(totalBytes) else formatUnlimited(),
            )
        } else {
            null
        }
        val progress = when {
            isExpired -> 1f
            totalBytes > 0L -> ((totalBytes - used).coerceAtLeast(0L).toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            expireEpochSeconds > 0L -> (secondsLeft.toFloat() / (86_400f * 30f)).coerceIn(0f, 1f)
            else -> null
        }
        return WidgetSubscriptionInfo(
            daysLabel = daysLabel,
            trafficLabel = trafficLabel,
            progress = progress,
            isExpired = isExpired,
        )
    }

    internal fun formatBytesBinary(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        if (bytes < 1024L) return "$bytes B"
        val units = listOf("KiB", "MiB", "GiB", "TiB")
        var value = bytes.toDouble()
        var unit = -1
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        return String.format(Locale.getDefault(), "%.1f %s", value, units[unit])
    }
}

abstract class BaseInfoWidget : AppWidgetProvider() {
    abstract val kind: ExtendedWidgetKind
    abstract val layoutRes: Int
    abstract val defaultWidthDp: Int
    abstract val defaultHeightDp: Int
    abstract val requestCodeBase: Int

    companion object {
        private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        private val repaintLock = Mutex()
        private val actionLock = Mutex()
        private const val STATE_WAIT_MILLIS = 1_500L
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            AppWidgetManager.ACTION_APPWIDGET_UPDATE -> {
                val ids = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS)
                val single = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
                when {
                    ids != null && ids.isNotEmpty() -> goAsyncUpdate(context, ids)
                    single != AppWidgetManager.INVALID_APPWIDGET_ID -> goAsyncUpdate(context, intArrayOf(single))
                    else -> goAsyncUpdate(context, allIds(context))
                }
            }

            AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED -> {
                val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
                if (id != AppWidgetManager.INVALID_APPWIDGET_ID) goAsyncUpdate(context, intArrayOf(id))
            }

            ChumpyWidgets.ACTION_REPAINT, ChumpyWidgets.ACTION_SPEED_TICK -> {
                val ids = allIds(context)
                if (ids.isNotEmpty()) goAsyncUpdate(context, ids)
            }

            ChumpyWidgets.ACTION_TOGGLE -> goAsyncAction(context) {
                actionLock.withLock { toggle(context) }
                repaint(context)
            }

            ChumpyWidgets.ACTION_PING -> goAsyncAction(context) {
                measurePing(context)
            }
        }
    }

    private fun allIds(context: Context): IntArray =
        AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, this::class.java))

    private fun goAsyncUpdate(context: Context, ids: IntArray) {
        if (ids.isEmpty()) return
        val pending = goAsync()
        scope.launch {
            try {
                repaint(context, ids)
            } finally {
                pending.finish()
            }
        }
    }

    private fun goAsyncAction(context: Context, block: suspend () -> Unit) {
        val pending = goAsync()
        scope.launch {
            try {
                kotlinx.coroutines.withTimeout(9_000L) { block() }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
                android.util.Log.e("Chumpy/Widget", "Extended widget action failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun toggle(context: Context) {
        when (currentState()) {
            TunnelState.UP, TunnelState.CONNECTING -> ChumpyVpnService.startDisconnect(context)
            TunnelState.DISCONNECTING -> Unit
            TunnelState.DOWN -> {
                if (!CoreConfigFile.has(context) || VpnService.prepare(context) != null) return
                val profile = OrbWidget.selectedProfile(context) ?: return
                OrbWidget.handOffConfig(context, profile)
                ChumpyVpnService.startConnect(context)
            }
        }
    }

    private suspend fun measurePing(context: Context) {
        WidgetTelemetryStore.update(context) { it.copy(pingMillis = WidgetTelemetry.PING_MEASURING) }
        ChumpyWidgets.tellAll(context)
        val state = currentState()
        val testUrl = ConnectionStore.current(context).delayTestUrl
        val result = if (state == TunnelState.UP) {
            ChumpyApp.tunnelClient.measureLiveDelay(testUrl)
        } else {
            val profile = OrbWidget.selectedProfile(context)
            if (profile != null) {
                val measured = runCatching {
                    ChumpyApp.tunnelClient.measureDelay(XrayConfigBuilder.buildTest(profile), testUrl, retryTimeout = false)
                }.getOrNull()
                if (measured != null) {
                    runCatching { Graph.subscriptions.setProfileDelay(profile.id, measured, System.currentTimeMillis()) }
                }
                measured
            } else null
        }
        val storedPing = result?.takeIf { it >= 0L } ?: WidgetTelemetry.PING_FAILED
        WidgetTelemetryStore.update(context) { it.copy(pingMillis = storedPing) }
        ChumpyWidgets.tellAll(context)
    }

    private suspend fun repaint(context: Context, ids: IntArray = allIds(context)) {
        if (ids.isEmpty()) return
        repaintLock.withLock {
            val manager = AppWidgetManager.getInstance(context)
            val data = resolveData(context)
            val colors = orbWidgetColors(context, widgetDarkTheme(context))
            for (id in ids) {
                val (width, height) = sizeOf(context, manager, id) ?: continue
                val bitmap = ExpandedWidgetRenderer.render(context, kind, width, height, data, colors)
                manager.updateAppWidget(id, buildViews(context, bitmap, data, width, height))
            }
        }
    }

    private fun buildViews(
        context: Context,
        bitmap: android.graphics.Bitmap,
        data: ExtendedWidgetData,
        width: Int,
        height: Int,
    ): RemoteViews {
        val views = RemoteViews(context.packageName, layoutRes)
        views.setImageViewBitmap(R.id.wgt_ext_visual, bitmap)

        val open = PendingIntent.getActivity(
            context,
            requestCodeBase,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        views.setOnClickPendingIntent(R.id.wgt_ext_open, open)

        val ready = CoreConfigFile.has(context) && VpnService.prepare(context) == null
        val toggleIntent = if (ready) {
            PendingIntent.getBroadcast(
                context,
                requestCodeBase + 1,
                Intent(context, this::class.java).setAction(ChumpyWidgets.ACTION_TOGGLE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        } else {
            open
        }
        views.setOnClickPendingIntent(R.id.wgt_ext_toggle, toggleIntent)
        views.setContentDescription(
            R.id.wgt_ext_toggle,
            context.getString(
                when {
                    !ready -> R.string.widget_setup
                    data.state == TunnelState.UP -> R.string.widget_disconnect
                    else -> R.string.widget_connect
                },
            ),
        )
        frameZone(context, views, width, height, R.id.wgt_ext_toggle) { w, h ->
            ExtendedWidgetGeometry.toggleBox(kind, w, h)
        }

        if (kind != ExtendedWidgetKind.COMPACT_2X1) {
            val pingIntent = PendingIntent.getBroadcast(
                context,
                requestCodeBase + 2,
                Intent(context, this::class.java).setAction(ChumpyWidgets.ACTION_PING),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.wgt_ext_ping, pingIntent)
            views.setContentDescription(R.id.wgt_ext_ping, context.getString(R.string.widget_ping_refresh))
            frameZone(context, views, width, height, R.id.wgt_ext_ping) { w, h ->
                ExtendedWidgetGeometry.pingBox(kind, w, h)
            }
        }
        return views
    }

    private fun frameZone(
        context: Context,
        views: RemoteViews,
        width: Int,
        height: Int,
        viewId: Int,
        box: (Float, Float) -> WidgetRenderer.FrameF?,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val rect = box(width.toFloat(), height.toFloat()) ?: return
        val density = context.resources.displayMetrics.density
        fun dp(px: Float) = px / density
        views.setViewLayoutWidth(viewId, dp(rect.width()), TypedValue.COMPLEX_UNIT_DIP)
        views.setViewLayoutHeight(viewId, dp(rect.height()), TypedValue.COMPLEX_UNIT_DIP)
        views.setViewLayoutMargin(viewId, RemoteViews.MARGIN_START, dp(rect.left), TypedValue.COMPLEX_UNIT_DIP)
        views.setViewLayoutMargin(viewId, RemoteViews.MARGIN_TOP, dp(rect.top), TypedValue.COMPLEX_UNIT_DIP)
        views.setViewLayoutMargin(viewId, RemoteViews.MARGIN_END, dp(width - rect.right), TypedValue.COMPLEX_UNIT_DIP)
        views.setViewLayoutMargin(viewId, RemoteViews.MARGIN_BOTTOM, dp(height - rect.bottom), TypedValue.COMPLEX_UNIT_DIP)
    }

    private fun sizeOf(context: Context, manager: AppWidgetManager, id: Int): Pair<Int, Int>? {
        val options = manager.getAppWidgetOptions(id) ?: return null
        val portrait = context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val widthDp = options.getInt(
            if (portrait) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH,
        )
        val heightDp = options.getInt(
            if (portrait) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT,
        )
        val density = context.resources.displayMetrics.density
        val width = ((if (widthDp > 0) widthDp else defaultWidthDp) * density).toInt()
        val height = ((if (heightDp > 0) heightDp else defaultHeightDp) * density).toInt()
        return width to height
    }

    private suspend fun currentState(): TunnelState {
        val client = ChumpyApp.tunnelClient
        if (client.isServiceConnected()) return client.status.value.state
        withTimeoutOrNull(STATE_WAIT_MILLIS) {
            while (!client.isServiceConnected()) delay(25L)
        }
        return client.status.value.state
    }

    private suspend fun resolveData(context: Context): ExtendedWidgetData {
        val state = currentState()
        val mask = SettingsStore.settings(context).value.maskAddresses
        val repository = Graph.subscriptions
        var flag: String? = null
        var serverName = ""
        var subscription: SubscriptionEntity? = null
        var subscriptionName: String? = null

        if (state == TunnelState.UP || state == TunnelState.CONNECTING) {
            val session = CoreConfigFile.snapshot(context)
            if (session != null) {
                val raw = session.profileName?.takeIf { it.isNotBlank() }
                    ?: session.server?.takeIf { !mask }
                val split = raw?.let { splitLeadingFlag(it.trim()) }
                flag = split?.first
                serverName = split?.second.orEmpty()
                subscriptionName = session.subscriptionName
                subscription = session.subscriptionId?.let { repository.subscriptionById(it) }
            }
        }
        if (serverName.isBlank()) {
            val profile = OrbWidget.selectedProfile(context)
            if (profile != null) {
                val raw = profile.remarks.ifEmpty { if (mask) "" else profile.server }
                val split = splitLeadingFlag(raw.trim())
                flag = split.first
                serverName = split.second.ifBlank { context.getString(R.string.notif_profile_unknown) }
                subscription = profile.subscriptionId?.let { repository.subscriptionById(it) }
                subscriptionName = subscription?.name
            } else {
                serverName = context.getString(R.string.widget_empty)
            }
        }

        val subInfo = subscription?.let { sub ->
            ChumpyWidgets.formatSubscriptionNumbers(
                uploadBytes = sub.uploadBytes,
                downloadBytes = sub.downloadBytes,
                totalBytes = sub.totalBytes,
                expireEpochSeconds = sub.expireEpochSeconds,
                nowEpochSeconds = System.currentTimeMillis() / 1_000L,
                formatExpired = { context.getString(R.string.subscription_expired) },
                formatInfinite = { context.getString(R.string.widget_days_infinite) },
                formatDaysLeft = { d -> context.getString(R.string.widget_days_left, d) },
                formatHoursLeft = { h -> context.getString(R.string.subscription_hours_left, h) },
                formatUnlimited = { context.getString(R.string.subscription_unlimited) },
                formatConsumed = { used, total -> context.getString(R.string.subscription_consumed, used, total) },
            )
        } ?: WidgetSubscriptionInfo(daysLabel = null, trafficLabel = null, progress = null)

        val storedTelemetry = WidgetTelemetryStore.read(context)
        val telemetry = if (state == TunnelState.UP) {
            storedTelemetry
        } else {
            val fallbackPing = storedTelemetry.pingMillis?.takeIf { it == WidgetTelemetry.PING_MEASURING }
                ?: OrbWidget.selectedProfile(context)?.testDelayMillis?.takeIf { it >= 0L }
            WidgetTelemetry(downBps = 0L, upBps = 0L, pingMillis = fallbackPing)
        }
        val statusLabel = context.getString(
            when (state) {
                TunnelState.UP -> R.string.notif_connected
                TunnelState.CONNECTING -> R.string.notif_connecting
                TunnelState.DISCONNECTING -> R.string.home_state_disconnecting
                TunnelState.DOWN -> R.string.notif_disconnected
            },
        )
        return ExtendedWidgetData(
            state = state,
            flag = flag,
            serverName = serverName.ifBlank { context.getString(R.string.app_name) },
            subscriptionName = subscriptionName,
            statusLabel = statusLabel,
            subscriptionInfo = subInfo,
            telemetry = telemetry,
            noDataLabel = context.getString(R.string.widget_no_data),
            pingTitleLabel = context.getString(R.string.widget_ping_title),
            pingUnitLabel = context.getString(R.string.widget_ping_unit),
            pingActionLabel = context.getString(R.string.widget_ping_refresh),
            downLabel = context.getString(R.string.stats_down),
            upLabel = context.getString(R.string.stats_up),
        )
    }

    private fun widgetDarkTheme(context: Context): Boolean =
        when (SettingsStore.settings(context).value.themeMode) {
            ThemeMode.SYSTEM ->
                (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
            ThemeMode.LIGHT -> false
            ThemeMode.DARK, ThemeMode.AMOLED -> true
        }
}

class CompactWidget : BaseInfoWidget() {
    override val kind = ExtendedWidgetKind.COMPACT_2X1
    override val layoutRes = R.layout.widget_compact
    override val defaultWidthDp = 160
    override val defaultHeightDp = 56
    override val requestCodeBase = 100
}

class StripWidget : BaseInfoWidget() {
    override val kind = ExtendedWidgetKind.STRIP_4X1
    override val layoutRes = R.layout.widget_strip
    override val defaultWidthDp = 300
    override val defaultHeightDp = 64
    override val requestCodeBase = 200
}

class ExpandedWidget : BaseInfoWidget() {
    override val kind = ExtendedWidgetKind.EXPANDED_4X2
    override val layoutRes = R.layout.widget_expanded
    override val defaultWidthDp = 300
    override val defaultHeightDp = 148
    override val requestCodeBase = 300
}
