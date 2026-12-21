package com.orcaview.android.core

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 开壳层 α / β 轨道空间重叠自动配对器（移植自桌面版 1.1.2 orbital_viewer/spin_matching.py）：
 * - 当存在 Molden 波函数系数时，计算 α/β 分子轨道的空间系数余弦重叠 |<φ_α|φ_β>|，按最大重叠贪心配对，
 *   严格区分空间确认的单占轨道「SOMO」与未配对候选「SOMO?」；
 * - 当仅有 ORCA 输出能级无波函数系数时，按能级与序号配对并标注「SOMO?」（不谎称已空间验证）。
 */
data class SpinMatchedPair(
    val alpha: OrbitalEnergy?,
    val beta: OrbitalEnergy?,
    val overlapScore: Double?, // null = 无波函数，仅按编号对齐
    val roleLabel: String, // "SOMO", "SOMO?", "HOMO", "LUMO", "双占", "虚轨道"
    val unpairedWeight: Double? = null, // 未配对投影权重 1 - overlap^2（对齐 1.1.3）
)

object SpinMatching {

    fun matchOrbitals(
        orbitals: List<OrbitalEnergy>,
        wavefunction: MoldenWavefunction? = null,
        bySpatialOverlap: Boolean = true,
        overlapThreshold: Double = 0.70,
    ): List<SpinMatchedPair> {
        val threshold = overlapThreshold.coerceIn(0.30, 0.90)
        val pairCutoff = (threshold * 0.65).coerceIn(0.25, 0.70)
        val alphaList = orbitals.filter { it.spin.equals("Alpha", true) }
        val betaList = orbitals.filter { it.spin.equals("Beta", true) }
        if (betaList.isEmpty()) {
            // 闭壳层或 ROHF
            val homo = alphaList.lastOrNull { it.occupation > 0.5 }
            val lumo = alphaList.firstOrNull { it.occupation <= 0.5 }
            return alphaList.map { a ->
                val role = when {
                    a.occupation in 0.5..1.5 -> "SOMO"
                    a == homo -> "HOMO"
                    a == lumo -> "LUMO"
                    a.occupation > 1.5 -> "双占"
                    else -> "虚轨道"
                }
                SpinMatchedPair(a, null, null, role)
            }
        }

        val alphaOccCount = alphaList.count { it.occupation > 0.5 }
        val betaOccCount = betaList.count { it.occupation > 0.5 }

        // 若启用空间重叠且 Molden 同时包含 α/β 轨道系数，则计算余弦重叠配对
        val wfAlpha = wavefunction?.orbitals?.filter { it.spin.equals("Alpha", true) }.orEmpty()
        val wfBeta = wavefunction?.orbitals?.filter { it.spin.equals("Beta", true) }.orEmpty()
        val canSpatial = bySpatialOverlap && wfAlpha.isNotEmpty() && wfBeta.isNotEmpty()

        if (!canSpatial) {
            val maxLen = maxOf(alphaList.size, betaList.size)
            val pairs = ArrayList<SpinMatchedPair>(maxLen)
            for (i in 0 until maxLen) {
                val a = alphaList.getOrNull(i)
                val b = betaList.getOrNull(i)
                val aOcc = (a?.occupation ?: 0.0) > 0.5
                val bOcc = (b?.occupation ?: 0.0) > 0.5
                val role = when {
                    aOcc && !bOcc -> "SOMO?"
                    !aOcc && bOcc -> "SOMO?"
                    aOcc && bOcc -> if (i == minOf(alphaOccCount, betaOccCount) - 1) "HOMO" else "配对占据"
                    else -> if (i == maxOf(alphaOccCount, betaOccCount)) "LUMO" else "虚轨道"
                }
                pairs.add(SpinMatchedPair(a, b, null, role))
            }
            return pairs
        }

        // 空间重叠配对（窗口限制在前后 ±24 条前沿轨道以保证毫秒级速度）
        val aNorms = wfAlpha.map { vecNorm(it.coeffs) }
        val bNorms = wfBeta.map { vecNorm(it.coeffs) }

        val usedBeta = BooleanArray(betaList.size)
        val result = mutableListOf<SpinMatchedPair>()
        val center = alphaOccCount

        for (ai in alphaList.indices) {
            val a = alphaList[ai]
            val aOcc = a.occupation > 0.5
            var bestBi = -1
            var bestOverlap = -1.0

            val lo = (ai - 12).coerceAtLeast(0)
            val hi = (ai + 12).coerceAtMost(betaList.lastIndex)
            if (ai in wfAlpha.indices && abs(ai - center) <= 30) {
                for (bi in lo..hi) {
                    if (usedBeta[bi] || bi !in wfBeta.indices) continue
                    val ov = cosineOverlap(wfAlpha[ai].coeffs, aNorms[ai], wfBeta[bi].coeffs, bNorms[bi])
                    if (ov > bestOverlap) {
                        bestOverlap = ov
                        bestBi = bi
                    }
                }
            }
            if (bestBi < 0 && ai in betaList.indices && !usedBeta[ai]) {
                bestBi = ai
                bestOverlap = if (ai in wfAlpha.indices && ai in wfBeta.indices) {
                    cosineOverlap(wfAlpha[ai].coeffs, aNorms[ai], wfBeta[ai].coeffs, bNorms[ai])
                } else 0.0
            }

            val b = if (bestBi >= 0 && bestOverlap >= pairCutoff) {
                usedBeta[bestBi] = true
                betaList[bestBi]
            } else null
            val bOcc = (b?.occupation ?: 0.0) > 0.5
            val unpaired = if (bestOverlap >= 0.0) (1.0 - bestOverlap * bestOverlap).coerceIn(0.0, 1.0) else null
            val role = when {
                aOcc && !bOcc -> "SOMO" // 经波函数空间重叠确认：该 α 占据轨道对应的 β 空间配对轨道未占据
                aOcc && bOcc -> if (bestOverlap < threshold) "SOMO?" else if (ai == alphaOccCount - 1) "HOMO" else "配对占据"
                !aOcc && !bOcc -> if (ai == alphaOccCount) "LUMO" else "虚轨道"
                else -> "SOMO?"
            }
            result.add(SpinMatchedPair(a, b, if (bestOverlap >= 0.0) bestOverlap else null, role, unpaired))
        }
        // 补入未配对的 beta 轨道
        for (bi in betaList.indices) {
            if (!usedBeta[bi]) {
                val b = betaList[bi]
                val role = if (b.occupation > 0.5) "SOMO" else "虚轨道"
                result.add(SpinMatchedPair(null, b, 0.0, role, if (b.occupation > 0.5) 1.0 else 0.0))
            }
        }
        return result.sortedBy { it.alpha?.energyEv ?: it.beta?.energyEv ?: 0.0 }
    }

    private fun vecNorm(v: FloatArray): Double {
        var s = 0.0
        for (x in v) s += x * x
        return sqrt(s).coerceAtLeast(1e-12)
    }

    private fun cosineOverlap(a: FloatArray, na: Double, b: FloatArray, nb: Double): Double {
        val len = minOf(a.size, b.size)
        var dot = 0.0
        for (i in 0 until len) dot += a[i] * b[i]
        return abs(dot) / (na * nb)
    }
}
