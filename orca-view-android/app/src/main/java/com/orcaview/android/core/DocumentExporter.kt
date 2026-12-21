package com.orcaview.android.core

import java.util.Locale

/**
 * 分子坐标与量子化学结果导出器（.xyz / .inp / CSV 表格），配合 Android FileProvider 一键分享。
 */
object DocumentExporter {

    fun toXyz(atoms: List<Atom>, comment: String = "Exported by OrcaView Android"): String = buildString {
        append(atoms.size).append('\n')
        append(comment.replace('\n', ' ')).append('\n')
        for (a in atoms) {
            append(
                String.format(
                    Locale.US,
                    "%-4s %14.8f %14.8f %14.8f\n",
                    a.symbol,
                    a.x,
                    a.y,
                    a.z,
                )
            )
        }
    }

    fun frequenciesToCsv(doc: MolecularDocument): String = buildString {
        append("Index,Wavenumber_cm-1,IR_Intensity_km_mol,Raman_Activity,Imaginary\n")
        for (m in doc.vibrationalModes) {
            append(
                String.format(
                    Locale.US,
                    "%d,%.4f,%s,%s,%s\n",
                    m.index,
                    m.frequencyCm1,
                    m.irIntensity?.let { String.format(Locale.US, "%.4f", it) } ?: "",
                    m.ramanActivity?.let { String.format(Locale.US, "%.4f", it) } ?: "",
                    if (m.isImaginary) "YES" else "NO",
                )
            )
        }
    }

    fun orbitalsToCsv(doc: MolecularDocument): String = buildString {
        append("Spin,Index,Occupation,Energy_Eh,Energy_eV\n")
        for (o in doc.orbitals) {
            append(
                String.format(
                    Locale.US,
                    "%s,%d,%.4f,%.6f,%.4f\n",
                    o.spin,
                    o.index,
                    o.occupation,
                    o.energyEh,
                    o.energyEv,
                )
            )
        }
    }

    fun chargesToCsv(doc: MolecularDocument): String = buildString {
        val atoms = doc.frames.lastOrNull()?.atoms.orEmpty()
        val n = maxOf(atoms.size, doc.mullikenCharges.size, doc.loewdinCharges.size, doc.hirshfeldCharges.size)
        append("AtomIndex,Element,Mulliken_e,Loewdin_e,Hirshfeld_e\n")
        for (i in 0 until n) {
            val sym = atoms.getOrNull(i)?.symbol ?: ""
            val m = doc.mullikenCharges.getOrNull(i)?.let { String.format(Locale.US, "%.6f", it) } ?: ""
            val l = doc.loewdinCharges.getOrNull(i)?.let { String.format(Locale.US, "%.6f", it) } ?: ""
            val h = doc.hirshfeldCharges.getOrNull(i)?.let { String.format(Locale.US, "%.6f", it) } ?: ""
            append("${i + 1},$sym,$m,$l,$h\n")
        }
    }

    fun bondOrdersToCsv(doc: MolecularDocument): String = buildString {
        append("AtomI,ElementI,AtomJ,ElementJ,MayerBondOrder\n")
        for (b in doc.mayerBondOrders.sortedByDescending { it.order }) {
            append(
                String.format(
                    Locale.US,
                    "%d,%s,%d,%s,%.5f\n",
                    b.atomI + 1,
                    b.symbolI,
                    b.atomJ + 1,
                    b.symbolJ,
                    b.order,
                )
            )
        }
    }

    fun thermoToCsv(doc: MolecularDocument): String = buildString {
        val th = doc.thermochemistry
        append("Property,Value_Eh,Value_kcal_mol,Value_kJ_mol\n")
        if (th == null) return@buildString
        fun row(name: String, eh: Double?) {
            if (eh == null) return
            append(
                String.format(
                    Locale.US,
                    "%s,%.8f,%.4f,%.4f\n",
                    name,
                    eh,
                    eh * 627.509474,
                    eh * 2625.499639,
                )
            )
        }
        append(String.format(Locale.US, "Temperature_K,%.2f,,\n", th.temperatureK))
        row("Electronic_Energy", th.electronicEnergyEh)
        row("ZPE", th.zpeEh)
        row("Thermal_Energy_U", th.thermalEnergyEh)
        row("Enthalpy_H", th.enthalpyEh)
        row("Entropy_TS", th.entropyCorrectionEh)
        row("Gibbs_Free_Energy_G", th.gibbsFreeEnergyEh)
    }

    fun sanitizeStem(raw: String): String =
        raw.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9_\\-\\u4e00-\\u9fa5]+"), "_").trim('_').ifEmpty { "orcaview" }
}
