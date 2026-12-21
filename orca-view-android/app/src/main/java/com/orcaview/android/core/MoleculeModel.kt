package com.orcaview.android.core

import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.sqrt

data class Atom(
    val symbol: String,
    val x: Double,
    val y: Double,
    val z: Double,
)

data class Bond(
    val i: Int,
    val j: Int,
    /** 1 = 单键, 2 = 双键, 3 = 三键, 4 = 芳香共轭键 */
    val order: Int = 1,
)

data class MoleculeFrame(
    val atoms: List<Atom>,
    val energyEh: Double? = null,
    val label: String = "",
    val optCycle: Int? = null,
) {
    val bonds: List<Bond> by lazy { BondPerceiver.perceive(atoms) }

    fun formula(): String = Elements.hillFormula(atoms.map { it.symbol })

    fun molecularWeight(): Double = atoms.sumOf { Elements.atomicMass(it.symbol) }
}

data class VibrationalMode(
    val index: Int,
    val frequencyCm1: Double,
    val irIntensity: Double? = null,
    val ramanActivity: Double? = null,
    /** 每个原子的 (dx, dy, dz) 简正位移（ORCA 已质量加权，禁止再乘 sqrt(m)） */
    val displacements: List<Triple<Double, Double, Double>> = emptyList(),
) {
    val isImaginary: Boolean get() = frequencyCm1 < -1.0
}

data class ElectronicTransition(
    val state: Int,
    val energyEv: Double,
    val wavelengthNm: Double,
    val intensity: Double, // UV-Vis 为 fosc，ECD 为 Rotatory Strength R
    val label: String = "",
)

data class NmrShift(
    val atomIndex: Int,
    val element: String,
    val isotropicShieldingPpm: Double,
    val anisotropyPpm: Double? = null,
)

data class OrbitalEnergy(
    val index: Int,
    val spin: String, // "Alpha" / "Beta"
    val occupation: Double,
    val energyEh: Double,
    val energyEv: Double,
    val symmetry: String = "",
)

data class MayerBondOrder(
    val atomI: Int,
    val atomJ: Int,
    val symbolI: String,
    val symbolJ: String,
    val order: Double,
)

data class ThermochemistryData(
    val temperatureK: Double = 298.15,
    val electronicEnergyEh: Double? = null,
    val zpeEh: Double? = null,
    val thermalEnergyEh: Double? = null,
    val enthalpyEh: Double? = null,
    val entropyCorrectionEh: Double? = null,
    val gibbsFreeEnergyEh: Double? = null,
)

data class ModuleTiming(
    val module: String,
    val seconds: Double,
)

data class JobSegment(
    val index: Int,
    val title: String,
    val route: String = "",
    val frameStartIndex: Int = 0,
    val frameEndIndex: Int = 0,
    val finalEnergyEh: Double? = null,
)

data class ScanPoint(
    val step: Int,
    val coordValue: Double,
    val energyEh: Double,
    val coordLabel: String = "",
)

data class IrcPoint(
    val step: Int,
    val energyEh: Double,
    val deltaE: Double,
    val isTs: Boolean = false,
)

data class NebImagePoint(
    val image: Int,
    val energyEh: Double,
    val relEnergyKcal: Double,
    val isTs: Boolean = false,
)

data class MdStepPoint(
    val step: Int,
    val timeFs: Double,
    val temperatureK: Double,
    val eKinEh: Double,
    val ePotEh: Double,
    val eTotEh: Double,
)

data class VcdPeak(
    val mode: Int,
    val freqCm1: Double,
    val rotStrength: Double,
)

data class EsdSummary(
    val calculationType: String = "",
    val adiabaticCm1: Double? = null,
    val zeroZeroCm1: Double? = null,
    val rateConstantS1: Double? = null,
    val fcPercent: Double? = null,
    val htPercent: Double? = null,
    val spectrumFile: String = "",
    val peaks: List<ElectronicTransition> = emptyList(),
)

data class XasXpsPeak(
    val label: String,
    val energyEv: Double,
    val intensity: Double,
    val isXps: Boolean = false,
)

data class NmrJCoupling(
    val atomA: Int,
    val elemA: String,
    val atomB: Int,
    val elemB: String,
    val jHz: Double,
)

data class EprData(
    val gPrincipal: List<Double> = emptyList(),
    val gIso: Double? = null,
    val hyperfineAisoMhz: List<Pair<String, Double>> = emptyList(),
)

