package com.pcpower.app.ui

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.ColorUtils

/**
 * Dibuja el botón de encendido "neumórfico" sobre un Canvas de Android.
 * Lo usan el botón de la app (Compose) y las imágenes del widget, para que se
 * vean idénticos.
 */
object NeuRenderer {

    data class Palette(
        val base: Int,
        val lightShadow: Int,
        val darkShadow: Int,
        val ringOff: Int,
        val iconOff: Int,
        val green: Int,
        val amber: Int,
        val red: Int,
    )

    val Light = Palette(
        base = 0xFFE4E8EE.toInt(), lightShadow = 0xFFFFFFFF.toInt(), darkShadow = 0xFFA3AFC2.toInt(),
        ringOff = 0xFFCDD3DD.toInt(), iconOff = 0xFF8C94A1.toInt(),
        green = 0xFF19B35E.toInt(), amber = 0xFFF09A0E.toInt(), red = 0xFFE5484D.toInt(),
    )
    val Dark = Palette(
        base = 0xFF262A31.toInt(), lightShadow = 0xFF363B46.toInt(), darkShadow = 0xFF0F1114.toInt(),
        ringOff = 0xFF393E48.toInt(), iconOff = 0xFF7A808C.toInt(),
        green = 0xFF3DDC84.toInt(), amber = 0xFFFFB547.toInt(), red = 0xFFFF5A5F.toInt(),
    )

    /** Parámetros de un fotograma. */
    data class Params(
        /** 0 = levantado (apagado), 1 = hundido (encendido). */
        val depth: Float = 0f,
        /** Escala del disco (pulsación con muelle). */
        val scale: Float = 1f,
        /** 0..1 brillo verde del icono y del anillo. */
        val glow: Float = 0f,
        /** Ángulo del arco giratorio de "en proceso"; null = sin arco. */
        val busyAngle: Float? = null,
        val busyAlpha: Float = 1f,
        val busyColor: Int = 0,
        /**
         * 0..1 progreso del encendido o apagado respecto a lo que suele tardar: el
         * anillo se va llenando en [busyColor] (con [busyAlpha]). null = sin temporizador.
         */
        val timerProgress: Float? = null,
        /**
         * Texto en el centro en lugar del símbolo ⏻ (p. ej. los segundos que faltan),
         * en [busyColor]. null = símbolo.
         */
        val centerText: String? = null,
        /** 0..1 progreso de "mantener para apagar". */
        val hold: Float = 0f,
        val holdColor: Int = 0,
    )

    /** Margen (en dp) que necesita el dibujo alrededor del radio del botón. */
    const val MARGIN_DP = 36f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val oval = RectF()

    private fun alpha(color: Int, a: Float) =
        ColorUtils.setAlphaComponent(color, (a.coerceIn(0f, 1f) * android.graphics.Color.alpha(color)).toInt())

    /**
     * @param radius radio del botón sin escalar, en px
     * @param u píxeles por dp
     */
    fun draw(c: Canvas, cx: Float, cy: Float, radius: Float, u: Float, p: Params, pal: Palette) {
        val ringR = radius + 17 * u
        paint.reset(); paint.isAntiAlias = true

        // --- Anillo exterior ---
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 5 * u
        paint.color = pal.ringOff
        c.drawCircle(cx, cy, ringR, paint)

        if (p.glow > 0.01f) {
            paint.color = alpha(pal.green, p.glow)
            paint.setShadowLayer(12 * u, 0f, 0f, alpha(pal.green, p.glow * 0.9f))
            c.drawCircle(cx, cy, ringR, paint)
            paint.clearShadowLayer()
        }
        oval.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR)
        paint.strokeCap = Paint.Cap.ROUND
        p.busyAngle?.let { angle ->
            paint.color = alpha(p.busyColor, p.busyAlpha)
            paint.setShadowLayer(10 * u, 0f, 0f, alpha(p.busyColor, p.busyAlpha * 0.8f))
            c.drawArc(oval, angle, 110f, false, paint)
            paint.clearShadowLayer()
        }
        p.timerProgress?.let { prog ->
            val sweep = 360f * prog.coerceIn(0f, 1f)
            paint.strokeWidth = 7 * u
            // Pista tenue: se ve cuánto falta por llenar.
            paint.color = alpha(p.busyColor, 0.18f)
            c.drawCircle(cx, cy, ringR, paint)
            paint.color = alpha(p.busyColor, p.busyAlpha)
            paint.setShadowLayer(10 * u, 0f, 0f, alpha(p.busyColor, p.busyAlpha * 0.8f))
            // Un punto al empezar, para que se vea que el temporizador está en marcha.
            c.drawArc(oval, -90f, sweep.coerceAtLeast(1f), false, paint)
            paint.clearShadowLayer()
            // Cabeza del arco: un punto brillante que marca por dónde va.
            if (prog < 1f) {
                val a = Math.toRadians((sweep - 90f).toDouble())
                paint.style = Paint.Style.FILL
                paint.color = alpha(p.busyColor, p.busyAlpha)
                paint.setShadowLayer(8 * u, 0f, 0f, p.busyColor)
                c.drawCircle(cx + ringR * Math.cos(a).toFloat(), cy + ringR * Math.sin(a).toFloat(), 5.5f * u, paint)
                paint.clearShadowLayer()
                paint.style = Paint.Style.STROKE
            }
            paint.strokeWidth = 5 * u
        }
        if (p.hold > 0.001f) {
            paint.color = p.holdColor
            paint.setShadowLayer(10 * u, 0f, 0f, alpha(p.holdColor, 0.7f))
            c.drawArc(oval, -90f, 360f * p.hold, false, paint)
            paint.clearShadowLayer()
        }
        paint.strokeCap = Paint.Cap.BUTT

