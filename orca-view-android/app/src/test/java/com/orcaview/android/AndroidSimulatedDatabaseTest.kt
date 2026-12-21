package com.orcaview.android

import com.orcaview.android.core.AppLanguage
import com.orcaview.android.core.Atom
import com.orcaview.android.core.BasisValidator
import com.orcaview.android.core.BondPerceiver
import com.orcaview.android.core.ChainedJobStep
import com.orcaview.android.core.DocumentExporter
import com.orcaview.android.core.Elements
import com.orcaview.android.core.ForceFieldCleanup
import com.orcaview.android.core.GeometryMeasure
import com.orcaview.android.core.IsosurfaceEngine
import com.orcaview.android.core.LanguageStore
import com.orcaview.android.core.MoldenOrbital
import com.orcaview.android.core.MoldenWavefunction
import com.orcaview.android.core.MoleculeComparator
import com.orcaview.android.core.OrcaInputGenerator
import com.orcaview.android.core.OrcaJobSpec
import com.orcaview.android.core.OrcaOutputMonitor
import com.orcaview.android.core.OrbitalEnergy
import com.orcaview.android.core.SampleMolecules
import com.orcaview.android.core.SpinMatching
import com.orcaview.android.core.StreamingParsers
import com.orcaview.android.core.SymmetryAnalyzer
import com.orcaview.android.editor.TouchMoleculeEditor
import com.orcaview.android.ssh.ClusterJobParser
import com.orcaview.android.ssh.ClusterProfileStore
import com.orcaview.android.ssh.HostKeyPrompt
import com.orcaview.android.ssh.JobFilterMode
import com.orcaview.android.ssh.JobState
import com.orcaview.android.ssh.KnownHostsStore
import com.orcaview.android.ssh.SchedulerKind
import com.orcaview.android.ssh.SshProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * 模拟安卓运行环境（Robolectric Android SDK 34）全量数据集回归测试：
 * 1. 拉起真实 MainActivity 验证安卓生命周期无崩溃；
 * 2. 遍历仓库 tests/data 下所有真实 ORCA 3/4/5/6 .out / .hess / .molden / .cube / .xyz 文件；
 * 3. 50 MiB 超大 .out 流式解析防 OOM 压测 + Windows UTF-16-LE 编码兼容性测试；
 * 4. 校验 Molden/Cube 三维等值面网格、双/三/芳香键级与触屏官能团+力场优化。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidSimulatedDatabaseTest {

    @Test
    fun simulatedAndroidActivityStartsCleanly() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()
        assertNotNull("MainActivity 应在模拟安卓环境中成功启动", activity)
        controller.pause().stop().destroy()
    }

    @Test
    fun allRepositoryDatabaseFilesParseCleanlyWithoutError() {
        val dataRootPath = System.getProperty("ov.testdata.dir").orEmpty()
        val dataRoot = if (dataRootPath.isNotBlank()) File(dataRootPath) else File("../tests/data")
        assertTrue("未找到测试数据目录: ${dataRoot.absolutePath}", dataRoot.isDirectory)

        val exts = setOf("out", "hess", "molden", "cube", "xyz", "inp", "mol", "sdf", "pdb")
        val files = dataRoot.walkTopDown()
            .filter { it.isFile && it.extension.lowercase() in exts && !it.path.contains("external") }
            .sortedBy { it.length() }
            .toList()
        assertTrue("tests/data 应至少包含 15 个真实算例文件，实际仅 ${files.size}", files.size >= 15)

        println("=== 模拟安卓环境全量数据库文件测试（共 ${files.size} 个文件）===")
        var testedCount = 0
        for (file in files) {
            val t0 = System.nanoTime()
            val doc = StreamingParsers.parseStream(
                filename = file.name,
                fileSizeBytes = file.length(),
                openStream = { file.inputStream() },
            )
            val ms = (System.nanoTime() - t0) / 1_000_000.0
            testedCount++
            println(
                String.format(
                    "  [OK] %-34s | %7.1f KiB | %6.1f ms | frames=%2d | vib=%2d | uv=%2d | orb=%3d | q=%2d | thermo=%s",
                    file.name,
                    file.length() / 1024.0,
                    ms,
                    doc.frames.size,
                    doc.vibrationalModes.size,
                    doc.uvVisPeaks.size,
                    doc.orbitals.size,
                    doc.mullikenCharges.size,
                    if (doc.thermochemistry != null) "Y" else "-",
                )
            )
            // 外置坐标文件（* xyzfile）无内联坐标，此时只需成功解析 route 关键词即可
            val isExternalXyzInp = file.extension.equals("inp", true) && file.readText().contains("xyzfile", ignoreCase = true)
            if (isExternalXyzInp) {
                assertTrue("外置坐标输入 ${file.name} 应解析出关键词 route", doc.route.isNotBlank())
            } else {
                assertTrue("文件 ${file.name} 应解析出至少 1 帧坐标或 Cube/监控快照", doc.frames.isNotEmpty() || doc.optSnapshot != null || doc.cubeGrid != null)
            }

            // 针对特定代表性文件做深度物理量断言
            when (file.name) {
                "h2o_opt_freq_b3lyp.out" -> {
                    assertTrue("应解析多步优化轨迹", doc.frames.size >= 3)
                    assertTrue("应识别优化收敛", doc.converged)
                    assertTrue("应解析振动频率与简正模式位移", doc.vibrationalModes.any { it.displacements.isNotEmpty() })
                    assertTrue("应解析 Mulliken 电荷", doc.mullikenCharges.size == 3)
                    assertNotNull("应解析偶极矩", doc.dipoleDebye)
                    assertNotNull("应解析热化学", doc.thermochemistry?.gibbsFreeEnergyEh)
                    assertTrue("应还原输入回显", doc.inputEcho.contains("!"))
                }
                "water_raman.hess" -> {
                    assertEquals(3, doc.frames.first().atoms.size)
                    assertTrue("应解析 .hess 振动位移", doc.vibrationalModes.any { it.displacements.isNotEmpty() })
                }
                "water_tddft.out" -> {
                    assertTrue("应解析 TD-DFT 紫外吸收峰", doc.uvVisPeaks.isNotEmpty())
                }
                "two_imag_freq.out" -> {
                    assertTrue("应识别虚频", doc.vibrationalModes.count { it.isImaginary } >= 1)
                }
                "water.molden" -> {
                    val wf = doc.moldenWavefunction
                    assertNotNull("应解析 Molden 波函数", wf)
                    val mesh = IsosurfaceEngine.buildFromMolden(wf!!, orbitalIndex = 3, isovalue = 0.05f, gridDim = 24)
                    assertTrue("应生成正相位轨道三角网", mesh.positiveVertices.isNotEmpty())
                    assertTrue("应生成负相位轨道三角网", mesh.negativeVertices.isNotEmpty())
                }
                "water_esp.cube" -> {
                    val cube = doc.cubeGrid
                    assertNotNull("应解析 Cube 三维格点", cube)
                    val mesh = IsosurfaceEngine.buildFromCube(cube!!, isovalue = 0.03f)
                    assertTrue("应生成 Cube 等值面三角网", mesh.positiveVertices.isNotEmpty() || mesh.negativeVertices.isNotEmpty())
                }
                "water_md.out" -> {
                    assertEquals("water_md.out 应解析 6 条 AIMD 轨迹步 (0..5)", 6, doc.mdSteps.size)
                    assertTrue("AIMD 温度应合理", doc.mdSteps[0].temperatureK in 200.0..400.0)
                }
                "so2_phosp.out" -> {
                    assertNotNull("so2_phosp.out 应解析 ESD 磷光摘要", doc.esdSummary)
                    assertTrue("ESD 类型应为 phosphorescence", doc.esdSummary!!.calculationType.contains("phosphorescence", true))
                    assertEquals(20279.61, doc.esdSummary!!.zeroZeroCm1 ?: 0.0, 0.5)
                    assertTrue("ESD 速率常数应 > 0", (doc.esdSummary!!.rateConstantS1 ?: 0.0) > 1.0)
                }
            }
        }
        println("=== 全量数据库 $testedCount / ${files.size} 文件全部通过！ ===")
    }

    @Test
    fun streamsFiftyMegabyteOrcaOutputAndUtf16WithoutOom() {
        // 1. 生成 50 MiB 超大 ORCA .out 压测流式解析（证明手机端不 OOM）
        val bigFile = File.createTempFile("ov_big_50mb_", ".out")
        try {
            val fillerLine = "  12  -114.3849201400  -0.00001234  0.000123  0.000045  0.000011  0.000003\n".toByteArray()
            val header = SampleMolecules.sampleFormaldehydeOrcaOut.substringBefore("****ORCA TERMINATED NORMALLY****").toByteArray()
            val tail = "\n****ORCA TERMINATED NORMALLY****\nTOTAL RUN TIME: 0 days 0 hours 12 minutes 30 seconds 0 msec\n".toByteArray()
            BufferedOutputStream(FileOutputStream(bigFile), 128 * 1024).use { bos ->
                bos.write(header)
                var written = header.size.toLong()
                val target = 50L * 1024L * 1024L
                while (written < target) {
                    bos.write(fillerLine)
                    written += fillerLine.size
                }
                bos.write(tail)
            }
            val t0 = System.nanoTime()
            val doc = StreamingParsers.parseStream(bigFile.name, bigFile.length(), { bigFile.inputStream() })
            val ms = (System.nanoTime() - t0) / 1_000_000.0
            println("  [STRESS 50 MiB .out] size=${bigFile.length() / 1048576} MiB | parsed in ${String.format("%.1f", ms)} ms | frames=${doc.frames.size} | term=${doc.terminatedNormally}")
            assertTrue("50 MiB 文件应正确识别正常结束", doc.terminatedNormally)
            assertEquals(5, doc.frames.size)
            assertTrue("50 MiB 流式解析应在 8 秒内完成，实测 ${ms}ms", ms < 8000.0)
        } finally {
            bigFile.delete()
        }

        // 2. 验证 Windows PowerShell 重定向的 UTF-16-LE BOM .out 文件
        val utf16File = File.createTempFile("ov_utf16_", ".out")
        try {
            FileOutputStream(utf16File).use { fos ->
                fos.write(byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
                fos.write(SampleMolecules.sampleFormaldehydeOrcaOut.toByteArray(Charsets.UTF_16LE))
            }
            val doc = StreamingParsers.parseStream(utf16File.name, utf16File.length(), { utf16File.inputStream() })
            assertEquals("UTF-16-LE 应完整解析 5 帧优化结构", 5, doc.frames.size)
            assertTrue("UTF-16-LE 应识别正常结束", doc.terminatedNormally)
        } finally {
            utf16File.delete()
        }
    }

    @Test
    fun bondOrdersFunctionalGroupsAndForceFieldCleanupWork() {
        val benzeneBonds = BondPerceiver.perceive(SampleMolecules.benzeneAtoms)
        val aromaticCount = benzeneBonds.count { it.order == 4 }
        assertEquals("苯环 6 条 C-C 键应识别为芳香键", 6, aromaticCount)

        val editor = TouchMoleculeEditor(listOf(Atom("C", 0.0, 0.0, 0.0)))
        val withPh = editor.attachFunctionalGroup("-Ph")
        assertEquals(12, withPh.atoms.size)
        val cleaned = editor.cleanGeometry()
        assertEquals(12, cleaned.atoms.size)

        val stretched = listOf(Atom("C", 0.0, 0.0, 0.0), Atom("O", 0.0, 0.0, 1.65))
        val relaxed = ForceFieldCleanup.optimize(stretched, steps = 150)
        val dist = com.orcaview.android.core.GeometryMeasure.distance(relaxed[0], relaxed[1])
        assertTrue("力场优化应将拉长 C-O 键收敛至合理键长 (1.2..1.5 Å)，实际 $dist", dist in 1.2..1.55)
    }

    @Test
    fun batch1HpcHistoryTofuMultiSiteCpScfAndExporterWork() {
        // 1. 多站点 JSON 持久化
        val profiles = listOf(
            SshProfile(id = "s1", name = "校内超算", host = "hpc1.example.edu", username = "u1", scheduler = SchedulerKind.SLURM),
            SshProfile(id = "s2", name = "国家超算", host = "hpc2.example.org", username = "u2", scheduler = SchedulerKind.PBS, partition = "batch"),
        )
        val json = ClusterProfileStore.encodeProfilesJson(profiles, encryptSecrets = false)
        val decoded = ClusterProfileStore.decodeProfilesJson(json)
        assertEquals(2, decoded.size)
        assertEquals("校内超算", decoded[0].name)
        assertEquals(SchedulerKind.PBS, decoded[1].scheduler)

        // 2. Slurm squeue + sacct 历史合并与 6 档筛选
        val live = ClusterJobParser.parseQueueOutput(
            SchedulerKind.SLURM,
            "1001|RUNNING|ov_orca_opt|/work/a|sub.sh|None\n",
            historical = false,
        )
        val hist = ClusterJobParser.parseQueueOutput(
            SchedulerKind.SLURM,
            "1001|RUNNING|ov_orca_opt|/work/a|0:0\n1002|TIMEOUT|ov_orca_ts|/work/b|0:15\n1003|COMPLETED|orca_sp|/work/c|0:0\n",
            historical = true,
        )
        val merged = ClusterJobParser.mergeLiveAndHistory(live, hist)
        assertEquals(3, merged.jobs.size)
        assertEquals(1, merged.liveCount)
        assertEquals(2, merged.historyCount)
        assertEquals(1, ClusterJobParser.filterJobs(merged.jobs, true, JobFilterMode.ACTIVE).size)
        assertEquals(1, ClusterJobParser.filterJobs(merged.jobs, true, JobFilterMode.FAILED).size)
        assertEquals(2, ClusterJobParser.filterJobs(merged.jobs, true, JobFilterMode.HISTORY_ONLY).size)
        assertEquals(JobState.TIMEOUT, merged.jobs.first { it.id == "1002" }.state)

        // 3. TOFU known_hosts 存储校验
        val khFile = File.createTempFile("ov_kh_", ".txt")
        try {
            val prompt = HostKeyPrompt("hpc.example.edu", 22, "ssh-ed25519", "SHA256:abc123", "AAAA", false)
            KnownHostsStore.trustHostKey(khFile, prompt)
            assertEquals(1, KnownHostsStore.count(khFile))
            KnownHostsStore.clearAll(khFile)
            assertEquals(0, KnownHostsStore.count(khFile))
        } finally {
            khFile.delete()
        }

        // 4. CP-SCF 解析频率 + NumFreq 数值频率 + <S**2> 实时解析
        val mon = OrcaOutputMonitor()
        mon.feed(
            """
            Expectation value of <S**2>     :     0.758214
            Ideal value S*(S+1) for S=0.5   :     0.750000
            Deviation                       :     0.008214
            ITERATION   0: ||err||_max = 1.234e-02 (  2.1 sec  0/ 18 done)
            ITERATION   1: ||err||_max = 4.560e-04 (  1.8 sec 12/ 18 done)
            CP-SCF equations solved in 12.4 sec
            Calculating gradient on displaced geometry 14 (of 24)
            """.trimIndent() + "\n"
        )
        val snap = mon.snapshot()
        assertEquals(2, snap.cpScfIterations.size)
        assertEquals(12, snap.cpScfIterations.last().doneEq)
        assertEquals(12.4, snap.cpScfSolvedSec ?: 0.0, 0.01)
        assertEquals(14, snap.numFreqProgress?.currentDisp)
        assertEquals(24, snap.numFreqProgress?.totalDisp)
        assertEquals(0.758214, snap.spinContamination?.expected ?: 0.0, 1e-5)

        // 5. XYZ 与 CSV 导出器
        val sampleDoc = SampleMolecules.defaultDocument()
        val xyz = DocumentExporter.toXyz(sampleDoc.frames.last().atoms, "h2co")
        assertTrue(xyz.startsWith("4\nh2co\n"))
        val freqCsv = DocumentExporter.frequenciesToCsv(sampleDoc)
        assertTrue(freqCsv.contains("Wavenumber_cm-1"))
        assertTrue(freqCsv.lines().size >= 7)
    }

    @Test
    fun batch2PeriodicTableSymmetryVdwEspFullInputBuilderAndAdvancedParsingWork() {
        // 1. 完整 118 号元素周期表
        assertEquals(118, Elements.allElements.size)
        assertEquals("Og", Elements.lookup(118).symbol)
        assertEquals("Pt", Elements.lookup(78).symbol)
        assertEquals("钯", Elements.lookup("Pd").nameZh)

        // 2. 点群对称性识别与一键对称化
        val water = listOf(Atom("O", 0.0, 0.0, 0.0), Atom("H", 0.757, 0.586, 0.0), Atom("H", -0.757, 0.586, 0.0))
        assertEquals("C2v", SymmetryAnalyzer.analyze(water).pointGroup)

        val methane = listOf(
            Atom("C", 0.0, 0.0, 0.0),
            Atom("H", 0.629, 0.629, 0.629),
            Atom("H", -0.629, -0.629, 0.629),
            Atom("H", -0.629, 0.629, -0.629),
            Atom("H", 0.629, -0.629, -0.629),
        )
        assertEquals("Td", SymmetryAnalyzer.analyze(methane).pointGroup)
        assertEquals("D6h", SymmetryAnalyzer.analyze(SampleMolecules.benzeneAtoms).pointGroup)

        val h2 = listOf(Atom("H", 0.0, 0.0, -0.37), Atom("H", 0.0, 0.0, 0.37))
        assertEquals("D∞h", SymmetryAnalyzer.analyze(h2).pointGroup)

        val noisyWater = listOf(Atom("O", 0.0, 0.0, 0.01), Atom("H", 0.77, 0.58, -0.02), Atom("H", -0.75, 0.59, 0.02))
        val (_, symRes) = SymmetryAnalyzer.symmetrize(noisyWater, toleranceAng = 0.25)
        assertEquals("C2v", symRes.pointGroup)

        // 3. VdW / SAS + Coulomb ESP 彩色三维表面网格
        val espMesh = IsosurfaceEngine.buildVdwEspSurface(water, charges = listOf(-0.68, 0.34, 0.34), probeRadiusAng = 0.0, gridDim = 22)
        assertTrue("VdW+ESP 表面应生成三角网", espMesh.positiveVertices.isNotEmpty())
        assertNotNull("VdW+ESP 表面应包含逐顶点 RGB 静电势颜色", espMesh.positiveColors)
        assertEquals(espMesh.positiveVertices.size / 2, espMesh.positiveColors!!.size)

        // 4. 完整 1.1.2 输入生成器（28 关键词 + EField/QField/SmearTemp + 冻结约束 + $new_job）
        assertEquals(28, OrcaInputGenerator.quickExtraKeywords.size)
        val fullInp = OrcaInputGenerator.generate(
            atoms = water,
            spec = OrcaJobSpec(
                task = "Opt Freq",
                method = "B3LYP",
                basis = "def2-TZVP",
                dispersion = "D4",
                solvent = "Water",
                selectedKeywords = setOf("TightSCF", "RIJCOSX", "EField", "SmearTemp"),
                frozenAtoms = setOf(0),
                eField = Triple(0.0, 0.0, 0.01),
                smearTempK = 5000.0,
                chainedSteps = listOf(ChainedJobStep("Step 2", "wB97X-D3", "def2-TZVPP", "SP")),
            ),
        )
        assertTrue(fullInp.contains("CPCM(Water)"))
        assertTrue(fullInp.contains("EField 0.000000, 0.000000, 0.010000"))
        assertTrue(fullInp.contains("SmearTemp 5000.0"))
        assertTrue(fullInp.contains("{ C 0 C }"))
        assertTrue(fullInp.contains("\$new_job"))

        // 5. 触屏编辑器冻结约束、原子群与 14 种基团
        assertEquals(14, TouchMoleculeEditor.quickGroups.size)
        val editor = TouchMoleculeEditor(water)
        val frozenHeavy = editor.freezeHeavyAtoms()
        assertEquals(setOf(0), frozenHeavy.frozenAtoms)
        val withCf3 = editor.attachFunctionalGroup("-CF3")
        assertEquals(7, withCf3.atoms.size)

        // 6. Scan / IRC / VCD / 2D NMR J / EPR / $new_job 综合流式解析
        val syntheticAdvanced = """
            | 1> ! B3LYP def2-SVP Opt
            CARTESIAN COORDINATES (ANGSTROEM)
            ---------------------------------
              O  0.0  0.0  0.0
              H  0.75 0.58 0.0
              H -0.75 0.58 0.0
            FINAL SINGLE POINT ENERGY -76.351000
            The Calculated Surface using the 'Actual Energy'
              1.00   -76.3510
              1.20   -76.3400
              1.40   -76.3200

            IRC PATH SUMMARY
              1  -76.3500  0.0000
              2  -76.3100  0.0400 <= TS
              3  -76.3550 -0.0050

            VCD SPECTRUM CALCULATION
              6:  1600.50  -12.34
              7:  3750.20   24.56

            SUMMARY OF ISOTROPIC COUPLING CONSTANTS J (Hz)
                 0 O        1 H        2 H
               0 O    0.00     -78.50   -78.50
               1 H  -78.50       0.00    -7.20

            g(tot)  2.00231  2.00310  2.00450  2.00330
            ${'$'}new_job
            | 1> ! wB97X-D3 def2-TZVP SP
            CARTESIAN COORDINATES (ANGSTROEM)
            ---------------------------------
              O  0.0  0.0  0.0
              H  0.76 0.59 0.0
              H -0.76 0.59 0.0
            FINAL SINGLE POINT ENERGY -76.410000
            ****ORCA TERMINATED NORMALLY****
        """.trimIndent()
        val advDoc = StreamingParsers.parseString("advanced_test.out", syntheticAdvanced)
        assertEquals(2, advDoc.jobSegments.size)
        assertEquals(3, advDoc.scanPoints.size)
        assertEquals(3, advDoc.ircPoints.size)
        assertTrue(advDoc.ircPoints[1].isTs)
        assertEquals(2, advDoc.vcdPeaks.size)
        assertEquals(3, advDoc.nmrJCouplings.size)
        assertNotNull(advDoc.eprData)
        assertEquals(2.00330, advDoc.eprData!!.gIso ?: 0.0, 1e-4)
    }

    @Test
    fun finalParityFeaturesBasisRmsdSpinMatchGeomSlidersFchkWfnCifAndI18nWork() {
        // 1. 基组元素覆盖校验
        val ptComplex = listOf(Atom("Pt", 0.0, 0.0, 0.0), Atom("Cl", 2.3, 0.0, 0.0))
        val badCheck = BasisValidator.check("6-31G*", "B3LYP", ptComplex)
        assertTrue("6-31G* 应拦截 Pt", !badCheck.isCovered && "Pt" in badCheck.missingElements)
        val goodCheck = BasisValidator.check("def2-TZVP", "B3LYP", ptComplex)
        assertTrue("def2-TZVP 应覆盖 Pt/Cl", goodCheck.isCovered)

        // 2. Kabsch RMSD 刚体叠合（旋转+平移后的分子 RMSD 应趋近于 0）
        val water = listOf(Atom("O", 0.0, 0.0, 0.0), Atom("H", 0.757, 0.586, 0.0), Atom("H", -0.757, 0.586, 0.0))
        val rotatedWater = water.map { a -> Atom(a.symbol, -a.y + 3.5, a.x - 1.2, a.z + 2.0) }
        val exactRmsd = MoleculeComparator.compare(water, rotatedWater)
        assertNotNull(exactRmsd)
        assertEquals(0.0, exactRmsd!!.allAtomRmsdAng, 1e-4)

        val distortedWater = listOf(Atom("O", 0.0, 0.0, 0.0), Atom("H", 0.90, 0.586, 0.0), Atom("H", -0.757, 0.586, 0.0))
        val diffRmsd = MoleculeComparator.compare(water, distortedWater)
        assertTrue("变形结构 RMSD 应 > 0.02 Å", (diffRmsd?.allAtomRmsdAng ?: 0.0) > 0.02)

        // 3. 几何滑块精调（键长/键角/二面角）与手改键级
        val editor = TouchMoleculeEditor(SampleMolecules.ethanolAtoms)
        val lenState = editor.setBondLength(0, 1, 1.85)
        assertEquals(1.85, GeometryMeasure.distance(lenState.atoms[0], lenState.atoms[1]), 1e-3)
        val angState = editor.setBondAngle(0, 1, 2, 120.0)
        assertEquals(120.0, GeometryMeasure.angleDeg(angState.atoms[0], angState.atoms[1], angState.atoms[2]), 0.5)
        val bondState = editor.setManualBondOrder(0, 1, 2)
        assertEquals(2, bondState.effectiveBonds().first { (it.i == 0 && it.j == 1) || (it.i == 1 && it.j == 0) }.order)

        // 4. 输入回显一键还原为 OrcaJobSpec
        val restored = OrcaInputGenerator.parseEchoToSpec(
            "! PBE0 def2-TZVP D3BJ Opt Freq CPCM(THF) RIJCOSX\n%pal nprocs 16 end\n%maxcore 4000\n* xyz -1 2\n"
        )
        assertEquals("PBE0", restored.method)
        assertEquals("def2-TZVP", restored.basis)
        assertEquals("D3BJ", restored.dispersion)
        assertEquals("THF", restored.solvent)
        assertEquals(-1, restored.charge)
        assertEquals(2, restored.multiplicity)
        assertEquals(16, restored.nprocs)
        assertEquals(4000, restored.maxcoreMb)

        // 5. 开壳层 α/β 空间重叠配对区分 SOMO 与 SOMO?
        val openOrbs = listOf(
            OrbitalEnergy(0, "Alpha", 1.0, -0.5, -13.6),
            OrbitalEnergy(1, "Alpha", 1.0, -0.3, -8.1),
            OrbitalEnergy(0, "Beta", 1.0, -0.49, -13.3),
            OrbitalEnergy(1, "Beta", 0.0, 0.1, 2.7),
        )
        val noWfPairs = SpinMatching.matchOrbitals(openOrbs, wavefunction = null, bySpatialOverlap = true)
        assertTrue("无波函数时应标为 SOMO?", noWfPairs.any { it.roleLabel == "SOMO?" })

        val mockWf = MoldenWavefunction(
            atoms = water,
            shells = emptyList(),
            orbitals = listOf(
                MoldenOrbital(0, "Alpha", -0.5, 1.0, "a", floatArrayOf(1f, 0f)),
                MoldenOrbital(1, "Alpha", -0.3, 1.0, "a", floatArrayOf(0f, 1f)),
                MoldenOrbital(0, "Beta", -0.49, 1.0, "a", floatArrayOf(0.99f, 0.05f)),
                MoldenOrbital(1, "Beta", 0.1, 0.0, "a", floatArrayOf(0f, 0.1f)),
            ),
        )
        val wfPairs = SpinMatching.matchOrbitals(openOrbs, wavefunction = mockWf, bySpatialOverlap = true)
        assertTrue("波函数空间配对后应确认 SOMO", wfPairs.any { it.roleLabel == "SOMO" })

        // 6. .fchk、.wfn 与 CIF 晶胞 + 2×2×2 超胞扩胞
        val sampleFchk = """
            Water test
            SP RHF 6-31G*
            Charge                                     I                0
            Multiplicity                               I                1
            Number of alpha electrons                  I                5
            Number of beta electrons                   I                5
            SCF Energy                                 R     -7.60267721E+01
            Atomic numbers                             I   N=           3
                       8           1           1
            Current cartesian coordinates              R   N=           9
              0.00000000E+00  0.00000000E+00  0.00000000E+00  1.43000000E+00  1.10700000E+00
              0.00000000E+00 -1.43000000E+00  1.10700000E+00  0.00000000E+00
            Alpha Orbital Energies                     R   N=           2
             -2.05500000E+01 -1.34000000E+00
        """.trimIndent()
        val fchkDoc = StreamingParsers.parseString("water.fchk", sampleFchk)
        assertEquals(3, fchkDoc.frames.first().atoms.size)
        assertEquals(2, fchkDoc.orbitals.size)

        val sampleCif = """
            data_nacl
            _cell_length_a 5.64
            _cell_length_b 5.64
            _cell_length_c 5.64
            _cell_angle_alpha 90
            _cell_angle_beta 90
            _cell_angle_gamma 90
            loop_
            _atom_site_type_symbol
            _atom_site_fract_x
            _atom_site_fract_y
            _atom_site_fract_z
            Na 0.0 0.0 0.0
            Cl 0.5 0.5 0.5
        """.trimIndent()
        val cifDoc = StreamingParsers.parseString("nacl.cif", sampleCif)
        assertNotNull(cifDoc.unitCell)
        val superAtoms = cifDoc.unitCell!!.expandSupercell(cifDoc.frames.first().atoms, 2, 2, 2)
        assertEquals(16, superAtoms.size)

        // 7. 中英文语言切换解析
        assertTrue(!LanguageStore.resolveIsEnglish(AppLanguage.ZH))
        assertTrue(LanguageStore.resolveIsEnglish(AppLanguage.EN))

        // 8. 桌面端同款 141 预烘焙片段库读取
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val frags = com.orcaview.android.core.BakedFragmentCatalog.load(ctx)
        assertTrue("Expected >= 100 baked fragments, got ${frags.size}", frags.size >= 100)
        assertTrue(frags.any { it.smiles == "c1ccccc1" && it.atoms.size == 12 })
    }
}
