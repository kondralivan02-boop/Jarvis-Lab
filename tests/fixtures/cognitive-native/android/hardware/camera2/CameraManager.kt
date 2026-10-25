package android.hardware.camera2

import android.os.Handler

class CameraCharacteristics(private val flash: Boolean) {
    class Key<T>
    companion object { val FLASH_INFO_AVAILABLE = Key<Boolean>() }
    @Suppress("UNCHECKED_CAST")
    fun <T> get(key: Key<T>): T? = if (key == FLASH_INFO_AVAILABLE) flash as T else null
}

class CameraManager {
    open class TorchCallback {
        open fun onTorchModeChanged(cameraId: String, enabled: Boolean) = Unit
        open fun onTorchModeUnavailable(cameraId: String) = Unit
    }
    var cameraIdList: Array<String> = arrayOf("rear")
    var flashAvailable = true
    var torchEnabled = false
    var callbackUnavailable = false
    var suppressCallbacks = false
    var registerCalls = 0
    var unregisterCalls = 0
    var onRegister: (() -> Unit)? = null
    var onRead: (() -> Unit)? = null
    var writeCalls = 0
    fun getCameraCharacteristics(id: String): CameraCharacteristics {
        check(cameraIdList.contains(id))
        onRead?.invoke()
        return CameraCharacteristics(flashAvailable)
    }
    fun registerTorchCallback(cb: TorchCallback, handler: Handler) {
        registerCalls++
        onRegister?.invoke()
        if (!suppressCallbacks) {
            if (callbackUnavailable) cb.onTorchModeUnavailable(cameraIdList.first())
            else cb.onTorchModeChanged(cameraIdList.first(), torchEnabled)
        }
    }
    fun unregisterTorchCallback(cb: TorchCallback) { unregisterCalls++ }
    // Deliberate trap: any actual torch mutation is a test failure.
    fun setTorchMode(id: String, enabled: Boolean): Nothing {
        writeCalls++
        error("Torch write is forbidden in read-only observer")
    }
}
