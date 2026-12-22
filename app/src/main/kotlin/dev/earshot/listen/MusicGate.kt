package dev.earshot.listen

import android.content.Context
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import kotlin.math.sqrt

/**
 * Tells music from talk, traffic and quiet, using Google's YAMNet sound classifier on the phone. It
 * takes a few milliseconds per second of sound and saves far more than it costs, because only music
 * goes on to be fingerprinted.
 */
class MusicGate(context: Context) {
    private val model = CompiledModel.create(context.assets, "yamnet.tflite", CompiledModel.Options(Accelerator.CPU))
    private val input = model.createInputBuffers()
    private val output = model.createOutputBuffers()
    private val window = FloatArray(WINDOW)

    /** How much like music the [WINDOW] samples from [at] sound, 0..1. */
    fun score(audio: FloatArray, at: Int): Float {
        var sum = 0.0
        for (i in 0 until WINDOW) sum += audio[at + i] * audio[at + i]
        // The model was trained on recordings at normal loudness, so bring quiet rooms up to that.
        val gain = (LOUDNESS / sqrt(sum / WINDOW).toFloat().coerceAtLeast(1e-6f)).coerceAtMost(MOST_GAIN)
        for (i in 0 until WINDOW) window[i] = (audio[at + i] * gain).coerceIn(-1f, 1f)
        input[0].writeFloat(window)
        model.run(input, output)
        val s = output[0].readFloat()
        return maxOf(s[MUSIC], s[INSTRUMENT], s[SONG], s[SINGING] * 0.9f)
    }

    companion object {
        /** 0.975 seconds, the length the model expects. */
        const val WINDOW = 15_600
        private const val LOUDNESS = 0.1f
        private const val MOST_GAIN = 1000f
        private const val SINGING = 24
        private const val MUSIC = 132
        private const val INSTRUMENT = 133
        private const val SONG = 261
    }
}
