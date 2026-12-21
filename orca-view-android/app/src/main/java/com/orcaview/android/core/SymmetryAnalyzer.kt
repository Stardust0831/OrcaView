package com.orcaview.android.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 纯 Kotlin 分子点群对称性分析与一键对称化引擎：
 * - 基于质心与转动惯量张量特征分解（Jacobi 3×3 精确对角化），识别线型、球陀螺（Td/Oh/Ih）、
 *   对称陀螺与非对称陀螺分子的点群：C1, Cs, Ci, Cn, Cnv, Cnh, Dn, Dnh, Dnd, S2n, Td, Oh, Ih, C∞v, D∞h；
 * - 支持可调对称容差（Å）与一键对称化（群平均投影，消除微小坐标噪声）。
 */
data class SymmetryResult(
    val pointGroup: String,
    val rotorType: String,
    val principalAxisOrder: Int,
    val hasInversion: Boolean,
    val mirrorPlanesCount: Int,
    val maxDeviationAng: Double,
    val operationsCount: Int,
    val summaryZh: String,
)

object SymmetryAnalyzer {

    fun analyze(atoms: List<Atom>, toleranceAng: Double = 0.15): SymmetryResult {
        val n = atoms.size
        if (n == 0) return SymmetryResult("C1", "空结构", 1, false, 0, 0.0, 1, "空结构")
        if (n == 1) return SymmetryResult("Kh", "单原子", 0, true, 99, 0.0, 1, "单原子球对称")

        val (centered, com) = centerByMass(atoms)
        val (evals, evecs) = inertiaEigen(centered)
        val tol = toleranceAng.coerceIn(0.01, 1.0)

        // 检查反演中心 i
        val hasInv = isSymmetryOp(centered, { p -> Vec3(-p.x, -p.y, -p.z) }, tol)

        // 1. 线型分子（最小主转动惯量接近 0）
        if (evals[0] < 1e-3 * maxOf(1.0, evals[2])) {
            val pg = if (hasInv) "D∞h" else "C∞v"
            return SymmetryResult(
                pointGroup = pg,
                rotorType = "线型分子",
                principalAxisOrder = 0,
                hasInversion = hasInv,
                mirrorPlanesCount = if (hasInv) 1 else 0,
                maxDeviationAng = if (hasInv) measureMaxDev(centered, listOf<(Vec3) -> Vec3> { p -> Vec3(-p.x, -p.y, -p.z) }) else 0.0,
                operationsCount = if (hasInv) 4 else 2,
                summaryZh = "$pg（线型分子 · ${if (hasInv) "含反演中心" else "无反演中心"}）",
            )
        }

        // 2. 收集候选旋转轴和镜面法向（主惯性轴 + 原子矢量 + 同元素原子对中点/连线）
        val axes = collectCandidateAxes(centered, evecs)

        // 检测高对称立方群（球陀螺：三个主惯性矩近似相等）
        val isSphericalTop = abs(evals[2] - evals[0]) <= 0.05 * evals[2]
        if (isSphericalTop) {
            val c5Axes = findUniqueAxes(centered, axes, 5, tol)
            val c4Axes = findUniqueAxes(centered, axes, 4, tol)
            val c3Axes = findUniqueAxes(centered, axes, 3, tol)
            if (c5Axes.size >= 6) {
                val pg = if (hasInv) "Ih" else "I"
                return SymmetryResult(pg, "球陀螺", 5, hasInv, if (hasInv) 15 else 0, 0.0, if (hasInv) 120 else 60, "$pg（二十面体高对称）")
            }
            if (c4Axes.size >= 3 && c3Axes.size >= 4) {
                val pg = if (hasInv) "Oh" else "O"
                return SymmetryResult(pg, "球陀螺", 4, hasInv, if (hasInv) 9 else 0, 0.0, if (hasInv) 48 else 24, "$pg（八面体高对称）")
            }
            if (c3Axes.size >= 4) {
                val sigmaAxes = findMirrorNormals(centered, axes, tol)
                val pg = when {
                    hasInv -> "Th"
                    sigmaAxes.size >= 6 -> "Td"
                    else -> "T"
                }
                return SymmetryResult(pg, "球陀螺", 3, hasInv, sigmaAxes.size, 0.0, if (pg == "T") 12 else 24, "$pg（四面体高对称）")
            }
        }

        // 3. 一般点群：寻找最高阶主轴 Cn (n = 8 down to 2)
        var bestOrder = 1
        var principalAxis: Vec3? = null
        for (order in 8 downTo 2) {
            val found = findUniqueAxes(centered, axes, order, tol)
            if (found.isNotEmpty()) {
                bestOrder = order
                principalAxis = found.first()
                break
            }
        }

        val mirrors = findMirrorNormals(centered, axes, tol)

        if (bestOrder == 1) {
            val pg = when {
                hasInv -> "Ci"
                mirrors.isNotEmpty() -> "Cs"
                else -> "C1"
            }
            return SymmetryResult(
                pointGroup = pg,
                rotorType = classifyRotor(evals),
                principalAxisOrder = 1,
                hasInversion = hasInv,
                mirrorPlanesCount = mirrors.size,
                maxDeviationAng = 0.0,
                operationsCount = if (pg == "C1") 1 else 2,
                summaryZh = "$pg（${if (pg == "Cs") "含 1 个镜面" else if (pg == "Ci") "含反演中心" else "无非平凡对称性"}）",
            )
        }

        val pAxis = principalAxis!!
        // 检查垂直于主轴的 C2 轴（判断 D 群还是 C 群）
        val perpC2 = findUniqueAxes(centered, axes, 2, tol).filter { abs(it.dot(pAxis)) < 0.08 }
        val hasSigmaH = isSymmetryOp(centered, { p -> reflect(p, pAxis) }, tol)
        val sigmaVCount = mirrors.count { abs(it.dot(pAxis)) < 0.08 }
        val hasS2n = isSymmetryOp(centered, { p -> reflect(rotate(p, pAxis, PI / bestOrder), pAxis) }, tol)

        val pg = if (perpC2.size >= bestOrder || (bestOrder == 2 && perpC2.size >= 2)) {
            when {
                hasSigmaH -> "D${bestOrder}h"
                sigmaVCount >= bestOrder -> "D${bestOrder}d"
                else -> "D$bestOrder"
            }
        } else {
            when {
                hasSigmaH -> "C${bestOrder}h"
                sigmaVCount >= bestOrder -> "C${bestOrder}v"
                hasS2n -> "S${bestOrder * 2}"
                else -> "C$bestOrder"
            }
        }

        val ops = buildGroupOps(pg, pAxis, perpC2.firstOrNull(), mirrors.firstOrNull { abs(it.dot(pAxis)) < 0.08 }, bestOrder, hasInv, hasSigmaH)
        val dev = measureMaxDev(centered, ops)
        return SymmetryResult(
            pointGroup = pg,
            rotorType = classifyRotor(evals),
            principalAxisOrder = bestOrder,
            hasInversion = hasInv,
            mirrorPlanesCount = mirrors.size,
            maxDeviationAng = dev,
            operationsCount = ops.size,
            summaryZh = "$pg（主轴 C$bestOrder · ${mirrors.size} 镜面 · 最大偏差 ${"%.3f".format(dev)} Å）",
        )
    }

