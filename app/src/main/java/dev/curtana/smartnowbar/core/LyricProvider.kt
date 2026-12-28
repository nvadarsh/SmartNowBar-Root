package dev.curtana.smartnowbar.core

import android.content.Intent

interface LyricSource {
    fun fromIntent(intent: Intent): LyricLine?
}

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
