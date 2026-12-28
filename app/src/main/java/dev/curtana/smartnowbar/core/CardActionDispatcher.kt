package dev.curtana.smartnowbar.core

import android.app.PendingIntent

sealed interface DispatchResult {
    data object Dispatched : DispatchResult
    data class Failed(val reason: String) : DispatchResult
}

class CardActionDispatcher(
    private val cancelNotification: (String) -> Unit,
    private val stopMediaSession: (String) -> Unit,
    private val hideLocalCard: (String) -> Unit
) {
    fun dispatch(action: CardDismissAction?): DispatchResult {
        if (action == null) return DispatchResult.Failed("No dismiss action bound")

        return when (action) {
            is CardDismissAction.CancelIntent -> {
                try {
                    action.intent.send()
                    DispatchResult.Dispatched
                } catch (_: PendingIntent.CanceledException) {
                    DispatchResult.Failed("App cancel intent is no longer active")
                } catch (_: SecurityException) {
                    DispatchResult.Failed("Permission denied sending cancel intent")
                }
            }

            is CardDismissAction.DismissNotification -> {
                runCatching { cancelNotification(action.notificationKey) }
                    .fold(
                        onSuccess = { DispatchResult.Dispatched },
                        onFailure = { DispatchResult.Failed(it.message ?: "Notification dismissal failed") }
                    )
            }

            is CardDismissAction.StopMedia -> {
                runCatching { stopMediaSession(action.packageName) }
                    .fold(
                        onSuccess = { DispatchResult.Dispatched },
                        onFailure = { DispatchResult.Failed(it.message ?: "Media stop failed") }
                    )
            }

            is CardDismissAction.HideLocalCard -> {
                hideLocalCard(action.localId)
                DispatchResult.Dispatched
            }
        }
    }
}
