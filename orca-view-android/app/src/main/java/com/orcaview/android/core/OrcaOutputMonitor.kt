package com.orcaview.android.core

/**
 * ORCA 4/5/6 增量日志监控解析器（纯 Kotlin 移植自 OrcaView 桌面版 job_runner/parser.py）。
 * 每次只需 feed 新增文本片段，即可 O(ΔN) 实时产出：
 * - 几何优化 5 项收敛指标、SCF 迭代曲线与 <S**2> 自旋污染；
 * - 解析频率 CP-SCF 迭代残差/已解方程进度、数值频率 NumFreq 位移进度；
 * - 频率/虚频与红外光谱、模块峰值内存、告警流及完成/异常状态。
 */
data class OptCyclePoint(
    val cycle: Int,
    val energyEh: Double? = null,
    val energyChange: Double? = null,
    val energyTol: Double? = null,
    val energyOk: Boolean? = null,
    val rmsGrad: Double? = null,
    val rmsGradTol: Double? = null,
    val rmsGradOk: Boolean? = null,
    val maxGrad: Double? = null,
    val maxGradTol: Double? = null,
    val maxGradOk: Boolean? = null,
    val rmsStep: Double? = null,
    val rmsStepTol: Double? = null,
    val rmsStepOk: Boolean? = null,
    val maxStep: Double? = null,
    val maxStepTol: Double? = null,
    val maxStepOk: Boolean? = null,
)

data class ScfIteration(
    val iter: Int,
    val energyEh: Double,
    val deltaE: Double?,
    val rmsDp: Double?,
)

data class CpScfIteration(
    val iter: Int,
    val maxErr: Double,
    val seconds: Double,
    val doneEq: Int,
    val totalEq: Int,
)

data class NumFreqProgress(
    val currentDisp: Int = 0,
    val totalDisp: Int = 0,
) {
    val fraction: Float
        get() = if (totalDisp > 0) (currentDisp.toFloat() / totalDisp).coerceIn(0f, 1f) else 0f
}

data class SpinContamination(
    val expected: Double,
    val ideal: Double? = null,
    val deviation: Double? = null,
)

data class FreqPeak(
    val index: Int,
    val wavenumberCm1: Double,
    val irIntensity: Double? = null,
)

data class ModuleMemoryUsage(
    val module: String,
    val memoryMb: Double,
)

data class OrcaMonitorSnapshot(
    val orcaVersion: String = "",
    val route: String = "",
    val task: String = "sp",
    val nprocs: Int? = null,
    val maxcoreMb: Double? = null,
    val energies: List<Double> = emptyList(),
    val optCycles: List<OptCyclePoint> = emptyList(),
    val latestScf: List<ScfIteration> = emptyList(),
    val scfBlockCount: Int = 0,
    val spinContamination: SpinContamination? = null,
    val cpScfIterations: List<CpScfIteration> = emptyList(),
    val cpScfSolvedSec: Double? = null,
    val numFreqProgress: NumFreqProgress? = null,
    val frequencies: List<FreqPeak> = emptyList(),
    val imaginaryCount: Int = 0,
    val moduleMemory: List<ModuleMemoryUsage> = emptyList(),
    val warnings: List<String> = emptyList(),
    val optConverged: Boolean = false,
    val terminatedNormally: Boolean = false,
    val errorTerminated: Boolean = false,
    val totalRunTime: String = "",
    val tailLines: List<String> = emptyList(),
)

class OrcaOutputMonitor(private val maxTailLines: Int = 600) {
    private var pendingLine = ""
    private var orcaVersion = ""
    private val routeParts = mutableListOf<String>()
    private var nprocs: Int? = null
    private var maxcoreMb: Double? = null

    private val energies = mutableListOf<Double>()
    private val optCycles = mutableListOf<OptCyclePoint>()
    private var currentCycleIdx = -1

    private var inScfTable = false
    private var scfBlockCount = 0
    private var currentScf = mutableListOf<ScfIteration>()
    private var latestNonEmptyScf = emptyList<ScfIteration>()

    private var spinExpected: Double? = null
    private var spinIdeal: Double? = null
    private var spinDeviation: Double? = null

    private val cpScfIters = mutableListOf<CpScfIteration>()
    private var cpScfSolvedSec: Double? = null
    private var numFreqDisp: NumFreqProgress? = null

