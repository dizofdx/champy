package slop.miho.chumpy.widget

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import slop.miho.chumpy.MainActivity
import slop.miho.chumpy.R

/** Shared alert notification helper for widget and trampoline action failures. */
internal object WidgetAlerts {
    private const val ALERT_CHANNEL_ID = "chumpy-alerts"
    private const val ALERT_NOTIFICATION_ID = 2
    private const val REQUEST_OPEN = 0

    fun notifyActionError(context: Context, reason: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                ALERT_CHANNEL_ID,
                context.getString(R.string.notif_channel_alerts),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                setShowBadge(false)
                description = context.getString(R.string.notif_channel_alerts_desc)
            },
        )
        val open = PendingIntent.getActivity(
            context,
            REQUEST_OPEN,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.notify(
            ALERT_NOTIFICATION_ID,
            Notification.Builder(context, ALERT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_vpn)
                .setContentTitle(context.getString(R.string.notif_reconnect_failed_title))
                .setContentText(reason)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }
}
