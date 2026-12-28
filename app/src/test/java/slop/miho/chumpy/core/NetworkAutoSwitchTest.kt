package slop.miho.chumpy.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import slop.miho.chumpy.data.ConnectionSettings

class NetworkAutoSwitchTest {
    @Test
    fun `ignores VPN interfaces and networks without NOT_VPN or internet`() {
        assertNull(
            NetworkAutoSwitch.classify(
                hasNotVpn = false,
                hasVpnTransport = false,
                hasInternet = true,
                hasWifi = true,
                hasCellular = false,
            ),
        )
        assertNull(
            NetworkAutoSwitch.classify(
                hasNotVpn = true,
                hasVpnTransport = true,
                hasInternet = true,
                hasWifi = true,
                hasCellular = true,
            ),
        )
        assertNull(
            NetworkAutoSwitch.classify(
                hasNotVpn = true,
                hasVpnTransport = false,
                hasInternet = false,
                hasWifi = false,
                hasCellular = true,
            ),
        )
    }

    @Test
    fun `distinguishes Wi-Fi and Cellular and prefers Wi-Fi when both are present`() {
        assertEquals(
            PhysicalTransport.WIFI,
            NetworkAutoSwitch.classify(true, false, true, hasWifi = true, hasCellular = false),
        )
        assertEquals(
            PhysicalTransport.CELLULAR,
            NetworkAutoSwitch.classify(true, false, true, hasWifi = false, hasCellular = true),
        )
        assertEquals(
            PhysicalTransport.WIFI,
            NetworkAutoSwitch.resolveEffective(listOf(PhysicalTransport.CELLULAR, PhysicalTransport.WIFI)),
        )
        assertEquals(
            PhysicalTransport.CELLULAR,
            NetworkAutoSwitch.resolveEffective(listOf(PhysicalTransport.CELLULAR)),
        )
        assertNull(NetworkAutoSwitch.resolveEffective(emptyList()))
    }

    @Test
    fun `shouldSwitch guards enabled, tunnel state, null target, and same profile`() {
        val settings = ConnectionSettings(
            networkAutoSwitchEnabled = true,
            wifiProfileId = "wifi-1",
            cellularProfileId = null,
        )
        assertEquals("wifi-1", NetworkAutoSwitch.targetProfileId(settings, PhysicalTransport.WIFI))
        assertNull(NetworkAutoSwitch.targetProfileId(settings, PhysicalTransport.CELLULAR))
        assertTrue(NetworkAutoSwitch.shouldSwitch(true, true, "cell-1", "wifi-1"))
        assertFalse(NetworkAutoSwitch.shouldSwitch(false, true, "cell-1", "wifi-1"))
        assertFalse(NetworkAutoSwitch.shouldSwitch(true, false, "cell-1", "wifi-1"))
        assertFalse(NetworkAutoSwitch.shouldSwitch(true, true, "wifi-1", "wifi-1"))
        assertFalse(NetworkAutoSwitch.shouldSwitch(true, true, "wifi-1", null))
        assertEquals(3_000L, NetworkAutoSwitch.DEBOUNCE_MILLIS)
    }
}
