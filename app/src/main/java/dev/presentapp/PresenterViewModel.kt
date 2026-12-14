package dev.presentapp

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PresenterUiState(
    val loading: Boolean = true,
    val importing: Boolean = false,
    val deck: Deck? = null,
    val durationText: String = DEFAULT_DURATION_MINUTES.toString(),
    val presenterOpen: Boolean = false,
    val message: String? = null,
    val current: SlidePanel? = null,
    val next: SlidePanel? = null,
    val timer: TimerState = TimerState(DEFAULT_DURATION_MINUTES * 60_000L, 0, null),
    val confirmation: SessionConfirmation? = null,
) {
    val durationMinutes: Int? get() = durationText.toIntOrNull()?.takeIf { it in 1..240 }
}

data class SlidePanel(val pageIndex: Int, val bitmap: Bitmap? = null, val failed: Boolean = false)
enum class SessionConfirmation { RESET, END }


class PresenterViewModel(application: Application, private val saved: SavedStateHandle) : AndroidViewModel(application) {
    private val store = DeckStore.forApplication(application)
    private val mutableState = MutableStateFlow(PresenterUiState())
    val state = mutableState.asStateFlow()
    private val renderer = PdfPageRenderer()
    private val renderRequests = Channel<RenderRequest?>(Channel.CONFLATED)
    private var latestRequest: RenderRequest? = null
    private var renderGeneration = 0L
    private var renderWidth = 0
    private var renderHeight = 0
    private var sessionBootCount: Int? = null
    private var pendingImport: Uri? = null
    private var lastValidDurationMinutes = DEFAULT_DURATION_MINUTES