    /**
     * 一键对称化：将每个原子在已识别对称操作群下的像平均回自身位置，消除微小几何偏差。
     */
    fun symmetrize(atoms: List<Atom>, toleranceAng: Double = 0.20): Pair<List<Atom>, SymmetryResult> {
        if (atoms.size < 2) return atoms to analyze(atoms, toleranceAng)
        val (centered, com) = centerByMass(atoms)
        val (_, evecs) = inertiaEigen(centered)
        val tol = toleranceAng.coerceIn(0.02, 1.0)
        val axes = collectCandidateAxes(centered, evecs)
        val result = analyze(atoms, tol)

        val ops = mutableListOf<(Vec3) -> Vec3>({ it })
        if (result.hasInversion) ops.add { p -> Vec3(-p.x, -p.y, -p.z) }
        for (order in 2..6) {
            val found = findUniqueAxes(centered, axes, order, tol)
            for (ax in found.take(3)) {
                for (k in 1 until order) {
                    val ang = 2.0 * PI * k / order
                    ops.add { p -> rotate(p, ax, ang) }
                }
            }
        }
        val mirrors = findMirrorNormals(centered, axes, tol)
        for (m in mirrors.take(6)) {
            ops.add { p -> reflect(p, m) }
        }

        if (ops.size <= 1) return atoms to result

        val n = centered.size
        val accX = DoubleArray(n)
        val accY = DoubleArray(n)
        val accZ = DoubleArray(n)
        val counts = IntArray(n)

        for (op in ops) {
            for (i in 0 until n) {
                val mapped = op(centered[i].pos)
                var bestJ = -1
                var bestD2 = tol * tol * 4.0
                for (j in 0 until n) {
                    if (centered[j].symbol != centered[i].symbol) continue
                    val d2 = mapped.dist2(centered[j].pos)
                    if (d2 < bestD2) {
                        bestD2 = d2
                        bestJ = j
                    }
                }
                if (bestJ >= 0) {
                    accX[bestJ] += mapped.x
                    accY[bestJ] += mapped.y
                    accZ[bestJ] += mapped.z
                    counts[bestJ]++
                }
            }
        }

        val symmetrized = atoms.mapIndexed { i, orig ->
            if (counts[i] > 0) {
                Atom(
                    symbol = orig.symbol,
                    x = accX[i] / counts[i] + com.x,
                    y = accY[i] / counts[i] + com.y,
                    z = accZ[i] / counts[i] + com.z,
                )
            } else orig
        }
        return symmetrized to analyze(symmetrized, tol)
    }

