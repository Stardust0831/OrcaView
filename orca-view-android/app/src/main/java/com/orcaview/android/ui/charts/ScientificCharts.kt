package com.orcaview.android.ui.charts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orcaview.android.core.CpScfIteration
import com.orcaview.android.core.ElectronicTransition
import com.orcaview.android.core.FreqPeak
import com.orcaview.android.core.IrcPoint
import com.orcaview.android.core.MdStepPoint
import com.orcaview.android.core.ModuleMemoryUsage
import com.orcaview.android.core.NebImagePoint
import com.orcaview.android.core.NumFreqProgress
import com.orcaview.android.core.OptCyclePoint
import com.orcaview.android.core.OrbitalEnergy
import com.orcaview.android.core.ScanPoint
import com.orcaview.android.core.ScfIteration
import com.orcaview.android.core.SpinContamination
import androidx.compose.material3.LinearProgressIndicator
import com.orcaview.android.ui.theme.OrcaColors
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt

private const val EH_TO_KCAL = 627.509474

@Composable
fun ScientificCard(
    title: String,
    valueText: String,
    subtitle: String = "",
    badgeText: String = "",
    badgeOk: Boolean? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = OrcaColors.CardSurface,
        border = BorderStroke(1.dp, OrcaColors.Border),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = OrcaColors.TextSecondary,
                    modifier = Modifier.weight(1f),
                )
                if (badgeText.isNotEmpty()) {
                    val bg = when (badgeOk) {
                        true -> OrcaColors.EmeraldSoft
                        false -> OrcaColors.CrimsonSoft
                        null -> OrcaColors.CobaltSoft
                    }
                    val fg = when (badgeOk) {
                        true -> OrcaColors.Emerald
                        false -> OrcaColors.Crimson
                        null -> OrcaColors.Cobalt
                    }
                    Text(
                        text = badgeText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = fg,
                        modifier = Modifier
                            .background(bg, RoundedCornerShape(6.dp))
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = valueText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = OrcaColors.TextPrimary,
                )
                if (subtitle.isNotEmpty()) {
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = subtitle,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = OrcaColors.TextMuted,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
fun EnergyCurveCard(
    energies: List<Double>,
    useRelativeKcal: Boolean = false,
    selectedIndex: Int? = null,
    onSelectIndex: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val latest = energies.lastOrNull()
    val plotValues = if (useRelativeKcal && energies.isNotEmpty()) {
        val ref = energies.min()
        energies.map { (it - ref) * EH_TO_KCAL }
    } else energies

    val displayVal = when {
        latest == null -> "等待首个能量点…"
        useRelativeKcal -> String.format("%.2f kcal/mol", (latest - energies.min()) * EH_TO_KCAL)
        else -> String.format("%.6f Eh", latest)
    }
    val sub = if (energies.size >= 2) {
        String.format("ΔE %+.2f kcal/mol · %d 步", (energies.last() - energies.first()) * EH_TO_KCAL, energies.size)
    } else "${energies.size} 步"

    ScientificCard(
        title = if (useRelativeKcal) "相对能量曲线（kcal/mol · 点击定位）" else "几何优化总能量曲线（Eh · 点击定位）",
        valueText = displayVal,
        subtitle = sub,
        modifier = modifier,
    ) {
        if (plotValues.isEmpty()) {
            EmptyChartPlaceholder("尚未写入 FINAL SINGLE POINT ENERGY")
        } else {
            LinePlotCanvas(
                values = plotValues,
                lineColor = OrcaColors.Cobalt,
                selectedIndex = selectedIndex,
                onSelectIndex = onSelectIndex,
                modifier = Modifier.fillMaxWidth().height(144.dp),
            )
        }
    }
}

@Composable
fun OptConvergenceSummaryCards(
    cycles: List<OptCyclePoint>,
    modifier: Modifier = Modifier,
) {
    val last = cycles.lastOrNull()
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            MetricMiniCard("RMS 梯度", cycles.mapNotNull { it.rmsGrad?.let(::abs) }, last?.rmsGrad, last?.rmsGradTol, last?.rmsGradOk, Modifier.weight(1f))
            MetricMiniCard("MAX 梯度", cycles.mapNotNull { it.maxGrad?.let(::abs) }, last?.maxGrad, last?.maxGradTol, last?.maxGradOk, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            MetricMiniCard("RMS 步长", cycles.mapNotNull { it.rmsStep?.let(::abs) }, last?.rmsStep, last?.rmsStepTol, last?.rmsStepOk, Modifier.weight(1f))
            MetricMiniCard("MAX 步长", cycles.mapNotNull { it.maxStep?.let(::abs) }, last?.maxStep, last?.maxStepTol, last?.maxStepOk, Modifier.weight(1f))
        }
    }
}

@Composable
private fun MetricMiniCard(
    title: String,
    values: List<Double>,
    latest: Double?,
    tol: Double?,
    ok: Boolean?,
    modifier: Modifier = Modifier,
) {
    ScientificCard(
        title = title,
        valueText = latest?.let { formatSci(it) } ?: "—",
        subtitle = tol?.let { "限 ${formatSci(it)}" } ?: "",
        badgeText = when (ok) { true -> "达标"; false -> "未达标"; null -> "" },
        badgeOk = ok,
        modifier = modifier,
    ) {
        if (values.isEmpty()) {
            EmptyChartPlaceholder("等待收敛表…", heightDp = 60)
        } else {
            LinePlotCanvas(
                values = values.map { log10(max(abs(it), 1e-12)) },
                lineColor = if (ok == true) OrcaColors.Emerald else OrcaColors.SlatePlot,
                threshold = tol?.let { log10(max(it, 1e-12)) },
                modifier = Modifier.fillMaxWidth().height(64.dp),
            )
        }
    }
}

@Composable
fun ScfConvergenceCard(
    iterations: List<ScfIteration>,
    blockCount: Int,
    modifier: Modifier = Modifier,
) {
    val last = iterations.lastOrNull()
    val logDe = iterations.mapNotNull { it.deltaE?.let { d -> log10(max(abs(d), 1e-14)) } }
    ScientificCard(
        title = "当前轮次 SCF 收敛（log₁₀ |ΔE|）",
        valueText = last?.let { String.format("%.6f Eh", it.energyEh) } ?: "—",
        subtitle = if (blockCount > 0) "第 $blockCount 轮 · ${iterations.size} 步" else "等待 SCF 迭代…",
        modifier = modifier,
    ) {
        if (logDe.isEmpty()) {
            EmptyChartPlaceholder("等待 SCF 迭代表写入…", heightDp = 108)
        } else {
            LinePlotCanvas(
                values = logDe,
                lineColor = OrcaColors.Cobalt,
                threshold = -6.0,
                modifier = Modifier.fillMaxWidth().height(114.dp),
            )
        }
    }
}

/**
 * 洛伦兹 / 高斯展宽 + 棒状谱一体化交互绘图卡片（支持频率缩放与点击选峰联动）。
 */
@Composable
fun BroadenedSpectrumCard(
    title: String,
    peaks: List<Pair<Double, Double>>, // (xPos, intensity; ECD/VCD 可为负)
    unitLabel: String,
    fwhm: Double,
    reverseX: Boolean = false,
    signed: Boolean = false,
    gaussian: Boolean = false,
    xScale: Double = 1.0,
    selectedPeakIndex: Int? = null,
    onSelectPeak: ((Int) -> Unit)? = null,
    badgeText: String = "",
    badgeOk: Boolean? = null,
    modifier: Modifier = Modifier,
) {
    val scaledPeaks = peaks.map { (it.first * xScale) to it.second }
    val shapeName = if (gaussian) "Gaussian" else "Lorentzian"
    val selText = selectedPeakIndex?.let { idx ->
        scaledPeaks.getOrNull(idx)?.let { String.format(" · 选中 %.1f %s (%.2f)", it.first, unitLabel, it.second) }
    }.orEmpty()

    ScientificCard(
        title = "$title（$unitLabel）",
        valueText = if (scaledPeaks.isEmpty()) "暂无谱峰数据" else "${scaledPeaks.size} 条谱峰$selText",
        subtitle = "$shapeName · FWHM ${String.format("%.1f", fwhm)} $unitLabel",
        badgeText = badgeText,
        badgeOk = badgeOk,
        modifier = modifier,
    ) {
        if (scaledPeaks.isEmpty()) {
            EmptyChartPlaceholder("当前文件未包含该光谱数据", heightDp = 112)
        } else {
            val minX = (scaledPeaks.minOf { it.first } - fwhm * 3.0).coerceAtLeast(if (signed) -500.0 else 0.0)
            val maxX = scaledPeaks.maxOf { it.first } + fwhm * 3.0
            val spanX = (maxX - minX).coerceAtLeast(10.0)
            val nSamples = 180
            val gamma = (fwhm * 0.5).coerceAtLeast(1e-3)
            val g2 = gamma * gamma
            val gaussK = 4.0 * 0.69314718056 / (fwhm * fwhm).coerceAtLeast(1e-6)
            val curve = FloatArray(nSamples)
            var maxAbsY = 1e-6
            for (i in 0 until nSamples) {
                val x = minX + spanX * i / (nSamples - 1)
                var sum = 0.0
                for ((px, py) in scaledPeaks) {
                    val d = x - px
                    sum += if (gaussian) py * exp(-gaussK * d * d) else py * (g2 / (d * d + g2))
                }
                curve[i] = sum.toFloat()
                if (abs(sum) > maxAbsY) maxAbsY = abs(sum)
            }
            val peakMax = scaledPeaks.maxOf { abs(it.second) }.coerceAtLeast(1e-6)

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(142.dp)
                    .background(OrcaColors.SubtleSurface, RoundedCornerShape(8.dp))
                    .pointerInput(scaledPeaks, onSelectPeak, reverseX, minX, spanX) {
                        if (onSelectPeak != null && scaledPeaks.isNotEmpty()) {
                            detectTapGestures { offset ->
                                val frac = (offset.x / max(size.width.toFloat(), 1f)).coerceIn(0f, 1f)
                                val tappedX = if (reverseX) minX + spanX * (1.0 - frac) else minX + spanX * frac
                                val nearest = scaledPeaks.indices.minByOrNull { abs(scaledPeaks[it].first - tappedX) }
                                if (nearest != null) onSelectPeak(nearest)
                            }
                        }
                    }
                    .padding(horizontal = 8.dp, vertical = 10.dp),
            ) {
                val w = size.width
                val h = size.height
                val baseY = if (signed) h * 0.5f else h
                val ampScale = if (signed) h * 0.44f else h * 0.88f

                fun mapX(xVal: Double): Float {
                    val frac = ((xVal - minX) / spanX).toFloat().coerceIn(0f, 1f)
                    return if (reverseX) w * (1f - frac) else w * frac
                }

                // 基线
                drawLine(OrcaColors.BorderStrong, Offset(0f, baseY), Offset(w, baseY), strokeWidth = 1.5f)

                // 离散棒谱
                for ((idx, pair) in scaledPeaks.withIndex()) {
                    val (px, py) = pair
                    val x = mapX(px)
                    val y = baseY - (py / peakMax).toFloat() * ampScale
                    val isSel = selectedPeakIndex == idx
                    val col = when {
                        isSel -> OrcaColors.Crimson
                        px < -1.0 || py < 0.0 -> OrcaColors.Crimson.copy(alpha = 0.55f)
                        else -> OrcaColors.Cobalt.copy(alpha = 0.45f)
                    }
                    drawLine(col, Offset(x, baseY), Offset(x, y), strokeWidth = if (isSel) 5f else 3f, cap = StrokeCap.Round)
                }

                // 连续展宽曲线
                val path = Path()
                for (i in 0 until nSamples) {
                    val x = mapX(minX + spanX * i / (nSamples - 1))
                    val y = baseY - (curve[i] / maxAbsY.toFloat()) * ampScale
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, color = OrcaColors.Cobalt, style = Stroke(width = 3.2f, cap = StrokeCap.Round))
            }
        }
    }
}

