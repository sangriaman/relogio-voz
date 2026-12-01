package pt.sangriaman.relogiovoz

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Avatar do tema Spartan: a imagem escolhida nas definições, dentro de uma
 * moldura de HUD com cantos verdes. Sem imagem, mostra uma mira e uma dica.
 * Estados: "idle" (linha de varrimento), "listening" (cantos a pulsar),
 * "thinking" (três quadrados) e "speaking" (barras de som).
 */
class AvatarView(ctx: Context) : View(ctx), Mood {

    override var mode: String = "idle"
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val image: Bitmap? = loadImage(ctx)

    private var t = 0f
    private val anim = ValueAnimator.ofFloat(0f, 1000f).apply {
        duration = 1_000_000L
        interpolator = LinearInterpolator()
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener {
            t = it.animatedValue as Float
            invalidate()
        }
    }

    private val green = Theme.GREEN
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(94, 94, 94)
        style = Paint.Style.STROKE
        strokeWidth = density
    }
    private val bracket = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = green
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.SQUARE
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = green }
    private val scan = Paint().apply { color = Color.argb(70, 118, 185, 0) }
    private val shade = Paint().apply { color = Color.argb(150, 0, 0, 0) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = green
        alpha = 200
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val hint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 255, 255, 255)
        textAlign = Paint.Align.CENTER
        textSize = 13f * density
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        anim.start()
    }

    override fun onDetachedFromWindow() {
        anim.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val pad = 8f * density
        val side = min(width - 2 * pad, height - 2 * pad)
        if (side <= 0f) return
        val box = RectF((width - side) / 2f, (height - side) / 2f, (width + side) / 2f, (height + side) / 2f)

        // imagem (recortada ao centro) ou mira
        if (image != null) {
            c.drawBitmap(image, centerCrop(image, box), box, bmpPaint)
        } else {
            drawReticle(c, box)
        }
        c.drawRect(box, frame)

        // linha de varrimento (em repouso e a pensar)
        if (mode == "idle" || mode == "thinking") {
            val y = box.top + ((t * 0.25f) % 1f) * box.height()
            c.drawRect(box.left, y, box.right, y + 2f * density, scan)
        }

        // cantos verdes; a ouvir, afastam-se e voltam
        val push = if (mode == "listening") abs(sin(t * 5f)) * 6f * density else 0f
        drawBrackets(c, RectF(box.left - push, box.top - push, box.right + push, box.bottom + push), side * 0.16f)

        when (mode) {
            "thinking" -> {
                val s = 7f * density
                for (i in 0..2) {
                    fill.alpha = if (((t * 3f).toInt() % 3) == i) 255 else 80
                    val x = box.right - s * (3.6f - i * 1.4f)
                    c.drawRect(x, box.top + s, x + s, box.top + 2 * s, fill)
                }
                fill.alpha = 255
            }
            "speaking" -> {
                val bars = 7
                val bw = box.width() / (bars * 2f + 1)
                val base = box.bottom - 6f * density
                c.drawRect(box.left, base - box.height() * 0.22f, box.right, box.bottom, shade)
                for (i in 0 until bars) {
                    val h = (0.2f + abs(sin(t * 9f + i * 1.3f)) * 0.8f) * box.height() * 0.18f
                    val x = box.left + bw * (1 + i * 2)
                    c.drawRect(x, base - h, x + bw, base, fill)
                }
            }
        }
    }

    private fun drawBrackets(c: Canvas, r: RectF, len: Float) {
        c.drawLine(r.left, r.top, r.left + len, r.top, bracket)
        c.drawLine(r.left, r.top, r.left, r.top + len, bracket)
        c.drawLine(r.right, r.top, r.right - len, r.top, bracket)
        c.drawLine(r.right, r.top, r.right, r.top + len, bracket)
        c.drawLine(r.left, r.bottom, r.left + len, r.bottom, bracket)
        c.drawLine(r.left, r.bottom, r.left, r.bottom - len, bracket)
        c.drawLine(r.right, r.bottom, r.right - len, r.bottom, bracket)
        c.drawLine(r.right, r.bottom, r.right, r.bottom - len, bracket)
    }

    /** Sem imagem: uma mira verde e a indicação de onde escolher a imagem. */
    private fun drawReticle(c: Canvas, box: RectF) {
        val cx = box.centerX()
        val cy = box.centerY() - box.height() * 0.06f
        val r = box.width() * 0.26f
        c.drawCircle(cx, cy, r, ring)
        c.drawCircle(cx, cy, r * 0.35f, ring)
        val gap = r * 0.5f
        c.drawLine(cx - r * 1.3f, cy, cx - gap, cy, ring)
        c.drawLine(cx + gap, cy, cx + r * 1.3f, cy, ring)
        c.drawLine(cx, cy - r * 1.3f, cx, cy - gap, ring)
        c.drawLine(cx, cy + gap, cx, cy + r * 1.3f, ring)
        c.drawText("Escolhe a imagem em ⚙", cx, box.bottom - box.height() * 0.1f, hint)
    }

    private fun centerCrop(b: Bitmap, box: RectF): Rect {
        val target = box.width() / box.height()
        val src = b.width.toFloat() / b.height
        return if (src > target) {
            val w = (b.height * target).toInt()
            val x = (b.width - w) / 2
            Rect(x, 0, x + w, b.height)
        } else {
            val h = (b.width / target).toInt()
            val y = (b.height - h) / 2
            Rect(0, y, b.width, y + h)
        }
    }

    companion object {
        /** Lê a imagem guardada (já reduzida quando foi escolhida). */
        fun loadImage(ctx: Context): Bitmap? {
            val f = Prefs.avatarFile(ctx)
            if (!f.exists()) return null
            return try { BitmapFactory.decodeFile(f.absolutePath) } catch (_: Exception) { null }
        }

        /** Guarda uma imagem escolhida, reduzida para no máximo 600 px (o ecrã é pequeno). */
        fun saveImage(ctx: Context, uri: android.net.Uri): Boolean {
            return try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0) return false
                var sample = 1
                while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 600) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                    ?: return false
                val scale = min(1f, 600f / max(bmp.width, bmp.height))
                val out = if (scale < 1f)
                    Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
                else bmp
                Prefs.avatarFile(ctx).outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                true
            } catch (_: Exception) {
                false
            }
        }
    }
}
