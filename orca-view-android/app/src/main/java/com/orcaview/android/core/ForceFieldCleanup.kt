package com.orcaview.android.core

import kotlin.math.sqrt

/**
 * 手机端轻量三维构象清理力场（纯 Kotlin，150 步耗时 < 15 毫秒）：
 * 用于触屏建模后快速规整键长、键角与非键空间排斥，无需外部依赖或原生库。
 */
object ForceFieldCleanup {
    fun optimize(atoms: List<Atom>, steps: Int = 140): List<Atom> {
        val n = atoms.size
        if (n < 2) return atoms
        val bonds = BondPerceiver.perceive(atoms)
        val x = DoubleArray(n) { atoms[it].x }
        val y = DoubleArray(n) { atoms[it].y }
        val z = DoubleArray(n) { atoms[it].z }
        val fx = DoubleArray(n)
        val fy = DoubleArray(n)
        val fz = DoubleArray(n)

        val adj = Array(n) { mutableListOf<Int>() }
        val bondedSet = HashSet<Long>(bonds.size * 2)
        val idealLen = DoubleArray(bonds.size)
        for (bi in bonds.indices) {
            val b = bonds[bi]
            adj[b.i].add(b.j)
            adj[b.j].add(b.i)
            val key = (minOf(b.i, b.j).toLong() shl 20) or maxOf(b.i, b.j).toLong()
            bondedSet.add(key)
            val rSum = (Elements.lookup(atoms[b.i].symbol).covalentRadius +
                Elements.lookup(atoms[b.j].symbol).covalentRadius).toDouble()
            idealLen[bi] = when (b.order) {
                3 -> rSum * 0.84
                2 -> rSum * 0.90
                4 -> rSum * 0.93
                else -> rSum
            }.coerceIn(0.92, 2.5)
        }

        // 1-3 对（键角排斥以维持 109.5°/120°/180° 合理键角）
        val anglePairs = ArrayList<Triple<Int, Int, Double>>()
        for (center in 0 until n) {
            val nbrs = adj[center]
            if (nbrs.size < 2) continue
            val idealCos = when (nbrs.size) {
                2 -> -0.5 // ~120° (或 bent)
                3 -> -0.5 // 120°
                else -> -0.3333 // 109.5°
            }
            for (a in 0 until nbrs.size) {
                for (b in a + 1 until nbrs.size) {
                    val i = nbrs[a]; val j = nbrs[b]
                    val ri = (Elements.lookup(atoms[center].symbol).covalentRadius +
                        Elements.lookup(atoms[i].symbol).covalentRadius).toDouble()
                    val rj = (Elements.lookup(atoms[center].symbol).covalentRadius +
                        Elements.lookup(atoms[j].symbol).covalentRadius).toDouble()
                    val target13 = sqrt((ri * ri + rj * rj - 2.0 * ri * rj * idealCos).coerceAtLeast(1.0))
                    anglePairs.add(Triple(i, j, target13))
                }
            }
        }

        val stepSize = 0.035
        repeat(steps) {
            fx.fill(0.0); fy.fill(0.0); fz.fill(0.0)

            // 1. 键长弹性势
            for (bi in bonds.indices) {
                val b = bonds[bi]
                val dx = x[b.j] - x[b.i]; val dy = y[b.j] - y[b.i]; val dz = z[b.j] - z[b.i]
                val d = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-4)
                val f = 14.0 * (d - idealLen[bi]) / d
                fx[b.i] += f * dx; fy[b.i] += f * dy; fz[b.i] += f * dz
                fx[b.j] -= f * dx; fy[b.j] -= f * dy; fz[b.j] -= f * dz
            }

            // 2. 1-3 键角约束
            for ((i, j, target) in anglePairs) {
                val dx = x[j] - x[i]; val dy = y[j] - y[i]; val dz = z[j] - z[i]
                val d = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-4)
                val f = 3.5 * (d - target) / d
                fx[i] += f * dx; fy[i] += f * dy; fz[i] += f * dz
                fx[j] -= f * dx; fy[j] -= f * dy; fz[j] -= f * dz
            }

            // 3. 非键短程空间排斥（防原子重叠）
            for (i in 0 until n) {
                for (j in i + 1 until n) {
                    val key = (i.toLong() shl 20) or j.toLong()
                    if (key in bondedSet) continue
                    val dx = x[j] - x[i]; val dy = y[j] - y[i]; val dz = z[j] - z[i]
                    val d2 = dx * dx + dy * dy + dz * dz
                    if (d2 < 4.84) { // 2.2 Å 截断
                        val d = sqrt(d2).coerceAtLeast(0.2)
                        val minDist = 2.05
                        if (d < minDist) {
                            val rep = 2.8 * (minDist - d) / d
                            fx[i] -= rep * dx; fy[i] -= rep * dy; fz[i] -= rep * dz
                            fx[j] += rep * dx; fy[j] += rep * dy; fz[j] += rep * dz
                        }
                    }
                }
            }

            // 限幅梯度更新
            for (i in 0 until n) {
                val fLen = sqrt(fx[i] * fx[i] + fy[i] * fy[i] + fz[i] * fz[i])
                val scale = if (fLen * stepSize > 0.12) 0.12 / fLen else stepSize
                x[i] += fx[i] * scale
                y[i] += fy[i] * scale
                z[i] += fz[i] * scale
            }
        }

        return atoms.indices.map { i -> atoms[i].copy(x = x[i], y = y[i], z = z[i]) }
    }
}
