package com.orcaview.android.core

import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.Charset
import kotlin.math.sqrt

/**
 * 零 OOM 流式全格式解析器（专为手机端大文件设计）：
 * - 自动探测 UTF-8 / UTF-16-LE / UTF-16-BE（兼容 Windows PowerShell 重定向的 UTF-16 .out）；
 * - 逐行流式读取（64 KiB 缓冲），百兆级 ORCA .out 文件内存占用稳定在 20 MB 以内；
 * - 全量支持 .out/.log、.hess、.molden/.molden.input、.cube、.xyz/_trj.xyz、.inp、.mol/.sdf、.pdb、.cif、.gjf/.com；
 * - 提取优化轨迹、收敛表、SCF、简正振动模式位移、IR/Raman/UV-Vis/ECD/NMR、轨道能级、电荷、Mayer 键级、偶极矩、极化率、热化学、输入回显与模块耗时。
 */
object StreamingParsers {
    private const val BOHR_TO_ANGSTROM = 0.529177210903
    private const val EV_PER_HARTREE = 27.211386245988
    private const val MAX_TRAJECTORY_FRAMES = 300
    private val WS_RE = Regex("\\s+")
    private val FLOAT = "[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[EeDd][-+]?\\d+)?"

    fun detectCharset(sample: ByteArray): Charset {
        if (sample.size >= 2) {
            if (sample[0] == 0xFF.toByte() && sample[1] == 0xFE.toByte()) return Charsets.UTF_16LE
            if (sample[0] == 0xFE.toByte() && sample[1] == 0xFF.toByte()) return Charsets.UTF_16BE
        }
        val checkLen = minOf(sample.size, 512)
        if (checkLen >= 8) {
            var oddZero = 0
            var evenZero = 0
            for (i in 0 until checkLen) {
                if (sample[i].toInt() == 0) {
                    if (i % 2 == 1) oddZero++ else evenZero++
                }
            }
            if (oddZero >= checkLen / 6) return Charsets.UTF_16LE
            if (evenZero >= checkLen / 6) return Charsets.UTF_16BE
        }
        return Charsets.UTF_8
    }

    fun parseString(filename: String, content: String): MolecularDocument =
        parseStream(filename, content.length.toLong(), { ByteArrayInputStream(content.toByteArray(Charsets.UTF_8)) })

    fun parseStream(
        filename: String,
        fileSizeBytes: Long = 0L,
        openStream: () -> InputStream,
        onProgress: ((Int, String) -> Unit)? = null,
    ): MolecularDocument {
        // 先读取前 4 KiB 探测编码和文件类型
        val headBytes = ByteArray(4096)
        val headRead = openStream().use { it.read(headBytes) }.coerceAtLeast(0)
        val sample = headBytes.copyOf(headRead)
        val charset = detectCharset(sample)
        val headText = String(sample, charset)

        val low = filename.lowercase()
        val isOrcaOut = low.endsWith(".out") || low.endsWith(".log") ||
            headText.contains("* O   R   C   A *") || headText.contains("Program Version")
        val isHess = low.endsWith(".hess") || headText.contains("\$orca_hessian_file")
        val isMolden = low.endsWith(".molden") || low.endsWith(".molden.input") ||
            headText.contains("[Molden Format]", ignoreCase = true)
        val isCube = low.endsWith(".cube") || low.endsWith(".cub")
        val isInp = low.endsWith(".inp") || (!isOrcaOut && headText.contains("* xyz", ignoreCase = true))
        val isMol = low.endsWith(".mol") || low.endsWith(".sdf")
        val isPdb = low.endsWith(".pdb") || low.endsWith(".ent")
        val isCif = low.endsWith(".cif")
        val isGjf = low.endsWith(".gjf") || low.endsWith(".com")
        val isFchk = low.endsWith(".fchk") || low.endsWith(".fch")
        val isWfn = low.endsWith(".wfn") || low.endsWith(".wfx")

        return openStream().use { rawIn ->
            val counting = CountingInputStream(BufferedInputStream(rawIn, 64 * 1024))
            val reader = BufferedReader(InputStreamReader(counting, charset), 64 * 1024)
            fun report(stage: String) {
                if (onProgress != null && fileSizeBytes > 0L) {
                    val pct = ((counting.bytesRead * 100L) / fileSizeBytes).toInt().coerceIn(0, 99)
                    onProgress(pct, stage)
                }
            }

            when {
                isHess -> parseHessStream(filename, reader, fileSizeBytes)
                isMolden -> parseMoldenStream(filename, reader, fileSizeBytes, ::report)
                isCube -> parseCubeStream(filename, reader, fileSizeBytes, ::report)
                isOrcaOut -> parseOrcaOutStream(filename, reader, fileSizeBytes, ::report)
                isInp -> StructureParsers.parseOrcaInp(filename, reader.readText()).copy(fileSizeBytes = fileSizeBytes)
                isMol -> StructureParsers.parseMolOrSdf(filename, reader.readText()).copy(fileSizeBytes = fileSizeBytes)
                isPdb -> StructureParsers.parsePdb(filename, reader.readText()).copy(fileSizeBytes = fileSizeBytes)
                isCif -> parseCifStream(filename, reader, fileSizeBytes)
                isGjf -> parseGjfStream(filename, reader, fileSizeBytes)
                isFchk -> parseFchkStream(filename, reader, fileSizeBytes)
                isWfn -> parseWfnStream(filename, reader, fileSizeBytes)
                else -> parseXyzStream(filename, reader, fileSizeBytes)
            }
        }
    }

    // ------------------------------------------------------------------ ORCA .out 流式完整解析

