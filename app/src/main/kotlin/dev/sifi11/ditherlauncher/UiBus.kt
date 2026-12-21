package dev.sifi11.ditherlauncher

import kotlinx.coroutines.flow.MutableSharedFlow

/** Requests for the UI from code that isn't part of it: the bridge, notifications, cards. */
sealed interface UiEvent {
    /** A message at the bottom of the screen for a few seconds, optionally with a button. */
    data class Toast(val text: String, val actionLabel: String? = null, val onAction: (() -> Unit)? = null) : UiEvent
    data class ShowRun(val id: String) : UiEvent
    data class ShowTerminal(val id: Int) : UiEvent
    data object ShowDisplay : UiEvent
    data object ShowHome : UiEvent
}

object UiBus {
    val events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 32)
    fun send(event: UiEvent) = events.tryEmit(event)
}
