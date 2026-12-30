package com.deepranjan.ai.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.deepranjan.ai.ui.AppViewModel
import com.deepranjan.ai.ui.Muted
import com.deepranjan.ai.ui.SectionCard

@Composable
fun OnboardingScreen(vm: AppViewModel) {
    var name by remember { mutableStateOf("Deepranjan") }
    var nameHi by remember { mutableStateOf("दीपरंजन") }
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.finishOnboarding(name, nameHi) }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Spacer(Modifier.height(24.dp))
            Text("YOUR PRIVATE EXECUTIVE ASSISTANT", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Plans your day, remembers what matters, and never leaves this phone.", style = MaterialTheme.typography.headlineMedium)
            SectionCard("How it works") {
                Text("• Everything is stored encrypted on this phone. There is no account and no cloud.")
                Text("• The AI models run on the phone itself. They are installed once from Settings > AI models, then no internet is needed.")
                Text("• Screen text is English; spoken replies are Hindi. You can speak or type in Hindi, English or Hinglish.")
                Text("• Meetings are recorded only when you start a recording, with a visible indicator.")
                Text("• Calls and messages are off until you switch on Phone actions in Settings. A reply is sent only after you have heard it and said yes. It never spends money.")
            }
            OutlinedTextField(name, { name = it }, label = { Text("What should I call you?") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(nameHi, { nameHi = it }, label = { Text("Your name in Hindi (for speech)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Muted("Next, Android will ask to allow notifications. They are how the morning briefing and reminders reach you.")
            Button(onClick = {
                if (Build.VERSION.SDK_INT >= 33) notify.launch(Manifest.permission.POST_NOTIFICATIONS) else vm.finishOnboarding(name, nameHi)
            }, modifier = Modifier.fillMaxWidth()) { Text("Get started") }
        }
    }
}