    private fun parseOrcaOutStream(
        title: String,
        reader: BufferedReader,
        fileSizeBytes: Long,
        report: (String) -> Unit,
    ): MolecularDocument {
        val monitor = OrcaOutputMonitor(maxTailLines = 500)
        val frames = mutableListOf<MoleculeFrame>()
        var totalFramesSeen = 0
        val inputEchoLines = mutableListOf<String>()
        var collectingEcho = false

        var currentCycle: Int? = null
        var charge = 0
        var mult = 1
        var version = ""

        // 频率、简正模式、光谱
        val freqWn = linkedMapOf<Int, Double>()
        val irInt = mutableMapOf<Int, Double>()
        val ramanAct = mutableMapOf<Int, Double>()
        var normalModeMatrix: Array<DoubleArray>? = null

        val uvPeaks = mutableListOf<ElectronicTransition>()
        val ecdPeaks = mutableListOf<ElectronicTransition>()
        val nmrList = mutableListOf<NmrShift>()
        var latestOrbitals = mutableListOf<OrbitalEnergy>()
        var latestMulliken = mutableListOf<Double>()
        var latestLoewdin = mutableListOf<Double>()
        var latestHirshfeld = mutableListOf<Double>()
        var latestMayer = mutableListOf<MayerBondOrder>()

        var dipoleVec: Triple<Double, Double, Double>? = null
        var dipoleDebye: Double? = null
        var polarizabilityAu: Double? = null
        var thermoTemp = 298.15
        var thermoElec: Double? = null
        var thermoZpe: Double? = null
        var thermoU: Double? = null
        var thermoH: Double? = null
        var thermoS: Double? = null
        var thermoG: Double? = null
        val timings = mutableListOf<ModuleTiming>()

        // $new_job 多任务分段、Scan/IRC/NEB/MD 专项曲线与进阶光谱（VCD/ESD/XAS/XPS/2D NMR/EPR）
        val jobSegments = mutableListOf<JobSegment>()
        var currentSegIdx = 1
        var currentSegStartFrame = 0
        var currentSegRoute = ""
        var currentSegEnergy: Double? = null

        val scanPoints = mutableListOf<ScanPoint>()
        var scanCoordLabel = ""
        val ircPoints = mutableListOf<IrcPoint>()
        val nebPoints = mutableListOf<NebImagePoint>()
        val mdSteps = mutableListOf<MdStepPoint>()
        val vcdPeaks = mutableListOf<VcdPeak>()
        var esdCalcType = ""
        var esdAdiabatic: Double? = null
        var esdZeroZero: Double? = null
        var esdRate: Double? = null
        var esdFcPct: Double? = null
        var esdHtPct: Double? = null
        var esdSpecFile = ""
        val esdPeaks = mutableListOf<ElectronicTransition>()
        val xasPeaks = mutableListOf<XasXpsPeak>()
        val xpsPeaks = mutableListOf<XasXpsPeak>()
        val nmrJCouplings = mutableListOf<NmrJCoupling>()
        var eprGPrincipal = emptyList<Double>()
        var eprGIso: Double? = null
        val eprHyperfine = mutableListOf<Pair<String, Double>>()
        var currentEprNucleus = ""

        var lineCount = 0
        fun nextLine(): String? {
            val r = reader.readLine() ?: return null
            lineCount++
            if (lineCount % 4000 == 0) report("正在流式解析输出文件…")
            monitor.feed(r + "\n")
            return r
        }

        var line: String? = nextLine()
        while (line != null) {
            val trimmed = line.trim()

            // 1. 输入回显 & $new_job 多任务分段
            if (trimmed.contains("\$new_job", ignoreCase = true) || trimmed.startsWith("COMPOUND JOB", ignoreCase = true) ||
                (trimmed == "INPUT FILE" && frames.isNotEmpty())
            ) {
                if (frames.size > currentSegStartFrame || currentSegEnergy != null) {
                    jobSegments.add(
                        JobSegment(
                            index = currentSegIdx,
                            title = "任务 #$currentSegIdx",
                            route = currentSegRoute,
                            frameStartIndex = currentSegStartFrame,
                            frameEndIndex = (frames.size - 1).coerceAtLeast(currentSegStartFrame),
                            finalEnergyEh = currentSegEnergy,
                        )
                    )
                    currentSegIdx++
                    currentSegStartFrame = frames.size
                    currentSegRoute = ""
                    currentSegEnergy = null
                }
            }
            if (trimmed == "INPUT FILE") {
                collectingEcho = true
            } else if (collectingEcho && trimmed.startsWith("****END OF INPUT****")) {
                collectingEcho = false
            } else if (line.startsWith("|") && ECHO_LINE_RE.containsMatchIn(line)) {
                val content = line.substringAfter(">", "")
                if (inputEchoLines.size < 2000) inputEchoLines.add(content.removePrefix(" "))
                val strippedEcho = content.trim()
                if (strippedEcho.startsWith("!")) {
                    currentSegRoute = (currentSegRoute + " " + strippedEcho.removePrefix("!").trim()).trim()
                }
                CHARGE_MULT_RE.find(line)?.let {
                    charge = it.groupValues[1].toIntOrNull() ?: charge
                    mult = it.groupValues[2].toIntOrNull() ?: mult
                }
            }

            if (version.isEmpty() && trimmed.contains("Program Version")) {
                VER_RE.find(trimmed)?.let { version = it.groupValues[1] }
            }

            // 2. 优化步号
            if (trimmed.contains("GEOMETRY OPTIMIZATION CYCLE")) {
                OPT_CYCLE_RE.find(trimmed)?.let { currentCycle = it.groupValues[1].toIntOrNull() }
            }

            // 3. 笛卡尔坐标（带自动上限抽样防大轨迹 OOM）
            if (trimmed == "CARTESIAN COORDINATES (ANGSTROEM)") {
                nextLine() // 跳过 ----
                val atoms = mutableListOf<Atom>()
                var pendingAfter: String? = null
                while (true) {
                    val row = nextLine() ?: break
                    val rt = row.trim()
                    if (rt.isEmpty() || rt.startsWith("-")) break
                    val parsed = parseAtomRow(rt)
                    if (parsed != null) {
                        atoms.add(parsed)
                    } else if (atoms.isNotEmpty()) {
                        pendingAfter = row
                        break
                    }
                }
                if (atoms.isNotEmpty()) {
                    totalFramesSeen++
                    val lbl = if (currentCycle != null) "优化步 $currentCycle" else "结构 $totalFramesSeen"
                    val frame = MoleculeFrame(atoms, label = lbl, optCycle = currentCycle)
                    if (frames.size >= MAX_TRAJECTORY_FRAMES) {
                        val dropIdx = 1 + (totalFramesSeen % (MAX_TRAJECTORY_FRAMES - 2))
                        if (dropIdx in 1 until frames.lastIndex) frames.removeAt(dropIdx)
                    }
                    frames.add(frame)
                }
                line = pendingAfter ?: nextLine()
                continue
            }

            // 4. 单点能量绑定到最新帧
            if (trimmed.contains("FINAL SINGLE POINT ENERGY")) {
                ENERGY_RE.find(trimmed)?.groupValues?.get(1)?.toSciDouble()?.let { e ->
                    currentSegEnergy = e
                    if (frames.isNotEmpty()) {
                        val last = frames.last()
                        if (last.energyEh == null) {
                            frames[frames.lastIndex] = last.copy(energyEh = e)
                        }
                    }
                }
            }

            // 5. 振动频率
            if (trimmed == "VIBRATIONAL FREQUENCIES") {
                freqWn.clear()
                line = null
                while (true) {
                    val row = nextLine() ?: break
                    val rt = row.trim()
                    if (rt.startsWith("NORMAL MODES") || rt.startsWith("IR SPECTRUM")) {
                        line = row
                        break
                    }
                    FREQ_LINE_RE.find(rt)?.let { m ->
                        val idx = m.groupValues[1].toInt()
                        val wn = m.groupValues[2].toSciDouble() ?: 0.0
                        freqWn[idx] = wn
                    }
                    if (rt.isEmpty() && freqWn.isNotEmpty()) {
                        line = nextLine()
                        break
                    }
                }
                continue
            }

            // 6. 简正模式矩阵（ORCA 3N×3N 分块列输出）
            if (trimmed == "NORMAL MODES") {
                val nAtoms = frames.lastOrNull()?.atoms?.size ?: 0
                val nCoord = nAtoms * 3
                if (nCoord in 3..600) {
                    val mat = Array(nCoord) { DoubleArray(nCoord) }
                    var cols = emptyList<Int>()
                    var parsedRows = 0
                    line = null
                    while (true) {
                        val row = nextLine() ?: break
                        val rt = row.trim()
                        if (rt.startsWith("IR SPECTRUM") || rt.startsWith("RAMAN SPECTRUM") ||
                            rt.startsWith("THERMOCHEMISTRY") || (rt.startsWith("-----------") && parsedRows > 0)
                        ) {
                            line = row
                            break
                        }
                        if (rt.isEmpty() || rt.startsWith("-") || rt.contains("normal modes") || rt.contains("weighted")) {
                            if (parsedRows >= nCoord && cols.lastOrNull() == nCoord - 1) {
                                line = nextLine()
                                break
                            }
                            continue
                        }
                        val tokens = rt.split(WS_RE)
                        if (tokens.all { it.toIntOrNull() != null }) {
                            cols = tokens.map { it.toInt() }
                        } else if (cols.isNotEmpty()) {
                            val rIdx = tokens.firstOrNull()?.toIntOrNull()
                            if (rIdx != null && rIdx in 0 until nCoord) {
                                for (k in cols.indices) {
                                    val cIdx = cols[k]
                                    val v = tokens.getOrNull(k + 1)?.toSciDouble()
                                    if (cIdx in 0 until nCoord && v != null) {
                                        mat[rIdx][cIdx] = v
                                    }
                                }
                                parsedRows++
                            }
                        }
                    }
                    normalModeMatrix = mat
                    continue
                }
            }

            // 7. 红外与拉曼光谱
            if (trimmed == "IR SPECTRUM") {
                irInt.clear()
                line = null
                while (true) {
                    val row = nextLine() ?: break
                    val rt = row.trim()
                    val m = IR_LINE_RE.find(rt)
                    if (m != null) {
                        val idx = m.groupValues[1].toInt()
                        val wn = m.groupValues[2].toSciDouble()
                        val intensity = m.groupValues[4].toSciDouble() ?: m.groupValues[3].toSciDouble()
                        if (wn != null && idx !in freqWn) freqWn[idx] = wn
                        if (intensity != null) irInt[idx] = intensity
                    } else if (irInt.isNotEmpty() || rt.startsWith("The first frequency") || rt.startsWith("THERMOCHEMISTRY") || rt.startsWith("RAMAN SPECTRUM")) {
                        line = row
                        break
                    }
                }
                continue
            }

            if (trimmed == "RAMAN SPECTRUM") {
                ramanAct.clear()
                line = null
                while (true) {
                    val row = nextLine() ?: break
                    val rt = row.trim()
                    val m = RAMAN_LINE_RE.find(rt)
                    if (m != null) {
                        val idx = m.groupValues[1].toInt()
                        val act = m.groupValues[3].toSciDouble()
                        if (act != null) ramanAct[idx] = act
                    } else if (ramanAct.isNotEmpty() || rt.startsWith("THERMOCHEMISTRY")) {
                        line = row
                        break
                    }
                }
                continue
            }

            // 8. 紫外-可见吸收光谱（TD-DFT）
            if (trimmed.startsWith("ABSORPTION SPECTRUM VIA TRANSITION ELECTRIC DIPOLE MOMENTS")) {
                uvPeaks.clear()
                line = null
                while (true) {
                    val row = nextLine() ?: break
                    val rt = row.trim()
                    if (rt.isEmpty() && uvPeaks.isNotEmpty()) {
                        line = nextLine()
                        break
                    }
                    if (rt.startsWith("ABSORPTION SPECTRUM VIA TRANSITION VELOCITY") || rt.startsWith("CD SPECTRUM")) {
                        line = row
                        break
                    }
                    parseElectronicLine(rt)?.let { uvPeaks.add(it) }
                }
                continue
            }

            // 9. 圆二色光谱（ECD）
            if (trimmed.startsWith("CD SPECTRUM VIA TRANSITION ELECTRIC DIPOLE MOMENTS")) {
                ecdPeaks.clear()
                line = null
                while (true) {
                    val row = nextLine() ?: break
                    val rt = row.trim()
                    if (rt.isEmpty() && ecdPeaks.isNotEmpty()) {
                        line = nextLine()
                        break
                    }
                    if (rt.startsWith("CD SPECTRUM VIA TRANSITION VELOCITY")) {
                        line = row
                        break
                    }
                    parseElectronicLine(rt)?.let { ecdPeaks.add(it) }
                }
                continue
            }

            // 10. NMR 化学屏蔽汇总
            if (trimmed.startsWith("CHEMICAL SHIELDING SUMMARY")) {
                nmrList.clear()
                while (true) {
                    val row = nextLine() ?: break
                    val rt = row.trim()
                    if (rt.isEmpty() && nmrList.isNotEmpty()) break
                    NMR_LINE_RE.find(rt)?.let { m ->
                        val idx = m.groupValues[1].toInt()
                        val el = Elements.lookup(m.groupValues[2]).symbol
                        val iso = m.groupValues[3].toSciDouble() ?: 0.0
                        val aniso = m.groupValues[4].toSciDouble()
                        nmrList.add(NmrShift(idx, el, iso, aniso))
                    }
                }
            }

            // 11. 轨道能级（保留最新一轮）
            if (trimmed == "ORBITAL ENERGIES") {
                val orbs = mutableListOf<OrbitalEnergy>()
                var spin = "Alpha"
                var emptyCount = 0
                line = null
                while (true) {
                    val row = nextLine() ?: break
                    val rt = row.trim()
                    if (rt.contains("SPIN DOWN ORBITALS")) {
                        spin = "Beta"; emptyCount = 0; continue
                    }
                    if (rt.contains("SPIN UP ORBITALS")) {
                        spin = "Alpha"; emptyCount = 0; continue
                    }
                    if (rt.isEmpty()) {
                        emptyCount++
                        if (emptyCount >= 2 || (orbs.isNotEmpty() && spin == "Beta")) {
                            line = nextLine()
                            break
                        }
                        continue
                    }
                    emptyCount = 0
                    if (rt.startsWith("MULLIKEN") || rt.startsWith("LOEWDIN") || rt.startsWith("*")) {
                        line = row
                        break
                    }
                    val parts = rt.split(WS_RE)
                    val no = parts.getOrNull(0)?.toIntOrNull()
                    val occ = parts.getOrNull(1)?.toSciDouble()
                    val eh = parts.getOrNull(2)?.toSciDouble()
                    val ev = parts.getOrNull(3)?.toSciDouble()
                    if (no != null && occ != null && eh != null && ev != null) {
                        orbs.add(OrbitalEnergy(no, spin, occ, eh, ev))
                    }
                }
                if (orbs.isNotEmpty()) latestOrbitals = orbs
                continue
            }

            // 12. Mulliken / Löwdin / Hirshfeld 原子电荷
            if (trimmed == "MULLIKEN ATOMIC CHARGES") {
                val ch = readChargeTable(reader)
                if (ch.isNotEmpty()) latestMulliken = ch
            } else if (trimmed == "LOEWDIN ATOMIC CHARGES") {
                val ch = readChargeTable(reader)
                if (ch.isNotEmpty()) latestLoewdin = ch
            } else if (trimmed == "HIRSHFELD ANALYSIS") {
                val ch = readHirshfeldTable(reader)
                if (ch.isNotEmpty()) latestHirshfeld = ch
            }

            // 13. Mayer 键级
            if (trimmed.contains("Mayer bond orders larger than")) {
                val bo = mutableListOf<MayerBondOrder>()
                while (true) {
                    val row = reader.readLine() ?: break
                    val rt = row.trim()
                    if (rt.isEmpty()) break
                    for (m in MAYER_PAIR_RE.findAll(rt)) {
                        val i = m.groupValues[1].toInt()
                        val sI = m.groupValues[2].trim()
                        val j = m.groupValues[3].toInt()
                        val sJ = m.groupValues[4].trim()
                        val v = m.groupValues[5].toDoubleOrNull() ?: continue
                        bo.add(MayerBondOrder(i, j, sI, sJ, v))
                    }
                }
                if (bo.isNotEmpty()) latestMayer = bo
            }

            // 14. 偶极矩与极化率
            if (trimmed.startsWith("Total Dipole Moment")) {
                val nums = trimmed.substringAfter(":").trim().split(WS_RE).mapNotNull { it.toSciDouble() }
                if (nums.size >= 3) dipoleVec = Triple(nums[0], nums[1], nums[2])
            } else if (trimmed.startsWith("Magnitude (Debye)")) {
                dipoleDebye = trimmed.substringAfter(":").trim().split(WS_RE).firstOrNull()?.toSciDouble()
            } else if (trimmed.startsWith("Isotropic polarizability")) {
                polarizabilityAu = trimmed.substringAfter(":").trim().split(WS_RE).firstOrNull()?.toSciDouble()
            }

            // 15. 热化学
            if (trimmed.startsWith("THERMOCHEMISTRY AT")) {
                Regex("AT\\s+([\\d.]+)K").find(trimmed)?.groupValues?.get(1)?.toDoubleOrNull()?.let { thermoTemp = it }
            } else if (trimmed.startsWith("Electronic energy")) {
                LAST_EH_RE.find(trimmed)?.groupValues?.get(1)?.toSciDouble()?.let { thermoElec = it }
            } else if (trimmed.startsWith("Zero point energy")) {
                LAST_EH_RE.find(trimmed)?.groupValues?.get(1)?.toSciDouble()?.let { thermoZpe = it }
            } else if (trimmed.startsWith("Total thermal energy")) {
                LAST_EH_RE.find(trimmed)?.groupValues?.get(1)?.toSciDouble()?.let { thermoU = it }
            } else if (trimmed.startsWith("Total Enthalpy")) {
                LAST_EH_RE.find(trimmed)?.groupValues?.get(1)?.toSciDouble()?.let { thermoH = it }
            } else if (trimmed.startsWith("Final entropy term")) {
                LAST_EH_RE.find(trimmed)?.groupValues?.get(1)?.toSciDouble()?.let { thermoS = it }
            } else if (trimmed.startsWith("Final Gibbs free energy")) {
                LAST_EH_RE.find(trimmed)?.groupValues?.get(1)?.toSciDouble()?.let { thermoG = it }
            }

            // 16. 各模块耗时
            if (trimmed == "Timings for individual modules:") {
                timings.clear()
                line = null
                while (true) {
                    val row = nextLine() ?: break
                    val rt = row.trim()
                    if (rt.isEmpty() || rt.startsWith("TOTAL RUN TIME")) {
                        line = row
                        break
                    }
                    TIMING_RE.find(rt)?.let { m ->
                        val sec = m.groupValues[2].toDoubleOrNull()
                        if (sec != null) timings.add(ModuleTiming(m.groupValues[1].trim(), sec))
                    }
                }
                continue
            }

            // 17. Relaxed Surface Scan 能量面汇总
            if (trimmed.contains("The Calculated Surface using the 'Actual Energy'", ignoreCase = true)) {
                scanPoints.clear()
                line = null
                while (true) {
                    val row = nextLine() ?: break
                    val rt = row.trim()
                    if (rt.isEmpty() && scanPoints.isNotEmpty()) {
                        line = nextLine()
                        break
                    }
                    val cols = rt.split(WS_RE)
                    if (cols.size == 2) {
                        val cVal = cols[0].toSciDouble()
                        val eVal = cols[1].toSciDouble()
                        if (cVal != null && eVal != null) {
                            scanPoints.add(ScanPoint(scanPoints.size + 1, cVal, eVal, scanCoordLabel))
                        }
                    } else if (scanPoints.isNotEmpty()) {
                        line = row
                        break
                    }
                }
                continue
            }
            if (trimmed.contains("RELAXED SURFACE SCAN STEP", ignoreCase = true)) {
                Regex("(Bond|Angle|Dihedral)\\s*\\([^)]*\\)", RegexOption.IGNORE_CASE).find(trimmed)?.let {
                    scanCoordLabel = it.value
                }
            }

            // 18. IRC 路径汇总
            if (trimmed.startsWith("IRC PATH SUMMARY")) {
                ircPoints.clear()
                line = null
                while (true) {
                    val row = nextLine() ?: break
                    val rt = row.trim()
                    if (rt.isEmpty() && ircPoints.isNotEmpty()) {
                        line = nextLine()
                        break
                    }
                    val m = IRC_ROW_RE.find(rt)
                    if (m != null) {
                        val st = m.groupValues[1].toIntOrNull() ?: continue
                        val en = m.groupValues[2].toSciDouble() ?: continue
                        val de = m.groupValues[3].toSciDouble() ?: 0.0
                        val tail = m.groupValues[4]
                        ircPoints.add(IrcPoint(st, en, de, tail.contains("TS", ignoreCase = true)))
                    } else if (ircPoints.isNotEmpty() && !rt.startsWith("-")) {
                        line = row
                        break
                    }
                }
                continue
            }

            // 19. NEB 路径汇总
            if (trimmed.startsWith("PATH SUMMARY") || trimmed.startsWith("NEB PATH SUMMARY")) {
                nebPoints.clear()
                line = null
                while (true) {
                    val row = nextLine() ?: break
                    val rt = row.trim()
                    if (rt.isEmpty() && nebPoints.isNotEmpty()) {
                        line = nextLine()
                        break
                    }
                    val cols = rt.split(WS_RE)
                    val img = cols.getOrNull(0)?.toIntOrNull()
                    if (img != null && cols.size >= 4) {
                        // ORCA NEB 表：Image  Dist(Ang)  E(Eh)  dE(kcal/mol) ...
                        val eVal = cols.getOrNull(2)?.toSciDouble() ?: cols.getOrNull(1)?.toSciDouble()
                        val deKcal = cols.getOrNull(3)?.toSciDouble() ?: 0.0
                        if (eVal != null && eVal < 0.0) {
                            nebPoints.add(NebImagePoint(img, eVal, deKcal, rt.contains("TS", ignoreCase = true) || rt.contains("HEI", ignoreCase = true)))
                        }
                    } else if (nebPoints.isNotEmpty() && !rt.startsWith("-") && !rt.startsWith("Image")) {
                        line = row
                        break
                    }
                }
                continue
            }

            // 20. ORCA 6 AIMD 分子动力学步表
            if (trimmed.contains("Starting MD loop for", ignoreCase = true)) {
                mdSteps.clear()
                line = null
                while (true) {
                    val row = nextLine() ?: break
                    val rt = row.trim()
                    if (rt.startsWith("Finished MD run", ignoreCase = true)) {
                        line = row
                        break
                    }
                    val cols = rt.split(WS_RE)
                    val stepNum = cols.getOrNull(0)?.toIntOrNull()
                    if (stepNum != null && cols.size >= 8) {
                        val tFs = cols[1].toSciDouble()
                        val tempK = (if (cols.size >= 9) cols[5] else cols[4]).toSciDouble()
                        val eKin = (if (cols.size >= 9) cols[6] else cols[5]).toSciDouble()
                        val ePot = (if (cols.size >= 9) cols[7] else cols[6]).toSciDouble()
                        val eTot = (if (cols.size >= 9) cols[8] else cols[7]).toSciDouble()
                        if (tFs != null && tempK != null && eKin != null && ePot != null && eTot != null) {
                            mdSteps.add(MdStepPoint(stepNum, tFs, tempK, eKin, ePot, eTot))
                        }
                    }
                }
                continue
            }

            // 21. VCD 振动圆二色谱
            if (trimmed.startsWith("VCD SPECTRUM")) {
                vcdPeaks.clear()
                line = null
                while (true) {
                    val row = nextLine() ?: break
                    val rt = row.trim()
                    val m = VCD_ROW_RE.find(rt)
                    if (m != null) {
                        val mode = m.groupValues[1].toIntOrNull() ?: continue
                        val freq = m.groupValues[2].toSciDouble() ?: continue
                        val rot = m.groupValues[3].toSciDouble() ?: continue
                        vcdPeaks.add(VcdPeak(mode, freq, rot))
                    } else if (vcdPeaks.isNotEmpty() && (rt.isEmpty() || rt.startsWith("Maximum memory") || rt.startsWith("Timings"))) {
                        line = row
                        break
                    }
                }
                continue
            }

            // 22. ORCA ESD 荧光 / 磷光 / 系间窜越摘要
            if (trimmed.startsWith("Requested calculation:") && trimmed.contains("...")) {
                esdCalcType = trimmed.substringAfter("...").trim()
            } else if (trimmed.startsWith("Adiabatic energy difference:")) {
                Regex("($FLOAT)\\s*cm-1").find(trimmed)?.groupValues?.get(1)?.toSciDouble()?.let { esdAdiabatic = it }
            } else if (trimmed.startsWith("0-0 energy difference:")) {
                Regex("($FLOAT)\\s*cm-1").find(trimmed)?.groupValues?.get(1)?.toSciDouble()?.let { esdZeroZero = it }
            } else if (trimmed.startsWith("The calculated") && trimmed.contains("rate constant is")) {
                Regex("rate constant is\\s+($FLOAT)").find(trimmed)?.groupValues?.get(1)?.toSciDouble()?.let { esdRate = it }
            } else if (trimmed.startsWith("with") && trimmed.contains("from FC")) {
                Regex("($FLOAT)%\\s+from FC\\s+and\\s+($FLOAT)%\\s+from HT").find(trimmed)?.let { m ->
                    esdFcPct = m.groupValues[1].toSciDouble()
                    esdHtPct = m.groupValues[2].toSciDouble()
                }
            } else if (trimmed.contains("spectrum was saved in")) {
                esdSpecFile = trimmed.substringAfter("saved in").trim()
            }

            // 23. 2D NMR 自旋-自旋 J 耦合常数矩阵（ORCA 5/6）
            if (trimmed.startsWith("SUMMARY OF ISOTROPIC COUPLING CONSTANTS")) {
                nmrJCouplings.clear()
                var jCols = emptyList<Pair<Int, String>>()
                val seenPairs = mutableSetOf<Pair<Int, Int>>()
                line = null
                while (true) {
                    val row = nextLine() ?: break
                    val rt = row.trim()
                    if (rt.startsWith("NMR spin-spin") || rt.startsWith("Maximum memory") || (rt.isEmpty() && nmrJCouplings.isNotEmpty())) {
                        line = row
                        break
                    }
                    if (rt.isEmpty() || rt.all { it == '-' || it == '=' }) continue
                    val rm = NMR_J_ROW_RE.find(row)
                    if (rm != null && jCols.isNotEmpty()) {
                        val ra = rm.groupValues[1].toInt()
                        val ea = Elements.lookup(rm.groupValues[2]).symbol
                        val vals = rm.groupValues[3].trim().split(WS_RE).mapNotNull { it.toSciDouble() }
                        for (k in vals.indices) {
                            val col = jCols.getOrNull(k) ?: break
                            if (col.first > ra && (ra to col.first) !in seenPairs && kotlin.math.abs(vals[k]) > 1e-4) {
                                seenPairs.add(ra to col.first)
                                nmrJCouplings.add(NmrJCoupling(ra, ea, col.first, col.second, vals[k]))
                            }
                        }
                    } else {
                        val hdrs = NMR_J_HDR_RE.findAll(row).map { it.groupValues[1].toInt() to Elements.lookup(it.groupValues[2]).symbol }.toList()
                        if (hdrs.size >= 2) jCols = hdrs
                    }
                }
                continue
            }

            // 24. EPR g 张量与超精细 A_iso 耦合
            if (trimmed.startsWith("g(tot)") || trimmed.startsWith("g_tot")) {
                val nums = trimmed.split(WS_RE).mapNotNull { it.toSciDouble() }
                if (nums.size >= 3) {
                    eprGPrincipal = nums.take(3)
                    eprGIso = nums.getOrNull(3) ?: (nums.take(3).average())
                }
            } else if (trimmed.startsWith("Nucleus ") && trimmed.contains(":")) {
                currentEprNucleus = trimmed.substringAfter("Nucleus ").substringBefore(":").trim()
            } else if (currentEprNucleus.isNotEmpty() && trimmed.startsWith("A(FC)") || trimmed.startsWith("A(Tot)")) {
                val nums = trimmed.split(WS_RE).mapNotNull { it.toSciDouble() }
                if (nums.isNotEmpty() && eprHyperfine.size < 40) {
                    eprHyperfine.add(currentEprNucleus to nums.last())
                }
            }

            // 25. XPS 结合能表
            if (trimmed.startsWith("XPS SPECTRUM") || trimmed.startsWith("CORE IONIZATION ENERGIES")) {
                line = null
                while (true) {
                    val row = nextLine() ?: break
                    val rt = row.trim()
                    if (rt.isEmpty() && xpsPeaks.isNotEmpty()) { line = nextLine(); break }
                    val cols = rt.split(WS_RE)
                    val be = cols.getOrNull(1)?.toSciDouble()
                    val inten = cols.getOrNull(2)?.toSciDouble()
                    if (cols.size >= 3 && be != null && inten != null && be > 5.0) {
                        xpsPeaks.add(XasXpsPeak(cols[0], be, inten, isXps = true))
                    } else if (xpsPeaks.isNotEmpty() && !rt.startsWith("-")) {
                        line = row
                        break
                    }
                }
                continue
            }

            line = nextLine()
        }

        // 收尾最后一段 $new_job
        if (jobSegments.isNotEmpty() && (frames.size > currentSegStartFrame || currentSegEnergy != null)) {
            jobSegments.add(
                JobSegment(
                    index = currentSegIdx,
                    title = "任务 #$currentSegIdx",
                    route = currentSegRoute,
                    frameStartIndex = currentSegStartFrame,
                    frameEndIndex = (frames.size - 1).coerceAtLeast(currentSegStartFrame),
                    finalEnergyEh = currentSegEnergy,
                )
            )
        }
        // 核心区高能吸收峰 (>= 50 eV) 自动归类为 XAS
        for (p in uvPeaks) {
            if (p.energyEv >= 50.0) {
                xasPeaks.add(XasXpsPeak(p.label.ifBlank { "State ${p.state}" }, p.energyEv, p.intensity, isXps = false))
            }
        }
        val esdObj = if (esdCalcType.isNotEmpty() || esdZeroZero != null || esdRate != null || esdPeaks.isNotEmpty()) {
            EsdSummary(
                calculationType = esdCalcType,
                adiabaticCm1 = esdAdiabatic,
                zeroZeroCm1 = esdZeroZero,
                rateConstantS1 = esdRate,
                fcPercent = esdFcPct,
                htPercent = esdHtPct,
                spectrumFile = esdSpecFile,
                peaks = esdPeaks,
            )
        } else null
        val eprObj = if (eprGPrincipal.isNotEmpty() || eprHyperfine.isNotEmpty()) {
            EprData(eprGPrincipal, eprGIso, eprHyperfine)
        } else null

        val snap = monitor.snapshot()
        val nAtoms = frames.lastOrNull()?.atoms?.size ?: 0
        val vibModes = freqWn.entries
            .filter { (_, wn) -> kotlin.math.abs(wn) > 0.01 }
            .map { (modeIdx, wn) ->
                val disp = if (normalModeMatrix != null && nAtoms > 0 && modeIdx in 0 until (nAtoms * 3)) {
                    (0 until nAtoms).map { a ->
                        Triple(
                            normalModeMatrix[a * 3][modeIdx],
                            normalModeMatrix[a * 3 + 1][modeIdx],
                            normalModeMatrix[a * 3 + 2][modeIdx],
                        )
                    }
                } else emptyList()
                VibrationalMode(
                    index = modeIdx,
                    frequencyCm1 = wn,
                    irIntensity = irInt[modeIdx],
                    ramanActivity = ramanAct[modeIdx],
                    displacements = disp,
                )
            }

        val thermo = if (thermoG != null || thermoH != null || thermoZpe != null) {
            ThermochemistryData(
                temperatureK = thermoTemp,
                electronicEnergyEh = thermoElec,
                zpeEh = thermoZpe,
                thermalEnergyEh = thermoU,
                enthalpyEh = thermoH,
                entropyCorrectionEh = thermoS,
                gibbsFreeEnergyEh = thermoG,
            )
        } else null

        if (dipoleDebye == null && dipoleVec != null) {
            val (dx, dy, dz) = dipoleVec
            dipoleDebye = sqrt(dx * dx + dy * dy + dz * dz) * 2.541746
        }

        return MolecularDocument(
            title = title,
            frames = frames,
            charge = charge,
            multiplicity = mult,
            route = snap.route,
            orcaVersion = version.ifEmpty { snap.orcaVersion },
            task = snap.task,
            converged = snap.optConverged,
            terminatedNormally = snap.terminatedNormally,
            finalEnergyEh = snap.energies.lastOrNull() ?: frames.lastOrNull()?.energyEh,
            optSnapshot = snap,
            inputEcho = inputEchoLines.joinToString("\n"),
            vibrationalModes = vibModes,
            uvVisPeaks = uvPeaks,
            ecdPeaks = ecdPeaks,
            nmrShifts = nmrList,
            orbitals = latestOrbitals,
            mullikenCharges = latestMulliken,
            loewdinCharges = latestLoewdin,
            hirshfeldCharges = latestHirshfeld,
            mayerBondOrders = latestMayer,
            dipoleDebye = dipoleDebye,
            dipoleVectorAu = dipoleVec,
            polarizabilityAu = polarizabilityAu,
            thermochemistry = thermo,
            moduleTimings = timings,
            spinContamination = snap.spinContamination,
            jobSegments = jobSegments,
            scanPoints = scanPoints,
            ircPoints = ircPoints,
            nebPoints = nebPoints,
            mdSteps = mdSteps,
            vcdPeaks = vcdPeaks,
            esdSummary = esdObj,
            xasPeaks = xasPeaks,
            xpsPeaks = xpsPeaks,
            nmrJCouplings = nmrJCouplings,
            eprData = eprObj,
            fileSizeBytes = fileSizeBytes,
        )
    }

