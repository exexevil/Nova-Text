package com.example.data.backup

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.example.data.local.ConversationMetaEntity
import com.example.data.local.DraftEntity
import com.example.data.local.LocalBlockedEntity
import com.example.data.local.NovaDatabase
import com.example.data.local.SettingsRepository
import com.example.data.local.StarredMessageEntity
import com.example.domain.model.NovaSettings
import com.example.domain.model.ThemeMode
import com.example.util.SafeLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

sealed class BackupOperationResult {
    data class ExportSuccess(
        val starredCount: Int,
        val metaCount: Int,
        val draftCount: Int,
        val blockedCount: Int
    ) : BackupOperationResult()

    data class ImportSuccess(
        val starredCount: Int,
        val metaCount: Int,
        val draftCount: Int,
        val blockedCount: Int
    ) : BackupOperationResult()

    data class Error(val message: String) : BackupOperationResult()
}

/**
 * Passphrase-protected local backup & restore for NOVA app-owned metadata:
 * settings, pinned/archived threads, starred messages, drafts, and locally blocked numbers.
 *
 * Uses AES-256-GCM authenticated encryption + RFC 2898 PBKDF2-HMAC-SHA256 implemented directly
 * via `Mac("HmacSHA256")` so key derivation is guaranteed across Android API 24–37+.
 *
 * System SMS/MMS threads remain stored in Android's Telephony Provider.
 */
