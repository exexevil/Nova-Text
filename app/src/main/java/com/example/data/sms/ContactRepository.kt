package com.example.data.sms

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import com.example.domain.model.ContactInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

class ContactRepository(
    private val context: Context,
    private val roleManager: SmsRoleManager
) {
    data class ResolvedContact(
        val displayName: String,
        val photoUri: String?
    )

    private val lookupCache = ConcurrentHashMap<String, ResolvedContact>()
    private val missedLookups = ConcurrentHashMap.newKeySet<String>()

    fun clearCache() {
        lookupCache.clear()
        missedLookups.clear()
    }

    /**
     * Emits only when the Android Contacts Provider actually notifies a change.
     * Does NOT emit on subscription so resuming or opening screens never clears cache needlessly.
     */
    fun observeContactChanges(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }

            override fun onChange(selfChange: Boolean, uri: Uri?) {
                trySend(Unit)
            }
        }
        val registered = if (roleManager.hasContactsPermission()) {
            runCatching {
                context.contentResolver.registerContentObserver(
                    ContactsContract.Contacts.CONTENT_URI,
                    true,
                    observer
                )
                true
            }.getOrDefault(false)
        } else false

        awaitClose {
            if (registered) {
                runCatching { context.contentResolver.unregisterContentObserver(observer) }
            }
        }
    }

    fun resolveSync(address: String): ResolvedContact? {
        if (address.isBlank() || !roleManager.hasContactsPermission()) return null
        val key = PhoneNumberHelper.normalize(address)
        lookupCache[key]?.let { return it }
        if (missedLookups.contains(key)) return null

        val uri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(address)
        )
        val projection = arrayOf(
            ContactsContract.PhoneLookup.DISPLAY_NAME,
            ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI
        )
        val found = runCatching {
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0)?.takeIf { it.isNotBlank() }
                    val photo = cursor.getString(1)?.takeIf { it.isNotBlank() }
                    if (name != null) ResolvedContact(name, photo) else null
                } else null
            }
        }.getOrNull()

        if (found != null) {
            lookupCache[key] = found
        } else {
            missedLookups.add(key)
        }
        return found
    }

    suspend fun searchContacts(query: String): List<ContactInfo> = withContext(Dispatchers.IO) {
        if (!roleManager.hasContactsPermission()) return@withContext emptyList()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone._ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.LABEL
        )
        val trimmed = query.trim()
        val selection = if (trimmed.isNotEmpty()) {
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY} LIKE ? OR ${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?"
        } else null
        val args = if (trimmed.isNotEmpty()) arrayOf("%$trimmed%", "%$trimmed%") else null

        val results = mutableListOf<ContactInfo>()
        val seen = HashSet<String>()
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                selection,
                args,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY} ASC"
            )?.use { cursor ->
                while (cursor.moveToNext() && results.size < 120) {
                    val id = cursor.getLong(0)
                    val name = cursor.getString(1)?.takeIf { it.isNotBlank() } ?: continue
                    val number = cursor.getString(2)?.takeIf { it.isNotBlank() } ?: continue
                    val normalized = PhoneNumberHelper.normalize(number)
                    if (!seen.add("$name|$normalized")) continue
                    val photo = cursor.getString(3)
                    val type = cursor.getInt(4)
                    val customLabel = cursor.getString(5)
                    val label = ContactsContract.CommonDataKinds.Phone.getTypeLabel(
                        context.resources, type, customLabel
                    ).toString()
                    results.add(
                        ContactInfo(
                            id = id,
                            displayName = name,
                            phoneNumber = number,
                            normalizedNumber = normalized,
                            photoUri = photo,
                            label = label
                        )
                    )
                }
            }
        }
        results
    }
}

object PhoneNumberHelper {
    fun normalize(input: String): String {
        val trimmed = input.trim()
        if (trimmed.any { it.isLetter() }) return trimmed.uppercase()
        val digits = buildString(trimmed.length) {
            for (ch in trimmed) {
                if (ch.isDigit()) append(ch)
                else if (ch == '+' && isEmpty()) append(ch)
            }
        }
        return digits.ifEmpty { trimmed }
    }

    fun isValidRecipient(input: String): Boolean {
        val cleaned = input.trim()
        if (cleaned.isEmpty()) return false
        val digitCount = cleaned.count { it.isDigit() }
        return digitCount >= 3 && cleaned.all { it.isDigit() || it in "+-() ." }
    }

    fun digitsSuffix(input: String): String =
        input.filter { it.isDigit() }.takeLast(10)

    fun sameNumber(a: String, b: String): Boolean {
        val na = normalize(a)
        val nb = normalize(b)
        if (na == nb) return true
        val da = digitsSuffix(a)
        val db = digitsSuffix(b)
        return da.length >= 7 && da == db
    }
}
