package com.orcaview.android.ui.screens

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orcaview.android.DocumentTab
import com.orcaview.android.core.Atom
import com.orcaview.android.core.BondPerceiver
import com.orcaview.android.core.DocumentExporter
import com.orcaview.android.core.EspColormap
import com.orcaview.android.core.GeometryMeasure
import com.orcaview.android.core.IsosurfaceEngine
import com.orcaview.android.core.IsosurfaceMesh
import com.orcaview.android.core.LocalIsEnglish
import com.orcaview.android.core.MolecularDocument
import com.orcaview.android.core.MoleculeComparator
import com.orcaview.android.core.RecentFileEntry
import com.orcaview.android.core.SpinMatching
import com.orcaview.android.core.SymmetryAnalyzer
import com.orcaview.android.core.tr
import com.orcaview.android.render.AtomColorMode
import com.orcaview.android.render.CanvasBackground
import com.orcaview.android.render.MoleculeRenderStyle
import com.orcaview.android.render.MoleculeViewport
import com.orcaview.android.ui.charts.BroadenedSpectrumCard
import com.orcaview.android.ui.charts.EnergyCurveCard
import com.orcaview.android.ui.charts.IrSpectrumCard
import com.orcaview.android.ui.charts.MdCurveCards
import com.orcaview.android.ui.charts.ModuleMemoryCard
import com.orcaview.android.ui.charts.OptConvergenceSummaryCards
import com.orcaview.android.ui.charts.OrbitalLevelLadderCard
import com.orcaview.android.ui.charts.ReactionPathCard
import com.orcaview.android.ui.charts.SpinContaminationCard
import com.orcaview.android.ui.charts.UvVisSpectrumCard
import com.orcaview.android.ui.theme.OrcaColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 沉浸式全屏三维查看与完整量子化学分析页：
 * - 默认 3D 画布占据绝大部分屏幕，顶部极简浮动胶囊，底部三档可展开结果抽屉（收起 / 半屏 / 展开）；
 * - 完整覆盖优化曲线、振动 3D 动画、IR/Raman/UV-Vis/ECD/NMR 光谱、分子轨道与 Molden/Cube 3D 等值面、
 *   电荷与 Mayer 键级、热化学、输入回显、计算详情与 PNG 截图导出。
 */