class EncryptedBackupManager(
    private val context: Context,
    private val database: NovaDatabase,
    private val settingsRepository: SettingsRepository
) {
    companion object {
        private const val TAG = "EncryptedBackup"
        private val MAGIC_HEADER = byteArrayOf('N'.code.toByte(), 'O'.code.toByte(), 'V'.code.toByte(), 'A'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte(), 0x01)
        private const val SALT_BYTES = 16
        private const val IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val PBKDF2_ITERATIONS = 100_000
        private const val KEY_BYTES = 32
        private const val SCHEMA_VERSION = 1
    }

    suspend fun exportToUri(uri: Uri, passphrase: String): BackupOperationResult = withContext(Dispatchers.IO) {
        if (passphrase.length < 4) {
            return@withContext BackupOperationResult.Error("Passphrase must be at least 4 characters")
        }
        try {
            val payloadBytes = serializeBackupPayload()
            val encrypted = encryptPayload(payloadBytes.first, passphrase.toCharArray())
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(encrypted)
                out.flush()
            } ?: return@withContext BackupOperationResult.Error("Could not open backup destination")
            BackupOperationResult.ExportSuccess(
                starredCount = payloadBytes.second.starred,
                metaCount = payloadBytes.second.meta,
                draftCount = payloadBytes.second.drafts,
                blockedCount = payloadBytes.second.blocked
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "Encrypted backup export failed", t)
            BackupOperationResult.Error(t.localizedMessage ?: "Failed exporting encrypted backup")
        }
    }

    suspend fun importFromUri(uri: Uri, passphrase: String): BackupOperationResult = withContext(Dispatchers.IO) {
        if (passphrase.isEmpty()) {
            return@withContext BackupOperationResult.Error("Enter your backup passphrase")
        }
        try {
            val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return@withContext BackupOperationResult.Error("Could not open selected backup file")
            val decrypted = decryptPayload(rawBytes, passphrase.toCharArray())
            val counts = applyBackupJson(String(decrypted, StandardCharsets.UTF_8))
            BackupOperationResult.ImportSuccess(
                starredCount = counts.starred,
                metaCount = counts.meta,
                draftCount = counts.drafts,
                blockedCount = counts.blocked
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: AEADBadTagException) {
            BackupOperationResult.Error("Wrong passphrase or corrupted backup file")
        } catch (iae: IllegalArgumentException) {
            BackupOperationResult.Error(iae.localizedMessage ?: "Invalid backup file")
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "Encrypted backup restore failed", t)
            BackupOperationResult.Error(t.localizedMessage ?: "Failed restoring backup")
        }
    }

    private data class BackupCounts(
        val starred: Int,
        val meta: Int,
        val drafts: Int,
        val blocked: Int
    )

    private suspend fun serializeBackupPayload(): Pair<ByteArray, BackupCounts> {
        val settings = settingsRepository.current()
        val metas = database.conversationMetaDao().getAll()
        val starred = database.starredMessageDao().getAll()
        val drafts = database.draftDao().getAll()
        val blocked = database.localBlockedDao().getAll()

        val root = JSONObject().apply {
            put("schemaVersion", SCHEMA_VERSION)
            put("exportedAtMs", System.currentTimeMillis())
            put("settings", JSONObject().apply {
                put("themeMode", settings.themeMode.name)
                put("otpDetectorEnabled", settings.otpDetectorEnabled)
                put("otpNotificationActionsEnabled", settings.otpNotificationActionsEnabled)
                put("hideOtpOnLockScreen", settings.hideOtpOnLockScreen)
                put("strictOtpMode", settings.strictOtpMode)
                put("notificationsEnabled", settings.notificationsEnabled)
                put("showMessagePreviews", settings.showMessagePreviews)
                put("vibrationEnabled", settings.vibrationEnabled)
                put("deliveryReportsEnabled", settings.deliveryReportsEnabled)
                put("autoSaveDraftsEnabled", settings.autoSaveDraftsEnabled)
                put("preferredSimSubId", settings.preferredSimSubId)
                put("smartCategoriesEnabled", settings.smartCategoriesEnabled)
                put("appLockEnabled", settings.appLockEnabled)
            })
            put("conversationMeta", JSONArray().apply {
                metas.forEach { m ->
                    put(JSONObject().apply {
                        put("threadId", m.threadId)
                        put("isPinned", m.isPinned)
                        put("pinnedAt", m.pinnedAt)
                        put("isArchived", m.isArchived)
                        put("preferredSimSubId", m.preferredSimSubId ?: JSONObject.NULL)
                        put("forceUnread", m.forceUnread)
                    })
                }
            })
            put("starredMessages", JSONArray().apply {
                starred.forEach { s ->
                    put(JSONObject().apply {
                        put("compositeKey", s.compositeKey)
                        put("threadId", s.threadId)
                        put("messageId", s.messageId)
                        put("isMms", s.isMms)
                        put("starredAt", s.starredAt)
                    })
                }
            })
            put("drafts", JSONArray().apply {
                drafts.forEach { d ->
                    put(JSONObject().apply {
                        put("threadId", d.threadId)
                        put("recipientAddress", d.recipientAddress)
                        put("body", d.body)
                        put("updatedAt", d.updatedAt)
                    })
                }
            })
            put("localBlocked", JSONArray().apply {
                blocked.forEach { b ->
                    put(JSONObject().apply {
                        put("normalizedNumber", b.normalizedNumber)
                        put("displayNumber", b.displayNumber)
                        put("blockedAt", b.blockedAt)
                    })
                }
            })
        }

        val jsonBytes = root.toString().toByteArray(StandardCharsets.UTF_8)
        return jsonBytes to BackupCounts(
            starred = starred.size,
            meta = metas.size,
            drafts = drafts.size,
            blocked = blocked.size
        )
    }

    private suspend fun applyBackupJson(jsonStr: String): BackupCounts {
        val root = JSONObject(jsonStr)
        val version = root.optInt("schemaVersion", -1)
        require(version == SCHEMA_VERSION) { "Unsupported backup schema version" }

        val settingsObj = root.optJSONObject("settings")
        if (settingsObj != null) {
            val current = settingsRepository.current()
            val theme = runCatching { ThemeMode.valueOf(settingsObj.optString("themeMode", current.themeMode.name)) }
                .getOrDefault(current.themeMode)
            settingsRepository.restoreFromSettings(
                NovaSettings(
                    themeMode = theme,
                    otpDetectorEnabled = settingsObj.optBoolean("otpDetectorEnabled", current.otpDetectorEnabled),
                    otpNotificationActionsEnabled = settingsObj.optBoolean("otpNotificationActionsEnabled", current.otpNotificationActionsEnabled),
                    hideOtpOnLockScreen = settingsObj.optBoolean("hideOtpOnLockScreen", current.hideOtpOnLockScreen),
                    strictOtpMode = settingsObj.optBoolean("strictOtpMode", current.strictOtpMode),
                    notificationsEnabled = settingsObj.optBoolean("notificationsEnabled", current.notificationsEnabled),
                    showMessagePreviews = settingsObj.optBoolean("showMessagePreviews", current.showMessagePreviews),
                    vibrationEnabled = settingsObj.optBoolean("vibrationEnabled", current.vibrationEnabled),
                    deliveryReportsEnabled = settingsObj.optBoolean("deliveryReportsEnabled", current.deliveryReportsEnabled),
                    autoSaveDraftsEnabled = settingsObj.optBoolean("autoSaveDraftsEnabled", current.autoSaveDraftsEnabled),
                    preferredSimSubId = settingsObj.optInt("preferredSimSubId", current.preferredSimSubId),
                    defaultSmsOnboardingPresented = current.defaultSmsOnboardingPresented,
                    smartCategoriesEnabled = settingsObj.optBoolean("smartCategoriesEnabled", current.smartCategoriesEnabled),
                    appLockEnabled = current.appLockEnabled
                )
            )
        }

        val metas = mutableListOf<ConversationMetaEntity>()
        val metaArr = root.optJSONArray("conversationMeta")
        if (metaArr != null) {
            for (i in 0 until metaArr.length()) {
                val obj = metaArr.getJSONObject(i)
                val subVal = if (obj.isNull("preferredSimSubId")) null else obj.optInt("preferredSimSubId")
                metas.add(
                    ConversationMetaEntity(
                        threadId = obj.getLong("threadId"),
                        isPinned = obj.optBoolean("isPinned", false),
                        pinnedAt = obj.optLong("pinnedAt", 0L),
                        isArchived = obj.optBoolean("isArchived", false),
                        preferredSimSubId = subVal,
                        forceUnread = obj.optBoolean("forceUnread", false)
                    )
                )
            }
        }

        val starred = mutableListOf<StarredMessageEntity>()
        val starredArr = root.optJSONArray("starredMessages")
        if (starredArr != null) {
            for (i in 0 until starredArr.length()) {
                val obj = starredArr.getJSONObject(i)
                starred.add(
                    StarredMessageEntity(
                        compositeKey = obj.getString("compositeKey"),
                        threadId = obj.getLong("threadId"),
                        messageId = obj.getLong("messageId"),
                        isMms = obj.optBoolean("isMms", false),
                        starredAt = obj.optLong("starredAt", 0L)
                    )
                )
            }
        }

        val drafts = mutableListOf<DraftEntity>()
        val draftArr = root.optJSONArray("drafts")
        if (draftArr != null) {
            for (i in 0 until draftArr.length()) {
                val obj = draftArr.getJSONObject(i)
                drafts.add(
                    DraftEntity(
                        threadId = obj.getLong("threadId"),
                        recipientAddress = obj.optString("recipientAddress", ""),
                        body = obj.optString("body", ""),
                        updatedAt = obj.optLong("updatedAt", 0L)
                    )
                )
            }
        }

        val blocked = mutableListOf<LocalBlockedEntity>()
        val blockedArr = root.optJSONArray("localBlocked")
        if (blockedArr != null) {
            for (i in 0 until blockedArr.length()) {
                val obj = blockedArr.getJSONObject(i)
                blocked.add(
                    LocalBlockedEntity(
                        normalizedNumber = obj.getString("normalizedNumber"),
                        displayNumber = obj.optString("displayNumber", ""),
                        blockedAt = obj.optLong("blockedAt", 0L)
                    )
                )
            }
        }

        database.withTransaction {
            if (metas.isNotEmpty()) database.conversationMetaDao().upsertAll(metas)
            if (starred.isNotEmpty()) database.starredMessageDao().insertAll(starred)
            if (drafts.isNotEmpty()) database.draftDao().upsertAll(drafts)
            if (blocked.isNotEmpty()) database.localBlockedDao().insertAll(blocked)
        }

        return BackupCounts(
            starred = starred.size,
            meta = metas.size,
            drafts = drafts.size,
            blocked = blocked.size
        )
    }

    internal fun encryptPayload(
        plaintext: ByteArray,
        passphrase: CharArray,
        iterations: Int = PBKDF2_ITERATIONS
    ): ByteArray {
        val rng = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { rng.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { rng.nextBytes(it) }
        val keyBytes = derivePbkdf2HmacSha256(passphrase, salt, iterations, KEY_BYTES)
        val secretKey = SecretKeySpec(keyBytes, "AES")

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(MAGIC_HEADER)
        val ciphertext = cipher.doFinal(plaintext)

        val out = ByteArrayOutputStream(MAGIC_HEADER.size + 4 + SALT_BYTES + IV_BYTES + ciphertext.size)
        out.write(MAGIC_HEADER)
        out.write(ByteBuffer.allocate(4).putInt(iterations).array())
        out.write(salt)
        out.write(iv)
        out.write(ciphertext)
        return out.toByteArray()
    }

    internal fun decryptPayload(blob: ByteArray, passphrase: CharArray): ByteArray {
        val minSize = MAGIC_HEADER.size + 4 + SALT_BYTES + IV_BYTES + 16
        require(blob.size >= minSize) { "Backup file is too short or corrupted" }
        val header = blob.copyOfRange(0, MAGIC_HEADER.size)
        require(header.contentEquals(MAGIC_HEADER)) { "Not a valid NOVA encrypted backup file" }

        var offset = MAGIC_HEADER.size
        val iterations = ByteBuffer.wrap(blob, offset, 4).int
        require(iterations in 1_000..1_000_000) { "Invalid key derivation parameters" }
        offset += 4

        val salt = blob.copyOfRange(offset, offset + SALT_BYTES)
        offset += SALT_BYTES

        val iv = blob.copyOfRange(offset, offset + IV_BYTES)
        offset += IV_BYTES

        val ciphertext = blob.copyOfRange(offset, blob.size)
        val keyBytes = derivePbkdf2HmacSha256(passphrase, salt, iterations, KEY_BYTES)
        val secretKey = SecretKeySpec(keyBytes, "AES")

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(MAGIC_HEADER)
        return cipher.doFinal(ciphertext)
    }

    /**
     * Pure RFC 2898 PBKDF2-HMAC-SHA256 using `HmacSHA256` (supported since Android API 1+).
     * Avoids `SecretKeyFactory("PBKDF2WithHmacSHA256")` which requires Android API 26+.
     */
    internal fun derivePbkdf2HmacSha256(
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
        keyLengthBytes: Int
    ): ByteArray {
        val passwordBytes = StandardCharsets.UTF_8.encode(java.nio.CharBuffer.wrap(password)).let { buf ->
            ByteArray(buf.remaining()).also { buf.get(it) }
        }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(passwordBytes, "HmacSHA256"))

        val hLen = mac.macLength
        val blocks = (keyLengthBytes + hLen - 1) / hLen
        val derived = ByteArray(blocks * hLen)
        val intBlock = ByteArray(4)

        for (blockIndex in 1..blocks) {
            intBlock[0] = (blockIndex ushr 24).toByte()
            intBlock[1] = (blockIndex ushr 16).toByte()
            intBlock[2] = (blockIndex ushr 8).toByte()
            intBlock[3] = blockIndex.toByte()

            mac.reset()
            mac.update(salt)
            var u = mac.doFinal(intBlock)
            val t = u.copyOf()
            for (iter in 2..iterations) {
                u = mac.doFinal(u)
                for (j in t.indices) {
                    t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
                }
            }
            System.arraycopy(t, 0, derived, (blockIndex - 1) * hLen, hLen)
        }
        return derived.copyOf(keyLengthBytes)
    }
}
