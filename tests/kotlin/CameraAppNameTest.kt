package io.jarvis.mobile.agent

fun main() {
    var count = 0
    val lab = HostAppNameMatcher(true)
    val stable = HostAppNameMatcher(false)
    fun case(value: Boolean, label: String) { check(value) { label }; count++ }
    case(lab.matches("Камера", "camera"), "English camera plan must resolve Russian launcher label")
    case(lab.matches("Camera", "камера"), "Russian camera plan must resolve English launcher label")
    case(lab.matches("Камера", "камеру"), "Russian accusative camera target must resolve launcher label")
    case(lab.matches("Camera", " КАМЕРУ "), "Camera aliases ignore case and surrounding space")
    case(lab.matches("Камера", "Камера"), "Exact label retained")
    case(lab.matches("Calculator", "calc"), "Existing unrelated substring match retained")
    case(!lab.matches("Gallery", "камера"), "Gallery is not camera")
    case(!lab.matches("Camera settings", "камеру"), "Do not guess an alias from a partial launcher label")
    case(!lab.matches("Camera", "сделай фото"), "Photo request is not an application name")
    case(!stable.matches("Камера", "camera"), "Stable matcher behavior retained")
    case(!stable.matches("Камера", "камеру"), "Stable inflection behavior retained")
    fun resolver(vararg apps: HostLauncherApp) = HostAppNameMatcher(true, HostContext(apps.toList()))
    val russian = resolver(HostLauncherApp("Камера", "com.fixture.camera"))
    case(russian.resolve("camera") == "com.fixture.camera", "Canonicalization resolves translated camera name")
    case(russian.resolve("камеру") == "com.fixture.camera", "Canonicalization resolves Russian inflection")
    case(russian.resolve("com.fixture.camera") == "com.fixture.camera", "Canonical package remains accepted on repeated resolution")
    val ambiguous = resolver(HostLauncherApp("Camera", "com.fixture.one"), HostLauncherApp("Камера", "com.fixture.two"))
    case(runCatching { ambiguous.resolve("камеру") }.isFailure, "Two camera packages remain ambiguous and blocked")
    case(ambiguous.resolve("Camera") == "com.fixture.one", "Exact existing launcher name still wins")
    val duplicate = resolver(HostLauncherApp("Camera", "com.fixture.one"), HostLauncherApp("Камера", "com.fixture.one"))
    case(duplicate.resolve("камеру") == "com.fixture.one", "Multiple launcher entries for one package remain one target")
    case(runCatching { russian.resolve("Gallery") }.isFailure, "Missing app remains blocked")
    println("CAMERA APP NAME MATCHER JVM: $count/$count PASS (actual extracted matcher; no Android launch)")
}
