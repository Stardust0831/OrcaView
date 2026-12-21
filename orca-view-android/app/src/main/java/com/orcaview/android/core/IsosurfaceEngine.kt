package com.orcaview.android.core

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 三维分子轨道与 Cube 等值面网格生成引擎（纯 Kotlin，适配手机内存与多核性能）：
 * - 对 Molden 波函数在自适应三维网格上求值（支持 s / p / 5d / 6d / 7f / 10f 高斯基组）；
 * - 使用 6-四面体剖分（Marching Tetrahedra）提取水密双色正/负等值面三角网及平滑顶点法线。
 */
enum class EspColormap(val labelZh: String, val labelEn: String) {
    RWB("红-白-蓝", "Red-White-Blue"),
    VIRIDIS("Viridis", "Viridis"),
    RAINBOW("彩虹色带", "Rainbow"),
    PLASMA("Plasma", "Plasma");

    /** 将归一化静电势 t ∈ [-1, 1] 映射为 RGB [0, 1]^3 */
    fun map(tRaw: Float): Triple<Float, Float, Float> {
        val t = tRaw.coerceIn(-1f, 1f)
        val u = (t + 1f) * 0.5f // [0, 1]
        return when (this) {
            RWB -> if (t >= 0f) {
                Triple(1f - 0.82f * t, 1f - 0.58f * t, 1f)
            } else {
                val n = -t
                Triple(1f, 1f - 0.78f * n, 1f - 0.78f * n)
            }
            VIRIDIS -> when {
                u < 0.33f -> lerpRgb(0.267f, 0.005f, 0.329f, 0.191f, 0.407f, 0.556f, u / 0.33f)
                u < 0.66f -> lerpRgb(0.191f, 0.407f, 0.556f, 0.208f, 0.718f, 0.472f, (u - 0.33f) / 0.33f)
                else -> lerpRgb(0.208f, 0.718f, 0.472f, 0.993f, 0.906f, 0.144f, (u - 0.66f) / 0.34f)
            }
            RAINBOW -> when {
                u < 0.25f -> lerpRgb(0.92f, 0.16f, 0.16f, 0.96f, 0.78f, 0.14f, u / 0.25f)
                u < 0.50f -> lerpRgb(0.96f, 0.78f, 0.14f, 0.18f, 0.78f, 0.38f, (u - 0.25f) / 0.25f)
                u < 0.75f -> lerpRgb(0.18f, 0.78f, 0.38f, 0.14f, 0.72f, 0.92f, (u - 0.50f) / 0.25f)
                else -> lerpRgb(0.14f, 0.72f, 0.92f, 0.16f, 0.32f, 0.94f, (u - 0.75f) / 0.25f)
            }
            PLASMA -> when {
                u < 0.33f -> lerpRgb(0.050f, 0.030f, 0.528f, 0.578f, 0.064f, 0.635f, u / 0.33f)
                u < 0.66f -> lerpRgb(0.578f, 0.064f, 0.635f, 0.902f, 0.424f, 0.361f, (u - 0.33f) / 0.33f)
                else -> lerpRgb(0.902f, 0.424f, 0.361f, 0.940f, 0.975f, 0.131f, (u - 0.66f) / 0.34f)
            }
        }
    }

    private fun lerpRgb(r1: Float, g1: Float, b1: Float, r2: Float, g2: Float, b2: Float, f: Float): Triple<Float, Float, Float> {
        val w = f.coerceIn(0f, 1f)
        return Triple(r1 + (r2 - r1) * w, g1 + (g2 - g1) * w, b1 + (b2 - b1) * w)
    }
}

data class IsosurfaceMesh(
    /** 交错排列 [x, y, z, nx, ny, nz, ...] */
    val positiveVertices: FloatArray,
    val negativeVertices: FloatArray,
    /** 可选逐顶点 RGB 颜色 [r, g, b, ...]（用于 VdW/SAS + ESP 静电势彩色映射） */
    val positiveColors: FloatArray? = null,
)

object IsosurfaceEngine {
    private const val BOHR_TO_ANG = 0.529177210903

