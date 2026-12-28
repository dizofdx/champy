package slop.miho.chumpy.core

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import slop.miho.chumpy.MainActivity
import slop.miho.chumpy.R
import slop.miho.chumpy.data.ConnectionStore
import slop.miho.chumpy.data.SettingsStore
import slop.miho.chumpy.widget.WidgetActionActivity

/**
 * Quick Settings toggle running in ":core" right beside [ChumpyVpnService].
 * Starts/stops the tunnel directly when a valid config and VPN consent exist, avoiding
 * cross-process broadcast hops that can lose foreground-service privileges on Android 12-17.
 */
class QuickTileService : TileService() {

    companion object {
        /** Asks System UI to refresh the tile state on meaningful tunnel/profile transitions only. */
        fun requestSync(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, QuickTileService::class.java),
                )
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var settingsObserver: FileObserver? = null

    private val callback = object : ITunnelCallback.Stub() {
        override fun onStateChanged(state: Int, error: String?) {
            mainHandler.post { updateTile() }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        XrayCore.register(callback)
        settingsObserver?.stopWatching()
        @Suppress("DEPRECATION")
        val observer = object : FileObserver(filesDir.absolutePath, CLOSE_WRITE or MOVED_TO) {
            override fun onEvent(event: Int, path: String?) {
                if (path == SettingsStore.TILE_SETTINGS_FILE || path == "connection-settings.json") {
                    mainHandler.post { updateTile() }
                }
            }
        }
        settingsObserver = observer
        observer.startWatching()
        updateTile()
    }

    override fun onStopListening() {
        settingsObserver?.stopWatching()
        settingsObserver = null
        XrayCore.unregister(callback)
        super.onStopListening()
    }

    override fun onDestroy() {
        settingsObserver?.stopWatching()
        XrayCore.unregister(callback)
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        when (XrayCore.currentStatus().state) {
            TunnelState.UP, TunnelState.CONNECTING -> {
                ChumpyVpnService.startDisconnect(this)
                updateTile()
            }
            TunnelState.DISCONNECTING -> Unit
            TunnelState.DOWN -> {
                val hasConfig = CoreConfigFile.has(this)
                val needsConsent = VpnService.prepare(this) != null
                val selectedId = ConnectionStore.current(this).selectedProfileId
                val sessionId = CoreConfigFile.snapshot(this)?.profileId
                val staleConfig = selectedId != null && sessionId != selectedId

                if (!hasConfig && selectedId == null) {
                    launchActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } else if (needsConsent || staleConfig || !hasConfig) {
                    val action = if (needsConsent || !hasConfig) {
                        WidgetActionActivity.ACTION_PREPARE_AND_CONNECT
                    } else {
                        WidgetActionActivity.ACTION_SYNC_AND_CONNECT
                    }
                    launchActivity(
                        Intent(this, WidgetActionActivity::class.java)
                            .setAction(action)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    )
                } else {
                    // Direct start inside ":core": preserves QS tile FGS launch privilege with zero IPC hop.
                    ChumpyVpnService.startConnect(this)
                    updateTile()
                }
            }
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun launchActivity(intent: Intent) {
        unlockAndRun {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
                )
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        }
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val hasConfig = CoreConfigFile.has(this) || ConnectionStore.current(this).selectedProfileId != null
        val status = XrayCore.currentStatus()
        val up = status.state == TunnelState.UP
        val connecting = status.state == TunnelState.CONNECTING
        tile.label = getString(R.string.app_name)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                connecting -> getString(R.string.notif_connecting)
                hasConfig -> CoreConfigFile.readProfileName(this)?.let(::stripFlag)
                    ?: getString(R.string.notif_profile_unknown)
                else -> null
            }
        }
        // Strictly monochrome 24dp alpha-mask icons (System UI owns active/inactive tinting).
        tile.icon = Icon.createWithResource(
            this,
            if (up || connecting) R.drawable.ic_tile_on else R.drawable.ic_tile_off,
        )
        tile.state = when {
            !hasConfig -> Tile.STATE_UNAVAILABLE
            up || connecting -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.updateTile()
    }
}