@Composable
fun IrSpectrumCard(
    frequencies: List<FreqPeak>,
    imaginaryCount: Int,
    fwhm: Double = 25.0,
    gaussian: Boolean = false,
    xScale: Double = 1.0,
    selectedPeakIndex: Int? = null,
    onSelectPeak: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val peaks = frequencies.map { it.wavenumberCm1 to (it.irIntensity ?: 5.0) }
    BroadenedSpectrumCard(
        title = "红外吸收光谱 IR",
        peaks = peaks,
        unitLabel = "cm⁻¹",
        fwhm = fwhm,
        reverseX = true,
        gaussian = gaussian,
        xScale = xScale,
        selectedPeakIndex = selectedPeakIndex,
        onSelectPeak = onSelectPeak,
        badgeText = if (frequencies.isEmpty()) "" else if (imaginaryCount > 0) "含 $imaginaryCount 个虚频" else "无虚频",
        badgeOk = if (frequencies.isEmpty()) null else imaginaryCount == 0,
        modifier = modifier,
    )
}

@Composable
fun UvVisSpectrumCard(
    transitions: List<ElectronicTransition>,
    useEv: Boolean = false,
    fwhm: Double? = null,
    gaussian: Boolean = false,
    selectedPeakIndex: Int? = null,
    onSelectPeak: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val peaks = transitions.map { (if (useEv) it.energyEv else it.wavelengthNm) to it.intensity }
    BroadenedSpectrumCard(
        title = "紫外-可见吸收光谱 UV-Vis",
        peaks = peaks,
        unitLabel = if (useEv) "eV" else "nm",
        fwhm = fwhm ?: if (useEv) 0.45 else 24.0,
        reverseX = false,
        gaussian = gaussian,
        selectedPeakIndex = selectedPeakIndex,
        onSelectPeak = onSelectPeak,
        modifier = modifier,
    )
}