    // ─── 内部几何与线性代数工具 ──────────────────────────────────────────────

    private data class Vec3(val x: Double, val y: Double, val z: Double) {
        fun norm(): Double = sqrt(x * x + y * y + z * z)
        fun normalized(): Vec3 {
            val n = norm()
            return if (n < 1e-12) Vec3(0.0, 0.0, 1.0) else Vec3(x / n, y / n, z / n)
        }
        fun dot(o: Vec3): Double = x * o.x + y * o.y + z * o.z
        fun cross(o: Vec3): Vec3 = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
        operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
        operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
        operator fun times(s: Double) = Vec3(x * s, y * s, z * s)
        fun dist2(o: Vec3): Double {
            val dx = x - o.x; val dy = y - o.y; val dz = z - o.z
            return dx * dx + dy * dy + dz * dz
        }
    }

    private data class CenteredAtom(val symbol: String, val mass: Double, val pos: Vec3)

    private fun centerByMass(atoms: List<Atom>): Pair<List<CenteredAtom>, Vec3> {
        var totalM = 0.0; var cx = 0.0; var cy = 0.0; var cz = 0.0
        val masses = DoubleArray(atoms.size) { Elements.atomicMass(atoms[it].symbol) }
        for (i in atoms.indices) {
            val m = masses[i]
            totalM += m; cx += m * atoms[i].x; cy += m * atoms[i].y; cz += m * atoms[i].z
        }
        val com = if (totalM > 0) Vec3(cx / totalM, cy / totalM, cz / totalM) else Vec3(0.0, 0.0, 0.0)
        val centered = atoms.mapIndexed { i, a ->
            CenteredAtom(a.symbol, masses[i], Vec3(a.x - com.x, a.y - com.y, a.z - com.z))
        }
        return centered to com
    }

