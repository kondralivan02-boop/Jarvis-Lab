package io.jarvis.mobile.agent

/**
 * A cloud plan may legitimately contain no Android actions (a text answer).
 * Preserve a nonblank answer verbatim, but never invent "Готово" when the
 * model returned neither an action nor reply in Lab. No user data is logged.
 *
 * Stable Mobile's legacy fallback is unchanged by the Lab-specific gate.
 */
internal object CloudNoActionReply {
    fun resolve(plannedReply: String, labPackage: Boolean): String {
        if (plannedReply.isNotBlank()) return plannedReply
        return if (labPackage) {
            "Ответ модели пустой. Выполнение команды не подтверждено."
        } else {
            "Готово"
        }
    }
}