    private var inVibSection = false
    private var inIrSection = false
    private val freqMap = linkedMapOf<Int, FreqPeak>()
    private val moduleMem = mutableListOf<ModuleMemoryUsage>()
    private val warnings = mutableListOf<String>()
    private val tailRing = ArrayDeque<String>(maxTailLines + 8)

    private var optConverged = false
    private var terminatedNormally = false
    private var errorTerminated = false
    private var totalRunTime = ""

    fun reset() {
        pendingLine = ""
        orcaVersion = ""
        routeParts.clear()
        nprocs = null
        maxcoreMb = null
        energies.clear()
        optCycles.clear()
        currentCycleIdx = -1
        inScfTable = false
        scfBlockCount = 0
        currentScf = mutableListOf()
        latestNonEmptyScf = emptyList()
        spinExpected = null
        spinIdeal = null
        spinDeviation = null
        cpScfIters.clear()
        cpScfSolvedSec = null
        numFreqDisp = null
        inVibSection = false
        inIrSection = false
        freqMap.clear()
        moduleMem.clear()
        warnings.clear()
        tailRing.clear()
        optConverged = false
        terminatedNormally = false
        errorTerminated = false
        totalRunTime = ""
    }

    fun feed(delta: String) {
        if (delta.isEmpty()) return
        val normalized = delta.replace("\r\n", "\n").replace('\r', '\n')
        val combined = pendingLine + normalized
        val parts = combined.split('\n')
        pendingLine = parts.last()
        for (idx in 0 until parts.lastIndex) {
            processLine(parts[idx])
        }
    }

    fun flush() {
        if (pendingLine.isNotEmpty()) {
            val tail = pendingLine
            pendingLine = ""
            processLine(tail)
        }
    }

    fun snapshot(): OrcaMonitorSnapshot {
        val route = routeParts.joinToString(" ")
        val task = detectTask(
            route,
            optCycles.isNotEmpty(),
            freqMap.isNotEmpty() || cpScfIters.isNotEmpty() || numFreqDisp != null,
        )
        val freqs = freqMap.values.toList()
        val imag = freqs.count { it.wavenumberCm1 < -1.0 }
        val spin = spinExpected?.let { exp ->
            val dev = spinDeviation ?: spinIdeal?.let { exp - it }
            SpinContamination(exp, spinIdeal, dev)
        }
        return OrcaMonitorSnapshot(
            orcaVersion = orcaVersion,
            route = route,
            task = task,
            nprocs = nprocs,
            maxcoreMb = maxcoreMb,
            energies = energies.toList(),
            optCycles = optCycles.toList(),
            latestScf = if (currentScf.isNotEmpty()) currentScf.toList() else latestNonEmptyScf,
            scfBlockCount = scfBlockCount,
            spinContamination = spin,
            cpScfIterations = cpScfIters.toList(),
            cpScfSolvedSec = cpScfSolvedSec,
            numFreqProgress = numFreqDisp,
            frequencies = freqs,
            imaginaryCount = imag,
            moduleMemory = moduleMem.toList(),
            warnings = warnings.takeLast(30),
            optConverged = optConverged,
            terminatedNormally = terminatedNormally,
            errorTerminated = errorTerminated,
            totalRunTime = totalRunTime,
            tailLines = tailRing.toList(),
        )
    }