data class UnitCellData(
    val a: Double,
    val b: Double,
    val c: Double,
    val alphaDeg: Double = 90.0,
    val betaDeg: Double = 90.0,
    val gammaDeg: Double = 90.0,
) {
    /** 返回晶胞三个基矢量 (va, vb, vc)，单位 Å */
    fun latticeVectors(): Triple<Triple<Double, Double, Double>, Triple<Double, Double, Double>, Triple<Double, Double, Double>> {
        val ar = Math.toRadians(alphaDeg); val br = Math.toRadians(betaDeg); val gr = Math.toRadians(gammaDeg)
        val ca = kotlin.math.cos(ar); val cb = kotlin.math.cos(br); val cg = kotlin.math.cos(gr)
        val sg = kotlin.math.sin(gr).coerceAtLeast(1e-6)
        val va = Triple(a, 0.0, 0.0)
        val vb = Triple(b * cg, b * sg, 0.0)
        val volTerm = sqrt((1.0 - ca * ca - cb * cb - cg * cg + 2.0 * ca * cb * cg).coerceAtLeast(1e-8))
        val vc = Triple(c * cb, c * (ca - cb * cg) / sg, c * volTerm / sg)
        return Triple(va, vb, vc)
    }

    /** 扩胞：生成 nx × ny × nz 超胞原子坐标 */
    fun expandSupercell(atoms: List<Atom>, nx: Int = 2, ny: Int = 2, nz: Int = 2): List<Atom> {
        val (va, vb, vc) = latticeVectors()
        val out = ArrayList<Atom>(atoms.size * nx * ny * nz)
        for (ix in 0 until nx) {
            for (iy in 0 until ny) {
                for (iz in 0 until nz) {
                    val ox = ix * va.first + iy * vb.first + iz * vc.first
                    val oy = ix * va.second + iy * vb.second + iz * vc.second
                    val oz = ix * va.third + iy * vb.third + iz * vc.third
                    for (at in atoms) {
                        out.add(at.copy(x = at.x + ox, y = at.y + oy, z = at.z + oz))
                    }
                }
            }
        }
        return out
    }
}

data class GtoShell(
    val atomIndex: Int,
    val angularMomentum: Int, // 0=s, 1=p, 2=d, 3=f, 4=g
    val exponents: DoubleArray,
    val coefficients: DoubleArray,
)

data class MoldenOrbital(
    val index: Int,
    val spin: String,
    val energyEh: Double,
    val occupation: Double,
    val symmetry: String,
    val coeffs: FloatArray,
)

data class MoldenWavefunction(
    val atoms: List<Atom>,
    val shells: List<GtoShell>,
    val sphericalD: Boolean = true,
    val sphericalF: Boolean = true,
    val orbitals: List<MoldenOrbital>,
)

data class CubeGrid(
    val title: String,
    val atoms: List<Atom>,
    val originAng: DoubleArray,
    val nx: Int,
    val ny: Int,
    val nz: Int,
    val stepXAng: DoubleArray,
    val stepYAng: DoubleArray,
    val stepZAng: DoubleArray,
    val values: FloatArray,
)

data class MolecularDocument(
    val title: String,
    val sourceUri: String = "",
    val frames: List<MoleculeFrame>,
    val charge: Int = 0,
    val multiplicity: Int = 1,
    val route: String = "",
    val orcaVersion: String = "",
    val task: String = "",
    val converged: Boolean = false,
    val terminatedNormally: Boolean = false,
    val finalEnergyEh: Double? = null,
    val optSnapshot: OrcaMonitorSnapshot? = null,
    val inputEcho: String = "",
    val vibrationalModes: List<VibrationalMode> = emptyList(),
    val uvVisPeaks: List<ElectronicTransition> = emptyList(),
    val ecdPeaks: List<ElectronicTransition> = emptyList(),
    val nmrShifts: List<NmrShift> = emptyList(),
    val orbitals: List<OrbitalEnergy> = emptyList(),
    val mullikenCharges: List<Double> = emptyList(),
    val loewdinCharges: List<Double> = emptyList(),
    val hirshfeldCharges: List<Double> = emptyList(),
    val mayerBondOrders: List<MayerBondOrder> = emptyList(),
    val dipoleDebye: Double? = null,
    val dipoleVectorAu: Triple<Double, Double, Double>? = null,
    val polarizabilityAu: Double? = null,
    val thermochemistry: ThermochemistryData? = null,
    val moduleTimings: List<ModuleTiming> = emptyList(),
    val spinContamination: SpinContamination? = null,
    val jobSegments: List<JobSegment> = emptyList(),
    val scanPoints: List<ScanPoint> = emptyList(),
    val ircPoints: List<IrcPoint> = emptyList(),
    val nebPoints: List<NebImagePoint> = emptyList(),
    val mdSteps: List<MdStepPoint> = emptyList(),
    val vcdPeaks: List<VcdPeak> = emptyList(),
    val esdSummary: EsdSummary? = null,
    val xasPeaks: List<XasXpsPeak> = emptyList(),
    val xpsPeaks: List<XasXpsPeak> = emptyList(),
    val nmrJCouplings: List<NmrJCoupling> = emptyList(),
    val eprData: EprData? = null,
    val unitCell: UnitCellData? = null,
    val moldenWavefunction: MoldenWavefunction? = null,
    val cubeGrid: CubeGrid? = null,
    val fileSizeBytes: Long = 0L,
) {
    val activeFrameCount: Int get() = frames.size
}