    private fun inertiaEigen(atoms: List<CenteredAtom>): Pair<DoubleArray, List<Vec3>> {
        val m = Array(3) { DoubleArray(3) }
        for (a in atoms) {
            val x = a.pos.x; val y = a.pos.y; val z = a.pos.z
            val w = a.mass
            m[0][0] += w * (y * y + z * z)
            m[1][1] += w * (x * x + z * z)
            m[2][2] += w * (x * x + y * y)
            m[0][1] -= w * x * y; m[1][0] = m[0][1]
            m[0][2] -= w * x * z; m[2][0] = m[0][2]
            m[1][2] -= w * y * z; m[2][1] = m[1][2]
        }
        val v = Array(3) { i -> DoubleArray(3) { j -> if (i == j) 1.0 else 0.0 } }
        // 3x3 对称矩阵 Jacobi 对角化
        repeat(30) {
            var p = 0; var q = 1; var maxOff = abs(m[0][1])
            if (abs(m[0][2]) > maxOff) { p = 0; q = 2; maxOff = abs(m[0][2]) }
            if (abs(m[1][2]) > maxOff) { p = 1; q = 2; maxOff = abs(m[1][2]) }
            if (maxOff < 1e-12) return@repeat
            val app = m[p][p]; val aqq = m[q][q]; val apq = m[p][q]
            val tau = (aqq - app) / (2.0 * apq)
            val t = if (tau >= 0) 1.0 / (tau + sqrt(1.0 + tau * tau)) else -1.0 / (-tau + sqrt(1.0 + tau * tau))
            val c = 1.0 / sqrt(1.0 + t * t)
            val s = t * c
            m[p][p] = app - t * apq
            m[q][q] = aqq + t * apq
            m[p][q] = 0.0; m[q][p] = 0.0
            val r = 3 - p - q
            val arp = m[r][p]; val arq = m[r][q]
            m[r][p] = c * arp - s * arq; m[p][r] = m[r][p]
            m[r][q] = s * arp + c * arq; m[q][r] = m[r][q]
            for (k in 0..2) {
                val vkp = v[k][p]; val vkq = v[k][q]
                v[k][p] = c * vkp - s * vkq
                v[k][q] = s * vkp + c * vkq
            }
        }
        val order = listOf(0, 1, 2).sortedBy { m[it][it] }
        val evals = DoubleArray(3) { m[order[it]][order[it]] }
        val evecs = order.map { col -> Vec3(v[0][col], v[1][col], v[2][col]).normalized() }
        return evals to evecs
    }

    private fun collectCandidateAxes(atoms: List<CenteredAtom>, evecs: List<Vec3>): List<Vec3> {
        val raw = mutableListOf<Vec3>()
        raw.addAll(evecs)
        // 主轴角平分线
        raw.add((evecs[0] + evecs[1]).normalized())
        raw.add((evecs[0] - evecs[1]).normalized())
        raw.add((evecs[1] + evecs[2]).normalized())
        raw.add((evecs[1] - evecs[2]).normalized())
        raw.add((evecs[0] + evecs[2]).normalized())
        raw.add((evecs[0] - evecs[2]).normalized())

        val limit = minOf(atoms.size, 48)
        for (i in 0 until limit) {
            if (atoms[i].pos.norm() > 0.1) raw.add(atoms[i].pos.normalized())
        }
        for (i in 0 until minOf(atoms.size, 28)) {
            for (j in i + 1 until minOf(atoms.size, 28)) {
                if (atoms[i].symbol != atoms[j].symbol) continue
                val diff = atoms[i].pos - atoms[j].pos
                if (diff.norm() > 0.1) raw.add(diff.normalized())
                val mid = atoms[i].pos + atoms[j].pos
                if (mid.norm() > 0.1) raw.add(mid.normalized())
                val cross = atoms[i].pos.cross(atoms[j].pos)
                if (cross.norm() > 0.1) raw.add(cross.normalized())
            }
        }
        return deduplicateAxes(raw)
    }