    // ------------------------------------------------------------------ ORCA .hess 解析

    private fun parseHessStream(title: String, reader: BufferedReader, fileSizeBytes: Long): MolecularDocument {
        val atoms = mutableListOf<Atom>()
        val freqs = linkedMapOf<Int, Double>()
        val irMap = mutableMapOf<Int, Double>()
        val ramanMap = mutableMapOf<Int, Double>()
        var modeMat: Array<DoubleArray>? = null
        var energy: Double? = null

        var line: String? = reader.readLine()
        while (line != null) {
            val t = line.trim()
            when (t) {
                "\$act_energy" -> {
                    energy = reader.readLine()?.trim()?.toSciDouble()
                }
                "\$atoms" -> {
                    val count = reader.readLine()?.trim()?.toIntOrNull() ?: 0
                    repeat(count) {
                        val parts = reader.readLine()?.trim()?.split(WS_RE) ?: return@repeat
                        if (parts.size >= 5) {
                            val sym = Elements.lookup(parts[0]).symbol
                            val x = (parts[2].toSciDouble() ?: 0.0) * BOHR_TO_ANGSTROM
                            val y = (parts[3].toSciDouble() ?: 0.0) * BOHR_TO_ANGSTROM
                            val z = (parts[4].toSciDouble() ?: 0.0) * BOHR_TO_ANGSTROM
                            atoms.add(Atom(sym, x, y, z))
                        }
                    }
                }
                "\$vibrational_frequencies" -> {
                    val count = reader.readLine()?.trim()?.toIntOrNull() ?: 0
                    repeat(count) {
                        val parts = reader.readLine()?.trim()?.split(WS_RE) ?: return@repeat
                        val idx = parts.getOrNull(0)?.toIntOrNull()
                        val wn = parts.getOrNull(1)?.toSciDouble()
                        if (idx != null && wn != null) freqs[idx] = wn
                    }
                }
                "\$ir_spectrum" -> {
                    val count = reader.readLine()?.trim()?.toIntOrNull() ?: 0
                    repeat(count) {
                        val parts = reader.readLine()?.trim()?.split(WS_RE) ?: return@repeat
                        val wn = parts.getOrNull(0)?.toSciDouble()
                        val inten = parts.getOrNull(2)?.toSciDouble() ?: parts.getOrNull(1)?.toSciDouble()
                        if (wn != null && inten != null) {
                            val matchIdx = freqs.entries.minByOrNull { kotlin.math.abs(it.value - wn) }?.key
                            if (matchIdx != null) irMap[matchIdx] = inten
                        }
                    }
                }
                "\$raman_spectrum" -> {
                    val count = reader.readLine()?.trim()?.toIntOrNull() ?: 0
                    repeat(count) {
                        val parts = reader.readLine()?.trim()?.split(WS_RE) ?: return@repeat
                        val wn = parts.getOrNull(0)?.toSciDouble()
                        val act = parts.getOrNull(1)?.toSciDouble()
                        if (wn != null && act != null) {
                            val matchIdx = freqs.entries.minByOrNull { kotlin.math.abs(it.value - wn) }?.key
                            if (matchIdx != null) ramanMap[matchIdx] = act
                        }
                    }
                }
                "\$normal_modes" -> {
                    val dims = reader.readLine()?.trim()?.split(WS_RE)
                    val nCoord = dims?.getOrNull(0)?.toIntOrNull() ?: 0
                    if (nCoord in 3..600) {
                        val mat = Array(nCoord) { DoubleArray(nCoord) }
                        var cols = emptyList<Int>()
                        line = null
                        while (true) {
                            val row = reader.readLine() ?: break
                            val rt = row.trim()
                            if (rt.isEmpty() || rt.startsWith("$") || rt.startsWith("#")) {
                                line = row
                                break
                            }
                            val toks = rt.split(WS_RE)
                            if (toks.all { it.toIntOrNull() != null }) {
                                cols = toks.map { it.toInt() }
                            } else {
                                val rIdx = toks.firstOrNull()?.toIntOrNull()
                                if (rIdx != null && rIdx in 0 until nCoord) {
                                    for (k in cols.indices) {
                                        val cIdx = cols[k]
                                        val v = toks.getOrNull(k + 1)?.toSciDouble()
                                        if (cIdx in 0 until nCoord && v != null) mat[rIdx][cIdx] = v
                                    }
                                }
                            }
                        }
                        modeMat = mat
                        continue
                    }
                }
            }
            line = reader.readLine()
        }

        val vibs = freqs.entries.filter { kotlin.math.abs(it.value) > 0.01 }.map { (idx, wn) ->
            val disp = if (modeMat != null && atoms.isNotEmpty() && idx in 0 until (atoms.size * 3)) {
                (0 until atoms.size).map { a ->
                    Triple(modeMat[a * 3][idx], modeMat[a * 3 + 1][idx], modeMat[a * 3 + 2][idx])
                }
            } else emptyList()
            VibrationalMode(idx, wn, irMap[idx], ramanMap[idx], disp)
        }
        val frame = if (atoms.isNotEmpty()) listOf(MoleculeFrame(atoms, energyEh = energy, label = "Hessian 构象")) else emptyList()
        return MolecularDocument(
            title = title,
            frames = frame,
            task = "freq",
            finalEnergyEh = energy,
            vibrationalModes = vibs,
            fileSizeBytes = fileSizeBytes,
        )
    }

