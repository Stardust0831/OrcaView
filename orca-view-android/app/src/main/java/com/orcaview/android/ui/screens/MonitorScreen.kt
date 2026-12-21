package com.orcaview.android.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orcaview.android.core.tr
import com.orcaview.android.ssh.BatchItemStatus
import com.orcaview.android.ssh.ClusterJob
import com.orcaview.android.ssh.ClusterJobParser
import com.orcaview.android.ssh.JobFilterMode
import com.orcaview.android.ssh.RemoteDirEntry
import com.orcaview.android.ssh.RemoteMonitorUiState
import com.orcaview.android.ssh.SshProfile
import com.orcaview.android.ui.charts.EnergyCurveCard
import com.orcaview.android.ui.charts.FrequencyProgressCard
import com.orcaview.android.ui.charts.IrSpectrumCard
import com.orcaview.android.ui.charts.ModuleMemoryCard
import com.orcaview.android.ui.charts.OptConvergenceSummaryCards
import com.orcaview.android.ui.charts.ScfConvergenceCard
import com.orcaview.android.ui.charts.SpinContaminationCard
import com.orcaview.android.ui.theme.OrcaColors
import kotlinx.coroutines.launch

/**
 * 超算集群实时监控、队列/历史浏览、SFTP 目录选择与批量提交页面：
 * - 多站点快捷切换 + 队列与历史合并查询（Slurm squeue+sacct / PBS qstat -x / LSF bjobs -a）+ 6 档状态筛选；
 * - SFTP 远程目录浏览器：像手机文件管理器一样逐层点击选择远端 .out / .log；
 * - 实时监控面板：几何优化、SCF+<S²>、频率进度(CP-SCF/NumFreq)+IR光谱、资源说明、实时日志；
 * - 顺序批量提交队列：从建模页排队多个 .inp，调整顺序后逐一安全上传并提交。
 */
