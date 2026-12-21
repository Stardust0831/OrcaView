package com.orcaview.android.render

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import com.orcaview.android.core.Atom
import com.orcaview.android.core.Bond
import com.orcaview.android.core.Elements
import com.orcaview.android.core.IsosurfaceMesh
import com.orcaview.android.core.UnitCellData
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.ShortBuffer
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

enum class MoleculeRenderStyle(val labelZh: String) {
    BALL_AND_STICK("球棍"),
    STICK("棍状"),
    WIRE("细棒"),
    SPACE_FILLING("空间填充"),
}

enum class CanvasBackground(val labelZh: String, val r: Float, val g: Float, val b: Float, val isDark: Boolean) {
    MIST("雾灰", 0.957f, 0.965f, 0.976f, false),
    PURE_WHITE("纯白", 1.0f, 1.0f, 1.0f, false),
    DARK_LAB("深色", 0.067f, 0.094f, 0.153f, true),
}

enum class AtomColorMode(val labelZh: String) {
    CPK("元素 CPK"),
    CHARGE("原子电荷"),
}

data class ProjectedLabel(
    val atomIndex: Int,
    val text: String,
    val xPx: Float,
    val yPx: Float,
)

/**
 * 硬件 4x MSAA 抗锯齿配置选择器（兼容所有高通/天玑/麒麟手机 GPU，不支持时自动降级）。
 */
class MsaaConfigChooser : GLSurfaceView.EGLConfigChooser {
    override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
        val attempts = listOf(
            intArrayOf(
                EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8,
                EGL10.EGL_DEPTH_SIZE, 24, EGL10.EGL_RENDERABLE_TYPE, 4,
                EGL10.EGL_SAMPLE_BUFFERS, 1, EGL10.EGL_SAMPLES, 4, EGL10.EGL_NONE,
            ),
            intArrayOf(
                EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8,
                EGL10.EGL_DEPTH_SIZE, 16, EGL10.EGL_RENDERABLE_TYPE, 4,
                EGL10.EGL_SAMPLE_BUFFERS, 1, EGL10.EGL_SAMPLES, 2, EGL10.EGL_NONE,
            ),
            intArrayOf(
                EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8,
                EGL10.EGL_DEPTH_SIZE, 16, EGL10.EGL_RENDERABLE_TYPE, 4, EGL10.EGL_NONE,
            ),
        )
        val numConfig = IntArray(1)
        val configs = arrayOfNulls<EGLConfig>(1)
        for (spec in attempts) {
            if (egl.eglChooseConfig(display, spec, configs, 1, numConfig) && numConfig[0] > 0 && configs[0] != null) {
                return configs[0]!!
            }
        }
        egl.eglChooseConfig(display, intArrayOf(EGL10.EGL_NONE), configs, 1, numConfig)
        return configs[0]!!
    }
}

/**
 * 出版级 OpenGL ES 3.0 三维分子与轨道等值面渲染器：
 * - 单/双/三/芳香平行多键渲染；
 * - 简正振动模态实时 3D 简谐动画；
 * - 原子电荷红-白-蓝静电着色与偶极矩箭头；
 * - Molden / Cube 双色半透明等值面网格渲染；
 * - 屏幕投影原子标签与高清 PNG 截图导出。
 */
class MoleculeGLRenderer : GLSurfaceView.Renderer {
    @Volatile private var atoms: List<Atom> = emptyList()
    @Volatile private var bonds: List<Bond> = emptyList()
    @Volatile private var selectedIndices: Set<Int> = emptySet()
    @Volatile private var frozenIndices: Set<Int> = emptySet()
    @Volatile private var renderStyle: MoleculeRenderStyle = MoleculeRenderStyle.BALL_AND_STICK
    @Volatile private var background: CanvasBackground = CanvasBackground.MIST
    @Volatile private var colorMode: AtomColorMode = AtomColorMode.CPK
    @Volatile private var atomicCharges: List<Double> = emptyList()
    @Volatile private var vibDisplacements: List<Triple<Double, Double, Double>> = emptyList()
    @Volatile private var vibAmplitude: Float = 0.45f
    @Volatile private var vibPhase: Float = 0f
    @Volatile private var showVibArrows: Boolean = false
    @Volatile private var dipoleVectorAu: Triple<Double, Double, Double>? = null
    @Volatile private var showDipoleArrow: Boolean = false
    @Volatile private var unitCell: UnitCellData? = null
    @Volatile private var showUnitCellBox: Boolean = false
    @Volatile private var pendingIsoMesh: IsosurfaceMesh? = null
    @Volatile private var isoDirty: Boolean = false
    @Volatile private var isoAlpha: Float = 0.58f
    @Volatile private var captureCallback: ((Bitmap) -> Unit)? = null
    @Volatile var onLabelsProjected: ((List<ProjectedLabel>) -> Unit)? = null
    @Volatile private var showLabels: Boolean = false