    init {
        viewModelScope.launch {
            for (request in renderRequests) {
                if (request == null) { renderer.close(); continue }
                if (request != latestRequest) continue
                try {
                    renderer.open(store.fileFor(checkNotNull(state.value.deck)))
                    renderer.retainNeighborhood(request.pageIndex)
                    val count = state.value.deck?.pageCount ?: continue
                    for (offset in 0..2) {
                        val index = when (offset) { 0 -> request.pageIndex; 1 -> request.pageIndex + 1; else -> request.pageIndex - 1 }
                        if (index !in 0 until count) continue
                        if (request != latestRequest) break
                        val panel = try { SlidePanel(index, renderer.render(index, request.width, request.height)) }
                        catch (error: Exception) {
                            if (error is CancellationException) throw error
                            SlidePanel(index, failed = true)
                        }
                        if (request != latestRequest) break
                        mutableState.update {
                            when (index) {
                                request.pageIndex -> it.copy(current = panel)
                                request.pageIndex + 1 -> it.copy(next = panel)
                                else -> it
                            }
                        }
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    if (request == latestRequest) mutableState.update { it.copy(current = SlidePanel(request.pageIndex, failed = true), next = it.next?.copy(failed = true)) }
                }
            }
        }
        viewModelScope.launch {
            try {
                val deck = store.load()
                lastValidDurationMinutes = deck?.durationMinutes ?: DEFAULT_DURATION_MINUTES
                mutableState.update { it.copy(loading = false, deck = deck, durationText = lastValidDurationMinutes.toString()) }
                restoreSession(deck)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                mutableState.update { it.copy(loading = false, message = error.message ?: "The saved presentation is unavailable. Import the PDF again.") }
            }
            pendingImport?.let { uri ->
                pendingImport = null
                importPdf(uri)
            }
        }
    }

    fun setDuration(text: String) {
        if (state.value.presenterOpen || state.value.importing) return
        mutableState.update { it.copy(durationText = text) }
        lastValidDurationMinutes = state.value.durationMinutes ?: return
        persistPosition()
    }

    fun importPdf(uri: Uri?) {
        if (uri == null) return
        if (state.value.loading) { pendingImport = uri; return }
        if (state.value.importing || state.value.presenterOpen) return
        val durationMinutes = lastValidDurationMinutes
        mutableState.update { it.copy(importing = true, message = null) }
        viewModelScope.launch {
            try {
                val deck = store.importPdf(uri, durationMinutes)
                mutableState.update { it.copy(importing = false, deck = deck) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                mutableState.update { it.copy(importing = false, message = error.message ?: "Could not import this PDF. Check access and available storage, then try again.") }
            }
        }
    }

    fun openPresenter() {
        if (state.value.deck == null || state.value.durationMinutes == null || state.value.importing) return
        sessionBootCount = bootCount()
        mutableState.update { it.copy(presenterOpen = true, timer = TimerState(checkNotNull(it.durationMinutes) * 60_000L, 0, null)) }
        saveSession()
        persistPosition()
        requestRender()
    }

    fun endSession() {
        if (needsConfirmation()) mutableState.update { it.copy(confirmation = SessionConfirmation.END) }
        else finishSession()
    }

    private fun finishSession() {
        latestRequest = null
        renderRequests.trySend(null)
        mutableState.update { it.copy(presenterOpen = false, current = null, next = null, timer = reset(it.timer), confirmation = null) }
        saveSession()
        persistPosition()
    }

    fun startOrPauseTimer() {
        if (!state.value.presenterOpen) return
        val now = SystemClock.elapsedRealtime()
        mutableState.update { it.copy(timer = if (it.timer.runningSinceMs == null) startOrResume(it.timer, now) else pause(it.timer, now)) }
        saveSession()
    }

    fun resetTimer() {
        if (needsConfirmation()) mutableState.update { it.copy(confirmation = SessionConfirmation.RESET) }
        else performReset()
    }

    private fun performReset() {
        mutableState.update { it.copy(timer = reset(it.timer), confirmation = null) }
        saveSession()
    }

    fun cancelConfirmation() { mutableState.update { it.copy(confirmation = null) } }
    fun confirmAction() {
        when (state.value.confirmation) {
            SessionConfirmation.END -> finishSession()
            SessionConfirmation.RESET -> performReset()
            null -> Unit
        }
    }

    private fun needsConfirmation(): Boolean =
        state.value.timer.runningSinceMs != null || elapsedMs(state.value.timer, SystemClock.elapsedRealtime()) > 0

    private fun bootCount(): Int? = try {
        Settings.Global.getInt(getApplication<Application>().contentResolver, Settings.Global.BOOT_COUNT)
    } catch (_: Exception) { null }

    private fun saveSession() {
        val current = state.value
        saved["presenterOpen"] = current.presenterOpen
        saved["deckFileName"] = current.deck?.fileName
        saved["pageIndex"] = current.deck?.pageIndex
        saved["durationMs"] = current.timer.durationMs
        saved["accumulatedMs"] = current.timer.accumulatedMs
        saved["runningSinceMs"] = current.timer.runningSinceMs
        saved["bootCount"] = sessionBootCount
    }

    private fun restoreSession(deck: Deck?) {
        if (saved.get<Boolean>("presenterOpen") != true || deck == null) return
        val duration = saved.get<Long>("durationMs") ?: 0
        val accumulated = saved.get<Long>("accumulatedMs") ?: -1
        val origin = saved.get<Long>("runningSinceMs")
        val now = SystemClock.elapsedRealtime()
        val boot = bootCount()
        if (saved.get<String>("deckFileName") != deck.fileName || boot == null || saved.get<Int>("bootCount") != boot ||
            duration !in 60_000L..14_400_000L || duration % 60_000L != 0L || accumulated < 0 ||
            origin != null && (origin < 0 || origin > now || accumulated > Long.MAX_VALUE - (now - origin))) {
            saved["presenterOpen"] = false
            saved["runningSinceMs"] = null
            return
        }
        sessionBootCount = boot
        val index = (saved.get<Int>("pageIndex") ?: deck.pageIndex).coerceIn(0, deck.pageCount - 1)
        lastValidDurationMinutes = (duration / 60_000).toInt()
        mutableState.update { it.copy(deck = deck.copy(pageIndex = index), durationText = lastValidDurationMinutes.toString(), presenterOpen = true, timer = TimerState(duration, accumulated, origin)) }
        requestRender()
        persistPosition()
    }

    fun previous() { state.value.deck?.let { selectPage((it.pageIndex - 1).coerceAtLeast(0)) } }
    fun next() { state.value.deck?.let { selectPage((it.pageIndex + 1).coerceAtMost(it.pageCount - 1)) } }
    fun goToPage(pageNumber: Int): Boolean {
        val deck = state.value.deck ?: return false
        val index = pageIndexFor(pageNumber, deck.pageCount) ?: return false
        selectPage(index)
        return true
    }

    private fun selectPage(index: Int) {
        val deck = state.value.deck ?: return
        if (!state.value.presenterOpen || index == deck.pageIndex) return
        mutableState.update { it.copy(deck = deck.copy(pageIndex = index)) }
        saveSession()
        requestRender()
        persistPosition()
    }

    private fun persistPosition() {
        val deck = state.value.deck ?: return
        val minutes = state.value.durationMinutes ?: deck.durationMinutes
        viewModelScope.launch {
            try { store.savePosition(deck.fileName, deck.pageIndex, minutes) }
            catch (error: Exception) {
                if (error is CancellationException) throw error
                showMessage("Progress could not be saved.")
            }
        }
    }

    fun setRenderSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || width == renderWidth && height == renderHeight) return
        renderWidth = width
        renderHeight = height
        requestRender()
    }

    fun retryRender() { requestRender() }

    private fun requestRender() {
        val deck = state.value.deck ?: return
        if (!state.value.presenterOpen) return
        mutableState.update { it.copy(current = SlidePanel(deck.pageIndex), next = if (deck.pageIndex + 1 < deck.pageCount) SlidePanel(deck.pageIndex + 1) else null) }
        latestRequest = if (renderWidth > 0 && renderHeight > 0) RenderRequest(deck.fileName, deck.pageIndex, renderWidth, renderHeight, ++renderGeneration) else null
        latestRequest?.let { renderRequests.trySend(it) }
    }

    override fun onCleared() {
        latestRequest = null
        renderRequests.close()
        CoroutineScope(Dispatchers.IO).launch { renderer.close() }
        super.onCleared()
    }
    fun dismissMessage() { mutableState.update { it.copy(message = null) } }
    private fun showMessage(message: String) { mutableState.update { it.copy(message = message) } }
}
