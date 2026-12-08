package com.ultron.assistant

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Sci-fi HUD with a rotating particle DNA helix inside targeting rings.
 * Idle: slow breathing. Listening: reacts to your voice. Thinking: rings spin fast.
 * Speaking: the helix pulses, sparks fly and the whole core shakes with Ultron's voice.
 */
class UltronHudView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    enum class Mode { IDLE, LISTENING, THINKING, SPEAKING }

    var mode = Mode.IDLE
        set(v) { field = v; invalidate() }
    var mood = "CALM"
    var statusLine = "BOOTING"
    private var micLevel = 0f      // 0..1 from the microphone
    private var amp = 0.1f         // smoothed animation energy
    private var spin = 0.0         // accumulated ring rotation
    private var phase = 0.0        // helix rotation
    private var lastT = 0L
    private val start = SystemClock.uptimeMillis()
    private val dp = resources.displayMetrics.density

    private val violet = Color.rgb(180, 77, 255)
    private val blue = Color.rgb(90, 124, 255)
    private val cyan = Color.rgb(79, 216, 255)
    private val magenta = Color.rgb(255, 79, 216)

    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = cyan }
    private val dashed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = cyan; pathEffect = DashPathEffect(floatArrayOf(4 * dp, 6 * dp), 0f)
    }
    private val grid = Paint().apply { color = Color.argb(22, 120, 140, 255); strokeWidth = 1f }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 130, 220, 255); typeface = Typeface.MONOSPACE; textSize = 9.5f * dp
    }
    private val textBig = Paint(text).apply { textSize = 12f * dp; color = Color.argb(230, 220, 120, 255); isFakeBoldText = true }
    private val panel = Paint().apply { color = Color.argb(40, 90, 60, 200); style = Paint.Style.FILL }
    private val bracket = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * dp; color = Color.argb(170, 79, 216, 255) }
    private var bg: Paint? = null
    private var glow: Paint? = null
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.ENGLISH)
    private val rect = RectF()

    private class Particle(var s: Float, var r: Float, var a: Float, val speed: Float, val size: Float, val tw: Float)
    private val particles = List(170) {
        Particle(Random.nextFloat() * 2 - 1, Random.nextFloat(), Random.nextFloat() * 6.28f,
            0.2f + Random.nextFloat(), 0.6f + Random.nextFloat() * 1.6f, Random.nextFloat() * 6.28f)
    }
    private val hex = List(10) { Random.nextInt(0x1000, 0xFFFF).toString(16).uppercase() }

    /** Microphone level 0..12 (from the recognizer). */
    fun setLevel(level: Float) { micLevel = (level / 12f).coerceIn(0f, 1f) }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        bg = Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, h.toFloat(), Color.rgb(4, 3, 16), Color.rgb(16, 7, 42), Shader.TileMode.CLAMP)
        }
        val r = min(w, h) * 0.45f
        glow = Paint().apply {
            shader = RadialGradient(w / 2f, h / 2f, r, Color.argb(90, 120, 50, 230), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        }
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastT == 0L) 0.016 else ((now - lastT) / 1000.0).coerceAtMost(0.05)
        lastT = now
        val t = (now - start) / 1000.0
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w / 2f; val cy = h / 2f
        val R = min(w, h) * 0.34f

        // ---- energy for the current mode
        val target = when (mode) {
            Mode.IDLE -> 0.08f + 0.05f * sin(t * 1.2).toFloat()
            Mode.LISTENING -> 0.15f + micLevel * 0.7f
            Mode.THINKING -> 0.35f + 0.1f * sin(t * 6).toFloat()
            Mode.SPEAKING -> (0.45 + 0.45 * abs(sin(t * 9.3)) * abs(sin(t * 3.7 + 1)) + Random.nextFloat() * 0.12).toFloat()
        }
        amp += (target - amp) * (if (mode == Mode.SPEAKING) 0.35f else 0.08f)
        val spinSpeed = when (mode) { Mode.IDLE -> 0.25; Mode.LISTENING -> 0.5; Mode.THINKING -> 2.6; Mode.SPEAKING -> 1.0 }
        spin += dt * spinSpeed
        phase += dt * (0.5 + amp * 2.2)

        // ---- background
        bg?.let { c.drawRect(0f, 0f, w, h, it) }
        val step = 28 * dp
        var gx = (t * 4 % step).toFloat()
        while (gx < w) { c.drawLine(gx, 0f, gx, h, grid); gx += step }
        var gy = 0f
        while (gy < h) { c.drawLine(0f, gy, w, gy, grid); gy += step }
        val scanY = ((t * 0.25) % 1.0).toFloat() * h
        line.color = Color.argb(28, 140, 100, 255); line.strokeWidth = 2 * dp
        c.drawLine(0f, scanY, w, scanY, line)
        glow?.let { c.drawCircle(cx, cy, R * 1.5f, it) }

        // ---- shake while speaking
        c.save()
        if (mode == Mode.SPEAKING) c.translate((Random.nextFloat() - 0.5f) * 5 * dp * amp, (Random.nextFloat() - 0.5f) * 5 * dp * amp)
        val pulse = 1f + 0.05f * amp

        // ---- rings
        ring.strokeWidth = 1.6f * dp; ring.alpha = (120 + 100 * amp).toInt().coerceAtMost(255)
        c.drawCircle(cx, cy, R * pulse, ring)
        ring.strokeWidth = 1f * dp; ring.alpha = 70
        c.drawCircle(cx, cy, R * 0.9f * pulse, ring)
        dashed.alpha = 90; dashed.strokeWidth = 1f * dp
        c.save(); c.rotate((-spin * 20).toFloat(), cx, cy); c.drawCircle(cx, cy, R * 1.1f * pulse, dashed); c.restore()

        // rotating arc segments
        line.strokeWidth = 3 * dp; line.color = if (mode == Mode.THINKING) Color.rgb(255, 190, 80) else cyan
        for (k in 0 until 3) {
            line.alpha = 200 - k * 40
            val rr = R * (1.18f + k * 0.07f) * pulse
            rect.set(cx - rr, cy - rr, cx + rr, cy + rr)
            val a0 = (spin * (60 + k * 35) * (if (k % 2 == 0) 1 else -1)).toFloat() + k * 120
            c.drawArc(rect, a0, 38f + 20f * amp, false, line)
            c.drawArc(rect, a0 + 180, 18f, false, line)
        }
        // tick marks
        line.strokeWidth = 1 * dp; line.color = cyan
        for (i in 0 until 72) {
            val ang = i * 5.0 * PI / 180 + spin * 0.15
            val long = i % 6 == 0
            val r1 = R * 1.36f * pulse; val r2 = r1 + (if (long) 9 else 4) * dp
            line.alpha = if (long) 170 else 70
            c.drawLine(cx + (r1 * cos(ang)).toFloat(), cy + (r1 * sin(ang)).toFloat(),
                cx + (r2 * cos(ang)).toFloat(), cy + (r2 * sin(ang)).toFloat(), line)
        }

        // ---- DNA helix (diagonal, flowing like a ribbon)
        val axis = -35.0 * PI / 180
        val ca = cos(axis).toFloat(); val sa = sin(axis).toFloat()
        val L = R * 2.7f
        val hr = R * 0.27f * (1f + amp * 0.45f)
        val n = 52
        val px = FloatArray(n * 2); val py = FloatArray(n * 2); val pz = FloatArray(n * 2)
        for (k in 0..1) for (i in 0 until n) {
            val s = i / (n - 1f) * 2 - 1
            val th = s * PI * 3.2 + phase + k * PI
            val bend = sin(s * PI * 1.4 + t * 0.7).toFloat() * R * 0.12f
            val lx = s * L / 2
            val ly = (hr * cos(th)).toFloat() + bend
            val idx = k * n + i
            px[idx] = cx + lx * ca - ly * sa
            py[idx] = cy + lx * sa + ly * ca
            pz[idx] = sin(th).toFloat()
        }
        // rungs
        line.strokeWidth = 1.2f * dp
        for (i in 0 until n step 2) {
            val depth = (pz[i] + pz[n + i]) / 2
            line.color = blend(violet, blue, i / n.toFloat())
            line.alpha = (40 + 50 * (depth + 1) / 2 + 60 * amp).toInt().coerceAtMost(255)
            c.drawLine(px[i], py[i], px[n + i], py[n + i], line)
        }
        // strand points (back to front)
        val order = (0 until n * 2).sortedBy { pz[it] }
        for (idx in order) {
            val i = idx % n
            val depth = (pz[idx] + 1) / 2
            val col = if (mode == Mode.SPEAKING) blend(violet, magenta, amp) else blend(violet, blue, i / n.toFloat())
            val rad = (1.4f + 2.6f * depth) * dp * (1f + amp * 0.6f)
            dot.color = col
            dot.alpha = (40 + 50 * depth).toInt()
            c.drawCircle(px[idx], py[idx], rad * 2.4f, dot)       // soft glow
            dot.alpha = (130 + 125 * depth).toInt().coerceAtMost(255)
            c.drawCircle(px[idx], py[idx], rad, dot)
        }

        // ---- particle cloud around the helix
        for (p in particles) {
            p.a += (dt * p.speed * (0.6 + amp * 3)).toFloat()
            p.s += (dt * 0.03 * p.speed).toFloat()
            if (p.s > 1.1f) p.s = -1.1f
            val spread = R * (0.32f + p.r * 0.55f) * (1f + amp * 0.9f)
            val lx = p.s * L / 2
            val ly = spread * cos(p.a) + sin(p.s * PI * 1.4 + t * 0.7).toFloat() * R * 0.12f
            val x = cx + lx * ca - ly * sa
            val y = cy + lx * sa + ly * ca
            val twinkle = 0.5f + 0.5f * sin(t * 3 + p.tw).toFloat()
            dot.color = if (p.size > 1.8f) cyan else violet
            dot.alpha = (40 + 140 * twinkle * (0.5f + amp)).toInt().coerceIn(0, 255)
            c.drawCircle(x, y, p.size * dp * (0.7f + amp * 0.6f), dot)
        }
        c.restore()

        // ---- HUD panels
        drawHud(c, w, h, t)

        postInvalidateOnAnimation()
    }

    private fun drawHud(c: Canvas, w: Float, h: Float, t: Double) {
        val m = 10 * dp
        val bl = 14 * dp
        // corner brackets
        fun corner(x: Float, y: Float, dx: Float, dy: Float) {
            c.drawLine(x, y, x + bl * dx, y, bracket); c.drawLine(x, y, x, y + bl * dy, bracket)
        }
        corner(m, m, 1f, 1f); corner(w - m, m, -1f, 1f); corner(m, h - m, 1f, -1f); corner(w - m, h - m, -1f, -1f)

        // top-left: identity
        c.drawText("ULTRON_CORE v${BuildConfig.VERSION_NAME}", m + 6 * dp, m + 16 * dp, textBig)
        c.drawText("MODE: ${mode.name}", m + 6 * dp, m + 30 * dp, text)
        c.drawText("MOOD: $mood", m + 6 * dp, m + 42 * dp, text)

        // top-right: clock + hex
        val ts = "TS_" + clock.format(Date())
        c.drawText(ts, w - m - 6 * dp - textBig.measureText(ts), m + 16 * dp, textBig)
        val hx = "SYS_${hex[(t * 2).toInt() % hex.size]}_${hex[(t * 3).toInt() % hex.size]}"
        c.drawText(hx, w - m - 6 * dp - text.measureText(hx), m + 30 * dp, text)

        // bottom-left: voice meter
        val by = h - m - 8 * dp
        c.drawText("VOICE_SAMPLING", m + 6 * dp, by - 22 * dp, text)
        val bars = 16
        for (i in 0 until bars) {
            val lv = when (mode) {
                Mode.SPEAKING -> amp * (0.4f + 0.6f * abs(sin(t * 12 + i * 0.9).toFloat()))
                Mode.LISTENING -> micLevel * (0.5f + 0.5f * abs(sin(t * 8 + i).toFloat()))
                else -> 0.08f + 0.06f * abs(sin(t * 2 + i * 0.5).toFloat())
            }
            val bh = 4 * dp + lv * 18 * dp
            rect.set(m + 6 * dp + i * 6 * dp, by - bh, m + 10 * dp + i * 6 * dp, by)
            dot.color = if (i < bars * amp) Color.rgb(220, 120, 255) else Color.rgb(80, 150, 255); dot.alpha = 200
            c.drawRect(rect, dot)
        }

        // bottom-right: rotating gauge
        val gr = 16 * dp
        val gx = w - m - 6 * dp - gr; val gy = h - m - 8 * dp - gr
        ring.strokeWidth = 1 * dp; ring.alpha = 120
        c.drawCircle(gx, gy, gr, ring)
        line.color = Color.rgb(220, 120, 255); line.strokeWidth = 2.5f * dp; line.alpha = 230
        rect.set(gx - gr, gy - gr, gx + gr, gy + gr)
        c.drawArc(rect, (spin * 90).toFloat(), 60f + amp * 240f, false, line)
        val pct = "${(amp * 100).toInt()}"
        c.drawText(pct, gx - text.measureText(pct) / 2, gy + 4 * dp, text)

        // status strip
        val st = statusLine.uppercase(Locale.ENGLISH).take(40)
        val sw = text.measureText(st) + 16 * dp
        rect.set(w / 2 - sw / 2, h - m - 20 * dp, w / 2 + sw / 2, h - m - 4 * dp)
        c.drawRect(rect, panel)
        c.drawText(st, w / 2 - text.measureText(st) / 2, h - m - 8.5f * dp, text)
    }

    private fun blend(a: Int, b: Int, f: Float): Int {
        val x = f.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * x).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * x).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * x).toInt()
        )
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        lastT = 0
    }

    @Suppress("unused")
    private fun clamp(v: Float) = max(0f, min(1f, v))
}
