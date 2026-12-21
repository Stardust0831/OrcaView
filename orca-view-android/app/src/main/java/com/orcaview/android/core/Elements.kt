package com.orcaview.android.core

/**
 * 完整 118 号元素周期表数据库：
 * 含原子序数、元素符号、规范中文名、共价半径（Å）、范德华半径（Å）、显示半径、默认价键、原子量与 CPK 配色。
 */
data class ElementInfo(
    val number: Int,
    val symbol: String,
    val nameZh: String,
    val covalentRadius: Float,
    val vdwRadius: Float,
    val displayRadius: Float,
    val defaultValence: Int,
    val atomicMass: Double,
    val rgb: Triple<Float, Float, Float>,
    val period: Int,
    val group: Int,
)

object Elements {
    private fun hexRgb(hex: Int): Triple<Float, Float, Float> = Triple(
        ((hex shr 16) and 0xFF) / 255f,
        ((hex shr 8) and 0xFF) / 255f,
        (hex and 0xFF) / 255f,
    )

    val allElements: List<ElementInfo> = listOf(
        // Period 1
        ElementInfo(1, "H", "氢", 0.31f, 1.20f, 0.25f, 1, 1.008, Triple(0.95f, 0.96f, 0.98f), 1, 1),
        ElementInfo(2, "He", "氦", 0.28f, 1.40f, 0.30f, 0, 4.0026, hexRgb(0xD9FFFF), 1, 18),
        // Period 2
        ElementInfo(3, "Li", "锂", 1.28f, 1.82f, 0.50f, 1, 6.94, hexRgb(0xCC80FF), 2, 1),
        ElementInfo(4, "Be", "铍", 0.96f, 1.53f, 0.42f, 2, 9.0122, hexRgb(0xC2FF00), 2, 2),
        ElementInfo(5, "B", "硼", 0.84f, 1.92f, 0.42f, 3, 10.81, hexRgb(0xFFB5B5), 2, 13),
        ElementInfo(6, "C", "碳", 0.76f, 1.70f, 0.40f, 4, 12.011, Triple(0.28f, 0.31f, 0.36f), 2, 14),
        ElementInfo(7, "N", "氮", 0.71f, 1.55f, 0.38f, 3, 14.007, Triple(0.19f, 0.42f, 0.92f), 2, 15),
        ElementInfo(8, "O", "氧", 0.66f, 1.52f, 0.37f, 2, 15.999, Triple(0.88f, 0.19f, 0.21f), 2, 16),
        ElementInfo(9, "F", "氟", 0.57f, 1.47f, 0.35f, 1, 18.998, Triple(0.32f, 0.82f, 0.36f), 2, 17),
        ElementInfo(10, "Ne", "氖", 0.58f, 1.54f, 0.35f, 0, 20.180, hexRgb(0xB3E3F5), 2, 18),
        // Period 3
        ElementInfo(11, "Na", "钠", 1.66f, 2.27f, 0.54f, 1, 22.990, hexRgb(0xAB5CF2), 3, 1),
        ElementInfo(12, "Mg", "镁", 1.41f, 1.73f, 0.48f, 2, 24.305, hexRgb(0x8AFF00), 3, 2),
        ElementInfo(13, "Al", "铝", 1.21f, 1.84f, 0.46f, 3, 26.982, hexRgb(0xBFA6A6), 3, 13),
        ElementInfo(14, "Si", "硅", 1.11f, 2.10f, 0.46f, 4, 28.085, hexRgb(0xF0C8A0), 3, 14),
        ElementInfo(15, "P", "磷", 1.07f, 1.80f, 0.44f, 3, 30.974, Triple(0.96f, 0.52f, 0.08f), 3, 15),
        ElementInfo(16, "S", "硫", 1.05f, 1.80f, 0.44f, 2, 32.06, Triple(0.94f, 0.80f, 0.16f), 3, 16),
        ElementInfo(17, "Cl", "氯", 1.02f, 1.75f, 0.43f, 1, 35.45, Triple(0.12f, 0.76f, 0.25f), 3, 17),
        ElementInfo(18, "Ar", "氩", 1.06f, 1.88f, 0.42f, 0, 39.948, hexRgb(0x80D1E3), 3, 18),
        // Period 4
        ElementInfo(19, "K", "钾", 2.03f, 2.75f, 0.58f, 1, 39.098, hexRgb(0x8F40D4), 4, 1),
        ElementInfo(20, "Ca", "钙", 1.76f, 2.31f, 0.54f, 2, 40.078, hexRgb(0x3DFF00), 4, 2),
        ElementInfo(21, "Sc", "钪", 1.70f, 2.11f, 0.50f, 3, 44.956, hexRgb(0xE6E6E6), 4, 3),
        ElementInfo(22, "Ti", "钛", 1.60f, 2.00f, 0.50f, 4, 47.867, hexRgb(0xBFC2C7), 4, 4),
        ElementInfo(23, "V", "钒", 1.53f, 2.00f, 0.49f, 5, 50.942, hexRgb(0xA6A6AB), 4, 5),
        ElementInfo(24, "Cr", "铬", 1.39f, 2.00f, 0.49f, 6, 51.996, hexRgb(0x8A99C7), 4, 6),
        ElementInfo(25, "Mn", "锰", 1.39f, 2.00f, 0.49f, 4, 54.938, hexRgb(0x9C7AC7), 4, 7),
        ElementInfo(26, "Fe", "铁", 1.32f, 2.00f, 0.49f, 3, 55.845, hexRgb(0xE06633), 4, 8),
        ElementInfo(27, "Co", "钴", 1.26f, 2.00f, 0.48f, 3, 58.933, hexRgb(0xF090A0), 4, 9),
        ElementInfo(28, "Ni", "镍", 1.24f, 1.63f, 0.48f, 2, 58.693, hexRgb(0x50D050), 4, 10),
        ElementInfo(29, "Cu", "铜", 1.32f, 1.40f, 0.48f, 2, 63.546, hexRgb(0xC88033), 4, 11),
        ElementInfo(30, "Zn", "锌", 1.22f, 1.39f, 0.48f, 2, 65.38, hexRgb(0x7D80B0), 4, 12),
        ElementInfo(31, "Ga", "镓", 1.22f, 1.87f, 0.47f, 3, 69.723, hexRgb(0xC28F8F), 4, 13),
        ElementInfo(32, "Ge", "锗", 1.20f, 2.11f, 0.47f, 4, 72.630, hexRgb(0x668F8F), 4, 14),
        ElementInfo(33, "As", "砷", 1.19f, 1.85f, 0.46f, 3, 74.922, hexRgb(0xBD80E3), 4, 15),
        ElementInfo(34, "Se", "硒", 1.20f, 1.90f, 0.46f, 2, 78.971, hexRgb(0xFFA100), 4, 16),
        ElementInfo(35, "Br", "溴", 1.20f, 1.85f, 0.47f, 1, 79.904, hexRgb(0xA62929), 4, 17),
        ElementInfo(36, "Kr", "氪", 1.16f, 2.02f, 0.46f, 0, 83.798, hexRgb(0x5CB8D1), 4, 18),
        // Period 5
        ElementInfo(37, "Rb", "铷", 2.20f, 3.03f, 0.60f, 1, 85.468, hexRgb(0x702EB0), 5, 1),
        ElementInfo(38, "Sr", "锶", 1.95f, 2.49f, 0.56f, 2, 87.62, hexRgb(0x00FF00), 5, 2),
        ElementInfo(39, "Y", "钇", 1.90f, 2.19f, 0.52f, 3, 88.906, hexRgb(0x94FFFF), 5, 3),
        ElementInfo(40, "Zr", "锆", 1.75f, 2.10f, 0.51f, 4, 91.224, hexRgb(0x94E0E0), 5, 4),
        ElementInfo(41, "Nb", "铌", 1.64f, 2.10f, 0.50f, 5, 92.906, hexRgb(0x73C2C9), 5, 5),
        ElementInfo(42, "Mo", "钼", 1.54f, 2.10f, 0.50f, 6, 95.95, hexRgb(0x54B5B5), 5, 6),
        ElementInfo(43, "Tc", "锝", 1.47f, 2.05f, 0.50f, 7, 98.0, hexRgb(0x3B9E9E), 5, 7),
        ElementInfo(44, "Ru", "钌", 1.46f, 2.05f, 0.50f, 4, 101.07, hexRgb(0x248F8F), 5, 8),
        ElementInfo(45, "Rh", "铑", 1.42f, 2.00f, 0.50f, 3, 102.91, hexRgb(0x0A7D8C), 5, 9),
        ElementInfo(46, "Pd", "钯", 1.39f, 1.63f, 0.50f, 2, 106.42, hexRgb(0x006985), 5, 10),
        ElementInfo(47, "Ag", "银", 1.45f, 1.72f, 0.50f, 1, 107.87, hexRgb(0xC0C0C0), 5, 11),
        ElementInfo(48, "Cd", "镉", 1.44f, 1.58f, 0.50f, 2, 112.41, hexRgb(0xFFD98F), 5, 12),
        ElementInfo(49, "In", "铟", 1.42f, 1.93f, 0.49f, 3, 114.82, hexRgb(0xA67573), 5, 13),
        ElementInfo(50, "Sn", "锡", 1.39f, 2.17f, 0.49f, 4, 118.71, hexRgb(0x668080), 5, 14),
        ElementInfo(51, "Sb", "锑", 1.39f, 2.06f, 0.49f, 3, 121.76, hexRgb(0x9E63B5), 5, 15),
        ElementInfo(52, "Te", "碲", 1.38f, 2.06f, 0.49f, 2, 127.60, hexRgb(0xD47A00), 5, 16),
        ElementInfo(53, "I", "碘", 1.39f, 1.98f, 0.50f, 1, 126.90, hexRgb(0x940094), 5, 17),
        ElementInfo(54, "Xe", "氙", 1.40f, 2.16f, 0.50f, 0, 131.29, hexRgb(0x429EB0), 5, 18),
        // Period 6
        ElementInfo(55, "Cs", "铯", 2.44f, 3.43f, 0.62f, 1, 132.91, hexRgb(0x57178F), 6, 1),
        ElementInfo(56, "Ba", "钡", 2.15f, 2.68f, 0.58f, 2, 137.33, hexRgb(0x00C900), 6, 2),
        ElementInfo(57, "La", "镧", 2.07f, 2.40f, 0.54f, 3, 138.91, hexRgb(0x70D4FF), 6, 3),
        ElementInfo(58, "Ce", "铈", 2.04f, 2.35f, 0.54f, 3, 140.12, hexRgb(0xFFFFC7), 6, 3),
        ElementInfo(59, "Pr", "镨", 2.03f, 2.39f, 0.54f, 3, 140.91, hexRgb(0xD9FFC7), 6, 3),
        ElementInfo(60, "Nd", "钕", 2.01f, 2.29f, 0.54f, 3, 144.24, hexRgb(0xC7FFC7), 6, 3),
        ElementInfo(61, "Pm", "钷", 1.99f, 2.36f, 0.54f, 3, 145.0, hexRgb(0xA3FFC7), 6, 3),
        ElementInfo(62, "Sm", "钐", 1.98f, 2.29f, 0.54f, 3, 150.36, hexRgb(0x8FFFC7), 6, 3),
        ElementInfo(63, "Eu", "铕", 1.98f, 2.33f, 0.54f, 3, 151.96, hexRgb(0x61FFC7), 6, 3),
        ElementInfo(64, "Gd", "钆", 1.96f, 2.37f, 0.54f, 3, 157.25, hexRgb(0x45FFC7), 6, 3),
        ElementInfo(65, "Tb", "铽", 1.94f, 2.21f, 0.54f, 3, 158.93, hexRgb(0x30FFC7), 6, 3),
        ElementInfo(66, "Dy", "镝", 1.92f, 2.29f, 0.54f, 3, 162.50, hexRgb(0x1FFFC7), 6, 3),
        ElementInfo(67, "Ho", "钬", 1.92f, 2.16f, 0.54f, 3, 164.93, hexRgb(0x00FF9C), 6, 3),
        ElementInfo(68, "Er", "铒", 1.89f, 2.35f, 0.54f, 3, 167.26, hexRgb(0x00E675), 6, 3),
        ElementInfo(69, "Tm", "铥", 1.90f, 2.27f, 0.54f, 3, 168.93, hexRgb(0x00D452), 6, 3),
        ElementInfo(70, "Yb", "镱", 1.87f, 2.42f, 0.54f, 3, 173.05, hexRgb(0x00BF38), 6, 3),
        ElementInfo(71, "Lu", "镥", 1.87f, 2.21f, 0.54f, 3, 174.97, hexRgb(0x00AB24), 6, 3),
        ElementInfo(72, "Hf", "铪", 1.75f, 2.12f, 0.52f, 4, 178.49, hexRgb(0x4DC2FF), 6, 4),
        ElementInfo(73, "Ta", "钽", 1.70f, 2.17f, 0.52f, 5, 180.95, hexRgb(0x4DA6FF), 6, 5),
        ElementInfo(74, "W", "钨", 1.62f, 2.10f, 0.52f, 6, 183.84, hexRgb(0x2194D6), 6, 6),
        ElementInfo(75, "Re", "铼", 1.51f, 2.05f, 0.51f, 7, 186.21, hexRgb(0x267DAB), 6, 7),
        ElementInfo(76, "Os", "锇", 1.44f, 2.00f, 0.51f, 4, 190.23, hexRgb(0x266696), 6, 8),
        ElementInfo(77, "Ir", "铱", 1.41f, 2.00f, 0.50f, 3, 192.22, hexRgb(0x175487), 6, 9),
        ElementInfo(78, "Pt", "铂", 1.36f, 1.75f, 0.50f, 4, 195.08, hexRgb(0xD0D0E0), 6, 10),
        ElementInfo(79, "Au", "金", 1.36f, 1.66f, 0.50f, 1, 196.97, hexRgb(0xFFD123), 6, 11),
        ElementInfo(80, "Hg", "汞", 1.32f, 1.55f, 0.50f, 2, 200.59, hexRgb(0xB8B8D0), 6, 12),
        ElementInfo(81, "Tl", "铊", 1.45f, 1.96f, 0.50f, 3, 204.38, hexRgb(0xA6544D), 6, 13),
        ElementInfo(82, "Pb", "铅", 1.46f, 2.02f, 0.50f, 4, 207.2, hexRgb(0x575961), 6, 14),
        ElementInfo(83, "Bi", "铋", 1.48f, 2.07f, 0.50f, 3, 208.98, hexRgb(0x9E4FB5), 6, 15),
        ElementInfo(84, "Po", "钋", 1.40f, 1.97f, 0.50f, 2, 209.0, hexRgb(0xAB5C00), 6, 16),
        ElementInfo(85, "At", "砹", 1.50f, 2.02f, 0.50f, 1, 210.0, hexRgb(0x754F45), 6, 17),
        ElementInfo(86, "Rn", "氡", 1.50f, 2.20f, 0.50f, 0, 222.0, hexRgb(0x428296), 6, 18),
        // Period 7
        ElementInfo(87, "Fr", "钫", 2.60f, 3.48f, 0.62f, 1, 223.0, hexRgb(0x420066), 7, 1),
        ElementInfo(88, "Ra", "镭", 2.21f, 2.83f, 0.58f, 2, 226.0, hexRgb(0x007D00), 7, 2),
        ElementInfo(89, "Ac", "锕", 2.15f, 2.47f, 0.54f, 3, 227.0, hexRgb(0x70ABFA), 7, 3),
        ElementInfo(90, "Th", "钍", 2.06f, 2.45f, 0.54f, 4, 232.04, hexRgb(0x00BAFF), 7, 3),
        ElementInfo(91, "Pa", "镤", 2.00f, 2.43f, 0.54f, 5, 231.04, hexRgb(0x00A1FF), 7, 3),
        ElementInfo(92, "U", "铀", 1.96f, 2.41f, 0.54f, 6, 238.03, hexRgb(0x008FFF), 7, 3),
        ElementInfo(93, "Np", "镎", 1.90f, 2.39f, 0.54f, 5, 237.0, hexRgb(0x0080FF), 7, 3),
        ElementInfo(94, "Pu", "钚", 1.87f, 2.43f, 0.54f, 4, 244.0, hexRgb(0x006BFF), 7, 3),
        ElementInfo(95, "Am", "镅", 1.80f, 2.44f, 0.54f, 3, 243.0, hexRgb(0x545CF2), 7, 3),
        ElementInfo(96, "Cm", "锔", 1.69f, 2.45f, 0.54f, 3, 247.0, hexRgb(0x785CE3), 7, 3),
        ElementInfo(97, "Bk", "锫", 1.68f, 2.44f, 0.54f, 3, 247.0, hexRgb(0x8A4FE3), 7, 3),
        ElementInfo(98, "Cf", "锎", 1.68f, 2.45f, 0.54f, 3, 251.0, hexRgb(0xA136D4), 7, 3),
        ElementInfo(99, "Es", "锿", 1.65f, 2.45f, 0.54f, 3, 252.0, hexRgb(0xB31FD4), 7, 3),
        ElementInfo(100, "Fm", "镄", 1.67f, 2.45f, 0.54f, 3, 257.0, hexRgb(0xB31FBA), 7, 3),
        ElementInfo(101, "Md", "钔", 1.73f, 2.46f, 0.54f, 3, 258.0, hexRgb(0xB30DA6), 7, 3),
        ElementInfo(102, "No", "锘", 1.76f, 2.46f, 0.54f, 2, 259.0, hexRgb(0xBD0D87), 7, 3),
        ElementInfo(103, "Lr", "铹", 1.61f, 2.46f, 0.54f, 3, 266.0, hexRgb(0xC70066), 7, 3),
        ElementInfo(104, "Rf", "𬬻", 1.57f, 2.20f, 0.52f, 4, 267.0, hexRgb(0xCC0059), 7, 4),
        ElementInfo(105, "Db", "𬭊", 1.49f, 2.20f, 0.52f, 5, 268.0, hexRgb(0xD1004F), 7, 5),
        ElementInfo(106, "Sg", "𬭳", 1.43f, 2.20f, 0.52f, 6, 269.0, hexRgb(0xD90045), 7, 6),
        ElementInfo(107, "Bh", "𬭛", 1.41f, 2.20f, 0.52f, 7, 270.0, hexRgb(0xE00038), 7, 7),
        ElementInfo(108, "Hs", "𬭶", 1.34f, 2.20f, 0.52f, 8, 277.0, hexRgb(0xE6002E), 7, 8),
        ElementInfo(109, "Mt", "鿏", 1.29f, 2.20f, 0.52f, 3, 278.0, hexRgb(0xEB0026), 7, 9),
        ElementInfo(110, "Ds", "𫟼", 1.28f, 2.20f, 0.52f, 4, 281.0, hexRgb(0xEB0026), 7, 10),
        ElementInfo(111, "Rg", "𬬭", 1.21f, 2.20f, 0.52f, 3, 282.0, hexRgb(0xEB0026), 7, 11),
        ElementInfo(112, "Cn", "鿔", 1.22f, 2.20f, 0.52f, 2, 285.0, hexRgb(0xEB0026), 7, 12),
        ElementInfo(113, "Nh", "鿭", 1.36f, 2.20f, 0.52f, 3, 286.0, hexRgb(0xEB0026), 7, 13),
        ElementInfo(114, "Fl", "𫓧", 1.43f, 2.20f, 0.52f, 4, 289.0, hexRgb(0xEB0026), 7, 14),
        ElementInfo(115, "Mc", "镆", 1.62f, 2.20f, 0.52f, 3, 290.0, hexRgb(0xEB0026), 7, 15),
        ElementInfo(116, "Lv", "𫟷", 1.75f, 2.20f, 0.52f, 2, 293.0, hexRgb(0xEB0026), 7, 16),
        ElementInfo(117, "Ts", "鿬", 1.65f, 2.20f, 0.52f, 1, 294.0, hexRgb(0xEB0026), 7, 17),
        ElementInfo(118, "Og", "鿫", 1.57f, 2.20f, 0.52f, 0, 294.0, hexRgb(0xEB0026), 7, 18),
    )