@Composable
fun FrequencyProgressCard(
    cpScfIterations: List<CpScfIteration>,
    cpScfSolvedSec: Double?,
    numFreqProgress: NumFreqProgress?,
    modifier: Modifier = Modifier,
) {
    if (cpScfIterations.isEmpty() && cpScfSolvedSec == null && numFreqProgress == null) return
    val lastCp = cpScfIterations.lastOrNull()
    val badge = when {
        cpScfSolvedSec != null -> "CP-SCF 已求解"
        lastCp != null && lastCp.totalEq > 0 -> "${lastCp.doneEq}/${lastCp.totalEq} 方程"
        numFreqProgress != null && numFreqProgress.totalDisp > 0 -> "位移 ${numFreqProgress.currentDisp}/${numFreqProgress.totalDisp}"
        else -> "计算中"
    }
    val valueText = when {
        cpScfSolvedSec != null -> String.format("耗时 %.1f s", cpScfSolvedSec)
        lastCp != null -> "||err|| = ${formatSci(lastCp.maxErr)}"
        numFreqProgress != null -> "${(numFreqProgress.fraction * 100f).roundToInt()}%"
        else -> "进行中"
    }
    val sub = when {
        lastCp != null -> "第 ${lastCp.iter} 轮 · ${String.format("%.1f s/轮", lastCp.seconds)}"
        numFreqProgress != null -> "NumFreq 数值位移进度"
        else -> ""
    }
    ScientificCard(
        title = "频率计算实时进度（CP-SCF / NumFreq）",
        valueText = valueText,
        subtitle = sub,
        badgeText = badge,
        badgeOk = if (cpScfSolvedSec != null) true else null,
        modifier = modifier,
    ) {
        if (numFreqProgress != null && numFreqProgress.totalDisp > 0) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "数值位移：${numFreqProgress.currentDisp} / ${numFreqProgress.totalDisp}（${(numFreqProgress.fraction * 100f).roundToInt()}%）",
                    fontSize = 11.5.sp,
                    color = OrcaColors.TextSecondary,
                )
                LinearProgressIndicator(
                    progress = { numFreqProgress.fraction },
                    modifier = Modifier.fillMaxWidth().height(8.dp),
                    color = OrcaColors.Cobalt,
                    trackColor = OrcaColors.Border,
                )
            }
            if (cpScfIterations.isNotEmpty()) Spacer(Modifier.height(8.dp))
        }
        if (cpScfIterations.isNotEmpty()) {
            val eqFrac = lastCp?.let { if (it.totalEq > 0) (it.doneEq.toFloat() / it.totalEq).coerceIn(0f, 1f) else 0f } ?: 0f
            if (lastCp != null && lastCp.totalEq > 0) {
                LinearProgressIndicator(
                    progress = { if (cpScfSolvedSec != null) 1f else eqFrac },
                    modifier = Modifier.fillMaxWidth().height(6.dp),
                    color = if (cpScfSolvedSec != null) OrcaColors.Emerald else OrcaColors.Cobalt,
                    trackColor = OrcaColors.Border,
                )
                Spacer(Modifier.height(6.dp))
            }
            LinePlotCanvas(
                values = cpScfIterations.map { log10(max(abs(it.maxErr), 1e-14)) },
                lineColor = if (cpScfSolvedSec != null) OrcaColors.Emerald else OrcaColors.Cobalt,
                threshold = -6.0,
                modifier = Modifier.fillMaxWidth().height(92.dp),
            )
        }
    }
}