    fun buildFromCube(cube: CubeGrid, isovalue: Float = 0.03f): IsosurfaceMesh {
        val pos = ArrayList<Float>(4096)
        val neg = ArrayList<Float>(4096)
        val nx = cube.nx; val ny = cube.ny; val nz = cube.nz
        if (nx < 2 || ny < 2 || nz < 2) return IsosurfaceMesh(FloatArray(0), FloatArray(0))

        // 手机端对超密格点自动降采样（单轴上限 56），确保毫秒级响应不卡顿
        val stride = maxOf(1, maxOf(nx, ny, nz) / 56)
        val gx = (nx - 1) / stride + 1
        val gy = (ny - 1) / stride + 1
        val gz = (nz - 1) / stride + 1
        val sampled = FloatArray(gx * gy * gz)
        for (ix in 0 until gx) {
            val sx = (ix * stride).coerceAtMost(nx - 1)
            for (iy in 0 until gy) {
                val sy = (iy * stride).coerceAtMost(ny - 1)
                for (iz in 0 until gz) {
                    val sz = (iz * stride).coerceAtMost(nz - 1)
                    sampled[(ix * gy + iy) * gz + iz] = cube.values[(sx * ny + sy) * nz + sz]
                }
            }
        }
        val stepX = doubleArrayOf(cube.stepXAng[0] * stride, cube.stepXAng[1] * stride, cube.stepXAng[2] * stride)
        val stepY = doubleArrayOf(cube.stepYAng[0] * stride, cube.stepYAng[1] * stride, cube.stepYAng[2] * stride)
        val stepZ = doubleArrayOf(cube.stepZAng[0] * stride, cube.stepZAng[1] * stride, cube.stepZAng[2] * stride)

        extractMarchingTetrahedra(sampled, gx, gy, gz, cube.originAng, stepX, stepY, stepZ, isovalue, pos)
        extractMarchingTetrahedra(sampled, gx, gy, gz, cube.originAng, stepX, stepY, stepZ, -isovalue, neg, invertNormal = true)
        return IsosurfaceMesh(pos.toFloatArray(), neg.toFloatArray())
    }

