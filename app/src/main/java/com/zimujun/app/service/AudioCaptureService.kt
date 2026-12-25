package com.zimujun.app.service

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import androidx.core.app.ServiceCompat
import com.zimujun.app.model.CaptureSource
import com.zimujun.app.model.LanguageMode
import com.zimujun.app.model.ServiceEvent
import com.zimujun.app.model.ServiceState
import com.zimujun.app.overlay.OverlayCallbacks
import com.zimujun.app.overlay.OverlayPrefs
import com.zimujun.app.overlay.SubtitleOverlay
import com.zimujun.app.pipeline.LlamaMtEngine
import com.zimujun.app.pipeline.ModelStore
import com.zimujun.app.pipeline.ServiceStateMachine
import com.zimujun.app.pipeline.SherpaAsrEngine
import com.zimujun.app.pipeline.SubtitlePipeline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android 15/16+ 合规的前台音频捕获与悬浮字幕服务。
 *
 * 内录强约束顺序：
 * 1. startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
 * 2. mediaProjectionManager.getMediaProjection(resultCode, data)
 * 3. 立即 registerCallback(callback, mainHandler)
 * 4. 构建 AudioPlaybackCaptureConfiguration（USAGE_MEDIA / USAGE_GAME / USAGE_UNKNOWN）
 * 5. 创建 AudioRecord（16kHz / 16-bit / Mono）
 */
