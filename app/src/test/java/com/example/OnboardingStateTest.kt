package com.example

import com.example.domain.model.Conversation
import com.example.domain.model.InboxFilter
import com.example.domain.model.NovaSettings
import com.example.domain.model.OtpDetectionResult
import com.example.ui.inbox.InboxUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingStateTest {

    @Test
    fun `onboarding waits until both role and datastore state resolve`() {
        val unresolvedBoth = InboxUiState(
            isRoleStatusResolved = false,
            hasResolvedOnboardingState = false,
            isDefaultSms = false,
            settings = NovaSettings(defaultSmsOnboardingPresented = false)
        )
        assertFalse(unresolvedBoth.showFirstLaunchOnboarding)

        val roleOnly = unresolvedBoth.copy(isRoleStatusResolved = true)
        assertFalse(roleOnly.showFirstLaunchOnboarding)

        val settingsOnly = unresolvedBoth.copy(hasResolvedOnboardingState = true)
        assertFalse(settingsOnly.showFirstLaunchOnboarding)
    }

    @Test
    fun `onboarding shows once on first launch when not default and never repeats`() {
        val firstLaunchNotDefault = InboxUiState(
            isRoleStatusResolved = true,
            hasResolvedOnboardingState = true,
            isDefaultSms = false,
            settings = NovaSettings(defaultSmsOnboardingPresented = false)
        )
        assertTrue(firstLaunchNotDefault.showFirstLaunchOnboarding)

        val alreadyDefault = firstLaunchNotDefault.copy(isDefaultSms = true)
        assertFalse(alreadyDefault.showFirstLaunchOnboarding)

        // Role later removed externally after onboarding was already presented -> NEVER re-show
        val roleRemovedLater = firstLaunchNotDefault.copy(
            isDefaultSms = false,
            settings = NovaSettings(defaultSmsOnboardingPresented = true)
        )
        assertFalse(roleRemovedLater.showFirstLaunchOnboarding)
    }

    @Test
    fun `inbox filters match ALL UNREAD and CODES correctly`() {
        val readNormal = Conversation(
            threadId = 1L,
            address = "+15550001",
            displayName = "Alex",
            photoUri = null,
            snippet = "See you soon",
            timestamp = 1000L,
            unreadCount = 0,
            messageCount = 2
        )
        val unreadNormal = readNormal.copy(threadId = 2L, unreadCount = 3, timestamp = 2000L)
        val otpThread = readNormal.copy(
            threadId = 3L,
            unreadCount = 0,
            timestamp = 3000L,
            detectedOtp = OtpDetectionResult(isOtp = true, code = "482910", confidence = 0.96f, matchedLabel = "Bank")
        )

        val base = InboxUiState(conversations = listOf(otpThread, unreadNormal, readNormal))
        assertEquals(listOf(3L, 2L, 1L), base.copy(selectedFilter = InboxFilter.ALL).filteredConversations.map { it.threadId })
        assertEquals(listOf(2L), base.copy(selectedFilter = InboxFilter.UNREAD).filteredConversations.map { it.threadId })
        assertEquals(listOf(3L), base.copy(selectedFilter = InboxFilter.CODES).filteredConversations.map { it.threadId })
    }
}
