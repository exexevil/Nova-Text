package com.example.ui.navigation

import android.net.Uri
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.NovaAppContainer
import com.example.ui.archive.ArchivedScreen
import com.example.ui.components.MotionTokens
import com.example.ui.components.rememberReducedMotion
import com.example.ui.compose.ComposeScreen
import com.example.ui.compose.ComposeViewModel
import com.example.ui.conversation.ConversationScreen
import com.example.ui.conversation.ConversationViewModel
import com.example.ui.inbox.InboxScreen
import com.example.ui.inbox.InboxViewModel
import com.example.ui.scheduled.ScheduledMessagesScreen
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.SettingsViewModel
import com.example.ui.spam.SpamBlockedScreen
import com.example.ui.starred.StarredScreen

object NovaRoutes {
    const val INBOX = "inbox"
    const val STARRED = "starred"
    const val SCHEDULED = "scheduled"
    const val ARCHIVED = "archived"
    const val SPAM_BLOCKED = "spam_blocked"
    const val SETTINGS = "settings"
    const val COMPOSE = "compose?initialMessage={initialMessage}"
    const val CONVERSATION = "conversation/{threadId}?address={address}&name={name}"

    fun composeRoute(initialMessage: String = ""): String =
        "compose?initialMessage=${Uri.encode(initialMessage)}"

    fun conversationRoute(threadId: Long, address: String, displayName: String): String =
        "conversation/$threadId?address=${Uri.encode(address)}&name=${Uri.encode(displayName)}"
}

data class ExternalOpenTarget(
    val threadId: Long = -1L,
    val address: String = "",
    val initialBody: String = "",
    val token: Long = 0L
)