@Composable
fun SpinContaminationCard(
    spin: SpinContamination,
    modifier: Modifier = Modifier,
) {
    val dev = spin.deviation ?: spin.ideal?.let { spin.expected - it }
    val clean = dev == null || abs(dev) < 0.05
    ScientificCard(
        title = "自旋污染诊断 <S²>",
        valueText = String.format("<S²> = %.4f", spin.expected),
        subtitle = spin.ideal?.let { String.format("理想值 %.4f", it) } ?: "",
        badgeText = dev?.let { String.format("偏差 %+.4f", it) } ?: "",
        badgeOk = clean,
        modifier = modifier,
    ) {
        Text(
            text = if (clean) "自旋态纯净，未见明显自旋污染。" else "检测到较明显自旋污染（|Δ<S²>| ≥ 0.05），建议核查开壳层参考态或改用限制开壳层/多参考方法。",
            fontSize = 11.5.sp,
            color = if (clean) OrcaColors.TextSecondary else OrcaColors.Crimson,
        )
    }
}

@Composable
fun ReactionPathCard(
    title: String,
    points: List<Pair<String, Double>>, // (label, energyEh)
    tsIndex: Int? = null,
    modifier: Modifier = Modifier,
) {
    if (points.isEmpty()) return
    val minE = points.minOf { it.second }
    val relKcal = points.map { (it.second - minE) * EH_TO_KCAL }
    val barrier = relKcal.maxOrNull() ?: 0.0
    ScientificCard(
        title = title,
        valueText = String.format("能垒 %.2f kcal/mol", barrier),
        subtitle = "${points.size} 个路径点" + (tsIndex?.let { " · TS #${it + 1}" } ?: ""),
        modifier = modifier,
    ) {
        LinePlotCanvas(
            values = relKcal,
            lineColor = OrcaColors.Cobalt,
            selectedIndex = tsIndex,
            modifier = Modifier.fillMaxWidth().height(132.dp),
        )
    }
}