    private fun processLine(line: String) {
        if (tailRing.size >= maxTailLines) tailRing.removeFirst()
        tailRing.addLast(line)

        val trimmed = line.trim()
        if (trimmed.isEmpty()) {
            inScfTable = false
            return
        }

        if (orcaVersion.isEmpty() && trimmed.contains("Program Version")) {
            VER_RE.find(trimmed)?.let { orcaVersion = it.groupValues[1] }
        }
        if (line.startsWith("|")) {
            ROUTE_RE.find(line)?.let { routeParts.add(it.groupValues[1].trim()) }
            NPROCS_ECHO_RE.find(line)?.let { nprocs = it.groupValues[1].toIntOrNull() ?: nprocs }
            MAXCORE_ECHO_RE.find(line)?.let { maxcoreMb = it.groupValues[1].toDoubleOrNull() ?: maxcoreMb }
        }
        if (nprocs == null && trimmed.contains("PAL")) {
            PAL_RUN_RE.find(trimmed)?.let { nprocs = it.groupValues[1].toIntOrNull() }
        }
        if (maxcoreMb == null && trimmed.contains("MaxCore")) {
            MAXCORE_RUN_RE.find(trimmed)?.let { maxcoreMb = it.groupValues[1].toDoubleOrNull() }
        }

        // <S**2> 自旋污染
        if (trimmed.contains("Expectation value of <S**2>", ignoreCase = true)) {
            S2_EXP_RE.find(trimmed)?.groupValues?.get(1)?.toSciDouble()?.let { spinExpected = it }
            return
        }
        if (trimmed.contains("Ideal value S*(S+1)", ignoreCase = true)) {
            S2_IDEAL_RE.find(trimmed)?.groupValues?.get(1)?.toSciDouble()?.let { spinIdeal = it }
            return
        }
        if (spinExpected != null && trimmed.startsWith("Deviation", ignoreCase = true)) {
            S2_DEV_RE.find(trimmed)?.groupValues?.get(1)?.toSciDouble()?.let { spinDeviation = it }
            return
        }

        // CP-SCF 解析频率求解进度（与桌面 job_runner/parser.py 完全对齐）
        if (trimmed.startsWith("ITERATION", ignoreCase = true) && trimmed.contains("||err||_max", ignoreCase = true)) {
            CP_STEP_RE.find(trimmed)?.let { m ->
                val itNum = m.groupValues[1].toIntOrNull() ?: return
                val errVal = m.groupValues[2].toSciDouble() ?: return
                val secVal = m.groupValues[3].toSciDouble() ?: 0.0
                val doneEq = m.groupValues[4].toIntOrNull() ?: 0
                val totalEq = m.groupValues[5].toIntOrNull() ?: 0
                if (itNum == 0 || (cpScfIters.isNotEmpty() && itNum <= cpScfIters.last().iter)) {
                    cpScfIters.clear()
                    cpScfSolvedSec = null
                }
                cpScfIters.add(CpScfIteration(itNum, errVal, secVal, doneEq, totalEq))
                return
            }
        }
        if (trimmed.contains("CP-SCF equations solved in", ignoreCase = true)) {
            CP_SOLVED_RE.find(trimmed)?.groupValues?.get(1)?.toSciDouble()?.let { cpScfSolvedSec = it }
            return
        }

        // NumFreq 数值频率位移进度
        if (trimmed.contains("displaced geometry", ignoreCase = true) ||
            trimmed.startsWith("Displacing", ignoreCase = true) ||
            trimmed.startsWith("Displacement", ignoreCase = true)
        ) {
            NUMFREQ_DISP_RE.find(trimmed)?.let { m ->
                val cur = m.groupValues[1].ifEmpty { m.groupValues[3] }.ifEmpty { m.groupValues[5] }.toIntOrNull()
                val tot = m.groupValues[2].ifEmpty { m.groupValues[4] }.ifEmpty { m.groupValues[6] }.toIntOrNull()
                if (cur != null) {
                    val prevTot = numFreqDisp?.totalDisp ?: 0
                    numFreqDisp = NumFreqProgress(cur, tot ?: maxOf(prevTot, cur))
                    return
                }
            }
        }

        OPT_CYCLE_RE.find(trimmed)?.let { m ->
            val cyc = m.groupValues[1].toIntOrNull() ?: (optCycles.size + 1)
            optCycles.add(OptCyclePoint(cycle = cyc))
            currentCycleIdx = optCycles.lastIndex
            return
        }

        if (trimmed.contains("FINAL SINGLE POINT ENERGY")) {
            ENERGY_RE.find(trimmed)?.groupValues?.get(1)?.toSciDouble()?.let { e ->
                energies.add(e)
                if (currentCycleIdx in optCycles.indices && optCycles[currentCycleIdx].energyEh == null) {
                    optCycles[currentCycleIdx] = optCycles[currentCycleIdx].copy(energyEh = e)
                }
            }
            return
        }

        CONV_ITEM_RE.find(trimmed)?.let { m ->
            if (currentCycleIdx !in optCycles.indices) {
                optCycles.add(OptCyclePoint(cycle = optCycles.size + 1))
                currentCycleIdx = optCycles.lastIndex
            }
            val key = m.groupValues[1].lowercase()
            val value = m.groupValues[2].toSciDouble()
            val tol = m.groupValues[3].toSciDouble()
            val ok = m.groupValues[4].equals("YES", ignoreCase = true)
            val cur = optCycles[currentCycleIdx]
            optCycles[currentCycleIdx] = when (key) {
                "energy change" -> cur.copy(energyChange = value, energyTol = tol, energyOk = ok)
                "rms gradient" -> cur.copy(rmsGrad = value, rmsGradTol = tol, rmsGradOk = ok)
                "max gradient" -> cur.copy(maxGrad = value, maxGradTol = tol, maxGradOk = ok)
                "rms step" -> cur.copy(rmsStep = value, rmsStepTol = tol, rmsStepOk = ok)
                "max step" -> cur.copy(maxStep = value, maxStepTol = tol, maxStepOk = ok)
                else -> cur
            }
            return
        }

        // SCF 迭代表
        if (trimmed.startsWith("ITER") && trimmed.contains("Energy", ignoreCase = true)) {
            if (currentScf.isNotEmpty()) latestNonEmptyScf = currentScf.toList()
            currentScf = mutableListOf()
            scfBlockCount++
            inScfTable = true
            return
        }
        if (inScfTable) {
            if (trimmed.startsWith("---") || trimmed.startsWith("***")) {
                if (currentScf.isNotEmpty()) {
                    latestNonEmptyScf = currentScf.toList()
                    inScfTable = false
                }
            } else {
                val cols = trimmed.split(WS_RE)
                val itNum = cols.getOrNull(0)?.toIntOrNull()
                val eVal = cols.getOrNull(1)?.toSciDouble()
                if (itNum != null && eVal != null) {
                    val dE = cols.getOrNull(2)?.toSciDouble()
                    val rmsDp = cols.getOrNull(3)?.toSciDouble()
                    currentScf.add(ScfIteration(itNum, eVal, dE, rmsDp))
                    latestNonEmptyScf = currentScf.toList()
                    return
                }
            }
        }

        // 振动频率与红外光谱
        if (trimmed == "VIBRATIONAL FREQUENCIES") {
            inVibSection = true
            inIrSection = false
            return
        }
        if (trimmed == "IR SPECTRUM") {
            inIrSection = true
            inVibSection = false
            return
        }
        if (inVibSection) {
            FREQ_RE.find(trimmed)?.let { m ->
                val idx = m.groupValues[1].toInt()
                val wn = m.groupValues[2].toSciDouble() ?: return
                if (wn != 0.0) {
                    val prev = freqMap[idx]
                    freqMap[idx] = FreqPeak(idx, wn, prev?.irIntensity)
                }
                return
            }
            if (trimmed.startsWith("NORMAL MODES") || trimmed.startsWith("IR SPECTRUM")) {
                inVibSection = false
            }
        }
        if (inIrSection) {
            IR_RE.find(trimmed)?.let { m ->
                val idx = m.groupValues[1].toInt()
                val wn = m.groupValues[2].toSciDouble() ?: return
                val inten = m.groupValues[4].toSciDouble() ?: m.groupValues[3].toSciDouble()
                freqMap[idx] = FreqPeak(idx, wn, inten)
                return
            }
            if (trimmed.startsWith("The first frequency") || trimmed.startsWith("THERMOCHEMISTRY")) {
                inIrSection = false
            }
        }

        // 模块峰值内存
        if (trimmed.contains("Maximum memory used throughout the entire")) {
            MEM_RE.find(trimmed)?.let { m ->
                val mod = m.groupValues[1]
                val mb = m.groupValues[2].toDoubleOrNull() ?: return
                moduleMem.add(ModuleMemoryUsage(mod, mb))
            }
            return
        }

        // 里程碑、警告与错误
        if (trimmed.contains("THE OPTIMIZATION HAS CONVERGED", ignoreCase = true) ||
            trimmed.contains("OPTIMIZATION HAS CONVERGED", ignoreCase = true)
        ) {
            optConverged = true
        }
        if (trimmed.contains("ORCA TERMINATED NORMALLY")) {
            terminatedNormally = true
        }
        if (trimmed.contains("TOTAL RUN TIME:")) {
            totalRunTime = trimmed.substringAfter("TOTAL RUN TIME:").trim()
        }
        if (ERROR_RE.containsMatchIn(trimmed)) {
            errorTerminated = true
            warnings.add(trimmed)
        } else if (WARN_RE.containsMatchIn(trimmed)) {
            warnings.add(trimmed)
        }
    }

