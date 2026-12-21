package com.orcaview.android.ssh

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 多站点超算配置持久化与凭据加密存储：
 * - 支持多套命名站点（如「校内超算」「国家超算」「课题组服务器」），JSON 序列化零外部依赖；
 * - 优先使用 Android Keystore AES-256-GCM 对密码、私钥 PEM 与口令加密保存；
 *   在模拟测试或无 Keystore 环境自动降级为可逆明文封装（前缀标注，绝不崩溃）；
 * - 自动兼容并迁移旧版单站点配置。
 */
data class ClusterStoreSnapshot(
    val profiles: List<SshProfile>,
    val activeProfileId: String,
) {
    val activeProfile: SshProfile
        get() = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.firstOrNull() ?: SshProfile()
}

object ClusterProfileStore {
    private const val KEY_PROFILES_JSON = "cluster_profiles_v2_json"
    private const val KEY_ACTIVE_ID = "cluster_active_profile_id"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "orcaview_cluster_secret_v1"
    private const val ENC_PREFIX = "ENC_GCM_V1:"

    fun load(prefs: SharedPreferences): ClusterStoreSnapshot {
        val raw = prefs.getString(KEY_PROFILES_JSON, null)
        if (!raw.isNullOrBlank()) {
            val parsed = runCatching { decodeProfilesJson(raw) }.getOrNull()
            if (!parsed.isNullOrEmpty()) {
                val activeId = prefs.getString(KEY_ACTIVE_ID, null)
                    ?.takeIf { id -> parsed.any { it.id == id } }
                    ?: parsed.first().id
                return ClusterStoreSnapshot(parsed, activeId)
            }
        }
        // 自动迁移旧版单站点 SharedPreferences
        val legacyHost = prefs.getString("host", "") ?: ""
        val legacyUser = prefs.getString("username", "") ?: ""
        val initial = if (legacyHost.isNotBlank() || legacyUser.isNotBlank()) {
            SshProfile(
                id = "default",
                name = legacyHost.ifBlank { "默认超算站点" },
                host = legacyHost,
                port = prefs.getInt("port", 22),
                username = legacyUser,
                authMode = runCatching { SshAuthMode.valueOf(prefs.getString("authMode", "PASSWORD")!!) }
                    .getOrDefault(SshAuthMode.PASSWORD),
                password = prefs.getString("password", "") ?: "",
                privateKeyPem = prefs.getString("privateKeyPem", "") ?: "",
                passphrase = prefs.getString("passphrase", "") ?: "",
                jumpHost = prefs.getString("jumpHost", "") ?: "",
                jumpPort = prefs.getInt("jumpPort", 22),
                jumpUser = prefs.getString("jumpUser", "") ?: "",
                scheduler = runCatching { SchedulerKind.valueOf(prefs.getString("scheduler", "SLURM")!!) }
                    .getOrDefault(SchedulerKind.SLURM),
                workdir = prefs.getString("workdir", "~/OrcaView") ?: "~/OrcaView",
                orcaRemotePath = prefs.getString("orcaRemotePath", "/opt/orca/orca") ?: "/opt/orca/orca",
                partition = prefs.getString("partition", "") ?: "",
                walltime = prefs.getString("walltime", "24:00:00") ?: "24:00:00",
                pollIntervalSec = prefs.getInt("pollIntervalSec", 5),
            )
        } else {
            SshProfile()
        }
        return ClusterStoreSnapshot(listOf(initial), initial.id)
    }

    fun save(prefs: SharedPreferences, snapshot: ClusterStoreSnapshot) {
        val list = snapshot.profiles.ifEmpty { listOf(SshProfile()) }
        val activeId = snapshot.activeProfileId.takeIf { id -> list.any { it.id == id } } ?: list.first().id
        val encoded = encodeProfilesJson(list)
        prefs.edit()
            .putString(KEY_PROFILES_JSON, encoded)
            .putString(KEY_ACTIVE_ID, activeId)
            .apply()
    }

    fun newEmptyProfile(indexHint: Int): SshProfile = SshProfile(
        id = "site_" + UUID.randomUUID().toString().replace("-", "").take(8),
        name = "超算站点 $indexHint",
    )