object BondPerceiver {
    /**
     * 感知化学键及其键级（单/双/三/芳香键）：
     * 结合共价半径与经典键长阈值，让苯环、羰基、烯烃、炔烃、腈基在 3D 中自然显示多键。
     */
    fun perceive(atoms: List<Atom>): List<Bond> {
        val n = atoms.size
        if (n < 2) return emptyList()
        val radii = FloatArray(n) { Elements.lookup(atoms[it].symbol).covalentRadius }
        val adj = Array(n) { mutableListOf<Pair<Int, Double>>() }
        val raw = ArrayList<Triple<Int, Int, Double>>(n * 2)

        for (i in 0 until n) {
            val ai = atoms[i]
            val ri = radii[i]
            for (j in i + 1 until n) {
                val aj = atoms[j]
                val dx = ai.x - aj.x
                val dy = ai.y - aj.y
                val dz = ai.z - aj.z
                val d2 = dx * dx + dy * dy + dz * dz
                val maxD = (ri + radii[j]) * 1.22 + 0.08
                if (d2 in 0.16..(maxD * maxD)) {
                    if (ai.symbol == "H" && aj.symbol == "H" && d2 > 1.05 * 1.05) continue
                    val d = sqrt(d2)
                    raw.add(Triple(i, j, d))
                    adj[i].add(j to d)
                    adj[j].add(i to d)
                }
            }
        }

        val deg = IntArray(n) { adj[it].size }
        return raw.map { (i, j, d) ->
            val s1 = atoms[i].symbol
            val s2 = atoms[j].symbol
            val pair = if (s1 <= s2) "$s1-$s2" else "$s2-$s1"
            val order = when (pair) {
                "C-C" -> when {
                    d < 1.25 && deg[i] <= 2 && deg[j] <= 2 -> 3
                    d < 1.37 && deg[i] <= 3 && deg[j] <= 3 -> 2
                    d in 1.37..1.43 && deg[i] == 3 && deg[j] == 3 -> 4 // 芳香共轭
                    else -> 1
                }
                "C-O" -> if (d < 1.28 && (deg[i] == 1 || deg[j] == 1)) 2 else 1
                "C-N" -> when {
                    d < 1.20 && (deg[i] <= 2 && deg[j] <= 2) -> 3
                    d < 1.34 && deg[i] <= 3 && deg[j] <= 3 -> 2
                    else -> 1
                }
                "N-N" -> when {
                    d < 1.16 -> 3
                    d < 1.30 -> 2
                    else -> 1
                }
                "N-O" -> if (d < 1.28) 2 else 1
                "O-S" -> if (d < 1.52 && (deg[i] == 1 || deg[j] == 1)) 2 else 1
                "O-P" -> if (d < 1.54 && (deg[i] == 1 || deg[j] == 1)) 2 else 1
                "C-S" -> if (d < 1.66 && (deg[i] == 1 || deg[j] == 1)) 2 else 1
                "O-O" -> if (d < 1.28) 2 else 1
                else -> 1
            }
            Bond(i, j, order)
        }
    }
}

object GeometryMeasure {
    fun distance(a: Atom, b: Atom): Double {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    fun angleDeg(a: Atom, b: Atom, c: Atom): Double {
        val v1x = a.x - b.x; val v1y = a.y - b.y; val v1z = a.z - b.z
        val v2x = c.x - b.x; val v2y = c.y - b.y; val v2z = c.z - b.z
        val n1 = sqrt(v1x * v1x + v1y * v1y + v1z * v1z)
        val n2 = sqrt(v2x * v2x + v2y * v2y + v2z * v2z)
        if (n1 < 1e-8 || n2 < 1e-8) return 0.0
        val cosVal = ((v1x * v2x + v1y * v2y + v1z * v2z) / (n1 * n2)).coerceIn(-1.0, 1.0)
        return Math.toDegrees(acos(cosVal))
    }

    fun dihedralDeg(a: Atom, b: Atom, c: Atom, d: Atom): Double {
        val b1x = b.x - a.x; val b1y = b.y - a.y; val b1z = b.z - a.z
        val b2x = c.x - b.x; val b2y = c.y - b.y; val b2z = c.z - b.z
        val b3x = d.x - c.x; val b3y = d.y - c.y; val b3z = d.z - c.z

        val n1x = b1y * b2z - b1z * b2y
        val n1y = b1z * b2x - b1x * b2z
        val n1z = b1x * b2y - b1y * b2x

        val n2x = b2y * b3z - b2z * b3y
        val n2y = b2z * b3x - b2x * b3z
        val n2z = b2x * b3y - b2y * b3x

        val b2Len = sqrt(b2x * b2x + b2y * b2y + b2z * b2z)
        if (b2Len < 1e-8) return 0.0
        val u2x = b2x / b2Len; val u2y = b2y / b2Len; val u2z = b2z / b2Len

        val m1x = n1y * u2z - n1z * u2y
        val m1y = n1z * u2x - n1x * u2z
        val m1z = n1x * u2y - n1y * u2x

        val x = n1x * n2x + n1y * n2y + n1z * n2z
        val y = m1x * n2x + m1y * n2y + m1z * n2z
        return Math.toDegrees(atan2(y, x))
    }
}
