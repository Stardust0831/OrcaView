package com.orcaview.android

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orcaview.android.core.LanguageStore
import com.orcaview.android.core.LocalIsEnglish
import com.orcaview.android.core.MolecularDocument
import com.orcaview.android.core.OrcaInputGenerator
import com.orcaview.android.core.OrcaJobSpec
import com.orcaview.android.core.RecentFileEntry
import com.orcaview.android.core.SampleMolecules
import com.orcaview.android.core.tr
import com.orcaview.android.core.trText
import com.orcaview.android.editor.TouchMoleculeEditor
import com.orcaview.android.ssh.ClusterProfileStore
import com.orcaview.android.ssh.ClusterStoreSnapshot
import com.orcaview.android.ssh.KnownHostsStore
import com.orcaview.android.ssh.MonitorForegroundService
import com.orcaview.android.ssh.RemoteJobRepository
import com.orcaview.android.ui.screens.ClusterSettingsScreen
import com.orcaview.android.ui.screens.EditorScreen
import com.orcaview.android.ui.screens.MonitorScreen
import com.orcaview.android.ui.screens.ViewerScreen
import com.orcaview.android.ui.theme.OrcaColors
import com.orcaview.android.ui.theme.OrcaViewTheme
import kotlinx.coroutines.launch
import java.io.File

data class DocumentTab(
    val id: String,
    val document: MolecularDocument,
)

