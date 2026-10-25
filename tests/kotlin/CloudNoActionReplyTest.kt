package io.jarvis.mobile.agent

fun main() {
    var assertions = 0
    fun verify(value: Boolean) { check(value); assertions++ }

    // An empty no-action cloud plan cannot turn into a fictitious success.
    for (input in listOf("", " ", "\t\n")) {
        val reply = CloudNoActionReply.resolve(input, labPackage = true)
        verify(reply == "Ответ модели пустой. Выполнение команды не подтверждено.")
        verify(reply != "Готово")
    }

    // Ordinary text-only cloud answers remain untouched.
    verify(CloudNoActionReply.resolve("Это справочный ответ.", labPackage = true) == "Это справочный ответ.")
    verify(CloudNoActionReply.resolve("Готово", labPackage = true) == "Готово")

    // The legacy stable Mobile build is not affected by this Lab-specific work.
    verify(CloudNoActionReply.resolve("", labPackage = false) == "Готово")
    verify(CloudNoActionReply.resolve("Текст", labPackage = false) == "Текст")

    println("LAB CLOUD NO-ACTION REPLY JVM: PASS; assertions=$assertions")
}
