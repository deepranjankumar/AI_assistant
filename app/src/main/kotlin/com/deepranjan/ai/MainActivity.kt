package com.deepranjan.ai

import android.content.Intent
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import com.deepranjan.ai.ui.AppRoot
import com.deepranjan.ai.ui.AppViewModel
import com.deepranjan.ai.ui.theme.AppTheme

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()
    private val route = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        route.value = intent?.getStringExtra(EXTRA_ROUTE)
        setContent {
            val settings by vm.settings.collectAsState()
            AppTheme(settings.darkTheme) { AppRoot(vm, route.value) { route.value = null } }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        route.value = intent.getStringExtra(EXTRA_ROUTE)
    }

    override fun onResume() {
        super.onResume()
        vm.catchUpNow()
        vm.resumeWakeWord()
        vm.installCopiedFiles()
        // The phone's own speech recognition hears far better than the small model this app carries, but only once
        // the phone has fetched the language. Here, on the app's own screen, the phone is asked to fetch it.
        val graph = (application as App).graph
        lifecycleScope.launch {
            val s = graph.settings.get()
            if (s.phoneSpeech) runCatching { graph.phoneSpeech.makeSure(if (s.sttLanguage == "en") "en-IN" else "hi-IN", fetch = true, tell = graph::note) }
        }
    }

    companion object {
        const val EXTRA_ROUTE = "route"
    }
}
