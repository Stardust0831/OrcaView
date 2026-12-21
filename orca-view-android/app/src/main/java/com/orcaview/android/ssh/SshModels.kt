package com.orcaview.android.ssh

import org.json.JSONObject
import java.util.UUID

/**
 * 超算集群 SSH 配置、调度系统预设、队列+历史归一化模型、SFTP 远程目录项、
 * TOFU 主机指纹校验与批量提交队列模型。
 */
enum class SchedulerKind(val label: String) {
    SFTP_ONLY("仅 SFTP 监控"),
    SLURM("Slurm"),
    PBS("PBS / OpenPBS"),
    LSF("IBM LSF"),
    CUSTOM("自定义命令"),
}

enum class SshAuthMode(val label: String) {
    PASSWORD("密码认证"),
    PRIVATE_KEY("私钥文件"),
}

data class SshProfile(
    val id: String = "default",
    val name: String = "默认超算站点",
    val host: String = "",
    val port: Int = 22,
    val username: String = "",
    val authMode: SshAuthMode = SshAuthMode.PASSWORD,
    val password: String = "",
    val privateKeyPem: String = "",
    val passphrase: String = "",
    val jumpHost: String = "",
    val jumpPort: Int = 22,
    val jumpUser: String = "",
    val scheduler: SchedulerKind = SchedulerKind.SLURM,
    val workdir: String = "~/OrcaView",
    val orcaRemotePath: String = "/opt/orca/orca",
    val partition: String = "",
    val walltime: String = "24:00:00",
    val pollIntervalSec: Int = 5,
    val customQueryCmd: String = "",
    val customHistoryCmd: String = "",
    val customSubmitCmd: String = "",
    val customScriptTemplate: String = "",
) {
    val isConfigured: Boolean
        get() = host.isNotBlank() && username.isNotBlank() && port in 1..65535

    fun effectiveQueryCommand(): String = when (scheduler) {
        SchedulerKind.SLURM ->
            """squeue -h -u "$(id -un)" -o '%i|%T|%j|%Z|%o|%R'"""
        SchedulerKind.PBS ->
            """qstat -f -F json -u "$(id -un)" 2>/dev/null || qstat -u "$(id -un)" | tail -n +6"""
        SchedulerKind.LSF ->
            """bjobs -a -u "$(id -un)" -noheader -o "jobid stat job_name sub_cwd command exit_code output_file exit_reason delimiter='|'" """
        SchedulerKind.CUSTOM -> customQueryCmd.trim()
        SchedulerKind.SFTP_ONLY -> ""
    }

    fun effectiveHistoryCommand(): String = when (scheduler) {
        SchedulerKind.SLURM ->
            """sacct -X -n -P -u "$(id -un)" -S now-1day -o JobID,State,JobName,WorkDir,ExitCode"""
        SchedulerKind.PBS ->
            """qstat -x -f -F json -u "$(id -un)" 2>/dev/null || true"""
        SchedulerKind.LSF -> "" // bjobs -a 已同时包含历史记录
        SchedulerKind.CUSTOM -> customHistoryCmd.trim()
        SchedulerKind.SFTP_ONLY -> ""
    }

    fun effectiveSubmitCommand(): String = when (scheduler) {
        SchedulerKind.SLURM -> "sbatch --parsable submit.sh"
        SchedulerKind.PBS -> "qsub submit.sh"
        SchedulerKind.LSF -> "bsub < submit.sh"
        SchedulerKind.CUSTOM -> customSubmitCmd.ifBlank { "sbatch submit.sh" }
        SchedulerKind.SFTP_ONLY -> ""
    }

    fun renderSubmitScript(jobName: String, cores: Int, maxcoreMb: Int): String {
        val totalMemMb = ((cores * maxcoreMb) * 4 + 2) / 3
        val qLine = when (scheduler) {
            SchedulerKind.SLURM -> if (partition.isNotBlank()) "#SBATCH --partition=$partition" else ""
            SchedulerKind.PBS -> if (partition.isNotBlank()) "#PBS -q $partition" else ""
            SchedulerKind.LSF -> if (partition.isNotBlank()) "#BSUB -q $partition" else ""
            else -> ""
        }
        val tpl = customScriptTemplate.ifBlank {
            when (scheduler) {
                SchedulerKind.SLURM -> """
                    #!/bin/bash -l
                    #SBATCH --job-name={job_name}
                    #SBATCH --nodes=1
                    #SBATCH --ntasks={cores}
                    #SBATCH --mem={memory_mb}M
                    #SBATCH --time={walltime}
                    {queue_line}
                    set -e
                    {orca} job.inp > job.out 2>&1
                """.trimIndent()
                SchedulerKind.PBS -> """
                    #!/bin/bash -l
                    #PBS -N {job_name}
                    #PBS -l select=1:ncpus={cores}:mem={memory_mb}mb
                    #PBS -l walltime={walltime}
                    {queue_line}
                    set -e
                    cd "${'$'}PBS_O_WORKDIR"
                    {orca} job.inp > job.out 2>&1
                """.trimIndent()
                SchedulerKind.LSF -> """
                    #!/bin/bash -l
                    #BSUB -J {job_name}
                    #BSUB -n {cores}
                    #BSUB -R "span[hosts=1] rusage[mem={memory_mb}MB]"
                    {queue_line}
                    set -e
                    {orca} job.inp > job.out 2>&1
                """.trimIndent()
                else -> """
                    #!/bin/bash -l
                    set -e
                    {orca} job.inp > job.out 2>&1
                """.trimIndent()
            }
        }
        return tpl
            .replace("{job_name}", jobName)
            .replace("{cores}", cores.toString())
            .replace("{maxcore}", maxcoreMb.toString())
            .replace("{memory_mb}", totalMemMb.toString())
            .replace("{walltime}", walltime)
            .replace("{queue_line}", qLine)
            .replace("{orca}", shellQuote(orcaRemotePath))
            .lines()
            .filterNot { it.isBlank() }
            .joinToString("\n") + "\n"
    }

    companion object {
        fun shellQuote(text: String): String = "'" + text.replace("'", "'\"'\"'") + "'"
    }
}

