package com.orcaview.android.core

import java.util.Locale

enum class MethodCategory(val labelZh: String, val labelEn: String) {
    ALL("全部", "All"),
    HYBRID("杂化泛函", "Hybrid"),
    RANGE_SEPARATED("范围分离", "Range-Sep"),
    GGA("GGA/meta-GGA", "GGA/mGGA"),
    DOUBLE_HYBRID("双杂化", "Double-Hybrid"),
    COMPOSITE("复合 -3c", "Composite"),
    POST_HF("波函数 Post-HF", "Post-HF"),
    XTB("半经验 xTB", "xTB"),
}

data class MethodCatalogEntry(
    val token: String,
    val category: MethodCategory,
    val summaryZh: String,
    val summaryEn: String,
    val aliases: List<String> = emptyList(),
)

data class MixedBasisRule(
    val element: String,
    val basis: String,
    val ecp: String = "",
)

data class ExtraKeywordOption(
    val token: String,
    val labelZh: String,
    val groupZh: String,
)

data class ChainedJobStep(
    val title: String,
    val method: String,
    val basis: String,
    val task: String,
    val dispersion: String = "",
    val extraKeywords: String = "",
    val customBlock: String = "",
)

data class OrcaJobSpec(
    val task: String = "Opt Freq",
    val method: String = "B3LYP",
    val basis: String = "def2-SVP",
    val dispersion: String = "D3BJ",
    val solvent: String = "",
    val charge: Int = 0,
    val multiplicity: Int = 1,
    val nprocs: Int = 8,
    val maxcoreMb: Int = 2000,
    val selectedKeywords: Set<String> = setOf("TightSCF"),
    val extraKeywords: String = "",
    val frozenAtoms: Set<Int> = emptySet(),
    val mixedBasisRules: List<MixedBasisRule> = emptyList(),
    val eField: Triple<Double, Double, Double>? = null,
    val qField: DoubleArray? = null,
    val smearTempK: Double? = null,
    val customBlock: String = "",
    val chainedSteps: List<ChainedJobStep> = emptyList(),
)

