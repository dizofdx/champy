package slop.miho.chumpy.widget

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import slop.miho.chumpy.core.TunnelState
import slop.miho.chumpy.data.AtomicSnapshot
import java.io.File

/**
 * Live widget telemetry shared atomically between ":core" (which measures speeds and
 * connect-time ping) and the main process (which paints the launcher widgets).
 */
data class WidgetTelemetry(
    val downBps: Long = 0L,
    val upBps: Long = 0L,
    /** Millis when >= 0, [PING_FAILED] on error, [PING_MEASURING] while in flight, null if never measured. */
    val pingMillis: Long? = null,
    val speedUpdatedAtMillis: Long = 0L,
    val pingUpdatedAtMillis: Long = 0L,
) {
    val updatedAtMillis: Long
        get() = maxOf(speedUpdatedAtMillis, pingUpdatedAtMillis)

    companion object {
        const val PING_FAILED = -1L
        const val PING_MEASURING = -2L
    }
}

/**
 * Immutable broadcast snapshot delivered identically to every widget provider so 2x1, 4x1,
 * and 4x2 always render the exact same tunnel state, throughput, and ping reading.
 */
data class WidgetSnapshot(
    val state: TunnelState,
    val downBps: Long,
    val upBps: Long,
    val pingMillis: Long?,
    val timestampMillis: Long,
) {
    fun putInto(intent: Intent): Intent = intent
        .putExtra(EXTRA_HAS_SNAPSHOT, true)
        .putExtra(EXTRA_STATE, state.ordinal)
        .putExtra(EXTRA_DOWN, downBps.coerceAtLeast(0L))
        .putExtra(EXTRA_UP, upBps.coerceAtLeast(0L))
        .putExtra(EXTRA_HAS_PING, pingMillis != null)
        .putExtra(EXTRA_PING, pingMillis ?: WidgetTelemetry.PING_FAILED)
        .putExtra(EXTRA_TS, timestampMillis)

    companion object {
        private const val EXTRA_HAS_SNAPSHOT = "snap_present"
        private const val EXTRA_STATE = "snap_state"
        private const val EXTRA_DOWN = "snap_down"
        private const val EXTRA_UP = "snap_up"
        private const val EXTRA_HAS_PING = "snap_has_ping"
        private const val EXTRA_PING = "snap_ping"
        private const val EXTRA_TS = "snap_ts"

        fun fromIntent(intent: Intent?): WidgetSnapshot? {
            if (intent == null || !intent.getBooleanExtra(EXTRA_HAS_SNAPSHOT, false)) return null
            val hasPing = intent.getBooleanExtra(EXTRA_HAS_PING, false)
            return WidgetSnapshot(
                state = TunnelState.fromOrdinal(intent.getIntExtra(EXTRA_STATE, TunnelState.DOWN.ordinal)),
                downBps = intent.getLongExtra(EXTRA_DOWN, 0L).coerceAtLeast(0L),
                upBps = intent.getLongExtra(EXTRA_UP, 0L).coerceAtLeast(0L),
                pingMillis = if (hasPing) intent.getLongExtra(EXTRA_PING, WidgetTelemetry.PING_FAILED) else null,
                timestampMillis = intent.getLongExtra(EXTRA_TS, 0L),
            )
        }
    }
}

object WidgetTelemetryStore {
    private const val FILE_NAME = "widget-telemetry.json"
    private const val KEY_DOWN = "down_bps"
    private const val KEY_UP = "up_bps"
    private const val KEY_PING = "ping_ms"
    private const val KEY_HAS_PING = "has_ping"
    private const val KEY_SPEED_AT = "speed_updated_at"
    private const val KEY_PING_AT = "ping_updated_at"

    private fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    fun read(context: Context): WidgetTelemetry = runCatching {
        val raw = AtomicSnapshot.read(file(context)) ?: return WidgetTelemetry()
        val json = JSONObject(raw)
        val hasPing = json.optBoolean(KEY_HAS_PING, false)
        WidgetTelemetry(
            downBps = json.optLong(KEY_DOWN, 0L).coerceAtLeast(0L),
            upBps = json.optLong(KEY_UP, 0L).coerceAtLeast(0L),
            pingMillis = if (hasPing) json.optLong(KEY_PING, WidgetTelemetry.PING_FAILED) else null,
            speedUpdatedAtMillis = json.optLong(KEY_SPEED_AT, 0L),
            pingUpdatedAtMillis = json.optLong(KEY_PING_AT, 0L),
        )
    }.getOrDefault(WidgetTelemetry())

    @Synchronized
    fun write(context: Context, telemetry: WidgetTelemetry) {
        val json = JSONObject()
            .put(KEY_DOWN, telemetry.downBps.coerceAtLeast(0L))
            .put(KEY_UP, telemetry.upBps.coerceAtLeast(0L))
            .put(KEY_HAS_PING, telemetry.pingMillis != null)
            .put(KEY_PING, telemetry.pingMillis ?: WidgetTelemetry.PING_FAILED)
            .put(KEY_SPEED_AT, telemetry.speedUpdatedAtMillis)
            .put(KEY_PING_AT, telemetry.pingUpdatedAtMillis)
        runCatching { AtomicSnapshot.write(file(context), json.toString()) }
    }

    /** Patches throughput only, leaving ping intact. */
    @Synchronized
    fun updateSpeed(context: Context, downBps: Long, upBps: Long, nowMillis: Long = System.currentTimeMillis()): WidgetTelemetry {
        val current = read(context)
        return current.copy(
            downBps = downBps.coerceAtLeast(0L),
            upBps = upBps.coerceAtLeast(0L),
            speedUpdatedAtMillis = nowMillis,
        ).also { write(context, it) }
    }

    /** Patches ping only, leaving throughput intact. */
    @Synchronized
    fun updatePing(context: Context, pingMillis: Long?, nowMillis: Long = System.currentTimeMillis()): WidgetTelemetry {
        val current = read(context)
        return current.copy(
            pingMillis = pingMillis,
            pingUpdatedAtMillis = nowMillis,
        ).also { write(context, it) }
    }

    @Synchronized
    fun reset(context: Context, nowMillis: Long = System.currentTimeMillis()): WidgetTelemetry =
        WidgetTelemetry(
            downBps = 0L,
            upBps = 0L,
            pingMillis = null,
            speedUpdatedAtMillis = nowMillis,
            pingUpdatedAtMillis = nowMillis,
        ).also { write(context, it) }
}
