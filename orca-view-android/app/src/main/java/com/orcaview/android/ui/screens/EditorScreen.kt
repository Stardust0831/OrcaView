package com.orcaview.android.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orcaview.android.core.Atom
import com.orcaview.android.core.BakedFragmentCatalog
import com.orcaview.android.core.BakedFragmentEntry
import com.orcaview.android.core.BasisValidator
import com.orcaview.android.core.DocumentExporter
import com.orcaview.android.core.Elements
import com.orcaview.android.core.GeometryMeasure
import com.orcaview.android.core.LocalIsEnglish
import com.orcaview.android.core.MethodCategory
import com.orcaview.android.core.MixedBasisRule
import com.orcaview.android.core.OrcaInputGenerator
import com.orcaview.android.core.OrcaJobSpec
import com.orcaview.android.core.SampleMolecules
import com.orcaview.android.core.tr
import com.orcaview.android.editor.EditorState
import com.orcaview.android.editor.TouchEditTool
import com.orcaview.android.editor.TouchMoleculeEditor
import com.orcaview.android.render.MoleculeRenderStyle
import com.orcaview.android.render.MoleculeViewport
import com.orcaview.android.ui.theme.OrcaColors

/**
 * 面向手机单手触控优化的全能分子编辑页（彻底取消桌面轮盘与右键）：
 * - 完整 118 号元素周期表弹窗 + 14 个常用官能团/环系；
 * - 原子群与冻结约束（%geom Constraints）、一键补氢、力场规整、点群识别与一键对称化；
 * - 完整 ORCA 1.1.2 输入生成器（28 高频附加关键词、EField/QField/SmearTemp、自定义 % 块、$new_job 串联）。
 */