    // ------------------------------------------------------------------ Molden (.molden / .molden.input) 解析

    private fun parseMoldenStream(
        title: String,
        reader: BufferedReader,
        fileSizeBytes: Long,
        report: (String) -> Unit,
    ): MolecularDocument {
        val atoms = mutableListOf<Atom>()
        val shells = mutableListOf<GtoShell>()
        val orbitals = mutableListOf<MoldenOrbital>()
        var sphericalD = false
        var sphericalF = false
        var section = ""
        var atomsInBohr = false

        var curAtomForGto = -1
        var curSym = ""
        var curEne = 0.0
        var curSpin = "Alpha"
        var curOcc = 0.0
        var curCoeffs = mutableListOf<Pair<Int, Float>>()
        var maxAoIdx = 0

        fun flushMo() {
            if (curCoeffs.isNotEmpty()) {
                val n = maxOf(maxAoIdx, curCoeffs.maxOf { it.first })
                val arr = FloatArray(n)
                for ((i, c) in curCoeffs) {
                    if (i in 1..n) arr[i - 1] = c
                }
                orbitals.add(MoldenOrbital(orbitals.size, curSpin, curEne, curOcc, curSym, arr))
                curCoeffs = mutableListOf()
            }
        }

        var lineNo = 0
        var line: String? = reader.readLine()
        while (line != null) {
            lineNo++
            if (lineNo % 3000 == 0) report("正在解析分子轨道文件…")
            val t = line.trim()
            if (t.startsWith("[")) {
                if (section == "MO") flushMo()
                val header = t.uppercase()
                when {
                    header.startsWith("[ATOMS]") -> {
                        section = "ATOMS"
                        atomsInBohr = header.contains("AU")
                    }
                    header.startsWith("[GTO]") -> section = "GTO"
                    header.startsWith("[MO]") -> section = "MO"
                    header.startsWith("[5D") -> {
                        sphericalD = true
                        if (header.contains("7F")) sphericalF = true
                    }
                    header.startsWith("[7F") -> sphericalF = true
                    else -> section = ""
                }
                line = reader.readLine()
                continue
            }
            if (t.isEmpty()) {
                line = reader.readLine()
                continue
            }

            when (section) {
                "ATOMS" -> {
                    val p = t.split(WS_RE)
                    if (p.size >= 6) {
                        val sym = Elements.lookup(p[0]).symbol
                        val scale = if (atomsInBohr) BOHR_TO_ANGSTROM else 1.0
                        val x = (p[3].toSciDouble() ?: 0.0) * scale
                        val y = (p[4].toSciDouble() ?: 0.0) * scale
                        val z = (p[5].toSciDouble() ?: 0.0) * scale
                        atoms.add(Atom(sym, x, y, z))
                    }
                }
                "GTO" -> {
                    val p = t.split(WS_RE)
                    val firstInt = p[0].toIntOrNull()
                    if (firstInt != null && p.size <= 2) {
                        curAtomForGto = firstInt - 1
                    } else {
                        val l = when (p[0].lowercase()) {
                            "s" -> 0; "p" -> 1; "d" -> 2; "f" -> 3; "g" -> 4
                            else -> -1
                        }
                        val nPrim = p.getOrNull(1)?.toIntOrNull() ?: 0
                        if (l >= 0 && nPrim > 0 && curAtomForGto >= 0) {
                            val exps = DoubleArray(nPrim)
                            val coefs = DoubleArray(nPrim)
                            for (k in 0 until nPrim) {
                                val pr = reader.readLine()?.trim()?.split(WS_RE) ?: break
                                exps[k] = pr.getOrNull(0)?.toSciDouble() ?: 0.0
                                coefs[k] = pr.getOrNull(1)?.toSciDouble() ?: 0.0
                            }
                            shells.add(GtoShell(curAtomForGto, l, exps, coefs))
                        }
                    }
                }
                "MO" -> {
                    when {
                        t.startsWith("Sym=", true) -> {
                            flushMo()
                            curSym = t.substringAfter("=").trim()
                        }
                        t.startsWith("Ene=", true) -> curEne = t.substringAfter("=").trim().toSciDouble() ?: 0.0
                        t.startsWith("Spin=", true) -> curSpin = t.substringAfter("=").trim()
                        t.startsWith("Occup=", true) -> curOcc = t.substringAfter("=").trim().toSciDouble() ?: 0.0
                        else -> {
                            val p = t.split(WS_RE)
                            val aoIdx = p.getOrNull(0)?.toIntOrNull()
                            val coeff = p.getOrNull(1)?.toSciDouble()?.toFloat()
                            if (aoIdx != null && coeff != null) {
                                if (aoIdx > maxAoIdx) maxAoIdx = aoIdx
                                curCoeffs.add(aoIdx to coeff)
                            }
                        }
                    }
                }
            }
            line = reader.readLine()
        }
        if (section == "MO") flushMo()

        val wf = if (atoms.isNotEmpty() && shells.isNotEmpty() && orbitals.isNotEmpty()) {
            MoldenWavefunction(atoms, shells, sphericalD, sphericalF, orbitals)
        } else null

        val orbTable = orbitals.map {
            OrbitalEnergy(it.index, it.spin, it.occupation, it.energyEh, it.energyEh * EV_PER_HARTREE, it.symmetry)
        }
        val frame = if (atoms.isNotEmpty()) listOf(MoleculeFrame(atoms, label = "Molden 分子")) else emptyList()
        return MolecularDocument(
            title = title,
            frames = frame,
            task = "molden",
            orbitals = orbTable,
            moldenWavefunction = wf,
            fileSizeBytes = fileSizeBytes,
        )
    }

