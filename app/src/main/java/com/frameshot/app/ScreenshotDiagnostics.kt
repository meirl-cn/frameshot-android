package com.frameshot.app

import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal const val ACTION_OPEN_PENDING_SCREENSHOT =
    "com.frameshot.app.action.OPEN_PENDING_SCREENSHOT"
internal const val ACTION_SCREENSHOT_WATCHDOG =
    "com.frameshot.app.action.SCREENSHOT_WATCHDOG"

internal data class ScreenshotDiagnosticRecord(
    val timestampMillis: Long,
    val candidateId: Long,
    val fileName: String,
    val relativePath: String,
    val accepted: Boolean,
    val reason: String,
)

internal data class ScreenshotDiagnosticsSnapshot(
    val entries: List<ScreenshotDiagnosticRecord>,
    val lastScanAtMillis: Long,
    val lastCandidateCount: Int,
    val lastAcceptedCount: Int,
    val lastRejectedCount: Int,
) {
    fun headline(): String {
        if (lastScanAtMillis <= 0L) return "尚未完成截图扫描"
        return "最近扫描 ${formatDiagnosticTime(lastScanAtMillis)} · " +
            "候选 $lastCandidateCount · 接受 $lastAcceptedCount · 拒绝 $lastRejectedCount"
    }

    fun detailText(limit: Int = 4): String {
        if (entries.isEmpty()) return "暂无候选识别记录"
        return entries.take(limit).joinToString("\n") { entry ->
            val outcome = if (entry.accepted) "接受" else "拒绝"
            val name = entry.fileName.ifBlank { "未命名图片" }
            "${formatDiagnosticTime(entry.timestampMillis)} · $outcome · $name · ${entry.reason}"
        }
    }
}

internal object ScreenshotDiagnostics {
    private const val KeyEntries = "diagnostics.entries"
    private const val KeyLastScanAt = "diagnostics.lastScanAt"
    private const val KeyCandidateCount = "diagnostics.candidateCount"
    private const val KeyAcceptedCount = "diagnostics.acceptedCount"
    private const val KeyRejectedCount = "diagnostics.rejectedCount"
    private const val MaxEntries = 32

    private val _revision = MutableStateFlow(0L)
    val revision = _revision.asStateFlow()

    @Synchronized
    fun recordScan(context: Context, records: List<ScreenshotDiagnosticRecord>) {
        val preferences = AutoScreenshotMonitor.preferences(context)
        val entries = readEntries(preferences).toMutableList()
        records.forEach { record ->
            entries.removeAll { existing ->
                existing.candidateId == record.candidateId &&
                    existing.fileName == record.fileName &&
                    existing.accepted == record.accepted &&
                    existing.reason == record.reason
            }
            entries.add(0, record)
        }
        while (entries.size > MaxEntries) entries.removeAt(entries.lastIndex)

        val updated = preferences.edit()
            .putString(KeyEntries, entriesToJson(entries))
            .putLong(KeyLastScanAt, System.currentTimeMillis())
            .putInt(KeyCandidateCount, records.size)
            .putInt(KeyAcceptedCount, records.count { it.accepted })
            .putInt(KeyRejectedCount, records.count { !it.accepted })
        updated.apply()
        _revision.value += 1L
    }

    fun snapshot(context: Context): ScreenshotDiagnosticsSnapshot {
        val preferences = AutoScreenshotMonitor.preferences(context)
        return ScreenshotDiagnosticsSnapshot(
            entries = readEntries(preferences),
            lastScanAtMillis = preferences.getLong(KeyLastScanAt, 0L),
            lastCandidateCount = preferences.getInt(KeyCandidateCount, 0),
            lastAcceptedCount = preferences.getInt(KeyAcceptedCount, 0),
            lastRejectedCount = preferences.getInt(KeyRejectedCount, 0),
        )
    }

