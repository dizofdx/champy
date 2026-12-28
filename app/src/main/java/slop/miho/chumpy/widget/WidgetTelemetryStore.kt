package slop.miho.chumpy.widget

import android.content.Context
import org.json.JSONObject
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
    val updatedAtMillis: Long = 0L,
) {
    companion object {
        const val PING_FAILED = -1L
        const val PING_MEASURING = -2L
    }
}

object WidgetTelemetryStore {
    private const val FILE_NAME = "widget-telemetry.json"
    private const val KEY_DOWN = "down_bps"
    private const val KEY_UP = "up_bps"
    private const val KEY_PING = "ping_ms"
    private const val KEY_HAS_PING = "has_ping"
    private const val KEY_UPDATED = "updated_at"

    private fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    fun read(context: Context): WidgetTelemetry = runCatching {
        val raw = AtomicSnapshot.read(file(context)) ?: return WidgetTelemetry()
        val json = JSONObject(raw)
        val hasPing = json.optBoolean(KEY_HAS_PING, false)
        WidgetTelemetry(
            downBps = json.optLong(KEY_DOWN, 0L).coerceAtLeast(0L),
            upBps = json.optLong(KEY_UP, 0L).coerceAtLeast(0L),
            pingMillis = if (hasPing) json.optLong(KEY_PING, WidgetTelemetry.PING_FAILED) else null,
            updatedAtMillis = json.optLong(KEY_UPDATED, 0L),
        )
    }.getOrDefault(WidgetTelemetry())

    @Synchronized
    fun write(context: Context, telemetry: WidgetTelemetry) {
        val json = JSONObject()
            .put(KEY_DOWN, telemetry.downBps.coerceAtLeast(0L))
            .put(KEY_UP, telemetry.upBps.coerceAtLeast(0L))
            .put(KEY_HAS_PING, telemetry.pingMillis != null)
            .put(KEY_PING, telemetry.pingMillis ?: WidgetTelemetry.PING_FAILED)
            .put(KEY_UPDATED, telemetry.updatedAtMillis)
        runCatching { AtomicSnapshot.write(file(context), json.toString()) }
    }

    @Synchronized
    fun update(context: Context, transform: (WidgetTelemetry) -> WidgetTelemetry): WidgetTelemetry {
        val next = transform(read(context)).copy(updatedAtMillis = System.currentTimeMillis())
        write(context, next)
        return next
    }

    @Synchronized
    fun reset(context: Context) {
        write(context, WidgetTelemetry(downBps = 0L, upBps = 0L, pingMillis = null, updatedAtMillis = System.currentTimeMillis()))
    }
}
