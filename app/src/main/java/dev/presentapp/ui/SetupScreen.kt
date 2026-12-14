package dev.presentapp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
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
    }
}