object OrcaInputGenerator {
    val taskPresets = listOf("Opt", "Opt Freq", "SP", "OptTS Freq", "Freq", "NumFreq", "TDDFT", "NMR", "IRC", "NEB-TS", "GOAT")
    val methodCatalog: List<MethodCatalogEntry> = listOf(
        MethodCatalogEntry("B3LYP", MethodCategory.HYBRID, "经典全局杂化泛函", "Classic global hybrid DFT", listOf("b3lyp/g")),
        MethodCatalogEntry("PBE0", MethodCategory.HYBRID, "无经验参数杂化泛函", "Parameter-free hybrid DFT", listOf("pbe1pbe")),
        MethodCatalogEntry("M062X", MethodCategory.HYBRID, "高 Hartree-Fock 比例主族泛函", "High-HF main-group meta-hybrid", listOf("m06-2x")),
        MethodCatalogEntry("TPSSh", MethodCategory.HYBRID, "过渡金属友好 meta-hybrid", "Transition-metal meta-hybrid"),
        MethodCatalogEntry("B3PW91", MethodCategory.HYBRID, "传统杂化泛函", "Global hybrid PW91"),
        MethodCatalogEntry("wB97X-D3", MethodCategory.RANGE_SEPARATED, "高精度范围分离+色散", "Range-separated hybrid + D3", listOf("wb97xd")),
        MethodCatalogEntry("wB97M-V", MethodCategory.RANGE_SEPARATED, "基准级范围分离 meta-GGA", "Benchmark range-separated mGGA"),
        MethodCatalogEntry("CAM-B3LYP", MethodCategory.RANGE_SEPARATED, "激发态与电荷转移常用", "Range-separated for TD-DFT/CT"),
        MethodCatalogEntry("LC-BLYP", MethodCategory.RANGE_SEPARATED, "长程校正泛函", "Long-range corrected DFT"),
        MethodCatalogEntry("BP86", MethodCategory.GGA, "快速纯 GGA（配合物优化）", "Fast pure GGA for geometry"),
        MethodCatalogEntry("PBE", MethodCategory.GGA, "通用纯 GGA 泛函", "General-purpose pure GGA"),
        MethodCatalogEntry("BLYP", MethodCategory.GGA, "经典纯 GGA 泛函", "Classic pure GGA"),
        MethodCatalogEntry("r2SCAN", MethodCategory.GGA, "现代数值稳定 meta-GGA", "Modern smooth meta-GGA"),
        MethodCatalogEntry("B2PLYP", MethodCategory.DOUBLE_HYBRID, "经典双杂化（高精度能量）", "Classic double-hybrid DFT"),
        MethodCatalogEntry("DSD-PBEP86", MethodCategory.DOUBLE_HYBRID, "自旋分量缩放双杂化", "Spin-component-scaled double-hybrid"),
        MethodCatalogEntry("wB2PLYP", MethodCategory.DOUBLE_HYBRID, "激发态范围分离双杂化", "Range-separated double-hybrid"),
        MethodCatalogEntry("r2SCAN-3c", MethodCategory.COMPOSITE, "性价比最高全能复合方法", "All-round composite 3c method"),
        MethodCatalogEntry("B97-3c", MethodCategory.COMPOSITE, "超快纯 GGA 复合方法", "Ultra-fast GGA composite"),
        MethodCatalogEntry("PBEh-3c", MethodCategory.COMPOSITE, "杂化复合几何优化方法", "Hybrid composite method"),
        MethodCatalogEntry("wB97X-3c", MethodCategory.COMPOSITE, "范围分离复合方法", "Range-separated composite"),
        MethodCatalogEntry("HF-3c", MethodCategory.COMPOSITE, "极速大体系 Hartree-Fock-3c", "Ultra-fast minimal-basis HF-3c"),
        MethodCatalogEntry("DLPNO-CCSD(T)", MethodCategory.POST_HF, "金标准线性标度耦合簇", "Gold-standard local coupled-cluster", listOf("ccsd(t)")),
        MethodCatalogEntry("RI-MP2", MethodCategory.POST_HF, "RI 加速二阶微扰", "RI-accelerated MP2"),
        MethodCatalogEntry("CCSD(T)", MethodCategory.POST_HF, "正则耦合簇金标准", "Canonical CCSD(T)"),
        MethodCatalogEntry("GFN2-xTB", MethodCategory.XTB, "半经验紧束缚快速预优化", "Fast semiempirical tight-binding", listOf("xtb")),
        MethodCatalogEntry("GFN1-xTB", MethodCategory.XTB, "第一代 GFN-xTB", "First-gen GFN-xTB"),
        MethodCatalogEntry("g-xTB", MethodCategory.XTB, "新一代广义 xTB (ORCA 7)", "Next-gen g-xTB (ORCA 7)"),
    )
    val methodPresets = methodCatalog.map { it.token }
    val compositeMethods = setOf("r2SCAN-3c", "B97-3c", "PBEh-3c", "B3LYP-3c", "wB97X-3c", "HF-3c", "GFN2-xTB", "GFN1-xTB", "g-xTB", "GFN-FF")
    val basisPresets = listOf("def2-SVP", "def2-TZVP", "def2-TZVPP", "def2-QZVPP", "ma-def2-TZVP", "cc-pVTZ", "pcSseg-2", "6-31G*", "SDD", "LANL2DZ", "")
    val ecpPresets = listOf("", "def2-ECP", "SDD", "SK-MCDHF-RSC", "LANL2DZ")

    fun searchMethods(query: String, category: MethodCategory = MethodCategory.ALL): List<MethodCatalogEntry> {
        val q = query.trim().lowercase()
        return methodCatalog.filter { entry ->
            (category == MethodCategory.ALL || entry.category == category) &&
                (q.isEmpty() ||
                    entry.token.lowercase().contains(q) ||
                    entry.summaryZh.lowercase().contains(q) ||
                    entry.summaryEn.lowercase().contains(q) ||
                    entry.aliases.any { it.lowercase().contains(q) })
        }
    }
    val dispersionPresets = listOf("D3BJ", "D4", "D3ZERO", "")
    val solventPresets = listOf("", "Water", "THF", "DCM", "Toluene", "Acetonitrile", "DMSO", "Methanol", "Chloroform", "DMF")