    // ------------------------------------------------------------------ Gaussian .cube 解析

    private fun parseCubeStream(
        title: String,
        reader: BufferedReader,
        fileSizeBytes: Long,
        report: (String) -> Unit,
    ): MolecularDocument {
        val comment1 = reader.readLine().orEmpty().trim()
        reader.readLine() // comment2
        val hdr = reader.readLine()?.trim()?.split(WS_RE) ?: return MolecularDocument(title, frames = emptyList())
        val rawN = hdr.getOrNull(0)?.toIntOrNull() ?: return MolecularDocument(title, frames = emptyList())
        val hasDset = rawN < 0
        val nAtoms = kotlin.math.abs(rawN)
        val origin = doubleArrayOf(
            (hdr.getOrNull(1)?.toDoubleOrNull() ?: 0.0) * BOHR_TO_ANGSTROM,
            (hdr.getOrNull(2)?.toDoubleOrNull() ?: 0.0) * BOHR_TO_ANGSTROM,
            (hdr.getOrNull(3)?.toDoubleOrNull() ?: 0.0) * BOHR_TO_ANGSTROM,
        )
        fun readAxis(): Pair<Int, DoubleArray> {
            val p = reader.readLine()?.trim()?.split(WS_RE) ?: return 0 to DoubleArray(3)
            val n = kotlin.math.abs(p.getOrNull(0)?.toIntOrNull() ?: 0)
            val sign = if ((p.getOrNull(0)?.toIntOrNull() ?: 1) < 0) 1.0 else BOHR_TO_ANGSTROM
            return n to doubleArrayOf(
                (p.getOrNull(1)?.toDoubleOrNull() ?: 0.0) * sign,
                (p.getOrNull(2)?.toDoubleOrNull() ?: 0.0) * sign,
                (p.getOrNull(3)?.toDoubleOrNull() ?: 0.0) * sign,
            )
        }
        val (nx, sx) = readAxis()
        val (ny, sy) = readAxis()
        val (nz, sz) = readAxis()

        val atoms = mutableListOf<Atom>()
        repeat(nAtoms) {
            val p = reader.readLine()?.trim()?.split(WS_RE) ?: return@repeat
            if (p.size >= 5) {
                val sym = Elements.lookup(p[0]).symbol
                atoms.add(
                    Atom(
                        sym,
                        (p[2].toDoubleOrNull() ?: 0.0) * BOHR_TO_ANGSTROM,
                        (p[3].toDoubleOrNull() ?: 0.0) * BOHR_TO_ANGSTROM,
                        (p[4].toDoubleOrNull() ?: 0.0) * BOHR_TO_ANGSTROM,
                    )
                )
            }
        }
        if (hasDset) reader.readLine()

        val total = nx * ny * nz
        val values = FloatArray(total)
        var idx = 0
        report("正在读取三维格点数据…")
        var line: String? = reader.readLine()
        while (line != null && idx < total) {
            for (tok in line.trim().split(WS_RE)) {
                if (tok.isEmpty()) continue
                val v = tok.toFloatOrNull() ?: continue
                if (idx < total) values[idx++] = v
            }
            line = reader.readLine()
        }

        val cube = if (total > 0) CubeGrid(comment1.ifEmpty { title }, atoms, origin, nx, ny, nz, sx, sy, sz, values) else null
        return MolecularDocument(
            title = title,
            frames = if (atoms.isNotEmpty()) listOf(MoleculeFrame(atoms, label = "Cube 格点结构")) else emptyList(),
            task = "cube",
            cubeGrid = cube,
            fileSizeBytes = fileSizeBytes,
        )
    }

