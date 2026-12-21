package com.orcaview.android

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.orcaview.android.core.MolecularDocument
import com.orcaview.android.core.RecentFileEntry
import com.orcaview.android.core.RecentFilesStore
import com.orcaview.android.core.StreamingParsers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * 主入口：
 * - 所有文件打开均在 Dispatchers.IO 后台线程流式解析（绝不阻塞主线程、零 OOM）；
 * - 持久化最近打开文件记录（SAF 持久化读权限），下次一键重开；
 * - 支持系统 FileProvider 一键分享 PNG 截图、.xyz、.inp 与 CSV 数据表；
 * - Android 13+ 按需申请通知权限以支撑 SSH 后台监控保活与收敛/报错提醒。
 */
class MainActivity : ComponentActivity() {
    private val openedDocEvent = mutableStateOf<Pair<Long, MolecularDocument>?>(null)
    private val isLoadingFile = mutableStateOf(false)
    private val loadingProgress = mutableIntStateOf(0)
    private val loadingStage = mutableStateOf("")
    private val loadErrorMessage = mutableStateOf<String?>(null)
    private val recentFilesState = mutableStateOf<List<RecentFileEntry>>(emptyList())

    private var activeLoadJob: Job? = null
    private var pendingKeyCallback: ((String) -> Unit)? = null

    private val openStructureLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            loadUriAsync(uri)
        }
    }

    private val openKeyLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            lifecycleScope.launch(Dispatchers.IO) {
                val text = runCatching {
                    contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }.getOrNull()
                withContext(Dispatchers.Main) {
                    if (text != null) pendingKeyCallback?.invoke(text)
                    pendingKeyCallback = null
                }
            }
        } else {
            pendingKeyCallback = null
        }
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* 授权结果自动生效，未授权时监控仍可在前台正常运行 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("orcaview_recent_prefs", Context.MODE_PRIVATE)
        recentFilesState.value = RecentFilesStore.load(prefs)
        handleIncomingIntent(intent)

        setContent {
            OrcaViewApp(
                externalDocumentEvent = openedDocEvent.value,
                recentFiles = recentFilesState.value,
                isLoadingFile = isLoadingFile.value,
                loadingProgress = loadingProgress.intValue,
                loadingStage = loadingStage.value,
                loadErrorMessage = loadErrorMessage.value,
                onDismissError = { loadErrorMessage.value = null },
                onPickLocalFile = { openStructureLauncher.launch(arrayOf("*/*")) },
                onOpenRecentFile = { uriStr ->
                    runCatching { Uri.parse(uriStr) }.getOrNull()?.let { loadUriAsync(it) }
                },
                onClearRecentFiles = {
                    RecentFilesStore.clear(prefs)
                    recentFilesState.value = emptyList()
                },
                onRequestNotificationPermission = { ensureNotificationPermission() },
                onPickPrivateKeyFile = { onLoaded ->
                    pendingKeyCallback = onLoaded
                    openKeyLauncher.launch(arrayOf("*/*"))
                },
                onShareBitmap = { bmp -> shareBitmapPng(bmp) },
                onShareTextFile = { filename, content, mime -> shareTextFile(filename, content, mime) },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (!granted) {
                runCatching { notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
            }
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            intent.data?.let { loadUriAsync(it) }
        }
    }

    private fun loadUriAsync(uri: Uri) {
        activeLoadJob?.cancel()
        isLoadingFile.value = true
        loadingProgress.intValue = 2
        loadingStage.value = "Loading…"
        loadErrorMessage.value = null

        activeLoadJob = lifecycleScope.launch(Dispatchers.IO) {
            val (name, sizeBytes) = queryFileMeta(uri)
            val displayName = name ?: "structure.out"
            val result = runCatching {
                StreamingParsers.parseStream(
                    filename = displayName,
                    fileSizeBytes = sizeBytes,
                    openStream = {
                        contentResolver.openInputStream(uri)
                            ?: throw IllegalStateException("Cannot read file stream. Please verify storage permission.")
                    },
                    onProgress = { pct, stage ->
                        lifecycleScope.launch(Dispatchers.Main) {
                            loadingProgress.intValue = pct
                            loadingStage.value = "$stage ($displayName)"
                        }
                    },
                ).copy(sourceUri = uri.toString())
            }
            withContext(Dispatchers.Main) {
                isLoadingFile.value = false
                loadingProgress.intValue = 100
                result.onSuccess { doc ->
                    if (doc.frames.isEmpty() && doc.optSnapshot == null && doc.cubeGrid == null) {
                        loadErrorMessage.value = "未能从「$displayName」中识别到三维坐标或计算数据 / No 3D coordinates or ORCA data recognized in $displayName."
                    } else {
                        openedDocEvent.value = System.nanoTime() to doc
                        val prefs = getSharedPreferences("orcaview_recent_prefs", Context.MODE_PRIVATE)
                        recentFilesState.value = RecentFilesStore.record(
                            prefs,
                            RecentFileEntry(uri.toString(), displayName, sizeBytes, System.currentTimeMillis()),
                        )
                    }
                }.onFailure { err ->
                    loadErrorMessage.value = "打开「$displayName」失败 / Failed to open $displayName: ${err.message ?: err.javaClass.simpleName}"
                }
            }
        }
    }

    private fun shareBitmapPng(bitmap: Bitmap) {
        lifecycleScope.launch(Dispatchers.IO) {
            val file = File(cacheDir, "orcaview_snapshot_${System.currentTimeMillis()}.png")
            runCatching {
                FileOutputStream(file).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            }.onSuccess {
                withContext(Dispatchers.Main) {
                    val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", file)
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "image/png"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(share, "Share 3D Molecular Image"))
                }
            }
        }
    }

    private fun shareTextFile(filename: String, content: String, mimeType: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            val safeName = filename.replace(Regex("[/\\\\:*?\"<>|]"), "_").ifBlank { "export.txt" }
            val file = File(cacheDir, safeName)
            runCatching {
                file.writeText(content, Charsets.UTF_8)
            }.onSuccess {
                withContext(Dispatchers.Main) {
                    val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", file)
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = mimeType
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, safeName)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(share, "Export & Share $safeName"))
                }
            }
        }
    }

    private fun queryFileMeta(uri: Uri): Pair<String?, Long> {
        var name: String? = null
        var size = 0L
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nIdx >= 0) name = c.getString(nIdx)
                    if (sIdx >= 0 && !c.isNull(sIdx)) size = c.getLong(sIdx)
                }
            }
        }
        return (name ?: uri.lastPathSegment) to size
    }
}