    fun readableSnapshot(context: Context): String {
        val snapshot = snapshot(context)
        return buildString {
            append(snapshot.headline())
            if (snapshot.entries.isNotEmpty()) {
                append('\n')
                append(snapshot.detailText())
            }
        }
    }

    @Synchronized
    fun clear(context: Context) {
        AutoScreenshotMonitor.preferences(context).edit()
            .remove(KeyEntries)
            .remove(KeyLastScanAt)
            .remove(KeyCandidateCount)
            .remove(KeyAcceptedCount)
            .remove(KeyRejectedCount)
            .apply()
        _revision.value += 1L
    }

    fun requestRescan(context: Context): Boolean {
        val appContext = context.applicationContext ?: context
        if (!AutoScreenshotMonitor.isEnabled(appContext) ||
            !AutoScreenshotMonitor.hasReadPermission(appContext)
        ) {
            return false
        }
        AutoScreenshotMonitor.refresh(appContext)
        AutoScreenshotService.requestRescan()
        return true
    }

    private fun readEntries(preferences: android.content.SharedPreferences): List<ScreenshotDiagnosticRecord> {
        val raw = preferences.getString(KeyEntries, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    add(
                        ScreenshotDiagnosticRecord(
                            timestampMillis = item.optLong("time", 0L),
                            candidateId = item.optLong("id", 0L),
                            fileName = item.optString("name"),
                            relativePath = item.optString("path"),
                            accepted = item.optBoolean("accepted", false),
                            reason = item.optString("reason"),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun entriesToJson(entries: List<ScreenshotDiagnosticRecord>): String {
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(
                JSONObject()
                    .put("time", entry.timestampMillis)
                    .put("id", entry.candidateId)
                    .put("name", entry.fileName)
                    .put("path", entry.relativePath)
                    .put("accepted", entry.accepted)
                    .put("reason", entry.reason),
            )
        }
        return array.toString()
    }
}

internal data class PendingScreenshotPreview(
    val source: Uri,
    val sourceKey: String,
    val capturedAtMillis: Long,
    val queuedAtMillis: Long,
    val width: Int,
    val height: Int,
    val displayName: String,
    val edit: EditorState,
) {
    fun toAutomaticScreenshot(): AutomaticScreenshot = AutomaticScreenshot(
        source = source,
        edit = edit,
        artwork = null,
        sourceKey = sourceKey,
        mode = AutoScreenshotMode.PREVIEW_FIRST,
    )
}

internal object PendingScreenshotPreviews {
    internal const val PreferencesKey = "pendingPreviewDrafts"
    private const val MaxQueuedDrafts = 12

    @Synchronized
    fun enqueue(context: Context, draft: PendingScreenshotPreview): Boolean {
        val current = read(context)
        if (current.any { it.sourceKey == draft.sourceKey }) return false
        if (current.size >= MaxQueuedDrafts) return false
        val updated = (current + draft).sortedBy { it.queuedAtMillis }
        write(context, updated)
        return true
    }

    @Synchronized
    fun peekOldest(context: Context): PendingScreenshotPreview? =
        read(context).minByOrNull { it.queuedAtMillis }

    @Synchronized
    fun peekOldestExcluding(context: Context, excludedKeys: Set<String>): PendingScreenshotPreview? =
        read(context)
            .filterNot { it.sourceKey in excludedKeys }
            .minByOrNull { it.queuedAtMillis }

    @Synchronized
    fun contains(context: Context, sourceKey: String): Boolean =
        read(context).any { it.sourceKey == sourceKey }

    @Synchronized
    fun count(context: Context): Int = read(context).size

    @Synchronized
    fun remove(context: Context, sourceKey: String): Boolean {
        val current = read(context)
        val updated = current.filterNot { it.sourceKey == sourceKey }
        if (updated.size == current.size) return false
        write(context, updated)
        return true
    }

    @Synchronized
    fun markResolved(
        context: Context,
        sourceKey: String,
        completedKeys: Set<String>,
    ): Boolean {
        val preferences = AutoScreenshotMonitor.preferences(context)
        val remaining = read(context).filterNot { it.sourceKey == sourceKey }
        return preferences.edit()
            .putStringSet("completed", completedKeys)
            .putString(PreferencesKey, draftsToJson(remaining))
            .commit()
    }

    private fun read(context: Context): List<PendingScreenshotPreview> {
        val raw = AutoScreenshotMonitor.preferences(context).getString(PreferencesKey, null)
            ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val source = item.optString("source").takeIf(String::isNotBlank)?.let { Uri.parse(it) }
                        ?: continue
                    val sourceKey = item.optString("sourceKey").takeIf(String::isNotBlank) ?: continue
                    val edit = item.optJSONObject("edit")?.toEditorState() ?: EditorState()
                    add(
                        PendingScreenshotPreview(
                            source = source,
                            sourceKey = sourceKey,
                            capturedAtMillis = item.optLong("capturedAt", 0L),
                            queuedAtMillis = item.optLong("queuedAt", 0L),
                            width = item.optInt("width", 0),
                            height = item.optInt("height", 0),
                            displayName = item.optString("displayName"),
                            edit = edit,
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun write(context: Context, drafts: List<PendingScreenshotPreview>) {
        AutoScreenshotMonitor.preferences(context).edit()
            .putString(PreferencesKey, draftsToJson(drafts))
            .apply()
    }

    private fun draftsToJson(drafts: List<PendingScreenshotPreview>): String {
        val array = JSONArray()
        drafts.forEach { draft ->
            array.put(
                JSONObject()
                    .put("source", draft.source.toString())
                    .put("sourceKey", draft.sourceKey)
                    .put("capturedAt", draft.capturedAtMillis)
                    .put("queuedAt", draft.queuedAtMillis)
                    .put("width", draft.width)
                    .put("height", draft.height)
                    .put("displayName", draft.displayName)
                    .put("edit", draft.edit.toJson()),
            )
        }
        return array.toString()
    }
}

internal data class ScreenshotHealthSnapshot(
    val enabled: Boolean,
    val hasReadPermission: Boolean,
    val serviceRunning: Boolean,
    val serviceStarting: Boolean,
    val lastStartedAtMillis: Long,
    val lastHeartbeatAtMillis: Long,
    val lastProcessedAtMillis: Long,
    val lastRecoveryAtMillis: Long,
    val lastRecoveryReason: String?,
    val lastRecoverySucceeded: Boolean,
    val lastStopAtMillis: Long,
    val lastStopReason: String?,
    val watchdogNextAtMillis: Long,
    val pendingPreviewCount: Int,
) {
    fun statusText(nowMillis: Long = System.currentTimeMillis()): String {
        if (!enabled) return "自动监听未启用"
        if (!hasReadPermission) return "照片读取权限已收回"
        if (serviceRunning) {
            val heartbeat = lastHeartbeatAtMillis
            if (heartbeat <= 0L) return "监听已启动，正在建立心跳"
            val age = ((nowMillis - heartbeat).coerceAtLeast(0L) / 1_000L)
            if (age > HeartbeatStaleSeconds) {
                return "监听心跳已延迟 ${formatDuration(age)}，可能正受系统后台限制"
            }
            val processed = if (lastProcessedAtMillis > 0L) {
                "最近处理 ${formatDiagnosticTime(lastProcessedAtMillis)}"
            } else {
                "尚未处理新截图"
            }
            return "监听正常 · 心跳 ${formatDuration(age)}前 · $processed"
        }
        if (serviceStarting) return "正在恢复监听服务"
        return "监听服务当前未运行，将尝试自动恢复"
    }

    companion object {
        private const val HeartbeatStaleSeconds = 90L
    }
}

internal object ScreenshotHealth {
    private const val KeyStartedAt = "health.startedAt"
    private const val KeyHeartbeatAt = "health.heartbeatAt"
    private const val KeyProcessedAt = "health.processedAt"
    private const val KeyRecoveryAt = "health.recoveryAt"
    private const val KeyRecoveryReason = "health.recoveryReason"
    private const val KeyRecoverySucceeded = "health.recoverySucceeded"
    private const val KeyStoppedAt = "health.stoppedAt"
    private const val KeyStopReason = "health.stopReason"
    private const val KeyWatchdogNextAt = "health.watchdogNextAt"
    private const val WatchdogIntervalMillis = 30L * 60L * 1_000L
    private const val WatchdogRequestCode = 4210

    private val _revision = MutableStateFlow(0L)
    val revision = _revision.asStateFlow()

    fun markServiceStarted(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        AutoScreenshotMonitor.preferences(context).edit()
            .putLong(KeyStartedAt, nowMillis)
            .putLong(KeyHeartbeatAt, nowMillis)
            .putLong(KeyStoppedAt, 0L)
            .remove(KeyStopReason)
            .apply()
        _revision.value += 1L
    }

    fun heartbeat(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        AutoScreenshotMonitor.preferences(context).edit()
            .putLong(KeyHeartbeatAt, nowMillis)
            .apply()
        _revision.value += 1L
    }

    fun markProcessed(context: Context, nowMillis: Long = System.currentTimeMillis()) {
        AutoScreenshotMonitor.preferences(context).edit()
            .putLong(KeyProcessedAt, nowMillis)
            .putLong(KeyHeartbeatAt, nowMillis)
            .apply()
        _revision.value += 1L
    }

    fun recordStopped(context: Context, reason: String, nowMillis: Long = System.currentTimeMillis()) {
        AutoScreenshotMonitor.preferences(context).edit()
            .putLong(KeyStoppedAt, nowMillis)
            .putString(KeyStopReason, reason)
            .apply()
        _revision.value += 1L
    }

    fun recordRecovery(
        context: Context,
        reason: String,
        succeeded: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        AutoScreenshotMonitor.preferences(context).edit()
            .putLong(KeyRecoveryAt, nowMillis)
            .putString(KeyRecoveryReason, reason)
            .putBoolean(KeyRecoverySucceeded, succeeded)
            .apply()
        _revision.value += 1L
    }

    fun scheduleWatchdog(context: Context) {
        val appContext = context.applicationContext ?: context
        if (!AutoScreenshotMonitor.isEnabled(appContext) ||
            !AutoScreenshotMonitor.hasReadPermission(appContext)
        ) {
            return
        }
        val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return
        val triggerAt = SystemClock.elapsedRealtime() + WatchdogIntervalMillis
        runCatching {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                triggerAt,
                watchdogIntent(appContext),
            )
        }.onSuccess {
            AutoScreenshotMonitor.preferences(appContext).edit()
                .putLong(KeyWatchdogNextAt, System.currentTimeMillis() + WatchdogIntervalMillis)
                .apply()
            _revision.value += 1L
        }
    }

    fun cancelWatchdog(context: Context) {
        val appContext = context.applicationContext ?: context
        val alarmManager = appContext.getSystemService(AlarmManager::class.java)
        alarmManager?.cancel(watchdogIntent(appContext))
        AutoScreenshotMonitor.preferences(appContext).edit()
            .putLong(KeyWatchdogNextAt, 0L)
            .apply()
        _revision.value += 1L
    }

    fun snapshot(context: Context): ScreenshotHealthSnapshot {
        val preferences = AutoScreenshotMonitor.preferences(context)
        return ScreenshotHealthSnapshot(
            enabled = preferences.getBoolean("enabled", false),
            hasReadPermission = AutoScreenshotMonitor.hasReadPermission(context),
            serviceRunning = AutoScreenshotMonitor.running,
            serviceStarting = AutoScreenshotMonitor.isStarting,
            lastStartedAtMillis = preferences.getLong(KeyStartedAt, 0L),
            lastHeartbeatAtMillis = preferences.getLong(KeyHeartbeatAt, 0L),
            lastProcessedAtMillis = preferences.getLong(KeyProcessedAt, 0L),
            lastRecoveryAtMillis = preferences.getLong(KeyRecoveryAt, 0L),
            lastRecoveryReason = preferences.getString(KeyRecoveryReason, null),
            lastRecoverySucceeded = preferences.getBoolean(KeyRecoverySucceeded, false),
            lastStopAtMillis = preferences.getLong(KeyStoppedAt, 0L),
            lastStopReason = preferences.getString(KeyStopReason, null),
            watchdogNextAtMillis = preferences.getLong(KeyWatchdogNextAt, 0L),
            pendingPreviewCount = PendingScreenshotPreviews.count(context),
        )
    }

    private fun watchdogIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        WatchdogRequestCode,
        Intent(context, ScreenshotWatchdogReceiver::class.java)
            .setAction(ACTION_SCREENSHOT_WATCHDOG),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

class ScreenshotWatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SCREENSHOT_WATCHDOG) return
        val appContext = context.applicationContext ?: context
        if (AutoScreenshotMonitor.isEnabled(appContext)) {
            AutoScreenshotMonitor.recoverIfStopped(
                appContext,
                "后台看门狗发现监听服务未运行",
            )
            ScreenshotHealth.scheduleWatchdog(appContext)
        } else {
            ScreenshotHealth.cancelWatchdog(appContext)
        }
    }
}

internal fun deliverPendingPreviewToActivity(activity: Activity): Boolean {
    if (activity.isFinishing || activity.isDestroyed) return false
    val pending = PendingScreenshotPreviews.peekOldest(activity) ?: return false
    if (AutoScreenshotService.isOverlayPresenting(pending.sourceKey)) return false
    return try {
        ScreenshotPreviewNavigation.offer(pending.toAutomaticScreenshot(), edit = true)
        AutoScreenshotMonitor.markSourceCompleted(activity, pending.sourceKey)
        true
    } catch (_: RuntimeException) {
        false
    }
}

internal fun Set<String>.trimmedCompletedScreenshotKeys(): Set<String> = sortedWith(
    compareBy<String>(
        { it.substringAfter('_', "").toLongOrNull() ?: Long.MIN_VALUE },
        { it.substringBefore('_', "").toLongOrNull() ?: Long.MIN_VALUE },
    ),
).takeLast(512).toSet()

internal fun formatDiagnosticTime(timestampMillis: Long): String {
    if (timestampMillis <= 0L) return "--"
    return SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(timestampMillis))
}

private fun formatDuration(seconds: Long): String = when {
    seconds < 60L -> "${seconds}秒"
    seconds < 3_600L -> "${seconds / 60L}分钟"
    else -> "${seconds / 3_600L}小时"
}

private fun EditorState.toJson(): JSONObject = JSONObject().apply {
    put("template", template.name)
    put("realisticFrame", realisticFrame)
    put("frameColor", frameColor)
    put("bezel", bezel)
    put("screenCorner", screenCorner)
    put("bodyCorner", bodyCorner)
    put("cutout", cutout.name)
    put("material", material.name)
    put("showButtons", showButtons)
    put("reflection", reflection)
    put("fit", fit.name)
    put("background", background.name)
    put("color", color)
    put("gradientStart", gradientStart)
    put("gradientEnd", gradientEnd)
    put("gradientAngle", gradientAngle)
    put("backgroundUri", backgroundUri ?: JSONObject.NULL)
    put("blur", blur)
    put("brightness", brightness)
    put("saturation", saturation)
    put("grain", grain)
    put("ratio", ratio.name)
    put("canvasWidth", canvasWidth)
    put("canvasHeight", canvasHeight)
    put("padding", padding)
    put("scale", scale)
    put("offsetX", offsetX)
    put("offsetY", offsetY)
    put("rotation", rotation)
    put("tiltX", tiltX)
    put("tiltY", tiltY)
    put("shadowColor", shadowColor)
    put("shadowOpacity", shadowOpacity)
    put("shadowBlur", shadowBlur)
    put("shadowX", shadowX)
    put("shadowY", shadowY)
    put("customFrameUri", customFrameUri ?: JSONObject.NULL)
    put("screenLeft", screenLeft)
    put("screenTop", screenTop)
    put("screenRight", screenRight)
    put("screenBottom", screenBottom)
}

private fun JSONObject.toEditorState(): EditorState {
    val defaults = EditorState()
    return EditorState(
        template = enumOr(optString("template"), defaults.template),
        realisticFrame = optBoolean("realisticFrame", defaults.realisticFrame),
        frameColor = optInt("frameColor", defaults.frameColor),
        bezel = optDouble("bezel", defaults.bezel.toDouble()).toFloat(),
        screenCorner = optDouble("screenCorner", defaults.screenCorner.toDouble()).toFloat(),
        bodyCorner = optDouble("bodyCorner", defaults.bodyCorner.toDouble()).toFloat(),
        cutout = enumOr(optString("cutout"), defaults.cutout),
        material = enumOr(optString("material"), defaults.material),
        showButtons = optBoolean("showButtons", defaults.showButtons),
        reflection = optDouble("reflection", defaults.reflection.toDouble()).toFloat(),
        fit = enumOr(optString("fit"), defaults.fit),
        background = enumOr(optString("background"), defaults.background),
        color = optInt("color", defaults.color),
        gradientStart = optInt("gradientStart", defaults.gradientStart),
        gradientEnd = optInt("gradientEnd", defaults.gradientEnd),
        gradientAngle = optDouble("gradientAngle", defaults.gradientAngle.toDouble()).toFloat(),
        backgroundUri = optionalString("backgroundUri"),
        blur = optDouble("blur", defaults.blur.toDouble()).toFloat(),
        brightness = optDouble("brightness", defaults.brightness.toDouble()).toFloat(),
        saturation = optDouble("saturation", defaults.saturation.toDouble()).toFloat(),
        grain = optDouble("grain", defaults.grain.toDouble()).toFloat(),
        ratio = enumOr(optString("ratio"), defaults.ratio),
        canvasWidth = optInt("canvasWidth", defaults.canvasWidth),
        canvasHeight = optInt("canvasHeight", defaults.canvasHeight),
        padding = optDouble("padding", defaults.padding.toDouble()).toFloat(),
        scale = optDouble("scale", defaults.scale.toDouble()).toFloat(),
        offsetX = optDouble("offsetX", defaults.offsetX.toDouble()).toFloat(),
        offsetY = optDouble("offsetY", defaults.offsetY.toDouble()).toFloat(),
        rotation = optDouble("rotation", defaults.rotation.toDouble()).toFloat(),
        tiltX = optDouble("tiltX", defaults.tiltX.toDouble()).toFloat(),
        tiltY = optDouble("tiltY", defaults.tiltY.toDouble()).toFloat(),
        shadowColor = optInt("shadowColor", defaults.shadowColor),
        shadowOpacity = optDouble("shadowOpacity", defaults.shadowOpacity.toDouble()).toFloat(),
        shadowBlur = optDouble("shadowBlur", defaults.shadowBlur.toDouble()).toFloat(),
        shadowX = optDouble("shadowX", defaults.shadowX.toDouble()).toFloat(),
        shadowY = optDouble("shadowY", defaults.shadowY.toDouble()).toFloat(),
        customFrameUri = optionalString("customFrameUri"),
        screenLeft = optDouble("screenLeft", defaults.screenLeft.toDouble()).toFloat(),
        screenTop = optDouble("screenTop", defaults.screenTop.toDouble()).toFloat(),
        screenRight = optDouble("screenRight", defaults.screenRight.toDouble()).toFloat(),
        screenBottom = optDouble("screenBottom", defaults.screenBottom.toDouble()).toFloat(),
    )
}

private fun JSONObject.optionalString(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

private inline fun <reified T : Enum<T>> enumOr(name: String, default: T): T =
    enumValues<T>().firstOrNull { it.name == name } ?: default
