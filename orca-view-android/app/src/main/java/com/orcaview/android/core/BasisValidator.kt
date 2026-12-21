package com.orcaview.android.core

/**
 * 基组元素覆盖范围校验器（对齐桌面端 OrcaView 1.1.2 job_submit/data.py）。
 * 在生成 .inp 或提交超算前拦截「含重元素却选了轻元素基组」等常见配置错误。
 */
data class BasisCoverageResult(
    val isCovered: Boolean,
    val missingElements: List<String>,
    val recommendation: String = "",
)

object BasisValidator {
    private val zMaxByBasis: Map<String, Int> = mapOf(
        "STO-3G" to 54,
        "3-21G" to 55,
        "6-31G" to 36,
        "6-31G*" to 36,
        "6-31G**" to 36,
        "6-31G(d,p)" to 36,
        "6-31+G*" to 18,
        "6-31+G**" to 18,
        "6-31++G**" to 18,
        "6-311G*" to 36,
        "6-311G**" to 36,
        "6-311+G**" to 20,
        "6-311++G**" to 20,
        "cc-pVDZ" to 36,
        "cc-pVTZ" to 36,
        "cc-pVQZ" to 36,
        "aug-cc-pVDZ" to 36,
        "aug-cc-pVTZ" to 36,
        "pc-1" to 36,
        "pc-2" to 36,
        "pcseg-1" to 36,
        "pcseg-2" to 36,
        "pcSseg-1" to 36,
        "pcSseg-2" to 36,
        "def2-SV(P)" to 86,
        "def2-SVP" to 86,
        "def2-TZVP" to 86,
        "def2-TZVPP" to 86,
        "def2-QZVP" to 86,
        "def2-QZVPP" to 86,
        "ma-def2-SVP" to 86,
        "ma-def2-TZVP" to 86,
        "def2-SVPD" to 86,
        "def2-TZVPD" to 86,
        "def2-mTZVP" to 103,
        "def2-mTZVPP" to 103,
        "Sapporo-DZP-2012" to 54,
        "Sapporo-TZP-2012" to 54,
        "ANO-RCC-MB" to 96,
    )

    fun check(basis: String, method: String, atoms: List<Atom>): BasisCoverageResult {
        val cleanBasis = basis.trim()
        val isComposite = OrcaInputGenerator.compositeMethods.any { it.equals(method.trim(), true) } ||
            method.trim().endsWith("-3c", true)
        if (isComposite || cleanBasis.isEmpty() || atoms.isEmpty()) {
            return BasisCoverageResult(true, emptyList())
        }
        val maxZ = zMaxByBasis.entries.firstOrNull { it.key.equals(cleanBasis, true) }?.value
            ?: return BasisCoverageResult(true, emptyList())

        val missing = atoms
            .map { Elements.lookup(it.symbol) }
            .filter { it.number > maxZ }
            .map { it.symbol }
            .distinct()

        if (missing.isEmpty()) return BasisCoverageResult(true, emptyList())

        val rec = if (atoms.any { Elements.lookup(it.symbol).number > 86 }) {
            "def2-mTZVP / SARC-ZORA-TZVP"
        } else {
            "def2-SVP / def2-TZVP"
        }
        return BasisCoverageResult(false, missing, rec)
    }
}