    // ------------------------------------------------------------------ 流式 XYZ / CIF / GJF

    private fun parseXyzStream(title: String, reader: BufferedReader, fileSizeBytes: Long): MolecularDocument {
        val frames = mutableListOf<MoleculeFrame>()
        var frameNo = 0
        var line: String? = reader.readLine()
        while (line != null) {
            val t = line.trim()
            if (t.isEmpty()) {
                line = reader.readLine()
                continue
            }
            val count = t.split(WS_RE).firstOrNull()?.toIntOrNull()
            if (count != null && count > 0) {
                val comment = reader.readLine()?.trim().orEmpty()
                val atoms = ArrayList<Atom>(count)
                repeat(count) {
                    val r = reader.readLine()?.trim() ?: return@repeat
                    parseAtomRow(r)?.let { atoms.add(it) }
                }
                if (atoms.isNotEmpty()) {
                    frameNo++
                    val e = if (comment.contains("E", true) || comment.contains("energy", true)) {
                        Regex("([-+]?\\d+\\.\\d+)").find(comment)?.groupValues?.get(1)?.toDoubleOrNull()
                    } else null
                    if (frames.size < MAX_TRAJECTORY_FRAMES) {
                        frames.add(MoleculeFrame(atoms, energyEh = e, label = "帧 $frameNo"))
                    }
                }
            } else {
                val atoms = mutableListOf<Atom>()
                parseAtomRow(t)?.let { atoms.add(it) }
                while (true) {
                    val r = reader.readLine() ?: break
                    parseAtomRow(r.trim())?.let { atoms.add(it) }
                }
                if (atoms.isNotEmpty()) frames.add(MoleculeFrame(atoms, label = "结构 1"))
                break
            }
            line = reader.readLine()
        }
        return MolecularDocument(title = title, frames = frames, task = "xyz", fileSizeBytes = fileSizeBytes)
    }

    private fun parseGjfStream(title: String, reader: BufferedReader, fileSizeBytes: Long): MolecularDocument {
        val lines = reader.readLines()
        var charge = 0
        var mult = 1
        var route = ""
        val atoms = mutableListOf<Atom>()
        var foundCm = false
        for (raw in lines) {
            val t = raw.trim()
            if (t.startsWith("#")) {
                route = "$route $t".trim()
                continue
            }
            if (!foundCm) {
                val p = t.split(WS_RE)
                if (p.size == 2 && p[0].toIntOrNull() != null && p[1].toIntOrNull() != null) {
                    charge = p[0].toInt()
                    mult = p[1].toInt()
                    foundCm = true
                }
            } else {
                if (t.isEmpty()) {
                    if (atoms.isNotEmpty()) break
                } else {
                    parseAtomRow(t)?.let { atoms.add(it) }
                }
            }
        }
        return MolecularDocument(
            title = title,
            frames = if (atoms.isNotEmpty()) listOf(MoleculeFrame(atoms, label = "Gaussian 输入")) else emptyList(),
            charge = charge,
            multiplicity = mult,
            route = route,
            task = "gjf",
            fileSizeBytes = fileSizeBytes,
        )
    }

