package com.orcaview.android.ssh

import android.util.Base64
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Properties
import java.util.UUID

/**
 * 原生 Android SSH2 / SFTP v3 客户端（基于现代 JSch 0.2.21，不依赖外部 ssh 可执行文件）。
 *
 * 特性：
 * 1. SFTP STAT 快路径 + 增量追写（零重复下载）；
 * 2. SFTP 远程目录浏览（点选目录与 .out/.log 文件）；
 * 3. 单往返合并实时队列 + 历史记录查询（Slurm squeue+sacct / PBS qstat+qstat -x / LSF bjobs -a）；
 * 4. TOFU 主机指纹校验（known_hosts 持久化 + 首次连接/指纹变化显式拦截确认）。
 */
data class SftpSyncResult(
    val deltaText: String,
    val totalBytes: Long,
    val resetOccurred: Boolean,
    val filePending: Boolean,
    val statusMessage: String,
)

/**
 * 简单可靠的本地 known_hosts 管理器，用于 TOFU 主机密钥指纹验证。
 * 格式：`<host>:<port> <keyType> <base64Key>`
 */
object KnownHostsStore {
    fun hostKeyId(host: String, port: Int): String = "${host.trim().lowercase()}:$port"

    fun sha256Fingerprint(keyBytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(keyBytes)
        val b64 = Base64.encodeToString(digest, Base64.NO_WRAP).trimEnd('=')
        return "SHA256:$b64"
    }

    fun loadAll(file: File): MutableMap<String, Pair<String, String>> {
        val map = linkedMapOf<String, Pair<String, String>>()
        if (!file.isFile) return map
        file.readLines(Charsets.UTF_8).forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val parts = line.split(Regex("\\s+"))
            if (parts.size >= 3) {
                map[parts[0]] = parts[1] to parts[2]
            }
        }
        return map
    }

    fun trustHostKey(file: File, prompt: HostKeyPrompt) {
        file.parentFile?.mkdirs()
        val entries = loadAll(file)
        entries[hostKeyId(prompt.host, prompt.port)] = prompt.keyType to prompt.rawKeyBase64
        val text = entries.entries.joinToString("\n") { (k, v) -> "$k ${v.first} ${v.second}" } + "\n"
        file.writeText(text, Charsets.UTF_8)
    }

    fun clearAll(file: File) {
        if (file.isFile) file.delete()
    }

    fun count(file: File): Int = loadAll(file).size
}

