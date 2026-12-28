package dev.curtana.smartnowbar.core

interface MediaControlBridge {
    fun skipPrevious()
    fun togglePlayPause()
    fun skipNext()
    fun seekTo(positionMs: Long)
    fun openMediaApp()
}