@Composable
fun NovaNavGraph(
    container: NovaAppContainer,
    externalTarget: ExternalOpenTarget?,
    onExternalTargetConsumed: () -> Unit,
    inboxViewModel: InboxViewModel,
    settingsViewModel: SettingsViewModel,
    onRequestDefaultSmsRole: () -> Unit,
    onRequestCorePermissions: () -> Unit,
    onRequestNotificationPermission: () -> Unit
) {
    val navController = rememberNavController()
    val reducedMotion = rememberReducedMotion()

    LaunchedEffect(externalTarget?.token) {
        val target = externalTarget ?: return@LaunchedEffect
        if (target.token == 0L) return@LaunchedEffect
        when {
            target.threadId >= 0L && target.address.isNotBlank() -> {
                navController.navigate(
                    NovaRoutes.conversationRoute(target.threadId, target.address, target.address)
                ) {
                    launchSingleTop = true
                }
            }
            target.address.isNotBlank() -> {
                val tid = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    container.providerDataSource.getOrCreateThreadId(setOf(target.address))
                }
                if (tid >= 0L && target.initialBody.isBlank()) {
                    navController.navigate(
                        NovaRoutes.conversationRoute(tid, target.address, target.address)
                    )
                } else {
                    navController.navigate(NovaRoutes.composeRoute(target.initialBody))
                }
            }
            target.initialBody.isNotBlank() -> {
                navController.navigate(NovaRoutes.composeRoute(target.initialBody))
            }
        }
        onExternalTargetConsumed()
    }

    NavHost(
        navController = navController,
        startDestination = NovaRoutes.INBOX,
        enterTransition = {
            slideInHorizontally(
                animationSpec = MotionTokens.navEnterSpec(reducedMotion),
                initialOffsetX = { (it * 0.14f).toInt() }
            ) + fadeIn(animationSpec = MotionTokens.navEnterSpec(reducedMotion))
        },
        exitTransition = {
            slideOutHorizontally(
                animationSpec = MotionTokens.navExitSpec(reducedMotion),
                targetOffsetX = { -(it * 0.06f).toInt() }
            ) + fadeOut(animationSpec = MotionTokens.navExitSpec(reducedMotion))
        },
        popEnterTransition = {
            slideInHorizontally(
                animationSpec = MotionTokens.navEnterSpec(reducedMotion),
                initialOffsetX = { -(it * 0.06f).toInt() }
            ) + fadeIn(animationSpec = MotionTokens.navEnterSpec(reducedMotion))
        },
        popExitTransition = {
            slideOutHorizontally(
                animationSpec = MotionTokens.navExitSpec(reducedMotion),
                targetOffsetX = { (it * 0.14f).toInt() }
            ) + fadeOut(animationSpec = MotionTokens.navExitSpec(reducedMotion))
        }
    ) {
        composable(NovaRoutes.INBOX) {
            InboxScreen(
                viewModel = inboxViewModel,
                onOpenConversation = { threadId, address, displayName ->
                    navController.navigate(NovaRoutes.conversationRoute(threadId, address, displayName))
                },
                onNewMessage = {
                    navController.navigate(NovaRoutes.composeRoute())
                },
                onOpenStarred = {
                    navController.navigate(NovaRoutes.STARRED)
                },
                onOpenScheduled = {
                    navController.navigate(NovaRoutes.SCHEDULED)
                },
                onOpenArchived = {
                    navController.navigate(NovaRoutes.ARCHIVED)
                },
                onOpenSpamBlocked = {
                    navController.navigate(NovaRoutes.SPAM_BLOCKED)
                },
                onOpenSettings = {
                    settingsViewModel.refresh()
                    navController.navigate(NovaRoutes.SETTINGS)
                },
                onRequestDefaultSmsRole = onRequestDefaultSmsRole,
                onRequestCorePermissions = onRequestCorePermissions,
                onRequestNotificationPermission = onRequestNotificationPermission
            )
        }

        composable(NovaRoutes.STARRED) {
            StarredScreen(
                repository = container.smsRepository,
                onBack = { navController.popBackStack() },
                onOpenConversation = { threadId, address, displayName ->
                    navController.navigate(NovaRoutes.conversationRoute(threadId, address, displayName))
                }
            )
        }

        composable(NovaRoutes.SCHEDULED) {
            ScheduledMessagesScreen(
                repository = container.smsRepository,
                scheduledManager = container.scheduledMessageManager,
                reminderManager = container.reminderManager,
                onBack = { navController.popBackStack() },
                onOpenConversation = { threadId, address, displayName ->
                    navController.navigate(NovaRoutes.conversationRoute(threadId, address, displayName))
                }
            )
        }

        composable(
            route = NovaRoutes.CONVERSATION,
            arguments = listOf(
                navArgument("threadId") { type = NavType.LongType },
                navArgument("address") { type = NavType.StringType; defaultValue = "" },
                navArgument("name") { type = NavType.StringType; defaultValue = "" }
            )
        ) { backStackEntry ->
            val threadId = backStackEntry.arguments?.getLong("threadId") ?: -1L
            val address = backStackEntry.arguments?.getString("address").orEmpty()
            val name = backStackEntry.arguments?.getString("name").orEmpty().ifBlank { address }
            val vm: ConversationViewModel = viewModel(
                key = "convo_$threadId",
                factory = ConversationViewModel.Factory(
                    repository = container.smsRepository,
                    threadId = threadId,
                    address = address,
                    displayName = name,
                    scheduledMessageManager = container.scheduledMessageManager,
                    reminderManager = container.reminderManager,
                    appScope = container.appScope
                )
            )
            ConversationScreen(
                viewModel = vm,
                onBack = { navController.popBackStack() },
                onForward = { body ->
                    navController.navigate(NovaRoutes.composeRoute(body))
                }
            )
        }

        composable(
            route = NovaRoutes.COMPOSE,
            arguments = listOf(
                navArgument("initialMessage") { type = NavType.StringType; defaultValue = "" }
            )
        ) { backStackEntry ->
            val initialMsg = backStackEntry.arguments?.getString("initialMessage").orEmpty()
            val vm: ComposeViewModel = viewModel(
                factory = ComposeViewModel.Factory(
                    repository = container.smsRepository,
                    initialMessage = initialMsg,
                    scheduledMessageManager = container.scheduledMessageManager
                )
            )
            ComposeScreen(
                viewModel = vm,
                onBack = { navController.popBackStack() },
                onOpenThread = { threadId, address, displayName ->
                    navController.navigate(NovaRoutes.conversationRoute(threadId, address, displayName)) {
                        popUpTo(NovaRoutes.INBOX)
                    }
                }
            )
        }

        composable(NovaRoutes.ARCHIVED) {
            ArchivedScreen(
                viewModel = inboxViewModel,
                onBack = { navController.popBackStack() },
                onOpenConversation = { threadId, address, displayName ->
                    navController.navigate(NovaRoutes.conversationRoute(threadId, address, displayName))
                }
            )
        }

        composable(NovaRoutes.SPAM_BLOCKED) {
            SpamBlockedScreen(
                viewModel = inboxViewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable(NovaRoutes.SETTINGS) {
            SettingsScreen(
                viewModel = settingsViewModel,
                onBack = { navController.popBackStack() },
                onOpenSpamBlocked = { navController.navigate(NovaRoutes.SPAM_BLOCKED) },
                onRequestDefaultSmsRole = onRequestDefaultSmsRole,
                onRequestNotificationPermission = onRequestNotificationPermission
            )
        }
    }
}
