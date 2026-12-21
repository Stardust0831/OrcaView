package com.orcaview.android.ssh

import com.orcaview.android.core.MolecularDocument
import com.orcaview.android.core.OrcaMonitorSnapshot
import com.orcaview.android.core.OrcaOutputMonitor
import com.orcaview.android.core.SampleMolecules
import com.orcaview.android.core.StreamingParsers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class RemoteMonitorUiState(
    val profile: SshProfile = SshProfile(),
    val queueJobs: List<ClusterJob> = emptyList(),
    val liveJobCount: Int = 0,
    val historyJobCount: Int = 0,
    val queueWarning: String = "",
    val queueLoading: Boolean = false,
    val queueMessage: String = "请先在「集群设置」填写超算连接信息，或点击下方「体验示例监控」。",
    val activeJob: ClusterJob? = null,
    val remoteOutputPath: String = "",
    val isMonitoring: Boolean = false,
    val isPaused: Boolean = false,
    val pollIntervalSec: Int = 5,
    val liveSyncToViewer: Boolean = true,
    val syncStatusBanner: String = "未连接",
    val lastSyncTime: String = "",
    val snapshot: OrcaMonitorSnapshot = OrcaMonitorSnapshot(),
    val isDemoMode: Boolean = false,
    val pendingHostKeyPrompt: HostKeyPrompt? = null,
    val batchQueue: List<BatchSubmitItem> = emptyList(),
    val batchRunning: Boolean = false,
    val batchPaused: Boolean = false,
)

/**
 * 超算监控与输出热同步仓库：
 * - 实时队列 + 调度历史（sacct / qstat -x / bjobs -a）单往返合并查询；
 * - SFTP 远程目录浏览 + STAT 快路径增量同步 + 自适应轮询延迟；
 * - TOFU SSH 主机指纹校验弹窗与自动续连；
 * - 顺序批量作业提交队列（可调顺序、暂停与逐个确认）。
 */
