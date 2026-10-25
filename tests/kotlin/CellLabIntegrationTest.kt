import io.jarvis.mobile.cell07.*
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

fun main() {
    var count = 0
    fun test(name: String, run: () -> Unit) { run(); count++; println("PASS: $name") }
    class Blob : CellBlob {
        var value: ByteArray? = null
        var reads = 0
        var writes = 0
        var failWrite = false
        override fun read(): ByteArray? { reads++; return value?.copyOf() }
        override fun write(value: ByteArray) { check(!failWrite); writes++; this.value = value.copyOf() }
        override fun erase() { value = null }
    }
    val blob = Blob()
    var key: SecretKey? = null
    var keyCalls = 0
    val keys: (Boolean) -> SecretKey = { create ->
        keyCalls++
        key ?: run { check(create); KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it } }
    }
    var now = 1000L
    val store = CellStore(blob, keys) { now++ }
    test("default OFF never touches storage or key") {
        check(store.queryNow(MemoryQuery()) == MemoryResult.Off)
        check(runCatching { store.propose("x", MemoryType.PREFERENCE, MemoryScope.USER) }.isFailure)
        check(blob.reads == 0 && blob.writes == 0 && keyCalls == 0)
    }
    store.enable()
    val candidate = store.propose("предпочтение", MemoryType.PREFERENCE, MemoryScope.USER)
    test("candidate is not exposed") { check(store.queryNow(MemoryQuery()) == MemoryResult.Empty) }
    test("wrong version rejected without write") {
        val n = blob.writes
        check(runCatching { store.confirmVersion(candidate.id, 2) }.isFailure)
        check(blob.writes == n)
    }
    val confirmed = store.confirmVersion(candidate.id, 1)
    test("exact version confirms; replay fails") {
        check(confirmed.version == 2L && confirmed.createdAt == 1000L && confirmed.confirmedAt == 1001L)
        check(runCatching { store.confirmVersion(candidate.id, 1) }.isFailure)
    }
    test("scope filters and timestamps round trip") {
        check((store.queryNow(MemoryQuery("USER")) as MemoryResult.Available).records.single() == confirmed)
        check(store.queryNow(MemoryQuery("SESSION")) == MemoryResult.Empty)
    }
    test("OFF blocks read, propose, confirm and revoke without IO") {
        store.disable(); val n = blob.reads
        check(store.queryNow(MemoryQuery()) == MemoryResult.Off)
        check(runCatching { store.propose("y", MemoryType.PREFERENCE, MemoryScope.USER) }.isFailure)
        check(runCatching { store.confirmVersion(candidate.id, 2) }.isFailure)
        check(runCatching { store.revokeRecord(candidate.id) }.isFailure)
        check(blob.reads == n)
    }
    val reopened = CellStore(blob, keys)
    test("new process store defaults OFF; explicit ON restores confirmed record") {
        check(!reopened.enabled()); reopened.enable()
        check((reopened.queryNow(MemoryQuery()) as MemoryResult.Available).records.single() == confirmed)
    }
    test("tampered ciphertext fails closed and cannot overwrite") {
        val old = blob.value!!.copyOf(); blob.value!![blob.value!!.lastIndex] = (blob.value!!.last().toInt() xor 1).toByte()
        check(reopened.queryNow(MemoryQuery()) == MemoryResult.Unavailable)
        check(runCatching { reopened.propose("z", MemoryType.PREFERENCE, MemoryScope.USER) }.isFailure)
        blob.value = old
    }
    test("missing key does not regenerate over saved history") {
        val oldKey = key; key = null
        check(reopened.queryNow(MemoryQuery()) == MemoryResult.Unavailable && key == null)
        check(runCatching { reopened.propose("z", MemoryType.PREFERENCE, MemoryScope.USER) }.isFailure && key == null)
        key = oldKey
    }
    test("failed atomic write preserves old confirmed state") {
        blob.failWrite = true
        check(runCatching { reopened.propose("z", MemoryType.PREFERENCE, MemoryScope.USER) }.isFailure)
        blob.failWrite = false
        check((reopened.queryNow(MemoryQuery()) as MemoryResult.Available).records.single() == confirmed)
    }
    test("DELETE persists, invalidates context and leaves OFF") {
        check(reopened.delete(candidate.id)); check(!reopened.enabled())
        val again = CellStore(blob, keys); again.enable(); check(again.queryNow(MemoryQuery()) == MemoryResult.Empty)
    }
    test("WIPE works at OFF, new store remains empty and OFF") {
        reopened.wipe(); check(blob.value == null)
        check(CellStore(blob, keys).queryNow(MemoryQuery()) == MemoryResult.Off)
    }
    println("CELL LAB INTEGRATION: $count/12 PASS (host crypto; Android runtime NOT RUN)")
}