enum class JobState(val labelZh: String, val isTerminal: Boolean, val isFailure: Boolean = false) {
    SUBMITTED("已提交", false),
    PENDING("排队中", false),
    RUNNING("运行中", false),
    FINISHING("正在收尾", false),
    SUSPENDED("已挂起", false),
    COMPLETED("调度已结束", true),
    FAILED("异常结束", true, true),
    CANCELLED("已取消", true, true),
    TIMEOUT("超出时限", true, true),
    OUT_OF_MEMORY("内存不足", true, true),
    NODE_FAIL("节点故障", true, true),
    PREEMPTED("被抢占", true, true),
    UNKNOWN("状态未知", false),
}

enum class JobFilterMode(val labelZh: String) {
    ALL("全部状态"),
    ACTIVE("活动作业"),
    FAILED("异常作业"),
    FINISHED("已结束"),
    LIVE_ONLY("仅队列"),
    HISTORY_ONLY("仅历史"),
}

data class ClusterJob(
    val id: String,
    val state: JobState,
    val name: String,
    val workDir: String = "",
    val outputPath: String = "",
    val reason: String = "",
    val isOrcaLikely: Boolean = true,
    val historical: Boolean = false,
    val exitCode: String = "",
)

data class RemoteDirEntry(
    val name: String,
    val fullPath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val mtimeSec: Int,
)

data class HostKeyPrompt(
    val host: String,
    val port: Int,
    val keyType: String,
    val fingerprintSha256: String,
    val rawKeyBase64: String,
    val isMismatch: Boolean,
    val previousFingerprint: String = "",
)

