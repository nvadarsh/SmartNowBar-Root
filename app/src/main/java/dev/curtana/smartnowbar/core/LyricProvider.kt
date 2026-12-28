package dev.curtana.smartnowbar.core

import android.content.Intent

interface LyricSource {
    fun fromIntent(intent: Intent): LyricLine?
}

/**
 * Accepts optional explicit broadcasts matching a configured action once a
 * music player or companion lyric bridge emits real lyric lines.
 * Does not fabricate fake lyrics from track titles.
 */
class BroadcastLyricSource(
    private val expectedAction: String,
    private val textExtra: String = "lyric",
    private val packageExtra: String = "package"
) : LyricSource {
    override fun fromIntent(intent: Intent): LyricLine? {
        if (intent.action != expectedAction) return null
        val text = intent.getCharSequenceExtra(textExtra)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return null
        val pkg = intent.getStringExtra(packageExtra).orEmpty()
        return LyricLine(
            text = text,
            sourcePackage = pkg,
            timestampMs = System.currentTimeMillis()
        )
    }
}
