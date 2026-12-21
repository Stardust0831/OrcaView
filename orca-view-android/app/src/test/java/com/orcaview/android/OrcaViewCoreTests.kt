package com.orcaview.android

import com.orcaview.android.core.Atom
import com.orcaview.android.core.EspColormap
import com.orcaview.android.core.GtoShell
import com.orcaview.android.core.GeometryMeasure
import com.orcaview.android.core.IsosurfaceEngine
import com.orcaview.android.core.MethodCategory
import com.orcaview.android.core.MixedBasisRule
import com.orcaview.android.core.MoldenOrbital
import com.orcaview.android.core.MoldenWavefunction
import com.orcaview.android.core.OrbitalEnergy
import com.orcaview.android.core.OrcaInputGenerator
import com.orcaview.android.core.OrcaJobSpec
import com.orcaview.android.core.OrcaOutputMonitor
import com.orcaview.android.core.SampleMolecules
import com.orcaview.android.core.SpinMatching
import com.orcaview.android.core.StructureParsers
import com.orcaview.android.editor.TouchEditTool
import com.orcaview.android.editor.TouchMoleculeEditor
import com.orcaview.android.ssh.ClusterJobParser
import com.orcaview.android.ssh.JobState
import com.orcaview.android.ssh.SchedulerKind
import com.orcaview.android.ssh.SshProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrcaViewCoreTests {

    @Test
    fun parsesSampleOrcaOptimizationAndFrequencies() {
        val doc = SampleMolecules.defaultDocument()
        assertEquals(5, doc.frames.size)
        assertEquals("6.1.1", doc.orcaVersion)
        assertTrue(doc.converged)
        assertTrue(doc.terminatedNormally)
        assertEquals("CH2O", doc.frames.last().formula())
        assertEquals(6, doc.vibrationalModes.size)
        assertEquals(0, doc.optSnapshot?.imaginaryCount)
        assertEquals(3, doc.optSnapshot?.moduleMemory?.size)
    }

    @Test
    fun incrementalMonitorMatchesFullParse() {
        val mon = OrcaOutputMonitor()
        val text = SampleMolecules.sampleFormaldehydeOrcaOut
        // 模拟 SFTP 分块增量喂入
        var pos = 0
        while (pos < text.length) {
            val end = minOf(pos + 217, text.length)
            mon.feed(text.substring(pos, end))
            pos = end
        }
        val snap = mon.snapshot()
        assertEquals(5, snap.optCycles.size)
        assertEquals(5, snap.energies.size)
        assertEquals(7, snap.latestScf.size)
        assertTrue(snap.optConverged)
        assertTrue(snap.terminatedNormally)
        assertFalse(snap.errorTerminated)
        assertEquals(4, snap.nprocs)
        assertEquals(1500.0, snap.maxcoreMb ?: 0.0, 0.1)
    }

    @Test
    fun parsesMultiFrameXyzAndMeasuresGeometry() {
        val xyz = """
            3
            water E = -76.3512
            O  0.0000  0.0000  0.0000
            H  0.7570  0.5860  0.0000
            H -0.7570  0.5860  0.0000
        """.trimIndent()
        val doc = StructureParsers.parseAuto("water.xyz", xyz)
        assertEquals(1, doc.frames.size)
        val atoms = doc.frames[0].atoms
        assertEquals(3, atoms.size)
        val oh = GeometryMeasure.distance(atoms[0], atoms[1])
        assertEquals(0.957, oh, 0.01)
        val angle = GeometryMeasure.angleDeg(atoms[1], atoms[0], atoms[2])
        assertEquals(104.5, angle, 0.5)
    }

    @Test
    fun touchEditorAttachReplaceDeleteSaturateAndUndoRedo() {
        val editor = TouchMoleculeEditor(listOf(Atom("C", 0.0, 0.0, 0.0)))
        val afterSaturate = editor.saturateHydrogens()
        assertEquals(5, afterSaturate.atoms.size) // CH4

        editor.setTool(TouchEditTool.REPLACE)
        editor.setElement("O")
        val afterReplace = editor.onTapAtom(1)
        assertEquals("O", afterReplace.atoms[1].symbol)

        editor.setTool(TouchEditTool.DELETE)
        val afterDelete = editor.onTapAtom(4)
        assertEquals(4, afterDelete.atoms.size)

        val afterUndo = editor.undo()
        assertEquals(5, afterUndo.atoms.size)
        val afterRedo = editor.redo()
        assertEquals(4, afterRedo.atoms.size)

        val inp = OrcaInputGenerator.generate(afterUndo.atoms, OrcaJobSpec(task = "Opt", method = "B3LYP", basis = "def2-SVP"))
        assertTrue(inp.contains("! B3LYP def2-SVP D3BJ Opt TightSCF"))
        assertTrue(inp.contains("* xyz 0 1"))
    }

    @Test
    fun clusterQueueParserNormalizesSlurmAndJobId() {
        val sample = """
            12345|RUNNING|ov_orca_h2co_abc|/work/u/h2co|submit.sh|None
            12346|PD|md_sim|/work/u/md|run.sh|Resources
            12347|TIMEOUT|orca_ts|/work/u/ts|s.sh|TimeLimit
        """.trimIndent()
        val jobs = ClusterJobParser.parseQueueOutput(SchedulerKind.SLURM, sample)
        assertEquals(3, jobs.size)
        assertEquals(JobState.RUNNING, jobs[0].state)
        assertTrue(jobs[0].isOrcaLikely)
        assertEquals("/work/u/h2co/job.out", jobs[0].outputPath)
        assertEquals(JobState.PENDING, jobs[1].state)
        assertFalse(jobs[1].isOrcaLikely)
        assertEquals(JobState.TIMEOUT, jobs[2].state)
        assertTrue(jobs[2].state.isFailure)

        assertEquals("987654", ClusterJobParser.extractSubmittedJobId(SchedulerKind.SLURM, "Submitted batch job 987654"))
        assertEquals("7712", ClusterJobParser.extractSubmittedJobId(SchedulerKind.LSF, "Job <7712> is submitted to queue <normal>."))

        val prof = SshProfile(host = "hpc.demo", username = "u", partition = "gpu", orcaRemotePath = "/opt/orca/orca")
        val script = prof.renderSubmitScript("ov_orca_test", cores = 8, maxcoreMb = 2000)
        assertTrue(script.contains("#SBATCH --ntasks=8"))
        assertTrue(script.contains("#SBATCH --partition=gpu"))
        assertTrue(script.contains("'/opt/orca/orca' job.inp > job.out 2>&1"))
    }

    @Test
    fun v113MethodCatalogMixedBasisAndRoundtripParse() {
        val hybrids = OrcaInputGenerator.searchMethods("", MethodCategory.HYBRID)
        assertTrue(hybrids.any { it.token == "B3LYP" })
        val aliasHit = OrcaInputGenerator.searchMethods("wb97xd")
        assertTrue(aliasHit.any { it.token == "wB97X-D3" })

        val atoms = listOf(Atom("Fe", 0.0, 0.0, 0.0), Atom("C", 1.8, 0.0, 0.0), Atom("O", 2.95, 0.0, 0.0))
        val spec = OrcaJobSpec(
            task = "Opt Freq",
            method = "TPSSh",
            basis = "def2-SVP",
            mixedBasisRules = listOf(MixedBasisRule("Fe", "def2-TZVP", "def2-ECP")),
        )
        val inp = OrcaInputGenerator.generate(atoms, spec)
        assertTrue(inp.contains("%basis"))
        assertTrue(inp.contains("NewGTO Fe \"def2-TZVP\" end"))
        assertTrue(inp.contains("NewECP Fe \"def2-ECP\" end"))

        val parsed = OrcaInputGenerator.parseEchoToSpec(inp)
        assertEquals(1, parsed.mixedBasisRules.size)
        assertEquals("Fe", parsed.mixedBasisRules[0].element)
        assertEquals("def2-TZVP", parsed.mixedBasisRules[0].basis)
        assertEquals("def2-ECP", parsed.mixedBasisRules[0].ecp)
    }

    @Test
    fun v113MoldenEspColormapsSpinThresholdAndCrLineEndings() {
        // 1. Direct Molden ESP + 4 colormaps
        val atoms = listOf(
            Atom("O", 0.0, 0.0, 0.0),
            Atom("H", 0.757, 0.586, 0.0),
            Atom("H", -0.757, 0.586, 0.0),
        )
        val wf = MoldenWavefunction(
            atoms = atoms,
            shells = listOf(
                GtoShell(0, 0, doubleArrayOf(5.0), doubleArrayOf(1.0)),
                GtoShell(1, 0, doubleArrayOf(1.2), doubleArrayOf(1.0)),
                GtoShell(2, 0, doubleArrayOf(1.2), doubleArrayOf(1.0)),
            ),
            orbitals = listOf(
                MoldenOrbital(0, "Alpha", -0.37, 2.0, "1a", floatArrayOf(0.95f, 0.2f, 0.2f)),
            ),
        )
        for (cmap in EspColormap.entries) {
            val mesh = IsosurfaceEngine.buildVdwEspSurface(atoms, gridDim = 18, colormap = cmap, wavefunction = wf)
            assertTrue("mesh vertices should not be empty for $cmap", mesh.positiveVertices.isNotEmpty())
            assertTrue("mesh colors should match vertex count for $cmap", (mesh.positiveColors?.size ?: 0) == (mesh.positiveVertices.size / 6) * 3)
        }

        // 2. Adjustable SOMO overlap threshold (0.30..0.90)
        val openOrbs = listOf(
            OrbitalEnergy(0, "Alpha", 1.0, -0.18, -5.0),
            OrbitalEnergy(0, "Beta", 1.0, -0.17, -4.8),
        )
        val openWf = MoldenWavefunction(
            atoms = atoms,
            shells = wf.shells,
            orbitals = listOf(
                MoldenOrbital(0, "Alpha", -0.18, 1.0, "1a", floatArrayOf(0.8f, 0.6f, 0.0f)),
                MoldenOrbital(0, "Beta", -0.17, 1.0, "1a", floatArrayOf(1.0f, 0.0f, 0.0f)), // overlap = 0.80
            ),
        )
        val loose = SpinMatching.matchOrbitals(openOrbs, openWf, bySpatialOverlap = true, overlapThreshold = 0.60)
        val strict = SpinMatching.matchOrbitals(openOrbs, openWf, bySpatialOverlap = true, overlapThreshold = 0.85)
        assertEquals("HOMO", loose.first().roleLabel)
        assertEquals("SOMO?", strict.first().roleLabel)
        assertEquals(0.36, strict.first().unpairedWeight ?: -1.0, 0.02)

        // 3. Bare CR line ending handling in OrcaOutputMonitor
        val mon = OrcaOutputMonitor()
        mon.feed("FINAL SINGLE POINT ENERGY -76.123456\rORCA TERMINATED NORMALLY\r")
        val snap = mon.snapshot()
        assertEquals(1, snap.energies.size)
        assertTrue(snap.terminatedNormally)
    }
}
