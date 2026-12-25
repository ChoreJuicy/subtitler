package com.zimujun.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zimujun.app.model.CaptureSource
import com.zimujun.app.model.LanguageMode
import com.zimujun.app.model.ServiceState
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    modelsReady: Boolean,
    totalModelBytes: Long,
    hasOverlay: Boolean,
    hasNotification: Boolean,
    ignoringBattery: Boolean,
    languageMode: LanguageMode,
    captureSource: CaptureSource,
    fontSizeSp: Float,
    bgAlpha: Float,
    serviceState: ServiceState,
    statusMessage: String?,
    onOpenModels: () -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestNotification: () -> Unit,
    onOpenBatteryGuide: () -> Unit,
    onLanguageChange: (LanguageMode) -> Unit,
    onSourceChange: (CaptureSource) -> Unit,
    onStyleChange: (Float, Float) -> Unit,
    onPrimaryAction: () -> Unit,
    onDismissMessage: () -> Unit,
) {
    val isRunning = serviceState == ServiceState.RUNNING_CAPTURE ||
        serviceState == ServiceState.PAUSED ||
        serviceState == ServiceState.LOADING_MODELS

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "字幕君 · 纯离线字幕",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                actions = {
                    TextButton(onClick = onOpenModels) {
                        Text("模型")
                    }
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
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (!statusMessage.isNullOrBlank()) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = statusMessage,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onDismissMessage) {
                            Text("知道了")
                        }
                    }
                }
            }

            // 1. 模型状态卡片
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenModels),
                colors = CardDefaults.cardColors(
                    containerColor = if (modelsReady) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        Color(0xFFFFF7ED)
                    },
                ),
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (modelsReady) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                        contentDescription = null,
                        tint = if (modelsReady) Color(0xFF16A34A) else Color(0xFFEA580C),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (modelsReady) {
                                "模型已就绪 (${formatBytes(totalModelBytes)})"
                            } else {
                                "离线模型尚未准备完成"
                            },
                            fontWeight = FontWeight.Medium,
                            color = if (modelsReady) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                Color(0xFF9A3412)
                            },
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "语音：SenseVoice-Small (int8)\n翻译：HY-MT1.5-1.8B (Q4_K_M)",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (modelsReady) {
                                MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                            } else {
                                Color(0xFF9A3412).copy(alpha = 0.85f)
                            },
                        )
                    }
                    Icon(
                        imageVector = Icons.Filled.ChevronRight,
                        contentDescription = "进入模型管理",
                    )
                }
            }

            // 2. 权限状态行
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("权限状态", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PermissionBadge("悬浮窗", hasOverlay, onRequestOverlay)
                    PermissionBadge("通知", hasNotification, onRequestNotification)
                    PermissionBadge("保活引导", ignoringBattery, onOpenBatteryGuide)
                }
                if (!ignoringBattery) {
                    Text(
                        text = PermissionGuide.REALME_KEEP_ALIVE_TIP,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // 3. 识别语言
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("识别语言", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LanguageMode.entries.forEach { mode ->
                        FilterChip(
                            selected = languageMode == mode,
                            onClick = { onLanguageChange(mode) },
                            label = {
                                Text(
                                    when (mode) {
                                        LanguageMode.AUTO -> "自动识别"
                                        LanguageMode.ENGLISH -> "英语"
                                        LanguageMode.JAPANESE -> "日语"
                                    },
                                )
                            },
                        )
                    }
                }
            }

            // 4. 声音来源
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("声音来源", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = captureSource == CaptureSource.PLAYBACK_CAPTURE,
                        onClick = { onSourceChange(CaptureSource.PLAYBACK_CAPTURE) },
                        label = { Text("系统内录") },
                    )
                    FilterChip(
                        selected = captureSource == CaptureSource.MICROPHONE,
                        onClick = { onSourceChange(CaptureSource.MICROPHONE) },
                        label = { Text("麦克风拾音") },
                    )
                }
            }

            // 5. 字幕样式与实时预览
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("字幕样式", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("字体大小", style = MaterialTheme.typography.bodyMedium)
                    Text("${fontSizeSp.toInt()} sp", style = MaterialTheme.typography.bodyMedium)
                }
                Slider(
                    value = fontSizeSp,
                    onValueChange = { onStyleChange(it, bgAlpha) },
                    valueRange = 14f..28f,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("背景透明", style = MaterialTheme.typography.bodyMedium)
                    Text("${(bgAlpha * 100).toInt()} %", style = MaterialTheme.typography.bodyMedium)
                }
                Slider(
                    value = bgAlpha,
                    onValueChange = { onStyleChange(fontSizeSp, it) },
                    valueRange = 0.2f..0.95f,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            color = Color.Black.copy(alpha = bgAlpha),
                            shape = RoundedCornerShape(12.dp),
                        )
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "这是一段示例纯中文字幕\n最多显示两行，不挡画面",
                        color = Color.White,
                        fontSize = fontSizeSp.sp,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                    )
                }
            }

            Spacer(Modifier.height(4.dp))

            // 6. 主操作大按钮
            Button(
                onClick = if (modelsReady || isRunning) onPrimaryAction else onOpenModels,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
                colors = if (isRunning) {
                    ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                } else {
                    ButtonDefaults.buttonColors()
                },
            ) {
                Text(
                    text = when {
                        isRunning -> "停止悬浮字幕"
                        !modelsReady -> "请先准备离线模型"
                        else -> "开启悬浮字幕"
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
            }

            if (isRunning) {
                Text(
                    text = "当前状态：${
                        when (serviceState) {
                            ServiceState.LOADING_MODELS -> "正在加载模型..."
                            ServiceState.PAUSED -> "已暂停"
                            else -> "正在运行（切到视频 App 即可观看）"
                        }
                    }",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
            }
        }
    }
}

@Composable
private fun PermissionBadge(
    label: String,
    granted: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = granted,
        onClick = onClick,
        label = { Text(if (granted) "✓ $label" else "! $label") },
    )
}

internal fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    return if (gb >= 1.0) {
        String.format(Locale.US, "%.2f GB", gb)
    } else {
        val mb = bytes / (1024.0 * 1024.0)
        String.format(Locale.US, "%.1f MB", mb)
    }
}
