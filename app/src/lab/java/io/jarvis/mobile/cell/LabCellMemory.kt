package io.jarvis.mobile.cell

import android.content.Context
import android.util.AtomicFile
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.jarvis.mobile.cell07.CellBlob
import io.jarvis.mobile.cell07.CellStore
import java.io.File
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Process-local ON; deliberately not persisted or restored on update. */
object LabCellMemory {
    @Volatile private var instance: CellStore? = null
    @Synchronized fun get(context: Context): CellStore = instance ?: create(context.applicationContext).also { instance = it }
    private fun create(context: Context): CellStore {
        val file = File(context.noBackupFilesDir, "cell-context-v1.bin")
        val atomic = AtomicFile(file)
        val blob = object : CellBlob {
            override fun read(): ByteArray? {
                if (!file.exists() && !File(file.path + ".bak").exists()) return null
                return atomic.openRead().use { stream ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(4096)
                    while (true) {
                        val n = stream.read(buffer)
                        if (n < 0) break
                        require(output.size() + n <= 65536)
                        output.write(buffer, 0, n)
                    }
                    val bytes = output.toByteArray()
                    require(bytes.size <= 65536)
                    bytes
                }
            }
            override fun write(value: ByteArray) {
                val stream = atomic.startWrite()
                try { stream.write(value); atomic.finishWrite(stream) }
                catch (e: Exception) { atomic.failWrite(stream); throw e }
            }
            override fun erase() {
                atomic.delete()
                check(!file.exists() && !File(file.path + ".bak").exists() && !File(file.path + ".new").exists())
            }
        }
        return CellStore(blob, { allowCreate ->
            val alias = "jarvis.lab.cell.context.v1"
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(alias, null) as? SecretKey) ?: run {
                check(allowCreate && !ks.containsAlias(alias)) { "CELL_KEY_MISSING" }
                KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
                    init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setRandomizedEncryptionRequired(true).build())
                }.generateKey()
            }
        })
    }
}
