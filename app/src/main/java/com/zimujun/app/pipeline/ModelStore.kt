package com.zimujun.app.pipeline

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * 离线模型存储管理器：负责路径解析、文件完整性校验、原子导入与一键清理。
 * 不依赖 Android Context，便于纯 JVM 单元测试。
 */
class ModelStore(
    private val modelsDir: File,
    private val catalog: List<ModelSpec> = ModelCatalog.ALL,
) {
    private val customMtMetaFile = File(modelsDir, "custom_mt.txt")

    init {
        if (!modelsDir.exists()) {
            modelsDir.mkdirs()
        }
    }

    fun resolveFile(id: ModelId): File {
        val spec = catalog.first { it.id == id }
        if (id == ModelId.HY_MT_GGUF && customMtMetaFile.exists()) {
            val savedName = runCatching { customMtMetaFile.readText().trim() }.getOrNull().orEmpty()
            if (savedName.isNotEmpty()) {
                val safeName = File(savedName).name
                val customFile = File(modelsDir, safeName)
                if (customFile.exists()) {
                    return customFile
                }
            }
        }
        return File(modelsDir, spec.fileName)
    }

    fun statusOf(id: ModelId): ModelStatus {
        val spec = catalog.first { it.id == id }
        val file = resolveFile(id)
        val exists = file.exists() && file.isFile
        val size = if (exists) file.length() else 0L
        val validSize = exists && size >= spec.minValidBytes
        val validHash = if (validSize && !spec.sha256.isNullOrBlank()) {
            sha256Of(file).equals(spec.sha256, ignoreCase = true)
        } else {
            validSize
        }
        val customPath = if (exists && file.name != spec.fileName) file.absolutePath else null
        return ModelStatus(
            spec = spec,
            exists = exists,
            sizeBytes = size,
            isValid = validHash,
            customPath = customPath,
        )
    }

    fun allStatuses(): List<ModelStatus> = catalog.map { statusOf(it.id) }

    fun allReady(): Boolean = catalog.all { statusOf(it.id).isValid }

    fun missingOrInvalid(): List<ModelSpec> = catalog.filter { !statusOf(it.id).isValid }

    /**
     * 通过临时 `.part` 文件原子写入模型，校验大小与 SHA256 后再替换正式文件，杜绝半截损坏文件。
     */
    fun importFromStream(
        id: ModelId,
        input: InputStream,
        expectedSha256: String? = null,
        overrideFileName: String? = null,
    ): Result<File> = runCatching {
        if (!modelsDir.exists()) {
            modelsDir.mkdirs()
        }
        val spec = catalog.first { it.id == id }
        val targetName = if (spec.allowCustomFileName && !overrideFileName.isNullOrBlank()) {
            File(overrideFileName.trim()).name
        } else {
            spec.fileName
        }
        val targetFile = File(modelsDir, targetName)
        val partFile = File(modelsDir, "$targetName.part")
        if (partFile.exists()) {
            partFile.delete()
        }

        val digest = MessageDigest.getInstance("SHA-256")
        try {
            input.use { src ->
                partFile.outputStream().use { dst ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = src.read(buffer)
                        if (read <= 0) break
                        dst.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                    }
                    dst.flush()
                }
            }

            if (partFile.length() < spec.minValidBytes) {
                error("文件大小异常（${partFile.length()} 字节，最小要求 ${spec.minValidBytes} 字节）")
            }

            val requiredHash = expectedSha256 ?: spec.sha256
            if (!requiredHash.isNullOrBlank()) {
                val actualHash = digest.digest().toHexString()
                if (!actualHash.equals(requiredHash, ignoreCase = true)) {
                    error("SHA256 校验失败：期望 $requiredHash，实际 $actualHash")
                }
            }

            if (targetFile.exists()) {
                targetFile.delete()
            }
            if (!partFile.renameTo(targetFile)) {
                partFile.copyTo(targetFile, overwrite = true)
                partFile.delete()
            }

            if (id == ModelId.HY_MT_GGUF) {
                if (targetName != spec.fileName) {
                    val previous = resolveFile(id)
                    if (previous.exists() && previous.name != targetName) {
                        previous.delete()
                    }
                    customMtMetaFile.writeText(targetName)
                } else if (customMtMetaFile.exists()) {
                    customMtMetaFile.delete()
                }
            }
            targetFile
        } catch (t: Throwable) {
            if (partFile.exists()) partFile.delete()
            throw t
        }
    }

    fun clearAll(): Boolean {
        if (!modelsDir.exists()) return true
        var ok = true
        modelsDir.listFiles()?.forEach { child ->
            if (!child.deleteRecursively()) {
                ok = false
            }
        }
        return ok
    }

    fun totalBytesUsed(): Long {
        if (!modelsDir.exists()) return 0L
        return modelsDir.walkTopDown()
            .filter { it.isFile && !it.name.endsWith(".part") && it.name != customMtMetaFile.name }
            .sumOf { it.length() }
    }

    companion object {
        fun sha256Of(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { src ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = src.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().toHexString()
        }

        private fun ByteArray.toHexString(): String =
            joinToString(separator = "") { "%02x".format(it) }
    }
}