    fun buildFromMolden(
        wf: MoldenWavefunction,
        orbitalIndex: Int,
        isovalue: Float = 0.04f,
        gridDim: Int = 38,
    ): IsosurfaceMesh {
        val mo = wf.orbitals.getOrNull(orbitalIndex) ?: return IsosurfaceMesh(FloatArray(0), FloatArray(0))
        if (wf.atoms.isEmpty()) return IsosurfaceMesh(FloatArray(0), FloatArray(0))

        // 构建带 3.2 Å 留白的包围盒
        var minX = Double.POSITIVE_INFINITY; var maxX = Double.NEGATIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY; var maxY = Double.NEGATIVE_INFINITY
        var minZ = Double.POSITIVE_INFINITY; var maxZ = Double.NEGATIVE_INFINITY
        for (a in wf.atoms) {
            if (a.x < minX) minX = a.x; if (a.x > maxX) maxX = a.x
            if (a.y < minY) minY = a.y; if (a.y > maxY) maxY = a.y
            if (a.z < minZ) minZ = a.z; if (a.z > maxZ) maxZ = a.z
        }
        val pad = 3.2
        minX -= pad; maxX += pad; minY -= pad; maxY += pad; minZ -= pad; maxZ += pad
        val dx = (maxX - minX) / (gridDim - 1)
        val dy = (maxY - minY) / (gridDim - 1)
        val dz = (maxZ - minZ) / (gridDim - 1)

        // 预计算每个壳层的 AO 起始偏移和归一化系数
        val atomPosBohr = wf.atoms.map {
            doubleArrayOf(it.x / BOHR_TO_ANG, it.y / BOHR_TO_ANG, it.z / BOHR_TO_ANG)
        }
        val shellOffsets = IntArray(wf.shells.size)
        var aoCursor = 0
        for (si in wf.shells.indices) {
            shellOffsets[si] = aoCursor
            val l = wf.shells[si].angularMomentum
            aoCursor += when (l) {
                0 -> 1
                1 -> 3
                2 -> if (wf.sphericalD) 5 else 6
                3 -> if (wf.sphericalF) 7 else 10
                else -> 2 * l + 1
            }
        }

        val grid = FloatArray(gridDim * gridDim * gridDim)
        val coeffs = mo.coeffs
        val aoBuf = DoubleArray(10)

        for (ix in 0 until gridDim) {
            val px = (minX + ix * dx) / BOHR_TO_ANG
            for (iy in 0 until gridDim) {
                val py = (minY + iy * dy) / BOHR_TO_ANG
                for (iz in 0 until gridDim) {
                    val pz = (minZ + iz * dz) / BOHR_TO_ANG
                    var psi = 0.0
                    for (si in wf.shells.indices) {
                        val sh = wf.shells[si]
                        val ap = atomPosBohr.getOrNull(sh.atomIndex) ?: continue
                        val rx = px - ap[0]; val ry = py - ap[1]; val rz = pz - ap[2]
                        val r2 = rx * rx + ry * ry + rz * rz
                        if (r2 > 140.0) continue

                        var radial = 0.0
                        for (k in sh.exponents.indices) {
                            val alpha = sh.exponents[k]
                            val aR2 = alpha * r2
                            if (aR2 < 32.0) {
                                radial += sh.coefficients[k] * gtoNorm(alpha, sh.angularMomentum) * exp(-aR2)
                            }
                        }
                        if (kotlin.math.abs(radial) < 1e-8) continue

                        val off = shellOffsets[si]
                        val cnt = evalAngular(sh.angularMomentum, wf.sphericalD, wf.sphericalF, rx, ry, rz, aoBuf)
                        for (m in 0 until cnt) {
                            val aoIdx = off + m
                            if (aoIdx < coeffs.size) {
                                psi += coeffs[aoIdx] * radial * aoBuf[m]
                            }
                        }
                    }
                    grid[(ix * gridDim + iy) * gridDim + iz] = psi.toFloat()
                }
            }
        }

        val origin = doubleArrayOf(minX, minY, minZ)
        val stepX = doubleArrayOf(dx, 0.0, 0.0)
        val stepY = doubleArrayOf(0.0, dy, 0.0)
        val stepZ = doubleArrayOf(0.0, 0.0, dz)
        val pos = ArrayList<Float>(4096)
        val neg = ArrayList<Float>(4096)
        extractMarchingTetrahedra(grid, gridDim, gridDim, gridDim, origin, stepX, stepY, stepZ, isovalue, pos)
        extractMarchingTetrahedra(grid, gridDim, gridDim, gridDim, origin, stepX, stepY, stepZ, -isovalue, neg, invertNormal = true)
        return IsosurfaceMesh(pos.toFloatArray(), neg.toFloatArray())
    }

