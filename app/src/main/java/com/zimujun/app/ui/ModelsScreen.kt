package com.zimujun.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.zimujun.app.pipeline.ModelId
import com.zimujun.app.pipeline.ModelStatus

data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsScreen(
    statuses: List<ModelStatus>,
    totalBytesUsed: Long,
    activeDownloads: Map<ModelId, DownloadProgress>,
    feedbackMessage: String?,
    onBack: () -> Unit,
    onDownloadModel: (ModelId) -> Unit,
    onCancelDownload: (ModelId) -> Unit,
    onImportModel: (ModelId) -> Unit,
    onClearAll: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("模型管理") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    Text(
                        text = "已用 ${formatBytes(totalBytesUsed)}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(end = 16.dp),
                    )
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!feedbackMessage.isNullOrBlank()) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = feedbackMessage,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            statuses.forEachIndexed { index, status ->
                val spec = status.spec
                val progress = activeDownloads[spec.id]
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "${index + 1}. ${spec.displayName}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = "${spec.fileName}（约 ${formatBytes(spec.approxBytes)}）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val stateText = when {
                            progress != null && progress.totalBytes > 0L -> {
                                val pct = (progress.downloadedBytes * 100 / progress.totalBytes).coerceIn(0, 100)
                                "下载中 $pct%（${formatBytes(progress.downloadedBytes)} / ${formatBytes(progress.totalBytes)}）"
                            }
                            progress != null -> "下载中（${formatBytes(progress.downloadedBytes)}）"
                            status.isValid && status.customPath != null -> "✓ 已导入自定义模型（${formatBytes(status.sizeBytes)}）"
                            status.isValid -> "✓ 已就绪（${formatBytes(status.sizeBytes)}）"
                            status.exists -> "⚠ 文件异常或未完整（${formatBytes(status.sizeBytes)}）"
                            else -> "未安装"
                        }
                        Text(
                            text = "状态：$stateText",
                            style = MaterialTheme.typography.bodySmall,
                        )

                        if (progress != null) {
                            if (progress.totalBytes > 0L) {
                                LinearProgressIndicator(
                                    progress = { (progress.downloadedBytes.toFloat() / progress.totalBytes.toFloat()).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                            TextButton(onClick = { onCancelDownload(spec.id) }) {
                                Text("取消下载")
                            }
                        } else {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Button(onClick = { onDownloadModel(spec.id) }) {
                                    Text(if (status.isValid) "重新下载" else "镜像下载")
                                }
                                OutlinedButton(onClick = { onImportModel(spec.id) }) {
                                    Text(
                                        if (spec.allowCustomFileName) "导入自定义 GGUF" else "从本地导入",
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
            HorizontalDivider()
            Text(
                text = "提示：所有离线模型仅存放在应用私有目录中，运行时完全断网可用。若镜像下载缓慢，可先在浏览器/电脑下载后点击「从本地导入」。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = onClearAll,
                enabled = totalBytesUsed > 0L && activeDownloads.isEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("一键清理全部模型")
            }
        }
    }
}
