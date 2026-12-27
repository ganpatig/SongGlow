package dev.earshot.listen

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** The phone's microphone as 16 kHz mono. */
abstract class Microphone : AutoCloseable {
    private val openedAt = SystemClock.elapsedRealtime()
    val openMs: Long get() = SystemClock.elapsedRealtime() - openedAt

    /** Should the phone's audio system ever hang, this ends the wait for sound. No check and no search would come after it otherwise. */
    private val rescue = Runnable { hangUp() }

    init { MAIN.postDelayed(rescue, LONGEST) }

    final override fun close() {
        MAIN.removeCallbacks(rescue)
        shut()
    }

    /** Makes a [read] that is still waiting return. Called from another thread. */
    protected abstract fun hangUp()

    /** May be called more than once. */
    protected abstract fun shut()

    /** Reads up to [count] samples into [into]. Returns how many arrived, or -1 if the microphone went away. */
    abstract fun read(into: FloatArray, at: Int, count: Int): Int

    /** True while the system is feeding us silence because another app has priority. */
    abstract val silenced: Boolean

    /**
     * How many decibels to add to compare levels between phones. Android asks for a raw microphone to be set
     * about 18 dB lower than the normal one, so the same room looks much quieter through it.
     */
    open val lift: Float get() = 0f

    companion object {
        const val RATE = 16_000
        /** Twice as long as anything here ever listens. */
        private const val LONGEST = 25_000L
        private val MAIN = Handler(Looper.getMainLooper())

        /** Null when the microphone is in use or blocked. The caller has already checked the permission. */
        @SuppressLint("MissingPermission")
        fun open(context: Context): Microphone? {
            TestRoom.open()?.let { return it }
            val raw = context.getSystemService(AudioManager::class.java)
                .getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
            // Voice clean-up would spoil music, so ask for sound that is as untouched as the phone offers.
            val sources = if (raw) intArrayOf(MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.VOICE_RECOGNITION)
            else intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            for (source in sources) {
                val record = try {
                    val format = AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .build()
                    val least = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
                    AudioRecord.Builder()
                        .setAudioSource(source)
                        .setAudioFormat(format)
                        // Room for two seconds of sound, so that none is lost while the song packs are searched.
                        .setBufferSizeInBytes(maxOf(least, RATE * 2 * 4))
                        .build()
                } catch (_: UnsupportedOperationException) { continue } catch (_: SecurityException) { return null }
                if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); continue }
                try { record.startRecording() } catch (_: IllegalStateException) { record.release(); continue }
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) { record.release(); continue }
                return Recorder(record, if (source == MediaRecorder.AudioSource.UNPROCESSED) 18f else 0f)
            }
            return null
        }
    }
}

private class Recorder(private val record: AudioRecord, override val lift: Float) : Microphone() {
    private var open = true

    override fun read(into: FloatArray, at: Int, count: Int): Int {
        val n = record.read(into, at, count, AudioRecord.READ_BLOCKING)
        return if (n > 0) n else -1
    }

    override val silenced: Boolean get() = open && record.activeRecordingConfiguration?.isClientSilenced == true

    override fun hangUp() { try { record.stop() } catch (_: IllegalStateException) { } }

    override fun shut() {
        if (!open) return
        open = false
        try { record.stop() } catch (_: IllegalStateException) { }
        record.release()
    }
}
