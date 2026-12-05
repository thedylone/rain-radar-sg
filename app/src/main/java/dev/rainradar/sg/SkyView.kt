package dev.rainradar.sg

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Animated sky behind the header: a gradient for the current [Weather.Mood], with rain streaks,
 * lightning, stars, a sun glow, drifting clouds or haze. Static when the phone has animations off.
 * The bottom fades into [fadeTo] so the page below continues cleanly.
 */
class SkyView(ctx: Context, attrs: AttributeSet?) : View(ctx, attrs) {
    private var sky = Weather.Sky.FAIR
    private var night = false
    private var top = 0xFF1E78D8.toInt()
    private var bottom = 0xFF7CC4F5.toInt()
    private var colorAnim: ValueAnimator? = null

    var fadeTo: Int = 0
        set(v) { field = v; shaderDirty = true; invalidate() }

    private val bg = Paint()
    private val fade = Paint()
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val drop = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shaderDirty = true

    private val rnd = Random(7)
    private val n = 90
    private val px = FloatArray(n) { rnd.nextFloat() }
    private val py = FloatArray(n) { rnd.nextFloat() }
    private val speed = FloatArray(n) { 0.6f + rnd.nextFloat() * 0.8f }
    private val phase = FloatArray(n) { rnd.nextFloat() * 2 * PI.toFloat() }

    private var last = 0L
    private var t = 0f
    private var flash = 0f
    private var nextFlash = 3f
    private val density = resources.displayMetrics.density

    fun setMood(m: Weather.Mood, animate: Boolean = true) {
        val p = Weather.palette(m.sky, m.night)
        sky = m.sky
        night = m.night
        colorAnim?.cancel()
        if (!animate || !animationsOn() || !isLaidOut) {
            top = p.top; bottom = p.bottom; shaderDirty = true; invalidate(); return
        }
        val fromTop = top
        val fromBottom = bottom
        val ev = ArgbEvaluator()
        colorAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 700
            addUpdateListener {
                val f = it.animatedFraction
                top = ev.evaluate(f, fromTop, p.top) as Int
                bottom = ev.evaluate(f, fromBottom, p.bottom) as Int
                shaderDirty = true
                invalidate()
            }
            start()
        }
    }

    private fun animationsOn() =
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        shaderDirty = true
    }

    private fun buildShaders() {
        val w = width.toFloat()
        val h = height.toFloat()
        bg.shader = LinearGradient(0f, 0f, 0f, h, top, bottom, Shader.TileMode.CLAMP)
        fade.shader = LinearGradient(0f, h * 0.72f, 0f, h, fadeTo and 0x00FFFFFF, fadeTo, Shader.TileMode.CLAMP)
        val sunR = w * 0.55f
        glow.shader = RadialGradient(w * 0.85f, h * 0.12f, sunR,
            intArrayOf(0x88FFF3C4.toInt(), 0x33FFE08A, 0x00FFE08A), floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        shaderDirty = false
    }

    override fun onDraw(c: Canvas) {
        if (width == 0 || height == 0) return
        if (shaderDirty) buildShaders()
        val now = System.nanoTime()
        val moving = animationsOn() && isShown
        val dt = if (last == 0L || !moving) 0f else ((now - last) / 1e9f).coerceAtMost(0.05f)
        last = now
        t += dt

        val w = width.toFloat()
        val h = height.toFloat()
        c.drawRect(0f, 0f, w, h, bg)

        when (sky) {
            Weather.Sky.FAIR -> if (night) stars(c, w, h) else sun(c)
            Weather.Sky.CLOUDY -> { if (night) stars(c, w, h * 0.5f, 0.4f); clouds(c, w, h, 0x26FFFFFF) }
            Weather.Sky.RAIN -> { clouds(c, w, h, 0x1AFFFFFF); rain(c, w, h, dt, 55, 0x55FFFFFF) }
            Weather.Sky.STORM -> { clouds(c, w, h, 0x14FFFFFF); rain(c, w, h, dt, n, 0x66FFFFFF); lightning(c, w, h, dt) }
            Weather.Sky.HAZE -> haze(c, w, h)
        }
        if (fadeTo != 0) c.drawRect(0f, 0f, w, h, fade)
        if (moving) postInvalidateOnAnimation()
    }

    private fun sun(c: Canvas) {
        val pulse = 1f + 0.04f * sin(t * 0.8f)
        c.save()
        c.scale(pulse, pulse, width * 0.85f, height * 0.12f)
        c.drawPaint(glow)
        c.restore()
    }

    private fun stars(c: Canvas, w: Float, h: Float, strength: Float = 1f) {
        for (i in 0 until 60) {
            val a = (0.35f + 0.65f * (0.5f + 0.5f * sin(t * (0.6f + speed[i]) + phase[i]))) * strength
            dot.color = (((a * 255).toInt() shl 24) or 0xFFFFFF)
            c.drawCircle(px[i] * w, py[i] * h * 0.8f, (0.6f + speed[i] * 0.7f) * density, dot)
        }
    }

    private fun clouds(c: Canvas, w: Float, h: Float, color: Int) {
        dot.color = color
        for (i in 0 until 4) {
            val x = ((px[i] * w + t * 6f * density * speed[i]) % (w + 200 * density)) - 100 * density
            val y = h * (0.15f + 0.18f * i)
            val r = (50 + 30 * speed[i]) * density
            c.drawCircle(x, y, r, dot)
            c.drawCircle(x + r * 0.9f, y + r * 0.2f, r * 0.75f, dot)
            c.drawCircle(x - r * 0.9f, y + r * 0.25f, r * 0.65f, dot)
        }
    }

    private fun rain(c: Canvas, w: Float, h: Float, dt: Float, count: Int, color: Int) {
        drop.color = color
        drop.strokeWidth = 1.4f * density
        val len = 14 * density
        val slant = 0.25f
        for (i in 0 until count) {
            py[i] += dt * speed[i] * 1.4f
            if (py[i] > 1.1f) { py[i] = -0.1f; px[i] = rnd.nextFloat() * 1.2f }
            val x = px[i] * w - py[i] * h * slant
            val y = py[i] * h
            c.drawLine(x, y, x - len * slant * speed[i], y + len * speed[i], drop)
        }
    }

    private fun lightning(c: Canvas, w: Float, h: Float, dt: Float) {
        nextFlash -= dt
        if (nextFlash <= 0f) { flash = 1f; nextFlash = 4f + rnd.nextFloat() * 6f }
        if (flash > 0f) {
            // Two quick pulses, like a real strike.
            val a = if (flash > 0.75f || flash in 0.45f..0.6f) flash * 0.45f else 0f
            dot.color = ((a * 255).toInt() shl 24) or 0xFFFFFF
            c.drawRect(0f, 0f, w, h, dot)
            flash -= dt * 2.5f
        }
    }

    private fun haze(c: Canvas, w: Float, h: Float) {
        for (i in 0 until 5) {
            val y = h * (0.1f + 0.17f * i) + sin(t * 0.3f + phase[i]) * 6 * density
            dot.color = 0x1FFFFFFF
            c.drawRect(0f, y, w, y + 18 * density * speed[i], dot)
        }
    }
}
