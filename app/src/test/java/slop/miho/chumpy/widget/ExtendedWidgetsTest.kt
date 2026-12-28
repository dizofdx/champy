package slop.miho.chumpy.widget

import android.app.Application
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import slop.miho.chumpy.core.TunnelState
import slop.miho.chumpy.sub.SubscriptionHeaders

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ExtendedWidgetsTest {
    @Test
    fun `telemetry store patches speed and ping independently without clobbering`() {
        val context = RuntimeEnvironment.getApplication()
        WidgetTelemetryStore.reset(context)
        val initial = WidgetTelemetryStore.read(context)
        assertEquals(0L, initial.downBps)
        assertEquals(0L, initial.upBps)
        assertNull(initial.pingMillis)

        WidgetTelemetryStore.updateSpeed(context, downBps = 2_400_000L, upBps = 350_000L, nowMillis = 100L)
        val afterSpeed = WidgetTelemetryStore.read(context)
        assertEquals(2_400_000L, afterSpeed.downBps)
        assertEquals(350_000L, afterSpeed.upBps)
        assertNull(afterSpeed.pingMillis)
        assertEquals(100L, afterSpeed.speedUpdatedAtMillis)

        // Updating ping must NOT wipe out live throughput counters.
        WidgetTelemetryStore.updatePing(context, pingMillis = 48L, nowMillis = 200L)
        val afterPing = WidgetTelemetryStore.read(context)
        assertEquals(2_400_000L, afterPing.downBps)
        assertEquals(350_000L, afterPing.upBps)
        assertEquals(48L, afterPing.pingMillis)
        assertEquals(200L, afterPing.pingUpdatedAtMillis)

        // Updating speed again must preserve ping.
        WidgetTelemetryStore.updateSpeed(context, downBps = 512L, upBps = 256L, nowMillis = 300L)
        val afterSpeed2 = WidgetTelemetryStore.read(context)
        assertEquals(512L, afterSpeed2.downBps)
        assertEquals(256L, afterSpeed2.upBps)
        assertEquals(48L, afterSpeed2.pingMillis)

        WidgetTelemetryStore.reset(context)
        val cleared = WidgetTelemetryStore.read(context)
        assertEquals(0L, cleared.downBps)
        assertEquals(0L, cleared.upBps)
        assertNull(cleared.pingMillis)
    }

    @Test
    fun `immutable widget snapshot roundtrips through intent extras`() {
        val original = WidgetSnapshot(
            state = TunnelState.UP,
            downBps = 208L,
            upBps = 521L,
            pingMillis = 82L,
            timestampMillis = 123456L,
        )
        val intent = original.putInto(Intent())
        val decoded = WidgetSnapshot.fromIntent(intent)
        assertEquals(original, decoded)
        assertNull(WidgetSnapshot.fromIntent(Intent()))

        val noPing = original.copy(pingMillis = null)
        assertEquals(noPing, WidgetSnapshot.fromIntent(noPing.putInto(Intent())))
    }

    @Test
    fun `subscription userinfo handles limited, unlimited without fake full bar, empty, and expired`() {
        val now = 1700000000L
        val parsed = SubscriptionHeaders.parseUserinfo(
            "upload=1073741824; download=2147483648; total=10737418240; expire=1700864000",
        )
        val limited = ChumpyWidgets.formatSubscriptionNumbers(
            uploadBytes = parsed.uploadBytes,
            downloadBytes = parsed.downloadBytes,
            totalBytes = parsed.totalBytes,
            expireEpochSeconds = parsed.expireEpochSeconds,
            nowEpochSeconds = now,
            formatExpired = { "expired" },
            formatInfinite = { "∞" },
            formatDaysLeft = { d -> "$d d left" },
            formatHoursLeft = { h -> "$h h left" },
            formatUnlimited = { "unlimited" },
            formatConsumed = { u, t -> "$u / $t" },
        )
        assertEquals("10 d left", limited.daysLabel)
        assertFalse(limited.isExpired)
        assertNotNull(limited.trafficLabel)
        assertEquals(0.7f, limited.progress!!, 0.01f)

        // Unlimited plan (totalBytes == 0) with 119 days left MUST hide the progress bar (progress == null).
        val unlimited = ChumpyWidgets.formatSubscriptionNumbers(
            uploadBytes = 100L * 1024L * 1024L,
            downloadBytes = 181L * 1024L * 1024L,
            totalBytes = 0L,
            expireEpochSeconds = now + 119L * 86_400L,
            nowEpochSeconds = now,
            formatExpired = { "expired" },
            formatInfinite = { "∞" },
            formatDaysLeft = { d -> "$d d left" },
            formatHoursLeft = { h -> "$h h left" },
            formatUnlimited = { "unlimited" },
            formatConsumed = { u, t -> "$u / $t" },
        )
        assertEquals("119 d left", unlimited.daysLabel)
        assertFalse(unlimited.isExpired)
        assertNotNull(unlimited.trafficLabel)
        assertNull(unlimited.progress)

        val empty = ChumpyWidgets.formatSubscriptionNumbers(
            uploadBytes = 0L,
            downloadBytes = 0L,
            totalBytes = 0L,
            expireEpochSeconds = 0L,
            nowEpochSeconds = now,
            formatExpired = { "expired" },
            formatInfinite = { "∞" },
            formatDaysLeft = { d -> "$d d left" },
            formatHoursLeft = { h -> "$h h left" },
            formatUnlimited = { "unlimited" },
            formatConsumed = { u, t -> "$u / $t" },
        )
        assertNull(empty.daysLabel)
        assertNull(empty.trafficLabel)
        assertNull(empty.progress)

        val expired = ChumpyWidgets.formatSubscriptionNumbers(
            uploadBytes = 0L,
            downloadBytes = 0L,
            totalBytes = 0L,
            expireEpochSeconds = now - 60L,
            nowEpochSeconds = now,
            formatExpired = { "expired" },
            formatInfinite = { "∞" },
            formatDaysLeft = { d -> "$d d left" },
            formatHoursLeft = { h -> "$h h left" },
            formatUnlimited = { "unlimited" },
            formatConsumed = { u, t -> "$u / $t" },
        )
        assertTrue(expired.isExpired)
        assertEquals("expired", expired.daysLabel)
        assertEquals(1f, expired.progress!!, 0.001f)
    }
}