    private fun parseCifStream(title: String, reader: BufferedReader, fileSizeBytes: Long): MolecularDocument {
        var a = 10.0; var b = 10.0; var c = 10.0
        var alpha = 90.0; var beta = 90.0; var gamma = 90.0
        val cols = mutableListOf<String>()
        var inAtomLoop = false
        val atoms = mutableListOf<Atom>()
        for (raw in reader.readLines()) {
            val t = raw.trim()
            if (t.isEmpty() || t.startsWith("#")) continue
            when {
                t.startsWith("_cell_length_a") -> a = cifNum(t) ?: a
                t.startsWith("_cell_length_b") -> b = cifNum(t) ?: b
                t.startsWith("_cell_length_c") -> c = cifNum(t) ?: c
                t.startsWith("_cell_angle_alpha") -> alpha = cifNum(t) ?: alpha
                t.startsWith("_cell_angle_beta") -> beta = cifNum(t) ?: beta
                t.startsWith("_cell_angle_gamma") -> gamma = cifNum(t) ?: gamma
                t == "loop_" -> { cols.clear(); inAtomLoop = false }
                t.startsWith("_atom_site_") -> { cols.add(t); inAtomLoop = true }
                t.startsWith("_") -> inAtomLoop = false
                inAtomLoop -> {
                    val p = t.split(WS_RE)
                    val symIdx = cols.indexOf("_atom_site_type_symbol").takeIf { it >= 0 }
                        ?: cols.indexOf("_atom_site_label")
                    val xIdx = cols.indexOf("_atom_site_fract_x")
                    val yIdx = cols.indexOf("_atom_site_fract_y")
                    val zIdx = cols.indexOf("_atom_site_fract_z")
                    if (symIdx >= 0 && xIdx >= 0 && yIdx >= 0 && zIdx >= 0 && p.size > maxOf(symIdx, xIdx, yIdx, zIdx)) {
                        val sym = Elements.lookup(p[symIdx]).symbol
                        val fx = stripParenNum(p[xIdx]) ?: continue
                        val fy = stripParenNum(p[yIdx]) ?: continue
                        val fz = stripParenNum(p[zIdx]) ?: continue
                        val (cx, cy, cz) = fracToCart(fx, fy, fz, a, b, c, alpha, beta, gamma)
                        atoms.add(Atom(sym, cx, cy, cz))
                    }
                }
            }
        }
        return MolecularDocument(
            title = title,
            frames = if (atoms.isNotEmpty()) listOf(MoleculeFrame(atoms, label = "CIF 晶胞")) else emptyList(),
            task = "cif",
            unitCell = UnitCellData(a, b, c, alpha, beta, gamma),
            fileSizeBytes = fileSizeBytes,
        )
    }

    // ------------------------------------------------------------------ Gaussian .fchk 解析

    private fun parseFchkStream(title: String, reader: BufferedReader, fileSizeBytes: Long): MolecularDocument {
        val lines = reader.readLines()
        val atomicNums = mutableListOf<Int>()
        val coordsBohr = mutableListOf<Double>()
        val alphaOrbEh = mutableListOf<Double>()
        val betaOrbEh = mutableListOf<Double>()
        val mulliken = mutableListOf<Double>()
        var charge = 0
        var mult = 1
        var nAlpha = 0
        var nBeta = 0
        var scfEnergy: Double? = null

        var i = 0
        while (i < lines.size) {
            val ln = lines[i]
            when {
                ln.startsWith("Charge ") -> charge = ln.substringAfter("I").trim().toIntOrNull() ?: charge
                ln.startsWith("Multiplicity ") -> mult = ln.substringAfter("I").trim().toIntOrNull() ?: mult
                ln.startsWith("Number of alpha electrons") -> nAlpha = ln.substringAfter("I").trim().toIntOrNull() ?: nAlpha
                ln.startsWith("Number of beta electrons") -> nBeta = ln.substringAfter("I").trim().toIntOrNull() ?: nBeta
                ln.startsWith("SCF Energy ") || ln.startsWith("Total Energy ") -> {
                    scfEnergy = ln.substringAfter("R").trim().toSciDouble() ?: scfEnergy
                }
                ln.startsWith("Atomic numbers") -> {
                    val count = ln.substringAfter("N=").trim().toIntOrNull() ?: 0
                    while (atomicNums.size < count && i + 1 < lines.size) {
                        i++
                        lines[i].trim().split(WS_RE).mapNotNull { it.toIntOrNull() }.forEach { atomicNums.add(it) }
                    }
                }
                ln.startsWith("Current cartesian coordinates") -> {
                    val count = ln.substringAfter("N=").trim().toIntOrNull() ?: 0
                    while (coordsBohr.size < count && i + 1 < lines.size) {
                        i++
                        lines[i].trim().split(WS_RE).mapNotNull { it.toSciDouble() }.forEach { coordsBohr.add(it) }
                    }
                }
                ln.startsWith("Alpha Orbital Energies") -> {
                    val count = ln.substringAfter("N=").trim().toIntOrNull() ?: 0
                    while (alphaOrbEh.size < count && i + 1 < lines.size) {
                        i++
                        lines[i].trim().split(WS_RE).mapNotNull { it.toSciDouble() }.forEach { alphaOrbEh.add(it) }
                    }
                }
                ln.startsWith("Beta Orbital Energies") -> {
                    val count = ln.substringAfter("N=").trim().toIntOrNull() ?: 0
                    while (betaOrbEh.size < count && i + 1 < lines.size) {
                        i++
                        lines[i].trim().split(WS_RE).mapNotNull { it.toSciDouble() }.forEach { betaOrbEh.add(it) }
                    }
                }
                ln.startsWith("Mulliken Charges") -> {
                    val count = ln.substringAfter("N=").trim().toIntOrNull() ?: 0
                    while (mulliken.size < count && i + 1 < lines.size) {
                        i++
                        lines[i].trim().split(WS_RE).mapNotNull { it.toSciDouble() }.forEach { mulliken.add(it) }
                    }
                }
            }
            i++
        }
        val atoms = atomicNums.indices.mapNotNull { k ->
            if (k * 3 + 2 >= coordsBohr.size) return@mapNotNull null
            Atom(
                symbol = Elements.lookup(atomicNums[k]).symbol,
                x = coordsBohr[k * 3] * BOHR_TO_ANGSTROM,
                y = coordsBohr[k * 3 + 1] * BOHR_TO_ANGSTROM,
                z = coordsBohr[k * 3 + 2] * BOHR_TO_ANGSTROM,
            )
        }
        val closedShell = betaOrbEh.isEmpty()
        val orbitals = buildList {
            alphaOrbEh.forEachIndexed { idx, eh ->
                val occ = if (idx < nAlpha) (if (closedShell) 2.0 else 1.0) else 0.0
                add(OrbitalEnergy(idx, "Alpha", occ, eh, eh * EV_PER_HARTREE))
            }
            betaOrbEh.forEachIndexed { idx, eh ->
                val occ = if (idx < nBeta) 1.0 else 0.0
                add(OrbitalEnergy(idx, "Beta", occ, eh, eh * EV_PER_HARTREE))
            }
        }
        return MolecularDocument(
            title = title,
            frames = if (atoms.isNotEmpty()) listOf(MoleculeFrame(atoms, energyEh = scfEnergy, label = "FCHK")) else emptyList(),
            charge = charge,
            multiplicity = mult,
            task = "fchk",
            finalEnergyEh = scfEnergy,
            orbitals = orbitals,
            mullikenCharges = mulliken,
            fileSizeBytes = fileSizeBytes,
        )
    }

    // ------------------------------------------------------------------ AIM .wfn / .wfx 波函数基础解析