    private val bySymbol: Map<String, ElementInfo> = allElements.associateBy { it.symbol.lowercase() }
    private val byNumber: Map<Int, ElementInfo> = allElements.associateBy { it.number }

    /** 手机端底部常用元素快捷胶囊顺序 */
    val quickBarSymbols: List<String> = listOf("C", "H", "N", "O", "F", "P", "S", "Cl", "Br", "I", "Si", "B", "Fe", "Pd", "Pt", "Cu")

    fun lookup(number: Int): ElementInfo =
        byNumber[number] ?: ElementInfo(number, "X", "未知", 1.35f, 1.90f, 0.45f, 4, 12.011, Triple(0.55f, 0.58f, 0.65f), 0, 0)

    fun lookup(symbolOrNum: String): ElementInfo {
        val clean = symbolOrNum.trim()
        clean.toIntOrNull()?.let { n ->
            byNumber[n]?.let { return it }
        }
        val letters = clean.takeWhile { it.isLetter() }
        bySymbol[letters.lowercase()]?.let { return it }
        val formatted = letters.lowercase().replaceFirstChar { it.uppercase() }.ifEmpty { "X" }
        return ElementInfo(0, formatted, formatted, 1.35f, 1.90f, 0.45f, 4, 12.011, Triple(0.55f, 0.58f, 0.65f), 0, 0)
    }

    fun atomicMass(symbolOrNum: String): Double = lookup(symbolOrNum).atomicMass

    fun hillFormula(symbols: List<String>): String {
        if (symbols.isEmpty()) return "空结构"
        val counts = mutableMapOf<String, Int>()
        for (s in symbols) {
            val sym = lookup(s).symbol
            counts[sym] = (counts[sym] ?: 0) + 1
        }
        val ordered = buildList {
            if ("C" in counts) {
                add("C")
                if ("H" in counts) add("H")
            }
            addAll(counts.keys.filter { it != "C" && it != "H" }.sorted())
        }
        return ordered.joinToString("") { sym ->
            val n = counts[sym] ?: 0
            if (n == 1) sym else "$sym$n"
        }
    }
}
