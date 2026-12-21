package com.orcaview.android.core

import android.content.Context
import org.json.JSONObject

data class BakedFragmentEntry(
    val smiles: String,
    val displayName: String,
    val formula: String,
    val atoms: List<Atom>,
)

/**
 * 与桌面版共用的预烘焙 3D 片段库读取器（`assets/ring_catalog_baked.json`，含 141 种环系/配体/官能团）。
 */
object BakedFragmentCatalog {
    @Volatile
    private var cached: List<BakedFragmentEntry>? = null

    private val friendlyNames: Map<String, String> = mapOf(
        "c1ccccc1" to "苯环 Benzene",
        "c1ccc2ccccc2c1" to "萘 Naphthalene",
        "c1ccc2cc3ccccc3cc2c1" to "蒽 Anthracene",
        "c1ccc2c(c1)ccc1ccccc12" to "菲 Phenanthrene",
        "c1cc2ccc3cccc4ccc(c1)c2c34" to "芘 Pyrene",
        "c1ccc2c(c1)c1ccccc1c1ccccc12" to "苯并菲 Triphenylene",
        "c1ccc(-c2ccccc2)cc1" to "联苯 Biphenyl",
        "c1ccncc1" to "吡啶 Pyridine",
        "c1cncnc1" to "嘧啶 Pyrimidine",
        "c1cnccn1" to "吡嗪 Pyrazine",
        "c1ccc2ncccc2c1" to "喹啉 Quinoline",
        "c1ccc2cnccc2c1" to "异喹啉 Isoquinoline",
        "c1ccoc1" to "呋喃 Furan",
        "c1ccsc1" to "噻吩 Thiophene",
        "c1cc[nH]c1" to "吡咯 Pyrrole",
        "c1c[nH]cn1" to "咪唑 Imidazole",
        "c1ccc2[nH]ccc2c1" to "吲哚 Indole",
        "C1CCCCC1" to "环己烷 Cyclohexane",
        "C1CCCC1" to "环戊烷 Cyclopentane",
        "C1CCC1" to "环丁烷 Cyclobutane",
        "C1CC1" to "环丙烷 Cyclopropane",
        "C1CCOC1" to "四氢呋喃 THF",
        "C1CCNCC1" to "哌啶 Piperidine",
        "C1COCCN1" to "吗啉 Morpholine",
    )

    fun load(context: Context): List<BakedFragmentEntry> {
        cached?.let { return it }
        return runCatching {
            val text = context.assets.open("ring_catalog_baked.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            parseJson(text).also { cached = it }
        }.getOrDefault(emptyList())
    }

    fun parseJson(jsonText: String): List<BakedFragmentEntry> {
        val root = JSONObject(jsonText)
        val items = root.optJSONObject("items") ?: return emptyList()
        val out = ArrayList<BakedFragmentEntry>(items.length())
        val keys = items.keys()
        while (keys.hasNext()) {
            val smi = keys.next()
            val obj = items.optJSONObject(smi) ?: continue
            val arr = obj.optJSONArray("a") ?: continue
            val atoms = ArrayList<Atom>(arr.length())
            for (i in 0 until arr.length()) {
                val row = arr.optJSONArray(i) ?: continue
                if (row.length() < 4) continue
                atoms.add(
                    Atom(
                        symbol = row.optString(0, "C"),
                        x = row.optDouble(1, 0.0),
                        y = row.optDouble(2, 0.0),
                        z = row.optDouble(3, 0.0),
                    )
                )
            }
            if (atoms.isNotEmpty()) {
                val formula = Elements.hillFormula(atoms.map { it.symbol })
                val label = friendlyNames[smi] ?: "$formula ($smi)"
                out.add(BakedFragmentEntry(smi, label, formula, atoms))
            }
        }
        return out.sortedByDescending { it.smiles in friendlyNames }
    }
}