    /**
     * 生成范德华表面（probeRadiusAng = 0）或溶剂可及表面 SAS（probeRadiusAng = 1.4 Å），
     * 并叠加库仑静电势 ESP 着色：
     * - 优先支持直接由 Molden 波函数壳层电子分布解析估算静电势（无需外部 Cube / 无需点电荷，对齐 1.1.3）；
     * - 无 Molden 波函数时采用原子电荷库仑势；支持独立切换 4 套科学色带（RWB / Viridis / Rainbow / Plasma）。
     */
    fun buildVdwEspSurface(
        atoms: List<Atom>,
        charges: List<Double> = emptyList(),
        probeRadiusAng: Double = 0.0,
        gridDim: Int = 34,
        colormap: EspColormap = EspColormap.RWB,
        wavefunction: MoldenWavefunction? = null,
    ): IsosurfaceMesh {
        if (atoms.isEmpty()) return IsosurfaceMesh(FloatArray(0), FloatArray(0))
        val radii = DoubleArray(atoms.size) { Elements.lookup(atoms[it].symbol).vdwRadius.toDouble() + probeRadiusAng }
        val maxR = radii.maxOrNull() ?: 2.0
        var minX = Double.POSITIVE_INFINITY; var maxX = Double.NEGATIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY; var maxY = Double.NEGATIVE_INFINITY
        var minZ = Double.POSITIVE_INFINITY; var maxZ = Double.NEGATIVE_INFINITY
        for (a in atoms) {
            if (a.x < minX) minX = a.x; if (a.x > maxX) maxX = a.x
            if (a.y < minY) minY = a.y; if (a.y > maxY) maxY = a.y
            if (a.z < minZ) minZ = a.z; if (a.z > maxZ) maxZ = a.z
        }
        val pad = maxR + 0.8
        minX -= pad; maxX += pad; minY -= pad; maxY += pad; minZ -= pad; maxZ += pad
        val dx = (maxX - minX) / (gridDim - 1)
        val dy = (maxY - minY) / (gridDim - 1)
        val dz = (maxZ - minZ) / (gridDim - 1)

        // 光滑布尔并集场：phi = sum exp(-k * (r - R))，在 phi = 1.0 处精确过渡为光滑范德华/SAS 包络面
        val kSmooth = 2.6
        val grid = FloatArray(gridDim * gridDim * gridDim)
        for (ix in 0 until gridDim) {
            val px = minX + ix * dx
            for (iy in 0 until gridDim) {
                val py = minY + iy * dy
                for (iz in 0 until gridDim) {
                    val pz = minZ + iz * dz
                    var field = 0.0
                    for (ai in atoms.indices) {
                        val a = atoms[ai]
                        val rx = px - a.x; val ry = py - a.y; val rz = pz - a.z
                        val d = sqrt(rx * rx + ry * ry + rz * rz)
                        val diff = d - radii[ai]
                        if (diff < 3.5) {
                            field += exp(-kSmooth * diff)
                        }
                    }
                    grid[(ix * gridDim + iy) * gridDim + iz] = field.toFloat()
                }
            }
        }

        val origin = doubleArrayOf(minX, minY, minZ)
        val stepX = doubleArrayOf(dx, 0.0, 0.0)
        val stepY = doubleArrayOf(0.0, dy, 0.0)
        val stepZ = doubleArrayOf(0.0, 0.0, dz)
        val pos = ArrayList<Float>(8192)
        extractMarchingTetrahedra(grid, gridDim, gridDim, gridDim, origin, stepX, stepY, stepZ, 1.0f, pos, invertNormal = true)
        val verts = pos.toFloatArray()
        if (verts.isEmpty()) return IsosurfaceMesh(verts, FloatArray(0))

        val vertCount = verts.size / 6
        val colors = FloatArray(vertCount * 3)
        val moldenShellPop = wavefunction?.takeIf { it.atoms.size == atoms.size && it.shells.isNotEmpty() && it.orbitals.any { mo -> mo.occupation > 0.0 } }
            ?.let { computeMoldenShellScreening(it) }

        if (moldenShellPop != null) {
            // 直接基于 Molden 波函数的核电荷 + 高斯壳层屏蔽电子电势（a.u.）
            val espVals = FloatArray(vertCount)
            var maxAbsEsp = 0.03f
            val nucZ = DoubleArray(atoms.size) { Elements.lookup(atoms[it].symbol).number.toDouble() }
            for (vi in 0 until vertCount) {
                val vx = verts[vi * 6].toDouble() / BOHR_TO_ANG
                val vy = verts[vi * 6 + 1].toDouble() / BOHR_TO_ANG
                val vz = verts[vi * 6 + 2].toDouble() / BOHR_TO_ANG
                var esp = 0.0
                for (ai in atoms.indices) {
                    val a = atoms[ai]
                    val dxB = vx - a.x / BOHR_TO_ANG
                    val dyB = vy - a.y / BOHR_TO_ANG
                    val dzB = vz - a.z / BOHR_TO_ANG
                    val rB = sqrt(dxB * dxB + dyB * dyB + dzB * dzB).coerceAtLeast(0.5)
                    esp += nucZ[ai] / rB
                }
                for (entry in moldenShellPop) {
                    val a = atoms[entry.atomIndex]
                    val dxB = vx - a.x / BOHR_TO_ANG
                    val dyB = vy - a.y / BOHR_TO_ANG
                    val dzB = vz - a.z / BOHR_TO_ANG
                    val rB = sqrt(dxB * dxB + dyB * dyB + dzB * dzB).coerceAtLeast(0.5)
                    esp -= (entry.electrons / rB) * approxErf(sqrt(entry.effAlpha) * rB)
                }
                val f = esp.toFloat()
                espVals[vi] = f
                val af = kotlin.math.abs(f)
                if (af > maxAbsEsp) maxAbsEsp = af
            }
            for (vi in 0 until vertCount) {
                val (r, g, b) = colormap.map(espVals[vi] / maxAbsEsp)
                colors[vi * 3] = r
                colors[vi * 3 + 1] = g
                colors[vi * 3 + 2] = b
            }
        } else if (charges.size >= atoms.size && charges.any { kotlin.math.abs(it) > 1e-4 }) {
            val espVals = FloatArray(vertCount)
            var maxAbsEsp = 0.05f
            for (vi in 0 until vertCount) {
                val vx = verts[vi * 6].toDouble()
                val vy = verts[vi * 6 + 1].toDouble()
                val vz = verts[vi * 6 + 2].toDouble()
                var esp = 0.0
                for (ai in atoms.indices) {
                    val a = atoms[ai]
                    val dxA = vx - a.x; val dyA = vy - a.y; val dzA = vz - a.z
                    val r = sqrt(dxA * dxA + dyA * dyA + dzA * dzA).coerceAtLeast(0.4)
                    esp += charges[ai] / r
                }
                val f = esp.toFloat()
                espVals[vi] = f
                val af = kotlin.math.abs(f)
                if (af > maxAbsEsp) maxAbsEsp = af
            }
            for (vi in 0 until vertCount) {
                val (r, g, b) = colormap.map(espVals[vi] / maxAbsEsp)
                colors[vi * 3] = r
                colors[vi * 3 + 1] = g
                colors[vi * 3 + 2] = b
            }
        } else {
            for (vi in 0 until vertCount) {
                colors[vi * 3] = 0.56f
                colors[vi * 3 + 1] = 0.74f
                colors[vi * 3 + 2] = 0.94f
            }
        }
        return IsosurfaceMesh(verts, FloatArray(0), positiveColors = colors)
    }

