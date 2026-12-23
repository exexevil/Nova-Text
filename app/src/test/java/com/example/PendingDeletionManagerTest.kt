package com.example

import com.example.data.local.PendingDeletionDao
import com.example.data.local.PendingDeletionEntity
import com.example.data.sms.PendingDeletionManager
import com.example.domain.model.PendingDeletion
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakePendingDeletionDao : PendingDeletionDao {
    private var nextId = 1L
    private val items = MutableStateFlow<List<PendingDeletionEntity>>(emptyList())

    override fun observeActive(): Flow<List<PendingDeletionEntity>> =
        items.map { list -> list.filter { !it.committed } }

    override suspend fun getActive(): List<PendingDeletionEntity> =
        items.value.filter { !it.committed }

    override suspend fun getById(id: Long): PendingDeletionEntity? =
        items.value.firstOrNull { it.id == id }

    override suspend fun insert(entity: PendingDeletionEntity): Long {
        val assignedId = if (entity.id == 0L) nextId++ else entity.id
        val saved = entity.copy(id = assignedId)
        items.value = items.value.filterNot { it.id == assignedId } + saved
        return assignedId
    }

    override suspend fun deleteById(id: Long) {
        items.value = items.value.filterNot { it.id == id }
    }

    override suspend fun clearAll() {
        items.value = emptyList()
    }
}

class PendingDeletionManagerTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun undoBeforeDeadlinePreventsPermanentDeletion() = runTest {
        val dao = FakePendingDeletionDao()
        val deleted = mutableListOf<PendingDeletion>()
        val restored = mutableListOf<PendingDeletion>()
        var elapsed = 10_000L

        val manager = PendingDeletionManager(
            dao = dao,
            onCommitDelete = { deleted.add(it); true },
            onUndoRestored = { restored.add(it) },
            undoDurationMs = 3_000L,
            elapsedClock = { elapsed },
            wallClock = { 1_700_000_000_000L },
            scope = TestScope(StandardTestDispatcher(testScheduler))
        )

        val scheduled = manager.scheduleMessageDeletion(
            threadId = 42L,
            messageId = 7L,
            isMms = false,
            senderDisplay = "Alice",
            previewSnippet = "Hello"
        )
        assertEquals(1, dao.getActive().size)
        assertTrue(deleted.isEmpty())

        // Undo at 1.5 seconds
        elapsed += 1_500L
        val undone = manager.undo(scheduled.id)
        assertNotNull(undone)
        assertEquals(0, dao.getActive().size)
        assertEquals(1, restored.size)
        assertTrue(deleted.isEmpty())

        // Even after window passes, deletion must never commit
        elapsed += 5_000L
        advanceTimeBy(5_000L)
        runCurrent()
        assertTrue(deleted.isEmpty())
    }

    @Test
    fun expirationCommitsPermanentDeletionOnce() = runTest {
        val dao = FakePendingDeletionDao()
        val deleted = mutableListOf<PendingDeletion>()
        var elapsed = 20_000L
        val scope = this

        val manager = PendingDeletionManager(
            dao = dao,
            onCommitDelete = { deleted.add(it); true },
            undoDurationMs = 3_000L,
            elapsedClock = { elapsed },
            wallClock = { 1_700_000_000_000L },
            scope = scope
        )

        val scheduled = manager.scheduleConversationDeletion(
            threadId = 99L,
            senderDisplay = "Bank",
            previewSnippet = "Alert"
        )
        // Before deadline
        elapsed = 22_000L
        assertFalse(manager.commitIfExpired(scheduled.id))
        assertTrue(deleted.isEmpty())

        // At deadline
        elapsed = 23_000L
        assertTrue(manager.commitIfExpired(scheduled.id))
        assertEquals(1, deleted.size)
        assertEquals(0, dao.getActive().size)
        assertFalse(manager.commitIfExpired(scheduled.id))
        assertEquals(1, deleted.size)
    }

    @Test
    fun processStartRecoveryPreservesOrphanedPendingDeletions() = runTest {
        val dao = FakePendingDeletionDao()
        val deleted = mutableListOf<PendingDeletion>()
        val restored = mutableListOf<PendingDeletion>()

        // Simulate row persisted before an unexpected process kill
        dao.insert(
            PendingDeletionEntity(
                id = 55L,
                targetType = "MESSAGE",
                threadId = 10L,
                messageId = 20L,
                senderDisplay = "Mom",
                previewSnippet = "Call when home",
                createdAtWallMs = 1_700_000_000_000L,
                deadlineElapsedMs = 5_000L
            )
        )

        val manager = PendingDeletionManager(
            dao = dao,
            onCommitDelete = { deleted.add(it); true },
            onUndoRestored = { restored.add(it) },
            elapsedClock = { 99_999L },
            scope = this
        )

        manager.recoverAfterProcessStart()
        assertTrue(deleted.isEmpty())
        assertEquals(1, restored.size)
        assertTrue(dao.getActive().isEmpty())
    }
}
