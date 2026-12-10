package com.openjarvis.jarvis

import android.app.Notification
import android.service.notification.NotificationListenerService

/** Lets Jarvis read notifications once the user grants "notification access". */
class NotificationReader : NotificationListenerService() {

    override fun onListenerConnected() {
        instance = this
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        private var instance: NotificationReader? = null

        private val IGNORED = setOf("android", "com.android.systemui", "com.openjarvis.jarvis")

        /** Newest first; null when access was not granted (or not connected yet). */
        fun recent(limit: Int): List<String>? {
            val service = instance ?: return null
            val active = try {
                service.activeNotifications ?: return emptyList()
            } catch (e: SecurityException) {
                return null
            }
            return active
                .filter { it.packageName !in IGNORED && !it.isOngoing }
                .sortedByDescending { it.postTime }
                .mapNotNull { sbn ->
                    val extras = sbn.notification.extras
                    val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
                    val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
                        ?.toString()?.trim().orEmpty()
                    if (title.isEmpty() && text.isEmpty()) null else "[${appName(service, sbn.packageName)}] $title: $text"
                }
                .take(limit)
        }

        private fun appName(service: NotificationReader, pkg: String): String = try {
            val pm = service.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (e: Exception) {
            pkg
        }
    }
}