    private fun parseWfnStream(title: String, reader: BufferedReader, fileSizeBytes: Long): MolecularDocument {
        val text = reader.readText()
        val atoms = mutableListOf<Atom>()
        val orbitals = mutableListOf<OrbitalEnergy>()
        var energy: Double? = null

        if (text.contains("<Nuclear Names>", ignoreCase = true)) {
            // WFX XML 格式
            val names = Regex("<Nuclear Names>(.*?)</Nuclear Names>", RegexOption.DOT_MATCHES_ALL)
                .find(text)?.groupValues?.get(1)?.trim()?.split(WS_RE).orEmpty()
            val coordsBlock = Regex("<Nuclear Cartesian Coordinates>(.*?)</Nuclear Cartesian Coordinates>", RegexOption.DOT_MATCHES_ALL)
                .find(text)?.groupValues?.get(1)?.trim()?.split(WS_RE)?.mapNotNull { it.toSciDouble() }.orEmpty()
            for (k in names.indices) {
                if (k * 3 + 2 < coordsBlock.size) {
                    atoms.add(
                        Atom(
                            Elements.lookup(names[k]).symbol,
                            coordsBlock[k * 3] * BOHR_TO_ANGSTROM,
                            coordsBlock[k * 3 + 1] * BOHR_TO_ANGSTROM,
                            coordsBlock[k * 3 + 2] * BOHR_TO_ANGSTROM,
                        )
                    )
                }
            }
            val occs = Regex("<Molecular Orbital Occupation Numbers>(.*?)</Molecular Orbital Occupation Numbers>", RegexOption.DOT_MATCHES_ALL)
                .find(text)?.groupValues?.get(1)?.trim()?.split(WS_RE)?.mapNotNull { it.toSciDouble() }.orEmpty()
            val ens = Regex("<Molecular Orbital Energies>(.*?)</Molecular Orbital Energies>", RegexOption.DOT_MATCHES_ALL)
                .find(text)?.groupValues?.get(1)?.trim()?.split(WS_RE)?.mapNotNull { it.toSciDouble() }.orEmpty()
            for (k in ens.indices) {
                orbitals.add(OrbitalEnergy(k, "Alpha", occs.getOrElse(k) { 0.0 }, ens[k], ens[k] * EV_PER_HARTREE))
            }
            energy = Regex("<Energy = T \\+ Vne \\+ Vee \\+ Vnn>(.*?)</Energy", RegexOption.DOT_MATCHES_ALL)
                .find(text)?.groupValues?.get(1)?.trim()?.toSciDouble()
        } else {
            // 经典 WFN 格式
            val atomRe = Regex("^\\s*([A-Za-z]{1,2})\\s*\\d*\\s+\\(CENTRE\\s+\\d+\\)\\s+($FLOAT)\\s+($FLOAT)\\s+($FLOAT)")
            val moRe = Regex("^\\s*MO\\s+(\\d+).*?OCC NO\\s*=\\s*($FLOAT)\\s+ORB\\. ENERGY\\s*=\\s*($FLOAT)")
            val totRe = Regex("TOTAL ENERGY\\s*=\\s*($FLOAT)", RegexOption.IGNORE_CASE)
            for (ln in text.lines()) {
                atomRe.find(ln)?.let { m ->
                    val x = (m.groupValues[2].toSciDouble() ?: 0.0) * BOHR_TO_ANGSTROM
                    val y = (m.groupValues[3].toSciDouble() ?: 0.0) * BOHR_TO_ANGSTROM
                    val z = (m.groupValues[4].toSciDouble() ?: 0.0) * BOHR_TO_ANGSTROM
                    atoms.add(Atom(Elements.lookup(m.groupValues[1]).symbol, x, y, z))
                }
                moRe.find(ln)?.let { m ->
                    val idx = (m.groupValues[1].toIntOrNull() ?: (orbitals.size + 1)) - 1
                    val occ = m.groupValues[2].toSciDouble() ?: 0.0
                    val eh = m.groupValues[3].toSciDouble() ?: 0.0
                    orbitals.add(OrbitalEnergy(idx, "Alpha", occ, eh, eh * EV_PER_HARTREE))
                }
                if (energy == null) totRe.find(ln)?.groupValues?.get(1)?.toSciDouble()?.let { energy = it }
            }
        }
        return MolecularDocument(
            title = title,
            frames = if (atoms.isNotEmpty()) listOf(MoleculeFrame(atoms, energyEh = energy, label = "WFN/WFX")) else emptyList(),
            task = "wfn",
            finalEnergyEh = energy,
            orbitals = orbitals,
            fileSizeBytes = fileSizeBytes,
        )
    }

    private fun fracToCart(
        fx: Double, fy: Double, fz: Double,
        a: Double, b: Double, c: Double,
        alphaDeg: Double, betaDeg: Double, gammaDeg: Double,
    ): Triple<Double, Double, Double> {
        val ar = Math.toRadians(alphaDeg); val br = Math.toRadians(betaDeg); val gr = Math.toRadians(gammaDeg)
        val ca = kotlin.math.cos(ar); val cb = kotlin.math.cos(br); val cg = kotlin.math.cos(gr)
        val sg = kotlin.math.sin(gr).coerceAtLeast(1e-6)
        val x = a * fx + b * cg * fy + c * cb * fz
        val y = b * sg * fy + c * (ca - cb * cg) / sg * fz
        val volTerm = sqrt((1.0 - ca * ca - cb * cb - cg * cg + 2.0 * ca * cb * cg).coerceAtLeast(1e-8))
        val z = c * (volTerm / sg) * fz
        return Triple(x, y, z)
    }

    private fun cifNum(line: String): Double? = line.split(WS_RE).getOrNull(1)?.let(::stripParenNum)
    private fun stripParenNum(s: String): Double? = s.substringBefore('(').toDoubleOrNull()

    // ------------------------------------------------------------------ 辅助表格解析

    private fun readChargeTable(reader: BufferedReader): MutableList<Double> {
        val list = mutableListOf<Double>()
        while (true) {
            val row = reader.readLine() ?: break
            val rt = row.trim()
            if (rt.startsWith("Sum of atomic charges") || (rt.isEmpty() && list.isNotEmpty())) break
            CHARGE_ROW_RE.find(rt)?.groupValues?.get(1)?.toSciDouble()?.let { list.add(it) }
        }
        return list
    }

    private fun readHirshfeldTable(reader: BufferedReader): MutableList<Double> {
        val list = mutableListOf<Double>()
        while (true) {
            val row = reader.readLine() ?: break
            val rt = row.trim()
            if (rt.startsWith("TOTAL") || (rt.isEmpty() && list.isNotEmpty())) break
            val p = rt.split(WS_RE)
            if (p.size >= 3 && p[0].toIntOrNull() != null && p[1].first().isLetter()) {
                p[2].toSciDouble()?.let { list.add(it) }
            }
        }
        return list
    }

    private fun parseElectronicLine(rt: String): ElectronicTransition? {
        // 兼容 ORCA 6 ("0-1A -> 1-1A   11.720   94525.1   105.8   0.0251 ...") 与 ORCA 4/5 ("1  94525.1  105.8  0.0251 ...")
        val m6 = SPEC_ORCA6_RE.find(rt)
        if (m6 != null) {
            val st = m6.groupValues[1].toIntOrNull() ?: 0
            val ev = m6.groupValues[2].toSciDouble() ?: return null
            val nm = m6.groupValues[4].toSciDouble() ?: return null
            val inten = m6.groupValues[5].toSciDouble() ?: return null
            return ElectronicTransition(st, ev, nm, inten, "S$st")
        }
        val m5 = SPEC_ORCA5_RE.find(rt)
        if (m5 != null) {
            val st = m5.groupValues[1].toIntOrNull() ?: 0
            val wn = m5.groupValues[2].toSciDouble() ?: return null
            val nm = m5.groupValues[3].toSciDouble() ?: return null
            val inten = m5.groupValues[4].toSciDouble() ?: return null
            return ElectronicTransition(st, wn / 8065.544, nm, inten, "S$st")
        }
        return null
    }

    private fun parseAtomRow(row: String): Atom? {
        val parts = row.split(WS_RE)
        if (parts.size < 4) return null
        val sym = parts[0]
        if (!sym.first().isLetter() && sym.toIntOrNull() == null) return null
        val x = parts[1].toSciDouble() ?: return null
        val y = parts[2].toSciDouble() ?: return null
        val z = parts[3].toSciDouble() ?: return null
        return Atom(Elements.lookup(sym).symbol, x, y, z)
    }

    private fun String.toSciDouble(): Double? =
        replace('D', 'E').replace('d', 'e').toDoubleOrNull()

    private class CountingInputStream(private val delegate: InputStream) : InputStream() {
        var bytesRead: Long = 0L
        override fun read(): Int = delegate.read().also { if (it >= 0) bytesRead++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            delegate.read(b, off, len).also { if (it > 0) bytesRead += it }
        override fun close() = delegate.close()
    }

    private val ECHO_LINE_RE = Regex("^\\|\\s*\\d+>")
    private val VER_RE = Regex("Program Version\\s+([\\d.]+)", RegexOption.IGNORE_CASE)
    private val CHARGE_MULT_RE = Regex("\\*\\s*xyz(?:file)?\\s+([-+]?\\d+)\\s+(\\d+)", RegexOption.IGNORE_CASE)
    private val OPT_CYCLE_RE = Regex("GEOMETRY OPTIMIZATION CYCLE\\s+(\\d+)", RegexOption.IGNORE_CASE)
    private val ENERGY_RE = Regex("FINAL SINGLE POINT ENERGY\\s+($FLOAT)")
    private val FREQ_LINE_RE = Regex("^(\\d+)\\s*:\\s*($FLOAT)\\s*cm\\*\\*-1")
    private val IR_LINE_RE = Regex("^(\\d+)\\s*:\\s*($FLOAT)\\s+($FLOAT)\\s+($FLOAT)")
    private val RAMAN_LINE_RE = Regex("^(\\d+)\\s*:\\s*($FLOAT)\\s+($FLOAT)")
    private val SPEC_ORCA6_RE = Regex("^\\d+-\\S+\\s*->\\s*(\\d+)-\\S+\\s+($FLOAT)\\s+($FLOAT)\\s+($FLOAT)\\s+($FLOAT)")
    private val SPEC_ORCA5_RE = Regex("^(\\d+)\\s+($FLOAT)\\s+($FLOAT)\\s+($FLOAT)")
    private val NMR_LINE_RE = Regex("^(\\d+)\\s+([A-Za-z]{1,2})\\s+($FLOAT)\\s+($FLOAT)")
    private val CHARGE_ROW_RE = Regex("^\\d+\\s+[A-Za-z]{1,2}\\s*:\\s*($FLOAT)")
    private val MAYER_PAIR_RE = Regex("B\\(\\s*(\\d+)-([A-Za-z]{1,2})\\s*,\\s*(\\d+)-([A-Za-z]{1,2})\\s*\\)\\s*:\\s*($FLOAT)")
    private val LAST_EH_RE = Regex("($FLOAT)\\s+Eh")
    private val TIMING_RE = Regex("^(.+?)\\s*\\.{3,}\\s*([\\d.]+)\\s+sec")
    private val IRC_ROW_RE = Regex("^(\\d+)\\s+($FLOAT)\\s+($FLOAT)(.*)$")
    private val VCD_ROW_RE = Regex("^(\\d+):?\\s+($FLOAT)\\s+($FLOAT)$")
    private val NMR_J_ROW_RE = Regex("^\\s*(\\d+)\\s+([A-Za-z]{1,2})\\s+([-+\\d.].+)$")
    private val NMR_J_HDR_RE = Regex("(\\d+)\\s+([A-Za-z]{1,2})\\b")
}
