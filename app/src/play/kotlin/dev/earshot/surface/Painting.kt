package dev.earshot.surface

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.request.Options
import coil3.size.pxOrElse
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The picture that stands for a song. This edition looks nothing up, so it has no covers and paints something of its own:
 * colours and shapes drawn from the song's name, so that a song always looks the same and can be told from others at a glance.
 */
data class Painting(val song: String) {

    fun paint(size: Int): Bitmap {
        val bitmap = createBitmap(size, size)
        val canvas = Canvas(bitmap)
        // One wide, whatever the size.
        canvas.scale(size.toFloat(), size.toFloat())
        val dice = Random(song.fold(7L) { sum, c -> sum * 131 + c.code })
        // The first few numbers of similar seeds are similar, too.
        repeat(8) { dice.nextInt() }

        val (ground, shape) = HUES[dice.nextInt(HUES.size)]
        val hue = ground + dice.between(-9f, 9f)
        val other = shape + dice.between(-9f, 9f)
        val deep = hsl(hue, 0.62f, 0.24f)
        val full = hsl(hue, 0.72f, 0.47f)
        val light = hsl(other, 0.85f, 0.66f)
        val pale = hsl(other + 14, 0.9f, 0.84f)

        val brush = Paint(Paint.ANTI_ALIAS_FLAG)
        brush.shader = LinearGradient(0f, 0f, dice.nextFloat(), 1f, full, deep, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, 1f, 1f, brush)
        brush.shader = null
        when (dice.nextInt(5)) {
            0 -> rings(canvas, brush, dice, light, pale)
            1 -> waves(canvas, brush, dice, light, pale)
            2 -> discs(canvas, brush, dice, light, pale)
            3 -> bars(canvas, brush, dice, light, pale)
            else -> petals(canvas, brush, dice, light, pale)
        }
        return bitmap
    }

    /** A record, seen from close up. */
    private fun rings(canvas: Canvas, brush: Paint, dice: Random, light: Int, pale: Int) {
        val x = dice.between(0.15f, 0.85f)
        val y = dice.between(0.6f, 1f)
        val gap = dice.between(0.085f, 0.12f)
        brush.style = Paint.Style.STROKE
        brush.strokeWidth = gap * 0.42f
        for (i in 9 downTo 1) {
            brush.color = ColorUtils.blendARGB(pale, light, i / 9f)
            brush.alpha = 235 - i * 20
            canvas.drawCircle(x, y, gap * i + 0.05f, brush)
        }
        brush.style = Paint.Style.FILL
        brush.color = pale
        canvas.drawCircle(x, y, 0.07f, brush)
    }

    /** Sound, layer upon layer. */
    private fun waves(canvas: Canvas, brush: Paint, dice: Random, light: Int, pale: Int) {
        val shift = dice.nextFloat() * 6
        val bend = dice.between(0.05f, 0.1f)
        for (i in 0..4) {
            val top = 0.3f + i * 0.145f
            val path = Path().apply {
                moveTo(0f, 1f)
                for (step in 0..40) {
                    val x = step / 40f
                    lineTo(x, top + bend * sin(x * 5.2f + shift + i * 0.9f) + bend * 0.45f * sin(x * 11f - shift + i))
                }
                lineTo(1f, 1f)
                close()
            }
            brush.color = ColorUtils.blendARGB(light, pale, i / 4f)
            brush.alpha = 90 + i * 30
            canvas.drawPath(path, brush)
        }
    }

    /** Two lights that meet. */
    private fun discs(canvas: Canvas, brush: Paint, dice: Random, light: Int, pale: Int) {
        val lean = dice.between(-0.14f, 0.14f)
        val r = dice.between(0.27f, 0.32f)
        brush.color = light
        brush.alpha = 225
        canvas.drawCircle(0.5f - r * 0.52f, 0.5f + lean, r, brush)
        brush.blendMode = BlendMode.SCREEN
        brush.color = ColorUtils.blendARGB(pale, light, 0.35f)
        brush.alpha = 170
        canvas.drawCircle(0.5f + r * 0.52f, 0.5f - lean, r, brush)
        brush.blendMode = null
    }

    /** A moment of music. */
    private fun bars(canvas: Canvas, brush: Paint, dice: Random, light: Int, pale: Int) {
        val count = 7
        val step = 0.76f / count
        val phase = dice.nextFloat() * 6
        for (i in 0 until count) {
            val tall = 0.12f + 0.25f * (0.5f + 0.5f * sin(phase + i * 1.15f)) + 0.13f * dice.nextFloat()
            val x = 0.12f + step * (i + 0.5f)
            brush.color = ColorUtils.blendARGB(light, pale, i / (count - 1f))
            canvas.drawRoundRect(x - step * 0.33f, 0.5f - tall, x + step * 0.33f, 0.5f + tall, step, step, brush)
        }
    }

    /** Something that opens up. */
    private fun petals(canvas: Canvas, brush: Paint, dice: Random, light: Int, pale: Int) {
        val count = 5 + dice.nextInt(4)
        val turn = dice.nextFloat() * 6
        val far = dice.between(0.19f, 0.24f)
        brush.blendMode = BlendMode.SCREEN
        for (i in 0 until count) {
            val angle = turn + i * 2 * PI.toFloat() / count
            brush.color = ColorUtils.blendARGB(light, pale, i / (count - 1f))
            brush.alpha = 105
            canvas.drawCircle(0.5f + far * cos(angle), 0.5f + far * sin(angle), 0.23f, brush)
        }
        brush.blendMode = null
    }

    private fun Random.between(from: Float, to: Float) = from + nextFloat() * (to - from)

    private fun hsl(hue: Float, s: Float, l: Float): Int = ColorUtils.HSLToColor(floatArrayOf((hue % 360 + 360) % 360, s, l))

    /** Lets the image loader show a painting like any other picture. */
    object Maker : Fetcher.Factory<Painting> {
        override fun create(data: Painting, options: Options, imageLoader: ImageLoader) = Fetcher {
            val size = maxOf(options.size.width.pxOrElse { 0 }, options.size.height.pxOrElse { 0 }).let { if (it == 0) 480 else it.coerceIn(64, 900) }
            // Sampled, as in: a larger one can be had.
            ImageFetchResult(data.paint(size).asImage(), isSampled = true, DataSource.MEMORY)
        }
    }

    object Names : Keyer<Painting> {
        override fun key(data: Painting, options: Options) = "painting of ${data.song}"
    }

    private companion object {
        /** Pairs that go well together, for the ground and for what is painted on it. Picked evenly, they'd nearly all be green. */
        val HUES = listOf(
            232f to 14f, 276f to 328f, 188f to 26f, 214f to 184f, 324f to 32f, 16f to 46f, 350f to 24f,
            154f to 60f, 256f to 172f, 222f to 42f, 300f to 196f, 200f to 330f, 8f to 200f, 262f to 40f,
        )
    }
}
