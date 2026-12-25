package com.zimujun.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.core.content.ContextCompat
import com.zimujun.app.model.CaptureSource
import com.zimujun.app.model.LanguageMode
import com.zimujun.app.model.ServiceState
import com.zimujun.app.overlay.OverlayPrefs
import com.zimujun.app.pipeline.ModelCatalog
import com.zimujun.app.pipeline.ModelDownloader
import com.zimujun.app.pipeline.ModelId
import com.zimujun.app.pipeline.ModelStatus
import com.zimujun.app.pipeline.ModelStore
import com.zimujun.app.service.AudioCaptureService
import com.zimujun.app.ui.DownloadProgress
import com.zimujun.app.ui.HomeScreen
import com.zimujun.app.ui.ModelsScreen
import com.zimujun.app.ui.PermissionGuide
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    private lateinit var prefs: OverlayPrefs
    private lateinit var modelStore: ModelStore
    private val modelDownloader = ModelDownloader()

    private var pendingImportModelId: ModelId? = null
    private var pendingMicAutoStart: Boolean = false
    private var pendingTileAutoStart: Boolean = false
    private var refreshTick by mutableStateOf(0)
    private var modelFeedback by mutableStateOf<String?>(null)
    private val downloadJobs = mutableMapOf<ModelId, Job>()

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = Intent(this, AudioCaptureService::class.java).apply {
                action = AudioCaptureService.ACTION_START_PLAYBACK
                putExtra(AudioCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(AudioCaptureService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, intent)
        }
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted && pendingMicAutoStart) {
            startMicrophoneService()
        }
        pendingMicAutoStart = false
        refreshTick++
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        refreshTick++
    }

    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        val id = pendingImportModelId
        pendingImportModelId = null
        if (uri != null && id != null) {
            importModelFromUri(id, uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = OverlayPrefs(this)
        modelStore = ModelStore(File(filesDir, "models"))

        pendingTileAutoStart = intent?.getBooleanExtra(EXTRA_AUTO_START, false) == true

        setContent {
            val colors = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            MaterialTheme(colorScheme = colors) {
                val scope = rememberCoroutineScope()
                val serviceState by AudioCaptureService.state.collectAsState()
                val lastMessage by AudioCaptureService.lastMessage.collectAsState()

                var showModelsPage by remember { mutableStateOf(false) }
                var languageMode by remember { mutableStateOf(prefs.languageMode) }
                var captureSource by remember { mutableStateOf(prefs.captureSource) }
                var fontSizeSp by remember { mutableFloatStateOf(prefs.fontSizeSp) }
                var bgAlpha by remember { mutableFloatStateOf(prefs.backgroundAlpha) }

                val statuses: List<ModelStatus> = remember(refreshTick) { modelStore.allStatuses() }
                val totalModelBytes = remember(refreshTick) { modelStore.totalBytesUsed() }
                val modelsReady = remember(refreshTick) { modelStore.allReady() }
                val activeDownloads = remember { mutableStateMapOf<ModelId, DownloadProgress>() }

                val hasOverlay = remember(refreshTick) { PermissionGuide.hasOverlayPermission(this) }
                val hasNotification = remember(refreshTick) { PermissionGuide.hasNotificationPermission(this) }
                val ignoringBattery = remember(refreshTick) { PermissionGuide.isIgnoringBatteryOptimizations(this) }

                LaunchedEffect(pendingTileAutoStart, refreshTick) {
                    if (pendingTileAutoStart && modelsReady && hasOverlay && serviceState == ServiceState.IDLE) {
                        pendingTileAutoStart = false
                        triggerStart(captureSource)
                    }
                }

                if (showModelsPage) {
                    ModelsScreen(
                        statuses = statuses,
                        totalBytesUsed = totalModelBytes,
                        activeDownloads = activeDownloads,
                        feedbackMessage = modelFeedback,
                        onBack = { showModelsPage = false },
                        onDownloadModel = { id ->
                            val spec = ModelCatalog.byId(id)
                            val target = modelStore.resolveFile(id)
                            modelFeedback = null
                            activeDownloads[id] = DownloadProgress(0L, spec.approxBytes)
                            downloadJobs[id]?.cancel()
                            downloadJobs[id] = scope.launch {
                                val res = modelDownloader.downloadWithResume(
                                    url = spec.mirrorUrl,
                                    targetFile = target,
                                    minValidBytes = spec.minValidBytes,
                                    expectedSha256 = spec.sha256,
                                    onProgress = { dl, total ->
                                        lifecycleScope.launch(Dispatchers.Main) {
                                            if (downloadJobs.containsKey(id)) {
                                                activeDownloads[id] = DownloadProgress(dl, total)
                                            }
                                        }
                                    },
                                )
                                activeDownloads.remove(id)
                                downloadJobs.remove(id)
                                modelFeedback = res.fold(
                                    onSuccess = { "✓ ${spec.displayName} 下载并校验完成" },
                                    onFailure = { "下载失败：${it.message ?: "网络异常，可改为从本地导入"}" },
                                )
                                refreshTick++
                            }
                        },
                        onCancelDownload = { id ->
                            downloadJobs[id]?.cancel()
                            downloadJobs.remove(id)
                            activeDownloads.remove(id)
                            modelFeedback = "已取消下载（已保留断点缓存）"
                        },
                        onImportModel = { id ->
                            pendingImportModelId = id
                            openDocumentLauncher.launch(arrayOf("*/*"))
                        },
                        onClearAll = {
                            modelStore.clearAll()
                            modelFeedback = "已清理全部离线模型"
                            refreshTick++
                        },
                    )
                } else {
                    HomeScreen(
                        modelsReady = modelsReady,
                        totalModelBytes = totalModelBytes,
                        hasOverlay = hasOverlay,
                        hasNotification = hasNotification,
                        ignoringBattery = ignoringBattery,
                        languageMode = languageMode,
                        captureSource = captureSource,
                        fontSizeSp = fontSizeSp,
                        bgAlpha = bgAlpha,
                        serviceState = serviceState,
                        statusMessage = lastMessage,
                        onOpenModels = {
                            modelFeedback = null
                            showModelsPage = true
                        },
                        onRequestOverlay = { PermissionGuide.openOverlaySettings(this) },
                        onRequestNotification = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        onOpenBatteryGuide = { PermissionGuide.openBatteryOptimizationSettings(this) },
                        onLanguageChange = { mode ->
                            languageMode = mode
                            prefs.languageMode = mode
                            notifyServiceApplyStyle()
                        },
                        onSourceChange = { source ->
                            captureSource = source
                            prefs.captureSource = source
                        },
                        onStyleChange = { font, alpha ->
                            fontSizeSp = font
                            bgAlpha = alpha
                            prefs.fontSizeSp = font
                            prefs.backgroundAlpha = alpha
                            notifyServiceApplyStyle()
                        },
                        onPrimaryAction = {
                            val running = serviceState == ServiceState.RUNNING_CAPTURE ||
                                serviceState == ServiceState.PAUSED ||
                                serviceState == ServiceState.LOADING_MODELS
                            if (running) {
                                startService(
                                    Intent(this, AudioCaptureService::class.java)
                                        .setAction(AudioCaptureService.ACTION_STOP),
                                )
                            } else {
                                triggerStart(captureSource)
                            }
                        },
                        onDismissMessage = { AudioCaptureService.clearLastMessage() },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_AUTO_START, false) &&
            modelStore.allReady() &&
            PermissionGuide.hasOverlayPermission(this) &&
            AudioCaptureService.state.value == ServiceState.IDLE
        ) {
            triggerStart(prefs.captureSource)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshTick++
    }

    override fun onDestroy() {
        downloadJobs.values.forEach { it.cancel() }
        downloadJobs.clear()
        super.onDestroy()
    }

    private fun triggerStart(source: CaptureSource) {
        if (!PermissionGuide.hasOverlayPermission(this)) {
            PermissionGuide.openOverlaySettings(this)
            return
        }
        if (source == CaptureSource.PLAYBACK_CAPTURE) {
            val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projectionLauncher.launch(mpManager.createScreenCaptureIntent())
        } else {
            if (PermissionGuide.hasMicrophonePermission(this)) {
                startMicrophoneService()
            } else {
                pendingMicAutoStart = true
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    private fun startMicrophoneService() {
        val intent = Intent(this, AudioCaptureService::class.java)
            .setAction(AudioCaptureService.ACTION_START_MIC)
        ContextCompat.startForegroundService(this, intent)
    }

    private fun notifyServiceApplyStyle() {
        if (AudioCaptureService.state.value == ServiceState.RUNNING_CAPTURE ||
            AudioCaptureService.state.value == ServiceState.PAUSED
        ) {
            startService(
                Intent(this, AudioCaptureService::class.java)
                    .setAction(AudioCaptureService.ACTION_APPLY_STYLE),
            )
        }
    }

    private fun importModelFromUri(id: ModelId, uri: Uri) {
        val spec = ModelCatalog.byId(id)
        val displayName = queryFileName(uri)
        modelFeedback = "正在导入 ${displayName ?: spec.fileName}..."
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val input = contentResolver.openInputStream(uri)
                    ?: return@withContext Result.failure<File>(IllegalStateException("无法读取所选文件"))
                modelStore.importFromStream(
                    id = id,
                    input = input,
                    overrideFileName = if (spec.allowCustomFileName) displayName else null,
                )
            }
            modelFeedback = result.fold(
                onSuccess = { "✓ 导入成功：${it.name}" },
                onFailure = { "导入失败：${it.message ?: "文件校验未通过"}" },
            )
            refreshTick++
        }
    }

    private fun queryFileName(uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }

    companion object {
        const val EXTRA_AUTO_START = "extra_auto_start"
    }
}