class SshClient(
    private val profile: SshProfile,
    private val knownHostsFile: File? = null,
) {
    private var jumpSession: Session? = null
    private var session: Session? = null
    private var sftp: ChannelSftp? = null

    private var syncedOffset: Long = 0L
    private var syncedMtime: Int = -1
    private var headSample: ByteArray = ByteArray(0)
    private var tailSample: ByteArray = ByteArray(0)

    private fun attachTofuRepository(jsch: JSch, logicalHost: String, logicalPort: Int, holder: Array<HostKeyPrompt?>) {
        val file = knownHostsFile ?: return
        jsch.hostKeyRepository = object : HostKeyRepository {
            override fun check(host: String?, key: ByteArray?): Int {
                if (key == null) return HostKeyRepository.NOT_INCLUDED
                val id = KnownHostsStore.hostKeyId(logicalHost, logicalPort)
                val stored = KnownHostsStore.loadAll(file)[id]
                val incomingB64 = Base64.encodeToString(key, Base64.NO_WRAP)
                val fp = KnownHostsStore.sha256Fingerprint(key)
                val keyType = runCatching { HostKey(logicalHost, key).type }.getOrDefault("ssh-key")
                if (stored == null) {
                    holder[0] = HostKeyPrompt(
                        host = logicalHost,
                        port = logicalPort,
                        keyType = keyType,
                        fingerprintSha256 = fp,
                        rawKeyBase64 = incomingB64,
                        isMismatch = false,
                    )
                    return HostKeyRepository.NOT_INCLUDED
                }
                if (stored.second == incomingB64) {
                    return HostKeyRepository.OK
                }
                val prevFp = runCatching {
                    KnownHostsStore.sha256Fingerprint(Base64.decode(stored.second, Base64.DEFAULT))
                }.getOrDefault(stored.second.take(20))
                holder[0] = HostKeyPrompt(
                    host = logicalHost,
                    port = logicalPort,
                    keyType = keyType,
                    fingerprintSha256 = fp,
                    rawKeyBase64 = incomingB64,
                    isMismatch = true,
                    previousFingerprint = prevFp,
                )
                return HostKeyRepository.CHANGED
            }

            override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
            override fun remove(host: String?, type: String?) = Unit
            override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
            override fun getKnownHostsRepositoryID(): String = file.absolutePath
            override fun getHostKey(): Array<HostKey> = emptyArray()
            override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
        }
    }

    private fun openSession(): Session {
        val existing = session
        if (existing != null && existing.isConnected) return existing
        close()

        val jsch = JSch()
        if (profile.authMode == SshAuthMode.PRIVATE_KEY && profile.privateKeyPem.isNotBlank()) {
            jsch.addIdentity(
                "orcaview-key",
                profile.privateKeyPem.toByteArray(Charsets.UTF_8),
                null,
                if (profile.passphrase.isNotBlank()) profile.passphrase.toByteArray(Charsets.UTF_8) else null,
            )
        }

        val strictMode = if (knownHostsFile != null) "yes" else "no"
        val props = Properties().apply {
            put("StrictHostKeyChecking", strictMode)
            put("PreferredAuthentications", "publickey,keyboard-interactive,password")
        }

        var targetHost = profile.host.trim()
        var targetPort = profile.port

        if (profile.jumpHost.isNotBlank()) {
            val jumpPromptHolder = arrayOfNulls<HostKeyPrompt>(1)
            attachTofuRepository(jsch, profile.jumpHost.trim(), profile.jumpPort, jumpPromptHolder)
            val jUser = profile.jumpUser.ifBlank { profile.username }.trim()
            val jSess = jsch.getSession(jUser, profile.jumpHost.trim(), profile.jumpPort)
            if (profile.authMode == SshAuthMode.PASSWORD) {
                jSess.setPassword(profile.password)
            }
            jSess.setConfig(props)
            jSess.serverAliveInterval = 15_000
            try {
                jSess.connect(12_000)
            } catch (e: Exception) {
                jumpPromptHolder[0]?.let { throw HostKeyVerificationRequiredException(it) }
                throw e
            }
            val assignedPort = jSess.setPortForwardingL(0, targetHost, targetPort)
            jumpSession = jSess
            targetHost = "127.0.0.1"
            targetPort = assignedPort
        }

        val mainPromptHolder = arrayOfNulls<HostKeyPrompt>(1)
        attachTofuRepository(jsch, profile.host.trim(), profile.port, mainPromptHolder)
        val mainSess = jsch.getSession(profile.username.trim(), targetHost, targetPort)
        if (profile.authMode == SshAuthMode.PASSWORD) {
            mainSess.setPassword(profile.password)
        }
        mainSess.setConfig(props)
        mainSess.serverAliveInterval = 15_000
        try {
            mainSess.connect(12_000)
        } catch (e: Exception) {
            mainPromptHolder[0]?.let { throw HostKeyVerificationRequiredException(it) }
            throw e
        }
        session = mainSess
        return mainSess
    }

    private fun openSftp(): ChannelSftp {
        val ch = sftp
        if (ch != null && ch.isConnected) return ch
        val sess = openSession()
        val opened = sess.openChannel("sftp") as ChannelSftp
        opened.connect(10_000)
        sftp = opened
        return opened
    }

    suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val ch = openSftp()
            val home = ch.home
            "连接成功 · 远端主目录：$home"
        }
    }

    /**
     * SFTP 远程目录浏览：返回（规范化绝对路径，排序后的目录与文件列表）。
     */
    suspend fun listDirectory(remotePath: String = ""): Result<Pair<String, List<RemoteDirEntry>>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val ch = openSftp()
                val home = ch.home.trimEnd('/')
                val raw = remotePath.trim()
                val target = when {
                    raw.isEmpty() || raw == "~" -> home
                    raw.startsWith("~/") -> "$home/${raw.removePrefix("~/")}"
                    else -> raw
                }.ifEmpty { "/" }

                @Suppress("UNCHECKED_CAST")
                val entries = ch.ls(target) as java.util.Vector<ChannelSftp.LsEntry>
                val base = if (target == "/") "" else target.trimEnd('/')
                val list = mutableListOf<RemoteDirEntry>()
                for (item in entries) {
                    val name = item.filename ?: continue
                    if (name == "." || name == "..") continue
                    val attrs = item.attrs
                    val isDir = attrs?.isDir == true
                    val full = "$base/$name"
                    list.add(
                        RemoteDirEntry(
                            name = name,
                            fullPath = full,
                            isDirectory = isDir,
                            sizeBytes = attrs?.size ?: 0L,
                            mtimeSec = attrs?.mTime ?: 0,
                        )
                    )
                }
                val sorted = list.sortedWith(
                    compareByDescending<RemoteDirEntry> { it.isDirectory }
                        .thenByDescending { isOrcaRelatedFile(it.name) }
                        .thenByDescending { it.mtimeSec }
                        .thenBy { it.name.lowercase() }
                )
                target to sorted
            }
        }

    private fun isOrcaRelatedFile(name: String): Boolean {
        val low = name.lowercase()
        return low.endsWith(".out") || low.endsWith(".log") || low.endsWith(".inp") ||
            low.endsWith(".xyz") || low.endsWith(".hess") || low.endsWith(".molden") ||
            low.endsWith(".molden.input") || low.endsWith(".gbw") || low.endsWith(".cube")
    }

    /**
     * 经用户显式确认后，在远端超算调用 `orca_2mkl <stem> -molden` 将 `.gbw` 转换为 `.molden.input`
     * 并通过 SFTP 拉回本地缓存目录供三维轨道/ESP 渲染（对齐桌面端 1.1.3 core/wave_remote.py）。
     */
    suspend fun convertGbwToMolden(remoteGbwPath: String, localTargetFile: File): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val ch = openSftp()
                val home = ch.home.trimEnd('/')
                val raw = remoteGbwPath.trim()
                val resolved = if (raw.startsWith("~/")) "$home/${raw.removePrefix("~/")}" else raw
                require(resolved.lowercase().endsWith(".gbw")) { "请选择 .gbw 波函数文件。" }

                val dir = resolved.substringBeforeLast('/', "").ifEmpty { "/" }
                val fileName = resolved.substringAfterLast('/')
                val stem = fileName.dropLast(4)
                val orcaDir = profile.orcaRemotePath.trim().substringBeforeLast('/', "")
                val toolCmd = if (orcaDir.isNotEmpty()) {
                    "if [ -x ${SshProfile.shellQuote("$orcaDir/orca_2mkl")} ]; then " +
                        "${SshProfile.shellQuote("$orcaDir/orca_2mkl")} ${SshProfile.shellQuote(stem)} -molden; " +
                        "else orca_2mkl ${SshProfile.shellQuote(stem)} -molden; fi"
                } else {
                    "orca_2mkl ${SshProfile.shellQuote(stem)} -molden"
                }
                val cmd = "set -e; cd ${SshProfile.shellQuote(dir)}; $toolCmd"
                execCommand(cmd, timeoutMs = 90_000)

                val remoteMolden = "${dir.trimEnd('/')}/$stem.molden.input"
                val attrs = ch.stat(remoteMolden)
                require(attrs.size > 0L) { "远端转换完成但未生成有效的 $stem.molden.input" }

                localTargetFile.parentFile?.mkdirs()
                FileOutputStream(localTargetFile).use { fos ->
                    ch.get(remoteMolden, fos)
                }
                localTargetFile
            }
        }

    suspend fun execCommand(command: String, timeoutMs: Int = 25_000): String = withContext(Dispatchers.IO) {
        val sess = openSession()
        val exec = sess.openChannel("exec") as ChannelExec
        exec.setCommand("bash -lc ${SshProfile.shellQuote(command)}")
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        exec.outputStream = out
        exec.setErrStream(err)
        exec.connect(10_000)

        val deadline = System.currentTimeMillis() + timeoutMs
        while (!exec.isClosed && System.currentTimeMillis() < deadline) {
            Thread.sleep(60)
        }
        val exitCode = exec.exitStatus
        exec.disconnect()
        if (exitCode != 0 && out.size() == 0) {
            val errTxt = err.toString("UTF-8").trim().take(240)
            throw IllegalStateException("远程命令失败（退出码 $exitCode）：$errTxt")
        }
        out.toString("UTF-8")
    }

    /**
     * 单次 SSH 往返查询实时队列 + 调度历史（Slurm sacct / PBS qstat -x / LSF bjobs -a），
     * 并按 live 优先合并去重（与桌面端 core/cluster_jobs.py 一致）。
     */
    suspend fun fetchQueueWithHistory(): Result<QueueFetchResult> = withContext(Dispatchers.IO) {
        runCatching {
            val liveCmd = profile.effectiveQueryCommand()
            if (liveCmd.isBlank()) {
                return@runCatching QueueFetchResult(emptyList(), 0, 0)
            }
            val histCmd = profile.effectiveHistoryCommand()
            if (histCmd.isBlank()) {
                val output = execCommand(liveCmd)
                val live = ClusterJobParser.parseQueueOutput(profile.scheduler, output, historical = false)
                val liveOnly = live.count { !it.historical }
                val histOnly = live.count { it.historical }
                return@runCatching QueueFetchResult(live, liveOnly, histOnly)
            }

            val tag = "OV_Q_" + UUID.randomUUID().toString().replace("-", "").take(12)
            val program = buildString {
                append("printf '%s\\n' '").append(tag).append("'\n")
                append("(\n").append(liveCmd).append("\n) </dev/null || exit 1\n")
                append("printf '\\n%s\\n' '").append(tag).append("'\n")
                append("(\n").append(histCmd).append("\n) </dev/null || printf '\\n%s\\n' '").append(tag).append("_HIST_FAIL'\n")
            }
            val reply = execCommand(program).replace("\r\n", "\n")
            val chunks = reply.split("$tag\n")
            if (chunks.size < 2) {
                throw IllegalStateException("队列响应不完整，请重试刷新。")
            }
            val live = ClusterJobParser.parseQueueOutput(profile.scheduler, chunks[1], historical = false)
            var history = emptyList<ClusterJob>()
            var warn = ""
            if (chunks.size >= 3) {
                val histChunk = chunks[2]
                if (histChunk.contains("${tag}_HIST_FAIL")) {
                    warn = "历史查询不可用，离队作业终态可能无法确认。"
                } else {
                    history = runCatching {
                        ClusterJobParser.parseQueueOutput(profile.scheduler, histChunk, historical = true)
                    }.getOrElse {
                        warn = "历史记录解析异常，已仅展示实时队列。"
                        emptyList()
                    }
                }
            }
            ClusterJobParser.mergeLiveAndHistory(live, history).copy(warning = warn)
        }
    }

    suspend fun fetchQueue(): Result<List<ClusterJob>> =
        fetchQueueWithHistory().map { it.jobs }

    suspend fun submitJob(inpContent: String, stem: String, cores: Int, maxcoreMb: Int): Result<ClusterJob> =
        withContext(Dispatchers.IO) {
            runCatching {
                val nonce = UUID.randomUUID().toString().replace("-", "").take(10)
                val safeStem = stem.replace(Regex("[^A-Za-z0-9_]+"), "_").take(18).trim('_')
                val jobName = "ov_orca_" + (if (safeStem.isNotEmpty()) "${safeStem}_" else "") + nonce
                val script = profile.renderSubmitScript(jobName, cores, maxcoreMb)
                val submitCmd = profile.effectiveSubmitCommand()
                require(submitCmd.isNotBlank()) { "当前站点为仅 SFTP 模式，未配置作业提交调度器。" }

                val baseDir = profile.workdir.trim().ifEmpty { "~/OrcaView" }
                val delim = "OV_EOF_$nonce"
                val remoteProgram = buildString {
                    append("set -e\n")
                    append("mkdir -p ").append(baseDir).append('\n')
                    append("cd ").append(baseDir).append('\n')
                    append("mkdir -p ").append(jobName).append('\n')
                    append("cd ").append(jobName).append('\n')
                    append("cat > job.inp <<'").append(delim).append("'\n")
                    append(inpContent.replace("\r\n", "\n").trimEnd('\n')).append('\n')
                    append(delim).append('\n')
                    append("cat > submit.sh <<'").append(delim).append("'\n")
                    append(script.replace("\r\n", "\n").trimEnd('\n')).append('\n')
                    append(delim).append('\n')
                    append("chmod 700 submit.sh\n")
                    append("printf 'OV_DIR_%s\\n%s\\n' '").append(nonce).append("' \"\$PWD\"\n")
                    append(submitCmd).append('\n')
                }
                val reply = execCommand(remoteProgram)
                val marker = "OV_DIR_$nonce\n"
                val after = reply.substringAfter(marker, "")
                val workDir = after.substringBefore('\n').trim()
                val submitOut = after.substringAfter('\n', reply)
                val jobId = ClusterJobParser.extractSubmittedJobId(profile.scheduler, submitOut)
                ClusterJob(
                    id = jobId,
                    state = JobState.SUBMITTED,
                    name = jobName,
                    workDir = workDir,
                    outputPath = if (workDir.isNotEmpty()) "$workDir/job.out" else "$baseDir/$jobName/job.out",
                    isOrcaLikely = true,
                )
            }
        }

    fun resetSyncCursor() {
        syncedOffset = 0L
        syncedMtime = -1
        headSample = ByteArray(0)
        tailSample = ByteArray(0)
    }

    suspend fun pullOutputDelta(remotePath: String, mirrorFile: File): SftpSyncResult =
        withContext(Dispatchers.IO) {
            val ch = openSftp()
            val resolvedPath = if (remotePath.startsWith("~/")) {
                ch.home.trimEnd('/') + "/" + remotePath.removePrefix("~/")
            } else {
                remotePath
            }
            val attrs = try {
                ch.stat(resolvedPath)
            } catch (e: SftpException) {
                if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) {
                    return@withContext SftpSyncResult(
                        deltaText = "",
                        totalBytes = 0L,
                        resetOccurred = false,
                        filePending = true,
                        statusMessage = "等待远端生成输出文件…",
                    )
                }
                throw e
            }

            val remoteSize = attrs.size
            val remoteMtime = attrs.mTime

            if (syncedOffset > 0L && remoteSize == syncedOffset && remoteMtime == syncedMtime) {
                return@withContext SftpSyncResult(
                    deltaText = "",
                    totalBytes = remoteSize,
                    resetOccurred = false,
                    filePending = false,
                    statusMessage = "已同步 %.2f MiB（无新输出）".format(remoteSize / 1048576.0),
                )
            }

            var reset = false
            if (remoteSize < syncedOffset || !mirrorFile.exists()) {
                reset = true
                syncedOffset = 0L
                headSample = ByteArray(0)
                tailSample = ByteArray(0)
            }

            val toRead = (remoteSize - syncedOffset).coerceAtMost(2L * 1024L * 1024L).toInt()
            if (toRead <= 0) {
                syncedMtime = remoteMtime
                return@withContext SftpSyncResult(
                    deltaText = "",
                    totalBytes = remoteSize,
                    resetOccurred = false,
                    filePending = false,
                    statusMessage = "已同步 %.2f MiB".format(remoteSize / 1048576.0),
                )
            }

            val buf = ByteArrayOutputStream(toRead)
            ch.get(resolvedPath, null, syncedOffset).use { input ->
                val chunk = ByteArray(32 * 1024)
                var remaining = toRead
                while (remaining > 0) {
                    val n = input.read(chunk, 0, minOf(chunk.size, remaining))
                    if (n <= 0) break
                    buf.write(chunk, 0, n)
                    remaining -= n
                }
            }
            val bytes = buf.toByteArray()

            mirrorFile.parentFile?.mkdirs()
            FileOutputStream(mirrorFile, !reset).use { fos ->
                fos.write(bytes)
            }

            if (syncedOffset == 0L && bytes.isNotEmpty()) {
                headSample = bytes.copyOfRange(0, minOf(256, bytes.size))
            }
            if (bytes.isNotEmpty()) {
                val combinedTail = tailSample + bytes
                tailSample = combinedTail.copyOfRange(maxOf(0, combinedTail.size - 256), combinedTail.size)
            }
            syncedOffset += bytes.size
            syncedMtime = remoteMtime

            val pct = if (remoteSize > 0) ((syncedOffset * 100) / remoteSize).toInt() else 100
            val msg = if (syncedOffset < remoteSize) {
                "正在同步 $pct% (%.2f / %.2f MiB)".format(syncedOffset / 1048576.0, remoteSize / 1048576.0)
            } else {
                "已连接 · 已同步 %.2f MiB".format(remoteSize / 1048576.0)
            }

            SftpSyncResult(
                deltaText = bytes.toString(Charsets.UTF_8),
                totalBytes = remoteSize,
                resetOccurred = reset,
                filePending = false,
                statusMessage = msg,
            )
        }

    fun close() {
        runCatching { sftp?.disconnect() }
        runCatching { session?.disconnect() }
        runCatching { jumpSession?.disconnect() }
        sftp = null
        session = null
        jumpSession = null
    }
}