    private fun deduplicateAxes(raw: List<Vec3>): List<Vec3> {
        val out = mutableListOf<Vec3>()
        for (a in raw) {
            if (out.none { abs(it.dot(a)) > 0.995 }) out.add(a)
        }
        return out
    }

    private fun rotate(p: Vec3, axis: Vec3, angleRad: Double): Vec3 {
        val c = cos(angleRad); val s = sin(angleRad)
        val dot = axis.dot(p)
        val cr = axis.cross(p)
        return Vec3(
            p.x * c + cr.x * s + axis.x * dot * (1.0 - c),
            p.y * c + cr.y * s + axis.y * dot * (1.0 - c),
            p.z * c + cr.z * s + axis.z * dot * (1.0 - c),
        )
    }

    private fun reflect(p: Vec3, normal: Vec3): Vec3 {
        val d = 2.0 * p.dot(normal)
        return Vec3(p.x - d * normal.x, p.y - d * normal.y, p.z - d * normal.z)
    }

    private fun isSymmetryOp(atoms: List<CenteredAtom>, op: (Vec3) -> Vec3, tol: Double): Boolean {
        val tol2 = tol * tol
        for (a in atoms) {
            val q = op(a.pos)
            var matched = false
            for (b in atoms) {
                if (b.symbol == a.symbol && q.dist2(b.pos) <= tol2) {
                    matched = true
                    break
                }
            }
            if (!matched) return false
        }
        return true
    }

    private fun findUniqueAxes(atoms: List<CenteredAtom>, candidates: List<Vec3>, order: Int, tol: Double): List<Vec3> {
        val ang = 2.0 * PI / order
        val found = candidates.filter { ax -> isSymmetryOp(atoms, { p -> rotate(p, ax, ang) }, tol) }
        return deduplicateAxes(found)
    }

    private fun findMirrorNormals(atoms: List<CenteredAtom>, candidates: List<Vec3>, tol: Double): List<Vec3> {
        val found = candidates.filter { n -> isSymmetryOp(atoms, { p -> reflect(p, n) }, tol) }
        return deduplicateAxes(found)
    }

    private fun buildGroupOps(
        pg: String,
        pAxis: Vec3,
        c2Axis: Vec3?,
        sigmaV: Vec3?,
        order: Int,
        hasInv: Boolean,
        hasSigmaH: Boolean,
    ): List<(Vec3) -> Vec3> {
        val ops = mutableListOf<(Vec3) -> Vec3>({ it })
        for (k in 1 until order) {
            val a = 2.0 * PI * k / order
            ops.add { p -> rotate(p, pAxis, a) }
        }
        if (hasSigmaH) ops.add { p -> reflect(p, pAxis) }
        if (hasInv) ops.add { p -> Vec3(-p.x, -p.y, -p.z) }
        if (c2Axis != null && pg.startsWith("D")) ops.add { p -> rotate(p, c2Axis, PI) }
        if (sigmaV != null) ops.add { p -> reflect(p, sigmaV) }
        return ops
    }

    private fun measureMaxDev(atoms: List<CenteredAtom>, ops: List<(Vec3) -> Vec3>): Double {
        var worst = 0.0
        for (op in ops) {
            for (a in atoms) {
                val q = op(a.pos)
                var best = Double.POSITIVE_INFINITY
                for (b in atoms) {
                    if (b.symbol == a.symbol) {
                        val d = sqrt(q.dist2(b.pos))
                        if (d < best) best = d
                    }
                }
                if (best.isFinite() && best > worst) worst = best
            }
        }
        return worst
    }

    private fun classifyRotor(evals: DoubleArray): String {
        val (ia, ib, ic) = Triple(evals[0], evals[1], evals[2])
        return when {
            abs(ic - ia) <= 0.05 * ic -> "球陀螺"
            abs(ia - ib) <= 0.05 * ic || abs(ib - ic) <= 0.05 * ic -> "对称陀螺"
            else -> "非对称陀螺"
        }
    }
}
