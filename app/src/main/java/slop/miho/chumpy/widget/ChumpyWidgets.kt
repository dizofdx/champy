package slop.miho.chumpy.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.net.VpnService
import android.os.Build
import android.util.Log
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.core.graphics.ColorUtils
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
import slop.miho.chumpy.data.TrafficFormat
import slop.miho.chumpy.db.SubscriptionEntity
import slop.miho.chumpy.ui.components.splitLeadingFlag
import slop.miho.chumpy.ui.theme.OrbWidgetColors
import slop.miho.chumpy.ui.theme.orbWidgetColors
import slop.miho.chumpy.xray.XrayConfigBuilder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class ExtendedWidgetKind {
    COMPACT_2X1,
    STRIP_4X1,
    EXPANDED_4X2,
}

/** Normalized subscription quota & expiry readout derived from subscription-userinfo. */
data class WidgetSubscriptionInfo(
    /** Short days label, e.g. "14 d left", "∞", "expired", or null when unreported. */
    val daysLabel: String?,
    /** Traffic line, e.g. "12.4 / 100.0 GiB", or null when unreported. */
    val trafficLabel: String?,
    /**
     * 0..1 remaining share for the progress bar. Explicitly null for unlimited plans
     * (`totalBytes <= 0L` and not expired) so widgets never render a meaningless full bar.
     */
    val progress: Float?,
    val isExpired: Boolean = false,
)

private data class ResolvedWidgetModel(
    val snapshot: WidgetSnapshot,
    val flag: String?,
    val serverName: String,
    val subscriptionName: String?,
    val statusLabel: String,
    val subscriptionInfo: WidgetSubscriptionInfo,
    val noDataLabel: String,
    val pingUnitLabel: String,
    val readyForDirectToggle: Boolean,
    val configStale: Boolean,
)

