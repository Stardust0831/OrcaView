package com.orcaview.android.render

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.opengl.GLSurfaceView
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.orcaview.android.core.Atom
import com.orcaview.android.core.Bond
import com.orcaview.android.core.IsosurfaceMesh
import com.orcaview.android.core.UnitCellData
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 全能触屏 3D 分子视口（支持 4x MSAA、多键、电荷着色、振动动画、轨道等值面、屏幕原子标签与 PNG 导出）。
 */
@SuppressLint("ClickableViewAccessibility")
@Composable
fun MoleculeViewport(
    atoms: List<Atom>,
    bonds: List<Bond>,
    selectedIndices: Set<Int>,
    frozenIndices: Set<Int> = emptySet(),
    renderStyle: MoleculeRenderStyle,
    background: CanvasBackground = CanvasBackground.MIST,
    colorMode: AtomColorMode = AtomColorMode.CPK,
    atomicCharges: List<Double> = emptyList(),
    vibDisplacements: List<Triple<Double, Double, Double>> = emptyList(),
    vibPhase: Float = 0f,
    vibAmplitude: Float = 0.45f,
    showVibArrows: Boolean = false,
    dipoleVectorAu: Triple<Double, Double, Double>? = null,
    showDipoleArrow: Boolean = false,
    unitCell: UnitCellData? = null,
    showUnitCellBox: Boolean = false,
    isosurfaceMesh: IsosurfaceMesh? = null,
    isoAlpha: Float = 0.58f,
    showAtomLabels: Boolean = false,
    autoFitKey: Any,
    cameraPresetTrigger: Pair<Int, String> = 0 to "",
    captureTrigger: Int = 0,
    onCapturedBitmap: ((Bitmap) -> Unit)? = null,
    onAtomTapped: (Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val renderer = remember { MoleculeGLRenderer() }
    var projectedLabels by remember { mutableStateOf<List<ProjectedLabel>>(emptyList()) }

    val glView = remember {
        GLSurfaceView(context).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(MsaaConfigChooser())
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        }
    }

    LaunchedEffect(showAtomLabels) {
        if (!showAtomLabels) {
            projectedLabels = emptyList()
            renderer.onLabelsProjected = null
        } else {
            renderer.onLabelsProjected = { labels ->
                glView.post { projectedLabels = labels }
            }
        }
    }

    LaunchedEffect(
        atoms, bonds, selectedIndices, frozenIndices, renderStyle, background, colorMode,
        atomicCharges, vibDisplacements, vibPhase, vibAmplitude, showVibArrows, dipoleVectorAu, showDipoleArrow, unitCell, showUnitCellBox, showAtomLabels,
    ) {
        renderer.updateScene(
            newAtoms = atoms,
            newBonds = bonds,
            selected = selectedIndices,
            style = renderStyle,
            bg = background,
            cMode = colorMode,
            charges = atomicCharges,
            displacements = vibDisplacements,
            vPhase = vibPhase,
            vAmp = vibAmplitude,
            labelsVisible = showAtomLabels,
            autoFit = false,
            frozen = frozenIndices,
            dipoleVec = dipoleVectorAu,
            dipoleVisible = showDipoleArrow,
            vibArrowsVisible = showVibArrows,
            cellData = unitCell,
            cellBoxVisible = showUnitCellBox,
        )
        glView.requestRender()
    }

    LaunchedEffect(isosurfaceMesh, isoAlpha) {
        renderer.setIsosurface(isosurfaceMesh, isoAlpha)
        glView.requestRender()
    }

    LaunchedEffect(autoFitKey) {
        renderer.updateScene(
            atoms, bonds, selectedIndices, renderStyle, background, colorMode,
            atomicCharges, vibDisplacements, vibPhase, vibAmplitude, showAtomLabels,
            autoFit = true, frozen = frozenIndices, dipoleVec = dipoleVectorAu,
            dipoleVisible = showDipoleArrow, vibArrowsVisible = showVibArrows,
            cellData = unitCell, cellBoxVisible = showUnitCellBox,
        )
        glView.requestRender()
    }

    LaunchedEffect(cameraPresetTrigger) {
        if (cameraPresetTrigger.first > 0) {
            renderer.setCameraPreset(cameraPresetTrigger.second)
            glView.requestRender()
        }
    }

    LaunchedEffect(captureTrigger) {
        if (captureTrigger > 0 && onCapturedBitmap != null) {
            renderer.requestCapture { bmp -> glView.post { onCapturedBitmap(bmp) } }
            glView.requestRender()
        }
    }

    DisposableEffect(glView) {
        onDispose { glView.onPause() }
    }

    Box(modifier = modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = {
                var downX = 0f; var downY = 0f
                var lastX = 0f; var lastY = 0f
                var moved = false; var multiTouch = false

                val scaleDetector = ScaleGestureDetector(
                    context,
                    object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        override fun onScale(detector: ScaleGestureDetector): Boolean {
                            renderer.zoomBy(detector.scaleFactor)
                            glView.requestRender()
                            return true
                        }
                    },
                )

                glView.setOnTouchListener { _, event ->
                    scaleDetector.onTouchEvent(event)
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downX = event.x; downY = event.y
                            lastX = event.x; lastY = event.y
                            moved = false; multiTouch = false
                        }
                        MotionEvent.ACTION_POINTER_DOWN -> {
                            multiTouch = true; moved = true
                            lastX = avgX(event); lastY = avgY(event)
                        }
                        MotionEvent.ACTION_MOVE -> {
                            if (event.pointerCount >= 2) {
                                val cx = avgX(event); val cy = avgY(event)
                                renderer.panBy(cx - lastX, cy - lastY)
                                lastX = cx; lastY = cy
                                glView.requestRender()
                            } else if (!multiTouch) {
                                val dx = event.x - lastX; val dy = event.y - lastY
                                if (abs(event.x - downX) > 12f || abs(event.y - downY) > 12f) moved = true
                                if (moved) {
                                    renderer.orbitBy(dx, dy)
                                    glView.requestRender()
                                }
                                lastX = event.x; lastY = event.y
                            }
                        }
                        MotionEvent.ACTION_UP -> {
                            if (!moved && !multiTouch) {
                                onAtomTapped(renderer.pickAtomAt(event.x, event.y))
                            }
                        }
                    }
                    true
                }
                glView
            },
        )

        // 屏幕投影原子标号 / 电荷标签层
        if (showAtomLabels && projectedLabels.isNotEmpty()) {
            val offsetPx = with(density) { 12.dp.toPx() }
            projectedLabels.forEach { lbl ->
                Text(
                    text = lbl.text,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = if (background.isDark) Color.White else Color(0xFF0F172A),
                    modifier = Modifier
                        .offset { IntOffset((lbl.xPx - offsetPx).roundToInt(), (lbl.yPx - offsetPx).roundToInt()) }
                        .background(
                            color = (if (background.isDark) Color(0xAA0F172A) else Color(0xCCFFFFFF)),
                            shape = RoundedCornerShape(4.dp),
                        )
                        .padding(horizontal = 3.dp, vertical = 1.dp),
                )
            }
        }
    }
}

private fun avgX(e: MotionEvent): Float = (0 until e.pointerCount).sumOf { e.getX(it).toDouble() }.toFloat() / e.pointerCount
private fun avgY(e: MotionEvent): Float = (0 until e.pointerCount).sumOf { e.getY(it).toDouble() }.toFloat() / e.pointerCount