class HostKeyVerificationRequiredException(val prompt: HostKeyPrompt) :
    Exception(
        if (prompt.isMismatch) {
            "主机 ${prompt.host}:${prompt.port} 的 SSH 指纹已发生变化，请核对后决定是否信任！"
        } else {
            "首次连接 ${prompt.host}:${prompt.port}，请核对 SSH 主机指纹（${prompt.fingerprintSha256}）。"
        }
    )

enum class BatchItemStatus(val labelZh: String) {
    QUEUED("待提交"),
    SUBMITTING("提交中"),
    SUBMITTED("已提交"),
    FAILED("提交失败"),
}

data class BatchSubmitItem(
    val id: String = UUID.randomUUID().toString().take(8),
    val title: String,
    val inpContent: String,
    val stem: String,
    val cores: Int,
    val maxcoreMb: Int,
    val status: BatchItemStatus = BatchItemStatus.QUEUED,
    val jobId: String = "",
    val errorMessage: String = "",
)

data class QueueFetchResult(
    val jobs: List<ClusterJob>,
    val liveCount: Int,
    val historyCount: Int,
    val warning: String = "",
)

object ClusterJobParser {
    private val orcaHintRe = Regex("(?i)(?:^|[^a-z0-9])(?:ov_orca|orca\\d*(?:\\.\\d+)*)(?:$|[^a-z0-9])")
    private val zeroExitRe = Regex("^0(?::0)?$")

    fun normalizeState(raw: String, kind: SchedulerKind = SchedulerKind.SLURM, exitCode: String = ""): JobState {
        val token = raw.trim().uppercase().substringBefore('+').substringBefore(' ')
        if (kind == SchedulerKind.PBS && token in setOf("F", "C", "X")) {
            if (token == "X") return JobState.CANCELLED
            if (exitCode.isBlank()) return JobState.UNKNOWN
            return if (zeroExitRe.matches(exitCode.trim())) JobState.COMPLETED else JobState.FAILED
        }
        val state = when (token) {
            "PD", "Q", "W", "PEND", "WAIT", "PENDING", "QUEUED", "CONFIGURING", "REQUEUED" -> JobState.PENDING
            "R", "RUN", "RUNNING", "B", "BEG" -> JobState.RUNNING
            "CG", "COMPLETING", "E", "EXITING", "STAGE_OUT" -> JobState.FINISHING
            "S", "T", "H", "HELD", "STOPPED", "SUSPENDED", "PSUSP", "USUSP", "SSUSP" -> JobState.SUSPENDED
            "CD", "COMPLETED", "DONE", "SUCCESS", "C", "F" -> JobState.COMPLETED
            "CA", "CANCELLED", "CANCELED", "KILLED", "DELETED" -> JobState.CANCELLED
            "TO", "TIMEOUT", "DEADLINE", "WALLTIME" -> JobState.TIMEOUT
            "OOM", "OUT_OF_MEMORY" -> JobState.OUT_OF_MEMORY
            "NF", "NODE_FAIL", "BOOT_FAIL" -> JobState.NODE_FAIL
            "PR", "PREEMPTED" -> JobState.PREEMPTED
            "FAILED", "EXIT", "ERROR", "SPECIAL_EXIT", "REVOKED" -> JobState.FAILED
            else -> JobState.UNKNOWN
        }
        if (state == JobState.COMPLETED && exitCode.isNotBlank() && !zeroExitRe.matches(exitCode.trim())) {
            return JobState.FAILED
        }
        return state
    }

