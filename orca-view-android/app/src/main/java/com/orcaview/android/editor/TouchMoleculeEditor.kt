package com.orcaview.android.editor

import com.orcaview.android.core.Atom
import com.orcaview.android.core.Bond
import com.orcaview.android.core.BondPerceiver
import com.orcaview.android.core.Elements
import com.orcaview.android.core.ForceFieldCleanup
import com.orcaview.android.core.GeometryMeasure
import com.orcaview.android.core.SampleMolecules
import com.orcaview.android.core.SymmetryAnalyzer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

enum class TouchEditTool(val labelZh: String, val labelEn: String, val hintZh: String, val hintEn: String) {
    ATTACH("连接原子", "Attach", "点击任意原子，在其空闲方向自动成键添加新原子", "Tap an atom to attach the active element"),
    REPLACE("替换元素", "Replace", "点击任意原子，将其替换为下方选中的元素", "Tap an atom to replace its element"),
    GEOMETRY("几何精调", "Geom/Bond", "依次点选 2/3/4 个原子调整键长、键角、二面角或手改键级", "Tap 2/3/4 atoms to adjust bond/angle/dihedral or bond order"),
    FREEZE("冻结约束", "Freeze", "点击原子切换冻结/解冻（生成 %geom Constraints）", "Tap atoms to toggle %geom Constraints freeze"),
    DELETE("删除原子", "Delete", "点击任意原子将其移除", "Tap an atom to delete it"),
}

data class EditorState(
    val atoms: List<Atom> = SampleMolecules.ethanolAtoms,
    val selectedAtom: Int? = null,
    val selectedAtoms: List<Int> = emptyList(),
    val bondOrderOverrides: Map<Pair<Int, Int>, Int> = emptyMap(),
    val frozenAtoms: Set<Int> = emptySet(),
    val atomGroups: Map<String, Set<Int>> = emptyMap(),
    val activeElement: String = "C",
    val activeTool: TouchEditTool = TouchEditTool.ATTACH,
    val pointGroupHint: String = "Cs",
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val statusText: String = "单手编辑：选好下方元素或完整周期表后点击原子即可操作",
) {
    fun effectiveBonds(): List<Bond> {
        val base = BondPerceiver.perceive(atoms).toMutableList()
        for ((pair, order) in bondOrderOverrides) {
            val (a, b) = if (pair.first <= pair.second) pair else (pair.second to pair.first)
            if (a !in atoms.indices || b !in atoms.indices || a == b) continue
            val idx = base.indexOfFirst { (it.i == a && it.j == b) || (it.i == b && it.j == a) }
            if (order <= 0) {
                if (idx >= 0) base.removeAt(idx)
            } else if (idx >= 0) {
                base[idx] = base[idx].copy(order = order)
            } else {
                base.add(Bond(a, b, order))
            }
        }
        return base
    }
}

/**
 * 专为手机触屏设计的全能分子编辑器（彻底取消桌面轮盘和右键菜单）：
 * - 连接 / 替换 / 冻结约束 / 删除四模式；
 * - 118 元素完整周期表 + 14 个常用官能团/环系快捷接入；
 * - 原子群（按元素分组、选区建群、批量冻结/解冻）；
 * - 一键自动补氢、力场规整、点群识别与一键对称化 + 50 步撤销/重做。
 */
class TouchMoleculeEditor(initialAtoms: List<Atom> = SampleMolecules.ethanolAtoms) {
    private val undoStack = ArrayDeque<Pair<List<Atom>, Set<Int>>>()
    private val redoStack = ArrayDeque<Pair<List<Atom>, Set<Int>>>()
    private var currentAtoms: List<Atom> = initialAtoms
    private var frozenAtoms: Set<Int> = emptySet()
    private var bondOrderOverrides: MutableMap<Pair<Int, Int>, Int> = linkedMapOf()
    private var atomGroups: MutableMap<String, Set<Int>> = linkedMapOf()
    private var selectedAtom: Int? = null
    private var selectedAtoms: MutableList<Int> = mutableListOf()
    private var activeElement: String = "C"
    private var activeTool: TouchEditTool = TouchEditTool.ATTACH
    private var statusText: String = "已加载初始结构，可直接点击原子进行编辑"

