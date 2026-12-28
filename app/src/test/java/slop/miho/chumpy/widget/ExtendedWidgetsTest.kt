package slop.miho.chumpy.widget

import android.app.Application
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
import slop.miho.chumpy.sub.SubscriptionHeaders

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ExtendedWidgetsTest {
    @Test
    fun `telemetry store persists speed and ping and resets cleanly`() {
        val context = RuntimeEnvironment.getApplication()
        WidgetTelemetryStore.reset(context)
        val initial = WidgetTelemetryStore.read(context)
        assertEquals(0L, initial.downBps)
        assertEquals(0L, initial.upBps)
        assertNull(initial.pingMillis)

        WidgetTelemetryStore.update(context) {
            it.copy(downBps = 2_400_000L, upBps = 350_000L, pingMillis = 48L)
        }
        val saved = WidgetTelemetryStore.read(context)
        assertEquals(2_400_000L, saved.downBps)
        assertEquals(350_000L, saved.upBps)
        assertEquals(48L, saved.pingMillis)

        WidgetTelemetryStore.reset(context)
        val cleared = WidgetTelemetryStore.read(context)
        assertEquals(0L, cleared.downBps)
        assertEquals(0L, cleared.upBps)
        assertNull(cleared.pingMillis)
    }

    @Test
    fun `subscription userinfo header parses into widget quota and expiry summary`() {
        val parsed = SubscriptionHeaders.parseUserinfo(
            "upload=1073741824; download=2147483648; total=10737418240; expire=1700864000",
        )
        val now = 1700000000L
        val info = ChumpyWidgets.formatSubscriptionNumbers(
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
        assertEquals("10 d left", info.daysLabel)
        assertFalse(info.isExpired)
        assertNotNull(info.trafficLabel)
        assertEquals(0.7f, info.progress!!, 0.01f)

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
    }

    @Test
    fun `touch zones stay inside widget bounds without overlapping`() {
        fun inside(box: WidgetRenderer.FrameF, w: Float, h: Float) {
            assertTrue(box.left >= -0.01f)
            assertTrue(box.top >= -0.01f)
            assertTrue(box.right <= w + 0.01f)
            assertTrue(box.bottom <= h + 0.01f)
            assertTrue(box.width() > 0f && box.height() > 0f)
        }
        fun overlaps(a: WidgetRenderer.FrameF, b: WidgetRenderer.FrameF): Boolean =
            a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

        val compactToggle = ExtendedWidgetGeometry.toggleBox(ExtendedWidgetKind.COMPACT_2X1, 360f, 120f)
        inside(compactToggle, 360f, 120f)
        assertNull(ExtendedWidgetGeometry.pingBox(ExtendedWidgetKind.COMPACT_2X1, 360f, 120f))

        val stripToggle = ExtendedWidgetGeometry.toggleBox(ExtendedWidgetKind.STRIP_4X1, 780f, 150f)
        val stripPing = ExtendedWidgetGeometry.pingBox(ExtendedWidgetKind.STRIP_4X1, 780f, 150f)!!
        inside(stripToggle, 780f, 150f)
        inside(stripPing, 780f, 150f)
        assertFalse(overlaps(stripToggle, stripPing))

        val expToggle = ExtendedWidgetGeometry.toggleBox(ExtendedWidgetKind.EXPANDED_4X2, 780f, 360f)
        val expPing = ExtendedWidgetGeometry.pingBox(ExtendedWidgetKind.EXPANDED_4X2, 780f, 360f)!!
        val expSub = ExtendedWidgetGeometry.subscriptionBox(780f, 360f)
        val (down, up) = ExtendedWidgetGeometry.speedBoxes(780f, 360f)
        listOf(expToggle, expPing, expSub, down, up).forEach { inside(it, 780f, 360f) }
        assertFalse(overlaps(expToggle, expPing))
        assertFalse(overlaps(expSub, expPing))
        assertFalse(overlaps(down, up))
    }
}
