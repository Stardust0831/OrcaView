package com.orcaview.android.core

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 双分子结构 Kabsch 最优刚体叠合与 RMSD 对比引擎（纯 Kotlin，零外部依赖）：
 * - 对齐质心后通过 3×3 协方差矩阵特征分解求解最优旋转矩阵（含手性行列式校验）；
 * - 返回全原子 RMSD、重原子 RMSD、最大单原子偏差与叠合后坐标。
 */
data class RmsdComparisonResult(
    val allAtomRmsdAng: Double,
    val heavyAtomRmsdAng: Double?,
    val maxAtomDeviationAng: Double,
    val worstAtomLabel: String,
    val alignedCount: Int,
    val alignedSecondAtoms: List<Atom>,
)

object MoleculeComparator {

    fun compare(reference: List<Atom>, target: List<Atom>, heavyOnly: Boolean = false): RmsdComparisonResult? {
        if (reference.isEmpty() || reference.size != target.size) return null
        val indices = if (heavyOnly) {
            reference.indices.filter { !reference[it].symbol.equals("H", true) }
        } else {
            reference.indices.toList()
        }
        if (indices.isEmpty()) return null

        val n = indices.size
        var rx = 0.0; var ry = 0.0; var rz = 0.0
        var tx = 0.0; var ty = 0.0; var tz = 0.0
        for (idx in indices) {
            rx += reference[idx].x; ry += reference[idx].y; rz += reference[idx].z
            tx += target[idx].x; ty += target[idx].y; tz += target[idx].z
        }
        rx /= n; ry /= n; rz /= n
        tx /= n; ty /= n; tz /= n

        val p = Array(n) { k ->
            val a = target[indices[k]]
            doubleArrayOf(a.x - tx, a.y - ty, a.z - tz)
        }
        val q = Array(n) { k ->
            val a = reference[indices[k]]
            doubleArrayOf(a.x - rx, a.y - ry, a.z - rz)
        }

        // H = P^T * Q (3x3)
        val h = Array(3) { DoubleArray(3) }
        for (k in 0 until n) {
            for (i in 0..2) {
                for (j in 0..2) {
                    h[i][j] += p[k][i] * q[k][j]
                }
            }
        }

        val rot = kabschRotation(h)

        // 将整个 target 分子旋转平移至 reference 坐标系
        val alignedTarget = target.map { a ->
            val px = a.x - tx; val py = a.y - ty; val pz = a.z - tz
            val nx = rot[0][0] * px + rot[0][1] * py + rot[0][2] * pz + rx
            val ny = rot[1][0] * px + rot[1][1] * py + rot[1][2] * pz + ry
            val nz = rot[2][0] * px + rot[2][1] * py + rot[2][2] * pz + rz
            a.copy(x = nx, y = ny, z = nz)
        }

        var sumAll = 0.0
        var sumHeavy = 0.0
        var heavyCnt = 0
        var maxDev = 0.0
        var worstLabel = ""

        for (i in reference.indices) {
            val d = GeometryMeasure.distance(reference[i], alignedTarget[i])
            sumAll += d * d
            if (!reference[i].symbol.equals("H", true)) {
                sumHeavy += d * d
                heavyCnt++
            }
            if (d >= maxDev) {
                maxDev = d
                worstLabel = "${reference[i].symbol}${i + 1}"
            }
        }

        return RmsdComparisonResult(
            allAtomRmsdAng = sqrt(sumAll / reference.size),
            heavyAtomRmsdAng = if (heavyCnt > 0) sqrt(sumHeavy / heavyCnt) else null,
            maxAtomDeviationAng = maxDev,
            worstAtomLabel = worstLabel,
            alignedCount = n,
            alignedSecondAtoms = alignedTarget,
        )
    }

    /**
     * 通过 Kabsch / Horn 四元数最大特征值法精确求解 3×3 最优右手旋转矩阵（无奇异值退化风险）。
     */
    private fun kabschRotation(h: Array<DoubleArray>): Array<DoubleArray> {
        val sxx = h[0][0]; val sxy = h[0][1]; val sxz = h[0][2]
        val syx = h[1][0]; val syy = h[1][1]; val syz = h[1][2]
        val szx = h[2][0]; val szy = h[2][1]; val szz = h[2][2]

        // 4x4 Davenport-Horn 对称矩阵 K
        val kMat = arrayOf(
            doubleArrayOf(sxx + syy + szz, syz - szy, szx - sxz, sxy - syx),
            doubleArrayOf(syz - szy, sxx - syy - szz, sxy + syx, szx + sxz),
            doubleArrayOf(szx - sxz, sxy + syx, -sxx + syy - szz, syz + szy),
            doubleArrayOf(sxy - syx, szx + sxz, syz + szy, -sxx - syy + szz),
        )
        val q = largestEigenvector4x4(kMat)
        val w = q[0]; val x = q[1]; val y = q[2]; val z = q[3]
        // 注意：Horn 四元数将 P 旋转到 Q，返回 R 使 R*p ≈ q
        return arrayOf(
            doubleArrayOf(1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w)),
            doubleArrayOf(2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w)),
            doubleArrayOf(2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y)),
        )
    }

    private fun largestEigenvector4x4(aIn: Array<DoubleArray>): DoubleArray {
        val m = Array(4) { i -> aIn[i].clone() }
        val v = Array(4) { i -> DoubleArray(4) { j -> if (i == j) 1.0 else 0.0 } }
        repeat(40) {
            var p = 0; var q = 1; var maxVal = 0.0
            for (i in 0..3) {
                for (j in i + 1..3) {
                    val av = abs(m[i][j])
                    if (av > maxVal) { maxVal = av; p = i; q = j }
                }
            }
            if (maxVal < 1e-13) return@repeat
            val app = m[p][p]; val aqq = m[q][q]; val apq = m[p][q]
            val tau = (aqq - app) / (2.0 * apq)
            val t = if (tau >= 0) 1.0 / (tau + sqrt(1.0 + tau * tau)) else -1.0 / (-tau + sqrt(1.0 + tau * tau))
            val c = 1.0 / sqrt(1.0 + t * t)
            val s = t * c
            m[p][p] = app - t * apq
            m[q][q] = aqq + t * apq
            m[p][q] = 0.0; m[q][p] = 0.0
            for (r in 0..3) {
                if (r != p && r != q) {
                    val arp = m[r][p]; val arq = m[r][q]
                    m[r][p] = c * arp - s * arq; m[p][r] = m[r][p]
                    m[r][q] = s * arp + c * arq; m[q][r] = m[r][q]
                }
            }
            for (r in 0..3) {
                val vrp = v[r][p]; val vrq = v[r][q]
                v[r][p] = c * vrp - s * vrq
                v[r][q] = s * vrp + c * vrq
            }
        }
        var bestCol = 0
        for (c in 1..3) {
            if (m[c][c] > m[bestCol][bestCol]) bestCol = c
        }
        val vec = DoubleArray(4) { v[it][bestCol] }
        val norm = sqrt(vec.sumOf { it * it }).coerceAtLeast(1e-12)
        return DoubleArray(4) { vec[it] / norm }
    }
}