@Composable
fun MdCurveCards(
    steps: List<MdStepPoint>,
    modifier: Modifier = Modifier,
) {
    if (steps.isEmpty()) return
    val avgT = steps.map { it.temperatureK }.average()
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ScientificCard(
            title = "AIMD 温度演化曲线（K）",
            valueText = String.format("均温 %.1f K", avgT),
            subtitle = "0 ~ ${String.format("%.1f", steps.last().timeFs)} fs · ${steps.size} 步",
        ) {
            LinePlotCanvas(
                values = steps.map { it.temperatureK },
                lineColor = OrcaColors.Amber,
                modifier = Modifier.fillMaxWidth().height(110.dp),
            )
        }
        ScientificCard(
            title = "AIMD 总能量 / 势能漂移（kcal/mol）",
            valueText = String.format("%.6f Eh", steps.last().eTotEh),
            subtitle = String.format("末步漂移 %+.2f kcal/mol", (steps.last().eTotEh - steps.first().eTotEh) * EH_TO_KCAL),
        ) {
            val ref = steps.first().eTotEh
            LinePlotCanvas(
                values = steps.map { (it.eTotEh - ref) * EH_TO_KCAL },
                lineColor = OrcaColors.Emerald,
                modifier = Modifier.fillMaxWidth().height(106.dp),
            )
        }
    }
}

/**
 * α / β 双自旋轨道能级阶梯图（支持 SOMO / SOMO? / HOMO / LUMO 识别）。
 */