        // --- Sombras exteriores (botón levantado) ---
        val r = radius * p.scale
        val raised = 1f - p.depth
        paint.style = Paint.Style.FILL
        if (raised > 0.01f) {
            val off = 9 * u * raised
            paint.color = pal.base
            paint.setShadowLayer(20 * u, -off, -off, alpha(pal.lightShadow, raised))
            c.drawCircle(cx, cy, r, paint)
            paint.setShadowLayer(20 * u, off, off, alpha(pal.darkShadow, raised))
            c.drawCircle(cx, cy, r, paint)
            paint.clearShadowLayer()
        }

        // --- Cara del botón: degradado convexo (levantado) o cóncavo (hundido) ---
        val hi = ColorUtils.blendARGB(pal.base, pal.lightShadow, 0.35f)
        val lo = ColorUtils.blendARGB(pal.base, pal.darkShadow, 0.18f)
        val start = ColorUtils.blendARGB(hi, lo, p.depth)
        val end = ColorUtils.blendARGB(lo, hi, p.depth)
        paint.shader = LinearGradient(cx - r, cy - r, cx + r, cy + r, start, end, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, paint)
        paint.shader = null

        // --- Sombra interior (botón hundido) ---
        if (p.depth > 0.01f) {
            c.save()
            path.reset(); path.addCircle(cx, cy, r, Path.Direction.CW)
            c.clipPath(path)
            val sw = 24 * u
            val off = 7 * u
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = sw
            paint.color = pal.base
            paint.setShadowLayer(14 * u, off, off, alpha(pal.darkShadow, p.depth))
            c.drawCircle(cx, cy, r + sw / 2, paint)
            paint.setShadowLayer(14 * u, -off, -off, alpha(pal.lightShadow, p.depth * 0.8f))
            c.drawCircle(cx, cy, r + sw / 2, paint)
            paint.clearShadowLayer()
            c.restore()
        }

        p.centerText?.let { text ->
            paint.style = Paint.Style.FILL
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            paint.textSize = r * (if (text.length <= 2) 0.78f else 0.6f)
            paint.color = alpha(p.busyColor, p.busyAlpha)
            paint.setShadowLayer(8 * u, 0f, 0f, alpha(p.busyColor, 0.6f))
            c.drawText(text, cx, cy - (paint.descent() + paint.ascent()) / 2, paint)
            paint.clearShadowLayer()
            paint.typeface = null
            return
        }

        // --- Símbolo ⏻ ---
        val ic = r * 0.34f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = r * 0.075f
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = ColorUtils.blendARGB(pal.iconOff, pal.green, p.glow)
        if (p.glow > 0.01f) paint.setShadowLayer(10 * u, 0f, 0f, alpha(pal.green, p.glow))
        oval.set(cx - ic, cy - ic, cx + ic, cy + ic)
        c.drawArc(oval, -60f, 300f, false, paint)
        c.drawLine(cx, cy - ic * 1.25f, cx, cy - ic * 0.2f, paint)
        paint.clearShadowLayer()
    }
}
