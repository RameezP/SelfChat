package selfchat

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Android calls this for each new notification, once you allow notification access. */
class PhoneNotifications : NotificationListenerService() {
    private val shown = HashMap<String, String>()

    override fun onNotificationPosted(item: StatusBarNotification) {
        val n = item.notification
        // Skip our own, music and downloads, and the "3 new messages" group headers.
        if (item.packageName == packageName || item.isOngoing) return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.take(200) ?: ""
        val text = (n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: n.extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.take(500) ?: ""
        if (title.isBlank() && text.isBlank()) return
        // Ignoring digits stops progress and timers from alerting every second.
        val signature = "$title\n$text".replace(Regex("\\d+"), "#")
        if (shown.put(item.key, signature) == signature) return
        Core.addAlert(appName(item.packageName), title, text)
    }

    override fun onNotificationRemoved(item: StatusBarNotification) { shown.remove(item.key) }

    private fun appName(id: String) = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(id, 0)).toString()
    } catch (e: Exception) { id }
}