    @Volatile var rotX: Float = 20f
    @Volatile var rotY: Float = -35f
    @Volatile var zoom: Float = 8.5f
    @Volatile var panX: Float = 0f
    @Volatile var panY: Float = 0f

    private var centerX = 0f
    private var centerY = 0f
    private var centerZ = 0f
    private var viewWidth = 1
    private var viewHeight = 1

    private var programId = 0
    private var uMvpLoc = 0
    private var uModelLoc = 0
    private var uColorLoc = 0
    private var uAlphaLoc = 0
    private var uLightDirLoc = 0
    private var uTwoSidedLoc = 0
    private var uUseVertexColorLoc = 0

    private lateinit var sphereVbo: MeshData
    private lateinit var cylinderVbo: MeshData
    private lateinit var coneVbo: MeshData
    private var posIsoBuf: FloatBuffer? = null
    private var posIsoColorBuf: FloatBuffer? = null
    private var posIsoVertCount: Int = 0
    private var negIsoBuf: FloatBuffer? = null
    private var negIsoVertCount: Int = 0

    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val mvMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)

    fun updateScene(
        newAtoms: List<Atom>,
        newBonds: List<Bond>,
        selected: Set<Int>,
        style: MoleculeRenderStyle,
        bg: CanvasBackground,
        cMode: AtomColorMode,
        charges: List<Double>,
        displacements: List<Triple<Double, Double, Double>>,
        vPhase: Float,
        vAmp: Float,
        labelsVisible: Boolean,
        autoFit: Boolean = false,
        frozen: Set<Int> = emptySet(),
        dipoleVec: Triple<Double, Double, Double>? = null,
        dipoleVisible: Boolean = false,
        vibArrowsVisible: Boolean = false,
        cellData: UnitCellData? = null,
        cellBoxVisible: Boolean = false,
    ) {
        atoms = newAtoms
        bonds = newBonds
        selectedIndices = selected
        frozenIndices = frozen
        renderStyle = style
        background = bg
        colorMode = cMode
        atomicCharges = charges
        vibDisplacements = displacements
        vibPhase = vPhase
        vibAmplitude = vAmp
        showLabels = labelsVisible
        dipoleVectorAu = dipoleVec
        showDipoleArrow = dipoleVisible
        showVibArrows = vibArrowsVisible
        unitCell = cellData
        showUnitCellBox = cellBoxVisible

        if (newAtoms.isNotEmpty()) {
            var sx = 0.0; var sy = 0.0; var sz = 0.0
            for (a in newAtoms) { sx += a.x; sy += a.y; sz += a.z }
            centerX = (sx / newAtoms.size).toFloat()
            centerY = (sy / newAtoms.size).toFloat()
            centerZ = (sz / newAtoms.size).toFloat()
            if (autoFit) {
                var maxR = 1.6f
                for (a in newAtoms) {
                    val dx = a.x.toFloat() - centerX
                    val dy = a.y.toFloat() - centerY
                    val dz = a.z.toFloat() - centerZ
                    val r = sqrt(dx * dx + dy * dy + dz * dz) + 0.9f
                    if (r > maxR) maxR = r
                }
                zoom = (maxR * 2.8f).coerceIn(3.8f, 65f)
                panX = 0f; panY = 0f
            }
        }
    }

    fun setIsosurface(mesh: IsosurfaceMesh?, alpha: Float = 0.58f) {
        pendingIsoMesh = mesh
        isoAlpha = alpha.coerceIn(0.15f, 0.95f)
        isoDirty = true
    }

    fun requestCapture(cb: (Bitmap) -> Unit) {
        captureCallback = cb
    }

    fun setCameraPreset(preset: String) {
        when (preset) {
            "X" -> { rotX = 0f; rotY = -90f }
            "Y" -> { rotX = 90f; rotY = 0f }
            "Z" -> { rotX = 0f; rotY = 0f }
            else -> { rotX = 20f; rotY = -35f }
        }
        panX = 0f; panY = 0f
        updateScene(
            atoms, bonds, selectedIndices, renderStyle, background, colorMode,
            atomicCharges, vibDisplacements, vibPhase, vibAmplitude, showLabels,
            autoFit = true, frozen = frozenIndices, dipoleVec = dipoleVectorAu,
            dipoleVisible = showDipoleArrow, vibArrowsVisible = showVibArrows,
            cellData = unitCell, cellBoxVisible = showUnitCellBox,
        )
    }

    fun orbitBy(dxPx: Float, dyPx: Float) {
        rotY += dxPx * 0.36f
        rotX = (rotX + dyPx * 0.36f).coerceIn(-89f, 89f)
    }

    fun zoomBy(scaleFactor: Float) {
        if (scaleFactor > 0.01f) zoom = (zoom / scaleFactor).coerceIn(1.8f, 120f)
    }

    fun panBy(dxPx: Float, dyPx: Float) {
        val factor = zoom / max(viewHeight, 1).toFloat() * 0.9f
        panX += dxPx * factor
        panY -= dyPx * factor
    }

    fun pickAtomAt(screenX: Float, screenY: Float, hitRadiusPx: Float = 62f): Int? {
        val curAtoms = atoms
        if (curAtoms.isEmpty() || viewWidth <= 1 || viewHeight <= 1) return null
        val vp = FloatArray(16); val v = FloatArray(16); val p = FloatArray(16)
        computeCameraMatrices(v, p)
        Matrix.multiplyMM(vp, 0, p, 0, v, 0)

        var bestIdx: Int? = null
        var bestScore = Float.MAX_VALUE
        val inV = FloatArray(4); val outV = FloatArray(4)
        for (i in curAtoms.indices) {
            val pos = displacedPos(i, curAtoms[i])
            inV[0] = pos[0]; inV[1] = pos[1]; inV[2] = pos[2]; inV[3] = 1f
            Matrix.multiplyMV(outV, 0, vp, 0, inV, 0)
            if (outV[3] <= 0.001f) continue
            val px = (outV[0] / outV[3] * 0.5f + 0.5f) * viewWidth
            val py = (1f - (outV[1] / outV[3] * 0.5f + 0.5f)) * viewHeight
            val dist = sqrt((px - screenX) * (px - screenX) + (py - screenY) * (py - screenY))
            if (dist <= hitRadiusPx) {
                val score = dist + (outV[2] / outV[3]) * 10f
                if (score < bestScore) { bestScore = score; bestIdx = i }
            }
        }
        return bestIdx
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        programId = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        uMvpLoc = GLES30.glGetUniformLocation(programId, "uMVP")
        uModelLoc = GLES30.glGetUniformLocation(programId, "uModel")
        uColorLoc = GLES30.glGetUniformLocation(programId, "uColor")
        uAlphaLoc = GLES30.glGetUniformLocation(programId, "uAlpha")
        uLightDirLoc = GLES30.glGetUniformLocation(programId, "uLightDir")
        uTwoSidedLoc = GLES30.glGetUniformLocation(programId, "uTwoSided")
        uUseVertexColorLoc = GLES30.glGetUniformLocation(programId, "uUseVertexColor")
        sphereVbo = buildSphereMesh(stacks = 20, slices = 28)
        cylinderVbo = buildCylinderMesh(slices = 18)
        coneVbo = buildConeMesh(slices = 18)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewWidth = max(width, 1)
        viewHeight = max(height, 1)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        val bg = background
        GLES30.glClearColor(bg.r, bg.g, bg.b, 1.0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        val curAtoms = atoms
        if (curAtoms.isEmpty() || programId == 0) return

        if (isoDirty) {
            isoDirty = false
            uploadIsoMesh(pendingIsoMesh)
        }

        computeCameraMatrices(viewMatrix, projMatrix)
        GLES30.glUseProgram(programId)
        GLES30.glUniform3f(uLightDirLoc, 0.40f, 0.65f, 0.64f)
        GLES30.glUniform1f(uAlphaLoc, 1.0f)
        GLES30.glUniform1i(uTwoSidedLoc, 0)
        GLES30.glUniform1i(uUseVertexColorLoc, 0)
        GLES30.glDisableVertexAttribArray(2)
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)

        val positions = Array(curAtoms.size) { i -> displacedPos(i, curAtoms[i]) }
        val style = renderStyle
        val selected = selectedIndices
        val frozen = frozenIndices
        val charges = atomicCharges
        val maxAbsQ = charges.maxOfOrNull { abs(it) }?.coerceAtLeast(0.15) ?: 0.5

        // 1. 绘制原子球（选中蓝色高亮，冻结原子青蓝冰霜高亮）
        bindMesh(sphereVbo)
        for (i in curAtoms.indices) {
            val a = curAtoms[i]
            val info = Elements.lookup(a.symbol)
            val radius = when (style) {
                MoleculeRenderStyle.BALL_AND_STICK -> info.displayRadius * 0.96f
                MoleculeRenderStyle.STICK -> 0.145f
                MoleculeRenderStyle.WIRE -> 0.075f
                MoleculeRenderStyle.SPACE_FILLING -> info.vdwRadius * 0.92f
            }
            val (r, g, b) = when {
                i in selected -> Triple(0.14f, 0.56f, 0.98f)
                i in frozen -> Triple(0.06f, 0.72f, 0.78f)
                else -> atomColor(i, info.rgb, false, colorMode, charges, maxAbsQ)
            }
            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.translateM(modelMatrix, 0, positions[i][0], positions[i][1], positions[i][2])
            val s = if (i in selected || i in frozen) radius * 1.16f else radius
            Matrix.scaleM(modelMatrix, 0, s, s, s)
            drawCurrentMesh(sphereVbo.indexCount, sphereVbo.indexBuffer, r, g, b)
        }

        // 2. 绘制化学键（支持双键/三键/芳香平行多棍）
        if (style != MoleculeRenderStyle.SPACE_FILLING) {
            val curBonds = bonds
            val baseRad = when (style) {
                MoleculeRenderStyle.BALL_AND_STICK -> 0.088f
                MoleculeRenderStyle.STICK -> 0.135f
                MoleculeRenderStyle.WIRE -> 0.052f
                MoleculeRenderStyle.SPACE_FILLING -> 0f
            }
            bindMesh(cylinderVbo)
            for (bond in curBonds) {
                if (bond.i !in curAtoms.indices || bond.j !in curAtoms.indices) continue
                val p1 = positions[bond.i]
                val p2 = positions[bond.j]
                val c1 = atomColor(bond.i, Elements.lookup(curAtoms[bond.i].symbol).rgb, false, colorMode, charges, maxAbsQ)
                val c2 = atomColor(bond.j, Elements.lookup(curAtoms[bond.j].symbol).rgb, false, colorMode, charges, maxAbsQ)

                val offsets = when (bond.order) {
                    2, 4 -> floatArrayOf(-0.085f, 0.085f)
                    3 -> floatArrayOf(-0.115f, 0f, 0.115f)
                    else -> floatArrayOf(0f)
                }
                val rBond = if (bond.order >= 2) baseRad * 0.66f else baseRad
                val perp = computeBondPerp(p1, p2)

                for (off in offsets) {
                    val ox = perp[0] * off; val oy = perp[1] * off; val oz = perp[2] * off
                    val x1 = p1[0] + ox; val y1 = p1[1] + oy; val z1 = p1[2] + oz
                    val x2 = p2[0] + ox; val y2 = p2[1] + oy; val z2 = p2[2] + oz
                    val mx = (x1 + x2) * 0.5f; val my = (y1 + y2) * 0.5f; val mz = (z1 + z2) * 0.5f
                    drawCylinderSegment(x1, y1, z1, mx, my, mz, rBond, c1.first, c1.second, c1.third)
                    drawCylinderSegment(mx, my, mz, x2, y2, z2, rBond, c2.first, c2.second, c2.third)
                }
            }
        }

        // 2.5 绘制三维矢量箭头：总偶极矩箭头 & 简正振动位移矢量箭头
        if (showDipoleArrow) {
            dipoleVectorAu?.let { (dxAu, dyAu, dzAu) ->
                val norm = sqrt(dxAu * dxAu + dyAu * dyAu + dzAu * dzAu)
                if (norm > 1e-4) {
                    val arrowLen = (1.4f + (norm.toFloat() * 0.65f)).coerceIn(1.5f, 4.2f)
                    val ux = (dxAu / norm).toFloat() * arrowLen
                    val uy = (dyAu / norm).toFloat() * arrowLen
                    val uz = (dzAu / norm).toFloat() * arrowLen
                    drawArrow3D(-ux * 0.35f, -uy * 0.35f, -uz * 0.35f, ux * 0.65f, uy * 0.65f, uz * 0.65f, 0.065f, 0.17f, 0.94f, 0.62f, 0.08f)
                }
            }
        }
        if (showVibArrows && vibDisplacements.isNotEmpty()) {
            val scale = (vibAmplitude * 2.2f).coerceIn(0.6f, 3.0f)
            for (i in curAtoms.indices) {
                val d = vibDisplacements.getOrNull(i) ?: continue
                val mag = sqrt(d.first * d.first + d.second * d.second + d.third * d.third).toFloat()
                if (mag < 0.05f) continue
                val p = positions[i]
                drawArrow3D(
                    p[0], p[1], p[2],
                    p[0] + d.first.toFloat() * scale,
                    p[1] + d.second.toFloat() * scale,
                    p[2] + d.third.toFloat() * scale,
                    0.042f, 0.11f, 0.08f, 0.68f, 0.45f,
                )
            }
        }

        // 2.6 绘制 CIF 晶体晶胞线框（12 条晶胞棱）
        if (showUnitCellBox) {
            unitCell?.let { cell ->
                val (va, vb, vc) = cell.latticeVectors()
                val o = floatArrayOf(-centerX, -centerY, -centerZ)
                fun corner(ia: Int, ib: Int, ic: Int) = floatArrayOf(
                    o[0] + (ia * va.first + ib * vb.first + ic * vc.first).toFloat(),
                    o[1] + (ia * va.second + ib * vb.second + ic * vc.second).toFloat(),
                    o[2] + (ia * va.third + ib * vb.third + ic * vc.third).toFloat(),
                )
                val c000 = corner(0, 0, 0); val c100 = corner(1, 0, 0)
                val c010 = corner(0, 1, 0); val c001 = corner(0, 0, 1)
                val c110 = corner(1, 1, 0); val c101 = corner(1, 0, 1)
                val c011 = corner(0, 1, 1); val c111 = corner(1, 1, 1)
                val edges = listOf(
                    c000 to c100, c000 to c010, c000 to c001,
                    c100 to c110, c100 to c101, c010 to c110,
                    c010 to c011, c001 to c101, c001 to c011,
                    c110 to c111, c101 to c111, c011 to c111,
                )
                bindMesh(cylinderVbo)
                for ((p, q) in edges) {
                    drawCylinderSegment(p[0], p[1], p[2], q[0], q[1], q[2], 0.032f, 0.28f, 0.45f, 0.68f)
                }
            }
        }

        // 3. 绘制轨道 / Cube / VdW+ESP 半透明等值面
        if (posIsoVertCount > 0 || negIsoVertCount > 0) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glDisable(GLES30.GL_CULL_FACE)
            GLES30.glDepthMask(false)
            GLES30.glUniform1f(uAlphaLoc, isoAlpha)
            GLES30.glUniform1i(uTwoSidedLoc, 1)

            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.translateM(modelMatrix, 0, -centerX, -centerY, -centerZ)
            Matrix.multiplyMM(mvMatrix, 0, viewMatrix, 0, modelMatrix, 0)
            Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, mvMatrix, 0)
            GLES30.glUniformMatrix4fv(uMvpLoc, 1, false, mvpMatrix, 0)
            GLES30.glUniformMatrix4fv(uModelLoc, 1, false, mvMatrix, 0)

            posIsoBuf?.let { buf ->
                if (posIsoVertCount > 0) {
                    val cBuf = posIsoColorBuf
                    if (cBuf != null) {
                        GLES30.glUniform1i(uUseVertexColorLoc, 1)
                        drawRawIsoBuffer(buf, posIsoVertCount, cBuf)
                        GLES30.glUniform1i(uUseVertexColorLoc, 0)
                        GLES30.glDisableVertexAttribArray(2)
                    } else {
                        GLES30.glUniform1i(uUseVertexColorLoc, 0)
                        GLES30.glUniform3f(uColorLoc, 0.16f, 0.45f, 0.94f) // 正相位：钴蓝
                        drawRawIsoBuffer(buf, posIsoVertCount, null)
                    }
                }
            }
            negIsoBuf?.let { buf ->
                if (negIsoVertCount > 0) {
                    GLES30.glUniform1i(uUseVertexColorLoc, 0)
                    GLES30.glUniform3f(uColorLoc, 0.90f, 0.22f, 0.34f) // 负相位：科研朱红
                    drawRawIsoBuffer(buf, negIsoVertCount, null)
                }
            }
            GLES30.glDepthMask(true)
            GLES30.glDisable(GLES30.GL_BLEND)
            GLES30.glEnable(GLES30.GL_CULL_FACE)
        }

        // 4. 投影原子标签（最多前 80 个原子防遮挡）
        val labelCb = onLabelsProjected
        if (showLabels && labelCb != null) {
            val vp = FloatArray(16)
            Matrix.multiplyMM(vp, 0, projMatrix, 0, viewMatrix, 0)
            val inV = FloatArray(4); val outV = FloatArray(4)
            val outLabels = ArrayList<ProjectedLabel>(minOf(curAtoms.size, 80))
            for (i in 0 until minOf(curAtoms.size, 80)) {
                inV[0] = positions[i][0]; inV[1] = positions[i][1]; inV[2] = positions[i][2]; inV[3] = 1f
                Matrix.multiplyMV(outV, 0, vp, 0, inV, 0)
                if (outV[3] <= 0.001f) continue
                val px = (outV[0] / outV[3] * 0.5f + 0.5f) * viewWidth
                val py = (1f - (outV[1] / outV[3] * 0.5f + 0.5f)) * viewHeight
                val txt = if (colorMode == AtomColorMode.CHARGE && i in charges.indices) {
                    String.format("%s%d %+.2f", curAtoms[i].symbol, i + 1, charges[i])
                } else {
                    "${curAtoms[i].symbol}${i + 1}"
                }
                outLabels.add(ProjectedLabel(i, txt, px, py))
            }
            labelCb(outLabels)
        }

        // 5. 高清 PNG 截图捕获
        captureCallback?.let { cb ->
            captureCallback = null
            captureFramebuffer()?.let { cb(it) }
        }
    }

    private fun displacedPos(index: Int, a: Atom): FloatArray {
        val d = vibDisplacements.getOrNull(index)
        val s = if (d != null) sin(vibPhase.toDouble()).toFloat() * vibAmplitude else 0f
        return floatArrayOf(
            a.x.toFloat() - centerX + (d?.first?.toFloat() ?: 0f) * s,
            a.y.toFloat() - centerY + (d?.second?.toFloat() ?: 0f) * s,
            a.z.toFloat() - centerZ + (d?.third?.toFloat() ?: 0f) * s,
        )
    }

    private fun atomColor(
        index: Int,
        cpk: Triple<Float, Float, Float>,
        selected: Boolean,
        mode: AtomColorMode,
        charges: List<Double>,
        maxAbsQ: Double,
    ): Triple<Float, Float, Float> {
        if (selected) return Triple(0.14f, 0.56f, 0.98f)
        if (mode == AtomColorMode.CHARGE && index in charges.indices) {
            val t = (charges[index] / maxAbsQ).toFloat().coerceIn(-1f, 1f)
            return if (t >= 0f) {
                Triple(1f - 0.80f * t, 1f - 0.62f * t, 1f) // 正电偏蓝
            } else {
                val u = -t
                Triple(1f, 1f - 0.78f * u, 1f - 0.78f * u) // 负电偏红
            }
        }
        return cpk
    }

    private fun computeBondPerp(p1: FloatArray, p2: FloatArray): FloatArray {
        val dx = p2[0] - p1[0]; val dy = p2[1] - p1[1]; val dz = p2[2] - p1[2]
        // 尽量与 Z 轴叉乘，保证平面分子（如苯环/甲醛）双键落在分子平面内
        var px = -dy; var py = dx; var pz = 0f
        var len = sqrt(px * px + py * py + pz * pz)
        if (len < 1e-4f) {
            px = 0f; py = -dz; pz = dy
            len = sqrt(px * px + py * py + pz * pz).coerceAtLeast(1e-4f)
        }
        return floatArrayOf(px / len, py / len, pz / len)
    }

    private fun uploadIsoMesh(mesh: IsosurfaceMesh?) {
        if (mesh == null) {
            posIsoBuf = null; posIsoColorBuf = null; posIsoVertCount = 0
            negIsoBuf = null; negIsoVertCount = 0
            return
        }
        posIsoBuf = floatArrayToDirect(mesh.positiveVertices)
        posIsoColorBuf = mesh.positiveColors?.let { floatArrayToDirect(it) }
        posIsoVertCount = mesh.positiveVertices.size / 6
        negIsoBuf = floatArrayToDirect(mesh.negativeVertices)
        negIsoVertCount = mesh.negativeVertices.size / 6
    }

    private fun floatArrayToDirect(arr: FloatArray): FloatBuffer? {
        if (arr.isEmpty()) return null
        return ByteBuffer.allocateDirect(arr.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(arr)
            position(0)
        }
    }

    private fun drawRawIsoBuffer(buf: FloatBuffer, vertCount: Int, colorBuf: FloatBuffer?) {
        buf.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 24, buf)
        buf.position(3)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 24, buf)
        if (colorBuf != null) {
            colorBuf.position(0)
            GLES30.glEnableVertexAttribArray(2)
            GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, 12, colorBuf)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, vertCount)
    }

    private fun captureFramebuffer(): Bitmap? {
        if (viewWidth <= 1 || viewHeight <= 1) return null
        return runCatching {
            val pixels = IntArray(viewWidth * viewHeight)
            val buf = IntBuffer.wrap(pixels)
            GLES30.glReadPixels(0, 0, viewWidth, viewHeight, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
            val flipped = IntArray(viewWidth * viewHeight)
            for (y in 0 until viewHeight) {
                val srcRow = (viewHeight - 1 - y) * viewWidth
                val dstRow = y * viewWidth
                for (x in 0 until viewWidth) {
                    val rgba = pixels[srcRow + x]
                    val r = rgba and 0xFF
                    val g = (rgba shr 8) and 0xFF
                    val b = (rgba shr 16) and 0xFF
                    val a = (rgba shr 24) and 0xFF
                    flipped[dstRow + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            Bitmap.createBitmap(flipped, viewWidth, viewHeight, Bitmap.Config.ARGB_8888)
        }.getOrNull()
    }

    private fun computeCameraMatrices(outView: FloatArray, outProj: FloatArray) {
        val aspect = viewWidth.toFloat() / max(viewHeight, 1).toFloat()
        Matrix.perspectiveM(outProj, 0, 40f, aspect, 0.2f, 260f)
        val cam = FloatArray(16)
        Matrix.setLookAtM(cam, 0, 0f, 0f, zoom, 0f, 0f, 0f, 0f, 1f, 0f)
        val xform = FloatArray(16)
        Matrix.setIdentityM(xform, 0)
        Matrix.translateM(xform, 0, panX, panY, 0f)
        Matrix.rotateM(xform, 0, rotX, 1f, 0f, 0f)
        Matrix.rotateM(xform, 0, rotY, 0f, 1f, 0f)
        Matrix.multiplyMM(outView, 0, cam, 0, xform, 0)
    }

    private fun drawCylinderSegment(
        x1: Float, y1: Float, z1: Float,
        x2: Float, y2: Float, z2: Float,
        radius: Float, r: Float, g: Float, b: Float,
    ) {
        val dx = x2 - x1; val dy = y2 - y1; val dz = z2 - z1
        val len = sqrt(dx * dx + dy * dy + dz * dz)
        if (len < 1e-4f) return
        val ux = dx / len; val uy = dy / len; val uz = dz / len
        val dot = uy.coerceIn(-1f, 1f)
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, x1, y1, z1)
        if (dot < -0.9995f) {
            Matrix.rotateM(modelMatrix, 0, 180f, 1f, 0f, 0f)
        } else if (dot < 0.9995f) {
            val angleDeg = Math.toDegrees(acos(dot.toDouble())).toFloat()
            Matrix.rotateM(modelMatrix, 0, angleDeg, uz, 0f, -ux)
        }
        Matrix.scaleM(modelMatrix, 0, radius, len, radius)
        drawCurrentMesh(cylinderVbo.indexCount, cylinderVbo.indexBuffer, r, g, b)
    }

    private fun bindMesh(mesh: MeshData) {
        mesh.vertexBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 24, mesh.vertexBuffer)
        mesh.vertexBuffer.position(3)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 24, mesh.vertexBuffer)
    }

    private fun drawCurrentMesh(indexCount: Int, indices: ShortBuffer, r: Float, g: Float, b: Float) {
        Matrix.multiplyMM(mvMatrix, 0, viewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, mvMatrix, 0)
        GLES30.glUniformMatrix4fv(uMvpLoc, 1, false, mvpMatrix, 0)
        GLES30.glUniformMatrix4fv(uModelLoc, 1, false, mvMatrix, 0)
        GLES30.glUniform3f(uColorLoc, r, g, b)
        indices.position(0)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, indexCount, GLES30.GL_UNSIGNED_SHORT, indices)
    }

    private data class MeshData(val vertexBuffer: FloatBuffer, val indexBuffer: ShortBuffer, val indexCount: Int)

    private fun buildSphereMesh(stacks: Int, slices: Int): MeshData {
        val verts = ArrayList<Float>((stacks + 1) * (slices + 1) * 6)
        val idx = ArrayList<Short>(stacks * slices * 6)
        for (i in 0..stacks) {
            val phi = PI * i / stacks
            val sinPhi = sin(phi).toFloat(); val cosPhi = cos(phi).toFloat()
            for (j in 0..slices) {
                val theta = 2.0 * PI * j / slices
                val x = sinPhi * cos(theta).toFloat(); val y = cosPhi; val z = sinPhi * sin(theta).toFloat()
                verts.add(x); verts.add(y); verts.add(z); verts.add(x); verts.add(y); verts.add(z)
            }
        }
        val stride = slices + 1
        for (i in 0 until stacks) {
            for (j in 0 until slices) {
                val a = (i * stride + j).toShort(); val b = ((i + 1) * stride + j).toShort()
                val c = ((i + 1) * stride + j + 1).toShort(); val d = (i * stride + j + 1).toShort()
                idx.add(a); idx.add(c); idx.add(b); idx.add(a); idx.add(d); idx.add(c)
            }
        }
        return toMeshData(verts, idx)
    }

    private fun drawArrow3D(
        x1: Float, y1: Float, z1: Float,
        x2: Float, y2: Float, z2: Float,
        shaftRadius: Float, headRadius: Float,
        r: Float, g: Float, b: Float,
    ) {
        val dx = x2 - x1; val dy = y2 - y1; val dz = z2 - z1
        val totalLen = sqrt(dx * dx + dy * dy + dz * dz)
        if (totalLen < 0.08f) return
        val headLen = (totalLen * 0.28f).coerceIn(0.18f, 0.45f)
        val shaftLen = (totalLen - headLen).coerceAtLeast(0.05f)
        val ux = dx / totalLen; val uy = dy / totalLen; val uz = dz / totalLen
        val mx = x1 + ux * shaftLen; val my = y1 + uy * shaftLen; val mz = z1 + uz * shaftLen

        bindMesh(cylinderVbo)
        drawCylinderSegment(x1, y1, z1, mx, my, mz, shaftRadius, r, g, b)

        bindMesh(coneVbo)
        val dot = uy.coerceIn(-1f, 1f)
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, mx, my, mz)
        if (dot < -0.9995f) {
            Matrix.rotateM(modelMatrix, 0, 180f, 1f, 0f, 0f)
        } else if (dot < 0.9995f) {
            val angleDeg = Math.toDegrees(acos(dot.toDouble())).toFloat()
            Matrix.rotateM(modelMatrix, 0, angleDeg, uz, 0f, -ux)
        }
        Matrix.scaleM(modelMatrix, 0, headRadius, headLen, headRadius)
        drawCurrentMesh(coneVbo.indexCount, coneVbo.indexBuffer, r, g, b)
    }

    private fun buildConeMesh(slices: Int): MeshData {
        val verts = ArrayList<Float>((slices + 2) * 6)
        val idx = ArrayList<Short>(slices * 3)
        // 顶点 0 = 锥尖 (0, 1, 0)
        verts.add(0f); verts.add(1f); verts.add(0f); verts.add(0f); verts.add(1f); verts.add(0f)
        for (i in 0..slices) {
            val theta = 2.0 * PI * i / slices
            val cx = cos(theta).toFloat(); val cz = sin(theta).toFloat()
            val ny = 0.45f
            val nLen = sqrt(cx * cx + ny * ny + cz * cz)
            verts.add(cx); verts.add(0f); verts.add(cz)
            verts.add(cx / nLen); verts.add(ny / nLen); verts.add(cz / nLen)
        }
        for (i in 0 until slices) {
            val b0 = (i + 1).toShort(); val b1 = (i + 2).toShort()
            idx.add(0); idx.add(b1); idx.add(b0)
        }
        return toMeshData(verts, idx)
    }

    private fun buildCylinderMesh(slices: Int): MeshData {
        val verts = ArrayList<Float>((slices + 1) * 2 * 6)
        val idx = ArrayList<Short>(slices * 6)
        for (i in 0..slices) {
            val theta = 2.0 * PI * i / slices
            val nx = cos(theta).toFloat(); val nz = sin(theta).toFloat()
            verts.add(nx); verts.add(0f); verts.add(nz); verts.add(nx); verts.add(0f); verts.add(nz)
            verts.add(nx); verts.add(1f); verts.add(nz); verts.add(nx); verts.add(1f); verts.add(nz)
        }
        for (i in 0 until slices) {
            val b0 = (i * 2).toShort(); val t0 = (i * 2 + 1).toShort()
            val b1 = ((i + 1) * 2).toShort(); val t1 = ((i + 1) * 2 + 1).toShort()
            idx.add(b0); idx.add(t1); idx.add(t0); idx.add(b0); idx.add(b1); idx.add(t1)
        }
        return toMeshData(verts, idx)
    }

    private fun toMeshData(verts: List<Float>, indices: List<Short>): MeshData {
        val vb = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (v in verts) vb.put(v); vb.position(0)
        val ib = ByteBuffer.allocateDirect(indices.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        for (k in indices) ib.put(k); ib.position(0)
        return MeshData(vb, ib, indices.size)
    }

    private fun buildProgram(vsSrc: String, fsSrc: String): Int {
        fun compile(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src); GLES30.glCompileShader(s); return s
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, compile(GLES30.GL_VERTEX_SHADER, vsSrc))
        GLES30.glAttachShader(prog, compile(GLES30.GL_FRAGMENT_SHADER, fsSrc))
        GLES30.glLinkProgram(prog)
        return prog
    }

    companion object {
        private const val VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec3 aColor;
uniform mat4 uMVP;
uniform mat4 uModel;
uniform int uUseVertexColor;
out vec3 vNormal;
out vec3 vFragPos;
out vec3 vVertColor;
void main() {
    vec4 mvPos = uModel * vec4(aPos, 1.0);
    vFragPos = mvPos.xyz;
    vNormal = normalize(mat3(uModel) * aNormal);
    vVertColor = (uUseVertexColor == 1) ? aColor : vec3(1.0);
    gl_Position = uMVP * vec4(aPos, 1.0);
}
"""
        private const val FRAGMENT_SHADER = """#version 300 es
precision mediump float;
in vec3 vNormal;
in vec3 vFragPos;
in vec3 vVertColor;
uniform vec3 uColor;
uniform float uAlpha;
uniform vec3 uLightDir;
uniform int uTwoSided;
uniform int uUseVertexColor;
out vec4 FragColor;
void main() {
    vec3 N = normalize(vNormal);
    vec3 V = normalize(-vFragPos);
    if (uTwoSided == 1 && dot(N, V) < 0.0) N = -N;
    vec3 L = normalize(uLightDir);
    vec3 H = normalize(L + V);
    float diff = max(dot(N, L), 0.0);
    float fill = max(dot(N, normalize(vec3(-0.65, -0.35, 0.55))), 0.0) * 0.28;
    float hemi = 0.24 + 0.10 * (N.y * 0.5 + 0.5);
    float spec = pow(max(dot(N, H), 0.0), 48.0) * 0.32;
    float rim = pow(1.0 - max(dot(N, V), 0.0), 2.8) * 0.16;
    vec3 baseCol = (uUseVertexColor == 1) ? vVertColor : uColor;
    vec3 col = baseCol * (hemi + 0.68 * diff + fill) + vec3(spec + rim);
    FragColor = vec4(clamp(col, 0.0, 1.0), uAlpha);
}
"""
    }
}
