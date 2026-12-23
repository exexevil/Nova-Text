package com.example.data.sms

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.BlockedNumberContract
import android.provider.Telephony
import androidx.core.net.toUri
import com.example.domain.model.BlockedEntry
import com.example.domain.model.Conversation
import com.example.domain.model.Message
import com.example.domain.model.MessageDirection
import com.example.domain.model.MessageStatus
import com.example.domain.model.MmsAttachment
import com.example.domain.model.SearchResult
import com.example.util.SafeLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext

/**
 * Typed change event emitted by the Telephony ContentObserver.
 * Used as an invalidation signal for incremental synchronization rather than full reloads.
 */
sealed class ProviderChangeEvent {
    data class ItemChanged(
        val isMms: Boolean,
        val messageId: Long,
        val isDelete: Boolean = false
    ) : ProviderChangeEvent()

    data class CollectionChanged(
        val isMms: Boolean,
        val isDelete: Boolean = false
    ) : ProviderChangeEvent()

    data object UnknownChange : ProviderChangeEvent()
}

data class SmsSyncBatch(
    val messages: List<Message>,
    val nextCursorDateMs: Long?,
    val nextCursorId: Long?,
    val hasMore: Boolean
)

data class MmsSyncBatch(
    val messages: List<Message>,
    val nextCursorDateSec: Long?,
    val nextCursorId: Long?,
    val hasMore: Boolean
)

/**
 * Authoritative SMS/MMS Provider data source.
 * Android Telephony Provider remains the source of truth; Room caches records persistently
 * for instant startup and minimal provider queries.
 */