@Composable
fun OrbitalLevelLadderCard(
    orbitals: List<OrbitalEnergy>,
    modifier: Modifier = Modifier,
) {
    val alpha = orbitals.filter { it.spin.equals("Alpha", true) }
    val beta = orbitals.filter { it.spin.equals("Beta", true) }
    val isOpenShell = beta.isNotEmpty()
    val aHomo = alpha.lastOrNull { it.occupation > 0.5 }
    val aLumo = alpha.firstOrNull { it.occupation <= 0.5 }
    val bHomo = beta.lastOrNull { it.occupation > 0.5 }
    val bLumo = beta.firstOrNull { it.occupation <= 0.5 }

    val nAlphaOcc = alpha.count { it.occupation > 0.5 }
    val nBetaOcc = beta.count { it.occupation > 0.5 }
    val somoCount = if (isOpenShell) (nAlphaOcc - nBetaOcc).coerceAtLeast(0) else alpha.count { it.occupation in 0.5..1.5 }
    val summary = when {
        isOpenShell -> "开壳层 (α $nAlphaOcc / β $nBetaOcc · ${if (somoCount > 0) "$somoCount 个 SOMO" else "破缺单线态 SOMO?"})"
        aHomo != null && aLumo != null -> String.format("HOMO-LUMO 能隙 %.2f eV", aLumo.energyEv - aHomo.energyEv)
        else -> "${orbitals.size} 条轨道"
    }

    val centerIdx = aHomo?.index ?: (alpha.size / 2)
    val aWin = alpha.filter { it.index in (centerIdx - 5)..(centerIdx + 5) }.ifEmpty { alpha.takeLast(10) }
    val bWin = if (isOpenShell) beta.filter { it.index in (centerIdx - 5)..(centerIdx + 5) }.ifEmpty { beta.takeLast(10) } else emptyList()
    val allShown = aWin + bWin
    if (allShown.isEmpty()) return

    val minEv = allShown.minOf { it.energyEv } - 1.0
    val maxEv = allShown.maxOf { it.energyEv } + 1.0
    val span = (maxEv - minEv).coerceAtLeast(1.0)

    ScientificCard(
        title = if (isOpenShell) "α / β 分子轨道能级图（eV）" else "前沿分子轨道能级图（eV）",
        valueText = summary,
        subtitle = aHomo?.let { "HOMO ${String.format("%.2f eV", it.energyEv)}" } ?: "",
        modifier = modifier,
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(148.dp)
                .background(OrcaColors.SubtleSurface, RoundedCornerShape(8.dp))
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            val w = size.width; val h = size.height
            fun mapY(ev: Double): Float = h - ((ev - minEv) / span).toFloat().coerceIn(0f, 1f) * h
            // 零能级虚线（0 eV）
            if (0.0 in minEv..maxEv) {
                val zy = mapY(0.0)
                drawLine(OrcaColors.BorderStrong, Offset(0f, zy), Offset(w, zy), strokeWidth = 1.5f)
            }
            val colLeftStart = if (isOpenShell) w * 0.08f else w * 0.22f
            val colLeftEnd = if (isOpenShell) w * 0.44f else w * 0.78f
            for (o in aWin) {
                val y = mapY(o.energyEv)
                val isSomo = isOpenShell && o.occupation > 0.5 && o.index >= nBetaOcc
                val col = when {
                    isSomo -> OrcaColors.Amber
                    o.occupation > 0.5 -> OrcaColors.Cobalt
                    else -> OrcaColors.SlatePlot.copy(alpha = 0.55f)
                }
                drawLine(col, Offset(colLeftStart, y), Offset(colLeftEnd, y), strokeWidth = if (o == aHomo || o == aLumo || isSomo) 5f else 3f, cap = StrokeCap.Round)
            }
            if (isOpenShell) {
                val colRightStart = w * 0.56f
                val colRightEnd = w * 0.92f
                for (o in bWin) {
                    val y = mapY(o.energyEv)
                    val col = if (o.occupation > 0.5) OrcaColors.Crimson else OrcaColors.SlatePlot.copy(alpha = 0.55f)
                    drawLine(col, Offset(colRightStart, y), Offset(colRightEnd, y), strokeWidth = if (o == bHomo || o == bLumo) 5f else 3f, cap = StrokeCap.Round)
                }
            }
        }
    }
}

