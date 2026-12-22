package dev.earshot.listen

import android.content.Context
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import dev.earshot.data.Known
import dev.earshot.data.Packs
import dev.earshot.data.Song
import dev.earshot.data.songKey
import dev.earshot.engine.PackMatch
import dev.earshot.engine.Scanner
import dev.earshot.engine.SongPack
import dev.earshot.engine.SongSearch
import dev.earshot.engine.SoundLook
import java.nio.ByteBuffer

/** Finds the song that is playing among the tens of thousands in the song packs. */
class PackEar(private val context: Context, private val packs: Packs) {
    private val look = SoundLook()
    private val net by lazy { SongNet(context) }
    private val search = SongSearch(NativeScan)
    private val picture = FloatArray(SoundLook.INPUT)
    private var gain = 1f

    /** Loading the network the first time takes a moment, so this is done before the microphone opens. */
    fun prepare() { if (packs.shelves.isNotEmpty()) net }

    /** Begins with a new piece of sound that has a loudness of [rms]. */
    fun start(rms: Float) {
        look.reset()
        gain = 1 / rms
    }

    /** Names what is in the first [samples] of [audio], or returns null. Call it again when there is more. */
    fun name(audio: FloatArray, samples: Int): Known? {
        val match = match(audio, samples) ?: return null
        val song = packs.shelves.getOrNull(match.pack)?.pack?.song(match.song) ?: return null
        return Known(Song(key = songKey(song.title, song.artist), title = song.title, artist = song.artist, durationMs = song.durationMs), match.offsetSeconds)
    }

    private fun match(audio: FloatArray, samples: Int): PackMatch? {
        val shelves = packs.shelves
        if (shelves.isEmpty()) return null
        look.hear(audio, samples, gain)
        val moments = look.picture(picture)
        return if (moments == 0) null else search.find(shelves, net.odds(picture), moments)
    }
}

/**
 * Says what the fingerprint of the song that is playing would look like. A fingerprint taken in a noisy room looks
 * nothing like the one taken from the recording. This network has learned to see through noise, echo and talk, on freely
 * licensed music, and gives for every moment how likely each value is.
 */
class SongNet(context: Context) {
    private val model = CompiledModel.create(
        context.assets, "songnet.tflite", CompiledModel.Options(Accelerator.CPU).apply { cpuOptions = CompiledModel.CpuOptions(numThreads = 2) },
    )
    private val input = model.createInputBuffers()
    private val output = model.createOutputBuffers()

    /** Takes what [SoundLook] makes of the sound. */
    fun odds(picture: FloatArray): FloatArray {
        input[0].writeFloat(picture)
        model.run(input, output)
        return output[0].readFloat()
    }
}

/** Goes through tens of thousands of songs in a fraction of a second, 16 places at a time. */
object NativeScan : Scanner {
    init { System.loadLibrary("songglow") }

    override fun scan(pack: SongPack, list: IntArray?, tables: ByteArray, phases: Int, items: Int, every: Int, top: IntArray): Int =
        scan(pack.data, pack.codes, pack.items, pack.starts, pack.songs, list, tables, phases, items, every, top).coerceAtLeast(0)

    @JvmStatic
    private external fun scan(
        data: ByteBuffer, codes: Int, codeCount: Int, starts: Int, songs: Int, list: IntArray?, tables: ByteArray, phases: Int, items: Int, every: Int, top: IntArray,
    ): Int
}