    fun snapshot(): EditorState {
        val pg = if (currentAtoms.size in 1..120) SymmetryAnalyzer.analyze(currentAtoms, 0.15).pointGroup else "—"
        return EditorState(
            atoms = currentAtoms,
            selectedAtom = selectedAtom,
            selectedAtoms = selectedAtoms.toList(),
            bondOrderOverrides = bondOrderOverrides.toMap(),
            frozenAtoms = frozenAtoms,
            atomGroups = atomGroups.toMap(),
            activeElement = activeElement,
            activeTool = activeTool,
            pointGroupHint = pg,
            canUndo = undoStack.isNotEmpty(),
            canRedo = redoStack.isNotEmpty(),
            statusText = statusText,
        )
    }

    fun setElement(symbol: String): EditorState {
        val info = Elements.lookup(symbol)
        activeElement = info.symbol
        statusText = "当前元素：${info.symbol}（${info.nameZh}，原子序数 ${info.number}）"
        return snapshot()
    }

    fun setTool(tool: TouchEditTool): EditorState {
        activeTool = tool
        statusText = tool.hintZh
        return snapshot()
    }

    fun loadTemplate(name: String, atoms: List<Atom>): EditorState {
        atomGroups.clear()
        bondOrderOverrides.clear()
        selectedAtoms.clear()
        commit(atoms, emptySet(), "已切换模板：$name（${atoms.size} 原子）")
        return snapshot()
    }

    fun clearSelection(): EditorState {
        selectedAtom = null
        selectedAtoms.clear()
        return snapshot()
    }

    fun setManualBondOrder(i: Int, j: Int, order: Int): EditorState {
        if (i !in currentAtoms.indices || j !in currentAtoms.indices || i == j) return snapshot()
        val key = if (i < j) i to j else j to i
        bondOrderOverrides[key] = order
        val name = when (order) {
            0 -> "断开化学键"
            1 -> "单键"
            2 -> "双键"
            3 -> "三键"
            4 -> "芳香键"
            else -> "键级 $order"
        }
        statusText = "已将 #${i + 1}-${j + 1} 设为 $name"
        return snapshot()
    }

