package org.schabi.parakeetype.bubble

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import org.schabi.parakeetype.audio.ClientAudioReader
import org.schabi.parakeetype.audio.PcmFormat
import org.schabi.parakeetype.audio.VadFilter
import java.io.File
import java.io.IOException
import java.io.InputStream

private const val BYTES_PER_MS = 32

/**
 * Lets an emulator without a microphone dictate with the bubble. The named file (raw 16-bit
 * mono PCM at 16 kHz, in the app's files folder) plays at normal speed into every dictation that
 * follows, then silence until stop. Without a file the microphone is used again.
 *
 *     adb shell am broadcast -n org.schabi.parakeetype/.bubble.TestVoiceReceiver --es file voice.pcm
 */
class TestVoiceReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val file = intent.getStringExtra("file")?.let { File(context.filesDir, it) }
        Log.i("TestVoice", "Next dictations hear ${file ?: "the microphone"}")
        val app = context.applicationContext
        BubbleAccessibilityService.testVoice = file?.let {
            { ClientAudioReader(PlayedVoice(it.readBytes()), PcmFormat()) { VadFilter.load(app) } }
        }
    }
}

/** Gives [pcm] no faster than it would be spoken, then endless silence. */
private class PlayedVoice(private val pcm: ByteArray) : InputStream() {
    private var start = 0L
    private var position = 0L

    @Volatile
    private var closed = false

    override fun read(): Int = throw UnsupportedOperationException()

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (start == 0L) start = System.currentTimeMillis()
        val count = minOf(length, 32 * BYTES_PER_MS)
        while (!closed && System.currentTimeMillis() - start < (position + count) / BYTES_PER_MS) Thread.sleep(4)
        if (closed) throw IOException("closed")
        for (i in 0 until count) buffer[offset + i] = pcm.getOrElse((position + i).toInt()) { 0 }
        position += count
        return count
    }

    override fun close() {
        closed = true
    }
}