class RemoteJobRepository(
    private val cacheDir: File,
    private val knownHostsFile: File,
    private val scope: CoroutineScope,
    private val onSyncedDocument: (MolecularDocument) -> Unit,
    private val onForegroundStatus: ((title: String, body: String) -> Unit)? = null,
    private val onForegroundStop: (() -> Unit)? = null,
    private val onJobAlert: ((title: String, body: String) -> Unit)? = null,
) {
    private val _state = MutableStateFlow(RemoteMonitorUiState())
    val state: StateFlow<RemoteMonitorUiState> = _state.asStateFlow()

    private val outMonitor = OrcaOutputMonitor()
    private var client: SshClient? = null
    private var pollJob: Job? = null
    private var batchJob: Job? = null
    private var mirrorFile: File = File(cacheDir, "ssh_mirror_active.out")
    private var lastSyncedSignature: Triple<Int, Int, Boolean>? = null
    private var pendingRetryAction: (() -> Unit)? = null
    private var notifiedConverged = false
    private var notifiedFinished = false
    private var notifiedError = false

    fun updateProfile(profile: SshProfile) {
        client?.close()
        client = null
        _state.update {
            it.copy(
                profile = profile,
                pollIntervalSec = profile.pollIntervalSec.coerceIn(3, 60),
            )
        }
    }

    fun setPollInterval(seconds: Int) {
        _state.update { it.copy(pollIntervalSec = seconds.coerceIn(3, 60)) }
    }

    fun setLiveSyncToViewer(enabled: Boolean) {
        _state.update { it.copy(liveSyncToViewer = enabled) }
        if (enabled && mirrorFile.isFile && mirrorFile.length() > 0L) {
            pushMirrorToViewer()
        }
    }

    fun acceptPendingHostKey() {
        val prompt = _state.value.pendingHostKeyPrompt ?: return
        KnownHostsStore.trustHostKey(knownHostsFile, prompt)
        client?.close()
        client = null
        val retry = pendingRetryAction
        pendingRetryAction = null
        _state.update { it.copy(pendingHostKeyPrompt = null) }
        retry?.invoke()
    }

    fun dismissHostKeyPrompt() {
        pendingRetryAction = null
        _state.update { it.copy(pendingHostKeyPrompt = null) }
    }

    private fun handleHostKeyIfNeeded(err: Throwable, onTrustedRetry: () -> Unit): Boolean {
        val hk = err as? HostKeyVerificationRequiredException ?: return false
        pendingRetryAction = onTrustedRetry
        _state.update { it.copy(pendingHostKeyPrompt = hk.prompt) }
        return true
    }

    fun refreshQueue() {
        val prof = _state.value.profile
        if (!prof.isConfigured) {
            _state.update { it.copy(queueMessage = "请先在「集群设置」配置主机与用户名。") }
            return
        }
        scope.launch {
            _state.update { it.copy(queueLoading = true, queueMessage = "正在查询超算队列与历史记录…", queueWarning = "") }
            val c = ensureClient(prof)
            val res = c.fetchQueueWithHistory()
            res.onSuccess { qr ->
                val orcaCount = qr.jobs.count { it.isOrcaLikely }
                _state.update {
                    it.copy(
                        queueJobs = qr.jobs,
                        liveJobCount = qr.liveCount,
                        historyJobCount = qr.historyCount,
                        queueWarning = qr.warning,
                        queueLoading = false,
                        queueMessage = "已刷新（${nowClock()}）· 队列 ${qr.liveCount} · 仅历史 ${qr.historyCount} · 识别 ORCA $orcaCount/${qr.jobs.size}",
                    )
                }
            }.onFailure { err ->
                val prompted = handleHostKeyIfNeeded(err) { refreshQueue() }
                _state.update {
                    it.copy(
                        queueLoading = false,
                        queueMessage = if (prompted) {
                            "请先确认 SSH 主机指纹后继续查询队列。"
                        } else {
                            "队列查询失败：${err.message ?: "请检查网络或配置"}"
                        },
                    )
                }
            }
        }
    }

    suspend fun listRemoteDirectory(remotePath: String): Result<Pair<String, List<RemoteDirEntry>>> {
        val prof = _state.value.profile
        if (!prof.isConfigured) {
            return Result.failure(IllegalStateException("请先在「集群设置」配置超算站点。"))
        }
        val c = ensureClient(prof)
        val res = c.listDirectory(remotePath)
        res.onFailure { err ->
            handleHostKeyIfNeeded(err) {}
        }
        return res
    }

    /**
     * 经用户确认后，在超算上将远端 .gbw 转为 .molden.input，下载并流式解析后安全推入 3D 视图
     * （转换或解析失败时绝不清空/破坏当前视图）。
     */
    suspend fun convertRemoteGbwAndOpen(remoteGbwPath: String): Result<MolecularDocument> {
        val prof = _state.value.profile
        if (!prof.isConfigured) {
            return Result.failure(IllegalStateException("请先在「集群设置」配置超算站点。"))
        }
        val c = ensureClient(prof)
        val stem = File(remoteGbwPath.trim()).name.removeSuffix(".gbw").ifEmpty { "wave" }
        val localFile = File(cacheDir, "ssh_gbw_${stem}_${System.currentTimeMillis()}.molden.input")
        val convRes = c.convertGbwToMolden(remoteGbwPath, localFile)
        convRes.onFailure { err ->
            handleHostKeyIfNeeded(err) {}
            return Result.failure(err)
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                val doc = StreamingParsers.parseStream(
                    filename = "SSH · $stem.molden.input",
                    fileSizeBytes = localFile.length(),
                    openStream = { localFile.inputStream() },
                ).copy(sourceUri = "ssh://${prof.id}/${remoteGbwPath.trim()}.molden.input")
                require(doc.frames.isNotEmpty() || doc.moldenWavefunction != null) {
                    "转换后的 Molden 文件缺少分子坐标或波函数数据。"
                }
                withContext(Dispatchers.Main) {
                    onSyncedDocument(doc)
                }
                doc
            }
        }
    }

    fun submitToCluster(inpContent: String, stem: String, cores: Int, maxcoreMb: Int, onResult: (Result<ClusterJob>) -> Unit) {
        val prof = _state.value.profile
        if (!prof.isConfigured) {
            onResult(Result.failure(IllegalStateException("请先在「集群设置」填写超算连接信息。")))
            return
        }
        scope.launch {
            val c = ensureClient(prof)
            val res = c.submitJob(inpContent, stem, cores, maxcoreMb)
            res.onSuccess { job ->
                _state.update {
                    it.copy(
                        queueJobs = listOf(job) + it.queueJobs.filterNot { old -> old.id == job.id },
                        queueMessage = "已提交作业 ${job.id}（${job.name}）",
                    )
                }
                startMonitoring(job.outputPath, job)
            }.onFailure { err ->
                handleHostKeyIfNeeded(err) {
                    submitToCluster(inpContent, stem, cores, maxcoreMb, onResult)
                }
            }
            onResult(res)
        }
    }

    // ─── 批量提交队列（顺序上传、不自动重发未知回执） ─────────────────────────

    fun enqueueBatchJob(title: String, inpContent: String, stem: String, cores: Int, maxcoreMb: Int) {
        val item = BatchSubmitItem(
            title = title,
            inpContent = inpContent,
            stem = stem,
            cores = cores,
            maxcoreMb = maxcoreMb,
        )
        _state.update { it.copy(batchQueue = it.batchQueue + item) }
    }

    fun removeBatchJob(itemId: String) {
        _state.update { st -> st.copy(batchQueue = st.batchQueue.filterNot { it.id == itemId }) }
    }

    fun moveBatchJob(itemId: String, delta: Int) {
        _state.update { st ->
            val list = st.batchQueue.toMutableList()
            val idx = list.indexOfFirst { it.id == itemId }
            val target = idx + delta
            if (idx !in list.indices || target !in list.indices) return@update st
            val item = list.removeAt(idx)
            list.add(target, item)
            st.copy(batchQueue = list)
        }
    }

    fun clearFinishedBatchJobs() {
        _state.update { st ->
            st.copy(batchQueue = st.batchQueue.filter { it.status == BatchItemStatus.QUEUED || it.status == BatchItemStatus.SUBMITTING })
        }
    }

    fun togglePauseBatchQueue() {
        _state.update { it.copy(batchPaused = !it.batchPaused) }
    }

    fun runBatchQueue() {
        val prof = _state.value.profile
        if (!prof.isConfigured || _state.value.batchRunning) return
        batchJob?.cancel()
        batchJob = scope.launch {
            _state.update { it.copy(batchRunning = true, batchPaused = false) }
            try {
                while (isActive) {
                    while (_state.value.batchPaused && isActive) delay(300)
                    val next = _state.value.batchQueue.firstOrNull { it.status == BatchItemStatus.QUEUED }
                        ?: break
                    updateBatchItem(next.id) { it.copy(status = BatchItemStatus.SUBMITTING, errorMessage = "") }
                    val c = ensureClient(prof)
                    val res = c.submitJob(next.inpContent, next.stem, next.cores, next.maxcoreMb)
                    res.onSuccess { job ->
                        updateBatchItem(next.id) { it.copy(status = BatchItemStatus.SUBMITTED, jobId = job.id) }
                        _state.update {
                            it.copy(queueJobs = listOf(job) + it.queueJobs.filterNot { old -> old.id == job.id })
                        }
                    }.onFailure { err ->
                        val prompted = handleHostKeyIfNeeded(err) { runBatchQueue() }
                        updateBatchItem(next.id) {
                            it.copy(
                                status = if (prompted) BatchItemStatus.QUEUED else BatchItemStatus.FAILED,
                                errorMessage = err.message ?: "提交失败",
                            )
                        }
                        if (prompted) return@launch
                    }
                    delay(400L)
                }
            } finally {
                _state.update { it.copy(batchRunning = false) }
            }
        }
    }

    private fun updateBatchItem(id: String, transform: (BatchSubmitItem) -> BatchSubmitItem) {
        _state.update { st ->
            st.copy(batchQueue = st.batchQueue.map { if (it.id == id) transform(it) else it })
        }
    }

    // ─── 实时输出增量监控 ─────────────────────────────────────────────────────

    fun startMonitoring(remotePath: String, job: ClusterJob? = null) {
        stopMonitoring()
        val prof = _state.value.profile
        if (!prof.isConfigured) {
            _state.update { it.copy(syncStatusBanner = "未配置 SSH 连接，请先前往「集群设置」。") }
            return
        }
        outMonitor.reset()
        lastSyncedSignature = null
        notifiedConverged = false
        notifiedFinished = false
        notifiedError = false
        mirrorFile = File(cacheDir, "ssh_mirror_${System.currentTimeMillis()}.out")
        val c = ensureClient(prof)
        c.resetSyncCursor()
        val jobLabel = job?.name ?: File(remotePath.trim()).name.ifEmpty { "remote.out" }
        onForegroundStatus?.invoke("OrcaView · 监控 $jobLabel", "正在连接 ${prof.host}…")

        _state.update {
            it.copy(
                activeJob = job,
                remoteOutputPath = remotePath.trim(),
                isMonitoring = true,
                isPaused = false,
                isDemoMode = false,
                syncStatusBanner = "正在连接 ${prof.host}…",
                snapshot = OrcaMonitorSnapshot(),
            )
        }

        pollJob = scope.launch {
            var idleStreak = 0
            while (isActive) {
                if (_state.value.isPaused) {
                    delay(500)
                    continue
                }
                val baseSec = _state.value.pollIntervalSec.coerceAtLeast(3)
                try {
                    val res = c.pullOutputDelta(remotePath.trim(), mirrorFile)
                    if (res.resetOccurred) {
                        outMonitor.reset()
                        lastSyncedSignature = null
                    }
                    if (res.deltaText.isNotEmpty()) {
                        outMonitor.feed(res.deltaText)
                        idleStreak = 0
                    } else {
                        idleStreak++
                    }
                    val snap = outMonitor.snapshot()
                    val clock = nowClock()
                    val nextDelaySec = when {
                        res.deltaText.isNotEmpty() -> baseSec
                        res.filePending -> minOf(30, baseSec * 2)
                        idleStreak >= 3 -> minOf(30, baseSec * 2)
                        else -> baseSec
                    }
                    _state.update {
                        it.copy(
                            snapshot = snap,
                            lastSyncTime = clock,
                            syncStatusBanner = "${res.statusMessage} · 最近同步 $clock（间隔 ${nextDelaySec}s）",
                        )
                    }
                    onForegroundStatus?.invoke(
                        "OrcaView · $jobLabel",
                        "优化步 ${snap.optCycles.size} · ${res.statusMessage} ($clock)",
                    )
                    dispatchMilestoneAlerts(jobLabel, snap)
                    maybePushToViewer(snap)
                    delay(nextDelaySec * 1000L)
                } catch (hk: HostKeyVerificationRequiredException) {
                    handleHostKeyIfNeeded(hk) { startMonitoring(remotePath, job) }
                    _state.update {
                        it.copy(
                            isMonitoring = false,
                            syncStatusBanner = "等待确认 SSH 主机指纹…",
                        )
                    }
                    return@launch
                } catch (e: Exception) {
                    _state.update {
                        it.copy(
                            syncStatusBanner = "连接中断：${e.message ?: "网络异常"}，10 秒后自动重试…",
                        )
                    }
                    c.close()
                    delay(10_000L)
                }
            }
        }
    }

    /** 无需真集群即可在手机上体验实时优化曲线、CP-SCF 频率进度与主视图同步效果的内置演示模式 */
    fun startDemoStream() {
        stopMonitoring()
        outMonitor.reset()
        lastSyncedSignature = null
        mirrorFile = File(cacheDir, "demo_live_stream.out")
        mirrorFile.writeText("")

        val demoJob = ClusterJob(
            id = "482910",
            state = JobState.RUNNING,
            name = "ov_orca_formaldehyde_opt",
            workDir = "/work/demo/h2co",
            outputPath = "/work/demo/h2co/job.out",
        )
        _state.update {
            it.copy(
                activeJob = demoJob,
                remoteOutputPath = demoJob.outputPath,
                isMonitoring = true,
                isPaused = false,
                isDemoMode = true,
                syncStatusBanner = "演示模式 · 模拟超算增量同步（每步延迟 1.5s）",
                snapshot = OrcaMonitorSnapshot(),
            )
        }

        val chunks = SampleMolecules.sampleFormaldehydeOrcaOut.split("---------")
        pollJob = scope.launch {
            for ((idx, rawPart) in chunks.withIndex()) {
                while (_state.value.isPaused && isActive) delay(300)
                val piece = if (idx == 0) rawPart else "---------$rawPart"
                mirrorFile.appendText(piece)
                outMonitor.feed(piece)
                val snap = outMonitor.snapshot()
                val clock = nowClock()
                val done = snap.terminatedNormally
                _state.update {
                    it.copy(
                        activeJob = if (done) demoJob.copy(state = JobState.COMPLETED) else demoJob,
                        snapshot = snap,
                        lastSyncTime = clock,
                        syncStatusBanner = if (done) {
                            "演示完成 · 已同步全部优化步与频率（$clock）"
                        } else {
                            "演示模式 · 正在同步第 ${snap.optCycles.size} 步（$clock）"
                        },
                    )
                }
                maybePushToViewer(snap)
                if (!done) delay(1500L)
            }
        }
    }

    fun togglePause() {
        _state.update {
            val paused = !it.isPaused
            it.copy(
                isPaused = paused,
                syncStatusBanner = if (paused) "已暂停本地拉取（远端超算作业不受影响）" else "正在恢复拉取…",
            )
        }
    }

    fun pullNow() {
        val st = _state.value
        if (!st.isMonitoring || st.isDemoMode || st.remoteOutputPath.isBlank()) return
        scope.launch {
            val c = ensureClient(st.profile)
            runCatching { c.pullOutputDelta(st.remoteOutputPath, mirrorFile) }
                .onSuccess { res ->
                    if (res.deltaText.isNotEmpty()) outMonitor.feed(res.deltaText)
                    val snap = outMonitor.snapshot()
                    _state.update {
                        it.copy(
                            snapshot = snap,
                            lastSyncTime = nowClock(),
                            syncStatusBanner = "${res.statusMessage} · 已手动刷新",
                        )
                    }
                    maybePushToViewer(snap)
                }.onFailure { err ->
                    handleHostKeyIfNeeded(err) { pullNow() }
                }
        }
    }

    fun pushMirrorToViewer() {
        if (!mirrorFile.isFile || mirrorFile.length() == 0L) return
        val f = mirrorFile
        val st = _state.value
        val title = st.activeJob?.name?.let { "SSH · $it.out" }
            ?: "SSH · ${File(st.remoteOutputPath).name.ifEmpty { "remote.out" }}"
        val logicalKey = "ssh://${st.profile.id}/${st.remoteOutputPath.ifBlank { title }}"
        scope.launch(Dispatchers.IO) {
            val doc = runCatching {
                StreamingParsers.parseStream(
                    filename = title,
                    fileSizeBytes = f.length(),
                    openStream = { f.inputStream() },
                ).copy(sourceUri = logicalKey)
            }.getOrNull() ?: return@launch
            if (doc.frames.isNotEmpty() || doc.optSnapshot != null) {
                withContext(Dispatchers.Main) {
                    onSyncedDocument(doc)
                }
            }
        }
    }

    private fun maybePushToViewer(snap: OrcaMonitorSnapshot) {
        if (!_state.value.liveSyncToViewer) return
        val sig = Triple(snap.optCycles.size, snap.energies.size, snap.terminatedNormally)
        if (sig != lastSyncedSignature && (sig.first > 0 || sig.second > 0 || sig.third)) {
            lastSyncedSignature = sig
            pushMirrorToViewer()
        }
    }

    private fun dispatchMilestoneAlerts(jobLabel: String, snap: OrcaMonitorSnapshot) {
        if (snap.optConverged && !notifiedConverged) {
            notifiedConverged = true
            val eStr = snap.energies.lastOrNull()?.let { String.format("%.6f Eh", it) } ?: ""
            onJobAlert?.invoke("几何优化已收敛 · $jobLabel", "共 ${snap.optCycles.size} 步 $eStr")
        }
        if (snap.terminatedNormally && !notifiedFinished) {
            notifiedFinished = true
            onJobAlert?.invoke("ORCA 计算正常完成 · $jobLabel", "耗时 ${snap.totalRunTime.ifEmpty { "已完成" }}")
        }
        if (snap.errorTerminated && !notifiedError) {
            notifiedError = true
            onJobAlert?.invoke("ORCA 计算异常终止 · $jobLabel", snap.warnings.lastOrNull() ?: "请打开实时日志排查错误")
        }
    }

    fun stopMonitoring() {
        pollJob?.cancel()
        pollJob = null
        onForegroundStop?.invoke()
        _state.update { it.copy(isMonitoring = false, isPaused = false) }
    }

    private fun ensureClient(profile: SshProfile): SshClient {
        val current = client
        if (current != null) return current
        return SshClient(profile, knownHostsFile).also { client = it }
    }

    private fun nowClock(): String = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

    fun close() {
        stopMonitoring()
        batchJob?.cancel()
        client?.close()
        client = null
    }
}