@Composable
fun MonitorScreen(
    state: RemoteMonitorUiState,
    allProfiles: List<SshProfile>,
    onSwitchProfile: (String) -> Unit,
    onRefreshQueue: () -> Unit,
    onBrowseRemoteDir: suspend (String) -> Result<Pair<String, List<RemoteDirEntry>>>,
    onConvertRemoteGbw: suspend (String) -> Result<String> = { Result.failure(UnsupportedOperationException()) },
    onStartMonitorPath: (String, ClusterJob?) -> Unit,
    onStartDemo: () -> Unit,
    onTogglePause: () -> Unit,
    onPullNow: () -> Unit,
    onSetPollInterval: (Int) -> Unit,
    onToggleLiveSync: (Boolean) -> Unit,
    onRunBatchQueue: () -> Unit,
    onTogglePauseBatch: () -> Unit,
    onRemoveBatchItem: (String) -> Unit,
    onMoveBatchItem: (String, Int) -> Unit,
    onClearFinishedBatch: () -> Unit,
    onOpenInViewer: () -> Unit,
) {
    var topPage by remember(state.isMonitoring) { mutableIntStateOf(if (state.isMonitoring) 1 else 0) }
    var monitorSubTab by remember { mutableIntStateOf(0) } // 0=优化, 1=SCF, 2=频率与进度, 3=资源说明, 4=实时日志
    var onlyOrca by remember { mutableStateOf(true) }
    var filterMode by remember { mutableStateOf(JobFilterMode.ALL) }
    var manualPath by remember { mutableStateOf(state.remoteOutputPath.ifEmpty { "${state.profile.workdir.trimEnd('/')}/job.out" }) }
    var showRemoteBrowser by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize().background(OrcaColors.CanvasBg)) {
        // 顶栏模式切换：队列与历史 / 实时监控 / 批量提交
        Surface(color = OrcaColors.CardSurface, border = BorderStroke(1.dp, OrcaColors.Border)) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(
                        selected = topPage == 0,
                        onClick = { topPage = 0 },
                        label = { Text(tr("队列与历史", "Queue & History"), fontSize = 12.sp) },
                    )
                    FilterChip(
                        selected = topPage == 1,
                        onClick = { topPage = 1 },
                        label = { Text(tr("实时监控", "Live Monitor"), fontSize = 12.sp) },
                    )
                    val queuedCnt = state.batchQueue.count { it.status == BatchItemStatus.QUEUED }
                    FilterChip(
                        selected = topPage == 2,
                        onClick = { topPage = 2 },
                        label = { Text(if (queuedCnt > 0) tr("批量队列 ($queuedCnt)", "Batch ($queuedCnt)") else tr("批量队列", "Batch"), fontSize = 12.sp) },
                    )
                    Spacer(Modifier.width(4.dp))
                    if (topPage == 0) {
                        IconButton(onClick = onRefreshQueue, enabled = !state.queueLoading, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.Refresh, contentDescription = "刷新队列", tint = OrcaColors.Cobalt)
                        }
                    } else if (topPage == 1 && state.isMonitoring) {
                        IconButton(onClick = onPullNow, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.Refresh, contentDescription = "立即拉取", tint = OrcaColors.Cobalt)
                        }
                        IconButton(onClick = onTogglePause, modifier = Modifier.size(36.dp)) {
                            Icon(
                                if (state.isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                contentDescription = if (state.isPaused) "继续拉取" else "暂停拉取",
                                tint = OrcaColors.TextPrimary,
                            )
                        }
                    }
                }
                if (allProfiles.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(start = 12.dp, end = 12.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("站点:", fontSize = 11.5.sp, color = OrcaColors.TextMuted)
                        allProfiles.forEach { prof ->
                            FilterChip(
                                selected = prof.id == state.profile.id,
                                onClick = { onSwitchProfile(prof.id) },
                                label = { Text(prof.name.ifBlank { prof.host.ifBlank { "未命名" } }, fontSize = 11.sp) },
                            )
                        }
                    }
                }
            }
        }

        when (topPage) {
            0 -> QueueBrowserPage(
                state = state,
                onlyOrca = onlyOrca,
                onToggleOnlyOrca = { onlyOrca = it },
                filterMode = filterMode,
                onSelectFilterMode = { filterMode = it },
                manualPath = manualPath,
                onManualPathChange = { manualPath = it },
                onOpenRemoteBrowser = { showRemoteBrowser = true },
                onStartMonitorPath = { p, j ->
                    onStartMonitorPath(p, j)
                    topPage = 1
                },
                onStartDemo = {
                    onStartDemo()
                    topPage = 1
                },
            )
            1 -> LiveMonitorDashboard(
                state = state,
                subTab = monitorSubTab,
                onSelectSubTab = { monitorSubTab = it },
                onSetPollInterval = onSetPollInterval,
                onToggleLiveSync = onToggleLiveSync,
                onOpenInViewer = onOpenInViewer,
                onStartDemo = onStartDemo,
            )
            else -> BatchSubmitQueuePage(
                state = state,
                onRunBatch = onRunBatchQueue,
                onTogglePause = onTogglePauseBatch,
                onRemoveItem = onRemoveBatchItem,
                onMoveItem = onMoveBatchItem,
                onClearFinished = onClearFinishedBatch,
            )
        }
    }

    if (showRemoteBrowser) {
        RemoteFileBrowserDialog(
            initialDir = state.profile.workdir.ifBlank { "~" },
            onListDirectory = onBrowseRemoteDir,
            onConvertGbw = onConvertRemoteGbw,
            onDismiss = { showRemoteBrowser = false },
            onSelectFile = { selectedPath ->
                showRemoteBrowser = false
                manualPath = selectedPath
                onStartMonitorPath(selectedPath, null)
                topPage = 1
            },
            onGbwConvertedAndOpened = {
                showRemoteBrowser = false
            },
        )
    }
}