@Composable
fun ModuleMemoryCard(
    usages: List<ModuleMemoryUsage>,
    maxcoreMb: Double?,
    modifier: Modifier = Modifier,
) {
    val peak = usages.maxOfOrNull { it.memoryMb }
    ScientificCard(
        title = "ORCA 输出记录的各模块峰值内存",
        valueText = peak?.let { formatMemory(it) } ?: "暂无记录",
        subtitle = maxcoreMb?.let { "预算 ${it.roundToInt()} MB/核" } ?: "",
        modifier = modifier,
    ) {
        if (usages.isEmpty()) {
            EmptyChartPlaceholder("待 ORCA 模块完成并写出峰值内存后显示", heightDp = 82)
        } else {
            val maxVal = usages.maxOf { it.memoryMb }.coerceAtLeast(1.0)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (item in usages.takeLast(10)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(item.module, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = OrcaColors.TextSecondary, modifier = Modifier.padding(end = 8.dp))
                        Box(modifier = Modifier.weight(1f).height(10.dp).background(OrcaColors.CanvasBg, RoundedCornerShape(5.dp))) {
                            Box(modifier = Modifier.fillMaxWidth((item.memoryMb / maxVal).toFloat().coerceIn(0.05f, 1f)).height(10.dp).background(OrcaColors.Cobalt, RoundedCornerShape(5.dp)))
                        }
                        Text(formatMemory(item.memoryMb), fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = OrcaColors.TextPrimary, modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun LinePlotCanvas(
    values: List<Double>,
    lineColor: Color,
    threshold: Double? = null,
    selectedIndex: Int? = null,
    onSelectIndex: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .background(OrcaColors.SubtleSurface, RoundedCornerShape(8.dp))
            .pointerInput(values, onSelectIndex) {
                if (onSelectIndex != null && values.isNotEmpty()) {
                    detectTapGestures { offset ->
                        val frac = (offset.x / max(size.width.toFloat(), 1f)).coerceIn(0f, 1f)
                        val idx = (frac * (values.size - 1)).roundToInt().coerceIn(0, values.lastIndex)
                        onSelectIndex(idx)
                    }
                }
            }
            .padding(horizontal = 10.dp, vertical = 10.dp),
    ) {
        val w = size.width; val h = size.height
        val allVals = if (threshold != null) values + threshold else values
        val minV = allVals.min(); val maxV = allVals.max()
        val span = (maxV - minV).let { if (it < 1e-12) 1.0 else it }

        for (k in 0..2) {
            val y = h * (k / 2f)
            drawLine(OrcaColors.Border, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
        }
        if (threshold != null) {
            val ty = h - ((threshold - minV) / span).toFloat().coerceIn(0f, 1f) * h
            drawLine(OrcaColors.Emerald.copy(alpha = 0.7f), Offset(0f, ty), Offset(w, ty), strokeWidth = 2f)
        }
        val pts = values.mapIndexed { i, v ->
            val x = if (values.size == 1) w * 0.5f else w * (i.toFloat() / (values.size - 1))
            val y = h - ((v - minV) / span).toFloat().coerceIn(0f, 1f) * h
            Offset(x, y)
        }
        if (pts.size >= 2) {
            val path = Path().apply {
                moveTo(pts[0].x, pts[0].y)
                for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
            }
            drawPath(path, color = lineColor, style = Stroke(width = 4f, cap = StrokeCap.Round))
        }
        for ((i, p) in pts.withIndex()) {
            val isSel = selectedIndex == i
            drawCircle(if (isSel) OrcaColors.Crimson else lineColor, radius = if (isSel) 7f else 4.5f, center = p)
            if (isSel) {
                drawLine(OrcaColors.Crimson.copy(alpha = 0.35f), Offset(p.x, 0f), Offset(p.x, h), strokeWidth = 2f)
            }
        }
    }
}

@Composable
private fun EmptyChartPlaceholder(message: String, heightDp: Int = 92) {
    Box(
        modifier = Modifier.fillMaxWidth().height(heightDp.dp).background(OrcaColors.SubtleSurface, RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = message, fontSize = 12.sp, color = OrcaColors.TextMuted)
    }
}

private fun formatSci(v: Double): String =
    if (abs(v) < 1e-3 || abs(v) >= 1e3) String.format("%.2e", v) else String.format("%.5f", v)

private fun formatMemory(mb: Double): String =
    if (mb >= 1024.0) String.format("%.2f GB", mb / 1024.0) else String.format("%.1f MB", mb)
