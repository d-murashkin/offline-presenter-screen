package dev.presentapp

import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.presentapp.ui.SetupScreen
import dev.presentapp.ui.PresenterScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT))
        setContent {
            val model: PresenterViewModel = viewModel()
            val state by model.state.collectAsStateWithLifecycle()
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), model::importPdf)
            BackHandler(state.presenterOpen) { model.endSession() }
            DisposableEffect(state.presenterOpen) {
                if (state.presenterOpen) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            }
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.safeDrawingPadding().imePadding()) {
                        state.message?.let { message ->
                            Card(Modifier.fillMaxWidth().padding(12.dp)) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(message)
                                    TextButton(onClick = model::dismissMessage) { Text("Dismiss") }
                                }
                            }
                        }
                        if (state.presenterOpen) {
                            PresenterScreen(state, model)
                        } else {
                            SetupScreen(state, { picker.launch(arrayOf("application/pdf")) }, model::setDuration, model::openPresenter)
                        }
                    }
                }
            }
        }
    }
}