    /** 对齐桌面端 OrcaView 1.1.2 的 28 个高频附加关键词 */
    val quickExtraKeywords: List<ExtraKeywordOption> = listOf(
        ExtraKeywordOption("TightSCF", "紧 SCF 收敛", "SCF"),
        ExtraKeywordOption("VeryTightSCF", "极紧 SCF", "SCF"),
        ExtraKeywordOption("SlowConv", "慢收敛阻尼", "SCF"),
        ExtraKeywordOption("VerySlowConv", "极慢收敛", "SCF"),
        ExtraKeywordOption("KDIIS", "KDIIS 加速", "SCF"),
        ExtraKeywordOption("SOSCF", "二阶 SOSCF", "SCF"),
        ExtraKeywordOption("NoSOSCF", "禁用 SOSCF", "SCF"),
        ExtraKeywordOption("TRAH", "TRAH 稳健收敛", "SCF"),
        ExtraKeywordOption("TightOpt", "紧几何优化", "优化"),
        ExtraKeywordOption("VeryTightOpt", "极紧优化", "优化"),
        ExtraKeywordOption("Calcall", "每步算 Hessian", "优化"),
        ExtraKeywordOption("RIJCOSX", "RIJCOSX 加速", "精度"),
        ExtraKeywordOption("DefGrid3", "高精度积分格", "精度"),
        ExtraKeywordOption("AutoAux", "自动辅助基组", "精度"),
        ExtraKeywordOption("ZORA", "ZORA 相对论", "精度"),
        ExtraKeywordOption("DKH2", "DKH2 相对论", "精度"),
        ExtraKeywordOption("StabilityAnalysis", "波函数稳定性", "诊断"),
        ExtraKeywordOption("TDA", "TDA 近似", "光谱"),
        ExtraKeywordOption("Raman", "拉曼活性", "光谱"),
        ExtraKeywordOption("NMR", "NMR 屏蔽", "光谱"),
        ExtraKeywordOption("PrintBasis", "打印基组", "输出"),
        ExtraKeywordOption("PrintMOs", "打印轨道", "输出"),
        ExtraKeywordOption("Hirshfeld", "Hirshfeld 电荷", "电荷"),
        ExtraKeywordOption("Mayer", "Mayer 键级", "电荷"),
        ExtraKeywordOption("NBO", "NBO 分析", "电荷"),
        ExtraKeywordOption("EField", "外加电场", "外场"),
        ExtraKeywordOption("QField", "外加四极场", "外场"),
        ExtraKeywordOption("SmearTemp", "电子展宽温度", "外场"),
    )

    val multiJobPresets: List<Pair<String, List<ChainedJobStep>>> = listOf(
        "单步计算（无 \$new_job）" to emptyList(),
        "优化+频率 → 高精度单点" to listOf(
            ChainedJobStep("Step 2: 高精度 SP", "wB97X-D3", "def2-TZVP", "SP", extraKeywords = "TightSCF RIJCOSX"),
        ),
        "优化+频率 → TD-DFT 激发态" to listOf(
            ChainedJobStep("Step 2: TD-DFT", "CAM-B3LYP", "def2-TZVP", "SP", extraKeywords = "TightSCF", customBlock = "%tddft\n  nroots 10\nend"),
        ),
        "优化+频率 → NMR 核磁共振" to listOf(
            ChainedJobStep("Step 2: NMR", "PBE0", "def2-TZVP", "NMR", dispersion = "D3BJ", extraKeywords = "TightSCF"),
        ),
    )

