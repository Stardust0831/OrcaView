package com.orcaview.android.core

/**
 * 轻量多格式分子结构与 ORCA 输出解析器：
 * 支持 ORCA .out/.log（含多步优化轨迹、能量、频率）、.inp、单/多帧 .xyz、.mol/.sdf 与 .pdb。
 */
object StructureParsers {
    private val wsRe = Regex("\\s+")
    private val optCycleRe = Regex("GEOMETRY OPTIMIZATION CYCLE\\s+(\\d+)", RegexOption.IGNORE_CASE)
    private val energyRe = Regex("FINAL SINGLE POINT ENERGY\\s+([-+]?\\d+(?:\\.\\d+)?(?:[EeDd][-+]?\\d+)?)")
    private val chargeMultRe = Regex("\\*\\s*xyz(?:file)?\\s+([-+]?\\d+)\\s+(\\d+)", RegexOption.IGNORE_CASE)
    private val routeEchoRe = Regex("\\|\\s*\\d+>\\s*!\\s*(.+)")
    private val orcaVerRe = Regex("Program Version\\s+([\\d.]+)", RegexOption.IGNORE_CASE)

    fun parseAuto(filename: String, content: String): MolecularDocument {
        val low = filename.lowercase()
        return when {
            low.endsWith(".out") || low.endsWith(".log") || content.contains("* O   R   C   A *") ->
                parseOrcaOut(filename, content)
            low.endsWith(".inp") || content.contains("* xyz", ignoreCase = true) ->
                parseOrcaInp(filename, content)
            low.endsWith(".mol") || low.endsWith(".sdf") ->
                parseMolOrSdf(filename, content)
            low.endsWith(".pdb") ->
                parsePdb(filename, content)
            else ->
                parseXyz(filename, content)
        }
    }

    fun parseXyz(title: String, content: String): MolecularDocument {
        val lines = content.replace("\r\n", "\n").lines()
        val frames = mutableListOf<MoleculeFrame>()
        var idx = 0
        var frameNo = 1
        while (idx < lines.size) {
            while (idx < lines.size && lines[idx].isBlank()) idx++
            if (idx >= lines.size) break
            val count = lines[idx].trim().split(wsRe).firstOrNull()?.toIntOrNull()
            if (count != null && count > 0 && idx + 1 + count < lines.size + 1) {
                val comment = lines.getOrNull(idx + 1)?.trim().orEmpty()
                val atoms = mutableListOf<Atom>()
                for (k in 0 until count) {
                    val row = lines.getOrNull(idx + 2 + k)?.trim().orEmpty()
                    parseAtomLine(row)?.let { atoms.add(it) }
                }
                if (atoms.isNotEmpty()) {
                    val eMatch = Regex("([-+]?\\d+\\.\\d+)").find(comment)
                    val energy = if (comment.contains("E", true) || comment.contains("energy", true)) {
                        eMatch?.groupValues?.get(1)?.toDoubleOrNull()
                    } else null
                    frames.add(MoleculeFrame(atoms, energyEh = energy, label = "帧 $frameNo"))
                    frameNo++
                }
                idx += 2 + count
            } else {
                // 回退：无头纯坐标列表
                val atoms = mutableListOf<Atom>()
                while (idx < lines.size) {
                    parseAtomLine(lines[idx].trim())?.let { atoms.add(it) }
                    idx++
                }
                if (atoms.isNotEmpty()) {
                    frames.add(MoleculeFrame(atoms, label = "结构 1"))
                }
            }
        }
        return MolecularDocument(title = title, frames = frames, task = "xyz")
    }

    fun parseOrcaInp(title: String, content: String): MolecularDocument {
        val lines = content.replace("\r\n", "\n").lines()
        val routes = mutableListOf<String>()
        var charge = 0
        var mult = 1
        val atoms = mutableListOf<Atom>()
        var inXyz = false

        for (raw in lines) {
            val line = raw.substringBefore("#").trim()
            if (line.isEmpty()) continue
            if (line.startsWith("!")) {
                routes.add(line.removePrefix("!").trim())
                continue
            }
            if (!inXyz) {
                val m = chargeMultRe.find(line)
                if (m != null) {
                    charge = m.groupValues[1].toIntOrNull() ?: 0
                    mult = m.groupValues[2].toIntOrNull() ?: 1
                    inXyz = true
                }
            } else {
                if (line.startsWith("*")) {
                    inXyz = false
                } else {
                    parseAtomLine(line)?.let { atoms.add(it) }
                }
            }
        }

        val frames = if (atoms.isNotEmpty()) listOf(MoleculeFrame(atoms, label = "输入结构")) else emptyList()
        return MolecularDocument(
            title = title,
            frames = frames,
            charge = charge,
            multiplicity = mult,
            route = routes.joinToString(" "),
            task = "inp",
        )
    }

