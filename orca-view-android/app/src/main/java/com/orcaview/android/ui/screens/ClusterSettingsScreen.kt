package com.orcaview.android.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.res.painterResource
import com.orcaview.android.R
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orcaview.android.core.AppLanguage
import com.orcaview.android.core.LocalIsEnglish
import com.orcaview.android.core.tr
import com.orcaview.android.core.trText
import com.orcaview.android.ssh.HostKeyPrompt
import com.orcaview.android.ssh.HostKeyVerificationRequiredException
import com.orcaview.android.ssh.KnownHostsStore
import com.orcaview.android.ssh.SchedulerKind
import com.orcaview.android.ssh.SshAuthMode
import com.orcaview.android.ssh.SshClient
import com.orcaview.android.ssh.SshProfile
import com.orcaview.android.ui.theme.OrcaColors
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun ClusterSettingsScreen(
    profiles: List<SshProfile>,
    activeProfileId: String,
    appLanguage: AppLanguage,
    onChangeLanguage: (AppLanguage) -> Unit,
    knownHostsFile: File,
    trustedHostsCount: Int,
    onSelectProfile: (String) -> Unit,
    onAddProfile: () -> Unit,
    onDeleteProfile: (String) -> Unit,
    onSaveProfile: (SshProfile) -> Unit,
    onClearTrustedHosts: () -> Unit,
    onHostKeyTrusted: () -> Unit,
    onPickPrivateKeyFile: ((String) -> Unit) -> Unit,
) {
    val isEn = LocalIsEnglish.current
    val initialProfile = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.firstOrNull() ?: SshProfile()

    var siteName by remember(initialProfile) { mutableStateOf(initialProfile.name) }
    var host by remember(initialProfile) { mutableStateOf(initialProfile.host) }
    var portStr by remember(initialProfile) { mutableStateOf(initialProfile.port.toString()) }
    var user by remember(initialProfile) { mutableStateOf(initialProfile.username) }
    var authMode by remember(initialProfile) { mutableStateOf(initialProfile.authMode) }
    var password by remember(initialProfile) { mutableStateOf(initialProfile.password) }
    var privateKeyPem by remember(initialProfile) { mutableStateOf(initialProfile.privateKeyPem) }
    var passphrase by remember(initialProfile) { mutableStateOf(initialProfile.passphrase) }
    var jumpHost by remember(initialProfile) { mutableStateOf(initialProfile.jumpHost) }
    var jumpPortStr by remember(initialProfile) { mutableStateOf(initialProfile.jumpPort.toString()) }
    var jumpUser by remember(initialProfile) { mutableStateOf(initialProfile.jumpUser) }
    var scheduler by remember(initialProfile) { mutableStateOf(initialProfile.scheduler) }
    var workdir by remember(initialProfile) { mutableStateOf(initialProfile.workdir) }
    var orcaPath by remember(initialProfile) { mutableStateOf(initialProfile.orcaRemotePath) }
    var partition by remember(initialProfile) { mutableStateOf(initialProfile.partition) }
    var walltime by remember(initialProfile) { mutableStateOf(initialProfile.walltime) }
    var pollInterval by remember(initialProfile) { mutableStateOf(initialProfile.pollIntervalSec) }
    var customQueryCmd by remember(initialProfile) { mutableStateOf(initialProfile.customQueryCmd) }
    var customHistoryCmd by remember(initialProfile) { mutableStateOf(initialProfile.customHistoryCmd) }
    var customSubmitCmd by remember(initialProfile) { mutableStateOf(initialProfile.customSubmitCmd) }

    var feedback by remember(initialProfile.id) { mutableStateOf("") }
    var feedbackOk by remember(initialProfile.id) { mutableStateOf<Boolean?>(null) }
    var testing by remember { mutableStateOf(false) }
    var testHostKeyPrompt by remember { mutableStateOf<HostKeyPrompt?>(null) }
    var showLegalDialog by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun buildCurrentProfile(): SshProfile = initialProfile.copy(
        name = siteName.trim().ifEmpty { host.trim().ifEmpty { trText(isEn, "默认超算站点", "Default Cluster") } },
        host = host.trim(),
        port = (portStr.toIntOrNull() ?: 22).coerceIn(1, 65535),
        username = user.trim(),
        authMode = authMode,
        password = password,
        privateKeyPem = privateKeyPem,
        passphrase = passphrase,
        jumpHost = jumpHost.trim(),
        jumpPort = (jumpPortStr.toIntOrNull() ?: 22).coerceIn(1, 65535),
        jumpUser = jumpUser.trim(),
        scheduler = scheduler,
        workdir = workdir.trim().ifEmpty { "~/OrcaView" },
        orcaRemotePath = orcaPath.trim().ifEmpty { "/opt/orca/orca" },
        partition = partition.trim(),
        walltime = walltime.trim().ifEmpty { "24:00:00" },
        pollIntervalSec = pollInterval,
        customQueryCmd = customQueryCmd.trim(),
        customHistoryCmd = customHistoryCmd.trim(),
        customSubmitCmd = customSubmitCmd.trim(),
    )

    fun runConnectionTest(profileToTest: SshProfile) {
        testing = true
        feedback = trText(isEn, "正在测试 SFTP 连接与主机指纹…", "Testing SFTP connection & host fingerprint…")
        feedbackOk = null
        scope.launch {
            val c = SshClient(profileToTest, knownHostsFile)
            val res = c.testConnection()
            c.close()
            testing = false
            res.onSuccess {
                feedback = it
                feedbackOk = true
            }.onFailure { err ->
                val hk = err as? HostKeyVerificationRequiredException
                if (hk != null) {
                    testHostKeyPrompt = hk.prompt
                    feedback = trText(isEn, "请先确认 SSH 主机指纹。", "Please verify SSH host fingerprint.")
                    feedbackOk = null
                } else {
                    feedback = trText(isEn, "连接失败：${err.message ?: "请检查网络/凭据"}", "Connection failed: ${err.message ?: "Check host/credentials"}")
                    feedbackOk = false
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OrcaColors.CanvasBg)
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 语言切换卡片（即时生效、不丢当前编辑/标签状态）
        SettingsCard(tr("界面语言 / Language", "Language / 界面语言")) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppLanguage.entries.forEach { lang ->
                    FilterChip(
                        selected = appLanguage == lang,
                        onClick = { onChangeLanguage(lang) },
                        label = { Text(if (isEn) lang.labelEn else lang.labelZh, fontSize = 12.sp) },
                    )
                }
            }
        }

        // 多站点管理切换
        SettingsCard(tr("多站点超算管理（Keystore AES-GCM 本机加密）", "HPC Cluster Profiles (Keystore AES-GCM Encrypted)")) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                profiles.forEach { prof ->
                    FilterChip(
                        selected = prof.id == initialProfile.id,
                        onClick = { onSelectProfile(prof.id) },
                        label = { Text(prof.name.ifBlank { prof.host.ifBlank { tr("未命名站点", "Unnamed") } }, fontSize = 12.sp) },
                    )
                }
                OutlinedButton(onClick = onAddProfile) {
                    Text(tr("+ 新建站点", "+ New Site"), fontSize = 12.sp)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = siteName,
                    onValueChange = { siteName = it },
                    label = { Text(tr("站点名称（如：校内超算 / 国家超算）", "Profile Name (e.g. University HPC)")) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                if (profiles.size > 1) {
                    OutlinedButton(onClick = { onDeleteProfile(initialProfile.id) }) {
                        Text(tr("删除", "Delete"), fontSize = 12.sp, color = OrcaColors.Crimson)
                    }
                }
            }
        }

        // SSH 连接信息
        SettingsCard(tr("超算登录节点（SSH）", "SSH Login Node")) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text(tr("主机地址 / IP", "Hostname / IP")) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = portStr,
                    onValueChange = { portStr = it },
                    label = { Text(tr("端口", "Port")) },
                    singleLine = true,
                    modifier = Modifier.weight(0.36f),
                )
            }
            OutlinedTextField(
                value = user,
                onValueChange = { user = it },
                label = { Text(tr("用户名", "Username")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SshAuthMode.entries.forEach { mode ->
                    val lbl = when (mode) {
                        SshAuthMode.PASSWORD -> tr("密码认证", "Password")
                        SshAuthMode.PRIVATE_KEY -> tr("私钥文件", "Private Key")
                    }
                    FilterChip(
                        selected = authMode == mode,
                        onClick = { authMode = mode },
                        label = { Text(lbl, fontSize = 12.sp) },
                    )
                }
            }
            if (authMode == SshAuthMode.PASSWORD) {
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(tr("登录密码（本机加密存储）", "Password (stored encrypted locally)")) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        onPickPrivateKeyFile { content ->
                            privateKeyPem = content
                            feedback = trText(isEn, "已载入私钥内容（${content.length} 字符）", "Private key loaded (${content.length} chars)")
                            feedbackOk = true
                        }
                    }) {
                        Text(tr("从手机导入私钥文件", "Import Private Key File"))
                    }
                    if (privateKeyPem.isNotBlank()) {
                        Text(tr("已导入私钥", "Key Loaded"), color = OrcaColors.Emerald, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
                    }
                }
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text(tr("私钥口令（无口令可留空）", "Key Passphrase (optional)")) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // 跳板机
        SettingsCard(tr("跳板机 / 堡垒机（可选，直连留空）", "Jump Host / Bastion (optional)")) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = jumpHost,
                    onValueChange = { jumpHost = it },
                    label = { Text(tr("跳板机地址", "Jump Host")) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = jumpPortStr,
                    onValueChange = { jumpPortStr = it },
                    label = { Text(tr("端口", "Port")) },
                    singleLine = true,
                    modifier = Modifier.weight(0.36f),
                )
            }
            OutlinedTextField(
                value = jumpUser,
                onValueChange = { jumpUser = it },
                label = { Text(tr("跳板机用户名（留空同上）", "Jump User (optional)")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // 调度系统与远程提交配置
        SettingsCard(tr("调度系统与远程 ORCA 路径", "Scheduler & Remote ORCA Path")) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SchedulerKind.entries.forEach { kind ->
                    val lbl = when (kind) {
                        SchedulerKind.SFTP_ONLY -> tr("仅 SFTP 监控", "SFTP Only")
                        SchedulerKind.CUSTOM -> tr("自定义命令", "Custom")
                        else -> kind.label
                    }
                    FilterChip(
                        selected = scheduler == kind,
                        onClick = { scheduler = kind },
                        label = { Text(lbl, fontSize = 12.sp) },
                    )
                }
            }
            if (scheduler == SchedulerKind.CUSTOM) {
                OutlinedTextField(
                    value = customQueryCmd,
                    onValueChange = { customQueryCmd = it },
                    label = { Text(tr("自定义实时队列查询命令（竖线分隔）", "Custom Live Queue Command (pipe-delimited)")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = customHistoryCmd,
                    onValueChange = { customHistoryCmd = it },
                    label = { Text(tr("自定义历史作业查询命令（可选）", "Custom History Command (optional)")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = customSubmitCmd,
                    onValueChange = { customSubmitCmd = it },
                    label = { Text(tr("自定义提交命令（如 sbatch submit.sh）", "Custom Submit Command")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            OutlinedTextField(
                value = workdir,
                onValueChange = { workdir = it },
                label = { Text(tr("远程工作目录", "Remote Working Directory")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = orcaPath,
                onValueChange = { orcaPath = it },
                label = { Text(tr("集群 ORCA 绝对路径", "Remote ORCA Executable Path")) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = partition,
                    onValueChange = { partition = it },
                    label = { Text(tr("分区 / 队列（可选）", "Partition / Queue")) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = walltime,
                    onValueChange = { walltime = it },
                    label = { Text(tr("时限", "Walltime")) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(tr("默认输出文件同步延迟（省电省流量）", "Default Output Sync Poll Interval"), fontSize = 12.sp, color = OrcaColors.TextSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(3, 5, 10, 30).forEach { s ->
                    FilterChip(
                        selected = pollInterval == s,
                        onClick = { pollInterval = s },
                        label = { Text(tr("${s} 秒", "${s}s"), fontSize = 12.sp) },
                    )
                }
            }
        }

        // SSH TOFU 主机指纹
        SettingsCard(tr("SSH 主机指纹校验（TOFU 安全机制）", "SSH Host Key Verification (TOFU)")) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    tr(
                        "已信任主机数：$trustedHostsCount（首次连接或指纹变更将弹窗核对）",
                        "Trusted hosts: $trustedHostsCount (prompts on first connect or key change)",
                    ),
                    fontSize = 12.sp,
                    color = OrcaColors.TextSecondary,
                    modifier = Modifier.weight(1f),
                )
                if (trustedHostsCount > 0) {
                    TextButton(onClick = {
                        onClearTrustedHosts()
                        feedback = trText(isEn, "已清空已信任 SSH 主机指纹记录。", "Cleared trusted SSH host keys.")
                        feedbackOk = true
                    }) {
                        Text(tr("清空", "Clear"), fontSize = 12.sp, color = OrcaColors.Crimson)
                    }
                }
            }
        }

        if (feedback.isNotEmpty()) {
            val col = when (feedbackOk) {
                true -> OrcaColors.Emerald
                false -> OrcaColors.Crimson
                null -> OrcaColors.TextSecondary
            }
            Text(feedback, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = col)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = {
                    val p = buildCurrentProfile()
                    if (!p.isConfigured) {
                        feedback = trText(isEn, "请先填写主机地址与用户名。", "Please enter hostname and username first.")
                        feedbackOk = false
                        return@OutlinedButton
                    }
                    runConnectionTest(p)
                },
                enabled = !testing,
                modifier = Modifier.weight(1f),
            ) {
                Text(if (testing) tr("连接中…", "Testing…") else tr("测试连接", "Test SSH"))
            }
            Button(
                onClick = {
                    val p = buildCurrentProfile()
                    onSaveProfile(p)
                    feedback = trText(isEn, "已保存站点「${p.name}」。", "Saved profile \"${p.name}\".")
                    feedbackOk = true
                },
                modifier = Modifier.weight(1f),
            ) {
                Text(tr("保存站点", "Save Profile"))
            }
        }

        // 关于、隐私声明与开源许可（应用商店合规必备）
        SettingsCard(tr("关于 OrcaView、隐私声明与开源许可", "About, Privacy Policy & Open Source Licenses")) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Image(
                    painter = painterResource(id = R.drawable.orcaview_logo),
                    contentDescription = "OrcaView Logo",
                    modifier = Modifier.size(44.dp),
                )
                Text(
                    tr(
                        "OrcaView Android v1.1.3（安卓首个公开版本）· 纯原生离线解析与超算 SSH 伴侣。所有分子文件与 SSH 凭据仅保存在本机（Android Keystore AES-GCM 加密），无任何云端数据收集或遥测。",
                        "OrcaView Android v1.1.3 (initial Android release) · Native offline quantum-chemistry viewer & HPC SSH companion. All molecular files and SSH credentials stay on-device (Android Keystore AES-GCM encrypted) with zero telemetry.",
                    ),
                    fontSize = 11.5.sp,
                    color = OrcaColors.TextSecondary,
                    modifier = Modifier.weight(1f),
                )
            }
            OutlinedButton(onClick = { showLegalDialog = true }) {
                Text(tr("查看完整隐私声明与第三方许可", "View Privacy Policy & Licenses"), fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(16.dp))
    }

    val hk = testHostKeyPrompt
    if (hk != null) {
        AlertDialog(
            onDismissRequest = { testHostKeyPrompt = null },
            title = {
                Text(
                    if (hk.isMismatch) tr("警告：主机指纹已变更", "Warning: Host Key Changed") else tr("信任 SSH 主机指纹", "Trust SSH Host Key"),
                    color = if (hk.isMismatch) OrcaColors.Crimson else OrcaColors.TextPrimary,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${hk.host}:${hk.port} (${hk.keyType})", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    Text(hk.fingerprintSha256, fontFamily = FontFamily.Monospace, fontSize = 11.5.sp)
                    if (hk.isMismatch && hk.previousFingerprint.isNotEmpty()) {
                        Text("${tr("旧指纹", "Previous")}: ${hk.previousFingerprint}", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = OrcaColors.Crimson)
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { testHostKeyPrompt = null }) { Text(tr("取消", "Cancel")) }
            },
            confirmButton = {
                TextButton(onClick = {
                    KnownHostsStore.trustHostKey(knownHostsFile, hk)
                    onHostKeyTrusted()
                    testHostKeyPrompt = null
                    runConnectionTest(buildCurrentProfile())
                }) {
                    Text(tr("信任并重试", "Trust & Retry"))
                }
            },
        )
    }

    if (showLegalDialog) {
        AlertDialog(
            onDismissRequest = { showLegalDialog = false },
            title = { Text(tr("隐私声明与开源许可", "Privacy Policy & Licenses"), fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(tr("【隐私声明】", "[Privacy Policy]"), fontWeight = FontWeight.Bold, fontSize = 13.sp, color = OrcaColors.Cobalt)
                    Text(
                        tr(
                            "1. 本应用不包含广告、统计 SDK 或云端账户系统，不上传任何分子结构、计算日志或个人信息。\n" +
                                "2. 用户填写的 SSH 主机、密码与私钥仅用于您主动发起的直连/跳板机 SSH 会话，并通过 Android Keystore AES-256-GCM 加密保存在应用私有目录。\n" +
                                "3. 文件读取仅通过系统 Storage Access Framework (SAF) 访问您明确选择的文档；通知权限仅用于超算作业后台同步状态与完成/异常提醒。",
                            "1. OrcaView contains no ads, analytics SDKs, or cloud accounts, and never uploads molecular data or credentials.\n" +
                                "2. SSH hosts, passwords, and private keys are used exclusively for user-initiated SSH/SFTP sessions and stored locally with Android Keystore AES-256-GCM encryption.\n" +
                                "3. File access uses Android Storage Access Framework (SAF) strictly for user-selected files; notifications are used solely for HPC monitoring status and job alerts.",
                        ),
                        fontSize = 12.sp,
                        color = OrcaColors.TextSecondary,
                    )
                    Text(tr("【开源许可与第三方声明】", "[Open Source Licenses]"), fontWeight = FontWeight.Bold, fontSize = 13.sp, color = OrcaColors.Cobalt)
                    Text(
                        "• OrcaView: MIT License\n" +
                            "• JSch (com.github.mwiede:jsch): BSD-3-Clause License\n" +
                            "• AndroidX / Jetpack Compose / Kotlin Coroutines: Apache License 2.0\n" +
                            "• ORCA is a registered trademark of Max-Planck-Institut für Kohlenforschung. OrcaView is an independent visualization & workflow tool.",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = OrcaColors.TextPrimary,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showLegalDialog = false }) { Text(tr("关闭", "Close")) }
            },
        )
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = OrcaColors.CardSurface,
        border = BorderStroke(1.dp, OrcaColors.Border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = OrcaColors.TextPrimary)
            content()
        }
    }
}