class AudioCaptureService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stateMachine = ServiceStateMachine()
    private val isCleaningUp = AtomicBoolean(false)
    private val isCapturingLoop = AtomicBoolean(false)

    private lateinit var prefs: OverlayPrefs
    private lateinit var modelStore: ModelStore
    private lateinit var notifier: CaptureNotifier
    private lateinit var overlay: SubtitleOverlay

    private var mediaProjection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null
    private var pipeline: SubtitlePipeline? = null
    private var sessionJob: Job? = null
    private var subtitleCollectJob: Job? = null
    private var drmCollectJob: Job? = null

    private var activeSource: CaptureSource = CaptureSource.PLAYBACK_CAPTURE
    private var locked: Boolean = false
    private var paused: Boolean = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            super.onStop()
            // 锁屏/用户点击状态栏停止投射时无条件回收资源
            notifier.notifyProjectionStoppedBySystem()
            transitionAndPublish(ServiceEvent.ProjectionStopped, "录屏授权已结束，正在清理")
            cleanupAndStopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = OverlayPrefs(this)
        modelStore = ModelStore(File(filesDir, "models"))
        notifier = CaptureNotifier(this)
        overlay = SubtitleOverlay(
            context = this,
            prefs = prefs,
            callbacks = object : OverlayCallbacks {
                override fun onToggleLock(locked: Boolean) {
                    this@AudioCaptureService.locked = locked
                    refreshNotification(if (paused) "已暂停" else "正在运行")
                }

                override fun onSwitchSource(next: CaptureSource) {
                    switchAudioSource(next)
                }

                override fun onCycleLanguage(next: LanguageMode) {
                    prefs.languageMode = next
                    pipeline?.setLanguageMode(next)
                }

                override fun onStyleChanged(fontSp: Float, bgAlpha: Float) {
                    prefs.fontSizeSp = fontSp
                    prefs.backgroundAlpha = bgAlpha
                    overlay.applyStyle(fontSp, bgAlpha)
                }

                override fun onCloseRequested() {
                    transitionAndPublish(ServiceEvent.StopRequested, "正在停止...")
                    cleanupAndStopSelf()
                }
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_PLAYBACK -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData = extractResultIntent(intent)
                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    publishError("未获取到系统录屏授权")
                    stopSelf()
                    return START_NOT_STICKY
                }
                startSession(CaptureSource.PLAYBACK_CAPTURE, resultCode, resultData)
            }

            ACTION_START_MIC -> startSession(CaptureSource.MICROPHONE, Activity.RESULT_CANCELED, null)
            ACTION_SWITCH_MIC -> switchAudioSource(CaptureSource.MICROPHONE)
            ACTION_PAUSE -> {
                paused = true
                pipeline?.pause()
                transitionAndPublish(ServiceEvent.PauseRequested, "已暂停")
            }
            ACTION_RESUME -> {
                paused = false
                pipeline?.resume()
                transitionAndPublish(ServiceEvent.ResumeRequested, "正在实时翻译中")
            }
            ACTION_UNLOCK -> {
                locked = false
                overlay.setLocked(false)
                refreshNotification(if (paused) "已暂停" else "正在实时翻译中")
            }
            ACTION_APPLY_STYLE -> {
                overlay.applyStyle(prefs.fontSizeSp, prefs.backgroundAlpha)
                overlay.syncModeState(activeSource, prefs.languageMode)
                pipeline?.setLanguageMode(prefs.languageMode)
            }
            ACTION_STOP -> {
                transitionAndPublish(ServiceEvent.StopRequested, "正在停止...")
                cleanupAndStopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay.onConfigurationChanged()
    }

    override fun onDestroy() {
        cleanupAndStopSelf(callStopSelf = false)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startSession(
        source: CaptureSource,
        resultCode: Int,
        resultData: Intent?,
    ) {
        isCleaningUp.set(false)
        activeSource = source
        paused = false
        locked = false

        // 严格先拉起对应单一类型的 Foreground Service
        val fgsType = if (source == CaptureSource.PLAYBACK_CAPTURE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        val initialNotif = notifier.buildRunningNotification("正在检查并加载离线模型...", source, false, false)
        ServiceCompat.startForeground(this, CaptureNotifier.NOTIFICATION_ID, initialNotif, fgsType)

        stateMachine.transition(ServiceEvent.StartRequested)
        val missing = modelStore.missingOrInvalid()
        if (missing.isNotEmpty()) {
            stateMachine.transition(ServiceEvent.ModelsInvalid(missing.map { it.fileName }))
            publishError("缺少或损坏模型：${missing.joinToString { it.displayName }}")
            cleanupAndStopSelf()
            return
        }
        stateMachine.transition(ServiceEvent.ModelsValid)
        transitionAndPublish(ServiceEvent.PermissionGranted, "正在加载离线模型...")

        overlay.show()
        overlay.syncModeState(source, prefs.languageMode)
        overlay.setLoadingMessage("离线模型加载中...")

        // 内录模式下：获取 MediaProjection 后立刻注册 Callback
        if (source == CaptureSource.PLAYBACK_CAPTURE && resultData != null) {
            val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = runCatching { mpManager.getMediaProjection(resultCode, resultData) }.getOrNull()
            if (projection == null) {
                transitionAndPublish(ServiceEvent.ModelsLoadFailed("获取 MediaProjection 失败"), "无法启动内录")
                publishError("无法获取系统内录授权，请重试")
                cleanupAndStopSelf()
                return
            }
            projection.registerCallback(projectionCallback, mainHandler)
            mediaProjection = projection
        }

        // 后台异步加载 Sherpa-ONNX 与 HY-MT1.5-1.8B，避免阻塞主线程
        sessionJob?.cancel()
        sessionJob = serviceScope.launch(Dispatchers.IO) {
            val initResult = runCatching {
                val asr = SherpaAsrEngine(modelStore, prefs.languageMode)
                val mt = LlamaMtEngine(modelStore)
                asr to mt
            }
            initResult.onSuccess { (asr, mt) ->
                if (stateMachine.state != ServiceState.LOADING_MODELS) {
                    runCatching { asr.release() }
                    runCatching { mt.release() }
                    return@onSuccess
                }
                val newPipeline = SubtitlePipeline(
                    asr = asr,
                    mt = mt,
                    scope = serviceScope,
                )
                newPipeline.setLanguageMode(prefs.languageMode)
                pipeline = newPipeline
                newPipeline.start(activeSource)

                // 订阅字幕输出与 DRM 静音警告
                subtitleCollectJob?.cancel()
                drmCollectJob?.cancel()
                subtitleCollectJob = serviceScope.launch {
                    newPipeline.subtitleFlow.collect { display ->
                        overlay.updateSubtitle(display)
                    }
                }
                drmCollectJob = serviceScope.launch {
                    newPipeline.drmSilenceWarning.collect { warning ->
                        overlay.setDrmWarning(warning)
                    }
                }

                val record = createAudioRecord(activeSource)
                if (record == null) {
                    asr.release()
                    mt.release()
                    publishError("音频采集初始化失败，请检查权限或切换麦克风")
                    transitionAndPublish(ServiceEvent.ModelsLoadFailed("AudioRecord 初始化失败"), "启动失败")
                    cleanupAndStopSelf()
                    return@onSuccess
                }
                startCaptureLoop(record)
                transitionAndPublish(ServiceEvent.ModelsLoaded, "正在实时翻译中")
                overlay.setLoadingMessage("就绪，等待外语声音...")
            }.onFailure { err ->
                publishError("模型加载失败：${err.message ?: "未知错误"}")
                transitionAndPublish(ServiceEvent.ModelsLoadFailed(err.message ?: "加载失败"), "模型加载失败")
                cleanupAndStopSelf()
            }
        }
    }

    private fun switchAudioSource(target: CaptureSource) {
        if (target == activeSource) return
        if (target == CaptureSource.MICROPHONE) {
            stopCaptureLoopOnly()
            activeSource = CaptureSource.MICROPHONE
            prefs.captureSource = target
            pipeline?.switchSource(target)
            overlay.syncModeState(target, prefs.languageMode)
            overlay.setDrmWarning(false)

            // 切换到麦克风模式时更新前台通知与服务类型
            val notif = notifier.buildRunningNotification("已切至麦克风拾音", target, paused, locked)
            ServiceCompat.startForeground(
                this,
                CaptureNotifier.NOTIFICATION_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )

            val micRecord = createAudioRecord(CaptureSource.MICROPHONE)
            if (micRecord == null) {
                publishError("无法启动麦克风，请先授予麦克风权限")
                cleanupAndStopSelf()
                return
            }
            startCaptureLoop(micRecord)
            refreshNotification("已切至麦克风拾音")
        } else {
            // 切回内录需要重新发起一次 MediaProjection 单次授权
            publishError("切回系统内录请在主页重新点「开启悬浮字幕」授权")
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(source: CaptureSource): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(SAMPLE_RATE / 5 * 2)
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()

        return runCatching {
            val record = if (source == CaptureSource.PLAYBACK_CAPTURE) {
                val projection = mediaProjection ?: return null
                val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                AudioRecord.Builder()
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(minBuf * 2)
                    .setAudioPlaybackCaptureConfig(config)
                    .build()
            } else {
                AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(minBuf * 2)
                    .build()
            }
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                null
            } else {
                record
            }
        }.getOrNull()
    }

    private fun startCaptureLoop(record: AudioRecord) {
        audioRecord = record
        isCapturingLoop.set(true)
        record.startRecording()

        captureThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val buffer = ShortArray(FRAME_SAMPLES)
            while (isCapturingLoop.get()) {
                val read = record.read(buffer, 0, buffer.size)
                if (read > 0) {
                    pipeline?.submitPcm16(buffer, read)
                }
            }
        }, "ZimuJun-AudioCapture").apply { start() }
    }

    private fun stopCaptureLoopOnly() {
        isCapturingLoop.set(false)
        captureThread?.let { t ->
            runCatching { t.join(500L) }
        }
        captureThread = null
        audioRecord?.let { r ->
            runCatching { r.stop() }
            runCatching { r.release() }
        }
        audioRecord = null
    }

    private fun cleanupAndStopSelf(callStopSelf: Boolean = true) {
        if (!isCleaningUp.compareAndSet(false, true)) return
        sessionJob?.cancel()
        sessionJob = null
        subtitleCollectJob?.cancel()
        subtitleCollectJob = null
        drmCollectJob?.cancel()
        drmCollectJob = null
        stopCaptureLoopOnly()
        pipeline?.stop()
        pipeline = null
        mediaProjection?.let { mp ->
            runCatching { mp.unregisterCallback(projectionCallback) }
            runCatching { mp.stop() }
        }
        mediaProjection = null
        overlay.hide()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stateMachine.transition(ServiceEvent.CleanupComplete)
        _state.value = stateMachine.state
        if (callStopSelf) {
            stopSelf()
        }
    }

    private fun transitionAndPublish(event: ServiceEvent, notifText: String) {
        val next = stateMachine.transition(event)
        _state.value = next
        if (next == ServiceState.RUNNING_CAPTURE || next == ServiceState.PAUSED) {
            refreshNotification(notifText)
        }
    }

    private fun refreshNotification(statusText: String) {
        val notif = notifier.buildRunningNotification(statusText, activeSource, paused, locked)
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            nm.notify(CaptureNotifier.NOTIFICATION_ID, notif)
        }
    }

    private fun publishError(msg: String) {
        _lastMessage.value = msg
    }

    @Suppress("DEPRECATION")
    private fun extractResultIntent(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val FRAME_SAMPLES = 1_600 // 100ms 帧

        const val ACTION_START_PLAYBACK = "com.zimujun.app.action.START_PLAYBACK"
        const val ACTION_START_MIC = "com.zimujun.app.action.START_MIC"
        const val ACTION_SWITCH_MIC = "com.zimujun.app.action.SWITCH_MIC"
        const val ACTION_PAUSE = "com.zimujun.app.action.PAUSE"
        const val ACTION_RESUME = "com.zimujun.app.action.RESUME"
        const val ACTION_UNLOCK = "com.zimujun.app.action.UNLOCK"
        const val ACTION_APPLY_STYLE = "com.zimujun.app.action.APPLY_STYLE"
        const val ACTION_STOP = "com.zimujun.app.action.STOP"

        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        private val _state = MutableStateFlow(ServiceState.IDLE)
        val state: StateFlow<ServiceState> = _state.asStateFlow()

        private val _lastMessage = MutableStateFlow<String?>(null)
        val lastMessage: StateFlow<String?> = _lastMessage.asStateFlow()

        fun clearLastMessage() {
            _lastMessage.value = null
        }
    }
}
