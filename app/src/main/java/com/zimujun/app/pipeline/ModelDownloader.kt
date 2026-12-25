package com.zimujun.app.pipeline

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * 离线模型国内镜像下载器（支持 HTTP Range 断点续传与协程取消）。
 * 仅在用户于「模型管理页」主动触发下载时工作。
 */
class ModelDownloader(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build(),
) {
    suspend fun downloadWithResume(
        url: String,
        targetFile: File,
        minValidBytes: Long = 1L,
        expectedSha256: String? = null,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            targetFile.parentFile?.mkdirs()
            val partFile = File(targetFile.parentFile, "${targetFile.name}.part")
            val existingBytes = if (partFile.exists()) partFile.length() else 0L

            val requestBuilder = Request.Builder().url(url)
            if (existingBytes > 0L) {
                requestBuilder.header("Range", "bytes=$existingBytes-")
            }

            client.newCall(requestBuilder.build()).execute().use { response ->
                val append = response.code == 206 && existingBytes > 0L
                if (!response.isSuccessful && response.code != 206) {
                    error("镜像下载失败：HTTP ${response.code}")
                }
                val body = response.body ?: error("响应体为空")
                val contentLength = body.contentLength()
                val startOffset = if (append) existingBytes else 0L
                val totalBytes = if (contentLength > 0L) startOffset + contentLength else -1L

                var downloaded = startOffset
                var lastProgressMs = 0L
                FileOutputStream(partFile, append).use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastProgressMs >= 100L || (totalBytes > 0L && downloaded >= totalBytes)) {
                                lastProgressMs = now
                                onProgress(downloaded, totalBytes)
                            }
                        }
                        out.flush()
                    }
                }
            }

            if (partFile.length() < minValidBytes) {
                error("下载文件不完整（${partFile.length()} 字节）")
            }

            if (!expectedSha256.isNullOrBlank()) {
                val actualHash = ModelStore.sha256Of(partFile)
                if (!actualHash.equals(expectedSha256, ignoreCase = true)) {
                    partFile.delete()
                    error("SHA256 校验失败，请重试下载")
                }
            }

            if (targetFile.exists()) targetFile.delete()
            if (!partFile.renameTo(targetFile)) {
                partFile.copyTo(targetFile, overwrite = true)
                partFile.delete()
            }
            targetFile
        }
    }
}