    private fun detectTask(route: String, hasOpt: Boolean, hasFreq: Boolean): String {
        val u = route.uppercase()
        return when {
            u.contains("IRC") -> "irc"
            u.contains("NEB") -> "neb"
            u.contains("SCAN") -> "scan"
            u.contains("MD") -> "md"
            u.contains("TDDFT") || u.contains("TD-DFT") || u.contains("TDA") -> "tddft"
            u.contains("OPT") || hasOpt -> if (hasFreq || u.contains("FREQ")) "opt+freq" else "opt"
            u.contains("FREQ") || hasFreq -> "freq"
            else -> "sp"
        }
    }

    private fun String.toSciDouble(): Double? =
        replace('D', 'E').replace('d', 'e').toDoubleOrNull()

    companion object {
        private const val FLOAT = "[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[EeDd][-+]?\\d+)?"
        private val WS_RE = Regex("\\s+")
        private val VER_RE = Regex("Program Version\\s+([\\d.]+)", RegexOption.IGNORE_CASE)
        private val ROUTE_RE = Regex("\\|\\s*\\d+>\\s*!\\s*(.+)")
        private val NPROCS_ECHO_RE = Regex("\\bnprocs\\s+(\\d+)", RegexOption.IGNORE_CASE)
        private val MAXCORE_ECHO_RE = Regex("%maxcore\\s+(\\d+)", RegexOption.IGNORE_CASE)
        private val PAL_RUN_RE = Regex("running on\\s+(\\d+)\\s+processors", RegexOption.IGNORE_CASE)
        private val MAXCORE_RUN_RE = Regex("MaxCore\\s*\\.+\\s*(\\d+)", RegexOption.IGNORE_CASE)
        private val S2_EXP_RE = Regex("Expectation value of <S\\*\\*2>\\s*:\\s*($FLOAT)", RegexOption.IGNORE_CASE)
        private val S2_IDEAL_RE = Regex("Ideal value S\\*\\(S\\+1\\)[^:]*:\\s*($FLOAT)", RegexOption.IGNORE_CASE)
        private val S2_DEV_RE = Regex("^Deviation\\s*:\\s*($FLOAT)", RegexOption.IGNORE_CASE)
        private val CP_STEP_RE = Regex(
            "^ITERATION\\s+(\\d+)\\s*:\\s*\\|\\|err\\|\\|_max\\s*=\\s*($FLOAT)\\s*\\(\\s*($FLOAT)\\s*sec\\s+(\\d+)\\s*/\\s*(\\d+)\\s+done\\s*\\)",
            RegexOption.IGNORE_CASE,
        )
        private val CP_SOLVED_RE = Regex("CP-SCF equations solved in\\s+([\\d.]+)\\s*sec", RegexOption.IGNORE_CASE)
        private val NUMFREQ_DISP_RE = Regex(
            "(?:Calculating\\s+gradient\\s+on\\s+displaced\\s+geometry\\s+(\\d+)\\s*\\(\\s*of\\s*(\\d+)\\s*\\)" +
                "|Displacing\\s+(?:atom|coordinate)\\s+(\\d+)(?:\\s*(?:/|of)\\s*(\\d+))?" +
                "|Displacement\\s+(\\d+)\\s*(?:/|of)\\s*(\\d+))",
            RegexOption.IGNORE_CASE,
        )
        private val OPT_CYCLE_RE = Regex("GEOMETRY OPTIMIZATION CYCLE\\s+(\\d+)", RegexOption.IGNORE_CASE)
        private val ENERGY_RE = Regex("FINAL SINGLE POINT ENERGY\\s+($FLOAT)")
        private val CONV_ITEM_RE = Regex(
            "^(Energy change|RMS gradient|MAX gradient|RMS step|MAX step)\\s+($FLOAT)\\s+($FLOAT)\\s+(YES|NO)$",
            RegexOption.IGNORE_CASE,
        )
        private val FREQ_RE = Regex("^(\\d+)\\s*:\\s*($FLOAT)\\s*cm\\*\\*-1")
        private val IR_RE = Regex("^(\\d+)\\s*:\\s*($FLOAT)\\s+($FLOAT)\\s+($FLOAT)")
        private val MEM_RE = Regex("Maximum memory used throughout the entire (\\S+?)-calculation:\\s*([\\d.]+)\\s*MB")
        private val WARN_RE = Regex("WARNING|Warning:|SCF NOT CONVERGED")
        private val ERROR_RE = Regex("FATAL ERROR|error termination|ABORTING|did not converge", RegexOption.IGNORE_CASE)
    }
}