    fun parseOrcaOut(title: String, content: String): MolecularDocument {
        val monitor = OrcaOutputMonitor()
        monitor.feed(content)
        val snap = monitor.snapshot()

        val lines = content.replace("\r\n", "\n").lines()
        val frames = mutableListOf<MoleculeFrame>()
        var currentCycle: Int? = null
        var charge = 0
        var mult = 1
        val routes = mutableListOf<String>()
        var version = snap.orcaVersion

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (version.isEmpty() && line.contains("Program Version")) {
                orcaVerRe.find(line)?.let { version = it.groupValues[1] }
            }
            if (line.startsWith("|")) {
                routeEchoRe.find(line)?.let { routes.add(it.groupValues[1].trim()) }
                chargeMultRe.find(line)?.let {
                    charge = it.groupValues[1].toIntOrNull() ?: charge
                    mult = it.groupValues[2].toIntOrNull() ?: mult
                }
            }
            optCycleRe.find(line)?.let {
                currentCycle = it.groupValues[1].toIntOrNull()
            }
            if (line.contains("CARTESIAN COORDINATES (ANGSTROEM)")) {
                i += 2 // 跳过分隔线
                val atoms = mutableListOf<Atom>()
                while (i < lines.size) {
                    val row = lines[i].trim()
                    if (row.isEmpty() || row.startsWith("-")) break
                    parseAtomLine(row)?.let { atoms.add(it) }
                    i++
                }
                if (atoms.isNotEmpty()) {
                    val lbl = if (currentCycle != null) "优化步 $currentCycle" else "结构 ${frames.size + 1}"
                    frames.add(MoleculeFrame(atoms, label = lbl, optCycle = currentCycle))
                }
            } else if (line.contains("FINAL SINGLE POINT ENERGY")) {
                val e = energyRe.find(line)?.groupValues?.get(1)?.replace('D', 'E')?.replace('d', 'e')?.toDoubleOrNull()
                if (e != null && frames.isNotEmpty() && frames.last().energyEh == null) {
                    val last = frames.removeAt(frames.lastIndex)
                    frames.add(last.copy(energyEh = e))
                }
            }
            i++
        }

        // 把简正振动频率映射到 VibrationalMode 列表
        val vibModes = snap.frequencies.map { f ->
            VibrationalMode(
                index = f.index,
                frequencyCm1 = f.wavenumberCm1,
                irIntensity = f.irIntensity,
            )
        }

        return MolecularDocument(
            title = title,
            frames = frames,
            charge = charge,
            multiplicity = mult,
            route = snap.route.ifEmpty { routes.joinToString(" ") },
            orcaVersion = version,
            task = snap.task,
            converged = snap.optConverged,
            terminatedNormally = snap.terminatedNormally,
            finalEnergyEh = snap.energies.lastOrNull() ?: frames.lastOrNull()?.energyEh,
            optSnapshot = snap,
            vibrationalModes = vibModes,
        )
    }

    fun parseMolOrSdf(title: String, content: String): MolecularDocument {
        val lines = content.replace("\r\n", "\n").lines()
        if (lines.size < 5) return MolecularDocument(title, frames = emptyList())
        val countsLine = lines[3]
        val nAtoms = countsLine.take(3).trim().toIntOrNull()
            ?: countsLine.trim().split(wsRe).firstOrNull()?.toIntOrNull()
            ?: return MolecularDocument(title, frames = emptyList())
        val atoms = mutableListOf<Atom>()
        for (i in 0 until nAtoms) {
            val row = lines.getOrNull(4 + i)?.trim().orEmpty()
            val parts = row.split(wsRe)
            if (parts.size >= 4) {
                val x = parts[0].toDoubleOrNull()
                val y = parts[1].toDoubleOrNull()
                val z = parts[2].toDoubleOrNull()
                val sym = parts[3]
                if (x != null && y != null && z != null) {
                    atoms.add(Atom(Elements.lookup(sym).symbol, x, y, z))
                }
            }
        }
        val frames = if (atoms.isNotEmpty()) listOf(MoleculeFrame(atoms, label = "MOL 结构")) else emptyList()
        return MolecularDocument(title = title, frames = frames, task = "mol")
    }

    fun parsePdb(title: String, content: String): MolecularDocument {
        val atoms = mutableListOf<Atom>()
        for (line in content.replace("\r\n", "\n").lines()) {
            if (!line.startsWith("ATOM  ") && !line.startsWith("HETATM")) continue
            if (line.length < 54) continue
            val x = line.substring(30, 38).trim().toDoubleOrNull() ?: continue
            val y = line.substring(38, 46).trim().toDoubleOrNull() ?: continue
            val z = line.substring(46, 54).trim().toDoubleOrNull() ?: continue
            val symRaw = if (line.length >= 78) line.substring(76, 78).trim() else ""
            val fallbackName = line.substring(12, 16).trim().takeWhile { it.isLetter() }
            val sym = Elements.lookup(symRaw.ifEmpty { fallbackName }).symbol
            atoms.add(Atom(sym, x, y, z))
        }
        val frames = if (atoms.isNotEmpty()) listOf(MoleculeFrame(atoms, label = "PDB 结构")) else emptyList()
        return MolecularDocument(title = title, frames = frames, task = "pdb")
    }

    private fun parseAtomLine(line: String): Atom? {
        val parts = line.split(wsRe)
        if (parts.size < 4) return null
        val sym = parts[0]
        if (!sym.first().isLetter() && sym.toIntOrNull() == null) return null
        val x = parts[1].toDoubleOrNull() ?: return null
        val y = parts[2].toDoubleOrNull() ?: return null
        val z = parts[3].toDoubleOrNull() ?: return null
        return Atom(Elements.lookup(sym).symbol, x, y, z)
    }
}