@Composable
private fun QueueBrowserPage(
    state: RemoteMonitorUiState,
    onlyOrca: Boolean,
    onToggleOnlyOrca: (Boolean) -> Unit,
    filterMode: JobFilterMode,
    onSelectFilterMode: (JobFilterMode) -> Unit,
    manualPath: String,
    onManualPathChange: (String) -> Unit,
    onOpenRemoteBrowser: () -> Unit,
    onStartMonitorPath: (String, ClusterJob?) -> Unit,
    onStartDemo: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 状态与演示入口卡片
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = OrcaColors.CardSurface,
            border = BorderStroke(1.dp, OrcaColors.Border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (state.profile.isConfigured) {
                        "${state.profile.name} · ${state.profile.scheduler.label} (${state.profile.host})"
                    } else {
                        "尚未配置超算站点"
                    },
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = OrcaColors.TextPrimary,
                )
                Text(state.queueMessage, fontSize = 12.sp, color = OrcaColors.TextSecondary)
                if (state.queueWarning.isNotEmpty()) {
                    Text(state.queueWarning, fontSize = 11.5.sp, color = OrcaColors.Amber)
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = onStartDemo) {
                        Text(tr("体验实时优化监控演示", "Try Live Demo Stream"), fontSize = 12.sp)
                    }
                    FilterChip(
                        selected = onlyOrca,
                        onClick = { onToggleOnlyOrca(!onlyOrca) },
                        label = { Text(if (onlyOrca) tr("仅看 ORCA", "ORCA Only") else tr("全部作业", "All Jobs"), fontSize = 12.sp) },
                    )
                }
                // 6 档状态与来源筛选（对齐桌面端）
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    JobFilterMode.entries.forEach { mode ->
                        FilterChip(
                            selected = filterMode == mode,
                            onClick = { onSelectFilterMode(mode) },
                            label = { Text(mode.labelZh, fontSize = 11.5.sp) },
                        )
                    }
                }
            }
        }

        // SFTP 远程目录浏览 + 手动路径跟踪
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = OrcaColors.CardSurface,
            border = BorderStroke(1.dp, OrcaColors.Border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        tr("远程目录浏览 / 指定 .out 路径", "Remote SFTP Browser / .out Path"),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = OrcaColors.TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = onOpenRemoteBrowser,
                        enabled = state.profile.isConfigured,
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(tr("浏览远端目录", "Browse SFTP"), fontSize = 12.sp)
                    }
                }
                OutlinedTextField(
                    value = manualPath,
                    onValueChange = onManualPathChange,
                    label = { Text(tr("远端输出文件路径", "Remote Output File Path")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = { onStartMonitorPath(manualPath, null) },
                    enabled = state.profile.isConfigured && manualPath.isNotBlank(),
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text(tr("开始 SFTP 增量监控", "Start SFTP Delta Monitor"), fontSize = 12.sp)
                }
            }
        }

        // 队列 + 历史作业卡片列表
        val visibleJobs = ClusterJobParser.filterJobs(state.queueJobs, onlyOrca, filterMode)
        if (visibleJobs.isNotEmpty()) {
            Text(
                "符合筛选条件的作业（${visibleJobs.size} / ${state.queueJobs.size}）",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = OrcaColors.TextSecondary,
            )
            visibleJobs.forEach { job ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = OrcaColors.CardSurface,
                    border = BorderStroke(1.dp, OrcaColors.Border),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("#${job.id}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                val stateBg = when {
                                    job.state.isFailure -> OrcaColors.CrimsonSoft
                                    job.state.isTerminal -> OrcaColors.EmeraldSoft
                                    else -> OrcaColors.CobaltSoft
                                }
                                val stateFg = when {
                                    job.state.isFailure -> OrcaColors.Crimson
                                    job.state.isTerminal -> OrcaColors.Emerald
                                    else -> OrcaColors.Cobalt
                                }
                                Text(
                                    text = job.state.labelZh,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = stateFg,
                                    modifier = Modifier.background(stateBg, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
                                )
                                if (job.historical) {
                                    Text(
                                        text = "历史",
                                        fontSize = 10.5.sp,
                                        color = OrcaColors.TextSecondary,
                                        modifier = Modifier.background(OrcaColors.SubtleSurface, RoundedCornerShape(5.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
                                    )
                                }
                                if (job.exitCode.isNotEmpty()) {
                                    Text(
                                        text = "退出码 ${job.exitCode}",
                                        fontSize = 10.5.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = OrcaColors.TextMuted,
                                    )
                                }
                            }
                            Text(job.name, fontSize = 13.sp, color = OrcaColors.TextPrimary)
                            if (job.workDir.isNotEmpty()) {
                                Text(job.workDir, fontSize = 11.sp, color = OrcaColors.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (job.reason.isNotEmpty()) {
                                Text(job.reason, fontSize = 11.sp, color = OrcaColors.Amber, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Button(
                            onClick = {
                                val targetOut = job.outputPath.ifBlank { "${job.workDir.trimEnd('/')}/job.out" }
                                onStartMonitorPath(targetOut, job)
                            },
                        ) {
                            Text("监控", fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BatchSubmitQueuePage(
    state: RemoteMonitorUiState,
    onRunBatch: () -> Unit,
    onTogglePause: () -> Unit,
    onRemoveItem: (String) -> Unit,
    onMoveItem: (String, Int) -> Unit,
    onClearFinished: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = OrcaColors.CardSurface,
            border = BorderStroke(1.dp, OrcaColors.Border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("顺序批量提交队列（${state.batchQueue.size} 项）", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(
                    "在「编辑」页点击「提交/导出 → 加入批量队列」可排队多个输入任务。确认开始后将按顺序逐一上传并提交至当前超算站点，遇到网络或回执不明时不自动重复提交。",
                    fontSize = 12.sp,
                    color = OrcaColors.TextSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onRunBatch,
                        enabled = state.profile.isConfigured && !state.batchRunning && state.batchQueue.any { it.status == BatchItemStatus.QUEUED },
                    ) {
                        Text(if (state.batchRunning) "提交中…" else "开始顺序提交", fontSize = 12.sp)
                    }
                    if (state.batchRunning) {
                        OutlinedButton(onClick = onTogglePause) {
                            Text(if (state.batchPaused) "继续" else "暂停", fontSize = 12.sp)
                        }
                    }
                    if (state.batchQueue.any { it.status == BatchItemStatus.SUBMITTED || it.status == BatchItemStatus.FAILED }) {
                        OutlinedButton(onClick = onClearFinished) {
                            Text("清理已完成", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        if (state.batchQueue.isEmpty()) {
            Text("当前批量队列为空。", fontSize = 12.5.sp, color = OrcaColors.TextMuted, modifier = Modifier.padding(8.dp))
        } else {
            state.batchQueue.forEachIndexed { idx, item ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = OrcaColors.CardSurface,
                    border = BorderStroke(1.dp, OrcaColors.Border),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("${idx + 1}. ${item.title}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                val fg = when (item.status) {
                                    BatchItemStatus.SUBMITTED -> OrcaColors.Emerald
                                    BatchItemStatus.FAILED -> OrcaColors.Crimson
                                    BatchItemStatus.SUBMITTING -> OrcaColors.Cobalt
                                    BatchItemStatus.QUEUED -> OrcaColors.TextSecondary
                                }
                                Text(item.status.labelZh, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = fg)
                            }
                            Text("${item.cores} 核 · ${item.maxcoreMb} MB/核" + if (item.jobId.isNotEmpty()) " · 作业号 #${item.jobId}" else "", fontSize = 11.5.sp, color = OrcaColors.TextSecondary)
                            if (item.errorMessage.isNotEmpty()) {
                                Text(item.errorMessage, fontSize = 11.sp, color = OrcaColors.Crimson)
                            }
                        }
                        if (item.status == BatchItemStatus.QUEUED) {
                            IconButton(onClick = { onMoveItem(item.id, -1) }, enabled = idx > 0, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Default.ArrowUpward, contentDescription = "上移", modifier = Modifier.size(16.dp))
                            }
                            IconButton(onClick = { onMoveItem(item.id, 1) }, enabled = idx < state.batchQueue.lastIndex, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Default.ArrowDownward, contentDescription = "下移", modifier = Modifier.size(16.dp))
                            }
                            IconButton(onClick = { onRemoveItem(item.id) }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Default.Delete, contentDescription = "移除", tint = OrcaColors.Crimson, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoteFileBrowserDialog(
    initialDir: String,
    onListDirectory: suspend (String) -> Result<Pair<String, List<RemoteDirEntry>>>,
    onConvertGbw: suspend (String) -> Result<String>,
    onDismiss: () -> Unit,
    onSelectFile: (String) -> Unit,
    onGbwConvertedAndOpened: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var currentPath by remember { mutableStateOf(initialDir) }
    var entries by remember { mutableStateOf<List<RemoteDirEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var pendingGbwPath by remember { mutableStateOf<String?>(null) }
    var convertingGbw by remember { mutableStateOf(false) }

    fun loadDir(path: String) {
        loading = true
        errorMsg = null
        scope.launch {
            val res = onListDirectory(path)
            loading = false
            res.onSuccess { (resolved, list) ->
                currentPath = resolved
                entries = list
            }.onFailure { err ->
                errorMsg = err.message ?: "无法读取远端目录"
            }
        }
    }

    LaunchedEffect(Unit) { loadDir(initialDir) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("远端 SFTP 目录浏览", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = {
                            val parent = currentPath.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" }
                            loadDir(parent)
                        },
                        enabled = !loading && currentPath != "/",
                    ) {
                        Text("上级目录", fontSize = 11.5.sp)
                    }
                    Text(
                        currentPath,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = OrcaColors.Cobalt,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }

                if (loading) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(16.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("正在读取远端目录…", fontSize = 12.sp)
                    }
                } else if (errorMsg != null) {
                    Text(errorMsg!!, fontSize = 12.sp, color = OrcaColors.Crimson)
                } else if (entries.isEmpty()) {
                    Text("该目录为空。", fontSize = 12.sp, color = OrcaColors.TextMuted)
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        entries.forEach { entry ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(OrcaColors.SubtleSurface, RoundedCornerShape(8.dp))
                                    .clickable {
                                        when {
                                            entry.isDirectory -> loadDir(entry.fullPath)
                                            entry.name.endsWith(".gbw", ignoreCase = true) -> pendingGbwPath = entry.fullPath
                                            else -> onSelectFile(entry.fullPath)
                                        }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = if (entry.isDirectory) Icons.Default.Folder else Icons.Default.Description,
                                    contentDescription = null,
                                    tint = if (entry.isDirectory) OrcaColors.Amber else OrcaColors.Cobalt,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    entry.name,
                                    fontSize = 12.sp,
                                    fontWeight = if (entry.isDirectory || entry.name.endsWith(".out", true)) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (!entry.isDirectory) {
                                    val sizeTxt = when {
                                        entry.sizeBytes >= 1048576L -> String.format("%.1fM", entry.sizeBytes / 1048576.0)
                                        entry.sizeBytes >= 1024L -> "${entry.sizeBytes / 1024}K"
                                        else -> "${entry.sizeBytes}B"
                                    }
                                    Text(sizeTxt, fontFamily = FontFamily.Monospace, fontSize = 10.5.sp, color = OrcaColors.TextMuted)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(tr("关闭", "Close")) }
        },
    )

    val gbwToConvert = pendingGbwPath
    if (gbwToConvert != null) {
        val gbwName = gbwToConvert.substringAfterLast('/')
        val stem = gbwName.removeSuffix(".gbw")
        AlertDialog(
            onDismissRequest = { if (!convertingGbw) pendingGbwPath = null },
            title = { Text(tr("确认在超算转换 .gbw 波函数", "Convert Remote .gbw via SSH"), fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        tr(
                            "将在远端目录执行 `orca_2mkl $stem -molden`，把生成的 `$stem.molden.input` 拉回手机并在 3D 视口中打开（原 `.gbw` 文件不会被修改）。",
                            "This will run `orca_2mkl $stem -molden` on the cluster, download `$stem.molden.input`, and open it in the 3D Viewer (original `.gbw` stays untouched).",
                        ),
                        fontSize = 12.5.sp,
                        color = OrcaColors.TextSecondary,
                    )
                    if (convertingGbw) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(tr("正在远端调用 orca_2mkl 并下载 Molden…", "Running orca_2mkl and downloading Molden…"), fontSize = 12.sp)
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingGbwPath = null }, enabled = !convertingGbw) { Text(tr("取消", "Cancel")) }
            },
            confirmButton = {
                Button(
                    enabled = !convertingGbw,
                    onClick = {
                        convertingGbw = true
                        scope.launch {
                            val res = onConvertGbw(gbwToConvert)
                            convertingGbw = false
                            res.onSuccess {
                                pendingGbwPath = null
                                onGbwConvertedAndOpened()
                            }.onFailure { err ->
                                pendingGbwPath = null
                                errorMsg = err.message ?: "远端 GBW 转换失败"
                            }
                        }
                    },
                ) {
                    Text(tr("确认转换并打开", "Convert & Open"))
                }
            },
        )
    }
}

@Composable
private fun LiveMonitorDashboard(
    state: RemoteMonitorUiState,
    subTab: Int,
    onSelectSubTab: (Int) -> Unit,
    onSetPollInterval: (Int) -> Unit,
    onToggleLiveSync: (Boolean) -> Unit,
    onOpenInViewer: () -> Unit,
    onStartDemo: () -> Unit,
) {
    val snap = state.snapshot
    Column(modifier = Modifier.fillMaxSize()) {
        // 顶部同步状态与延迟控制条
        Surface(color = OrcaColors.SubtleSurface, border = BorderStroke(1.dp, OrcaColors.Border)) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = state.activeJob?.let { "${it.name} (#${it.id} · ${it.state.labelZh})" }
                                ?: state.remoteOutputPath.ifEmpty { "未选择监控作业" },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = OrcaColors.TextPrimary,
                        )
                        Text(state.syncStatusBanner, fontSize = 11.5.sp, color = OrcaColors.TextSecondary)
                    }
                    OutlinedButton(onClick = onOpenInViewer) {
                        Icon(Icons.Default.ViewInAr, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("3D 结构", fontSize = 12.sp)
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("轮询延迟:", fontSize = 11.5.sp, color = OrcaColors.TextSecondary)
                    listOf(3, 5, 10, 30).forEach { sec ->
                        FilterChip(
                            selected = state.pollIntervalSec == sec,
                            onClick = { onSetPollInterval(sec) },
                            label = { Text("${sec}s", fontSize = 11.5.sp) },
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("自动同步 3D", fontSize = 11.5.sp, color = OrcaColors.TextSecondary)
                    Switch(checked = state.liveSyncToViewer, onCheckedChange = onToggleLiveSync)
                }
            }
        }

        // 监控子页面导航胶囊
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(OrcaColors.CardSurface)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf(
                tr("几何优化", "Optimization"),
                tr("SCF 迭代", "SCF"),
                tr("频率进度", "Freq Progress"),
                tr("资源说明", "Resources"),
                tr("实时日志", "Live Log"),
            ).forEachIndexed { idx, title ->
                FilterChip(
                    selected = subTab == idx,
                    onClick = { onSelectSubTab(idx) },
                    label = { Text(title, fontSize = 12.sp) },
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!state.isMonitoring) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = OrcaColors.CardSurface,
                    border = BorderStroke(1.dp, OrcaColors.Border),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("当前没有正在跟踪的远端作业", fontWeight = FontWeight.Bold, color = OrcaColors.TextPrimary)
                        Text("可从「队列与历史」选择任务、通过 SFTP 浏览远端文件，或点击下方体验模拟实时同步。", fontSize = 12.sp, color = OrcaColors.TextSecondary)
                        Button(onClick = onStartDemo) { Text("启动实时监控演示") }
                    }
                }
            } else {
                when (subTab) {
                    0 -> {
                        EnergyCurveCard(energies = snap.energies)
                        OptConvergenceSummaryCards(cycles = snap.optCycles)
                    }
                    1 -> {
                        ScfConvergenceCard(
                            iterations = snap.latestScf,
                            blockCount = snap.scfBlockCount,
                        )
                        snap.spinContamination?.let { SpinContaminationCard(it) }
                    }
                    2 -> {
                        FrequencyProgressCard(
                            cpScfIterations = snap.cpScfIterations,
                            cpScfSolvedSec = snap.cpScfSolvedSec,
                            numFreqProgress = snap.numFreqProgress,
                        )
                        IrSpectrumCard(
                            frequencies = snap.frequencies,
                            imaginaryCount = snap.imaginaryCount,
                        )
                    }
                    3 -> {
                        RemoteResourceNoticeCard(state)
                        ModuleMemoryCard(
                            usages = snap.moduleMemory,
                            maxcoreMb = snap.maxcoreMb,
                        )
                    }
                    else -> {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = OrcaColors.CardSurface,
                            border = BorderStroke(1.dp, OrcaColors.Border),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("最新输出日志（保留末尾 ${snap.tailLines.size} 行）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = OrcaColors.TextSecondary)
                                Spacer(Modifier.height(4.dp))
                                if (snap.tailLines.isEmpty()) {
                                    Text("等待远端输出写入…", fontSize = 12.sp, color = OrcaColors.TextMuted)
                                } else {
                                    snap.tailLines.takeLast(120).forEach { ln ->
                                        val col = when {
                                            ln.contains("ORCA TERMINATED NORMALLY") || ln.contains("CONVERGED", true) -> OrcaColors.Emerald
                                            ln.contains("FATAL", true) || ln.contains("ERROR", true) -> OrcaColors.Crimson
                                            ln.contains("WARNING", true) -> OrcaColors.Amber
                                            ln.contains("GEOMETRY OPTIMIZATION CYCLE") || ln.contains("FINAL SINGLE POINT ENERGY") -> OrcaColors.Cobalt
                                            else -> OrcaColors.TextPrimary
                                        }
                                        Text(
                                            text = ln,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.5.sp,
                                            lineHeight = 14.sp,
                                            color = col,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun RemoteResourceNoticeCard(state: RemoteMonitorUiState) {
    val snap = state.snapshot
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = OrcaColors.CobaltSoft,
        border = BorderStroke(1.dp, OrcaColors.Cobalt.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.Info, contentDescription = null, tint = OrcaColors.Cobalt, modifier = Modifier.size(18.dp))
                Text(
                    text = tr("关于超算节点 CPU 与物理内存监控的说明", "About Compute-Node CPU & RAM Monitoring"),
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = OrcaColors.TextPrimary,
                )
            }
            Text(
                text = tr(
                    "当前监控的是远端超算集群作业。SSH 会话仅连接至登录节点，而 ORCA 实际运行在集群分配的计算节点（可能跨多节点并行），因此无法实时采集计算节点的 CPU 占用率与实时物理内存曲线。",
                    "This job runs on remote HPC compute nodes while SSH connects to the login node, so live per-node CPU% and physical RAM curves are not directly observable from the login node.",
                ),
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = OrcaColors.TextSecondary,
            )
            Text(
                text = tr(
                    "输出文件增量同步、几何优化曲线、CP-SCF/NumFreq 频率进度、后台保活通知与下方 ORCA 各模块峰值内存均完整支持（受并行文件系统缓冲影响可能存在数秒至数十秒延迟）。",
                    "Incremental .out sync, optimization curves, CP-SCF/NumFreq progress, background foreground-service alerts, and module peak memory below remain fully supported (with possible filesystem buffer latency).",
                ),
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = OrcaColors.TextPrimary,
            )
            val meta = buildList {
                snap.nprocs?.let { add("申请核数：$it 核") }
                snap.maxcoreMb?.let { add("单核内存预算：${it.toInt()} MB") }
                state.activeJob?.let { add("调度状态：${it.state.labelZh}") }
            }.joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(meta, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = OrcaColors.Cobalt)
            }
        }
    }
}