@Composable
fun ViewerScreen(
    document: MolecularDocument,
    tabs: List<DocumentTab> = emptyList(),
    activeTabIndex: Int = 0,
    recentFiles: List<RecentFileEntry> = emptyList(),
    onSelectDocTab: (Int) -> Unit = {},
    onCloseDocTab: (Int) -> Unit = {},
    onOpenRecentFile: (String) -> Unit = {},
    onClearRecentFiles: () -> Unit = {},
    isLoadingFile: Boolean = false,
    loadingProgress: Int = 0,
    loadingStage: String = "",
    onPickLocalFile: () -> Unit,
    onSendToEditor: () -> Unit,
    onRestoreInputToBuilder: (String) -> Unit = {},
    onShareBitmap: (Bitmap) -> Unit,
    onShareTextFile: (filename: String, content: String, mimeType: String) -> Unit = { _, _, _ -> },
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var frameIdx by remember(document.title, document.frames.size) {
        mutableIntStateOf((document.frames.lastIndex).coerceAtLeast(0))
    }
    var style by remember { mutableStateOf(MoleculeRenderStyle.BALL_AND_STICK) }
    var bg by remember { mutableStateOf(CanvasBackground.MIST) }
    var colorMode by remember { mutableStateOf(AtomColorMode.CPK) }
    var chargeSource by remember { mutableIntStateOf(0) } // 0=Mulliken, 1=Löwdin, 2=Hirshfeld
    var showLabels by remember { mutableStateOf(false) }
    var showDipoleArrow by remember { mutableStateOf(false) }
    var showVibArrows by remember { mutableStateOf(false) }
    var showAppearanceBar by remember { mutableStateOf(false) }
    var showRecentDialog by remember { mutableStateOf(false) }
    var showCompareDialog by remember { mutableStateOf(false) }
    var showUnitCellBox by remember(document.title) { mutableStateOf(document.unitCell != null) }
    var supercell222 by remember(document.title) { mutableStateOf(false) }
    var activeJobSegmentIdx by remember(document.title) { mutableIntStateOf(0) }
    var surfaceMode by remember(document.title) { mutableStateOf("") } // "", "VDW", "SAS", "MO"

    var pickedAtoms by remember(document.title) { mutableStateOf<List<Int>>(emptyList()) }
    var cameraPreset by remember { mutableStateOf(0 to "") }
    var captureTrigger by remember { mutableIntStateOf(0) }
    var isPlayingTraj by remember(document.title) { mutableStateOf(false) }

    // 简正振动 3D 动画状态
    var activeVibModeIdx by remember(document.title) { mutableStateOf<Int?>(null) }
    var vibPhase by remember { mutableFloatStateOf(0f) }
    var vibAmp by remember { mutableFloatStateOf(0.55f) }

    // Molden / Cube 三维等值面与 ESP 色带/透明度状态（对齐 1.1.3）
    val isEn = LocalIsEnglish.current
    var isoMesh by remember(document.title) { mutableStateOf<IsosurfaceMesh?>(null) }
    var activeMoIdx by remember(document.title) { mutableStateOf<Int?>(null) }
    var isoValue by remember { mutableFloatStateOf(0.04f) }
    var espColormap by remember { mutableStateOf(EspColormap.RWB) }
    var surfaceAlpha by remember { mutableFloatStateOf(0.58f) }
    var isoBusy by remember { mutableStateOf(false) }

    // 底部抽屉展开档位：0 = 收起（全屏 3D）, 1 = 半屏分析, 2 = 大屏表格/曲线
    var sheetMode by remember { mutableIntStateOf(0) }
    var resultTab by remember(document.title) {
        mutableIntStateOf(
            when {
                document.moldenWavefunction != null || document.cubeGrid != null -> 3
                document.vibrationalModes.isNotEmpty() && document.frames.size <= 1 -> 1
                document.uvVisPeaks.isNotEmpty() || document.nmrShifts.isNotEmpty() -> 2
                else -> 0
            }
        )
    }

    val currentFrame = document.frames.getOrNull(frameIdx.coerceIn(0, (document.frames.size - 1).coerceAtLeast(0)))
    val displayAtoms = remember(currentFrame, document.unitCell, supercell222) {
        val base = currentFrame?.atoms.orEmpty()
        val cell = document.unitCell
        if (supercell222 && cell != null && base.isNotEmpty() && base.size <= 120) {
            cell.expandSupercell(base, 2, 2, 2)
        } else base
    }
    val displayBonds = remember(displayAtoms, currentFrame, supercell222) {
        if (!supercell222 && currentFrame != null) currentFrame.bonds else BondPerceiver.perceive(displayAtoms)
    }
    val activeCharges = remember(document, chargeSource) {
        when (chargeSource) {
            1 -> document.loewdinCharges.ifEmpty { document.mullikenCharges }
            2 -> document.hirshfeldCharges.ifEmpty { document.mullikenCharges }
            else -> document.mullikenCharges.ifEmpty { document.loewdinCharges }.ifEmpty { document.hirshfeldCharges }
        }
    }
    val activeDisplacements = remember(document, activeVibModeIdx) {
        activeVibModeIdx?.let { idx -> document.vibrationalModes.find { it.index == idx }?.displacements }.orEmpty()
    }

    // Cube 文件自动生成默认等值面
    LaunchedEffect(document.cubeGrid, isoValue) {
        val cube = document.cubeGrid ?: return@LaunchedEffect
        isoBusy = true
        isoMesh = withContext(Dispatchers.Default) { IsosurfaceEngine.buildFromCube(cube, isoValue) }
        isoBusy = false
    }

    // 多帧轨迹播放
    LaunchedEffect(isPlayingTraj, document.frames.size) {
        while (isPlayingTraj && document.frames.size > 1) {
            delay(450L)
            frameIdx = (frameIdx + 1) % document.frames.size
        }
    }

    // 振动模态 3D 动画循环（~30 fps 丝滑节能）
    LaunchedEffect(activeVibModeIdx, activeDisplacements) {
        if (activeVibModeIdx == null || activeDisplacements.isEmpty()) {
            vibPhase = 0f
            return@LaunchedEffect
        }
        while (true) {
            vibPhase = (vibPhase + 0.24f) % (2f * Math.PI.toFloat())
            delay(33L)
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(OrcaColors.CanvasBg)) {
        // 1. 底层全屏 3D 画布
        val viewportBottomPadding = when (sheetMode) {
            0 -> 58.dp
            1 -> 280.dp
            else -> 420.dp
        }
        Box(modifier = Modifier.fillMaxSize().padding(bottom = viewportBottomPadding)) {
            if (currentFrame != null) {
                MoleculeViewport(
                    atoms = displayAtoms,
                    bonds = displayBonds,
                    selectedIndices = pickedAtoms.toSet(),
                    renderStyle = style,
                    background = bg,
                    colorMode = colorMode,
                    atomicCharges = activeCharges,
                    vibDisplacements = activeDisplacements,
                    vibPhase = vibPhase,
                    vibAmplitude = vibAmp,
                    showVibArrows = showVibArrows,
                    dipoleVectorAu = document.dipoleVectorAu,
                    showDipoleArrow = showDipoleArrow,
                    unitCell = document.unitCell,
                    showUnitCellBox = showUnitCellBox,
                    isosurfaceMesh = isoMesh,
                    isoAlpha = surfaceAlpha,
                    showAtomLabels = showLabels,
                    autoFitKey = document.title,
                    cameraPresetTrigger = cameraPreset,
                    captureTrigger = captureTrigger,
                    onCapturedBitmap = onShareBitmap,
                    onAtomTapped = { idx ->
                        pickedAtoms = when {
                            idx == null -> emptyList()
                            idx in pickedAtoms -> pickedAtoms - idx
                            pickedAtoms.size >= 4 -> listOf(idx)
                            else -> pickedAtoms + idx
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("未包含三维分子坐标", color = OrcaColors.TextSecondary, fontWeight = FontWeight.SemiBold)
                        OutlinedButton(onClick = onPickLocalFile) { Text("打开 .out / .xyz / .molden / .cube / .hess") }
                    }
                }
            }

            // 顶部极简浮动胶囊栏（含多文档标签条，不挤压 3D 视野）
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (tabs.size > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        tabs.forEachIndexed { idx, tab ->
                            val selected = idx == activeTabIndex
                            Surface(
                                onClick = { onSelectDocTab(idx) },
                                shape = RoundedCornerShape(16.dp),
                                color = if (selected) OrcaColors.Cobalt else OrcaColors.CardSurface.copy(alpha = 0.92f),
                                border = BorderStroke(1.dp, if (selected) OrcaColors.Cobalt else OrcaColors.Border),
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = tab.document.title.take(18),
                                        fontSize = 11.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) Color.White else OrcaColors.TextPrimary,
                                        maxLines = 1,
                                    )
                                    IconButton(
                                        onClick = { onCloseDocTab(idx) },
                                        modifier = Modifier.size(18.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = "关闭标签",
                                            tint = if (selected) Color.White.copy(alpha = 0.85f) else OrcaColors.TextMuted,
                                            modifier = Modifier.size(13.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = OrcaColors.CardSurface.copy(alpha = 0.94f),
                    border = BorderStroke(1.dp, OrcaColors.Border),
                    shadowElevation = 2.dp,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = document.title,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = OrcaColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = buildList {
                                currentFrame?.let { add("${it.formula()} · ${it.atoms.size} 原子") }
                                if (document.orcaVersion.isNotEmpty()) add("ORCA ${document.orcaVersion}")
                                document.finalEnergyEh?.let { add(String.format("%.4f Eh", it)) }
                            }.joinToString(" · ")
                            Text(sub.ifEmpty { "点击右侧打开文件" }, fontSize = 11.sp, color = OrcaColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { showAppearanceBar = !showAppearanceBar }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.Tune, contentDescription = "显示外观", tint = if (showAppearanceBar) OrcaColors.Cobalt else OrcaColors.TextSecondary)
                        }
                        IconButton(onClick = { cameraPreset = (cameraPreset.first + 1) to "FIT" }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.CenterFocusStrong, contentDescription = "视角居中", tint = OrcaColors.TextSecondary)
                        }
                        IconButton(onClick = { captureTrigger++ }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.CameraAlt, contentDescription = tr("截图分享", "Snapshot"), tint = OrcaColors.TextSecondary)
                        }
                        if (recentFiles.isNotEmpty()) {
                            IconButton(onClick = { showRecentDialog = true }, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Default.History, contentDescription = tr("最近文件", "Recent"), tint = OrcaColors.TextSecondary)
                            }
                        }
                        if (tabs.size >= 2 || document.frames.size >= 2) {
                            IconButton(onClick = { showCompareDialog = true }, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.AutoMirrored.Filled.CompareArrows, contentDescription = tr("RMSD 对比", "Compare RMSD"), tint = OrcaColors.TextSecondary)
                            }
                        }
                        IconButton(onClick = onPickLocalFile, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.FolderOpen, contentDescription = tr("打开文件", "Open File"), tint = OrcaColors.Cobalt)
                        }
                    }
                }

                // 展开式外观与视角快速条
                AnimatedVisibility(visible = showAppearanceBar) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = OrcaColors.CardSurface.copy(alpha = 0.96f),
                        border = BorderStroke(1.dp, OrcaColors.Border),
                    ) {
                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                MoleculeRenderStyle.entries.forEach { st ->
                                    FilterChip(selected = style == st, onClick = { style = st }, label = { Text(st.labelZh, fontSize = 11.5.sp) })
                                }
                                CanvasBackground.entries.forEach { b ->
                                    FilterChip(selected = bg == b, onClick = { bg = b }, label = { Text("背景:${b.labelZh}", fontSize = 11.5.sp) })
                                }
                            }
                            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(selected = showLabels, onClick = { showLabels = !showLabels }, label = { Text("原子标号", fontSize = 11.5.sp) })
                                if (activeCharges.isNotEmpty()) {
                                    FilterChip(
                                        selected = colorMode == AtomColorMode.CHARGE,
                                        onClick = { colorMode = if (colorMode == AtomColorMode.CHARGE) AtomColorMode.CPK else AtomColorMode.CHARGE },
                                        label = { Text("电荷着色", fontSize = 11.5.sp) },
                                    )
                                }
                                if (document.dipoleVectorAu != null) {
                                    FilterChip(selected = showDipoleArrow, onClick = { showDipoleArrow = !showDipoleArrow }, label = { Text("偶极矩箭头", fontSize = 11.5.sp) })
                                }
                                if (activeDisplacements.isNotEmpty()) {
                                    FilterChip(selected = showVibArrows, onClick = { showVibArrows = !showVibArrows }, label = { Text("振动箭头", fontSize = 11.5.sp) })
                                }
                                if (currentFrame != null) {
                                    FilterChip(
                                        selected = surfaceMode == "VDW",
                                        onClick = {
                                            if (surfaceMode == "VDW") {
                                                surfaceMode = ""; isoMesh = null
                                            } else {
                                                surfaceMode = "VDW"; activeMoIdx = null
                                                scope.launch {
                                                    isoBusy = true
                                                    isoMesh = withContext(Dispatchers.Default) {
                                                        IsosurfaceEngine.buildVdwEspSurface(
                                                            currentFrame.atoms,
                                                            activeCharges,
                                                            probeRadiusAng = 0.0,
                                                            colormap = espColormap,
                                                            wavefunction = document.moldenWavefunction,
                                                        )
                                                    }
                                                    isoBusy = false
                                                }
                                            }
                                        },
                                        label = {
                                            Text(
                                                if (document.moldenWavefunction != null) tr("Molden ESP", "Molden ESP")
                                                else tr("VdW+ESP表面", "VdW+ESP"),
                                                fontSize = 11.5.sp,
                                            )
                                        },
                                    )
                                    FilterChip(
                                        selected = surfaceMode == "SAS",
                                        onClick = {
                                            if (surfaceMode == "SAS") {
                                                surfaceMode = ""; isoMesh = null
                                            } else {
                                                surfaceMode = "SAS"; activeMoIdx = null
                                                scope.launch {
                                                    isoBusy = true
                                                    isoMesh = withContext(Dispatchers.Default) {
                                                        IsosurfaceEngine.buildVdwEspSurface(
                                                            currentFrame.atoms,
                                                            activeCharges,
                                                            probeRadiusAng = 1.4,
                                                            colormap = espColormap,
                                                            wavefunction = document.moldenWavefunction,
                                                        )
                                                    }
                                                    isoBusy = false
                                                }
                                            }
                                        },
                                        label = { Text(tr("溶剂表面 SAS", "SAS Surface"), fontSize = 11.5.sp) },
                                    )
                                }
                                if (document.unitCell != null) {
                                    FilterChip(selected = showUnitCellBox, onClick = { showUnitCellBox = !showUnitCellBox }, label = { Text(tr("晶胞框", "Unit Cell"), fontSize = 11.5.sp) })
                                    FilterChip(selected = supercell222, onClick = { supercell222 = !supercell222 }, label = { Text(tr("2×2×2 超胞", "2×2×2 Supercell"), fontSize = 11.5.sp) })
                                }
                                listOf("X", "Y", "Z").forEach { ax ->
                                    OutlinedButton(onClick = { cameraPreset = (cameraPreset.first + 1) to ax }) {
                                        Text("${ax}轴", fontSize = 11.sp)
                                    }
                                }
                                OutlinedButton(onClick = onSendToEditor) {
                                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("送入编辑", fontSize = 11.sp)
                                }
                                if (currentFrame != null) {
                                    OutlinedButton(onClick = {
                                        val stem = DocumentExporter.sanitizeStem(document.title)
                                        onShareTextFile("$stem.xyz", DocumentExporter.toXyz(currentFrame.atoms, document.title), "chemical/x-xyz")
                                    }) {
                                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(tr("导出 .xyz", "Export .xyz"), fontSize = 11.sp)
                                    }
                                }
                            }
                            if (isoMesh != null) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (surfaceMode == "VDW" || surfaceMode == "SAS") {
                                        Text(tr("ESP 色带:", "Colormap:"), fontSize = 11.sp, color = OrcaColors.TextSecondary)
                                        EspColormap.entries.forEach { cmap ->
                                            FilterChip(
                                                selected = espColormap == cmap,
                                                onClick = {
                                                    espColormap = cmap
                                                    if (currentFrame != null) {
                                                        val probe = if (surfaceMode == "SAS") 1.4 else 0.0
                                                        scope.launch {
                                                            isoBusy = true
                                                            isoMesh = withContext(Dispatchers.Default) {
                                                                IsosurfaceEngine.buildVdwEspSurface(
                                                                    currentFrame.atoms,
                                                                    activeCharges,
                                                                    probeRadiusAng = probe,
                                                                    colormap = cmap,
                                                                    wavefunction = document.moldenWavefunction,
                                                                )
                                                            }
                                                            isoBusy = false
                                                        }
                                                    }
                                                },
                                                label = { Text(if (isEn) cmap.labelEn else cmap.labelZh, fontSize = 10.5.sp) },
                                            )
                                        }
                                    }
                                    Text(tr("不透明度 ${(surfaceAlpha * 100).toInt()}%", "Opacity ${(surfaceAlpha * 100).toInt()}%"), fontSize = 11.sp, color = OrcaColors.TextSecondary)
                                    Slider(
                                        value = surfaceAlpha,
                                        onValueChange = { surfaceAlpha = it },
                                        valueRange = 0.25f..0.90f,
                                        modifier = Modifier.width(120.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                // $new_job 多任务串联分段切换条
                if (document.jobSegments.size > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        document.jobSegments.forEachIndexed { idx, seg ->
                            FilterChip(
                                selected = activeJobSegmentIdx == idx,
                                onClick = {
                                    activeJobSegmentIdx = idx
                                    if (seg.frameEndIndex in document.frames.indices) {
                                        frameIdx = seg.frameEndIndex
                                    }
                                },
                                label = { Text("${seg.title} (${seg.route.take(18).ifEmpty { "Job" }})", fontSize = 11.sp) },
                            )
                        }
                    }
                }

                // 悬浮几何测量条
                if (pickedAtoms.isNotEmpty() && currentFrame != null) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = OrcaColors.CardSurface.copy(alpha = 0.94f),
                        border = BorderStroke(1.dp, OrcaColors.Cobalt),
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    ) {
                        Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = formatMeasurement(pickedAtoms, currentFrame.atoms),
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                color = OrcaColors.TextPrimary,
                            )
                            TextButton(onClick = { pickedAtoms = emptyList() }) { Text("清除", fontSize = 11.sp) }
                        }
                    }
                }

                // 正在播放振动动画或加载大文件提示条
                if (activeVibModeIdx != null) {
                    val mode = document.vibrationalModes.find { it.index == activeVibModeIdx }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = OrcaColors.CobaltSoft.copy(alpha = 0.95f),
                        border = BorderStroke(1.dp, OrcaColors.Cobalt),
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    ) {
                        Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("振动动画 #${mode?.index}: ${String.format("%.1f cm⁻¹", mode?.frequencyCm1 ?: 0.0)}", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = OrcaColors.Cobalt)
                            TextButton(onClick = { activeVibModeIdx = null }) { Text("停止", fontSize = 11.sp, color = OrcaColors.Crimson) }
                        }
                    }
                }
            }

            // 悬浮帧播放条（仅多帧轨迹显示）
            if (document.frames.size > 1) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = OrcaColors.CardSurface.copy(alpha = 0.92f),
                    border = BorderStroke(1.dp, OrcaColors.Border),
                ) {
                    Row(modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { isPlayingTraj = !isPlayingTraj }, modifier = Modifier.size(34.dp)) {
                            Icon(if (isPlayingTraj) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "播放", tint = OrcaColors.Cobalt)
                        }
                        Text("${frameIdx + 1}/${document.frames.size}", fontSize = 12.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                        Slider(
                            value = frameIdx.toFloat(),
                            onValueChange = { isPlayingTraj = false; frameIdx = it.toInt().coerceIn(0, document.frames.lastIndex) },
                            valueRange = 0f..document.frames.lastIndex.toFloat(),
                            modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                        )
                    }
                }
            }

            // 后台大文件解析进度遮罩
            if (isLoadingFile || isoBusy) {
                Surface(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = OrcaColors.CardSurface.copy(alpha = 0.96f),
                    border = BorderStroke(1.dp, OrcaColors.Border),
                    shadowElevation = 6.dp,
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp).width(240.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), color = OrcaColors.Cobalt)
                        Text(
                            text = if (isoBusy) "正在计算三维等值面网格…" else loadingStage.ifEmpty { "正在后台流式解析文件…" },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = OrcaColors.TextPrimary,
                        )
                        if (isLoadingFile && loadingProgress > 0) {
                            LinearProgressIndicator(progress = { loadingProgress / 100f }, modifier = Modifier.fillMaxWidth())
                            Text("$loadingProgress%", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = OrcaColors.TextSecondary)
                        }
                    }
                }
            }
        }

        // 2. 底部三档可展开结果分析抽屉（收起时仅占 58dp，绝不挤占 3D 视图！）
        val sheetHeightMod = when (sheetMode) {
            0 -> Modifier.height(58.dp)
            1 -> Modifier.height(280.dp)
            else -> Modifier.fillMaxHeight(0.76f)
        }
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .then(sheetHeightMod),
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
            color = OrcaColors.CardSurface,
            border = BorderStroke(1.dp, OrcaColors.Border),
            shadowElevation = 8.dp,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // 抽屉把手条（点击循环切换：收起 -> 半屏 -> 大屏 -> 收起）
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { sheetMode = (sheetMode + 1) % 3 }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val badges = buildList {
                        if (document.frames.size > 1) add("${document.frames.size}帧")
                        if (document.vibrationalModes.isNotEmpty()) add("${document.vibrationalModes.size}频率")
                        if (document.orbitals.isNotEmpty()) add("${document.orbitals.size}轨道")
                        if (document.uvVisPeaks.isNotEmpty()) add("UV-Vis")
                        if (document.thermochemistry != null) add("热化学")
                    }.joinToString(" · ")
                    Text(
                        text = if (badges.isNotEmpty()) "分析结果（$badges）" else "计算分析与详情",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = OrcaColors.TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = when (sheetMode) { 0 -> "展开"; 1 -> "全屏"; else -> "收起" },
                        fontSize = 12.sp,
                        color = OrcaColors.Cobalt,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Icon(
                        if (sheetMode == 2) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                        contentDescription = null,
                        tint = OrcaColors.Cobalt,
                    )
                }

                if (sheetMode > 0) {
                    val tabTitles = listOf(
                        tr("优化/路径", "Opt/Path"),
                        tr("振动动画", "Vibrations"),
                        tr("光谱", "Spectra"),
                        tr("轨道/表面", "Orbitals"),
                        tr("电荷/键级", "Charges"),
                        tr("热化学", "Thermo"),
                        tr("输入回显", "Input"),
                        tr("详情", "Details"),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 10.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        tabTitles.forEachIndexed { idx, label ->
                            FilterChip(
                                selected = resultTab == idx,
                                onClick = { resultTab = idx },
                                label = { Text(label, fontSize = 11.5.sp) },
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        when (resultTab) {
                            0 -> OptTabContent(document, frameIdx) { clicked ->
                                if (clicked in document.frames.indices) frameIdx = clicked
                            }
                            1 -> VibrationTabContent(
                                doc = document,
                                activeModeIdx = activeVibModeIdx,
                                amplitude = vibAmp,
                                onAmpChange = { vibAmp = it },
                                onSelectMode = { idx -> activeVibModeIdx = if (activeVibModeIdx == idx) null else idx },
                                onExportCsv = {
                                    val stem = DocumentExporter.sanitizeStem(document.title)
                                    onShareTextFile("${stem}_frequencies.csv", DocumentExporter.frequenciesToCsv(document), "text/csv")
                                },
                            )
                            2 -> SpectraTabContent(
                                doc = document,
                                onPlayVibMode = { modeIdx -> activeVibModeIdx = modeIdx },
                            )
                            3 -> OrbitalsTabContent(
                                doc = document,
                                activeMoIdx = activeMoIdx,
                                isoValue = isoValue,
                                onIsoChange = { v ->
                                    isoValue = v
                                    val wf = document.moldenWavefunction
                                    val mo = activeMoIdx
                                    if (wf != null && mo != null) {
                                        scope.launch {
                                            isoBusy = true
                                            isoMesh = withContext(Dispatchers.Default) {
                                                IsosurfaceEngine.buildFromMolden(wf, mo, isovalue = v)
                                            }
                                            isoBusy = false
                                        }
                                    }
                                },
                                onRenderMo = { moIdx ->
                                    val wf = document.moldenWavefunction ?: return@OrbitalsTabContent
                                    if (activeMoIdx == moIdx) {
                                        activeMoIdx = null
                                        surfaceMode = ""
                                        isoMesh = null
                                    } else {
                                        activeMoIdx = moIdx
                                        surfaceMode = "MO"
                                        scope.launch {
                                            isoBusy = true
                                            isoMesh = withContext(Dispatchers.Default) {
                                                IsosurfaceEngine.buildFromMolden(wf, moIdx, isovalue = isoValue)
                                            }
                                            isoBusy = false
                                        }
                                    }
                                },
                                onExportCsv = {
                                    val stem = DocumentExporter.sanitizeStem(document.title)
                                    onShareTextFile("${stem}_orbitals.csv", DocumentExporter.orbitalsToCsv(document), "text/csv")
                                },
                            )
                            4 -> ChargesTabContent(
                                doc = document,
                                chargeSource = chargeSource,
                                onChangeSource = { chargeSource = it },
                                isChargeColorActive = colorMode == AtomColorMode.CHARGE,
                                onToggleChargeColor = {
                                    colorMode = if (colorMode == AtomColorMode.CHARGE) AtomColorMode.CPK else AtomColorMode.CHARGE
                                },
                                onExportChargesCsv = {
                                    val stem = DocumentExporter.sanitizeStem(document.title)
                                    onShareTextFile("${stem}_charges.csv", DocumentExporter.chargesToCsv(document), "text/csv")
                                },
                                onExportBondsCsv = {
                                    val stem = DocumentExporter.sanitizeStem(document.title)
                                    onShareTextFile("${stem}_bond_orders.csv", DocumentExporter.bondOrdersToCsv(document), "text/csv")
                                },
                            )
                            5 -> ThermoTabContent(
                                doc = document,
                                onExportCsv = {
                                    val stem = DocumentExporter.sanitizeStem(document.title)
                                    onShareTextFile("${stem}_thermochemistry.csv", DocumentExporter.thermoToCsv(document), "text/csv")
                                },
                            )
                            6 -> InputEchoTabContent(
                                echo = document.inputEcho,
                                onCopy = { clipboard.setText(AnnotatedString(document.inputEcho)) },
                                onShareInp = {
                                    val stem = DocumentExporter.sanitizeStem(document.title)
                                    onShareTextFile("$stem.inp", document.inputEcho, "text/plain")
                                },
                                onRestoreToBuilder = { onRestoreInputToBuilder(document.inputEcho) },
                            )
                            else -> DetailsTabContent(document, currentFrame)
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                }
            }
        }
    }

    if (showRecentDialog) {
        AlertDialog(
            onDismissRequest = { showRecentDialog = false },
            title = { Text(tr("最近打开的文件", "Recent Files"), fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    if (recentFiles.isEmpty()) {
                        Text(tr("暂无最近打开记录。", "No recent files yet."), fontSize = 12.sp, color = OrcaColors.TextMuted)
                    } else {
                        recentFiles.forEach { rec ->
                            Surface(
                                onClick = {
                                    showRecentDialog = false
                                    onOpenRecentFile(rec.uriString)
                                },
                                shape = RoundedCornerShape(8.dp),
                                color = OrcaColors.SubtleSurface,
                                border = BorderStroke(1.dp, OrcaColors.Border),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(rec.displayName, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (rec.sizeBytes > 0) {
                                        Text(String.format("%.1f KB", rec.sizeBytes / 1024.0), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = OrcaColors.TextMuted)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            dismissButton = {
                if (recentFiles.isNotEmpty()) {
                    TextButton(onClick = { onClearRecentFiles(); showRecentDialog = false }) {
                        Text(tr("清空记录", "Clear"), color = OrcaColors.Crimson)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showRecentDialog = false }) { Text(tr("关闭", "Close")) }
            },
        )
    }

    if (showCompareDialog) {
        RmsdCompareDialog(
            document = document,
            tabs = tabs,
            activeTabIndex = activeTabIndex,
            onDismiss = { showCompareDialog = false },
        )
    }
}

@Composable
private fun RmsdCompareDialog(
    document: MolecularDocument,
    tabs: List<DocumentTab>,
    activeTabIndex: Int,
    onDismiss: () -> Unit,
) {
    var heavyOnly by remember { mutableStateOf(false) }
    val otherTabs = tabs.filterIndexed { idx, _ -> idx != activeTabIndex && tabs[idx].document.frames.isNotEmpty() }
    var compareTargetIdx by remember { mutableIntStateOf(0) } // 0 = 首末帧对比（若无其他标签）或第1个其他标签

    val refAtoms = document.frames.lastOrNull()?.atoms.orEmpty()
    val (targetLabel, targetAtoms) = if (otherTabs.isNotEmpty() && compareTargetIdx in otherTabs.indices) {
        otherTabs[compareTargetIdx].document.title to otherTabs[compareTargetIdx].document.frames.last().atoms
    } else if (document.frames.size >= 2) {
        tr("首帧（优化起点）", "First Frame (Initial)") to document.frames.first().atoms
    } else {
        "" to emptyList()
    }
    val rmsd = remember(refAtoms, targetAtoms, heavyOnly) {
        MoleculeComparator.compare(refAtoms, targetAtoms, heavyOnly)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Kabsch 结构叠合与 RMSD 对比", "Kabsch Alignment & RMSD"), fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (otherTabs.isNotEmpty()) {
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        otherTabs.forEachIndexed { idx, t ->
                            FilterChip(selected = compareTargetIdx == idx, onClick = { compareTargetIdx = idx }, label = { Text(t.document.title.take(16), fontSize = 11.sp) })
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = !heavyOnly, onClick = { heavyOnly = false }, label = { Text(tr("全原子对齐", "All Atoms"), fontSize = 11.5.sp) })
                    FilterChip(selected = heavyOnly, onClick = { heavyOnly = true }, label = { Text(tr("仅重原子对齐", "Heavy Atoms"), fontSize = 11.5.sp) })
                }
                Text("${tr("对比对象", "Comparing with")}: $targetLabel", fontSize = 12.sp, color = OrcaColors.TextSecondary)
                if (rmsd == null) {
                    Text(tr("两个结构原子数不一致，无法执行一一对应 Kabsch 叠合。", "Atom counts differ; cannot compute 1-to-1 Kabsch RMSD."), fontSize = 12.sp, color = OrcaColors.Crimson)
                } else {
                    Surface(color = OrcaColors.CobaltSoft, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "${tr("全原子 RMSD", "All-Atom RMSD")}: ${String.format("%.4f Å", rmsd.allAtomRmsdAng)}",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.5.sp,
                                color = OrcaColors.Cobalt,
                            )
                            rmsd.heavyAtomRmsdAng?.let {
                                Text("${tr("重原子 RMSD", "Heavy-Atom RMSD")}: ${String.format("%.4f Å", it)}", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                            }
                            Text(
                                "${tr("最大单原子偏差", "Max Atom Deviation")}: ${String.format("%.4f Å", rmsd.maxAtomDeviationAng)} (${rmsd.worstAtomLabel})",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                color = OrcaColors.TextSecondary,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(tr("关闭", "Close")) }
        },
    )
}

@Composable
private fun OptTabContent(doc: MolecularDocument, frameIdx: Int, onJumpFrame: (Int) -> Unit) {
    var relKcal by remember { mutableStateOf(false) }
    val snap = doc.optSnapshot
    val energies = snap?.energies?.takeIf { it.isNotEmpty() } ?: doc.frames.mapNotNull { it.energyEh }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = !relKcal, onClick = { relKcal = false }, label = { Text("绝对能量 (Eh)", fontSize = 11.5.sp) })
        FilterChip(selected = relKcal, onClick = { relKcal = true }, label = { Text("相对能量 (kcal/mol)", fontSize = 11.5.sp) })
    }
    EnergyCurveCard(
        energies = energies,
        useRelativeKcal = relKcal,
        selectedIndex = frameIdx.takeIf { it in energies.indices },
        onSelectIndex = onJumpFrame,
    )
    if (snap != null && snap.optCycles.isNotEmpty()) {
        OptConvergenceSummaryCards(cycles = snap.optCycles)
    }
    doc.spinContamination?.let { SpinContaminationCard(it) }
    if (doc.scanPoints.isNotEmpty()) {
        ReactionPathCard(
            title = "势能面扫描曲线 Scan${doc.scanPoints.first().coordLabel.let { if (it.isNotEmpty()) " · $it" else "" }}",
            points = doc.scanPoints.map { String.format("%.2f", it.coordValue) to it.energyEh },
        )
    }
    if (doc.ircPoints.isNotEmpty()) {
        val tsIdx = doc.ircPoints.indexOfFirst { it.isTs }.takeIf { it >= 0 }
        ReactionPathCard(
            title = "内禀反应坐标路径 IRC",
            points = doc.ircPoints.map { "#${it.step}" to it.energyEh },
            tsIndex = tsIdx,
        )
    }
    if (doc.nebPoints.isNotEmpty()) {
        val tsIdx = doc.nebPoints.indexOfFirst { it.isTs }.takeIf { it >= 0 }
        ReactionPathCard(
            title = "NEB 最小能量路径 MEP",
            points = doc.nebPoints.map { "Img ${it.image}" to it.energyEh },
            tsIndex = tsIdx,
        )
    }
    if (doc.mdSteps.isNotEmpty()) {
        MdCurveCards(steps = doc.mdSteps)
    }
}

@Composable
private fun VibrationTabContent(
    doc: MolecularDocument,
    activeModeIdx: Int?,
    amplitude: Float,
    onAmpChange: (Float) -> Unit,
    onSelectMode: (Int) -> Unit,
    onExportCsv: () -> Unit,
) {
    val modes = doc.vibrationalModes
    if (modes.isEmpty()) {
        Text("当前文件无振动频率数据（请打开含 Freq 计算的 .out 或 .hess 文件）。", fontSize = 12.sp, color = OrcaColors.TextMuted)
        return
    }
    val imag = modes.count { it.isImaginary }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "共 ${modes.size} 个振动模态（${if (imag > 0) "含 $imag 个虚频！" else "无虚频，稳定极小点"}）",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (imag > 0) OrcaColors.Crimson else OrcaColors.Emerald,
            modifier = Modifier.weight(1f),
        )
        OutlinedButton(onClick = onExportCsv) { Text("导出 CSV", fontSize = 11.sp) }
    }
    if (activeModeIdx != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("振幅", fontSize = 11.5.sp, color = OrcaColors.TextSecondary)
            Slider(value = amplitude, onValueChange = onAmpChange, valueRange = 0.15f..1.4f, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
        }
    }
    modes.forEach { m ->
        val sel = activeModeIdx == m.index
        Surface(
            onClick = { if (m.displacements.isNotEmpty()) onSelectMode(m.index) },
            shape = RoundedCornerShape(10.dp),
            color = when {
                sel -> OrcaColors.CobaltSoft
                m.isImaginary -> OrcaColors.CrimsonSoft
                else -> OrcaColors.SubtleSurface
            },
            border = BorderStroke(1.dp, if (sel) OrcaColors.Cobalt else OrcaColors.Border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("#${m.index}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.width(38.dp))
                Text(
                    text = String.format("%.2f cm⁻¹", m.frequencyCm1),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.5.sp,
                    color = if (m.isImaginary) OrcaColors.Crimson else OrcaColors.TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                m.irIntensity?.let { Text("IR ${String.format("%.1f", it)}", fontSize = 11.sp, color = OrcaColors.TextSecondary, modifier = Modifier.padding(end = 8.dp)) }
                m.ramanActivity?.let { Text("Raman ${String.format("%.1f", it)}", fontSize = 11.sp, color = OrcaColors.TextSecondary, modifier = Modifier.padding(end = 8.dp)) }
                if (m.displacements.isNotEmpty()) {
                    Text(if (sel) "停止" else "动画", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = OrcaColors.Cobalt)
                }
            }
        }
    }
}

@Composable
private fun SpectraTabContent(
    doc: MolecularDocument,
    onPlayVibMode: (Int) -> Unit = {},
) {
    var specType by remember { mutableIntStateOf(0) }
    var uvEv by remember { mutableStateOf(false) }
    var fwhmCm by remember { mutableFloatStateOf(25f) }
    var fwhmNm by remember { mutableFloatStateOf(24f) }
    var gaussianShape by remember { mutableStateOf(false) }
    var freqScale by remember { mutableStateOf(1.0) }
    var selectedPeakIdx by remember(specType) { mutableStateOf<Int?>(null) }

    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(
            tr("IR 红外", "IR"),
            tr("Raman 拉曼", "Raman"),
            "UV-Vis",
            "ECD",
            "VCD",
            tr("ESD 荧光/磷光", "ESD"),
            "XAS/XPS",
            tr("NMR 屏蔽", "NMR"),
            "2D NMR J",
            "EPR",
        ).forEachIndexed { i, t ->
            FilterChip(selected = specType == i, onClick = { specType = i }, label = { Text(t, fontSize = 11.5.sp) })
        }
    }
    if (specType in 0..4) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(selected = !gaussianShape, onClick = { gaussianShape = false }, label = { Text(tr("洛伦兹", "Lorentz"), fontSize = 11.sp) })
            FilterChip(selected = gaussianShape, onClick = { gaussianShape = true }, label = { Text(tr("高斯", "Gaussian"), fontSize = 11.sp) })
            if (specType == 0 || specType == 1 || specType == 4) {
                Text(tr("缩放:", "Scale:"), fontSize = 11.sp, color = OrcaColors.TextSecondary)
                listOf(1.0, 0.9614, 0.98).forEach { sc ->
                    FilterChip(selected = kotlin.math.abs(freqScale - sc) < 1e-4, onClick = { freqScale = sc }, label = { Text("$sc", fontSize = 11.sp) })
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val isVib = specType == 0 || specType == 1 || specType == 4
            Text("FWHM ${String.format("%.0f", if (isVib) fwhmCm else fwhmNm)}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = OrcaColors.TextSecondary)
            Slider(
                value = if (isVib) fwhmCm else fwhmNm,
                onValueChange = { if (isVib) fwhmCm = it else fwhmNm = it },
                valueRange = 5f..80f,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
        }
    }
    when (specType) {
        0 -> {
            val modes = doc.vibrationalModes
            IrSpectrumCard(
                frequencies = modes.map { com.orcaview.android.core.FreqPeak(it.index, it.frequencyCm1, it.irIntensity) },
                imaginaryCount = modes.count { it.isImaginary },
                fwhm = fwhmCm.toDouble(),
                gaussian = gaussianShape,
                xScale = freqScale,
                selectedPeakIndex = selectedPeakIdx,
                onSelectPeak = { idx ->
                    selectedPeakIdx = idx
                    modes.getOrNull(idx)?.takeIf { it.displacements.isNotEmpty() }?.let { onPlayVibMode(it.index) }
                },
            )
        }
        1 -> {
            val ramanModes = doc.vibrationalModes.filter { it.ramanActivity != null }
            BroadenedSpectrumCard(
                title = tr("拉曼散射光谱 Raman", "Raman Spectrum"),
                peaks = ramanModes.map { it.frequencyCm1 to (it.ramanActivity ?: 0.0) },
                unitLabel = "cm⁻¹",
                fwhm = fwhmCm.toDouble(),
                reverseX = true,
                gaussian = gaussianShape,
                xScale = freqScale,
                selectedPeakIndex = selectedPeakIdx,
                onSelectPeak = { idx ->
                    selectedPeakIdx = idx
                    ramanModes.getOrNull(idx)?.takeIf { it.displacements.isNotEmpty() }?.let { onPlayVibMode(it.index) }
                },
            )
        }
        2 -> {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = !uvEv, onClick = { uvEv = false }, label = { Text(tr("波长 (nm)", "Wavelength (nm)"), fontSize = 11.sp) })
                FilterChip(selected = uvEv, onClick = { uvEv = true }, label = { Text(tr("能量 (eV)", "Energy (eV)"), fontSize = 11.sp) })
            }
            UvVisSpectrumCard(
                doc.uvVisPeaks,
                useEv = uvEv,
                fwhm = if (uvEv) (fwhmNm / 50.0).coerceIn(0.1, 1.5) else fwhmNm.toDouble(),
                gaussian = gaussianShape,
                selectedPeakIndex = selectedPeakIdx,
                onSelectPeak = { selectedPeakIdx = it },
            )
        }
        3 -> BroadenedSpectrumCard(
            title = tr("电子圆二色谱 ECD", "ECD Spectrum"),
            peaks = doc.ecdPeaks.map { it.wavelengthNm to it.intensity },
            unitLabel = "nm",
            fwhm = fwhmNm.toDouble(),
            signed = true,
            gaussian = gaussianShape,
            selectedPeakIndex = selectedPeakIdx,
            onSelectPeak = { selectedPeakIdx = it },
        )
        4 -> BroadenedSpectrumCard(
            title = tr("振动圆二色谱 VCD", "VCD Spectrum"),
            peaks = doc.vcdPeaks.map { it.freqCm1 to it.rotStrength },
            unitLabel = "cm⁻¹",
            fwhm = fwhmCm.toDouble(),
            reverseX = true,
            signed = true,
            gaussian = gaussianShape,
            xScale = freqScale,
            selectedPeakIndex = selectedPeakIdx,
            onSelectPeak = { selectedPeakIdx = it },
        )
        5 -> {
            val esd = doc.esdSummary
            if (esd == null) {
                Text("当前文件无 ORCA ESD 激发态动力学（荧光/磷光/ISC）数据。", fontSize = 12.sp, color = OrcaColors.TextMuted)
            } else {
                Surface(shape = RoundedCornerShape(10.dp), color = OrcaColors.SubtleSurface, border = BorderStroke(1.dp, OrcaColors.Border), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("ORCA ESD · ${esd.calculationType.ifEmpty { "激发态动力学" }}", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = OrcaColors.Cobalt)
                        esd.adiabaticCm1?.let { Text("绝热能差 ΔE_ad：${String.format("%.2f cm⁻¹ (%.3f eV)", it, it / 8065.544)}", fontSize = 12.sp) }
                        esd.zeroZeroCm1?.let { Text("0-0 跃迁能 ΔE_00：${String.format("%.2f cm⁻¹ (%.1f nm)", it, if (it > 0) 1e7 / it else 0.0)}", fontSize = 12.sp) }
                        esd.rateConstantS1?.let { Text("速率常数 k：${String.format("%.4e s⁻¹", it)}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = OrcaColors.Emerald) }
                        if (esd.fcPercent != null && esd.htPercent != null) {
                            Text("Franck-Condon: ${String.format("%.1f%%", esd.fcPercent)} · Herzberg-Teller: ${String.format("%.1f%%", esd.htPercent)}", fontSize = 11.5.sp, color = OrcaColors.TextSecondary)
                        }
                        if (esd.spectrumFile.isNotEmpty()) {
                            Text("关联谱文件：${esd.spectrumFile}", fontSize = 11.sp, color = OrcaColors.TextMuted)
                        }
                    }
                }
            }
        }
        6 -> {
            if (doc.xasPeaks.isEmpty() && doc.xpsPeaks.isEmpty()) {
                Text("当前文件无 XAS 核心吸收或 XPS 结合能数据。", fontSize = 12.sp, color = OrcaColors.TextMuted)
            } else {
                if (doc.xasPeaks.isNotEmpty()) {
                    BroadenedSpectrumCard(
                        title = "X 射线吸收谱 XAS",
                        peaks = doc.xasPeaks.map { it.energyEv to it.intensity },
                        unitLabel = "eV",
                        fwhm = 1.5,
                    )
                }
                if (doc.xpsPeaks.isNotEmpty()) {
                    BroadenedSpectrumCard(
                        title = "X 射线光电子能谱 XPS",
                        peaks = doc.xpsPeaks.map { it.energyEv to it.intensity },
                        unitLabel = "eV",
                        fwhm = 1.2,
                        reverseX = true,
                    )
                }
            }
        }
        7 -> {
            if (doc.nmrShifts.isEmpty()) {
                Text("当前文件无 NMR 化学屏蔽数据。", fontSize = 12.sp, color = OrcaColors.TextMuted)
            } else {
                doc.nmrShifts.forEach { n ->
                    Row(modifier = Modifier.fillMaxWidth().background(OrcaColors.SubtleSurface, RoundedCornerShape(8.dp)).padding(8.dp)) {
                        Text("${n.element}${n.atomIndex + 1}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, modifier = Modifier.width(56.dp))
                        Text("各向同性屏蔽 ${String.format("%.2f ppm", n.isotropicShieldingPpm)}", fontSize = 12.sp, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        8 -> {
            if (doc.nmrJCouplings.isEmpty()) {
                Text("当前文件无 2D NMR 自旋-自旋 J 耦合常数数据。", fontSize = 12.sp, color = OrcaColors.TextMuted)
            } else {
                Text("共 ${doc.nmrJCouplings.size} 对自旋-自旋耦合常数（按 |J| 降序）", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                doc.nmrJCouplings.sortedByDescending { kotlin.math.abs(it.jHz) }.take(40).forEach { jc ->
                    Row(modifier = Modifier.fillMaxWidth().background(OrcaColors.SubtleSurface, RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Text("${jc.elemA}${jc.atomA + 1} - ${jc.elemB}${jc.atomB + 1}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        Text(String.format("%+.3f Hz", jc.jHz), fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = OrcaColors.Cobalt)
                    }
                }
            }
        }
        else -> {
            val epr = doc.eprData
            if (epr == null) {
                Text("当前文件无 EPR g 张量或超精细耦合数据。", fontSize = 12.sp, color = OrcaColors.TextMuted)
            } else {
                Surface(shape = RoundedCornerShape(10.dp), color = OrcaColors.SubtleSurface, border = BorderStroke(1.dp, OrcaColors.Border), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("电子顺磁共振 EPR 参数", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = OrcaColors.Cobalt)
                        if (epr.gPrincipal.size >= 3) {
                            Text("g 主值：${epr.gPrincipal.joinToString(" / ") { String.format("%.5f", it) }}", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                        }
                        epr.gIso?.let { Text("g_iso = ${String.format("%.5f", it)}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                        epr.hyperfineAisoMhz.forEach { (nuc, aVal) ->
                            Text("核 $nuc · A_iso = ${String.format("%+.3f MHz", aVal)}", fontFamily = FontFamily.Monospace, fontSize = 11.5.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OrbitalsTabContent(
    doc: MolecularDocument,
    activeMoIdx: Int?,
    isoValue: Float,
    onIsoChange: (Float) -> Unit,
    onRenderMo: (Int) -> Unit,
    onExportCsv: () -> Unit,
) {
    val has3D = doc.moldenWavefunction != null || doc.cubeGrid != null
    if (has3D) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("等值面阈值:", fontSize = 12.sp, color = OrcaColors.TextSecondary)
            listOf(0.02f, 0.04f, 0.06f, 0.08f).forEach { v ->
                FilterChip(selected = kotlin.math.abs(isoValue - v) < 0.005f, onClick = { onIsoChange(v) }, label = { Text("$v", fontSize = 11.sp) })
            }
        }
    }
    if (doc.cubeGrid != null) {
        Text("已加载 Cube 三维格点（${doc.cubeGrid.nx}×${doc.cubeGrid.ny}×${doc.cubeGrid.nz}），上方 3D 视口已实时渲染双色等值面。", fontSize = 12.sp, color = OrcaColors.Cobalt)
    }
    if (doc.orbitals.isEmpty()) {
        if (doc.cubeGrid == null) Text("当前文件无分子轨道能级（打开含 ORBITAL ENERGIES 的 .out 或 .molden 可查看）。", fontSize = 12.sp, color = OrcaColors.TextMuted)
        return
    }
    val alphaOrbs = doc.orbitals.filter { it.spin.equals("Alpha", true) }
    val betaOrbs = doc.orbitals.filter { it.spin.equals("Beta", true) }
    val isOpenShell = betaOrbs.isNotEmpty()
    val homo = alphaOrbs.lastOrNull { it.occupation > 0.5 }
    val lumo = alphaOrbs.firstOrNull { it.occupation <= 0.5 }
    var orbFilter by remember { mutableIntStateOf(0) } // 0=前沿±10, 1=全部, 2=仅占据, 3=仅虚轨道
    var spatialMatch by remember { mutableStateOf(true) }
    var overlapThreshold by remember { mutableFloatStateOf(0.70f) }
    val matchedPairs = remember(doc.orbitals, doc.moldenWavefunction, spatialMatch, overlapThreshold) {
        SpinMatching.matchOrbitals(
            doc.orbitals,
            doc.moldenWavefunction,
            bySpatialOverlap = spatialMatch,
            overlapThreshold = overlapThreshold.toDouble(),
        )
    }

    OrbitalLevelLadderCard(orbitals = doc.orbitals)

    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(tr("分子轨道列表（共 ${doc.orbitals.size} 条）", "Molecular Orbitals (${doc.orbitals.size})"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = onExportCsv) { Text(tr("导出 CSV", "Export CSV"), fontSize = 11.sp) }
    }
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(tr("前沿 ±10", "Frontier ±10"), tr("全部", "All"), tr("仅占据", "Occupied"), tr("仅虚轨道", "Virtual")).forEachIndexed { idx, lbl ->
            FilterChip(selected = orbFilter == idx, onClick = { orbFilter = idx }, label = { Text(lbl, fontSize = 11.sp) })
        }
        if (isOpenShell) {
            FilterChip(selected = spatialMatch, onClick = { spatialMatch = !spatialMatch }, label = { Text(if (spatialMatch) tr("空间重叠配对", "Spatial Match") else tr("按序号对齐", "Index Match"), fontSize = 11.sp) })
        }
    }
    if (isOpenShell && spatialMatch && doc.moldenWavefunction != null) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                tr("SOMO 重叠阈值 ${"%.2f".format(overlapThreshold)}", "SOMO Overlap ${"%.2f".format(overlapThreshold)}"),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = OrcaColors.TextSecondary,
            )
            Slider(
                value = overlapThreshold,
                onValueChange = { overlapThreshold = it },
                valueRange = 0.30f..0.90f,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
        }
    }
    if (homo != null && lumo != null) {
        val gapEv = lumo.energyEv - homo.energyEv
        Surface(color = OrcaColors.CobaltSoft, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "HOMO (#${homo.index}): ${String.format("%.2f eV", homo.energyEv)} · LUMO (#${lumo.index}): ${String.format("%.2f eV", lumo.energyEv)} · ${tr("能隙", "Gap")} ${String.format("%.2f eV", gapEv)}",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = OrcaColors.Cobalt,
                modifier = Modifier.padding(10.dp),
            )
        }
    }
    val center = homo?.index ?: (alphaOrbs.size / 2)
    val shownPairs = when (orbFilter) {
        1 -> matchedPairs.take(80)
        2 -> matchedPairs.filter { (it.alpha?.occupation ?: 0.0) > 0.5 || (it.beta?.occupation ?: 0.0) > 0.5 }.takeLast(40)
        3 -> matchedPairs.filter { (it.alpha?.occupation ?: 0.0) <= 0.5 && (it.beta?.occupation ?: 0.0) <= 0.5 }.take(40)
        else -> matchedPairs.filter { ((it.alpha?.index ?: it.beta?.index ?: 0) in (center - 10)..(center + 10)) }.ifEmpty { matchedPairs.take(24) }
    }.reversed()
    shownPairs.forEach { pair ->
        val primary = pair.alpha ?: pair.beta ?: return@forEach
        val sel = activeMoIdx == primary.index
        Surface(
            onClick = { if (doc.moldenWavefunction != null) onRenderMo(primary.index) },
            shape = RoundedCornerShape(8.dp),
            color = if (sel) OrcaColors.CobaltSoft else OrcaColors.SubtleSurface,
            border = BorderStroke(1.dp, if (sel) OrcaColors.Cobalt else OrcaColors.Border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("#${primary.index}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.width(42.dp))
                Text(
                    pair.roleLabel,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = when (pair.roleLabel) {
                        "SOMO", "SOMO?" -> OrcaColors.Amber
                        "HOMO", "LUMO" -> OrcaColors.Cobalt
                        else -> OrcaColors.TextMuted
                    },
                    modifier = Modifier.width(58.dp),
                )
                val ovText = pair.overlapScore?.let { " · S=${String.format("%.2f", it)}" }.orEmpty()
                val betaText = pair.beta?.let { " / β ${String.format("%+.2f", it.energyEv)}" }.orEmpty()
                Text(
                    "${String.format("%+.2f eV", primary.energyEv)}$betaText$ovText",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f),
                )
                if (doc.moldenWavefunction != null) {
                    Text(if (sel) tr("隐藏3D", "Hide") else tr("画3D", "3D"), fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = OrcaColors.Cobalt)
                }
            }
        }
    }
}

@Composable
private fun ChargesTabContent(
    doc: MolecularDocument,
    chargeSource: Int,
    onChangeSource: (Int) -> Unit,
    isChargeColorActive: Boolean,
    onToggleChargeColor: () -> Unit,
    onExportChargesCsv: () -> Unit,
    onExportBondsCsv: () -> Unit,
) {
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (doc.mullikenCharges.isNotEmpty()) FilterChip(selected = chargeSource == 0, onClick = { onChangeSource(0) }, label = { Text("Mulliken", fontSize = 11.5.sp) })
        if (doc.loewdinCharges.isNotEmpty()) FilterChip(selected = chargeSource == 1, onClick = { onChangeSource(1) }, label = { Text("Löwdin", fontSize = 11.5.sp) })
        if (doc.hirshfeldCharges.isNotEmpty()) FilterChip(selected = chargeSource == 2, onClick = { onChangeSource(2) }, label = { Text("Hirshfeld", fontSize = 11.5.sp) })
        FilterChip(selected = isChargeColorActive, onClick = onToggleChargeColor, label = { Text("3D 电荷着色", fontSize = 11.5.sp) })
        if (doc.mullikenCharges.isNotEmpty() || doc.loewdinCharges.isNotEmpty() || doc.hirshfeldCharges.isNotEmpty()) {
            OutlinedButton(onClick = onExportChargesCsv) { Text("导出电荷 CSV", fontSize = 11.sp) }
        }
    }
    doc.dipoleDebye?.let { dip ->
        Text("总偶极矩：${String.format("%.3f Debye", dip)}" + (doc.polarizabilityAu?.let { " · 各向同性极化率 ${String.format("%.2f a.u.", it)}" } ?: ""), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = OrcaColors.Cobalt)
    }
    val charges = when (chargeSource) {
        1 -> doc.loewdinCharges.ifEmpty { doc.mullikenCharges }
        2 -> doc.hirshfeldCharges.ifEmpty { doc.mullikenCharges }
        else -> doc.mullikenCharges.ifEmpty { doc.loewdinCharges }.ifEmpty { doc.hirshfeldCharges }
    }
    val atoms = doc.frames.lastOrNull()?.atoms.orEmpty()
    if (charges.isEmpty()) {
        Text("当前文件无原子电荷分布数据。", fontSize = 12.sp, color = OrcaColors.TextMuted)
    } else {
        charges.take(40).forEachIndexed { idx, q ->
            val sym = atoms.getOrNull(idx)?.symbol ?: ""
            Row(modifier = Modifier.fillMaxWidth().background(OrcaColors.SubtleSurface, RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 5.dp)) {
                Text("#${idx + 1} $sym", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.width(64.dp))
                Text(String.format("%+.4f e", q), fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = if (q < 0) OrcaColors.Crimson else OrcaColors.Cobalt)
            }
        }
    }
    if (doc.mayerBondOrders.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Mayer 键级（共 ${doc.mayerBondOrders.size} 键）", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = OrcaColors.TextPrimary, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = onExportBondsCsv) { Text("导出键级 CSV", fontSize = 11.sp) }
        }
        doc.mayerBondOrders.sortedByDescending { it.order }.take(25).forEach { bo ->
            Row(modifier = Modifier.fillMaxWidth().background(OrcaColors.SubtleSurface, RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 5.dp)) {
                Text("${bo.symbolI}${bo.atomI + 1} - ${bo.symbolJ}${bo.atomJ + 1}", fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text(String.format("%.4f", bo.order), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = OrcaColors.TextPrimary)
            }
        }
    }
}

@Composable
private fun ThermoTabContent(doc: MolecularDocument, onExportCsv: () -> Unit) {
    val th = doc.thermochemistry
    if (th == null) {
        Text("当前文件无热化学数据（需包含 Freq 频率计算）。", fontSize = 12.sp, color = OrcaColors.TextMuted)
        return
    }
    var unit by remember { mutableIntStateOf(0) } // 0=Eh, 1=kcal/mol, 2=kJ/mol
    val factor = when (unit) { 1 -> 627.509474; 2 -> 2625.499639; else -> 1.0 }
    val uStr = when (unit) { 1 -> "kcal/mol"; 2 -> "kJ/mol"; else -> "Eh" }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.horizontalScroll(rememberScrollState())) {
        listOf("Hartree (Eh)", "kcal/mol", "kJ/mol").forEachIndexed { i, u ->
            FilterChip(selected = unit == i, onClick = { unit = i }, label = { Text(u, fontSize = 11.5.sp) })
        }
        OutlinedButton(onClick = onExportCsv) { Text("导出 CSV", fontSize = 11.sp) }
    }
    Text("温度 T = ${th.temperatureK} K", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = OrcaColors.Cobalt)
    listOf(
        "电子总能 (E_el)" to th.electronicEnergyEh,
        "零点能 (ZPE)" to th.zpeEh,
        "总内能 (U)" to th.thermalEnergyEh,
        "总焓 (H)" to th.enthalpyEh,
        "熵修正项 (T·S)" to th.entropyCorrectionEh,
        "吉布斯自由能 (G)" to th.gibbsFreeEnergyEh,
    ).forEach { (label, v) ->
        if (v != null) {
            Row(modifier = Modifier.fillMaxWidth().background(OrcaColors.SubtleSurface, RoundedCornerShape(8.dp)).padding(10.dp)) {
                Text(label, fontSize = 12.sp, color = OrcaColors.TextSecondary, modifier = Modifier.weight(1f))
                Text(String.format("%.6f %s", v * factor, uStr), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun InputEchoTabContent(
    echo: String,
    onCopy: () -> Unit,
    onShareInp: () -> Unit,
    onRestoreToBuilder: () -> Unit,
) {
    if (echo.isBlank()) {
        Text(tr("当前文件未包含 ORCA 输入文件回显。", "No ORCA input echo found in this file."), fontSize = 12.sp, color = OrcaColors.TextMuted)
        return
    }
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(tr("原始 .inp 输入回显", "Original .inp Echo"), fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
        OutlinedButton(onClick = onRestoreToBuilder) { Text(tr("送入输入生成器", "Edit in Builder"), fontSize = 11.sp) }
        OutlinedButton(onClick = onCopy) { Text(tr("复制", "Copy"), fontSize = 11.sp) }
        OutlinedButton(onClick = onShareInp) { Text(tr("分享 .inp", "Share .inp"), fontSize = 11.sp) }
    }
    Surface(color = OrcaColors.SubtleSurface, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, OrcaColors.Border), modifier = Modifier.fillMaxWidth()) {
        Text(echo, fontFamily = FontFamily.Monospace, fontSize = 11.sp, modifier = Modifier.padding(10.dp))
    }
}

@Composable
private fun DetailsTabContent(doc: MolecularDocument, frame: com.orcaview.android.core.MoleculeFrame?) {
    var symTol by remember { mutableStateOf(0.15) }
    val symResult = remember(frame, symTol) {
        frame?.let { SymmetryAnalyzer.analyze(it.atoms, symTol) }
    }
    if (symResult != null) {
        Surface(shape = RoundedCornerShape(10.dp), color = OrcaColors.CobaltSoft, border = BorderStroke(1.dp, OrcaColors.Cobalt.copy(alpha = 0.35f)), modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("分子点群对称性分析：${symResult.pointGroup}", fontSize = 13.5.sp, fontWeight = FontWeight.Bold, color = OrcaColors.Cobalt)
                Text("${symResult.summaryZh} · 陀螺类型：${symResult.rotorType}", fontSize = 11.5.sp, color = OrcaColors.TextSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("容差:", fontSize = 11.sp, color = OrcaColors.TextSecondary)
                    listOf(0.05, 0.15, 0.30).forEach { tol ->
                        FilterChip(selected = kotlin.math.abs(symTol - tol) < 0.01, onClick = { symTol = tol }, label = { Text("$tol Å", fontSize = 11.sp) })
                    }
                }
            }
        }
    }
    Surface(shape = RoundedCornerShape(10.dp), color = OrcaColors.SubtleSurface, border = BorderStroke(1.dp, OrcaColors.Border), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            frame?.let {
                Text("分子式：${it.formula()} · 分子量：${String.format("%.2f g/mol", it.molecularWeight())}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text("原子数：${it.atoms.size} · 成键数：${it.bonds.size}", fontSize = 12.sp, color = OrcaColors.TextSecondary)
            }
            Text("关键词：${doc.route.ifEmpty { "—" }}", fontSize = 12.sp)
            Text("电荷 / 多重度：${doc.charge} / ${doc.multiplicity}", fontSize = 12.sp, color = OrcaColors.TextSecondary)
            if (doc.fileSizeBytes > 0L) {
                Text("文件大小：${String.format("%.2f MiB", doc.fileSizeBytes / 1048576.0)}", fontSize = 12.sp, color = OrcaColors.TextSecondary)
            }
            val rt = doc.optSnapshot?.totalRunTime.orEmpty()
            if (rt.isNotEmpty()) Text("总运行耗时：$rt", fontSize = 12.sp, color = OrcaColors.Cobalt)
        }
    }
    if (doc.moduleTimings.isNotEmpty()) {
        Text("各计算模块耗时", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
        doc.moduleTimings.forEach { t ->
            Row(modifier = Modifier.fillMaxWidth().background(OrcaColors.SubtleSurface, RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 5.dp)) {
                Text(t.module, fontSize = 11.5.sp, modifier = Modifier.weight(1f))
                Text(String.format("%.2f s", t.seconds), fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 11.5.sp)
            }
        }
    }
    val mem = doc.optSnapshot?.moduleMemory.orEmpty()
    if (mem.isNotEmpty()) {
        ModuleMemoryCard(usages = mem, maxcoreMb = doc.optSnapshot?.maxcoreMb)
    }
}

private fun formatMeasurement(indices: List<Int>, atoms: List<Atom>): String {
    if (indices.any { it !in atoms.indices }) return ""
    return when (indices.size) {
        1 -> "#${indices[0] + 1} ${atoms[indices[0]].symbol} (${String.format("%.2f, %.2f, %.2f", atoms[indices[0]].x, atoms[indices[0]].y, atoms[indices[0]].z)})"
        2 -> "键长 ${atoms[indices[0]].symbol}${indices[0] + 1}-${atoms[indices[1]].symbol}${indices[1] + 1} = ${String.format("%.3f Å", GeometryMeasure.distance(atoms[indices[0]], atoms[indices[1]]))}"
        3 -> "键角 ∠(${indices[0] + 1}-${indices[1] + 1}-${indices[2] + 1}) = ${String.format("%.2f°", GeometryMeasure.angleDeg(atoms[indices[0]], atoms[indices[1]], atoms[indices[2]]))}"
        else -> "二面角 = ${String.format("%.2f°", GeometryMeasure.dihedralDeg(atoms[indices[0]], atoms[indices[1]], atoms[indices[2]], atoms[indices[3]]))}"
    }
}