@Composable
fun OrcaViewApp(
    externalDocumentEvent: Pair<Long, MolecularDocument>? = null,
    recentFiles: List<RecentFileEntry> = emptyList(),
    isLoadingFile: Boolean = false,
    loadingProgress: Int = 0,
    loadingStage: String = "",
    loadErrorMessage: String? = null,
    onDismissError: () -> Unit = {},
    onPickLocalFile: () -> Unit,
    onOpenRecentFile: (String) -> Unit = {},
    onClearRecentFiles: () -> Unit = {},
    onRequestNotificationPermission: () -> Unit = {},
    onPickPrivateKeyFile: ((String) -> Unit) -> Unit,
    onShareBitmap: (Bitmap) -> Unit = {},
    onShareTextFile: (filename: String, content: String, mimeType: String) -> Unit = { _, _, _ -> },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val prefs = remember { context.getSharedPreferences("orcaview_cluster_prefs", Context.MODE_PRIVATE) }
    var appLanguage by remember { mutableStateOf(LanguageStore.load(prefs)) }
    val isEnglish = remember(appLanguage) { LanguageStore.resolveIsEnglish(appLanguage) }

    var selectedTab by remember { mutableIntStateOf(0) }

    // 多文档标签页状态
    var docTabs by remember {
        mutableStateOf(listOf(DocumentTab("sample_default", SampleMolecules.defaultDocument())))
    }
    var activeDocIndex by remember { mutableIntStateOf(0) }
    val currentDoc = docTabs.getOrNull(activeDocIndex)?.document ?: docTabs.first().document

    fun upsertDocumentTab(doc: MolecularDocument, switchToTab: Boolean) {
        val logicalId = doc.sourceUri.takeIf { it.isNotBlank() } ?: "${doc.title}_${System.nanoTime()}"
        val existingIdx = docTabs.indexOfFirst { it.id == logicalId || (doc.sourceUri.isNotBlank() && it.document.sourceUri == doc.sourceUri) }
        if (existingIdx >= 0) {
            docTabs = docTabs.toMutableList().also { it[existingIdx] = DocumentTab(logicalId, doc) }
            if (switchToTab) activeDocIndex = existingIdx
        } else {
            val updated = (docTabs + DocumentTab(logicalId, doc)).takeLast(12)
            docTabs = updated
            if (switchToTab) activeDocIndex = updated.lastIndex
        }
    }

    fun closeDocumentTab(index: Int) {
        if (docTabs.size <= 1 || index !in docTabs.indices) return
        val next = docTabs.toMutableList().also { it.removeAt(index) }
        docTabs = next
        activeDocIndex = when {
            activeDocIndex > index -> activeDocIndex - 1
            activeDocIndex >= next.size -> next.lastIndex
            else -> activeDocIndex
        }
    }

    val editor = remember { TouchMoleculeEditor() }
    var editorState by remember { mutableStateOf(editor.snapshot()) }
    var pendingInputSpec by remember { mutableStateOf<Pair<Long, OrcaJobSpec>?>(null) }

    val knownHostsFile = remember { File(context.filesDir, "ssh_known_hosts") }
    var clusterStore by remember { mutableStateOf(ClusterProfileStore.load(prefs)) }
    var trustedHostsCount by remember { mutableIntStateOf(KnownHostsStore.count(knownHostsFile)) }

    val repository = remember {
        RemoteJobRepository(
            cacheDir = context.cacheDir,
            knownHostsFile = knownHostsFile,
            scope = scope,
            onSyncedDocument = { synced -> upsertDocumentTab(synced, switchToTab = false) },
            onForegroundStatus = { title, body -> MonitorForegroundService.updateStatus(context, title, body) },
            onForegroundStop = { MonitorForegroundService.stop(context) },
            onJobAlert = { title, body -> MonitorForegroundService.notifyEvent(context, title, body) },
        ).also { repo ->
            repo.updateProfile(clusterStore.activeProfile)
        }
    }
    val monitorState by repository.state.collectAsState()

    fun commitClusterStore(next: ClusterStoreSnapshot) {
        clusterStore = next
        ClusterProfileStore.save(prefs, next)
        repository.updateProfile(next.activeProfile)
    }

    LaunchedEffect(externalDocumentEvent) {
        val doc = externalDocumentEvent?.second ?: return@LaunchedEffect
        upsertDocumentTab(doc, switchToTab = true)
        selectedTab = 0
        snackbar.showSnackbar(
            trText(
                isEnglish,
                "已载入：${doc.title}（${doc.frames.size} 帧）",
                "Loaded: ${doc.title} (${doc.frames.size} frames)",
            )
        )
    }

    DisposableEffect(repository) {
        onDispose { repository.close() }
    }

    CompositionLocalProvider(LocalIsEnglish provides isEnglish) {
        OrcaViewTheme {
            Scaffold(
                containerColor = OrcaColors.CanvasBg,
                snackbarHost = { SnackbarHost(snackbar) },
                bottomBar = {
                    NavigationBar(containerColor = OrcaColors.CardSurface) {
                        val items = listOf(
                            Triple(0, tr("结构", "Viewer"), Icons.Default.ViewInAr),
                            Triple(1, tr("编辑", "Build"), Icons.Default.Edit),
                            Triple(2, tr("超算监控", "Monitor"), Icons.Default.CloudQueue),
                            Triple(3, tr("集群设置", "Settings"), Icons.Default.Settings),
                        )
                        items.forEach { (idx, label, icon) ->
                            NavigationBarItem(
                                selected = selectedTab == idx,
                                onClick = { selectedTab = idx },
                                icon = { Icon(icon, contentDescription = label) },
                                label = { Text(label) },
                            )
                        }
                    }
                },
            ) { padding ->
                Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                    when (selectedTab) {
                        0 -> ViewerScreen(
                            document = currentDoc,
                            tabs = docTabs,
                            activeTabIndex = activeDocIndex,
                            recentFiles = recentFiles,
                            onSelectDocTab = { idx -> activeDocIndex = idx.coerceIn(0, docTabs.lastIndex) },
                            onCloseDocTab = { idx -> closeDocumentTab(idx) },
                            onOpenRecentFile = onOpenRecentFile,
                            onClearRecentFiles = onClearRecentFiles,
                            isLoadingFile = isLoadingFile,
                            loadingProgress = loadingProgress,
                            loadingStage = loadingStage,
                            onPickLocalFile = onPickLocalFile,
                            onSendToEditor = {
                                val atoms = currentDoc.frames.lastOrNull()?.atoms
                                if (!atoms.isNullOrEmpty()) {
                                    editorState = editor.loadTemplate(currentDoc.title, atoms)
                                    selectedTab = 1
                                }
                            },
                            onRestoreInputToBuilder = { echoText ->
                                val atoms = currentDoc.frames.lastOrNull()?.atoms
                                if (!atoms.isNullOrEmpty()) {
                                    editorState = editor.loadTemplate(currentDoc.title, atoms)
                                }
                                pendingInputSpec = System.nanoTime() to OrcaInputGenerator.parseEchoToSpec(echoText)
                                selectedTab = 1
                            },
                            onShareBitmap = onShareBitmap,
                            onShareTextFile = onShareTextFile,
                        )
                        1 -> EditorScreen(
                            state = editorState,
                            clusterConfigured = monitorState.profile.isConfigured,
                            pendingRestoredSpec = pendingInputSpec,
                            onConsumeRestoredSpec = { pendingInputSpec = null },
                            onTapAtom = { idx -> editorState = editor.onTapAtom(idx) },
                            onSelectTool = { t -> editorState = editor.setTool(t) },
                            onSelectElement = { s -> editorState = editor.setElement(s) },
                            onSaturateH = { editorState = editor.saturateHydrogens() },
                            onCleanGeometry = { editorState = editor.cleanGeometry() },
                            onSymmetrize = { editorState = editor.symmetrize() },
                            onFreezeHeavy = { editorState = editor.freezeHeavyAtoms() },
                            onFreezeByElement = { sym -> editorState = editor.freezeByElement(sym) },
                            onClearFrozen = { editorState = editor.clearFrozenAtoms() },
                            onClearSelection = { editorState = editor.clearSelection() },
                            onSetBondLength = { a, b, len -> editorState = editor.setBondLength(a, b, len) },
                            onSetBondAngle = { a, b, c, deg -> editorState = editor.setBondAngle(a, b, c, deg) },
                            onSetDihedral = { a, b, c, d, deg -> editorState = editor.setDihedralAngle(a, b, c, d, deg) },
                            onSetBondOrder = { a, b, ord -> editorState = editor.setManualBondOrder(a, b, ord) },
                            onAttachGroup = { grp -> editorState = editor.attachFunctionalGroup(grp) },
                            onUndo = { editorState = editor.undo() },
                            onRedo = { editorState = editor.redo() },
                            onLoadTemplate = { n, a -> editorState = editor.loadTemplate(n, a) },
                            onShareTextFile = onShareTextFile,
                            onEnqueueBatchJob = { title, inp, stem, cores, maxcore ->
                                repository.enqueueBatchJob(title, inp, stem, cores, maxcore)
                                scope.launch {
                                    snackbar.showSnackbar(
                                        trText(
                                            isEnglish,
                                            "已加入批量提交队列：$title（共 ${repository.state.value.batchQueue.size} 项）",
                                            "Queued for batch submit: $title (${repository.state.value.batchQueue.size} total)",
                                        )
                                    )
                                }
                            },
                            onSubmitToCluster = { inp, stem, cores, maxcore ->
                                onRequestNotificationPermission()
                                repository.submitToCluster(inp, stem, cores, maxcore) { res ->
                                    scope.launch {
                                        res.onSuccess { job ->
                                            selectedTab = 2
                                            snackbar.showSnackbar(
                                                trText(isEnglish, "已提交作业 #${job.id}，正在实时监控", "Submitted job #${job.id}, live monitoring started")
                                            )
                                        }.onFailure { err ->
                                            snackbar.showSnackbar(
                                                trText(isEnglish, "提交失败：${err.message}", "Submit failed: ${err.message}")
                                            )
                                        }
                                    }
                                }
                            },
                        )
                        2 -> MonitorScreen(
                            state = monitorState,
                            allProfiles = clusterStore.profiles,
                            onSwitchProfile = { profId ->
                                commitClusterStore(clusterStore.copy(activeProfileId = profId))
                            },
                            onRefreshQueue = { repository.refreshQueue() },
                            onBrowseRemoteDir = { path -> repository.listRemoteDirectory(path) },
                            onConvertRemoteGbw = { gbwPath ->
                                repository.convertRemoteGbwAndOpen(gbwPath).map { doc ->
                                    val idx = docTabs.indexOfLast { it.document.sourceUri == doc.sourceUri }
                                    if (idx >= 0) activeDocIndex = idx
                                    selectedTab = 0
                                    scope.launch {
                                        snackbar.showSnackbar(
                                            trText(
                                                isEnglish,
                                                "已转换并载入远端波函数：${doc.title}",
                                                "Converted & loaded remote wavefunction: ${doc.title}",
                                            )
                                        )
                                    }
                                    doc.title
                                }
                            },
                            onStartMonitorPath = { path, job ->
                                onRequestNotificationPermission()
                                repository.startMonitoring(path, job)
                            },
                            onStartDemo = { repository.startDemoStream() },
                            onTogglePause = { repository.togglePause() },
                            onPullNow = { repository.pullNow() },
                            onSetPollInterval = { sec -> repository.setPollInterval(sec) },
                            onToggleLiveSync = { en -> repository.setLiveSyncToViewer(en) },
                            onRunBatchQueue = {
                                onRequestNotificationPermission()
                                repository.runBatchQueue()
                            },
                            onTogglePauseBatch = { repository.togglePauseBatchQueue() },
                            onRemoveBatchItem = { id -> repository.removeBatchJob(id) },
                            onMoveBatchItem = { id, d -> repository.moveBatchJob(id, d) },
                            onClearFinishedBatch = { repository.clearFinishedBatchJobs() },
                            onOpenInViewer = {
                                repository.pushMirrorToViewer()
                                val sshIdx = docTabs.indexOfLast { it.document.sourceUri.startsWith("ssh://") }
                                if (sshIdx >= 0) activeDocIndex = sshIdx
                                selectedTab = 0
                            },
                        )
                        else -> ClusterSettingsScreen(
                            profiles = clusterStore.profiles,
                            activeProfileId = clusterStore.activeProfileId,
                            appLanguage = appLanguage,
                            onChangeLanguage = { lang ->
                                appLanguage = lang
                                LanguageStore.save(prefs, lang)
                            },
                            knownHostsFile = knownHostsFile,
                            trustedHostsCount = trustedHostsCount,
                            onSelectProfile = { id ->
                                commitClusterStore(clusterStore.copy(activeProfileId = id))
                            },
                            onAddProfile = {
                                val newProf = ClusterProfileStore.newEmptyProfile(clusterStore.profiles.size + 1)
                                commitClusterStore(
                                    ClusterStoreSnapshot(
                                        profiles = clusterStore.profiles + newProf,
                                        activeProfileId = newProf.id,
                                    )
                                )
                            },
                            onDeleteProfile = { id ->
                                if (clusterStore.profiles.size > 1) {
                                    val rest = clusterStore.profiles.filterNot { it.id == id }
                                    commitClusterStore(ClusterStoreSnapshot(rest, rest.first().id))
                                }
                            },
                            onSaveProfile = { prof ->
                                val updated = clusterStore.profiles.map { if (it.id == prof.id) prof else it }
                                    .ifEmpty { listOf(prof) }
                                commitClusterStore(ClusterStoreSnapshot(updated, prof.id))
                            },
                            onClearTrustedHosts = {
                                KnownHostsStore.clearAll(knownHostsFile)
                                trustedHostsCount = 0
                            },
                            onHostKeyTrusted = {
                                trustedHostsCount = KnownHostsStore.count(knownHostsFile)
                            },
                            onPickPrivateKeyFile = onPickPrivateKeyFile,
                        )
                    }
                }
            }

            if (loadErrorMessage != null) {
                AlertDialog(
                    onDismissRequest = onDismissError,
                    title = { Text(tr("文件打开提示", "File Open Notice")) },
                    text = { Text(loadErrorMessage) },
                    confirmButton = {
                        TextButton(onClick = onDismissError) { Text(tr("知道了", "OK")) }
                    },
                )
            }

            val hkPrompt = monitorState.pendingHostKeyPrompt
            if (hkPrompt != null) {
                AlertDialog(
                    onDismissRequest = { repository.dismissHostKeyPrompt() },
                    title = {
                        Text(
                            text = if (hkPrompt.isMismatch) {
                                tr("警告：SSH 主机指纹已变更", "Warning: SSH Host Key Changed")
                            } else {
                                tr("确认 SSH 主机指纹", "Verify SSH Host Fingerprint")
                            },
                            color = if (hkPrompt.isMismatch) OrcaColors.Crimson else OrcaColors.TextPrimary,
                        )
                    },
                    text = {
                        Column {
                            Text(
                                text = if (hkPrompt.isMismatch) {
                                    tr(
                                        "远端服务器 ${hkPrompt.host}:${hkPrompt.port} 返回的主机密钥与本机记录不一致，请确认后再决定是否继续。",
                                        "The host key presented by ${hkPrompt.host}:${hkPrompt.port} differs from the stored key. Verify before continuing.",
                                    )
                                } else {
                                    tr(
                                        "首次连接 ${hkPrompt.host}:${hkPrompt.port}，请核对服务器公钥指纹并信任：",
                                        "First connection to ${hkPrompt.host}:${hkPrompt.port}. Verify the host key fingerprint:",
                                    )
                                },
                                fontSize = 12.5.sp,
                                color = OrcaColors.TextSecondary,
                            )
                            Text(
                                text = "\n${tr("算法", "Type")}: ${hkPrompt.keyType}\n${tr("指纹", "SHA256")}: ${hkPrompt.fingerprintSha256}",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.5.sp,
                                color = OrcaColors.TextPrimary,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                            if (hkPrompt.isMismatch && hkPrompt.previousFingerprint.isNotEmpty()) {
                                Text(
                                    text = "${tr("历史指纹", "Previous")}: ${hkPrompt.previousFingerprint}",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = OrcaColors.Crimson,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { repository.dismissHostKeyPrompt() }) { Text(tr("取消连接", "Cancel")) }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            repository.acceptPendingHostKey()
                            trustedHostsCount = KnownHostsStore.count(knownHostsFile)
                        }) {
                            Text(if (hkPrompt.isMismatch) tr("覆盖并信任", "Replace & Trust") else tr("信任并继续", "Trust & Connect"))
                        }
                    },
                )
            }
        }
    }
}
