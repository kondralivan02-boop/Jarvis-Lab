package io.jarvis.mobile.hearing

import java.io.InputStream
import java.security.MessageDigest

/** Fail in managed code before native loaders can abort on missing/corrupt assets. */
object HearingModelIntegrity {
    private val expected = mapOf(
        "hearing/encoder.int8.onnx" to "e0db705e94ec35d803b1df4f40cda23d064e1142977c80ab288430b109777a9d",
        "hearing/decoder.onnx" to "89b3088a9e20e1ef7f2e85ce1a3478afe6a9c4ac57369cabcc4beb8e95328ea0",
        "hearing/joiner.int8.onnx" to "b55784b071ab7512eab4c7c44e4f5478284ef33c83562cc6a249b972515a31e5",
        "hearing/tokens.txt" to "93bbbc0bae6b78c0bbb743d4aa9fded3bb5ff3aac5f0200e3a769a5a05e0fdf6",
        "hearing/silero_vad.onnx" to "2623a2953f6ff3d2c1e61740c6cdb7168133479b267dfef114a4a3cc5bdd788f"
    )
    fun verify(open:(String)->InputStream) {
        val buffer=ByteArray(65536)
        try {
            for((name,hash) in expected) {
                val digest=MessageDigest.getInstance("SHA-256")
                open(name).use { input ->
                    while(true) {
                        val n=input.read(buffer)
                        if(n<0) break
                        if(n==0) throw java.io.IOException("Empty model read")
                        digest.update(buffer,0,n)
                    }
                }
                check(digest.digest().joinToString(""){ "%02x".format(it) }==hash) { "Invalid hearing model asset" }
            }
        } finally { buffer.fill(0) }
    }
}