@Composable
fun EditorScreen(
    state: EditorState,
    clusterConfigured: Boolean,
    pendingRestoredSpec: Pair<Long, OrcaJobSpec>? = null,
    onConsumeRestoredSpec: () -> Unit = {},
    onTapAtom: (Int?) -> Unit,
    onSelectTool: (TouchEditTool) -> Unit,
    onSelectElement: (String) -> Unit,
    onSaturateH: () -> Unit,
    onCleanGeometry: () -> Unit,
    onSymmetrize: () -> Unit = {},
    onFreezeHeavy: () -> Unit = {},
    onFreezeByElement: (String) -> Unit = {},
    onClearFrozen: () -> Unit = {},
    onClearSelection: () -> Unit = {},
    onSetBondLength: (Int, Int, Double) -> Unit = { _, _, _ -> },
    onSetBondAngle: (Int, Int, Int, Double) -> Unit = { _, _, _, _ -> },
    onSetDihedral: (Int, Int, Int, Int, Double) -> Unit = { _, _, _, _, _ -> },
    onSetBondOrder: (Int, Int, Int) -> Unit = { _, _, _ -> },
    onAttachGroup: (String) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onLoadTemplate: (String, List<Atom>) -> Unit,
    onShareTextFile: (filename: String, content: String, mimeType: String) -> Unit = { _, _, _ -> },
    onEnqueueBatchJob: (title: String, inpText: String, stem: String, cores: Int, maxcoreMb: Int) -> Unit = { _, _, _, _, _ -> },
    onSubmitToCluster: (inpText: String, stem: String, cores: Int, maxcoreMb: Int) -> Unit,
) {
    val isEn = LocalIsEnglish.current
    val context = LocalContext.current
    var showSubmitDialog by remember { mutableStateOf(false) }
    var activeInitialSpec by remember { mutableStateOf<OrcaJobSpec?>(null) }
    var showPeriodicTable by remember { mutableStateOf(false) }
    var showFragmentLibrary by remember { mutableStateOf(false) }
    val bakedFragments = remember(context) { BakedFragmentCatalog.load(context) }
    var fitCounter by remember { mutableIntStateOf(0) }
    val bonds = remember(state.atoms, state.bondOrderOverrides) { state.effectiveBonds() }
    val formula = remember(state.atoms) { Elements.hillFormula(state.atoms.map { it.symbol }) }

    LaunchedEffect(pendingRestoredSpec) {
        val spec = pendingRestoredSpec?.second ?: return@LaunchedEffect
        activeInitialSpec = spec
        showSubmitDialog = true
        onConsumeRestoredSpec()
    }

    Column(modifier = Modifier.fillMaxSize().background(OrcaColors.CanvasBg)) {
        // 顶栏：分子式 + 点群 + 撤销/重做 + 生成输入/提交超算
        Surface(color = OrcaColors.CardSurface, border = BorderStroke(1.dp, OrcaColors.Border)) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = tr(
                                "建模 · $formula（${state.atoms.size} 原子 · 点群 ${state.pointGroupHint}）",
                                "Build · $formula (${state.atoms.size} atoms · PG ${state.pointGroupHint})",
                            ),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = OrcaColors.TextPrimary,
                        )
                        Text(
                            text = state.statusText,
                            fontSize = 11.5.sp,
                            color = OrcaColors.TextSecondary,
                            maxLines = 1,
                        )
                    }
                    IconButton(onClick = onUndo, enabled = state.canUndo, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "撤销")
                    }
                    IconButton(onClick = onRedo, enabled = state.canRedo, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "重做")
                    }
                    Button(
                        onClick = { activeInitialSpec = null; showSubmitDialog = true },
                        enabled = state.atoms.isNotEmpty(),
                    ) {
                        Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text(tr("输入/提交", "Input/Submit"), fontSize = 12.sp)
                    }
                }
                // 快速起手模板与原子群冻结条
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(
                        "乙醇" to SampleMolecules.ethanolAtoms,
                        "苯环" to SampleMolecules.benzeneAtoms,
                        "水分子" to listOf(
                            Atom("O", 0.0, 0.0, 0.0),
                            Atom("H", 0.757, 0.586, 0.0),
                            Atom("H", -0.757, 0.586, 0.0),
                        ),
                        "甲烷" to listOf(
                            Atom("C", 0.0, 0.0, 0.0),
                            Atom("H", 0.629, 0.629, 0.629),
                            Atom("H", -0.629, -0.629, 0.629),
                            Atom("H", -0.629, 0.629, -0.629),
                            Atom("H", 0.629, -0.629, -0.629),
                        ),
                        "单碳起点" to listOf(Atom("C", 0.0, 0.0, 0.0)),
                    ).forEach { (name, atoms) ->
                        OutlinedButton(
                            onClick = {
                                onLoadTemplate(name, atoms)
                                fitCounter++
                            },
                            shape = RoundedCornerShape(18.dp),
                        ) {
                            Text(name, fontSize = 11.sp)
                        }
                    }
                    OutlinedButton(onClick = onFreezeHeavy, shape = RoundedCornerShape(18.dp)) {
                        Text("冻结重原子", fontSize = 11.sp)
                    }
                    OutlinedButton(onClick = { onFreezeByElement(state.activeElement) }, shape = RoundedCornerShape(18.dp)) {
                        Text("冻/解 ${state.activeElement} 群", fontSize = 11.sp)
                    }
                    if (state.frozenAtoms.isNotEmpty()) {
                        OutlinedButton(onClick = onClearFrozen, shape = RoundedCornerShape(18.dp)) {
                            Text("解冻全部 (${state.frozenAtoms.size})", fontSize = 11.sp, color = OrcaColors.Crimson)
                        }
                    }
                }
            }
        }

        // 中央 3D 交互编辑画布
        val highlightSet = remember(state.selectedAtom, state.selectedAtoms, state.activeTool) {
            if (state.activeTool == TouchEditTool.GEOMETRY && state.selectedAtoms.isNotEmpty()) {
                state.selectedAtoms.toSet()
            } else {
                state.selectedAtom?.let { setOf(it) } ?: emptySet()
            }
        }
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            MoleculeViewport(
                atoms = state.atoms,
                bonds = bonds,
                selectedIndices = highlightSet,
                frozenIndices = state.frozenAtoms,
                renderStyle = MoleculeRenderStyle.BALL_AND_STICK,
                autoFitKey = fitCounter,
                onAtomTapped = onTapAtom,
                modifier = Modifier.fillMaxSize(),
            )
            Surface(
                modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
                shape = RoundedCornerShape(16.dp),
                color = OrcaColors.CardSurface.copy(alpha = 0.9f),
                border = BorderStroke(1.dp, OrcaColors.Border),
            ) {
                val toolLabel = if (isEn) state.activeTool.labelEn else state.activeTool.labelZh
                val frozenHint = if (state.frozenAtoms.isNotEmpty()) tr(" · 已冻结 ${state.frozenAtoms.size} 原子(青色)", " · ${state.frozenAtoms.size} frozen") else ""
                Text(
                    text = tr("点原子立即$toolLabel$frozenHint", "Tap atom: $toolLabel$frozenHint"),
                    fontSize = 11.sp,
                    color = OrcaColors.TextSecondary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }

            // 几何精调悬浮滑块卡片（选 2/3/4 原子时出现：键长/键角/二面角 + 手改键级）
            if (state.activeTool == TouchEditTool.GEOMETRY && state.selectedAtoms.size >= 2 &&
                state.selectedAtoms.all { it in state.atoms.indices }
            ) {
                val sel = state.selectedAtoms
                Surface(
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(10.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = OrcaColors.CardSurface.copy(alpha = 0.96f),
                    border = BorderStroke(1.dp, OrcaColors.Cobalt),
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            when (sel.size) {
                                2 -> {
                                    val cur = GeometryMeasure.distance(state.atoms[sel[0]], state.atoms[sel[1]])
                                    Text(
                                        tr("键长 #${sel[0] + 1}-#${sel[1] + 1} = ${"%.3f".format(cur)} Å", "Bond #${sel[0] + 1}-#${sel[1] + 1} = ${"%.3f".format(cur)} Å"),
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                3 -> {
                                    val cur = GeometryMeasure.angleDeg(state.atoms[sel[0]], state.atoms[sel[1]], state.atoms[sel[2]])
                                    Text(
                                        tr("键角 ∠(${sel[0] + 1}-${sel[1] + 1}-${sel[2] + 1}) = ${"%.1f".format(cur)}°", "Angle = ${"%.1f".format(cur)}°"),
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                else -> {
                                    val cur = GeometryMeasure.dihedralDeg(state.atoms[sel[0]], state.atoms[sel[1]], state.atoms[sel[2]], state.atoms[sel[3]])
                                    Text(
                                        tr("二面角 (${sel[0] + 1}-${sel[1] + 1}-${sel[2] + 1}-${sel[3] + 1}) = ${"%.1f".format(cur)}°", "Dihedral = ${"%.1f".format(cur)}°"),
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                            TextButton(onClick = onClearSelection) { Text(tr("清除", "Clear"), fontSize = 11.sp) }
                        }
                        when (sel.size) {
                            2 -> {
                                val cur = GeometryMeasure.distance(state.atoms[sel[0]], state.atoms[sel[1]]).toFloat().coerceIn(0.7f, 4.0f)
                                Slider(
                                    value = cur,
                                    onValueChange = { v -> onSetBondLength(sel[0], sel[1], v.toDouble()) },
                                    valueRange = 0.7f..4.0f,
                                )
                                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    listOf(
                                        0 to tr("断键", "None"),
                                        1 to tr("单键", "Single"),
                                        2 to tr("双键", "Double"),
                                        3 to tr("三键", "Triple"),
                                        4 to tr("芳香", "Arom"),
                                    ).forEach { (ord, lbl) ->
                                        OutlinedButton(onClick = { onSetBondOrder(sel[0], sel[1], ord) }) {
                                            Text(lbl, fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                            3 -> {
                                val cur = GeometryMeasure.angleDeg(state.atoms[sel[0]], state.atoms[sel[1]], state.atoms[sel[2]]).toFloat().coerceIn(40f, 179f)
                                Slider(
                                    value = cur,
                                    onValueChange = { v -> onSetBondAngle(sel[0], sel[1], sel[2], v.toDouble()) },
                                    valueRange = 40f..179f,
                                )
                            }
                            else -> {
                                val cur = GeometryMeasure.dihedralDeg(state.atoms[sel[0]], state.atoms[sel[1]], state.atoms[sel[2]], state.atoms[sel[3]]).toFloat().coerceIn(-180f, 180f)
                                Slider(
                                    value = cur,
                                    onValueChange = { v -> onSetDihedral(sel[0], sel[1], sel[2], sel[3], v.toDouble()) },
                                    valueRange = -180f..180f,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 底部单手拇指操作区（无轮盘，清晰大按钮）
        Surface(
            color = OrcaColors.CardSurface,
            border = BorderStroke(1.dp, OrcaColors.Border),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                // 第一排：操作模式 + 一键补氢 / 力场优化 / 一键对称化
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TouchEditTool.entries.forEach { tool ->
                        FilterChip(
                            selected = state.activeTool == tool,
                            onClick = { onSelectTool(tool) },
                            label = { Text(if (isEn) tool.labelEn else tool.labelZh, fontSize = 12.sp, fontWeight = FontWeight.Medium) },
                        )
                    }
                    OutlinedButton(onClick = onSaturateH, shape = RoundedCornerShape(10.dp)) {
                        Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.size(3.dp))
                        Text(tr("补氢", "+H"), fontSize = 11.5.sp)
                    }
                    OutlinedButton(onClick = onCleanGeometry, shape = RoundedCornerShape(10.dp)) {
                        Text(tr("力场优化", "Clean"), fontSize = 11.5.sp)
                    }
                    OutlinedButton(onClick = onSymmetrize, shape = RoundedCornerShape(10.dp)) {
                        Text(tr("对称化", "Symmetrize"), fontSize = 11.5.sp)
                    }
                }

                // 14 种常用官能团 + 桌面同款 141 预烘焙片段库入口
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (bakedFragments.isNotEmpty()) {
                        OutlinedButton(onClick = { showFragmentLibrary = true }, shape = RoundedCornerShape(16.dp)) {
                            Text(tr("片段库(${bakedFragments.size})", "Library(${bakedFragments.size})"), fontSize = 11.sp, color = OrcaColors.Cobalt)
                        }
                    }
                    Text(tr("基团:", "Groups:"), fontSize = 11.5.sp, color = OrcaColors.TextSecondary)
                    TouchMoleculeEditor.quickGroups.forEach { grp ->
                        OutlinedButton(onClick = { onAttachGroup(grp) }, shape = RoundedCornerShape(16.dp)) {
                            Text(grp, fontSize = 11.sp)
                        }
                    }
                }

                // 第二排：完整 118 周期表入口 + 常用元素色点胶囊条
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(onClick = { showPeriodicTable = true }, shape = RoundedCornerShape(18.dp)) {
                        Icon(Icons.Default.GridView, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("周期表(118)", fontSize = 11.5.sp)
                    }
                    val quickList = if (state.activeElement in Elements.quickBarSymbols) {
                        Elements.quickBarSymbols
                    } else {
                        listOf(state.activeElement) + Elements.quickBarSymbols
                    }
                    quickList.forEach { sym ->
                        val info = Elements.lookup(sym)
                        val selected = state.activeElement == sym
                        Surface(
                            onClick = { onSelectElement(sym) },
                            shape = RoundedCornerShape(20.dp),
                            color = if (selected) OrcaColors.CobaltSoft else OrcaColors.SubtleSurface,
                            border = BorderStroke(
                                width = if (selected) 1.5.dp else 1.dp,
                                color = if (selected) OrcaColors.Cobalt else OrcaColors.Border,
                            ),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .background(
                                            Color(info.rgb.first, info.rgb.second, info.rgb.third),
                                            CircleShape,
                                        ),
                                )
                                Text(
                                    text = sym,
                                    fontSize = 12.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) OrcaColors.Cobalt else OrcaColors.TextPrimary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showPeriodicTable) {
        PeriodicTableDialog(
            activeSymbol = state.activeElement,
            onDismiss = { showPeriodicTable = false },
            onSelect = { sym ->
                onSelectElement(sym)
                showPeriodicTable = false
            },
        )
    }

    if (showFragmentLibrary) {
        BakedFragmentLibraryDialog(
            fragments = bakedFragments,
            onDismiss = { showFragmentLibrary = false },
            onLoadFragment = { entry ->
                onLoadTemplate(entry.displayName, entry.atoms)
                fitCounter++
                showFragmentLibrary = false
            },
        )
    }

    if (showSubmitDialog) {
        GenerateAndSubmitDialog(
            atoms = state.atoms,
            frozenAtoms = state.frozenAtoms,
            formula = formula,
            clusterConfigured = clusterConfigured,
            initialSpec = activeInitialSpec,
            onDismiss = { showSubmitDialog = false },
            onShareTextFile = onShareTextFile,
            onEnqueueBatch = { title, inpText, stem, cores, maxcore ->
                showSubmitDialog = false
                onEnqueueBatchJob(title, inpText, stem, cores, maxcore)
            },
            onSubmit = { inpText, stem, cores, maxcore ->
                showSubmitDialog = false
                onSubmitToCluster(inpText, stem, cores, maxcore)
            },
        )
    }
}

@Composable
private fun PeriodicTableDialog(
    activeSymbol: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var periodFilter by remember { mutableIntStateOf(0) } // 0 = 全部, 1..7 = 周期

    val filtered = remember(query, periodFilter) {
        val q = query.trim().lowercase()
        Elements.allElements.filter { el ->
            (periodFilter == 0 || el.period == periodFilter) &&
                (q.isEmpty() || el.symbol.lowercase().contains(q) || el.nameZh.contains(q) || el.number.toString() == q)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("完整元素周期表（1–118 号元素）", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("搜索符号 / 中文名 / 原子序数（如 Ru / 钯 / 78）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(selected = periodFilter == 0, onClick = { periodFilter = 0 }, label = { Text("全部", fontSize = 11.sp) })
                    for (p in 1..7) {
                        FilterChip(selected = periodFilter == p, onClick = { periodFilter = p }, label = { Text("第${p}周期", fontSize = 11.sp) })
                    }
                }
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 310.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    filtered.chunked(4).forEach { rowItems ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            rowItems.forEach { el ->
                                val sel = el.symbol == activeSymbol
                                Surface(
                                    onClick = { onSelect(el.symbol) },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (sel) OrcaColors.CobaltSoft else OrcaColors.SubtleSurface,
                                    border = BorderStroke(1.dp, if (sel) OrcaColors.Cobalt else OrcaColors.Border),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        Text("${el.number}", fontSize = 9.sp, color = OrcaColors.TextMuted)
                                        Text(el.symbol, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = if (sel) OrcaColors.Cobalt else OrcaColors.TextPrimary)
                                        Text(el.nameZh, fontSize = 10.sp, color = OrcaColors.TextSecondary)
                                    }
                                }
                            }
                            repeat(4 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

@Composable
private fun BakedFragmentLibraryDialog(
    fragments: List<BakedFragmentEntry>,
    onDismiss: () -> Unit,
    onLoadFragment: (BakedFragmentEntry) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(query, fragments) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) fragments else fragments.filter {
            it.displayName.lowercase().contains(q) ||
                it.formula.lowercase().contains(q) ||
                it.smiles.lowercase().contains(q)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("预烘焙 3D 片段库（共 ${fragments.size} 个）", "Baked 3D Fragment Library (${fragments.size})"), fontSize = 15.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text(tr("搜索名称 / 分子式 / SMILES（如 吡啶 / C6H6 / indole）", "Search name / formula / SMILES")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    filtered.take(80).forEach { entry ->
                        Surface(
                            onClick = { onLoadFragment(entry) },
                            shape = RoundedCornerShape(8.dp),
                            color = OrcaColors.SubtleSurface,
                            border = BorderStroke(1.dp, OrcaColors.Border),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(entry.displayName, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = OrcaColors.TextPrimary)
                                    Text("${entry.formula} · ${entry.atoms.size} ${tr("原子", "atoms")} · ${entry.smiles}", fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, color = OrcaColors.TextSecondary)
                                }
                                Text(tr("载入", "Load"), fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = OrcaColors.Cobalt)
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
}

@Composable
private fun GenerateAndSubmitDialog(
    atoms: List<Atom>,
    frozenAtoms: Set<Int>,
    formula: String,
    clusterConfigured: Boolean,
    initialSpec: OrcaJobSpec? = null,
    onDismiss: () -> Unit,
    onShareTextFile: (String, String, String) -> Unit,
    onEnqueueBatch: (String, String, String, Int, Int) -> Unit,
    onSubmit: (String, String, Int, Int) -> Unit,
) {
    val isEn = LocalIsEnglish.current
    val clipboard = LocalClipboardManager.current
    var task by remember(initialSpec) { mutableStateOf(initialSpec?.task ?: "Opt Freq") }
    var method by remember(initialSpec) { mutableStateOf(initialSpec?.method ?: "B3LYP") }
    var methodCategory by remember { mutableStateOf(MethodCategory.ALL) }
    var methodQuery by remember { mutableStateOf("") }
    var basis by remember(initialSpec) { mutableStateOf(initialSpec?.basis ?: "def2-SVP") }
    var dispersion by remember(initialSpec) { mutableStateOf(initialSpec?.dispersion ?: "D3BJ") }
    var solvent by remember(initialSpec) { mutableStateOf(initialSpec?.solvent ?: "") }
    var chargeStr by remember(initialSpec) { mutableStateOf((initialSpec?.charge ?: 0).toString()) }
    var multStr by remember(initialSpec) { mutableStateOf((initialSpec?.multiplicity ?: 1).toString()) }
    var coresStr by remember(initialSpec) { mutableStateOf((initialSpec?.nprocs ?: 8).toString()) }
    var maxcoreStr by remember(initialSpec) { mutableStateOf((initialSpec?.maxcoreMb ?: 2000).toString()) }
    var selectedKws by remember(initialSpec) { mutableStateOf(initialSpec?.selectedKeywords ?: setOf("TightSCF")) }
    var customExtraKw by remember(initialSpec) { mutableStateOf(initialSpec?.extraKeywords ?: "") }
    var customBlock by remember(initialSpec) { mutableStateOf(initialSpec?.customBlock ?: "") }
    var mixedRules by remember(initialSpec) { mutableStateOf(initialSpec?.mixedBasisRules ?: emptyList()) }
    val uniqueElements = remember(atoms) { atoms.map { it.symbol }.distinct() }
    var ruleElem by remember(uniqueElements) { mutableStateOf(uniqueElements.firstOrNull() ?: "Fe") }
    var ruleBasis by remember { mutableStateOf("def2-TZVP") }
    var ruleEcp by remember { mutableStateOf("") }
    var multiJobIdx by remember { mutableIntStateOf(0) }

    // EField / QField / SmearTemp 参数
    var efX by remember { mutableStateOf("0.0") }
    var efY by remember { mutableStateOf("0.0") }
    var efZ by remember { mutableStateOf("0.01") }
    var qfStr by remember { mutableStateOf("0.0, 0.0, 0.01, 0.0, 0.0, 0.0") }
    var smearStr by remember { mutableStateOf("5000") }

    var copiedHint by remember { mutableStateOf(false) }

    val parsedQField = remember(qfStr) {
        val vals = qfStr.split(",", " ").mapNotNull { it.trim().toDoubleOrNull() }
        if (vals.size >= 6) vals.take(6).toDoubleArray() else doubleArrayOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
    }

    val spec = OrcaJobSpec(
        task = task,
        method = method,
        basis = basis,
        dispersion = dispersion,
        solvent = solvent,
        charge = chargeStr.toIntOrNull() ?: 0,
        multiplicity = (multStr.toIntOrNull() ?: 1).coerceAtLeast(1),
        nprocs = (coresStr.toIntOrNull() ?: 8).coerceIn(1, 256),
        maxcoreMb = (maxcoreStr.toIntOrNull() ?: 2000).coerceIn(256, 65536),
        selectedKeywords = selectedKws,
        extraKeywords = customExtraKw,
        frozenAtoms = frozenAtoms,
        mixedBasisRules = mixedRules,
        eField = if ("EField" in selectedKws) Triple(efX.toDoubleOrNull() ?: 0.0, efY.toDoubleOrNull() ?: 0.0, efZ.toDoubleOrNull() ?: 0.0) else null,
        qField = if ("QField" in selectedKws) parsedQField else null,
        smearTempK = if ("SmearTemp" in selectedKws) smearStr.toDoubleOrNull() else null,
        customBlock = customBlock,
        chainedSteps = OrcaInputGenerator.multiJobPresets.getOrNull(multiJobIdx)?.second.orEmpty(),
    )
    val inpText = remember(atoms, spec) { OrcaInputGenerator.generate(atoms, spec) }
    val basisCheck = remember(basis, method, atoms, mixedRules) {
        val coveredByRules = mixedRules.filter { it.basis.isNotBlank() }.map { it.element.lowercase() }.toSet()
        val uncoveredAtoms = atoms.filterNot { it.symbol.lowercase() in coveredByRules }
        BasisValidator.check(basis, method, uncoveredAtoms)
    }
    val filteredMethods = remember(methodQuery, methodCategory) {
        OrcaInputGenerator.searchMethods(methodQuery, methodCategory)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("完整 ORCA 输入生成与超算提交", "ORCA Input Builder & HPC Submit"), fontSize = 15.5.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!basisCheck.isCovered) {
                    Surface(
                        color = OrcaColors.CrimsonSoft,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, OrcaColors.Crimson),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = tr(
                                "基组覆盖警告：基组 $basis 不支持元素 ${basisCheck.missingElements.joinToString(", ")}，建议改用 ${basisCheck.recommendation}！",
                                "Basis Warning: $basis does not cover ${basisCheck.missingElements.joinToString(", ")}. Recommended: ${basisCheck.recommendation}",
                            ),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = OrcaColors.Crimson,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                }
                Text("任务类型", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = OrcaColors.TextSecondary)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    OrcaInputGenerator.taskPresets.forEach { t ->
                        FilterChip(selected = task == t, onClick = { task = t }, label = { Text(t, fontSize = 11.sp) })
                    }
                }
                Text(tr("理论方法分类与检索（27 种泛函 / 波函数）", "Method Catalog & Search (27 Methods)"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = OrcaColors.TextSecondary)
                OutlinedTextField(
                    value = methodQuery,
                    onValueChange = { methodQuery = it },
                    label = { Text(tr("搜索方法或别名（如 B3LYP / 3c / DLPNO / xTB）", "Search method or alias (e.g. B3LYP / 3c / DLPNO)")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    MethodCategory.entries.forEach { cat ->
                        FilterChip(
                            selected = methodCategory == cat,
                            onClick = { methodCategory = cat },
                            label = { Text(if (isEn) cat.labelEn else cat.labelZh, fontSize = 10.5.sp) },
                        )
                    }
                }
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    filteredMethods.forEach { entry ->
                        FilterChip(
                            selected = method == entry.token,
                            onClick = { method = entry.token },
                            label = { Text(entry.token, fontSize = 11.sp) },
                        )
                    }
                }
                OrcaInputGenerator.methodCatalog.firstOrNull { it.token.equals(method, true) }?.let { activeEntry ->
                    Text(
                        text = "${activeEntry.token} · ${if (isEn) activeEntry.summaryEn else activeEntry.summaryZh}",
                        fontSize = 11.sp,
                        color = OrcaColors.Cobalt,
                    )
                }
                Text(tr("基组、色散与隐式溶剂 (CPCM)", "Basis Set, Dispersion & Solvent (CPCM)"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = OrcaColors.TextSecondary)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    OrcaInputGenerator.basisPresets.filter { it.isNotEmpty() }.forEach { b ->
                        FilterChip(selected = basis == b, onClick = { basis = b }, label = { Text(b, fontSize = 11.sp) })
                    }
                }
                // 混合基组与有效核势（%basis NewGTO / NewECP，对齐 1.1.3）
                Text(tr("混合基组与赝势规则 (%basis NewGTO / NewECP)", "Mixed Basis & ECP Rules (%basis)"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = OrcaColors.TextSecondary)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    (uniqueElements.ifEmpty { listOf("Fe", "Pd", "Pt", "I") }).forEach { el ->
                        FilterChip(selected = ruleElem == el, onClick = { ruleElem = el }, label = { Text(el, fontSize = 11.sp) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = ruleBasis,
                        onValueChange = { ruleBasis = it },
                        label = { Text(tr("元素基组 NewGTO", "NewGTO Basis")) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = ruleEcp,
                        onValueChange = { ruleEcp = it },
                        label = { Text(tr("赝势 ECP(可选)", "NewECP (opt)")) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(
                        onClick = {
                            val el = ruleElem.trim()
                            if (el.isNotEmpty() && (ruleBasis.isNotBlank() || ruleEcp.isNotBlank())) {
                                mixedRules = mixedRules.filterNot { it.element.equals(el, true) } +
                                    MixedBasisRule(el, ruleBasis.trim(), ruleEcp.trim())
                            }
                        },
                    ) {
                        Text(tr("添加", "Add"), fontSize = 11.sp)
                    }
                }
                if (mixedRules.isNotEmpty()) {
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        mixedRules.forEach { rule ->
                            val lbl = buildString {
                                append(rule.element).append(": ")
                                if (rule.basis.isNotBlank()) append(rule.basis)
                                if (rule.ecp.isNotBlank()) append(" / ECP:").append(rule.ecp)
                                append(" ×")
                            }
                            FilterChip(
                                selected = true,
                                onClick = { mixedRules = mixedRules.filterNot { it.element == rule.element } },
                                label = { Text(lbl, fontSize = 10.5.sp) },
                            )
                        }
                    }
                }
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    OrcaInputGenerator.dispersionPresets.forEach { d ->
                        FilterChip(selected = dispersion == d, onClick = { dispersion = d }, label = { Text(d.ifEmpty { tr("无色散", "No Disp") }, fontSize = 11.sp) })
                    }
                    OrcaInputGenerator.solventPresets.forEach { s ->
                        FilterChip(selected = solvent == s, onClick = { solvent = s }, label = { Text(s.ifEmpty { tr("气相", "Gas") }, fontSize = 11.sp) })
                    }
                }

                // 28 个高频附加关键词开关胶囊
                Text(tr("高频附加关键词（28 项 · 对齐 1.1.3）", "Quick Extra Keywords (28)"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = OrcaColors.TextSecondary)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    OrcaInputGenerator.quickExtraKeywords.forEach { opt ->
                        val on = opt.token in selectedKws
                        FilterChip(
                            selected = on,
                            onClick = {
                                selectedKws = if (on) selectedKws - opt.token else selectedKws + opt.token
                            },
                            label = { Text(opt.token, fontSize = 10.5.sp) },
                        )
                    }
                }

                // 外场与电子展宽动态参数行
                if ("EField" in selectedKws) {
                    Text("外加电场 EField (a.u.)", fontSize = 11.5.sp, color = OrcaColors.Cobalt)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(value = efX, onValueChange = { efX = it }, label = { Text("Ex") }, modifier = Modifier.weight(1f), singleLine = true)
                        OutlinedTextField(value = efY, onValueChange = { efY = it }, label = { Text("Ey") }, modifier = Modifier.weight(1f), singleLine = true)
                        OutlinedTextField(value = efZ, onValueChange = { efZ = it }, label = { Text("Ez") }, modifier = Modifier.weight(1f), singleLine = true)
                    }
                }
                if ("QField" in selectedKws) {
                    OutlinedTextField(
                        value = qfStr,
                        onValueChange = { qfStr = it },
                        label = { Text("四极场 QField (XX,YY,ZZ,XY,XZ,YZ)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if ("SmearTemp" in selectedKws) {
                    OutlinedTextField(
                        value = smearStr,
                        onValueChange = { smearStr = it },
                        label = { Text("电子展宽温度 SmearTemp (K)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                // 多步串联 $new_job 预设
                Text("多任务串联 (\$new_job)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = OrcaColors.TextSecondary)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    OrcaInputGenerator.multiJobPresets.forEachIndexed { idx, (label, _) ->
                        FilterChip(selected = multiJobIdx == idx, onClick = { multiJobIdx = idx }, label = { Text(label, fontSize = 11.sp) })
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = chargeStr, onValueChange = { chargeStr = it }, label = { Text("电荷") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(value = multStr, onValueChange = { multStr = it }, label = { Text("多重度") }, modifier = Modifier.weight(1f), singleLine = true)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = coresStr, onValueChange = { coresStr = it }, label = { Text("核数") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(value = maxcoreStr, onValueChange = { maxcoreStr = it }, label = { Text("单核 MB") }, modifier = Modifier.weight(1f), singleLine = true)
                }
                OutlinedTextField(
                    value = customExtraKw,
                    onValueChange = { customExtraKw = it },
                    label = { Text("手动附加关键词（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = customBlock,
                    onValueChange = { customBlock = it },
                    label = { Text("自定义 % 控制块（如 %scf / %geom / %tddft）") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text(
                    text = if (frozenAtoms.isNotEmpty()) {
                        "已自动写入 ${frozenAtoms.size} 个冻结原子约束（%geom Constraints）"
                    } else {
                        "输入预览（手机端不运行本地 ORCA，可直接提交超算或分享）"
                    },
                    fontSize = 11.sp,
                    color = if (frozenAtoms.isNotEmpty()) OrcaColors.Cobalt else OrcaColors.TextMuted,
                )
                Surface(
                    color = OrcaColors.SubtleSurface,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, OrcaColors.Border),
                ) {
                    Text(
                        text = inpText,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        color = OrcaColors.TextPrimary,
                        modifier = Modifier.padding(8.dp),
                    )
                }
                if (copiedHint) {
                    Text("已复制到剪贴板", fontSize = 12.sp, color = OrcaColors.Emerald, fontWeight = FontWeight.SemiBold)
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedButton(onClick = {
                        val stem = DocumentExporter.sanitizeStem(formula)
                        onShareTextFile("$stem.inp", inpText, "text/plain")
                    }) { Text("分享 .inp", fontSize = 11.5.sp) }
                    OutlinedButton(onClick = {
                        val stem = DocumentExporter.sanitizeStem(formula)
                        onShareTextFile("$stem.xyz", DocumentExporter.toXyz(atoms, formula), "chemical/x-xyz")
                    }) { Text("分享 .xyz", fontSize = 11.5.sp) }
                    OutlinedButton(onClick = {
                        onEnqueueBatch("${formula}_${task.replace(' ', '_')}", inpText, formula, spec.nprocs, spec.maxcoreMb)
                    }) { Text("加入批量队列", fontSize = 11.5.sp) }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(inpText, formula, spec.nprocs, spec.maxcoreMb) },
                enabled = clusterConfigured,
            ) {
                Text(if (clusterConfigured) "提交到超算" else "请先配超算")
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(inpText))
                    copiedHint = true
                }) {
                    Text("复制 .inp")
                }
                TextButton(onClick = onDismiss) {
                    Text("关闭")
                }
            }
        },
    )
}