class SmsProviderDataSource(
    private val context: Context,
    private val roleManager: SmsRoleManager,
    private val contactRepository: ContactRepository
) {
    companion object {
        private const val TAG = "SmsProviderDataSource"
    }

    private val resolver: ContentResolver get() = context.contentResolver

    private val conversationsUri: Uri = "content://mms-sms/conversations?simple=true".toUri()
    private val canonicalAddressUri: Uri = "content://mms-sms/canonical-addresses".toUri()

    private val smsProjection = arrayOf(
        Telephony.Sms._ID,
        Telephony.Sms.THREAD_ID,
        Telephony.Sms.ADDRESS,
        Telephony.Sms.BODY,
        Telephony.Sms.DATE,
        Telephony.Sms.TYPE,
        Telephony.Sms.STATUS,
        Telephony.Sms.READ,
        Telephony.Sms.SUBSCRIPTION_ID
    )

    private val mmsProjection = arrayOf(
        Telephony.Mms._ID,
        Telephony.Mms.THREAD_ID,
        Telephony.Mms.DATE,
        Telephony.Mms.MESSAGE_BOX,
        Telephony.Mms.READ,
        Telephony.Mms.SUBSCRIPTION_ID
    )

    /**
     * Observes Telephony SMS/MMS provider changes reactively (no polling, no initial dummy emit).
     * Uses batched URI/flags callbacks on API 30+ and single-URI callbacks on API 24-29.
     */
    fun observeProviderChanges(): Flow<ProviderChangeEvent> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun deliverSelfNotifications(): Boolean = false

            override fun onChange(selfChange: Boolean) {
                trySend(ProviderChangeEvent.UnknownChange)
            }

            override fun onChange(selfChange: Boolean, uri: Uri?) {
                trySend(classifyUri(uri, isDelete = false))
            }

            override fun onChange(selfChange: Boolean, uris: Collection<Uri>, flags: Int) {
                val isDelete = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                    (flags and ContentResolver.NOTIFY_DELETE) != 0
                if (uris.isEmpty()) {
                    trySend(ProviderChangeEvent.UnknownChange)
                    return
                }
                for (uri in uris) {
                    trySend(classifyUri(uri, isDelete = isDelete))
                }
            }
        }

        val registered = if (roleManager.hasReadSmsPermission()) {
            var anyOk = false
            runCatching {
                resolver.registerContentObserver(Telephony.MmsSms.CONTENT_URI, true, observer)
                anyOk = true
            }.onFailure { SafeLogger.w(TAG, "Failed registering MmsSms observer", it) }
            runCatching {
                resolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer)
                anyOk = true
            }.onFailure { SafeLogger.w(TAG, "Failed registering SMS observer", it) }
            runCatching {
                resolver.registerContentObserver(Telephony.Mms.CONTENT_URI, true, observer)
                anyOk = true
            }.onFailure { SafeLogger.w(TAG, "Failed registering MMS observer", it) }
            anyOk
        } else false

        awaitClose {
            if (registered) {
                runCatching { resolver.unregisterContentObserver(observer) }
            }
        }
    }

    internal fun classifyUri(uri: Uri?, isDelete: Boolean): ProviderChangeEvent {
        if (uri == null) return ProviderChangeEvent.UnknownChange
        val authority = uri.authority.orEmpty()
        val lastSegId = uri.lastPathSegment?.toLongOrNull()
        val path = uri.path.orEmpty()

        return when {
            authority == "sms" -> {
                if (lastSegId != null && lastSegId > 0L) {
                    ProviderChangeEvent.ItemChanged(isMms = false, messageId = lastSegId, isDelete = isDelete)
                } else {
                    ProviderChangeEvent.CollectionChanged(isMms = false, isDelete = isDelete)
                }
            }
            authority == "mms" -> {
                if (lastSegId != null && lastSegId > 0L && !path.contains("/part") && !path.contains("/addr")) {
                    ProviderChangeEvent.ItemChanged(isMms = true, messageId = lastSegId, isDelete = isDelete)
                } else {
                    ProviderChangeEvent.CollectionChanged(isMms = true, isDelete = isDelete)
                }
            }
            authority == "mms-sms" -> ProviderChangeEvent.UnknownChange
            else -> ProviderChangeEvent.UnknownChange
        }
    }

    // ==================== Paginated Historical Import & Incremental Sync ====================

    /**
     * Loads a keyset-paginated batch of SMS records ordered by (date DESC, _id DESC).
     * Distinguishes null cursors / SecurityExceptions from genuinely empty pages.
     */
    suspend fun loadSmsPage(
        beforeDateMs: Long,
        beforeId: Long,
        pageSize: Int = 200
    ): ProviderResult<SmsSyncBatch> = withContext(Dispatchers.IO) {
        if (!roleManager.hasReadSmsPermission()) {
            return@withContext ProviderResult.PermissionDenied
        }
        val useCursor = beforeDateMs < Long.MAX_VALUE
        val selection = if (useCursor) {
            "(${Telephony.Sms.DATE} < ?) OR (${Telephony.Sms.DATE} = ? AND ${Telephony.Sms._ID} < ?)"
        } else null
        val args = if (useCursor) {
            arrayOf(beforeDateMs.toString(), beforeDateMs.toString(), beforeId.toString())
        } else null
        val baseSort = "${Telephony.Sms.DATE} DESC, ${Telephony.Sms._ID} DESC"

        try {
            val cursor = queryWithOptionalLimit(
                uri = Telephony.Sms.CONTENT_URI,
                projection = smsProjection,
                selection = selection,
                args = args,
                baseSortOrder = baseSort,
                limit = pageSize
            ) ?: return@withContext ProviderResult.Failure("SMS provider returned null cursor")
            val messages = mutableListOf<Message>()
            cursor.use { c ->
                while (c.moveToNext() && messages.size < pageSize) {
                    messages.add(readSmsRow(c))
                }
            }
            val last = messages.lastOrNull()
            ProviderResult.Success(
                SmsSyncBatch(
                    messages = messages,
                    nextCursorDateMs = last?.timestamp,
                    nextCursorId = last?.id,
                    hasMore = messages.size >= pageSize
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            SafeLogger.w(TAG, "READ_SMS denied during loadSmsPage", se)
            ProviderResult.PermissionDenied
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "Failed querying SMS page", t)
            ProviderResult.Failure(t.localizedMessage ?: "Failed querying SMS provider", t)
        }
    }

    /**
     * Loads a keyset-paginated batch of MMS records ordered by (date DESC, _id DESC).
     * Note: Android MMS Provider stores DATE in seconds.
     */
    suspend fun loadMmsPage(
        beforeDateSec: Long,
        beforeId: Long,
        pageSize: Int = 100
    ): ProviderResult<MmsSyncBatch> = withContext(Dispatchers.IO) {
        if (!roleManager.hasReadSmsPermission()) {
            return@withContext ProviderResult.PermissionDenied
        }
        val useCursor = beforeDateSec < Long.MAX_VALUE
        val selection = if (useCursor) {
            "(${Telephony.Mms.DATE} < ?) OR (${Telephony.Mms.DATE} = ? AND ${Telephony.Mms._ID} < ?)"
        } else null
        val args = if (useCursor) {
            arrayOf(beforeDateSec.toString(), beforeDateSec.toString(), beforeId.toString())
        } else null
        val baseSort = "${Telephony.Mms.DATE} DESC, ${Telephony.Mms._ID} DESC"

        try {
            val cursor = queryWithOptionalLimit(
                uri = Telephony.Mms.CONTENT_URI,
                projection = mmsProjection,
                selection = selection,
                args = args,
                baseSortOrder = baseSort,
                limit = pageSize
            ) ?: return@withContext ProviderResult.Failure("MMS provider returned null cursor")
            val messages = mutableListOf<Message>()
            var lastRawDateSec: Long? = null
            var lastId: Long? = null
            cursor.use { c ->
                while (c.moveToNext() && messages.size < pageSize) {
                    val rawDateSec = c.getLong(2)
                    val msg = readMmsRow(c)
                    messages.add(msg)
                    lastRawDateSec = rawDateSec
                    lastId = msg.id
                }
            }
            ProviderResult.Success(
                MmsSyncBatch(
                    messages = messages,
                    nextCursorDateSec = lastRawDateSec,
                    nextCursorId = lastId,
                    hasMore = messages.size >= pageSize
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            SafeLogger.w(TAG, "READ_SMS denied during loadMmsPage", se)
            ProviderResult.PermissionDenied
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "Failed querying MMS page", t)
            ProviderResult.Failure(t.localizedMessage ?: "Failed querying MMS provider", t)
        }
    }

    /**
     * Incremental SMS query: fetches only messages strictly inside/after the overlap window
     * or with a newer provider row ID.
     */
    suspend fun loadSmsSince(
        minDateMs: Long,
        minId: Long,
        limit: Int = 250
    ): ProviderResult<List<Message>> = withContext(Dispatchers.IO) {
        if (!roleManager.hasReadSmsPermission()) return@withContext ProviderResult.PermissionDenied
        val selection = "${Telephony.Sms.DATE} >= ? OR ${Telephony.Sms._ID} > ?"
        val args = arrayOf(minDateMs.coerceAtLeast(0L).toString(), minId.coerceAtLeast(0L).toString())
        try {
            val cursor = queryWithOptionalLimit(
                uri = Telephony.Sms.CONTENT_URI,
                projection = smsProjection,
                selection = selection,
                args = args,
                baseSortOrder = "${Telephony.Sms.DATE} DESC, ${Telephony.Sms._ID} DESC",
                limit = limit
            ) ?: return@withContext ProviderResult.Failure("SMS incremental cursor was null")
            val messages = mutableListOf<Message>()
            cursor.use { c ->
                while (c.moveToNext() && messages.size < limit) {
                    messages.add(readSmsRow(c))
                }
            }
            ProviderResult.Success(messages)
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            ProviderResult.PermissionDenied
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "Failed loadSmsSince", t)
            ProviderResult.Failure(t.localizedMessage ?: "Failed syncing recent SMS", t)
        }
    }

    /**
     * Incremental MMS query using overlap window in seconds + row ID.
     */
    suspend fun loadMmsSince(
        minDateSec: Long,
        minId: Long,
        limit: Int = 100
    ): ProviderResult<List<Message>> = withContext(Dispatchers.IO) {
        if (!roleManager.hasReadSmsPermission()) return@withContext ProviderResult.PermissionDenied
        val selection = "${Telephony.Mms.DATE} >= ? OR ${Telephony.Mms._ID} > ?"
        val args = arrayOf(minDateSec.coerceAtLeast(0L).toString(), minId.coerceAtLeast(0L).toString())
        try {
            val cursor = queryWithOptionalLimit(
                uri = Telephony.Mms.CONTENT_URI,
                projection = mmsProjection,
                selection = selection,
                args = args,
                baseSortOrder = "${Telephony.Mms.DATE} DESC, ${Telephony.Mms._ID} DESC",
                limit = limit
            ) ?: return@withContext ProviderResult.Failure("MMS incremental cursor was null")
            val messages = mutableListOf<Message>()
            cursor.use { c ->
                while (c.moveToNext() && messages.size < limit) {
                    messages.add(readMmsRow(c))
                }
            }
            ProviderResult.Success(messages)
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            ProviderResult.PermissionDenied
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "Failed loadMmsSince", t)
            ProviderResult.Failure(t.localizedMessage ?: "Failed syncing recent MMS", t)
        }
    }

    suspend fun loadSmsById(messageId: Long): ProviderResult<Message?> = withContext(Dispatchers.IO) {
        if (messageId <= 0L) return@withContext ProviderResult.Success(null)
        if (!roleManager.hasReadSmsPermission()) return@withContext ProviderResult.PermissionDenied
        val uri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, messageId)
        try {
            val cursor = resolver.query(uri, smsProjection, null, null, null)
                ?: return@withContext ProviderResult.Failure("SMS item cursor was null")
            val msg = cursor.use { if (it.moveToFirst()) readSmsRow(it) else null }
            ProviderResult.Success(msg)
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            ProviderResult.PermissionDenied
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "Failed loadSmsById", t)
            ProviderResult.Failure(t.localizedMessage ?: "Failed loading SMS item", t)
        }
    }

    suspend fun loadMmsById(messageId: Long): ProviderResult<Message?> = withContext(Dispatchers.IO) {
        if (messageId <= 0L) return@withContext ProviderResult.Success(null)
        if (!roleManager.hasReadSmsPermission()) return@withContext ProviderResult.PermissionDenied
        val uri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, messageId)
        try {
            val cursor = resolver.query(uri, mmsProjection, null, null, null)
                ?: return@withContext ProviderResult.Failure("MMS item cursor was null")
            val msg = cursor.use { if (it.moveToFirst()) readMmsRow(it) else null }
            ProviderResult.Success(msg)
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            ProviderResult.PermissionDenied
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "Failed loadMmsById", t)
            ProviderResult.Failure(t.localizedMessage ?: "Failed loading MMS item", t)
        }
    }

    suspend fun countSms(): ProviderResult<Int> = withContext(Dispatchers.IO) {
        if (!roleManager.hasReadSmsPermission()) return@withContext ProviderResult.PermissionDenied
        try {
            val cursor = resolver.query(Telephony.Sms.CONTENT_URI, arrayOf(Telephony.Sms._ID), null, null, null)
                ?: return@withContext ProviderResult.Failure("SMS count cursor was null")
            val count = cursor.use { it.count }
            ProviderResult.Success(count)
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            ProviderResult.PermissionDenied
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "Failed countSms", t)
            ProviderResult.Failure(t.localizedMessage ?: "Failed counting SMS", t)
        }
    }

    suspend fun countMms(): ProviderResult<Int> = withContext(Dispatchers.IO) {
        if (!roleManager.hasReadSmsPermission()) return@withContext ProviderResult.PermissionDenied
        try {
            val cursor = resolver.query(Telephony.Mms.CONTENT_URI, arrayOf(Telephony.Mms._ID), null, null, null)
                ?: return@withContext ProviderResult.Failure("MMS count cursor was null")
            val count = cursor.use { it.count }
            ProviderResult.Success(count)
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            ProviderResult.PermissionDenied
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "Failed countMms", t)
            ProviderResult.Failure(t.localizedMessage ?: "Failed counting MMS", t)
        }
    }

    /**
     * Memory-bounded existence check for a batch of provider IDs.
     * Avoids allocating full-history ID sets during deletion reconciliation.
     */
    suspend fun findExistingIds(isMms: Boolean, ids: List<Long>): ProviderResult<Set<Long>> =
        withContext(Dispatchers.IO) {
            if (ids.isEmpty()) return@withContext ProviderResult.Success(emptySet())
            if (!roleManager.hasReadSmsPermission()) return@withContext ProviderResult.PermissionDenied
            val uri = if (isMms) Telephony.Mms.CONTENT_URI else Telephony.Sms.CONTENT_URI
            val idCol = if (isMms) Telephony.Mms._ID else Telephony.Sms._ID
            val existing = HashSet<Long>(ids.size)
            try {
                for (chunk in ids.chunked(400)) {
                    val placeholders = chunk.joinToString(",") { "?" }
                    val selection = "$idCol IN ($placeholders)"
                    val args = chunk.map { it.toString() }.toTypedArray()
                    val cursor = resolver.query(uri, arrayOf(idCol), selection, args, null)
                        ?: return@withContext ProviderResult.Failure("Provider returned null cursor for findExistingIds")
                    cursor.use { c ->
                        while (c.moveToNext()) existing.add(c.getLong(0))
                    }
                }
                ProviderResult.Success(existing)
            } catch (ce: CancellationException) {
                throw ce
            } catch (se: SecurityException) {
                ProviderResult.PermissionDenied
            } catch (t: Throwable) {
                SafeLogger.e(TAG, "Failed findExistingIds(isMms=$isMms)", t)
                ProviderResult.Failure(t.localizedMessage ?: "Failed verifying message IDs", t)
            }
        }

    @Deprecated("Prefer findExistingIds for memory-bounded deletion reconciliation")
    suspend fun loadAllSmsIds(): ProviderResult<Set<Long>> = withContext(Dispatchers.IO) {
        if (!roleManager.hasReadSmsPermission()) return@withContext ProviderResult.PermissionDenied
        try {
            val cursor = resolver.query(Telephony.Sms.CONTENT_URI, arrayOf(Telephony.Sms._ID), null, null, null)
                ?: return@withContext ProviderResult.Failure("SMS ID cursor was null")
            val ids = HashSet<Long>()
            cursor.use { c ->
                while (c.moveToNext()) ids.add(c.getLong(0))
            }
            ProviderResult.Success(ids)
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            ProviderResult.PermissionDenied
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "Failed loadAllSmsIds", t)
            ProviderResult.Failure(t.localizedMessage ?: "Failed listing SMS IDs", t)
        }
    }

    @Deprecated("Prefer findExistingIds for memory-bounded deletion reconciliation")
    suspend fun loadAllMmsIds(): ProviderResult<Set<Long>> = withContext(Dispatchers.IO) {
        if (!roleManager.hasReadSmsPermission()) return@withContext ProviderResult.PermissionDenied
        try {
            val cursor = resolver.query(Telephony.Mms.CONTENT_URI, arrayOf(Telephony.Mms._ID), null, null, null)
                ?: return@withContext ProviderResult.Failure("MMS ID cursor was null")
            val ids = HashSet<Long>()
            cursor.use { c ->
                while (c.moveToNext()) ids.add(c.getLong(0))
            }
            ProviderResult.Success(ids)
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            ProviderResult.PermissionDenied
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "Failed loadAllMmsIds", t)
            ProviderResult.Failure(t.localizedMessage ?: "Failed listing MMS IDs", t)
        }
    }

    suspend fun loadUnreadSmsIds(): ProviderResult<Set<Long>> = withContext(Dispatchers.IO) {
        if (!roleManager.hasReadSmsPermission()) return@withContext ProviderResult.PermissionDenied
        try {
            val cursor = resolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms._ID),
                "${Telephony.Sms.READ} = 0",
                null,
                null
            ) ?: return@withContext ProviderResult.Failure("Unread SMS cursor was null")
            val ids = HashSet<Long>()
            cursor.use { c ->
                while (c.moveToNext()) ids.add(c.getLong(0))
            }
            ProviderResult.Success(ids)
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            ProviderResult.PermissionDenied
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "Failed loadUnreadSmsIds", t)
            ProviderResult.Failure(t.localizedMessage ?: "Failed checking unread SMS", t)
        }
    }

    suspend fun loadUnreadMmsIds(): ProviderResult<Set<Long>> = withContext(Dispatchers.IO) {
        if (!roleManager.hasReadSmsPermission()) return@withContext ProviderResult.PermissionDenied
        try {
            val cursor = resolver.query(
                Telephony.Mms.CONTENT_URI,
                arrayOf(Telephony.Mms._ID),
                "${Telephony.Mms.READ} = 0",
                null,
                null
            ) ?: return@withContext ProviderResult.Failure("Unread MMS cursor was null")
            val ids = HashSet<Long>()
            cursor.use { c ->
                while (c.moveToNext()) ids.add(c.getLong(0))
            }
            ProviderResult.Success(ids)
        } catch (ce: CancellationException) {
            throw ce
        } catch (se: SecurityException) {
            ProviderResult.PermissionDenied
        } catch (t: Throwable) {
            SafeLogger.e(TAG, "Failed loadUnreadMmsIds", t)
            ProviderResult.Failure(t.localizedMessage ?: "Failed checking unread MMS", t)
        }
    }

    /**
     * Loads lightweight thread address mapping from canonical-addresses for threads that
     * only contain MMS or outgoing messages where address lookup needs canonical fallback.
     */
    suspend fun loadThreadAddresses(): Map<Long, String> = withContext(Dispatchers.IO) {
        if (!roleManager.hasReadSmsPermission()) return@withContext emptyMap()
        val addressBook = loadCanonicalAddresses()
        val map = HashMap<Long, String>()
        runCatching {
            resolver.query(
                conversationsUri,
                arrayOf("_id", "recipient_ids"),
                null,
                null,
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val threadId = cursor.getLong(0)
                    val recipientIds = cursor.getString(1).orEmpty().trim()
                    val resolved = resolveAddresses(recipientIds, addressBook)
                    if (resolved.isNotBlank()) map[threadId] = resolved
                }
            }
        }.onFailure { SafeLogger.w(TAG, "Failed loading thread canonical addresses", it) }
        map
    }

    private fun readSmsRow(cursor: android.database.Cursor): Message {
        val id = cursor.getLong(0)
        val threadId = cursor.getLong(1)
        val address = cursor.getString(2).orEmpty()
        val body = cursor.getString(3).orEmpty()
        val date = cursor.getLong(4)
        val type = cursor.getInt(5)
        val statusCode = cursor.getInt(6)
        val isRead = cursor.getInt(7) == 1
        val subId = runCatching { cursor.getInt(8) }.getOrDefault(-1)

        val direction = if (type == Telephony.Sms.MESSAGE_TYPE_INBOX) {
            MessageDirection.INCOMING
        } else {
            MessageDirection.OUTGOING
        }
        val status = when {
            type == Telephony.Sms.MESSAGE_TYPE_INBOX -> MessageStatus.RECEIVED
            type == Telephony.Sms.MESSAGE_TYPE_FAILED -> MessageStatus.FAILED
            type == Telephony.Sms.MESSAGE_TYPE_OUTBOX ||
                type == Telephony.Sms.MESSAGE_TYPE_QUEUED -> MessageStatus.SENDING
            statusCode == Telephony.Sms.STATUS_COMPLETE -> MessageStatus.DELIVERED
            statusCode == Telephony.Sms.STATUS_FAILED -> MessageStatus.FAILED
            else -> MessageStatus.SENT
        }

        return Message(
            id = id,
            threadId = threadId,
            address = address,
            body = body,
            timestamp = date,
            direction = direction,
            status = status,
            isRead = isRead,
            isMms = false,
            subscriptionId = subId
        )
    }

    private fun readMmsRow(cursor: android.database.Cursor): Message {
        val id = cursor.getLong(0)
        val threadId = cursor.getLong(1)
        val rawDate = cursor.getLong(2)
        val dateMs = normalizeTimestamp(rawDate)
        val box = cursor.getInt(3)
        val isRead = cursor.getInt(4) == 1
        val subId = runCatching { cursor.getInt(5) }.getOrDefault(-1)

        val direction = if (box == Telephony.Mms.MESSAGE_BOX_INBOX) {
            MessageDirection.INCOMING
        } else {
            MessageDirection.OUTGOING
        }
        val status = when {
            box == Telephony.Mms.MESSAGE_BOX_INBOX -> MessageStatus.RECEIVED
            box == Telephony.Mms.MESSAGE_BOX_FAILED -> MessageStatus.FAILED
            box == Telephony.Mms.MESSAGE_BOX_OUTBOX -> MessageStatus.SENDING
            else -> MessageStatus.SENT
        }
        val (text, attachments) = loadMmsParts(id)
        val sender = loadMmsSender(id).orEmpty()

        return Message(
            id = id,
            threadId = threadId,
            address = sender,
            body = text,
            timestamp = dateMs,
            direction = direction,
            status = status,
            isRead = isRead,
            isMms = true,
            subscriptionId = subId,
            attachments = attachments
        )
    }

    // ==================== Direct Provider Queries (legacy fallback & mutations) ====================

    suspend fun loadConversations(
        excludedThreadIds: Set<Long> = emptySet()
    ): List<Conversation> = withContext(Dispatchers.IO) {
        if (!roleManager.hasReadSmsPermission()) return@withContext emptyList()

        val addressBook = loadCanonicalAddresses()
        val unreadByThread = loadUnreadCountsByThread()
        val latestSmsByThread = loadLatestSmsSummaryByThread()

        val threads = mutableListOf<Conversation>()

        val simpleLoaded = runCatching {
            val projection = arrayOf("_id", "date", "message_count", "recipient_ids", "snippet")
            resolver.query(conversationsUri, projection, null, null, "date DESC")?.use { cursor ->
                while (cursor.moveToNext()) {
                    val threadId = cursor.getLong(0)
                    if (threadId in excludedThreadIds) continue
                    val rawDate = cursor.getLong(1)
                    val dateMs = normalizeTimestamp(rawDate)
                    val msgCount = cursor.getInt(2)
                    val recipientIds = cursor.getString(3).orEmpty().trim()
                    val rawSnippet = cursor.getString(4).orEmpty()

                    val address = resolveAddresses(recipientIds, addressBook)
                        .ifBlank { latestSmsByThread[threadId]?.address.orEmpty() }
                        .ifBlank { "Unknown" }

                    val latestSms = latestSmsByThread[threadId]
                    val contact = contactRepository.resolveSync(address)
                    val displayName = contact?.displayName ?: address
                    val isMms = rawSnippet.isBlank() && latestSms == null
                    val snippet = when {
                        rawSnippet.isNotBlank() -> rawSnippet
                        latestSms != null -> latestSms.body
                        else -> "Picture message"
                    }
                    val ts = maxOf(dateMs, latestSms?.timestamp ?: 0L)

                    threads.add(
                        Conversation(
                            threadId = threadId,
                            address = address,
                            displayName = displayName,
                            photoUri = contact?.photoUri,
                            snippet = snippet,
                            timestamp = ts,
                            unreadCount = unreadByThread[threadId] ?: 0,
                            messageCount = maxOf(msgCount, 1),
                            lastMessageIsOutgoing = latestSms?.isOutgoing == true,
                            lastMessageIsMms = isMms
                        )
                    )
                }
            }
            true
        }.getOrDefault(false)

        if (!simpleLoaded || threads.isEmpty()) {
            return@withContext loadConversationsFromSmsTable(excludedThreadIds, unreadByThread)
        }

        threads.sortedByDescending { it.timestamp }
    }

    private fun loadConversationsFromSmsTable(
        excludedThreadIds: Set<Long>,
        unreadByThread: Map<Long, Int>
    ): List<Conversation> {
        val grouped = LinkedHashMap<Long, Conversation>()
        val projection = arrayOf(
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.TYPE
        )
        runCatching {
            resolver.query(
                Telephony.Sms.CONTENT_URI,
                projection,
                null,
                null,
                "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val threadId = cursor.getLong(0)
                    if (threadId in excludedThreadIds) continue
                    val existing = grouped[threadId]
                    if (existing != null) {
                        grouped[threadId] = existing.copy(messageCount = existing.messageCount + 1)
                        continue
                    }
                    val address = cursor.getString(1).orEmpty().ifBlank { "Unknown" }
                    val body = cursor.getString(2).orEmpty()
                    val date = cursor.getLong(3)
                    val type = cursor.getInt(4)
                    val contact = contactRepository.resolveSync(address)
                    grouped[threadId] = Conversation(
                        threadId = threadId,
                        address = address,
                        displayName = contact?.displayName ?: address,
                        photoUri = contact?.photoUri,
                        snippet = body,
                        timestamp = date,
                        unreadCount = unreadByThread[threadId] ?: 0,
                        messageCount = 1,
                        lastMessageIsOutgoing = type != Telephony.Sms.MESSAGE_TYPE_INBOX
                    )
                }
            }
        }
        return grouped.values.sortedByDescending { it.timestamp }
    }

    private fun loadMmsParts(mmsId: Long): Pair<String, List<MmsAttachment>> {
        val textParts = mutableListOf<String>()
        val attachments = mutableListOf<MmsAttachment>()
        val partUri = "content://mms/part".toUri()
        val projection = arrayOf("_id", "ct", "text", "name")
        runCatching {
            resolver.query(partUri, projection, "mid = ?", arrayOf(mmsId.toString()), null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val partId = cursor.getLong(0)
                    val contentType = cursor.getString(1).orEmpty()
                    val inlineText = cursor.getString(2)
                    val name = cursor.getString(3)
                    when {
                        contentType == "text/plain" -> {
                            val content = inlineText ?: readMmsPartText(partId)
                            if (!content.isNullOrBlank()) textParts.add(content)
                        }
                        contentType.startsWith("image/") ||
                            contentType.startsWith("video/") ||
                            contentType.startsWith("audio/") ||
                            contentType == "text/x-vcard" -> {
                            attachments.add(
                                MmsAttachment(
                                    partId = partId,
                                    contentType = contentType,
                                    contentUri = "content://mms/part/$partId",
                                    fileName = name,
                                    isImage = contentType.startsWith("image/")
                                )
                            )
                        }
                    }
                }
            }
        }
        return textParts.joinToString("\n") to attachments
    }

    private fun readMmsPartText(partId: Long): String? {
        return runCatching {
            resolver.openInputStream("content://mms/part/$partId".toUri())?.bufferedReader()?.use { reader ->
                val buffer = CharArray(MAX_MMS_TEXT_CHARS)
                var total = 0
                while (total < MAX_MMS_TEXT_CHARS) {
                    val read = reader.read(buffer, total, MAX_MMS_TEXT_CHARS - total)
                    if (read <= 0) break
                    total += read
                }
                String(buffer, 0, total)
            }
        }.getOrNull()
    }

    private fun loadMmsSender(mmsId: Long): String? {
        val uri = "content://mms/$mmsId/addr".toUri()
        return runCatching {
            resolver.query(uri, arrayOf("address", "type"), null, null, null)?.use { cursor ->
                var fallback: String? = null
                while (cursor.moveToNext()) {
                    val addr = cursor.getString(0)?.takeIf { it.isNotBlank() && it != "insert-address-token" }
                    val type = cursor.getInt(1)
                    if (addr != null) {
                        if (type == 137) return addr // PduHeaders.FROM
                        if (fallback == null) fallback = addr
                    }
                }
                fallback
            }
        }.getOrNull()
    }

    suspend fun searchMessages(query: String, conversations: List<Conversation>): List<SearchResult> =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return@withContext emptyList()
            val convoMatches = conversations.filter {
                it.displayName.contains(trimmed, ignoreCase = true) ||
                    it.address.contains(trimmed, ignoreCase = true) ||
                    it.snippet.contains(trimmed, ignoreCase = true)
            }.associateBy { it.threadId }

            val results = LinkedHashMap<Long, SearchResult>()
            convoMatches.values.forEach { convo ->
                results[convo.threadId] = SearchResult(conversation = convo)
            }

            if (roleManager.hasReadSmsPermission()) {
                val convoById = conversations.associateBy { it.threadId }
                runCatching {
                    resolver.query(
                        Telephony.Sms.CONTENT_URI,
                        arrayOf(Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.BODY),
                        "${Telephony.Sms.BODY} LIKE ?",
                        arrayOf("%$trimmed%"),
                        "${Telephony.Sms.DATE} DESC LIMIT 60"
                    )?.use { cursor ->
                        while (cursor.moveToNext()) {
                            val msgId = cursor.getLong(0)
                            val threadId = cursor.getLong(1)
                            val body = cursor.getString(2).orEmpty()
                            val convo = convoById[threadId] ?: continue
                            if (!results.containsKey(threadId) || results[threadId]?.matchedMessageBody == null) {
                                results[threadId] = SearchResult(
                                    conversation = convo,
                                    matchedMessageBody = body,
                                    matchedMessageId = msgId
                                )
                            }
                        }
                    }
                }
            }
            results.values.toList()
        }

    fun getOrCreateThreadId(addresses: Set<String>): Long {
        return runCatching {
            Telephony.Threads.getOrCreateThreadId(context, addresses)
        }.getOrDefault(-1L)
    }

    fun insertIncomingSms(
        address: String,
        body: String,
        timestampMs: Long,
        subscriptionId: Int
    ): Pair<Long, Long>? {
        return runCatching {
            val threadId = getOrCreateThreadId(setOf(address))
            val values = ContentValues().apply {
                put(Telephony.Sms.ADDRESS, address)
                put(Telephony.Sms.BODY, body)
                put(Telephony.Sms.DATE, timestampMs)
                put(Telephony.Sms.DATE_SENT, timestampMs)
                put(Telephony.Sms.READ, 0)
                put(Telephony.Sms.SEEN, 0)
                put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
                if (threadId >= 0) put(Telephony.Sms.THREAD_ID, threadId)
                if (subscriptionId >= 0) put(Telephony.Sms.SUBSCRIPTION_ID, subscriptionId)
            }
            val uri = resolver.insert(Telephony.Sms.Inbox.CONTENT_URI, values) ?: return null
            val messageId = ContentUris.parseId(uri)
            val resolvedThread = if (threadId >= 0) threadId else lookupThreadIdForSms(messageId)
            messageId to resolvedThread
        }.getOrNull()
    }

    fun insertOutgoingSms(
        address: String,
        body: String,
        threadId: Long,
        subscriptionId: Int,
        timestampMs: Long = System.currentTimeMillis()
    ): Pair<Long, Long>? {
        return runCatching {
            val resolvedThread = if (threadId >= 0) threadId else getOrCreateThreadId(setOf(address))
            val values = ContentValues().apply {
                put(Telephony.Sms.ADDRESS, address)
                put(Telephony.Sms.BODY, body)
                put(Telephony.Sms.DATE, timestampMs)
                put(Telephony.Sms.READ, 1)
                put(Telephony.Sms.SEEN, 1)
                put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_OUTBOX)
                put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_PENDING)
                if (resolvedThread >= 0) put(Telephony.Sms.THREAD_ID, resolvedThread)
                if (subscriptionId >= 0) put(Telephony.Sms.SUBSCRIPTION_ID, subscriptionId)
            }
            val uri = resolver.insert(Telephony.Sms.CONTENT_URI, values) ?: return null
            val msgId = ContentUris.parseId(uri)
            msgId to resolvedThread
        }.getOrNull()
    }

    fun updateSmsTypeAndStatus(messageId: Long, type: Int? = null, status: Int? = null) {
        if (messageId <= 0L) return
        val values = ContentValues().apply {
            if (type != null) put(Telephony.Sms.TYPE, type)
            if (status != null) put(Telephony.Sms.STATUS, status)
        }
        if (values.size() == 0) return
        runCatching {
            resolver.update(
                ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, messageId),
                values,
                null,
                null
            )
        }
    }

    suspend fun markMessageAsRead(messageId: Long, isMms: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put(if (isMms) Telephony.Mms.READ else Telephony.Sms.READ, 1)
            put(if (isMms) Telephony.Mms.SEEN else Telephony.Sms.SEEN, 1)
        }
        val uri = ContentUris.withAppendedId(
            if (isMms) Telephony.Mms.CONTENT_URI else Telephony.Sms.CONTENT_URI,
            messageId
        )
        runCatching { resolver.update(uri, values, null, null) > 0 }.getOrDefault(false)
    }

    suspend fun markThreadAsRead(threadId: Long): Boolean = withContext(Dispatchers.IO) {
        val smsValues = ContentValues().apply {
            put(Telephony.Sms.READ, 1)
            put(Telephony.Sms.SEEN, 1)
        }
        val mmsValues = ContentValues().apply {
            put(Telephony.Mms.READ, 1)
            put(Telephony.Mms.SEEN, 1)
        }
        val smsUpdated = runCatching {
            resolver.update(
                Telephony.Sms.CONTENT_URI,
                smsValues,
                "${Telephony.Sms.THREAD_ID} = ? AND (${Telephony.Sms.READ} = 0 OR ${Telephony.Sms.SEEN} = 0)",
                arrayOf(threadId.toString())
            )
        }.getOrDefault(0)
        val mmsUpdated = runCatching {
            resolver.update(
                Telephony.Mms.CONTENT_URI,
                mmsValues,
                "${Telephony.Mms.THREAD_ID} = ? AND (${Telephony.Mms.READ} = 0 OR ${Telephony.Mms.SEEN} = 0)",
                arrayOf(threadId.toString())
            )
        }.getOrDefault(0)
        (smsUpdated + mmsUpdated) > 0
    }

    suspend fun markAllAsRead(): Int = withContext(Dispatchers.IO) {
        val smsValues = ContentValues().apply {
            put(Telephony.Sms.READ, 1)
            put(Telephony.Sms.SEEN, 1)
        }
        val mmsValues = ContentValues().apply {
            put(Telephony.Mms.READ, 1)
            put(Telephony.Mms.SEEN, 1)
        }
        val sms = runCatching {
            resolver.update(Telephony.Sms.CONTENT_URI, smsValues, "${Telephony.Sms.READ} = 0", null)
        }.getOrDefault(0)
        val mms = runCatching {
            resolver.update(Telephony.Mms.CONTENT_URI, mmsValues, "${Telephony.Mms.READ} = 0", null)
        }.getOrDefault(0)
        sms + mms
    }

    suspend fun deleteMessage(messageId: Long, isMms: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        val uri = ContentUris.withAppendedId(
            if (isMms) Telephony.Mms.CONTENT_URI else Telephony.Sms.CONTENT_URI,
            messageId
        )
        runCatching { resolver.delete(uri, null, null) > 0 }.getOrDefault(false)
    }

    suspend fun deleteConversation(threadId: Long): Boolean = withContext(Dispatchers.IO) {
        val smsDeleted = runCatching {
            resolver.delete(
                Telephony.Sms.CONTENT_URI,
                "${Telephony.Sms.THREAD_ID} = ?",
                arrayOf(threadId.toString())
            )
        }.getOrDefault(0)
        val mmsDeleted = runCatching {
            resolver.delete(
                Telephony.Mms.CONTENT_URI,
                "${Telephony.Mms.THREAD_ID} = ?",
                arrayOf(threadId.toString())
            )
        }.getOrDefault(0)
        (smsDeleted + mmsDeleted) > 0
    }

    suspend fun loadSystemBlockedNumbers(): List<BlockedEntry> = withContext(Dispatchers.IO) {
        if (!roleManager.isDefaultSmsApp()) return@withContext emptyList()
        val entries = mutableListOf<BlockedEntry>()
        runCatching {
            if (!BlockedNumberContract.canCurrentUserBlockNumbers(context)) return@withContext emptyList()
            resolver.query(
                BlockedNumberContract.BlockedNumbers.CONTENT_URI,
                arrayOf(
                    BlockedNumberContract.BlockedNumbers.COLUMN_ORIGINAL_NUMBER,
                    BlockedNumberContract.BlockedNumbers.COLUMN_E164_NUMBER
                ),
                null,
                null,
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val original = cursor.getString(0).orEmpty()
                    val e164 = cursor.getString(1).orEmpty()
                    val display = original.ifBlank { e164 }
                    if (display.isNotBlank()) {
                        entries.add(
                            BlockedEntry(
                                normalizedNumber = PhoneNumberHelper.normalize(display),
                                displayNumber = display,
                                isSystemBlocked = true
                            )
                        )
                    }
                }
            }
        }
        entries
    }

    suspend fun blockNumberInSystem(phoneNumber: String): Boolean = withContext(Dispatchers.IO) {
        if (!roleManager.isDefaultSmsApp()) return@withContext false
        runCatching {
            if (!BlockedNumberContract.canCurrentUserBlockNumbers(context)) return@withContext false
            val values = ContentValues().apply {
                put(BlockedNumberContract.BlockedNumbers.COLUMN_ORIGINAL_NUMBER, phoneNumber)
            }
            resolver.insert(BlockedNumberContract.BlockedNumbers.CONTENT_URI, values) != null
        }.getOrDefault(false)
    }

    suspend fun unblockNumberInSystem(phoneNumber: String): Boolean = withContext(Dispatchers.IO) {
        if (!roleManager.isDefaultSmsApp()) return@withContext false
        runCatching {
            if (!BlockedNumberContract.canCurrentUserBlockNumbers(context)) return@withContext false
            BlockedNumberContract.unblock(context, phoneNumber) > 0
        }.getOrDefault(false)
    }

    fun getUnreadCountForThread(threadId: Long): Int {
        if (!roleManager.hasReadSmsPermission()) return 0
        var count = 0
        runCatching {
            resolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms._ID),
                "${Telephony.Sms.THREAD_ID} = ? AND ${Telephony.Sms.READ} = 0",
                arrayOf(threadId.toString()),
                null
            )?.use { count += it.count }
        }
        return count
    }

    private fun lookupThreadIdForSms(messageId: Long): Long {
        return runCatching {
            resolver.query(
                ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, messageId),
                arrayOf(Telephony.Sms.THREAD_ID),
                null,
                null,
                null
            )?.use { if (it.moveToFirst()) it.getLong(0) else -1L } ?: -1L
        }.getOrDefault(-1L)
    }

    private fun loadCanonicalAddresses(): Map<Long, String> {
        val map = HashMap<Long, String>()
        runCatching {
            resolver.query(canonicalAddressUri, arrayOf("_id", "address"), null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    val addr = cursor.getString(1).orEmpty()
                    if (addr.isNotBlank()) map[id] = addr
                }
            }
        }
        return map
    }

    private fun resolveAddresses(recipientIds: String, book: Map<Long, String>): String {
        if (recipientIds.isBlank()) return ""
        return recipientIds.split(" ")
            .mapNotNull { it.toLongOrNull()?.let { id -> book[id] } }
            .joinToString(", ")
    }

    private fun loadUnreadCountsByThread(): Map<Long, Int> {
        val map = HashMap<Long, Int>()
        runCatching {
            resolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms.THREAD_ID),
                "${Telephony.Sms.READ} = 0 AND ${Telephony.Sms.TYPE} = ${Telephony.Sms.MESSAGE_TYPE_INBOX}",
                null,
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val tid = cursor.getLong(0)
                    map[tid] = (map[tid] ?: 0) + 1
                }
            }
        }
        return map
    }

    private data class SmsSummary(val address: String, val body: String, val timestamp: Long, val isOutgoing: Boolean)

    private fun loadLatestSmsSummaryByThread(): Map<Long, SmsSummary> {
        val map = HashMap<Long, SmsSummary>()
        runCatching {
            resolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(
                    Telephony.Sms.THREAD_ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.TYPE
                ),
                null,
                null,
                "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val tid = cursor.getLong(0)
                    if (map.containsKey(tid)) continue
                    map[tid] = SmsSummary(
                        address = cursor.getString(1).orEmpty(),
                        body = cursor.getString(2).orEmpty(),
                        timestamp = cursor.getLong(3),
                        isOutgoing = cursor.getInt(4) != Telephony.Sms.MESSAGE_TYPE_INBOX
                    )
                }
            }
        }
        return map
    }

    private fun queryWithOptionalLimit(
        uri: Uri,
        projection: Array<String>,
        selection: String?,
        args: Array<String>?,
        baseSortOrder: String,
        limit: Int
    ): Cursor? {
        val limitedSort = "$baseSortOrder LIMIT $limit"
        return try {
            resolver.query(uri, projection, selection, args, limitedSort)
        } catch (e: IllegalArgumentException) {
            SafeLogger.w(TAG, "Provider rejected LIMIT in sortOrder; falling back to cursor cap", e)
            resolver.query(uri, projection, selection, args, baseSortOrder)
        } catch (e: SQLiteException) {
            SafeLogger.w(TAG, "Provider SQL error with LIMIT in sortOrder; falling back to cursor cap", e)
            resolver.query(uri, projection, selection, args, baseSortOrder)
        }
    }

    private fun normalizeTimestamp(raw: Long): Long =
        if (raw in 1L..99_999_999_999L) raw * 1000L else raw
}

private const val MAX_MMS_TEXT_CHARS = 65_536
