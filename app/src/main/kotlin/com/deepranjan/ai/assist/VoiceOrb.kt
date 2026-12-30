package com.deepranjan.ai.assist

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.deepranjan.ai.ui.theme.Accent
import com.deepranjan.ai.voice.VoiceTurn
import kotlinx.coroutines.flow.StateFlow

/**
 * Shows at a glance what the assistant is doing: it follows the user's voice while listening,
 * turns while working and breathes while speaking. Tapping it always means "your turn now".
 */
@Composable
fun VoiceOrb(phase: VoiceTurn.Phase, level: StateFlow<Float>, onTap: () -> Unit, modifier: Modifier = Modifier) {
    val listening = phase == VoiceTurn.Phase.LISTENING || phase == VoiceTurn.Phase.WAITING_FOR_ANSWER || phase == VoiceTurn.Phase.FOLLOW_UP
    val heard by level.collectAsState()
    val voice by animateFloatAsState(if (listening) heard else 0f, spring(stiffness = Spring.StiffnessMediumLow), label = "voice")
    val time = rememberInfiniteTransition(label = "orb")
    val turn by time.animateFloat(0f, 360f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "turn")
    val breath by time.animateFloat(0f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "breath")
    val primary = MaterialTheme.colorScheme.primary
    val description = when {
        listening -> "Listening. Tap when you have finished speaking"
        phase == VoiceTurn.Phase.DONE -> "Tap to speak"
        else -> "Tap to interrupt and speak"
    }
    Canvas(modifier.size(96.dp).clickable(remember { MutableInteractionSource() }, null, role = Role.Button, onClick = onTap).semantics { contentDescription = description }) {
        val swell = when {
            listening -> 0.15f + voice * 0.85f
            phase == VoiceTurn.Phase.SPEAKING -> 0.2f + breath * 0.45f
            phase == VoiceTurn.Phase.WORKING -> 0.25f
            else -> 0f
        }
        val core = size.minDimension * 0.27f
        val room = size.minDimension / 2 - core
        drawCircle(primary.copy(alpha = 0.14f), core + room * swell)
        drawCircle(Accent.copy(alpha = 0.22f), core + room * swell * 0.55f)
        val fill = Brush.linearGradient(listOf(primary, Accent), Offset(center.x - core, center.y - core), Offset(center.x + core, center.y + core))
        rotate(if (phase == VoiceTurn.Phase.WORKING) turn else 0f) { drawCircle(fill, core) }
    }
}