/** Shared broadcast coordinator for the compact, strip, and expanded home-screen widgets. */
object ChumpyWidgets {
    const val ACTION_REPAINT = "slop.miho.chumpy.widget.REPAINT"
    const val ACTION_SPEED_TICK = "slop.miho.chumpy.widget.SPEED_TICK"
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
    fun tellExtended(context: Context, snapshot: WidgetSnapshot? = null) {
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app) ?: return
        extendedClasses.forEach { cls ->
            val ids = runCatching { manager.getAppWidgetIds(ComponentName(app, cls)) }.getOrDefault(IntArray(0))
            if (ids.isNotEmpty()) {
                val intent = Intent(app, cls).setAction(ACTION_REPAINT)
                snapshot?.putInto(intent)
                app.sendBroadcast(intent)
            }
        }
    }

    /** Broadcasts a full repaint to ALL widgets (orb + compact + strip + expanded). */
    fun tellAll(context: Context) {
        OrbWidget.tell(context)
    }

    /**
     * Delivers one immutable [WidgetSnapshot] to every installed widget provider so
     * 2x1, 4x1, and 4x2 always render identical speed, ping, and connection state.
     */
    fun dispatchSnapshot(context: Context, snapshot: WidgetSnapshot, speedOnly: Boolean) {
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app) ?: return
        val targets = if (speedOnly) speedClasses else extendedClasses
        val action = if (speedOnly) ACTION_SPEED_TICK else ACTION_REPAINT
        targets.forEach { cls ->
            val ids = runCatching { manager.getAppWidgetIds(ComponentName(app, cls)) }.getOrDefault(IntArray(0))
            if (ids.isNotEmpty()) {
                val intent = Intent(app, cls).setAction(action)
                snapshot.putInto(intent)
                app.sendBroadcast(intent)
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
        // Only show a progress bar when a real traffic limit exists (or subscription is expired).
        // Unlimited plans (totalBytes <= 0) must not render a misleading 100%-filled bar.
        val progress = when {
            totalBytes > 0L -> ((totalBytes - used).coerceAtLeast(0L).toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            isExpired -> 1f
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

    internal fun isConfigStale(context: Context): Boolean {
        val selectedId = ConnectionStore.current(context).selectedProfileId ?: return false
        val sessionProfileId = CoreConfigFile.snapshot(context)?.profileId ?: return true
        return selectedId != sessionProfileId
    }
}

abstract class BaseInfoWidget : AppWidgetProvider() {
    abstract val kind: ExtendedWidgetKind
    abstract val requestCodeBase: Int
    abstract val defaultWidthDp: Int
    abstract val defaultHeightDp: Int

    companion object {
        private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        private val pingLock = Mutex()
        private val lastSnapshotTs = ConcurrentHashMap<String, Long>()
        private const val STATE_WAIT_MILLIS = 1_500L

        private val COLOR_GREEN = 0xFF4CAF50.toInt()
        private val COLOR_AMBER = 0xFFF59E0B.toInt()
        private val COLOR_RED = 0xFFEF5350.toInt()
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            AppWidgetManager.ACTION_APPWIDGET_UPDATE -> {
                val ids = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS)
                val single = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
                val targetIds = when {
                    ids != null && ids.isNotEmpty() -> ids
                    single != AppWidgetManager.INVALID_APPWIDGET_ID -> intArrayOf(single)
                    else -> allIds(context)
                }
                goAsyncUpdate(context, targetIds, WidgetSnapshot.fromIntent(intent), speedOnly = false)
            }

            AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED -> {
                val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
                if (id != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    goAsyncUpdate(context, intArrayOf(id), WidgetSnapshot.fromIntent(intent), speedOnly = false)
                }
            }

            ChumpyWidgets.ACTION_REPAINT -> {
                val ids = allIds(context)
                if (ids.isNotEmpty()) {
                    goAsyncUpdate(context, ids, WidgetSnapshot.fromIntent(intent), speedOnly = false)
                }
            }

            ChumpyWidgets.ACTION_SPEED_TICK -> {
                val ids = allIds(context)
                if (ids.isNotEmpty()) {
                    goAsyncUpdate(context, ids, WidgetSnapshot.fromIntent(intent), speedOnly = true)
                }
            }

            ChumpyWidgets.ACTION_PING -> goAsyncAction(context) {
                pingLock.withLock { measurePing(context) }
            }
        }
    }

    private fun allIds(context: Context): IntArray =
        AppWidgetManager.getInstance(context)
            .getAppWidgetIds(ComponentName(context, this::class.java))

    private fun goAsyncUpdate(
        context: Context,
        ids: IntArray,
        incomingSnapshot: WidgetSnapshot?,
        speedOnly: Boolean,
    ) {
        if (ids.isEmpty()) return
        val pending = goAsync()
        scope.launch {
            try {
                if (speedOnly && incomingSnapshot != null) {
                    val key = this@BaseInfoWidget::class.java.name
                    val prevTs = lastSnapshotTs[key] ?: 0L
                    if (incomingSnapshot.timestampMillis in 1 until prevTs) return@launch
                    lastSnapshotTs[key] = incomingSnapshot.timestampMillis
                } else if (incomingSnapshot != null) {
                    lastSnapshotTs[this@BaseInfoWidget::class.java.name] = incomingSnapshot.timestampMillis
                }
                repaint(context, ids, incomingSnapshot)
            } catch (e: Exception) {
                Log.e("Chumpy/Widget", "Widget repaint failed for $kind", e)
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
                Log.e("Chumpy/Widget", "Extended widget action failed", e)
                val reason = if (e is kotlinx.coroutines.TimeoutCancellationException) {
                    context.getString(R.string.error_unknown)
                } else {
                    e.message ?: context.getString(R.string.error_unknown)
                }
                WidgetAlerts.notifyActionError(context, reason)
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun measurePing(context: Context) {
        val state = currentState()
        val measuring = WidgetTelemetryStore.updatePing(context, WidgetTelemetry.PING_MEASURING)
        ChumpyWidgets.dispatchSnapshot(
            context,
            WidgetSnapshot(state, measuring.downBps, measuring.upBps, measuring.pingMillis, measuring.updatedAtMillis),
            speedOnly = false,
        )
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
        val after = WidgetTelemetryStore.updatePing(context, storedPing)
        ChumpyWidgets.dispatchSnapshot(
            context,
            WidgetSnapshot(currentState(), after.downBps, after.upBps, after.pingMillis, after.updatedAtMillis),
            speedOnly = false,
        )
    }

    private suspend fun repaint(context: Context, ids: IntArray, incomingSnapshot: WidgetSnapshot?) {
        val manager = AppWidgetManager.getInstance(context)
        val model = resolveModel(context, incomingSnapshot)
        val dark = widgetDarkTheme(context)
        val colors = orbWidgetColors(context, dark)
        val flagStyle = SettingsStore.settings(context).value.flagStyle
        val flagBitmap = WidgetFlagRenderer.render(context, model.flag, flagStyle)
        for (id in ids) {
            val views = buildResponsiveViews(context, manager, id, model, colors, flagBitmap)
            manager.updateAppWidget(id, views)
        }
    }

    private fun buildResponsiveViews(
        context: Context,
        manager: AppWidgetManager,
        appWidgetId: Int,
        model: ResolvedWidgetModel,
        colors: OrbWidgetColors,
        flagBitmap: android.graphics.Bitmap?,
    ): RemoteViews {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val mapping = when (kind) {
                ExtendedWidgetKind.COMPACT_2X1 -> mapOf(
                    SizeF(110f, 40f) to bindLayout(context, R.layout.widget_compact_narrow, model, colors, flagBitmap),
                    SizeF(145f, 40f) to bindLayout(context, R.layout.widget_compact, model, colors, flagBitmap),
                )
                ExtendedWidgetKind.STRIP_4X1 -> mapOf(
                    SizeF(190f, 44f) to bindLayout(context, R.layout.widget_strip_narrow, model, colors, flagBitmap),
                    SizeF(270f, 44f) to bindLayout(context, R.layout.widget_strip, model, colors, flagBitmap),
                )
                ExtendedWidgetKind.EXPANDED_4X2 -> mapOf(
                    SizeF(220f, 100f) to bindLayout(context, R.layout.widget_expanded_short, model, colors, flagBitmap),
                    SizeF(220f, 124f) to bindLayout(context, R.layout.widget_expanded, model, colors, flagBitmap),
                )
            }
            return RemoteViews(mapping)
        }
        val (wDp, hDp) = sizeDpOf(context, manager, appWidgetId)
        val layoutRes = when (kind) {
            ExtendedWidgetKind.COMPACT_2X1 -> if (wDp < 145) R.layout.widget_compact_narrow else R.layout.widget_compact
            ExtendedWidgetKind.STRIP_4X1 -> if (wDp < 270) R.layout.widget_strip_narrow else R.layout.widget_strip
            ExtendedWidgetKind.EXPANDED_4X2 -> if (hDp < 124) R.layout.widget_expanded_short else R.layout.widget_expanded
        }
        return bindLayout(context, layoutRes, model, colors, flagBitmap)
    }

    private fun bindLayout(
        context: Context,
        layoutRes: Int,
        model: ResolvedWidgetModel,
        colors: OrbWidgetColors,
        flagBitmap: android.graphics.Bitmap?,
    ): RemoteViews {
        val views = RemoteViews(context.packageName, layoutRes)
        val up = model.snapshot.state == TunnelState.UP
        val connecting = model.snapshot.state == TunnelState.CONNECTING || model.snapshot.state == TunnelState.DISCONNECTING
        val subCardColor = ColorUtils.blendARGB(colors.background, colors.surfaceContainerHighest, 0.72f)
        val mutedText = ColorUtils.setAlphaComponent(colors.onBackground, 190)
        val dotColor = when {
            up -> COLOR_GREEN
            connecting -> COLOR_AMBER
            else -> ColorUtils.setAlphaComponent(colors.onBackground, 115)
        }
        val buttonFill = if (up) colors.primary else colors.onPrimary
        val buttonGlyph = if (up) colors.onPrimary else colors.primary

        // Theme colors (API 31+ applies exact Monet dynamic tints; API 26-30 falls back to XML colors).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            views.setColorStateList(R.id.wgt_ext_open, "setBackgroundTintList", ColorStateList.valueOf(colors.background))
            views.setColorStateList(R.id.wgt_ext_toggle, "setBackgroundTintList", ColorStateList.valueOf(buttonFill))
            if (kind != ExtendedWidgetKind.COMPACT_2X1) {
                val flagTileTint = if (up) {
                    ColorUtils.blendARGB(colors.background, colors.primary, 0.20f)
                } else subCardColor
                views.setColorStateList(R.id.wgt_ext_flag_box, "setBackgroundTintList", ColorStateList.valueOf(flagTileTint))
                views.setColorStateList(R.id.wgt_ext_ping, "setBackgroundTintList", ColorStateList.valueOf(subCardColor))
            }
            if (kind == ExtendedWidgetKind.EXPANDED_4X2) {
                views.setColorStateList(R.id.wgt_ext_sub_card, "setBackgroundTintList", ColorStateList.valueOf(subCardColor))
                views.setColorStateList(R.id.wgt_ext_down_card, "setBackgroundTintList", ColorStateList.valueOf(subCardColor))
                views.setColorStateList(R.id.wgt_ext_up_card, "setBackgroundTintList", ColorStateList.valueOf(subCardColor))
                val barColor = when {
                    model.subscriptionInfo.isExpired || (model.subscriptionInfo.progress ?: 1f) < 0.25f -> COLOR_RED
                    (model.subscriptionInfo.progress ?: 1f) < 0.45f -> COLOR_AMBER
                    else -> colors.primary
                }
                views.setColorStateList(R.id.wgt_ext_progress, "setProgressTintList", ColorStateList.valueOf(barColor))
            }
        } else {
            views.setInt(
                R.id.wgt_ext_toggle,
                "setBackgroundResource",
                if (up) R.drawable.bg_widget_button_on else R.drawable.bg_widget_button,
            )
        }

        // Common header elements
        if (flagBitmap != null) {
            views.setImageViewBitmap(R.id.wgt_ext_flag, flagBitmap)
            views.setInt(R.id.wgt_ext_flag, "setColorFilter", 0)
        } else {
            views.setImageViewResource(R.id.wgt_ext_flag, R.drawable.ic_public)
            views.setInt(R.id.wgt_ext_flag, "setColorFilter", colors.onSurfaceVariant)
        }
        views.setTextViewText(R.id.wgt_ext_title, model.serverName)
        views.setTextColor(R.id.wgt_ext_title, colors.onBackground)
        views.setInt(R.id.wgt_ext_dot, "setColorFilter", dotColor)
        views.setTextColor(R.id.wgt_ext_meta, mutedText)
        views.setInt(R.id.wgt_ext_toggle, "setColorFilter", buttonGlyph)

        val pingText = formatPing(model.snapshot.pingMillis, model.pingUnitLabel)
        val pingColor = when (val p = model.snapshot.pingMillis) {
            null, WidgetTelemetry.PING_MEASURING -> colors.onBackground
            WidgetTelemetry.PING_FAILED -> COLOR_RED
            else -> when {
                p > 300L -> COLOR_RED
                p >= 120L -> COLOR_AMBER
                else -> COLOR_GREEN
            }
        }

        when (kind) {
            ExtendedWidgetKind.COMPACT_2X1 -> {
                val meta = if (up && pingText != null) "${model.statusLabel} · $pingText" else model.statusLabel
                views.setTextViewText(R.id.wgt_ext_meta, meta)
            }
            ExtendedWidgetKind.STRIP_4X1 -> {
                val meta = if (up) {
                    TrafficFormat.formatDualRate(model.snapshot.downBps, model.snapshot.upBps)
                } else {
                    val hint = model.subscriptionInfo.daysLabel ?: model.noDataLabel
                    "${model.statusLabel} · $hint"
                }
                views.setTextViewText(R.id.wgt_ext_meta, meta)
                views.setTextViewText(R.id.wgt_ext_ping_value, pingText ?: "—")
                views.setTextColor(R.id.wgt_ext_ping_value, pingColor)
                views.setInt(R.id.wgt_ext_ping_icon, "setColorFilter", mutedText)
            }
            ExtendedWidgetKind.EXPANDED_4X2 -> {
                val headerMeta = listOfNotNull(model.statusLabel, model.subscriptionName?.takeIf { it.isNotBlank() })
                    .joinToString(" · ")
                views.setTextViewText(R.id.wgt_ext_meta, headerMeta)

                val days = model.subscriptionInfo.daysLabel ?: model.noDataLabel
                views.setTextViewText(R.id.wgt_ext_days, days)
                views.setTextColor(
                    R.id.wgt_ext_days,
                    if (model.subscriptionInfo.isExpired) COLOR_RED else colors.onBackground,
                )
                val traffic = model.subscriptionInfo.trafficLabel
                if (!traffic.isNullOrBlank()) {
                    views.setViewVisibility(R.id.wgt_ext_traffic, View.VISIBLE)
                    views.setTextViewText(R.id.wgt_ext_traffic, traffic)
                    views.setTextColor(R.id.wgt_ext_traffic, mutedText)
                } else {
                    views.setViewVisibility(R.id.wgt_ext_traffic, View.GONE)
                }
                val progress = model.subscriptionInfo.progress
                if (progress != null) {
                    views.setViewVisibility(R.id.wgt_ext_progress, View.VISIBLE)
                    views.setProgressBar(R.id.wgt_ext_progress, 100, (progress * 100f).toInt().coerceIn(0, 100), false)
                } else {
                    // Unlimited plans (totalBytes <= 0) hide the bar instead of showing a fake 100% bar.
                    views.setViewVisibility(R.id.wgt_ext_progress, View.GONE)
                }

                views.setTextColor(R.id.wgt_ext_ping_label, mutedText)
                views.setInt(R.id.wgt_ext_ping_icon, "setColorFilter", mutedText)
                views.setTextViewText(R.id.wgt_ext_ping_value, pingText ?: "—")
                views.setTextColor(R.id.wgt_ext_ping_value, pingColor)

                val speedColor = if (up) colors.onBackground else mutedText
                views.setTextViewText(R.id.wgt_ext_down, if (up) TrafficFormat.formatRate(model.snapshot.downBps) else "—")
                views.setTextViewText(R.id.wgt_ext_up, if (up) TrafficFormat.formatRate(model.snapshot.upBps) else "—")
                views.setTextColor(R.id.wgt_ext_down, speedColor)
                views.setTextColor(R.id.wgt_ext_up, speedColor)
                views.setTextColor(R.id.wgt_ext_down_arrow, if (up) COLOR_GREEN else mutedText)
                views.setTextColor(R.id.wgt_ext_up_arrow, if (up) colors.primary else mutedText)
            }
        }

        // Click bindings
        val openIntent = PendingIntent.getActivity(
            context,
            requestCodeBase,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        views.setOnClickPendingIntent(R.id.wgt_ext_open, openIntent)

        // Variant C click path:
        // - ready && !stale: direct PendingIntent.getForegroundService straight to ChumpyVpnService (:core)
        //   (guaranteed FGS launch privilege on Android 12-17, zero goAsync/IPC hop).
        // - !ready || stale: transparent WidgetActionActivity trampoline for consent or fresh session.json.
        val toggleIntent = if (model.readyForDirectToggle && (!model.configStale || up || connecting)) {
            PendingIntent.getForegroundService(
                context,
                requestCodeBase + 1,
                Intent(context, ChumpyVpnService::class.java).setAction(ChumpyVpnService.ACTION_TOGGLE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        } else {
            val action = if (model.readyForDirectToggle) {
                WidgetActionActivity.ACTION_SYNC_AND_CONNECT
            } else {
                WidgetActionActivity.ACTION_PREPARE_AND_CONNECT
            }
            PendingIntent.getActivity(
                context,
                requestCodeBase + 1,
                Intent(context, WidgetActionActivity::class.java)
                    .setAction(action)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
        views.setOnClickPendingIntent(R.id.wgt_ext_toggle, toggleIntent)
        views.setContentDescription(
            R.id.wgt_ext_toggle,
            context.getString(
                when {
                    !model.readyForDirectToggle -> R.string.widget_setup
                    up || connecting -> R.string.widget_disconnect
                    else -> R.string.widget_connect
                },
            ),
        )

        if (kind != ExtendedWidgetKind.COMPACT_2X1) {
            val pingIntent = PendingIntent.getBroadcast(
                context,
                requestCodeBase + 2,
                Intent(context, this::class.java).setAction(ChumpyWidgets.ACTION_PING),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            views.setOnClickPendingIntent(R.id.wgt_ext_ping, pingIntent)
        }
        return views
    }

    private fun formatPing(pingMillis: Long?, unit: String): String? = when (pingMillis) {
        null -> null
        WidgetTelemetry.PING_MEASURING -> "…"
        WidgetTelemetry.PING_FAILED -> "—"
        else -> "$pingMillis $unit"
    }

    private fun sizeDpOf(context: Context, manager: AppWidgetManager, id: Int): Pair<Int, Int> {
        val options = manager.getAppWidgetOptions(id) ?: return defaultWidthDp to defaultHeightDp
        val portrait = context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val widthDp = options.getInt(
            if (portrait) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH,
        )
        val heightDp = options.getInt(
            if (portrait) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT,
        )
        return (if (widthDp > 0) widthDp else defaultWidthDp) to (if (heightDp > 0) heightDp else defaultHeightDp)
    }

    private suspend fun currentState(): TunnelState {
        val client = ChumpyApp.tunnelClient
        if (client.isServiceConnected()) return client.status.value.state
        withTimeoutOrNull(STATE_WAIT_MILLIS) {
            while (!client.isServiceConnected()) delay(25L)
        }
        return client.status.value.state
    }

    private suspend fun resolveModel(context: Context, incomingSnapshot: WidgetSnapshot?): ResolvedWidgetModel {
        val stored = WidgetTelemetryStore.read(context)
        val state = incomingSnapshot?.state ?: currentState()
        val downBps = if (state == TunnelState.UP) (incomingSnapshot?.downBps ?: stored.downBps) else 0L
        val upBps = if (state == TunnelState.UP) (incomingSnapshot?.upBps ?: stored.upBps) else 0L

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
        val selected = OrbWidget.selectedProfile(context)
        if (serverName.isBlank()) {
            if (selected != null) {
                val raw = selected.remarks.ifEmpty { if (mask) "" else selected.server }
                val split = splitLeadingFlag(raw.trim())
                flag = split.first
                serverName = split.second.ifBlank { context.getString(R.string.notif_profile_unknown) }
                subscription = selected.subscriptionId?.let { repository.subscriptionById(it) }
                subscriptionName = subscription?.name
            } else {
                serverName = context.getString(R.string.widget_empty)
            }
        }

        val pingMillis = if (state == TunnelState.UP) {
            incomingSnapshot?.pingMillis ?: stored.pingMillis
        } else {
            incomingSnapshot?.pingMillis?.takeIf { it == WidgetTelemetry.PING_MEASURING }
                ?: stored.pingMillis?.takeIf { it == WidgetTelemetry.PING_MEASURING }
                ?: selected?.testDelayMillis?.takeIf { it >= 0L }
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

        val statusLabel = context.getString(
            when (state) {
                TunnelState.UP -> R.string.notif_connected
                TunnelState.CONNECTING -> R.string.notif_connecting
                TunnelState.DISCONNECTING -> R.string.home_state_disconnecting
                TunnelState.DOWN -> R.string.notif_disconnected
            },
        )
        val snapshot = WidgetSnapshot(
            state = state,
            downBps = downBps,
            upBps = upBps,
            pingMillis = pingMillis,
            timestampMillis = incomingSnapshot?.timestampMillis ?: stored.updatedAtMillis,
        )
        return ResolvedWidgetModel(
            snapshot = snapshot,
            flag = flag,
            serverName = serverName.ifBlank { context.getString(R.string.app_name) },
            subscriptionName = subscriptionName,
            statusLabel = statusLabel,
            subscriptionInfo = subInfo,
            noDataLabel = context.getString(R.string.widget_no_data),
            pingUnitLabel = context.getString(R.string.widget_ping_unit),
            readyForDirectToggle = CoreConfigFile.has(context) && VpnService.prepare(context) == null,
            configStale = ChumpyWidgets.isConfigStale(context),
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
    override val requestCodeBase = 100
    override val defaultWidthDp = 156
    override val defaultHeightDp = 54
}

class StripWidget : BaseInfoWidget() {
    override val kind = ExtendedWidgetKind.STRIP_4X1
    override val requestCodeBase = 200
    override val defaultWidthDp = 290
    override val defaultHeightDp = 60
}

class ExpandedWidget : BaseInfoWidget() {
    override val kind = ExtendedWidgetKind.EXPANDED_4X2
    override val requestCodeBase = 300
    override val defaultWidthDp = 290
    override val defaultHeightDp = 148
}