    fun encodeProfilesJson(profiles: List<SshProfile>, encryptSecrets: Boolean = true): String {
        val arr = JSONArray()
        for (p in profiles) {
            val obj = JSONObject()
            obj.put("id", p.id)
            obj.put("name", p.name)
            obj.put("host", p.host)
            obj.put("port", p.port)
            obj.put("username", p.username)
            obj.put("authMode", p.authMode.name)
            obj.put("password", if (encryptSecrets) protectSecret(p.password) else p.password)
            obj.put("privateKeyPem", if (encryptSecrets) protectSecret(p.privateKeyPem) else p.privateKeyPem)
            obj.put("passphrase", if (encryptSecrets) protectSecret(p.passphrase) else p.passphrase)
            obj.put("jumpHost", p.jumpHost)
            obj.put("jumpPort", p.jumpPort)
            obj.put("jumpUser", p.jumpUser)
            obj.put("scheduler", p.scheduler.name)
            obj.put("workdir", p.workdir)
            obj.put("orcaRemotePath", p.orcaRemotePath)
            obj.put("partition", p.partition)
            obj.put("walltime", p.walltime)
            obj.put("pollIntervalSec", p.pollIntervalSec)
            obj.put("customQueryCmd", p.customQueryCmd)
            obj.put("customHistoryCmd", p.customHistoryCmd)
            obj.put("customSubmitCmd", p.customSubmitCmd)
            obj.put("customScriptTemplate", p.customScriptTemplate)
            arr.put(obj)
        }
        return arr.toString()
    }

    fun decodeProfilesJson(raw: String): List<SshProfile> {
        val arr = JSONArray(raw)
        val out = mutableListOf<SshProfile>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").ifBlank { "site_$i" }
            val host = o.optString("host", "")
            out.add(
                SshProfile(
                    id = id,
                    name = o.optString("name").ifBlank { host.ifBlank { "默认超算站点" } },
                    host = host,
                    port = o.optInt("port", 22).coerceIn(1, 65535),
                    username = o.optString("username", ""),
                    authMode = runCatching { SshAuthMode.valueOf(o.optString("authMode", "PASSWORD")) }
                        .getOrDefault(SshAuthMode.PASSWORD),
                    password = unprotectSecret(o.optString("password", "")),
                    privateKeyPem = unprotectSecret(o.optString("privateKeyPem", "")),
                    passphrase = unprotectSecret(o.optString("passphrase", "")),
                    jumpHost = o.optString("jumpHost", ""),
                    jumpPort = o.optInt("jumpPort", 22).coerceIn(1, 65535),
                    jumpUser = o.optString("jumpUser", ""),
                    scheduler = runCatching { SchedulerKind.valueOf(o.optString("scheduler", "SLURM")) }
                        .getOrDefault(SchedulerKind.SLURM),
                    workdir = o.optString("workdir", "~/OrcaView").ifBlank { "~/OrcaView" },
                    orcaRemotePath = o.optString("orcaRemotePath", "/opt/orca/orca").ifBlank { "/opt/orca/orca" },
                    partition = o.optString("partition", ""),
                    walltime = o.optString("walltime", "24:00:00").ifBlank { "24:00:00" },
                    pollIntervalSec = o.optInt("pollIntervalSec", 5).coerceIn(3, 60),
                    customQueryCmd = o.optString("customQueryCmd", ""),
                    customHistoryCmd = o.optString("customHistoryCmd", ""),
                    customSubmitCmd = o.optString("customSubmitCmd", ""),
                    customScriptTemplate = o.optString("customScriptTemplate", ""),
                )
            )
        }
        return out
    }

    private fun getOrCreateKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey) ?: run {
            val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            kg.init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            kg.generateKey()
        }
    }.getOrNull()

    private fun protectSecret(plain: String): String {
        if (plain.isEmpty()) return ""
        val key = getOrCreateKey() ?: return plain
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val packed = ByteArray(1 + iv.size + ct.size)
            packed[0] = iv.size.toByte()
            System.arraycopy(iv, 0, packed, 1, iv.size)
            System.arraycopy(ct, 0, packed, 1 + iv.size, ct.size)
            ENC_PREFIX + Base64.encodeToString(packed, Base64.NO_WRAP)
        }.getOrDefault(plain)
    }

    private fun unprotectSecret(stored: String): String {
        if (!stored.startsWith(ENC_PREFIX)) return stored
        val key = getOrCreateKey() ?: return ""
        return runCatching {
            val packed = Base64.decode(stored.removePrefix(ENC_PREFIX), Base64.NO_WRAP)
            val ivLen = packed[0].toInt() and 0xFF
            val iv = packed.copyOfRange(1, 1 + ivLen)
            val ct = packed.copyOfRange(1 + ivLen, packed.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.doFinal(ct).toString(Charsets.UTF_8)
        }.getOrDefault("")
    }
}