    /** 精确调整两原子间距（同步平移 B 侧连通子图，环内仅移动 B） */
    fun setBondLength(idxA: Int, idxB: Int, targetAng: Double): EditorState {
        if (idxA !in currentAtoms.indices || idxB !in currentAtoms.indices || idxA == idxB) return snapshot()
        val a = currentAtoms[idxA]; val b = currentAtoms[idxB]
        val dx = b.x - a.x; val dy = b.y - a.y; val dz = b.z - a.z
        val cur = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-5)
        val clamped = targetAng.coerceIn(0.6, 5.0)
        val shift = clamped - cur
        val ux = dx / cur; val uy = dy / cur; val uz = dz / cur
        val movable = connectedSubtree(idxB, blocked = idxA)
        val next = currentAtoms.mapIndexed { idx, atom ->
            if (idx in movable) atom.copy(x = atom.x + ux * shift, y = atom.y + uy * shift, z = atom.z + uz * shift) else atom
        }
        commit(next, frozenAtoms, "键长 #${idxA + 1}-#${idxB + 1} 已调至 ${"%.3f".format(clamped)} Å")
        return snapshot()
    }

    /** 精确调整三原子键角 ∠A-B-C（围绕 (A-B)×(C-B) 旋转 C 侧连通子图） */
    fun setBondAngle(idxA: Int, idxB: Int, idxC: Int, targetDeg: Double): EditorState {
        if (idxA !in currentAtoms.indices || idxB !in currentAtoms.indices || idxC !in currentAtoms.indices) return snapshot()
        val a = currentAtoms[idxA]; val b = currentAtoms[idxB]; val c = currentAtoms[idxC]
        val curDeg = GeometryMeasure.angleDeg(a, b, c)
        val clamped = targetDeg.coerceIn(30.0, 179.5)
        val deltaRad = Math.toRadians(clamped - curDeg)
        val v1x = a.x - b.x; val v1y = a.y - b.y; val v1z = a.z - b.z
        val v2x = c.x - b.x; val v2y = c.y - b.y; val v2z = c.z - b.z
        val ax = normalize(v1y * v2z - v1z * v2y, v1z * v2x - v1x * v2z, v1x * v2y - v1y * v2x)
        val movable = connectedSubtree(idxC, blocked = idxB)
        val next = currentAtoms.mapIndexed { idx, atom ->
            if (idx in movable) rotateAroundAxis(atom, b, ax, deltaRad) else atom
        }
        commit(next, frozenAtoms, "键角 ∠(${idxA + 1}-${idxB + 1}-${idxC + 1}) 已调至 ${"%.1f".format(clamped)}°")
        return snapshot()
    }

    /** 精确调整四原子二面角 A-B-C-D（围绕 B→C 轴旋转 D 侧连通子图） */
    fun setDihedralAngle(idxA: Int, idxB: Int, idxC: Int, idxD: Int, targetDeg: Double): EditorState {
        if (listOf(idxA, idxB, idxC, idxD).any { it !in currentAtoms.indices }) return snapshot()
        val a = currentAtoms[idxA]; val b = currentAtoms[idxB]; val c = currentAtoms[idxC]; val d = currentAtoms[idxD]
        val curDeg = GeometryMeasure.dihedralDeg(a, b, c, d)
        val clamped = targetDeg.coerceIn(-180.0, 180.0)
        val deltaRad = Math.toRadians(clamped - curDeg)
        val axis = normalize(c.x - b.x, c.y - b.y, c.z - b.z)
        val movable = connectedSubtree(idxD, blocked = idxC)
        val next = currentAtoms.mapIndexed { idx, atom ->
            if (idx in movable) rotateAroundAxis(atom, c, axis, deltaRad) else atom
        }
        commit(next, frozenAtoms, "二面角 (${idxA + 1}-${idxB + 1}-${idxC + 1}-${idxD + 1}) 已调至 ${"%.1f".format(clamped)}°")
        return snapshot()
    }

    private fun connectedSubtree(start: Int, blocked: Int): Set<Int> {
        val bonds = BondPerceiver.perceive(currentAtoms)
        val adj = Array(currentAtoms.size) { mutableListOf<Int>() }
        for (bd in bonds) {
            if ((bd.i == start && bd.j == blocked) || (bd.i == blocked && bd.j == start)) continue
            adj[bd.i].add(bd.j); adj[bd.j].add(bd.i)
        }
        val visited = mutableSetOf(start)
        val q = ArrayDeque<Int>().apply { add(start) }
        while (q.isNotEmpty()) {
            val u = q.removeFirst()
            for (v in adj[u]) {
                if (v == blocked) return setOf(start) // 成环时仅移动端点原子
                if (visited.add(v)) q.add(v)
            }
        }
        return visited
    }

    private fun rotateAroundAxis(atom: Atom, pivot: Atom, axis: Triple<Double, Double, Double>, angleRad: Double): Atom {
        val px = atom.x - pivot.x; val py = atom.y - pivot.y; val pz = atom.z - pivot.z
        val (kx, ky, kz) = axis
        val c = cos(angleRad); val s = sin(angleRad)
        val dot = kx * px + ky * py + kz * pz
        val cx = ky * pz - kz * py; val cy = kz * px - kx * pz; val cz = kx * py - ky * px
        return atom.copy(
            x = pivot.x + px * c + cx * s + kx * dot * (1.0 - c),
            y = pivot.y + py * c + cy * s + ky * dot * (1.0 - c),
            z = pivot.z + pz * c + cz * s + kz * dot * (1.0 - c),
        )
    }

    fun clearFrozenAtoms(): EditorState {
        if (frozenAtoms.isEmpty()) return snapshot()
        commit(currentAtoms, emptySet(), "已解除全部冻结约束")
        return snapshot()
    }

    /** 按元素或全部重原子快速创建/冻结原子群 */
    fun freezeByElement(symbol: String): EditorState {
        val matching = currentAtoms.indices.filter { currentAtoms[it].symbol.equals(symbol, true) }.toSet()
        if (matching.isEmpty()) {
            statusText = "当前结构中不含 $symbol 原子"
            return snapshot()
        }
        val groupName = "元素 $symbol (${matching.size})"
        atomGroups[groupName] = matching
        val nextFrozen = if (frozenAtoms.containsAll(matching)) frozenAtoms - matching else frozenAtoms + matching
        val action = if (nextFrozen.size > frozenAtoms.size) "冻结" else "解冻"
        commit(currentAtoms, nextFrozen, "已$action $groupName 原子群（共冻结 ${nextFrozen.size} 个）")
        return snapshot()
    }

    fun freezeHeavyAtoms(): EditorState {
        val heavy = currentAtoms.indices.filter { !currentAtoms[it].symbol.equals("H", true) }.toSet()
        if (heavy.isEmpty()) return snapshot()
        atomGroups["全部重原子 (${heavy.size})"] = heavy
        commit(currentAtoms, heavy, "已冻结全部重原子（${heavy.size} 个，仅放开氢原子优化）")
        return snapshot()
    }

    fun symmetrize(toleranceAng: Double = 0.20): EditorState {
        if (currentAtoms.size < 2) return snapshot()
        val (symAtoms, res) = SymmetryAnalyzer.symmetrize(currentAtoms, toleranceAng)
        commit(symAtoms, frozenAtoms, "已按点群 ${res.pointGroup} 完成一键对称化（偏差 ${"%.3f".format(res.maxDeviationAng)} Å）")
        return snapshot()
    }

    fun onTapAtom(atomIndex: Int?): EditorState {
        if (atomIndex == null) {
            selectedAtom = null
            selectedAtoms.clear()
            if (currentAtoms.isEmpty()) {
                commit(listOf(Atom(activeElement, 0.0, 0.0, 0.0)), emptySet(), "已在原点放置首个 $activeElement 原子")
            }
            return snapshot()
        }
        if (atomIndex !in currentAtoms.indices) return snapshot()
        selectedAtom = atomIndex

        return when (activeTool) {
            TouchEditTool.GEOMETRY -> {
                if (atomIndex in selectedAtoms) {
                    selectedAtoms.remove(atomIndex)
                } else {
                    if (selectedAtoms.size >= 4) selectedAtoms.clear()
                    selectedAtoms.add(atomIndex)
                }
                statusText = when (selectedAtoms.size) {
                    0 -> "已清空选区，请依次点选 2/3/4 个原子"
                    1 -> "已选 #${selectedAtoms[0] + 1}，再选 1 个可调键长或改键级"
                    2 -> "已选 2 原子：可用下方滑块调键长或切换单/双/三键"
                    3 -> "已选 3 原子：可用下方滑块调键角，再选 1 个可调二面角"
                    else -> "已选 4 原子：可用下方滑块精确调整二面角"
                }
                snapshot()
            }
            TouchEditTool.REPLACE -> {
                val old = currentAtoms[atomIndex]
                if (old.symbol == activeElement) {
                    statusText = "原子 #${atomIndex + 1} 已经是 $activeElement"
                    snapshot()
                } else {
                    val next = currentAtoms.toMutableList()
                    next[atomIndex] = old.copy(symbol = activeElement)
                    commit(next, frozenAtoms, "已将 #${atomIndex + 1} ${old.symbol} 替换为 $activeElement")
                    snapshot()
                }
            }
            TouchEditTool.FREEZE -> {
                val nextFrozen = if (atomIndex in frozenAtoms) frozenAtoms - atomIndex else frozenAtoms + atomIndex
                val label = if (atomIndex in nextFrozen) "冻结" else "解冻"
                commit(currentAtoms, nextFrozen, "已$label #${atomIndex + 1} ${currentAtoms[atomIndex].symbol}（当前共冻结 ${nextFrozen.size} 个）")
                snapshot()
            }
            TouchEditTool.DELETE -> {
                val removed = currentAtoms[atomIndex]
                val next = currentAtoms.toMutableList().apply { removeAt(atomIndex) }
                val remappedFrozen = frozenAtoms.mapNotNull { idx ->
                    when {
                        idx == atomIndex -> null
                        idx > atomIndex -> idx - 1
                        else -> idx
                    }
                }.toSet()
                selectedAtom = null
                commit(next, remappedFrozen, "已删除 #${atomIndex + 1} ${removed.symbol}")
                snapshot()
            }
            TouchEditTool.ATTACH -> {
                val anchor = currentAtoms[atomIndex]
                val dir = findOpenDirection(atomIndex, currentAtoms)
                val bondLen = (Elements.lookup(anchor.symbol).covalentRadius +
                    Elements.lookup(activeElement).covalentRadius).toDouble().coerceIn(0.95, 2.4)
                val newAtom = Atom(
                    symbol = activeElement,
                    x = anchor.x + dir.first * bondLen,
                    y = anchor.y + dir.second * bondLen,
                    z = anchor.z + dir.third * bondLen,
                )
                val next = currentAtoms + newAtom
                selectedAtom = next.lastIndex
                commit(next, frozenAtoms, "已在 #${atomIndex + 1} ${anchor.symbol} 上连接 $activeElement（键长 ${"%.2f".format(bondLen)} Å）")
                snapshot()
            }
        }
    }

    fun saturateHydrogens(): EditorState {
        if (currentAtoms.isEmpty()) return snapshot()
        val working = currentAtoms.toMutableList()
        var added = 0
        val originalCount = working.size
        for (i in 0 until originalCount) {
            val atom = working[i]
            val sym = atom.symbol
            val targetValence = when (sym) {
                "C", "Si" -> 4
                "N", "P", "B" -> 3
                "O", "S" -> 2
                else -> 0
            }
            if (targetValence == 0) continue
            val bonds = BondPerceiver.perceive(working)
            val currentDegree = bonds.count { it.i == i || it.j == i }
            val missing = (targetValence - currentDegree).coerceAtLeast(0)
            val chLen = (Elements.lookup(sym).covalentRadius + Elements.lookup("H").covalentRadius).toDouble()
            repeat(missing) {
                val dir = findOpenDirection(i, working)
                working.add(
                    Atom(
                        symbol = "H",
                        x = atom.x + dir.first * chLen,
                        y = atom.y + dir.second * chLen,
                        z = atom.z + dir.third * chLen,
                    )
                )
                added++
            }
        }
        if (added > 0) {
            commit(working, frozenAtoms, "已自动补全 $added 个氢原子")
        } else {
            statusText = "所有主族原子价键已饱和，无需补氢"
        }
        return snapshot()
    }

    fun cleanGeometry(): EditorState {
        if (currentAtoms.size < 2) return snapshot()
        val cleaned = ForceFieldCleanup.optimize(currentAtoms, steps = 150)
        // 保持冻结原子不动
        val merged = cleaned.mapIndexed { idx, a -> if (idx in frozenAtoms) currentAtoms[idx] else a }
        commit(merged, frozenAtoms, if (frozenAtoms.isEmpty()) "已完成三维构象力场规整" else "已完成非冻结原子力场规整")
        return snapshot()
    }

    /** 14 种常用有机/配位基团快捷接入（无轮盘单手触控） */
    fun attachFunctionalGroup(groupName: String): EditorState {
        if (currentAtoms.isEmpty()) return snapshot()
        val anchorIdx = selectedAtom?.takeIf { it in currentAtoms.indices } ?: currentAtoms.lastIndex
        val anchor = currentAtoms[anchorIdx]
        val dir = findOpenDirection(anchorIdx, currentAtoms)
        val working = currentAtoms.toMutableList()
        val bLen = (Elements.lookup(anchor.symbol).covalentRadius + 0.76).coerceIn(1.2, 1.8)
        val bx = anchor.x + dir.first * bLen
        val by = anchor.y + dir.second * bLen
        val bz = anchor.z + dir.third * bLen

        val (ux, uy, uz) = dir
        val refX = if (kotlin.math.abs(ux) < 0.8) 1.0 else 0.0
        val refY = if (kotlin.math.abs(ux) < 0.8) 0.0 else 1.0
        val v = normalize(uy * 0.0 - uz * refY, uz * refX - ux * 0.0, ux * refY - uy * refX)
        val w = normalize(uy * v.third - uz * v.second, uz * v.first - ux * v.third, ux * v.second - uy * v.first)
        fun pt(du: Double, dv: Double, dw: Double, sym: String) = Atom(
            sym,
            bx + du * ux + dv * v.first + dw * w.first,
            by + du * uy + dv * v.second + dw * w.second,
            bz + du * uz + dv * v.third + dw * w.third,
        )

        when (groupName) {
            "-CH3" -> {
                working.add(pt(0.0, 0.0, 0.0, "C"))
                working.add(pt(0.36, 1.03, 0.0, "H"))
                working.add(pt(0.36, -0.51, 0.89, "H"))
                working.add(pt(0.36, -0.51, -0.89, "H"))
            }
            "-CF3" -> {
                working.add(pt(0.0, 0.0, 0.0, "C"))
                working.add(pt(0.45, 1.25, 0.0, "F"))
                working.add(pt(0.45, -0.62, 1.08, "F"))
                working.add(pt(0.45, -0.62, -1.08, "F"))
            }
            "-OH" -> {
                working.add(pt(0.0, 0.0, 0.0, "O"))
                working.add(pt(0.35, 0.90, 0.0, "H"))
            }
            "-OCH3" -> {
                working.add(pt(0.0, 0.0, 0.0, "O"))
                working.add(pt(0.65, 1.25, 0.0, "C"))
                working.add(pt(1.73, 1.15, 0.0, "H"))
                working.add(pt(0.35, 1.78, 0.89, "H"))
                working.add(pt(0.35, 1.78, -0.89, "H"))
            }
            "-NH2" -> {
                working.add(pt(0.0, 0.0, 0.0, "N"))
                working.add(pt(0.38, 0.86, 0.35, "H"))
                working.add(pt(0.38, -0.86, 0.35, "H"))
            }
            "-CHO" -> {
                working.add(pt(0.0, 0.0, 0.0, "C"))
                working.add(pt(0.60, 1.06, 0.0, "O"))
                working.add(pt(0.55, -0.95, 0.0, "H"))
            }
            "-CN" -> {
                working.add(pt(0.0, 0.0, 0.0, "C"))
                working.add(pt(1.16, 0.0, 0.0, "N"))
            }
            "-COOH" -> {
                working.add(pt(0.0, 0.0, 0.0, "C"))
                working.add(pt(0.62, 1.06, 0.0, "O"))
                working.add(pt(0.68, -1.16, 0.0, "O"))
                working.add(pt(1.62, -1.02, 0.0, "H"))
            }
            "-COCH3" -> {
                working.add(pt(0.0, 0.0, 0.0, "C"))
                working.add(pt(0.60, 1.06, 0.0, "O"))
                working.add(pt(0.75, -1.30, 0.0, "C"))
                working.add(pt(1.83, -1.20, 0.0, "H"))
                working.add(pt(0.45, -1.85, 0.89, "H"))
                working.add(pt(0.45, -1.85, -0.89, "H"))
            }
            "-NO2" -> {
                working.add(pt(0.0, 0.0, 0.0, "N"))
                working.add(pt(0.60, 1.06, 0.0, "O"))
                working.add(pt(0.60, -1.06, 0.0, "O"))
            }
            "-SO3H" -> {
                working.add(pt(0.0, 0.0, 0.0, "S"))
                working.add(pt(0.50, 1.35, 0.0, "O"))
                working.add(pt(0.50, -0.68, 1.17, "O"))
                working.add(pt(0.50, -0.72, -1.22, "O"))
                working.add(pt(1.45, -0.72, -1.35, "H"))
            }
            "-Ph" -> {
                working.add(pt(0.0, 0.0, 0.0, "C"))
                working.add(pt(0.70, 1.21, 0.0, "C"))
                working.add(pt(2.09, 1.21, 0.0, "C"))
                working.add(pt(2.79, 0.0, 0.0, "C"))
                working.add(pt(2.09, -1.21, 0.0, "C"))
                working.add(pt(0.70, -1.21, 0.0, "C"))
                working.add(pt(0.16, 2.15, 0.0, "H"))
                working.add(pt(2.63, 2.15, 0.0, "H"))
                working.add(pt(3.87, 0.0, 0.0, "H"))
                working.add(pt(2.63, -2.15, 0.0, "H"))
                working.add(pt(0.16, -2.15, 0.0, "H"))
            }
            "-Py" -> {
                working.add(pt(0.0, 0.0, 0.0, "C"))
                working.add(pt(0.70, 1.21, 0.0, "C"))
                working.add(pt(2.08, 1.21, 0.0, "C"))
                working.add(pt(2.75, 0.0, 0.0, "N"))
                working.add(pt(2.08, -1.21, 0.0, "C"))
                working.add(pt(0.70, -1.21, 0.0, "C"))
                working.add(pt(0.16, 2.15, 0.0, "H"))
                working.add(pt(2.62, 2.15, 0.0, "H"))
                working.add(pt(2.62, -2.15, 0.0, "H"))
                working.add(pt(0.16, -2.15, 0.0, "H"))
            }
            "-Cy" -> {
                // 椅式环己基骨架
                val r = 1.45
                for (k in 0 until 6) {
                    val ang = k * Math.PI / 3.0
                    val du = r * (1.0 - cos(ang))
                    val dv = r * sin(ang)
                    val dw = if (k % 2 == 0) 0.25 else -0.25
                    working.add(pt(du, dv, dw, "C"))
                }
            }
            else -> return snapshot()
        }
        selectedAtom = working.lastIndex
        commit(working, frozenAtoms, "已在 #${anchorIdx + 1} ${anchor.symbol} 接入 $groupName 基团")
        return snapshot()
    }

    fun undo(): EditorState {
        if (undoStack.isEmpty()) return snapshot()
        redoStack.addLast(currentAtoms to frozenAtoms)
        val prev = undoStack.removeLast()
        currentAtoms = prev.first
        frozenAtoms = prev.second
        selectedAtom = null
        statusText = "已撤销上一步编辑"
        return snapshot()
    }

    fun redo(): EditorState {
        if (redoStack.isEmpty()) return snapshot()
        undoStack.addLast(currentAtoms to frozenAtoms)
        val next = redoStack.removeLast()
        currentAtoms = next.first
        frozenAtoms = next.second
        selectedAtom = null
        statusText = "已重做编辑"
        return snapshot()
    }

    private fun commit(nextAtoms: List<Atom>, nextFrozen: Set<Int>, msg: String) {
        if (undoStack.size >= 50) undoStack.removeFirst()
        undoStack.addLast(currentAtoms to frozenAtoms)
        redoStack.clear()
        currentAtoms = nextAtoms
        frozenAtoms = nextFrozen
        statusText = msg
    }

    private fun findOpenDirection(anchorIdx: Int, atoms: List<Atom>): Triple<Double, Double, Double> {
        val anchor = atoms[anchorIdx]
        val bonds = BondPerceiver.perceive(atoms)
        val neighborDirs = bonds.mapNotNull { b ->
            val otherIdx = when {
                b.i == anchorIdx -> b.j
                b.j == anchorIdx -> b.i
                else -> null
            } ?: return@mapNotNull null
            val o = atoms[otherIdx]
            normalize(o.x - anchor.x, o.y - anchor.y, o.z - anchor.z)
        }
        if (neighborDirs.isEmpty()) return Triple(1.0, 0.0, 0.0)

        var bestDir = SPHERE_DIRECTIONS.first()
        var bestMaxDot = Double.POSITIVE_INFINITY
        for (cand in SPHERE_DIRECTIONS) {
            var maxDot = Double.NEGATIVE_INFINITY
            for (n in neighborDirs) {
                val dot = cand.first * n.first + cand.second * n.second + cand.third * n.third
                if (dot > maxDot) maxDot = dot
            }
            if (maxDot < bestMaxDot) {
                bestMaxDot = maxDot
                bestDir = cand
            }
        }
        return bestDir
    }

    private fun normalize(x: Double, y: Double, z: Double): Triple<Double, Double, Double> {
        val len = sqrt(x * x + y * y + z * z)
        return if (len < 1e-8) Triple(1.0, 0.0, 0.0) else Triple(x / len, y / len, z / len)
    }

    companion object {
        val quickGroups: List<String> = listOf(
            "-CH3", "-OH", "-NH2", "-COOH", "-NO2", "-Ph",
            "-CHO", "-CN", "-CF3", "-OCH3", "-COCH3", "-SO3H", "-Py", "-Cy",
        )

        private val SPHERE_DIRECTIONS: List<Triple<Double, Double, Double>> = buildList {
            for (ix in -1..1) {
                for (iy in -1..1) {
                    for (iz in -1..1) {
                        if (ix == 0 && iy == 0 && iz == 0) continue
                        val len = sqrt((ix * ix + iy * iy + iz * iz).toDouble())
                        add(Triple(ix / len, iy / len, iz / len))
                    }
                }
            }
        }
    }
}
