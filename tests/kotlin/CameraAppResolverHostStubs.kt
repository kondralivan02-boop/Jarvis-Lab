@file:Suppress("UNUSED_PARAMETER")
package io.jarvis.mobile.agent

// Launcher catalogue fixture only. These stubs never launch an Android activity.
class Intent(action: String) {
    fun addCategory(category: String) = this
    companion object { const val ACTION_MAIN = "MAIN"; const val CATEGORY_LAUNCHER = "LAUNCHER" }
}
class HostActivityInfo(val packageName: String)
class HostLauncherApp(val label: String, packageName: String) {
    val activityInfo = HostActivityInfo(packageName)
    fun loadLabel(pm: HostPackageManager): CharSequence = label
}
class HostPackageManager(private val apps: List<HostLauncherApp>) {
    fun queryIntentActivities(intent: Intent, flags: Int) = apps
}
class HostContext(apps: List<HostLauncherApp>) { val packageManager = HostPackageManager(apps) }
