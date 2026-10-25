package android.content
open class Context {
 val applicationContext get()=this
 val packageName get()=io.jarvis.mobile.BuildConfig.APPLICATION_ID
 val packageManager=android.content.pm.PackageManager()
 fun getSystemService(name:String): Any? = android.app.KeyguardManager()
 fun checkSelfPermission(name:String)=if(TestPlatform.permission) 0 else -1
 fun registerReceiver(r:BroadcastReceiver,f:IntentFilter,flags:Int=0) {}
 companion object { const val KEYGUARD_SERVICE="keyguard"; const val RECEIVER_NOT_EXPORTED=4 }
}
object TestPlatform { var owner=true; var session=true; var permission=true; var locked=false; var target="target"; var applicationId="io.jarvis.mobile.lab" }
abstract class BroadcastReceiver { abstract fun onReceive(context:Context?,intent:Intent?) }
class IntentFilter(s:String) { fun addAction(s:String) {} }
class Intent(val action:String,val uri:android.net.Uri) {
 var component:ComponentName?=null
 fun resolveActivity(pm:android.content.pm.PackageManager)=ComponentName("trusted/Handler")
 companion object { const val ACTION_SCREEN_OFF="off"; const val ACTION_USER_PRESENT="present"; const val ACTION_CALL="call"; const val ACTION_SENDTO="sms" }
}
class ComponentName(val name:String) { fun flattenToString()=name
 companion object { fun unflattenFromString(s:String)=ComponentName(s) }
}
