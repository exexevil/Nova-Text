package com.example.ui.components

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.sms.PendingDeletionManager
import com.example.domain.model.PendingDeletion
import com.example.domain.model.PendingDeletionType
import kotlinx.coroutines.delay

/**
 * Polished floating three-second Undo banner with a smooth, restrained countdown bar.
 * Driven strictly by the authoritative monotonic deadline in [PendingDeletion].
 */
@Composable
fun PendingDeletionUndoBar(
    pendingItems: List<PendingDeletion>,
    onUndo: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val active = pendingItems.lastOrNull()
    val reducedMotion = rememberReducedMotion()

    AnimatedVisibility(
        visible = active != null,
        enter = slideInVertically(
            animationSpec = MotionTokens.snackbarEnterSpec(reducedMotion),
            initialOffsetY = { it / 2 }
        ) + fadeIn(MotionTokens.snackbarEnterSpec(reducedMotion)),
        exit = slideOutVertically(
            animationSpec = MotionTokens.snackbarExitSpec(reducedMotion),
            targetOffsetY = { it / 2 }
        ) + fadeOut(MotionTokens.snackbarExitSpec(reducedMotion)),
        modifier = modifier
    ) {
        if (active != null) {
            var progress by remember(active.id) { mutableFloatStateOf(1f) }
            LaunchedEffect(active.id, active.deadlineElapsedMs) {
                val total = PendingDeletionManager.UNDO_DURATION_MS.toFloat()
                while (true) {
                    val remaining = (active.deadlineElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                    progress = (remaining / total).coerceIn(0f, 1f)
                    if (remaining <= 0L) break
                    delay(32L)
                }
            }

            val messageText = when {
                pendingItems.size > 1 -> stringResource(R.string.undo_deleting_multiple, pendingItems.size)
                active.targetType == PendingDeletionType.CONVERSATION -> stringResource(R.string.undo_deleting_conversation)
                else -> stringResource(R.string.undo_deleting_message)
            }

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.inverseSurface,
                contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                shadowElevation = 6.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .testTag("undo_deletion_bar")
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 18.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = messageText,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            onClick = { onUndo(active.id) },
                            modifier = Modifier.testTag("undo_delete_button")
                        ) {
                            Text(
                                text = stringResource(R.string.action_undo),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.inversePrimary
                            )
                        }
                    }
                    LinearProgressIndicator(
                        progress = { progress },
                        color = MaterialTheme.colorScheme.inversePrimary,
                        trackColor = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.14f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp))
                    )
                }
            }
        }
    }
}
