package io.jarvis.mobile.cell07

import java.io.*
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Atomic encrypted blob port: Android uses AtomicFile; no test hooks. */
interface CellBlob {
    fun read(): ByteArray?
    fun write(value: ByteArray)
    fun erase()
}

/** Core shared by host tests and the Lab Android backend. Never grants authority. */
class CellStore(private val blob: CellBlob, private val key: (Boolean) -> SecretKey,
                private val clock: () -> Long = System::currentTimeMillis) : MemoryProvider, MemoryConfirmation {
    private val guard = MemoryContextGenerationGuard()
    val bridge: MemoryBridgeContract = ControlledMemoryBridge(this, guard)
    @Synchronized fun enabled() = guard.isContextAvailable()
    @Synchronized fun enable() { guard.enable() }
    @Synchronized fun disable() { guard.disable() }

    @Synchronized fun propose(content: String, type: MemoryType, scope: MemoryScope): MemoryCandidate {
        check(enabled()) { "CELL_OFF" }
        require(content.isNotBlank() && content.length <= 4096)
        val records = load()
        require(records.size < 128)
        val r = MemoryRecord(UUID.randomUUID().toString(), type, content, MemoryStatus.CANDIDATE,
            1, scope, clock(), null)
        save(records + r)
        return MemoryCandidate(r.id, r.content, r.type, r.scope, r.version)
    }
    @Synchronized fun confirmVersion(id: String, expectedVersion: Long): MemoryRecord {
        check(enabled()) { "CELL_OFF" }
        val records = load().toMutableList()
        val i = records.indexOfFirst { it.id == id }
        require(i >= 0)
        val old = records[i]
        require(old.status == MemoryStatus.CANDIDATE && old.version == expectedVersion)
        val result = old.copy(status = MemoryStatus.CONFIRMED, version = Math.addExact(old.version, 1), confirmedAt = clock())
        records[i] = result
        save(records)
        return result
    }
    @Synchronized fun revokeRecord(id: String) {
        check(enabled()) { "CELL_OFF" }
        save(load().map { if (it.id == id) it.copy(status = MemoryStatus.REVOKED, version = Math.addExact(it.version, 1)) else it })
    }
    @Synchronized fun delete(id: String): Boolean {
        check(enabled()) { "CELL_OFF" }
        guard.beginDelete()
        val records = load()
        val result = records.filterNot { it.id == id }
        save(result)
        guard.finishDeletion()
        return result.size != records.size
    }
    @Synchronized fun wipe() {
        guard.beginWipe()
        blob.erase()
        guard.finishDeletion()
    }
    @Synchronized fun queryNow(request: MemoryQuery): MemoryResult {
        if (!enabled()) return MemoryResult.Off
        require(request.limit in 1..128)
        return try {
            val records = load().filter { it.status == MemoryStatus.CONFIRMED && it.confirmedAt != null &&
                (request.scope == null || request.scope == it.scope.name) }.take(request.limit)
            if (records.isEmpty()) MemoryResult.Empty else MemoryResult.Available(records)
        } catch (_: Exception) { MemoryResult.Unavailable }
    }
    override suspend fun query(request: MemoryQuery) = queryNow(request)
    override suspend fun createCandidate(content: String, type: MemoryType, scope: MemoryScope) = propose(content, type, scope)
    override suspend fun confirm(candidateId: String, expectedVersion: Long) = confirmVersion(candidateId, expectedVersion)
    override suspend fun revoke(recordId: String) { revokeRecord(recordId) }

    private fun load(): List<MemoryRecord> {
        val value = blob.read() ?: return emptyList()
        require(value.size in 29..65536 && value[0] == 1.toByte())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, value.copyOfRange(1, 13)))
        cipher.updateAAD(byteArrayOf(1))
        val clear = cipher.doFinal(value.copyOfRange(13, value.size))
        try {
            return DataInputStream(ByteArrayInputStream(clear)).use { input ->
                require(input.readInt() == 1)
                val n = input.readInt(); require(n in 0..128)
                val result = List(n) {
                    MemoryRecord(input.readUTF(), MemoryType.valueOf(input.readUTF()), input.readUTF(),
                        MemoryStatus.valueOf(input.readUTF()), input.readLong(), MemoryScope.valueOf(input.readUTF()),
                        input.readLong(), input.readLong().takeUnless { it == -1L })
                }
                require(input.available() == 0 && result.map { it.id }.distinct().size == n)
                require(result.all { it.version > 0 && it.createdAt != null && it.content.length <= 4096 &&
                    (it.status != MemoryStatus.CONFIRMED || it.confirmedAt != null) })
                result
            }
        } finally { clear.fill(0) }
    }
    private fun save(records: List<MemoryRecord>) {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(1); out.writeInt(records.size)
            records.forEach { r ->
                out.writeUTF(r.id); out.writeUTF(r.type.name); out.writeUTF(r.content); out.writeUTF(r.status.name)
                out.writeLong(r.version); out.writeUTF(r.scope.name); out.writeLong(requireNotNull(r.createdAt))
                out.writeLong(r.confirmedAt ?: -1L)
            }
        }
        val clear = bytes.toByteArray()
        try {
            // Same provider-generated IV/AAD design as CELL-05.9. No caller nonce.
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key(blob.read() == null))
            require(cipher.iv.size == 12)
            cipher.updateAAD(byteArrayOf(1))
            val result = byteArrayOf(1) + cipher.iv + cipher.doFinal(clear)
            require(result.size <= 65536)
            blob.write(result)
        } finally { clear.fill(0) }
    }
}
