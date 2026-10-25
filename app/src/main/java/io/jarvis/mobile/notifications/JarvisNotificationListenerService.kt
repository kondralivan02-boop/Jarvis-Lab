package io.jarvis.mobile.notifications

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class JarvisNotificationListenerService : NotificationListenerService() {

    fun operationFingerprint(query: String?): String {
        io.jarvis.mobile.agent.AndroidOperationAuthority.requireOwner(this)
        val targets = if (query == null) activeNotifications.toList() else listOf(findUnique(query))
        return fingerprint(targets)
    }

    private fun fingerprint(targets: List<StatusBarNotification>): String {
        require(targets.size <= 256) { "OPERATION_NOTIFICATION_LIMIT" }
        val data = targets.sortedBy { it.key }.joinToString("|") {
            it.key+":"+it.packageName+":"+it.postTime+":"+it.isClearable+":"+
                it.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()+":"+
                it.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()+":"+
                it.notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString()+":"+
                it.notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()+":"+
                it.notification.contentIntent?.hashCode()
        }
        return java.security.MessageDigest.getInstance("SHA-256").digest(data.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    override fun onListenerConnected() {
        removedAtMillis.clear()
        instance = this
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn?.key?.let { key ->
            val now = System.currentTimeMillis()
            pruneRemovedHistory(now)
            removedAtMillis[key] = now
        }
        super.onNotificationRemoved(sbn)
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        removedAtMillis.clear()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        removedAtMillis.clear()
        super.onDestroy()
    }

    private fun pruneRemovedHistory(now: Long) {
        removedAtMillis.entries.removeIf {
            now - it.value > REMOVED_HISTORY_TTL_MS
        }
        if (removedAtMillis.size <= MAX_REMOVED_HISTORY) {
            return
        }
        removedAtMillis.entries
            .sortedBy { it.value }
            .take(removedAtMillis.size - MAX_REMOVED_HISTORY)
            .forEach { removedAtMillis.remove(it.key, it.value) }
    }

    fun summary(maxItems: Int = 20): String {
        io.jarvis.mobile.agent.AndroidOperationAuthority.requireServiceDispatch(this,io.jarvis.mobile.agent.Action.ReadNotifications)
        val snapshot = activeNotifications?.toList().orEmpty()
        io.jarvis.mobile.agent.AndroidOperationAuthority.requireBoundContext(fingerprint(snapshot))
        val items = snapshot.take(maxItems)

        if (items.isEmpty()) return "No active notifications"

        return items.mapIndexed { index, sbn ->
            val title = sbn.notification.extras
                .getCharSequence(Notification.EXTRA_TITLE)
                ?.toString()
                ?.trim()
                .orEmpty()
            val text = sbn.notification.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                ?.trim()
                .orEmpty()

            buildString {
                append(index + 1)
                append("|package=")
                append(sbn.packageName)
                append("|title=")
                append(title.take(180))
                append("|text=")
                append(text.take(300))
                append("|clearable=")
                append(sbn.isClearable)
            }
        }.joinToString("\n")
    }

    fun openMatching(query: String): String {
        io.jarvis.mobile.agent.AndroidOperationAuthority.requireServiceDispatch(this,io.jarvis.mobile.agent.Action.OpenNotification(query))
        val target = findUnique(query)
        io.jarvis.mobile.agent.AndroidOperationAuthority.requireBoundContext(fingerprint(listOf(target)))
        val intent = target.notification.contentIntent
            ?: error("Notification cannot be opened")
        intent.send()
        return "Notification open request sent for " +
            target.packageName
    }

    fun validateDismissTarget(query: String): String {
        if (io.jarvis.mobile.BuildConfig.APPLICATION_ID.endsWith(".lab")) io.jarvis.mobile.agent.AndroidOperationAuthority.requireOwner(this)
        val target = findUnique(query)
        require(target.isClearable) {
            "Notification is not clearable: " +
                target.packageName
        }
        return "Notification ready for dismissal from " +
            target.packageName
    }

    fun dismissMatching(query: String): String {
        io.jarvis.mobile.agent.AndroidOperationAuthority.requireServiceDispatch(this,io.jarvis.mobile.agent.Action.DismissNotification(query))
        val target = findUnique(query)
        require(target.isClearable) {
            "Notification is not clearable: " +
                target.packageName
        }

        io.jarvis.mobile.agent.AndroidOperationAuthority.requireBoundContext(fingerprint(listOf(target)))
        val key = target.key
        val packageName = target.packageName
        removedAtMillis.remove(key)
        cancelNotification(key)

        val deadline =
            System.currentTimeMillis() +
                DISMISS_VERIFY_TIMEOUT_MS

        var removed = false

        while (System.currentTimeMillis() < deadline) {
            if (
                removedAtMillis.containsKey(key) ||
                !isActive(key)
            ) {
                removed = true
                break
            }
            Thread.sleep(DISMISS_VERIFY_POLL_MS)
        }

        if (!removed) {
            error(
                "Notification dismissal was not confirmed: " +
                    packageName
            )
        }

        Thread.sleep(REPOST_SETTLE_DELAY_MS)

        val reposted =
            activeNotifications
                ?.any { candidate ->
                    matches(candidate, query)
                }
                ?: false

        removedAtMillis.remove(key)

        return if (reposted) {
            "Dismissed notification from " +
                packageName +
                " but the app reposted a matching notification"
        } else {
            "Dismissed notification from " +
                packageName
        }
    }

    private fun isActive(key: String): Boolean =
        activeNotifications
            ?.any { it.key == key }
            ?: false

    private fun findUnique(query: String): StatusBarNotification {
        val needle = query.trim()
        require(needle.isNotBlank()) {
            "Notification query is empty"
        }

        val matches = activeNotifications
            ?.filter { matches(it, needle) }
            .orEmpty()

        require(matches.isNotEmpty()) {
            "Notification not found: $needle"
        }
        require(matches.size == 1) {
            "Notification query is ambiguous; matches=" +
                matches.size
        }
        return matches.single()
    }

    private fun matches(
        sbn: StatusBarNotification,
        query: String
    ): Boolean {
        val extras = sbn.notification.extras
        val fields = listOf(
            sbn.packageName,
            extras
                .getCharSequence(Notification.EXTRA_TITLE)
                ?.toString()
                .orEmpty(),
            extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty(),
            extras
                .getCharSequence(Notification.EXTRA_SUB_TEXT)
                ?.toString()
                .orEmpty(),
            extras
                .getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?.toString()
                .orEmpty()
        )
            .map(::normalizeForMatch)

        val queryTokens =
            normalizeForMatch(query)
                .split(' ')
                .filter { it.isNotBlank() }

        if (queryTokens.isEmpty()) {
            return false
        }

        return queryTokens.all { token ->
            fields.any { field ->
                field.contains(token)
            }
        }
    }

    private fun normalizeForMatch(value: String): String =
        value
            .lowercase(Locale.ROOT)
            .replace(
                Regex("[^\\p{L}\\p{N}]+"),
                " "
            )
            .trim()

    companion object {
        private const val DISMISS_VERIFY_TIMEOUT_MS =
            1_500L
        private const val DISMISS_VERIFY_POLL_MS =
            100L
        private const val REPOST_SETTLE_DELAY_MS =
            500L
        private const val REMOVED_HISTORY_TTL_MS =
            60_000L
        private const val MAX_REMOVED_HISTORY = 256

        private val removedAtMillis =
            ConcurrentHashMap<String, Long>()

        @Volatile
        var instance: JarvisNotificationListenerService? = null
            private set
    }
}