    fun generate(atoms: List<Atom>, spec: OrcaJobSpec): String {
        val sb = StringBuilder()
        val isComposite = compositeMethods.any { it.equals(spec.method.trim(), ignoreCase = true) } ||
            spec.method.trim().endsWith("-3c", ignoreCase = true)
        val extraSet = spec.selectedKeywords.filterNot {
            it.equals("EField", true) || it.equals("QField", true) || it.equals("SmearTemp", true)
        }
        val taskToken = if (spec.task.equals("TDDFT", ignoreCase = true)) "SP" else spec.task.trim()

        val keywords = buildList {
            add(spec.method.trim())
            if (spec.basis.isNotBlank() && !isComposite) {
                add(spec.basis.trim())
            }
            if (spec.dispersion.isNotBlank() &&
                !isComposite &&
                !spec.method.contains("D3", ignoreCase = true) &&
                !spec.method.contains("D4", ignoreCase = true) &&
                !spec.method.contains("-V", ignoreCase = true)
            ) {
                add(spec.dispersion.trim())
            }
            if (taskToken.isNotEmpty()) add(taskToken)
            if (spec.solvent.isNotBlank()) {
                add("CPCM(${spec.solvent.trim()})")
            }
            addAll(extraSet)
            if (spec.extraKeywords.isNotBlank()) {
                add(spec.extraKeywords.trim())
            }
        }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.joinToString(" ")

        sb.append("! ").append(keywords).append('\n')
        if (spec.nprocs > 1) {
            sb.append("%pal nprocs ").append(spec.nprocs).append(" end\n")
        }
        sb.append("%maxcore ").append(spec.maxcoreMb.coerceAtLeast(256)).append('\n')

        if (spec.task.equals("TDDFT", ignoreCase = true)) {
            sb.append("%tddft\n  nroots 10\nend\n")
        }

        // 外加电场 / 四极场 / 电子展宽温度（与桌面端 keyword_parameters.py 对齐）
        val hasEField = "EField" in spec.selectedKeywords && spec.eField != null
        val hasQField = "QField" in spec.selectedKeywords && spec.qField != null && spec.qField.size >= 6
        val hasSmear = "SmearTemp" in spec.selectedKeywords && (spec.smearTempK ?: 0.0) > 0.0
        if (hasEField || hasQField || hasSmear) {
            sb.append("%scf\n")
            if (hasEField) {
                val (ex, ey, ez) = spec.eField!!
                sb.append(String.format(Locale.US, "  EField %.6f, %.6f, %.6f\n", ex, ey, ez))
            }
            if (hasQField) {
                val q = spec.qField!!
                sb.append(String.format(Locale.US, "  QField %.6f, %.6f, %.6f, %.6f, %.6f, %.6f\n", q[0], q[1], q[2], q[3], q[4], q[5]))
            }
            if (hasSmear) {
                sb.append(String.format(Locale.US, "  SmearTemp %.1f\n", spec.smearTempK!!))
            }
            sb.append("end\n")
        }

        // 混合基组与有效核势（%basis NewGTO / NewECP，对齐桌面端 1.1.3 job_submit/mixed_basis.py）
        val cleanRules = spec.mixedBasisRules.filter { it.element.isNotBlank() && (it.basis.isNotBlank() || it.ecp.isNotBlank()) }
        if (cleanRules.isNotEmpty() && !isComposite) {
            sb.append("%basis\n")
            for (rule in cleanRules) {
                val elem = rule.element.trim()
                if (rule.basis.isNotBlank()) {
                    sb.append("  NewGTO ").append(elem).append(" \"").append(rule.basis.trim()).append("\" end\n")
                }
                if (rule.ecp.isNotBlank()) {
                    sb.append("  NewECP ").append(elem).append(" \"").append(rule.ecp.trim()).append("\" end\n")
                }
            }
            sb.append("end\n")
        }

        // 冻结原子约束（%geom Constraints { C <idx> C } end end）
        val validFrozen = spec.frozenAtoms.filter { it in atoms.indices }.sorted()
        if (validFrozen.isNotEmpty()) {
            sb.append("%geom\n  Constraints\n")
            for (idx in validFrozen) {
                sb.append("    { C ").append(idx).append(" C }\n")
            }
            sb.append("  end\nend\n")
        }

        if (spec.customBlock.isNotBlank()) {
            sb.append(spec.customBlock.trim()).append('\n')
        }

        sb.append("* xyz ").append(spec.charge).append(' ').append(spec.multiplicity).append('\n')
        for (a in atoms) {
            sb.append(
                String.format(
                    Locale.US,
                    "%-2s %12.6f %12.6f %12.6f\n",
                    a.symbol,
                    a.x,
                    a.y,
                    a.z,
                )
            )
        }
        sb.append("*\n")

        // 多步串联 $new_job
        for (step in spec.chainedSteps) {
            sb.append("\n\$new_job\n")
            val stepComp = compositeMethods.any { it.equals(step.method.trim(), ignoreCase = true) } ||
                step.method.trim().endsWith("-3c", ignoreCase = true)
            val stepKw = buildList {
                add(step.method.trim())
                if (step.basis.isNotBlank() && !stepComp) add(step.basis.trim())
                if (step.dispersion.isNotBlank() && !stepComp) add(step.dispersion.trim())
                if (step.task.isNotBlank()) add(step.task.trim())
                if (spec.solvent.isNotBlank()) add("CPCM(${spec.solvent.trim()})")
                if (step.extraKeywords.isNotBlank()) add(step.extraKeywords.trim())
            }.filter { it.isNotEmpty() }.joinToString(" ")
            sb.append("! ").append(stepKw).append('\n')
            if (step.customBlock.isNotBlank()) {
                sb.append(step.customBlock.trim()).append('\n')
            }
            sb.append("* xyzfile ").append(spec.charge).append(' ').append(spec.multiplicity).append('\n')
        }
        return sb.toString()
    }

