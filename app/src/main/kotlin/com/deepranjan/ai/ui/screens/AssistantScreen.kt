package com.deepranjan.ai.ui.screens

import androidx.compose.ui.platform.testTag
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.deepranjan.ai.ui.AppViewModel
import com.deepranjan.ai.ui.EmptyState
import com.deepranjan.ai.ui.Muted
import com.deepranjan.ai.ui.TimeFmt
import com.deepranjan.ai.ui.theme.Accent

@Composable
fun AssistantScreen(vm: AppViewModel, nav: NavHostController) {
    val chat by vm.chat.collectAsState()
    val busy by vm.busy.collectAsState()
    val partial by vm.partial.collectAsState()
    val listening by vm.listening.collectAsState()
    val speaking by vm.speaking.collectAsState()
    val level by vm.micLevel.collectAsState()
    val status by vm.aiStatus.collectAsState()
    val states by vm.modelStates.collectAsState()
    var text by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.listen() else vm.toast("Microphone permission is needed for voice input.")
    }
    val hasLlm = states.any { (id, s) -> id.startsWith("llm-") && s is com.deepranjan.ai.ai.InstallState.Installed } || vm.customModels.collectAsState().value.any { it.kind == com.deepranjan.ai.ai.ModelKind.LLM }

    LaunchedEffect(Unit) { vm.warmUpAssistant() }
    val awaiting by vm.awaitingAnswer.collectAsState()
    LaunchedEffect(chat.size, partial) { if (chat.isNotEmpty()) list.animateScrollToItem(chat.size - 1 + if (partial.isNotEmpty() || busy) 1 else 0) }

    Column(Modifier.fillMaxSize().imePadding()) {
        if (!hasLlm) {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Muted("Basic mode: no AI model installed. Tasks, reminders, meetings and your plan still work.", Modifier.weight(1f))
                TextButton(onClick = { nav.navigate("models") }) { Text("Install") }
            }
        }
        Box(Modifier.weight(1f)) {
            if (chat.isEmpty() && !busy) EmptyState("Talk or type in Hindi, English or Hinglish",
                "Try: \"कल मुझे distributor से मिलना है\" or \"Remind me to call the bank at 4 pm\" or \"What is planned for today?\"")
            LazyColumn(state = list, modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(chat, key = { it.id }) { m ->
                    Bubble(fromUser = m.fromUser, text = m.text, time = m.at.format(TimeFmt), onSpeak = if (!m.fromUser && m.speechHi.isNotBlank()) ({ vm.speak(m.speechHi) }) else null)
                }
                if (busy) item { Bubble(false, partial.ifBlank { status.busy?.let { "$it…" } ?: "Working…" }, "", null) }
                item { Spacer(Modifier.height(8.dp)) }
            }
        }
        if (listening) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Muted("Listening… speak now. It stops when you pause.")
                LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), color = Accent)
            }
        }
        if (awaiting && !busy && !listening) {
            // The assistant asked something ("Send it?"). Nothing happens until one of these, or a spoken or typed answer.
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.Button(onClick = { vm.send("yes") }, modifier = Modifier.testTag("answer-yes")) { Text("Yes, go ahead") }
                androidx.compose.material3.OutlinedButton(onClick = { vm.send("no") }, modifier = Modifier.testTag("answer-no")) { Text("No, cancel") }
            }
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = text, onValueChange = { text = it }, modifier = Modifier.weight(1f), placeholder = { Text("Message") }, maxLines = 4,
                shape = RoundedCornerShape(24.dp), enabled = !busy && !listening,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { vm.send(text); text = "" })
            )
            if (text.isBlank()) {
                FilledIconButton(
                    onClick = {
                        when {
                            listening -> vm.stopListening()
                            speaking -> vm.stopSpeaking()
                            busy -> vm.cancelGeneration()
                            else -> micPermission.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    modifier = Modifier.size(52.dp), shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = if (listening) Accent else MaterialTheme.colorScheme.primary)
                ) { Icon(if (listening || speaking || busy) Icons.Outlined.Stop else Icons.Outlined.Mic, if (listening) "Stop listening" else "Speak") }
            } else {
                FilledIconButton(onClick = { vm.send(text); text = "" }, modifier = Modifier.size(52.dp), shape = CircleShape, enabled = !busy) {
                    Icon(Icons.AutoMirrored.Outlined.Send, "Send")
                }
            }
        }
    }
}

@Composable
private fun Bubble(fromUser: Boolean, text: String, time: String, onSpeak: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (fromUser) Arrangement.End else Arrangement.Start) {
        Column(
            Modifier.widthIn(max = 340.dp).clip(RoundedCornerShape(18.dp))
                .background(if (fromUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer)
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            SelectionContainer { Text(text, style = MaterialTheme.typography.bodyLarge) }
            if (time.isNotEmpty() || onSpeak != null) Row(verticalAlignment = Alignment.CenterVertically) {
                Muted(time)
                if (onSpeak != null) {
                    Spacer(Modifier.width(4.dp))
                    IconButton(onClick = onSpeak, modifier = Modifier.size(28.dp)) { Icon(Icons.AutoMirrored.Outlined.VolumeUp, "Speak in Hindi", Modifier.size(16.dp)) }
                }
            }
        }
    }
}
