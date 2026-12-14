package dev.presentapp.ui

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.presentapp.PresenterUiState
import dev.presentapp.R

@Composable
fun SetupScreen(state: PresenterUiState, onImport: () -> Unit, onDuration: (String) -> Unit, onOpen: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineLarge)
        Text("Advance slides here independently of the conference PC. Export PowerPoint or Impress slides to PDF before importing.")
        if (state.loading || state.importing) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(if (state.importing) "Importing PDF…" else "Loading presentation…")
        }
        state.deck?.let { deck ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(deck.displayName, style = MaterialTheme.typography.titleLarge)
                    Text("${deck.pageCount} ${if (deck.pageCount == 1) "slide" else "slides"} • Last position ${deck.pageIndex + 1} / ${deck.pageCount}")
                    Text("Private copy ready for offline use")
                }
            }
        }
        Button(onClick = onImport, enabled = !state.loading && !state.importing, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("Import PDF")
        }
        OutlinedTextField(
            value = state.durationText, onValueChange = onDuration,
            label = { Text("Talk duration (minutes)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true, enabled = !state.loading && !state.importing,
            isError = state.durationMinutes == null,
            supportingText = { Text(if (state.durationMinutes == null) "Enter a duration from 1 to 240 minutes." else "1–240 minutes. Start the timer when you are ready.") },
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = onOpen,
            enabled = state.deck != null && state.durationMinutes != null && !state.loading && !state.importing,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text("Open presenter") }
        val showShare = rememberSaveable { mutableStateOf(false) }
        TextButton(onClick = { showShare.value = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text("Share app")
        }
        if (showShare.value) {
            ShareAppDialog(onDismiss = { showShare.value = false })
        }
    }
}

// Regenerate repository_qr.png with qrencode -l Q -s 12 -m 4 when changing this URL.
private const val REPOSITORY_URL = "https://github.com/d-murashkin/offline-presenter-screen"

@Composable
private fun ShareAppDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.app_name)) },
        text = {
            BoxWithConstraints {
                // Keep the entire code visible even when the URL must scroll.
                val qrSize = minOf(240.dp, maxWidth, maxHeight)
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Image(
                        painter = painterResource(R.drawable.repository_qr),
                        contentDescription = "Scan to open the app on GitHub",
                        modifier = Modifier.size(qrSize),
                    )
                    Text(REPOSITORY_URL)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, REPOSITORY_URL)
                }
                context.startActivity(Intent.createChooser(send, null))
            }) { Text("Share link") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
