package app.zigs.android

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

internal class MessageNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun canPost(): Boolean =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
            manager.areNotificationsEnabled() && manager.getNotificationChannel(channel)?.importance !=
            NotificationManager.IMPORTANCE_NONE

    fun show() {
        manager.createNotificationChannel(NotificationChannel(channel, "Private messages",
            NotificationManager.IMPORTANCE_DEFAULT).apply {
            lockscreenVisibility = Notification.VISIBILITY_SECRET
            setShowBadge(false)
        })
        if (!canPost()) return
        val open = PendingIntent.getActivity(context, id,
            Intent(context, MainActivity::class.java).setAction(openAction)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.zigs_people)
            .setContentTitle("New Zigs message")
            .setContentIntent(open)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setAutoCancel(true)
            .build()
        try {
            manager.notify(id, notification)
        } catch (_: SecurityException) {
            // Permission may have been revoked since checking it.
        }
    }

    fun clear() = manager.cancel(id)

    companion object {
        const val openAction = "app.zigs.android.OPEN_MESSAGES"
        private const val id = 110
        private const val channel = "private-messages"
    }
}
