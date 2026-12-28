package slop.miho.chumpy.widget

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import slop.miho.chumpy.MainActivity
import slop.miho.chumpy.R
import slop.miho.chumpy.core.ChumpyVpnService
import slop.miho.chumpy.core.CoreConfigFile

/**
 * Transparent trampoline Activity invoked by widgets and the Quick Settings tile only when
 * VPN permission is missing, no config is prepared, or the selected profile changed in UI
 * without rewriting session.json.
 */
class WidgetActionActivity : ComponentActivity() {
    companion object {
        const val ACTION_PREPARE_AND_CONNECT = "slop.miho.chumpy.widget.PREPARE_AND_CONNECT"
        const val ACTION_SYNC_AND_CONNECT = "slop.miho.chumpy.widget.SYNC_AND_CONNECT"
    }

    private val consentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            syncAndConnect()
        } else {
            finishWithoutAnim()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        handleAction()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAction()
    }

    private fun handleAction() {
        val action = intent?.action ?: ACTION_PREPARE_AND_CONNECT
        lifecycleScope.launch {
            val profile = withContext(Dispatchers.IO) { OrbWidget.selectedProfile(this@WidgetActionActivity) }
            if (profile == null && !CoreConfigFile.has(this@WidgetActionActivity)) {
                startActivity(Intent(this@WidgetActionActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                finishWithoutAnim()
                return@launch
            }
            val consent = VpnService.prepare(this@WidgetActionActivity)
            if (consent != null) {
                consentLauncher.launch(consent)
                return@launch
            }
            if (action == ACTION_PREPARE_AND_CONNECT || action == ACTION_SYNC_AND_CONNECT) {
                syncAndConnect()
            } else {
                finishWithoutAnim()
            }
        }
    }

    private fun syncAndConnect() {
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val profile = OrbWidget.selectedProfile(this@WidgetActionActivity)
                    if (profile != null) {
                        OrbWidget.handOffConfig(this@WidgetActionActivity, profile)
                    } else if (!CoreConfigFile.has(this@WidgetActionActivity)) {
                        throw IllegalStateException(getString(R.string.error_no_config))
                    }
                }
                ChumpyVpnService.startConnect(this@WidgetActionActivity)
                ChumpyWidgets.tellAll(this@WidgetActionActivity)
            } catch (e: Exception) {
                Log.e("Chumpy/WidgetTrampoline", "Could not prepare VPN connection", e)
                WidgetAlerts.notifyActionError(
                    this@WidgetActionActivity,
                    e.message ?: getString(R.string.error_unknown),
                )
            } finally {
                finishWithoutAnim()
            }
        }
    }

    private fun finishWithoutAnim() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
