package com.zimujun.app.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.security.MessageDigest

class ModelStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun testCatalog(): List<ModelSpec> = listOf(
        ModelSpec(
            id = ModelId.SILERO_VAD,
            displayName = "VAD",
            fileName = "silero_vad.onnx",
            approxBytes = 10,
            minValidBytes = 4,
            mirrorUrl = "https://example.com/vad",
        ),
        ModelSpec(
            id = ModelId.SENSE_VOICE_MODEL,
            displayName = "ASR",
            fileName = "model.int8.onnx",
            approxBytes = 10,
            minValidBytes = 4,
            mirrorUrl = "https://example.com/asr",
        ),
        ModelSpec(
            id = ModelId.SENSE_VOICE_TOKENS,
            displayName = "Tokens",
            fileName = "tokens.txt",
            approxBytes = 10,
            minValidBytes = 4,
            mirrorUrl = "https://example.com/tokens",
        ),
        ModelSpec(
            id = ModelId.HY_MT_GGUF,
            displayName = "MT",
            fileName = "HY-MT1.5-1.8B-Q4_K_M.gguf",
            approxBytes = 10,
            minValidBytes = 4,
            mirrorUrl = "https://example.com/mt",
            allowCustomFileName = true,
        ),
    )

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun reportsMissingWhenDirectoryEmpty() {
        val store = ModelStore(tempFolder.newFolder("models"), testCatalog())
        assertFalse(store.allReady())
        assertEquals(4, store.missingOrInvalid().size)
    }

    @Test
    fun importsAndValidatesFilesWithSha256() {
        val store = ModelStore(tempFolder.newFolder("models"), testCatalog())
        val payload = "valid-model-bytes".toByteArray()
        val ok = store.importFromStream(
            id = ModelId.SILERO_VAD,
            input = ByteArrayInputStream(payload),
            expectedSha256 = sha256(payload),
        )
        assertTrue(ok.isSuccess)
        assertTrue(store.statusOf(ModelId.SILERO_VAD).isValid)

        val bad = store.importFromStream(
            id = ModelId.SENSE_VOICE_MODEL,
            input = ByteArrayInputStream(payload),
            expectedSha256 = "0000",
        )
        assertTrue(bad.isFailure)
        assertFalse(store.statusOf(ModelId.SENSE_VOICE_MODEL).exists)
    }

    @Test
    fun rejectsTruncatedFileBelowMinValidBytes() {
        val store = ModelStore(tempFolder.newFolder("models"), testCatalog())
        val res = store.importFromStream(
            id = ModelId.SENSE_VOICE_TOKENS,
            input = ByteArrayInputStream("ab".toByteArray()),
        )
        assertTrue(res.isFailure)
        assertFalse(store.statusOf(ModelId.SENSE_VOICE_TOKENS).isValid)
    }

    @Test
    fun supportsCustomGgufReplacementAndClearAll() {
        val store = ModelStore(tempFolder.newFolder("models"), testCatalog())
        val customPayload = "custom-gguf-payload".toByteArray()
        val imported = store.importFromStream(
            id = ModelId.HY_MT_GGUF,
            input = ByteArrayInputStream(customPayload),
            overrideFileName = "my-custom-translator.gguf",
        )
        assertTrue(imported.isSuccess)
        assertEquals("my-custom-translator.gguf", store.resolveFile(ModelId.HY_MT_GGUF).name)
        assertTrue(store.statusOf(ModelId.HY_MT_GGUF).isValid)
        assertEquals(customPayload.size.toLong(), store.totalBytesUsed())

        assertTrue(store.clearAll())
        assertFalse(store.statusOf(ModelId.HY_MT_GGUF).exists)
        assertEquals(0L, store.totalBytesUsed())
    }
}