    fun parseQueueOutput(kind: SchedulerKind, stdout: String, historical: Boolean = false): List<ClusterJob> {
        val trimmed = stdout.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (kind == SchedulerKind.PBS && trimmed.startsWith("{")) {
            return parsePbsJson(trimmed, historical)
        }

        val jobs = mutableListOf<ClusterJob>()
        for (rawLine in trimmed.replace("\r\n", "\n").lines()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("No unfinished job") || line.startsWith("No job found")) continue
            when (kind) {
                SchedulerKind.SLURM -> {
                    val parts = line.split('|').map { it.trim() }
                    if (historical) {
                        if (parts.size < 4) continue
                        val id = parts[0]
                        if (id.contains('.') || id.isBlank()) continue
                        val name = parts[2]
                        val dir = parts[3]
                        val code = parts.getOrNull(4)?.takeUnless { it == "-" || it == "N/A" }.orEmpty()
                        val state = normalizeState(parts[1], kind, code)
                        val out = if (name.startsWith("ov_orca_") && dir.isNotBlank()) "$dir/job.out" else ""
                        val isOrca = orcaHintRe.containsMatchIn(name) || orcaHintRe.containsMatchIn(dir)
                        jobs.add(ClusterJob(id, state, name, dir, out, "", isOrca, historical = true, exitCode = code))
                    } else {
                        if (parts.size < 4) continue
                        val id = parts[0]
                        val state = normalizeState(parts[1], kind)
                        val name = parts[2]
                        val dir = parts[3]
                        val cmd = parts.getOrNull(4).orEmpty()
                        val reason = parts.getOrNull(5).orEmpty()
                        val out = if (name.startsWith("ov_orca_") && dir.isNotBlank()) "$dir/job.out" else ""
                        val isOrca = orcaHintRe.containsMatchIn(name) ||
                            orcaHintRe.containsMatchIn(cmd) ||
                            orcaHintRe.containsMatchIn(dir)
                        jobs.add(ClusterJob(id, state, name, dir, out, reason, isOrca, historical = false))
                    }
                }
                SchedulerKind.LSF -> {
                    val parts = line.split('|').map { it.trim() }
                    if (parts.size < 4) continue
                    val id = parts[0]
                    val rawState = parts[1]
                    val name = parts[2]
                    val dir = parts[3]
                    val cmd = parts.getOrNull(4).orEmpty()
                    val code = parts.getOrNull(5)?.takeUnless { it == "-" || it == "N/A" }.orEmpty()
                    val outRaw = parts.getOrNull(6).orEmpty()
                    val reason = parts.getOrNull(7)?.takeIf { it != "-" }.orEmpty()
                    val resolvedRaw = if (rawState.equals("EXIT", true)) {
                        when {
                            reason.contains("TERM_RUNLIMIT") -> "TIMEOUT"
                            reason.contains("TERM_MEMLIMIT") -> "OUT_OF_MEMORY"
                            reason.contains("TERM_OWNER") -> "CANCELLED"
                            reason.contains("TERM_PREEMPT") -> "PREEMPTED"
                            else -> rawState
                        }
                    } else rawState
                    val state = normalizeState(resolvedRaw, kind, code)
                    val out = when {
                        name.startsWith("ov_orca_") && dir.isNotBlank() -> "$dir/job.out"
                        outRaw.endsWith(".out", true) || outRaw.endsWith(".log", true) -> outRaw
                        else -> ""
                    }
                    val isOrca = orcaHintRe.containsMatchIn(name) || orcaHintRe.containsMatchIn(cmd) || orcaHintRe.containsMatchIn(dir)
                    jobs.add(ClusterJob(id, state, name, dir, out, reason, isOrca, historical = state.isTerminal, exitCode = code))
                }
                SchedulerKind.PBS -> {
                    // 纯文本 qstat 表格兜底
                    val cols = line.split(Regex("\\s+"))
                    if (cols.size >= 5) {
                        val id = cols[0]
                        val name = cols[1]
                        val state = normalizeState(cols[4], kind)
                        val isOrca = orcaHintRe.containsMatchIn(name)
                        jobs.add(ClusterJob(id, state, name, "", "", "", isOrca, historical = historical))
                    }
                }
                else -> {
                    val parts = line.split('|').map { it.trim() }
                    if (parts.size >= 3) {
                        val id = parts[0]
                        val name = parts[2]
                        val dir = parts.getOrNull(3).orEmpty()
                        val code = parts.getOrNull(5)?.takeUnless { it == "-" || it == "N/A" }.orEmpty()
                        val state = normalizeState(parts[1], kind, code)
                        val out = parts.getOrNull(6)?.takeIf { it.isNotBlank() }
                            ?: if (dir.isNotBlank()) "$dir/job.out" else ""
                        val reason = parts.getOrNull(7).orEmpty()
                        jobs.add(ClusterJob(id, state, name, dir, out, reason, true, historical = historical, exitCode = code))
                    }
                }
            }
        }
        return jobs
    }

    private fun parsePbsJson(rawJson: String, historical: Boolean): List<ClusterJob> {
        val out = mutableListOf<ClusterJob>()
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return out
        val jobsObj = root.optJSONObject("Jobs") ?: return out
        val iter = jobsObj.keys()
        while (iter.hasNext()) {
            val jid = iter.next()
            val d = jobsObj.optJSONObject(jid) ?: continue
            val rawState = d.optString("job_state", "")
            val name = d.optString("Job_Name", "")
            val env = d.optJSONObject("Variable_List")
            val cwd = env?.optString("PBS_O_WORKDIR", "").orEmpty()
            val submitArgs = d.optString("Submit_arguments", "")
            val code = if (d.has("Exit_status")) d.optString("Exit_status", "") else ""
            val outRaw = d.optString("Output_Path", "").substringAfter(':', "")
            val comment = d.optString("comment", "")
            val state = normalizeState(rawState, SchedulerKind.PBS, code)
            val path = when {
                name.startsWith("ov_orca_") && cwd.isNotBlank() -> "${cwd.trimEnd('/')}/job.out"
                outRaw.endsWith(".out", true) || outRaw.endsWith(".log", true) -> outRaw
                else -> ""
            }
            val isOrca = orcaHintRe.containsMatchIn(name) || orcaHintRe.containsMatchIn(submitArgs) || orcaHintRe.containsMatchIn(cwd)
            out.add(ClusterJob(jid, state, name, cwd, path, comment.take(180), isOrca, historical = historical, exitCode = code))
        }
        return out
    }

    /** 合并实时队列与历史记录：实时队列记录优先（对齐 desktop core/cluster_jobs.py）。 */
    fun mergeLiveAndHistory(live: List<ClusterJob>, history: List<ClusterJob>): QueueFetchResult {
        val map = linkedMapOf<String, ClusterJob>()
        for (j in live) map[j.id] = j
        var addedHistory = 0
        for (h in history) {
            val existing = map[h.id]
            if (existing == null) {
                map[h.id] = h.copy(historical = true)
                addedHistory++
            } else if (!existing.isOrcaLikely && h.isOrcaLikely && existing.name == h.name) {
                map[h.id] = existing.copy(isOrcaLikely = true)
            }
        }
        return QueueFetchResult(
            jobs = map.values.toList(),
            liveCount = live.size,
            historyCount = addedHistory,
        )
    }

    fun filterJobs(jobs: List<ClusterJob>, onlyOrca: Boolean, filterMode: JobFilterMode): List<ClusterJob> {
        return jobs.filter { job ->
            if (onlyOrca && !job.isOrcaLikely) return@filter false
            when (filterMode) {
                JobFilterMode.ALL -> true
                JobFilterMode.ACTIVE -> !job.state.isTerminal
                JobFilterMode.FAILED -> job.state.isFailure
                JobFilterMode.FINISHED -> job.state.isTerminal
                JobFilterMode.LIVE_ONLY -> !job.historical
                JobFilterMode.HISTORY_ONLY -> job.historical
            }
        }
    }

    fun extractSubmittedJobId(kind: SchedulerKind, response: String): String {
        for (raw in response.trim().lines().reversed()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val m = when (kind) {
                SchedulerKind.SLURM -> Regex("(?:Submitted batch job )?(\\d+)").find(line)
                SchedulerKind.LSF -> Regex("Job <(\\d+)>").find(line)
                else -> Regex("([A-Za-z0-9][A-Za-z0-9_.\\[\\]-]{0,63})").find(line)
            }
            if (m != null) return m.groupValues[1]
        }
        throw IllegalStateException("未识别调度器返回的作业号，请先在队列中核对。")
    }
}