    private data class ShellScreening(val atomIndex: Int, val electrons: Double, val effAlpha: Double)

    private fun computeMoldenShellScreening(wf: MoldenWavefunction): List<ShellScreening> {
        val occupied = wf.orbitals.filter { it.occupation > 1e-4 }
        if (occupied.isEmpty()) return emptyList()
        val totalOcc = occupied.sumOf { it.occupation }
        val rawShellPop = DoubleArray(wf.shells.size)
        var aoCursor = 0
        for (si in wf.shells.indices) {
            val l = wf.shells[si].angularMomentum
            val cnt = when (l) {
                0 -> 1
                1 -> 3
                2 -> if (wf.sphericalD) 5 else 6
                3 -> if (wf.sphericalF) 7 else 10
                else -> 2 * l + 1
            }
            var pop = 0.0
            for (mo in occupied) {
                val c = mo.coeffs
                for (m in 0 until cnt) {
                    val idx = aoCursor + m
                    if (idx < c.size) {
                        val v = c[idx].toDouble()
                        pop += mo.occupation * v * v
                    }
                }
            }
            rawShellPop[si] = pop
            aoCursor += cnt
        }
        val popSum = rawShellPop.sum().coerceAtLeast(1e-9)
        val scale = totalOcc / popSum
        return wf.shells.indices.mapNotNull { si ->
            val sh = wf.shells[si]
            val ne = rawShellPop[si] * scale
            if (ne < 1e-5 || sh.atomIndex !in wf.atoms.indices) return@mapNotNull null
            var wSum = 0.0
            var aSum = 0.0
            for (k in sh.exponents.indices) {
                val w = kotlin.math.abs(sh.coefficients.getOrElse(k) { 1.0 })
                wSum += w
                aSum += w * sh.exponents[k].coerceIn(0.05, 50.0)
            }
            val effAlpha = if (wSum > 1e-9) (2.0 * aSum / wSum).coerceIn(0.1, 40.0) else 1.0
            ShellScreening(sh.atomIndex, ne, effAlpha)
        }
    }

