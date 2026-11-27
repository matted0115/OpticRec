package com.example.service

import android.net.Uri
import com.example.model.RecordingState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface RecordingEvent {
    data class Saved(val uri: Uri?, val isAudioOnly: Boolean = false) : RecordingEvent
    data class Error(val message: String) : RecordingEvent
}

object RecordingSessionController {
    private val _state = MutableStateFlow<RecordingState>(RecordingState.Idle)
    val state: StateFlow<RecordingState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<RecordingEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<RecordingEvent> = _events.asSharedFlow()

    fun updateState(newState: RecordingState) {
        _state.value = newState
    }

    fun emitEvent(event: RecordingEvent) {
        _events.tryEmit(event)
    }

    val isRecordingOrPaused: Boolean
        get() = _state.value is RecordingState.Recording
}