    /**
     * 将 ORCA 输出文件中的输入回显（.inp 文本）一键反向还原为可编辑的 OrcaJobSpec。
     */
    fun parseEchoToSpec(inputEcho: String): OrcaJobSpec {
        val lines = inputEcho.replace("\r\n", "\n").lines()
        val routeTokens = mutableListOf<String>()
        var charge = 0
        var mult = 1
        var nprocs = 8
        var maxcore = 2000
        val mixedMap = linkedMapOf<String, Pair<String, String>>()
        for (raw in lines) {
            val t = raw.trim()
            if (t.startsWith("!")) {
                routeTokens.addAll(t.removePrefix("!").trim().split(Regex("\\s+")).filter { it.isNotEmpty() })
            }
            Regex("\\bnprocs\\s+(\\d+)", RegexOption.IGNORE_CASE).find(t)?.groupValues?.get(1)?.toIntOrNull()?.let { nprocs = it }
            Regex("%maxcore\\s+(\\d+)", RegexOption.IGNORE_CASE).find(t)?.groupValues?.get(1)?.toIntOrNull()?.let { maxcore = it }
            Regex("\\*\\s*xyz(?:file)?\\s+([-+]?\\d+)\\s+(\\d+)", RegexOption.IGNORE_CASE).find(t)?.let { m ->
                charge = m.groupValues[1].toIntOrNull() ?: charge
                mult = m.groupValues[2].toIntOrNull() ?: mult
            }
            Regex("\\bNewGTO\\s+([A-Za-z]{1,2})\\s+\"?([^\"\\s]+)\"?", RegexOption.IGNORE_CASE).find(t)?.let { m ->
                val el = m.groupValues[1]
                val prev = mixedMap[el] ?: ("" to "")
                mixedMap[el] = m.groupValues[2] to prev.second
            }
            Regex("\\bNewECP\\s+([A-Za-z]{1,2})\\s+\"?([^\"\\s]+)\"?", RegexOption.IGNORE_CASE).find(t)?.let { m ->
                val el = m.groupValues[1]
                val prev = mixedMap[el] ?: ("" to "")
                mixedMap[el] = prev.first to m.groupValues[2]
            }
        }
        var method = "B3LYP"
        var basis = "def2-SVP"
        var dispersion = ""
        var solvent = ""
        val taskTokens = mutableListOf<String>()
        val selectedExtra = mutableSetOf<String>()
        val leftover = mutableListOf<String>()
        val quickMap = quickExtraKeywords.associateBy { it.token.lowercase() }

        for (tok in routeTokens) {
            val low = tok.lowercase()
            val cpcm = Regex("^cpcm\\(([^)]+)\\)$", RegexOption.IGNORE_CASE).find(tok)
            when {
                cpcm != null -> solvent = cpcm.groupValues[1].trim()
                methodPresets.any { it.equals(tok, true) } -> method = methodPresets.first { it.equals(tok, true) }
                basisPresets.any { it.isNotEmpty() && it.equals(tok, true) } -> basis = basisPresets.first { it.equals(tok, true) }
                dispersionPresets.any { it.isNotEmpty() && it.equals(tok, true) } -> dispersion = dispersionPresets.first { it.equals(tok, true) }
                low in setOf("opt", "optts", "freq", "numfreq", "sp", "irc", "neb-ts", "goat") -> taskTokens.add(tok)
                low in quickMap -> selectedExtra.add(quickMap[low]!!.token)
                else -> leftover.add(tok)
            }
        }
        val task = when {
            inputEcho.contains("%tddft", true) -> "TDDFT"
            taskTokens.isNotEmpty() -> taskTokens.joinToString(" ")
            else -> "Opt Freq"
        }
        return OrcaJobSpec(
            task = task,
            method = method,
            basis = basis,
            dispersion = dispersion,
            solvent = solvent,
            charge = charge,
            multiplicity = mult.coerceAtLeast(1),
            nprocs = nprocs.coerceIn(1, 256),
            maxcoreMb = maxcore.coerceIn(256, 65536),
            selectedKeywords = selectedExtra.ifEmpty { setOf("TightSCF") },
            extraKeywords = leftover.joinToString(" "),
            mixedBasisRules = mixedMap.map { (el, pair) -> MixedBasisRule(el, pair.first, pair.second) },
        )
    }
}