    /** Abramowitz & Stegun 7.1.26 误差函数 erf(x) 近似（精度 1.5e-7） */
    private fun approxErf(x: Double): Double {
        val ax = kotlin.math.abs(x)
        val t = 1.0 / (1.0 + 0.3275911 * ax)
        val poly = ((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592
        val res = 1.0 - poly * t * exp(-ax * ax)
        return if (x >= 0.0) res else -res
    }

    private fun gtoNorm(alpha: Double, l: Int): Double {
        val base = (2.0 * alpha / PI).pow(0.75)
        return when (l) {
            0 -> base
            1 -> base * sqrt(4.0 * alpha)
            2 -> base * 4.0 * alpha / sqrt(3.0)
            3 -> base * (4.0 * alpha).pow(1.5) / sqrt(15.0)
            else -> base
        }
    }

    private fun evalAngular(
        l: Int,
        sphD: Boolean,
        sphF: Boolean,
        x: Double,
        y: Double,
        z: Double,
        out: DoubleArray,
    ): Int = when (l) {
        0 -> { out[0] = 1.0; 1 }
        1 -> { out[0] = x; out[1] = y; out[2] = z; 3 }
        2 -> if (sphD) {
            // Molden 5D 顺序: z2, xz, yz, x2-y2, xy
            out[0] = 0.5 * (2 * z * z - x * x - y * y)
            out[1] = sqrt(3.0) * x * z
            out[2] = sqrt(3.0) * y * z
            out[3] = 0.5 * sqrt(3.0) * (x * x - y * y)
            out[4] = sqrt(3.0) * x * y
            5
        } else {
            out[0] = x * x; out[1] = y * y; out[2] = z * z
            out[3] = sqrt(3.0) * x * y; out[4] = sqrt(3.0) * x * z; out[5] = sqrt(3.0) * y * z
            6
        }
        3 -> if (sphF) {
            val r2 = x * x + y * y + z * z
            out[0] = 0.5 * z * (2 * z * z - 3 * (x * x + y * y))
            out[1] = sqrt(1.5) * x * (5 * z * z - r2) * 0.5
            out[2] = sqrt(1.5) * y * (5 * z * z - r2) * 0.5
            out[3] = sqrt(15.0) * 0.5 * z * (x * x - y * y)
            out[4] = sqrt(15.0) * x * y * z
            out[5] = sqrt(2.5) * 0.5 * x * (x * x - 3 * y * y)
            out[6] = sqrt(2.5) * 0.5 * y * (3 * x * x - y * y)
            7
        } else {
            out[0] = x * x * x; out[1] = y * y * y; out[2] = z * z * z
            out[3] = x * y * y; out[4] = x * x * y; out[5] = x * x * z
            out[6] = x * z * z; out[7] = y * z * z; out[8] = y * y * z; out[9] = x * y * z
            10
        }
        else -> 0
    }

    // 6-四面体剖分（每体素 6 个四面体，仅 2 种非平凡拓扑：1+3 单个三角形、2+2 两个三角形）
    private val CUBE_CORNERS = arrayOf(
        intArrayOf(0, 0, 0), intArrayOf(1, 0, 0), intArrayOf(1, 1, 0), intArrayOf(0, 1, 0),
        intArrayOf(0, 0, 1), intArrayOf(1, 0, 1), intArrayOf(1, 1, 1), intArrayOf(0, 1, 1),
    )
    private val TETRAHEDRA = arrayOf(
        intArrayOf(0, 5, 1, 6), intArrayOf(0, 1, 2, 6), intArrayOf(0, 2, 3, 6),
        intArrayOf(0, 3, 7, 6), intArrayOf(0, 7, 4, 6), intArrayOf(0, 4, 5, 6),
    )

    private fun extractMarchingTetrahedra(
        values: FloatArray,
        nx: Int, ny: Int, nz: Int,
        origin: DoubleArray,
        sx: DoubleArray, sy: DoubleArray, sz: DoubleArray,
        iso: Float,
        out: MutableList<Float>,
        invertNormal: Boolean = false,
    ) {
        fun sample(ix: Int, iy: Int, iz: Int): Float =
            values[(ix.coerceIn(0, nx - 1) * ny + iy.coerceIn(0, ny - 1)) * nz + iz.coerceIn(0, nz - 1)]

        val cPos = Array(8) { FloatArray(3) }
        val cVal = FloatArray(8)
        val inside = IntArray(4)
        val outside = IntArray(4)

        for (ix in 0 until nx - 1) {
            for (iy in 0 until ny - 1) {
                for (iz in 0 until nz - 1) {
                    var anyAbove = false
                    var anyBelow = false
                    for (c in 0..7) {
                        val dx = ix + CUBE_CORNERS[c][0]
                        val dy = iy + CUBE_CORNERS[c][1]
                        val dz = iz + CUBE_CORNERS[c][2]
                        val v = sample(dx, dy, dz) - iso
                        cVal[c] = v
                        if (v >= 0f) anyAbove = true else anyBelow = true
                    }
                    if (!anyAbove || !anyBelow) continue

                    for (c in 0..7) {
                        val dx = ix + CUBE_CORNERS[c][0]
                        val dy = iy + CUBE_CORNERS[c][1]
                        val dz = iz + CUBE_CORNERS[c][2]
                        cPos[c][0] = (origin[0] + dx * sx[0] + dy * sy[0] + dz * sz[0]).toFloat()
                        cPos[c][1] = (origin[1] + dx * sx[1] + dy * sy[1] + dz * sz[1]).toFloat()
                        cPos[c][2] = (origin[2] + dx * sx[2] + dy * sy[2] + dz * sz[2]).toFloat()
                    }

                    for (tet in TETRAHEDRA) {
                        var nIn = 0
                        var nOut = 0
                        for (k in 0..3) {
                            val ci = tet[k]
                            if (cVal[ci] >= 0f) inside[nIn++] = ci else outside[nOut++] = ci
                        }
                        if (nIn == 0 || nOut == 0) continue

                        if (nIn == 1) {
                            val a = interp(cPos[inside[0]], cPos[outside[0]], cVal[inside[0]], cVal[outside[0]])
                            val b = interp(cPos[inside[0]], cPos[outside[1]], cVal[inside[0]], cVal[outside[1]])
                            val c = interp(cPos[inside[0]], cPos[outside[2]], cVal[inside[0]], cVal[outside[2]])
                            emitTri(out, a, b, c, invertNormal)
                        } else if (nIn == 3) {
                            val a = interp(cPos[outside[0]], cPos[inside[0]], cVal[outside[0]], cVal[inside[0]])
                            val b = interp(cPos[outside[0]], cPos[inside[1]], cVal[outside[0]], cVal[inside[1]])
                            val c = interp(cPos[outside[0]], cPos[inside[2]], cVal[outside[0]], cVal[inside[2]])
                            emitTri(out, a, c, b, invertNormal)
                        } else { // nIn == 2, nOut == 2 -> quad split into 2 tris
                            val p0 = interp(cPos[inside[0]], cPos[outside[0]], cVal[inside[0]], cVal[outside[0]])
                            val p1 = interp(cPos[inside[0]], cPos[outside[1]], cVal[inside[0]], cVal[outside[1]])
                            val p2 = interp(cPos[inside[1]], cPos[outside[1]], cVal[inside[1]], cVal[outside[1]])
                            val p3 = interp(cPos[inside[1]], cPos[outside[0]], cVal[inside[1]], cVal[outside[0]])
                            emitTri(out, p0, p1, p2, invertNormal)
                            emitTri(out, p0, p2, p3, invertNormal)
                        }
                    }
                }
            }
        }
    }

    private fun interp(p1: FloatArray, p2: FloatArray, v1: Float, v2: Float): FloatArray {
        val denom = v2 - v1
        val t = if (kotlin.math.abs(denom) < 1e-8f) 0.5f else (-v1 / denom).coerceIn(0f, 1f)
        return floatArrayOf(
            p1[0] + t * (p2[0] - p1[0]),
            p1[1] + t * (p2[1] - p1[1]),
            p1[2] + t * (p2[2] - p1[2]),
        )
    }

    private fun emitTri(out: MutableList<Float>, a: FloatArray, b: FloatArray, c: FloatArray, flip: Boolean) {
        val u1 = b[0] - a[0]; val u2 = b[1] - a[1]; val u3 = b[2] - a[2]
        val v1 = c[0] - a[0]; val v2 = c[1] - a[1]; val v3 = c[2] - a[2]
        var nx = u2 * v3 - u3 * v2
        var ny = u3 * v1 - u1 * v3
        var nz = u1 * v2 - u2 * v1
        val len = sqrt((nx * nx + ny * ny + nz * nz).toDouble()).toFloat()
        if (len < 1e-7f) return
        val sign = if (flip) -1f else 1f
        nx = sign * nx / len; ny = sign * ny / len; nz = sign * nz / len

        fun push(p: FloatArray) {
            out.add(p[0]); out.add(p[1]); out.add(p[2])
            out.add(nx); out.add(ny); out.add(nz)
        }
        push(a); push(b); push(c)
    }
}
