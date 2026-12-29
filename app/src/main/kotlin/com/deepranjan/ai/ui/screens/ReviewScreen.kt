package com.deepranjan.ai.ui.screens

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.deepranjan.ai.core.review.ReviewAnswers
import com.deepranjan.ai.core.review.ReviewQuestions
import com.deepranjan.ai.core.speech.HindiSpeech
import com.deepranjan.ai.ui.AppViewModel
import com.deepranjan.ai.ui.Muted
import com.deepranjan.ai.ui.ReportBlock
import com.deepranjan.ai.ui.SectionCard
import com.deepranjan.ai.ui.theme.Accent

@Composable
fun ReviewScreen(vm: AppViewModel, nav: NavHostController) {
    val s by vm.settings.collectAsState()
    val result by vm.reviewResult.collectAsState()
    val busy by vm.reviewBusy.collectAsState()
    val listening by vm.listening.collectAsState()
    val transcribing by vm.busy.collectAsState()
    val answers = remember { mutableStateOf(List(5) { "" }) }
    var dictateInto by remember { mutableStateOf(-1) }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val i = dictateInto
        if (granted && i >= 0) vm.dictate { heard -> answers.value = answers.value.toMutableList().also { it[i] = (it[i] + " " + heard).trim() } }
    }
    // The assistant opens the review by asking, aloud in Hindi, how the day was.
    LaunchedEffect(Unit) { if (result == null && s.speakReplies) vm.speak(HindiSpeech.eveningOpening(s.planner.userNameHi)) }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val r = result
        if (r == null) {
            Text(ReviewQuestions.opening(s.planner.userName), style = MaterialTheme.typography.headlineMedium)
            Muted("Answer by typing or speaking, in Hindi, English or Hinglish. Skip anything that does not apply.")
            ReviewQuestions.questions.forEachIndexed { i, q ->
                SectionCard {
                    Row {
                        Column(Modifier.weight(1f)) { Text(q, style = MaterialTheme.typography.titleMedium); Muted(HindiSpeech.reviewQuestionsHi[i]) }
                        IconButton(onClick = { if (listening) vm.stopListening() else { dictateInto = i; mic.launch(Manifest.permission.RECORD_AUDIO) } }) {
                            Icon(if (listening && dictateInto == i) Icons.Outlined.Stop else Icons.Outlined.Mic, "Speak the answer", tint = if (listening && dictateInto == i) Accent else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(answers.value[i], { v -> answers.value = answers.value.toMutableList().also { it[i] = v } }, modifier = Modifier.fillMaxWidth(), minLines = 2,
                        placeholder = { Text(if (listening && dictateInto == i) "Listening…" else if (transcribing && dictateInto == i) "Writing down what you said…" else "Your answer") })
                }
            }
            if (busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Muted("Understanding your review and preparing tomorrow…") }
            Button(enabled = !busy && !listening, modifier = Modifier.fillMaxWidth(), onClick = {
                val a = answers.value
                vm.submitReview(ReviewAnswers(a[0], a[1], a[2], a[3], a[4]))
            }) { Text("Finish review and plan tomorrow") }
        } else {
            val o = r.outcome
            Text("Review complete", style = MaterialTheme.typography.headlineMedium)
            if (!r.usedModel) Muted("No AI model was available, so your answers were recorded in your own words, without translation or lessons.")

            if (o.uncertainCompletions.isNotEmpty()) SectionCard("Please confirm") {
                o.uncertainCompletions.forEach { c ->
                    val t = c.task ?: return@forEach
                    Text("You said: \"${c.said}\"")
                    Muted("Did you finish the task \"${t.title}\"?")
                    Row { TextButton(onClick = { vm.confirmCompleted(t, c.said, true) }) { Text("Yes, mark done") }; TextButton(onClick = { vm.confirmCompleted(t, c.said, false) }) { Text("No") } }
                }
            }
            if (o.toAsk.isNotEmpty()) SectionCard("Still relevant?") {
                Muted("These were not finished and may no longer be needed, so they were not moved to tomorrow automatically.")
                o.toAsk.forEach { d ->
                    Spacer(Modifier.height(8.dp))
                    Text(d.task.title)
                    Muted(d.reason)
                    Row { TextButton(onClick = { vm.resolveStale(d.task, keep = true) }) { Text("Keep for tomorrow") }; TextButton(onClick = { vm.resolveStale(d.task, keep = false) }) { Text("Drop it", color = Accent) } }
                }
            }
            SectionCard("What changed") {
                Text("${o.toComplete.size} task(s) marked completed")
                Text("${o.toCarry.size} unfinished task(s) moved to tomorrow")
                Text("${o.newTasks.size} new task(s) or commitment(s) added")
                Text("${o.newDecisions.size} decision(s) saved")
                Text("Tomorrow's plan is ready")
            }
            SectionCard { ReportBlock(o.report.english()) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.planDate.value = o.date.plusDays(1); vm.clearReview(); nav.navigate("planner") }) { Text("See tomorrow's plan") }
                OutlinedButton(onClick = { vm.clearReview(); nav.popBackStack() }) { Text("Done") }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
