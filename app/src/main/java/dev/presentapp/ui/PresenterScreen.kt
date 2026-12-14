package dev.presentapp.ui

import android.content.res.Configuration
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import dev.presentapp.SessionConfirmation
import dev.presentapp.elapsedMs
import dev.presentapp.formatElapsedTime
import dev.presentapp.formatRemainingTime
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.unit.dp
import dev.presentapp.PresenterUiState
import dev.presentapp.PresenterViewModel
import dev.presentapp.SlidePanel

@Composable
fun PresenterScreen(state: PresenterUiState, model: PresenterViewModel) {
    val deck = state.deck ?: return
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var jumping by rememberSaveable { mutableStateOf(false) }
    var jumpText by rememberSaveable { mutableStateOf("") }
    var jumpError by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TimerStrip(state, model)
        Box(Modifier.weight(1f).fillMaxWidth().onSizeChanged { size ->
            model.setRenderSize(if (landscape) size.width * 2 / 3 else size.width, if (landscape) size.height else size.height * 2 / 3)
        }) {
            if (landscape) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Slide("Current", state.current, model::retryRender, Modifier.weight(2f).fillMaxHeight())
                    Slide("Next", state.next, model::retryRender, Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Slide("Current", state.current, model::retryRender, Modifier.weight(2f).fillMaxWidth())
                    Slide("Next", state.next, model::retryRender, Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton(onClick = model::previous, enabled = deck.pageIndex > 0, modifier = Modifier.weight(1f).heightIn(min = 48.dp), contentPadding = PaddingValues(8.dp)) { Text("Previous") }
            TextButton(onClick = { jumpText = ""; jumpError = false; jumping = true }, modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { contentDescription = "Slide ${deck.pageIndex + 1} of ${deck.pageCount}. Jump to slide" }) { Text("${deck.pageIndex + 1} / ${deck.pageCount}") }
            Button(onClick = model::next, enabled = deck.pageIndex + 1 < deck.pageCount, modifier = Modifier.weight(1f).heightIn(min = 48.dp), contentPadding = PaddingValues(8.dp)) { Text("Next") }
        }
    }
    if (jumping) {
        val submitJump = {
            val number = jumpText.toIntOrNull()
            if (number != null && model.goToPage(number)) jumping = false else jumpError = true
        }
        Dialog(onDismissRequest = { jumping = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(16.dp), contentAlignment = Alignment.Center) {
                Surface(Modifier.widthIn(max = 560.dp).fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(value = jumpText, onValueChange = { jumpText = it; jumpError = false },
                                label = { Text("Jump to slide") }, modifier = Modifier.weight(1f), singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { submitJump() }), isError = jumpError)
                            TextButton(onClick = { jumping = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
                            Button(onClick = submitJump, modifier = Modifier.heightIn(min = 48.dp)) { Text("Go") }
                        }
                        if (jumpError) Text("Enter a slide number from 1 to ${deck.pageCount}.",
                            modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                            color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
    state.confirmation?.let { action ->
        val resetting = action == SessionConfirmation.RESET
        AlertDialog(onDismissRequest = model::cancelConfirmation,
            title = { Text(if (resetting) "Reset timer?" else "End session?") },
            text = { Text(if (resetting) "Return to the full duration and zero elapsed time? The slide stays unchanged." else "Clear the timer and return to setup? Your slide position is retained.") },
            confirmButton = { TextButton(onClick = model::confirmAction) { Text(if (resetting) "Reset" else "End session") } },
            dismissButton = { TextButton(onClick = model::cancelConfirmation) { Text("Cancel") } })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimerStrip(state: PresenterUiState, model: PresenterViewModel) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, state.timer) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            do {
                now = SystemClock.elapsedRealtime()
                delay(200)
            } while (state.timer.runningSinceMs != null)
        }
    }
    val elapsed = elapsedMs(state.timer, maxOf(now, state.timer.runningSinceMs ?: now))
    var menu by remember { mutableStateOf(false) }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(0.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Column {
            Text(formatRemainingTime(state.timer.durationMs, elapsed), style = MaterialTheme.typography.headlineLarge,
                color = if (elapsed >= state.timer.durationMs) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            Text("Elapsed ${formatElapsedTime(elapsed)}", style = MaterialTheme.typography.bodyMedium)
        }
        Button(onClick = model::startOrPauseTimer, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(if (state.timer.runningSinceMs != null) "Pause" else if (state.timer.accumulatedMs > 0) "Resume" else "Start")
        }
        Box {
            TextButton(onClick = { menu = true }, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Session options" }) { Text("More") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Reset") }, onClick = { menu = false; model.resetTimer() })
                DropdownMenuItem(text = { Text("End session") }, onClick = { menu = false; model.endSession() })
            }
        }
    }
}

@Composable
private fun Slide(label: String, panel: SlidePanel?, onRetry: () -> Unit, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Surface(Modifier.weight(1f).fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                when {
                    panel == null -> Text("End of presentation", modifier = Modifier.padding(8.dp))
                    panel.failed -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Could not display slide ${panel.pageIndex + 1}.", modifier = Modifier.padding(8.dp))
                        TextButton(onClick = onRetry) { Text("Retry") }
                    }
                    panel.bitmap != null -> Image(panel.bitmap.asImageBitmap(), "$label slide ${panel.pageIndex + 1}", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    else -> Text("Loading slide ${panel.pageIndex + 1}…", modifier = Modifier.padding(8.dp))
                }
            }
        }
    }
}
