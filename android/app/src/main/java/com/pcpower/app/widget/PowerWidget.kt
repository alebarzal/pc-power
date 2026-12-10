package com.pcpower.app.widget

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.delay
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.compose.ui.unit.Dp
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.appwidget.SizeMode
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import com.pcpower.app.data.ConfigRepository
import com.pcpower.app.data.OffAction
import com.pcpower.app.data.PcConfig
import com.pcpower.app.data.PowerState
import com.pcpower.app.data.StateStore
import com.pcpower.app.data.Transition
import com.pcpower.app.data.withCountdown
import com.pcpower.app.power.PowerController
import com.pcpower.app.ui.NeuRenderer
import com.pcpower.app.work.RefreshWorker

/**
 * Widget con el mismo botón que la app. A 1x1 parece el icono de una app (botón
 * del tamaño de un icono y estado debajo); más grande, una tarjeta con nombre y estado.
 */
class PowerWidget : GlanceAppWidget() {

    // Se dibuja para el tamaño real, para elegir entre icono y tarjeta.
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val initialState = StateStore.get(context)
        val initialConfig = ConfigRepository.get(context)
        provideContent {
            val state by StateStore.flow(context).collectAsState(initialState)
            val config by ConfigRepository.flow(context).collectAsState(initialConfig)
            // Reloj del temporizador: mientras corre, el widget se redibuja cada segundo
            // (el anillo avanza y cuenta atrás); el resto del tiempo no gasta nada.
            val timed = state.transition != Transition.NONE && state.timerStart > 0 && state.timerKey.isNotEmpty()
            val now by produceState(System.currentTimeMillis(), timed, state.timerStart) {
                value = System.currentTimeMillis()
                while (timed) {
                    delay(1_000 - System.currentTimeMillis() % 1_000)
                    value = System.currentTimeMillis()
                }
            }
            WidgetContent(state, config, now)
        }
    }

    @Composable
    private fun WidgetContent(state: PowerState, config: PcConfig, now: Long) {
        val context = LocalContext.current
        val dark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val visual = WidgetVisual.of(state)
        // Temporizador de encendido/apagado. El widget no se anima: avanza cada vez
        // que se redibuja, que mientras tanto es cada ~3 s (cada comprobación).
        val timerProgress = state.timerProgress(now)
        val timerLeft = state.timerRemainingS(now)
        val status = when {
            !config.isConfigured -> "Toca para configurar"
            visual == WidgetVisual.CONFIRM -> "¿Apagar? Toca otra vez"
            visual == WidgetVisual.CHECKING -> "Comprobando…"
            state.transition == Transition.STARTING -> withCountdown("Encendiendo…", timerLeft)
            state.transition == Transition.STOPPING -> withCountdown(config.offAction.progress, timerLeft)
            state.error != null -> state.error
            state.online == true -> "Encendido"
            state.online == false && state.away -> "Fuera de casa"
            state.online == false -> "Apagado"
            else -> "Sin comprobar"
        }
        val size = LocalSize.current
        if (size.width < 100.dp || size.height < 100.dp) {
            IconContent(visual, dark, config, state, status, size.width, timerProgress, timerLeft)
            return
        }
        val textColor = ColorProvider(day = Color(0xFF2B3038), night = Color(0xFFE6E8EC))
        val subColor = when {
            visual == WidgetVisual.CONFIRM -> ColorProvider(day = Color(0xFFE5484D), night = Color(0xFFFF6B70))
            visual == WidgetVisual.BUSY_OFF -> ColorProvider(day = Color(0xFFC77A00), night = Color(0xFFFFB547))
            state.online == true -> ColorProvider(day = Color(0xFF13914C), night = Color(0xFF3DDC84))
            else -> ColorProvider(day = Color(0xFF6B7380), night = Color(0xFF9AA0AB))
        }

        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .cornerRadius(28.dp)
                .background(ColorProvider(day = Color(0xFFE4E8EE), night = Color(0xFF262A31)))
                .padding(8.dp)
                .clickable(actionRunCallback<WidgetTapAction>()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                provider = ImageProvider(renderButton(context, visual, dark, timerProgress, timerLeft)),
                contentDescription = "Botón de encendido: $status",
                modifier = GlanceModifier.size(92.dp),
            )
            Spacer(GlanceModifier.height(2.dp))
            Text(
                text = config.displayName,
                maxLines = 1,
                style = TextStyle(color = textColor, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center),
            )
            Text(
                text = status,
                maxLines = 2,
                style = TextStyle(color = subColor, fontSize = 11.sp, textAlign = TextAlign.Center),
            )
        }
    }

    /** Versión 1x1: botón redondo como un icono y una línea de texto como su nombre. */
    @Composable
    private fun IconContent(
        visual: WidgetVisual, dark: Boolean, config: PcConfig, state: PowerState, status: String, width: Dp,
        timerProgress: Float?, timerLeft: Long?,
    ) {
        val context = LocalContext.current
        // Texto corto, en blanco como los nombres de las apps del escritorio.
        val label = iconLabel(visual, config, state, timerLeft)
        // Del tamaño de los iconos de las apps: ~3/4 del ancho de la celda. Se calcula
        // por el ancho porque algunos launchers (One UI) informan de un alto menor que
        // el real y el icono quedaba pequeño; la celda siempre tiene sitio para el nombre.
        val iconSize = (width * 0.76f).coerceIn(40.dp, 80.dp)
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .clickable(actionRunCallback<WidgetTapAction>()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                provider = ImageProvider(renderIcon(context, visual, dark, timerProgress, timerLeft)),
                contentDescription = "${config.displayName}: $status",
                modifier = GlanceModifier.size(iconSize),
            )
            Spacer(GlanceModifier.height(4.dp))
            Text(
                text = label,
                maxLines = 1,
                style = TextStyle(
                    color = ColorProvider(day = Color.White, night = Color.White),
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                ),
            )
        }
    }

    /** Nombre bajo el icono 1x1: como mucho ~9 letras, o el launcher lo corta. */
    internal fun iconLabel(visual: WidgetVisual, config: PcConfig, state: PowerState, left: Long?): String {
        val busy = visual == WidgetVisual.BUSY_ON || visual == WidgetVisual.BUSY_OFF
        return when {
            !config.isConfigured -> "PC Power"
            visual == WidgetVisual.CONFIRM -> "¿Apagar?"
            visual == WidgetVisual.CHECKING -> "Mirando…"
            busy && left == 0L -> "Tardando…"
            visual == WidgetVisual.BUSY_ON -> "Arranca…"
            visual == WidgetVisual.BUSY_OFF -> when (config.offAction) {
                OffAction.SHUTDOWN -> "Apagando…"
                OffAction.SLEEP -> "Suspende…"
                OffAction.HIBERNATE -> "Hiberna…"
            }
            state.error != null -> "Error"
            state.online == true -> "Encendido"
            state.online == false && state.away -> "Fuera"
            state.online == false -> "Apagado"
            else -> "PC Power"
        }
    }

    enum class WidgetVisual {
        OFF, ON, BUSY_ON, BUSY_OFF, CONFIRM, CHECKING;

        companion object {
            fun of(s: PowerState) = when {
                s.transition == Transition.STARTING -> BUSY_ON
                s.transition == Transition.STOPPING -> BUSY_OFF
                s.checking -> CHECKING
                s.online == true && s.confirmingOff -> CONFIRM
                s.online == true -> ON
                else -> OFF
            }
        }
    }

    /** Pinta la imagen del botón con el mismo dibujo que la app. */
    private fun renderButton(context: Context, visual: WidgetVisual, dark: Boolean, boot: Float?, left: Long?): Bitmap {
        val u = context.resources.displayMetrics.density * 0.42f
        val radius = 70 * u
        val half = radius + NeuRenderer.MARGIN_DP * u
        val size = (half * 2).toInt()
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val pal = if (dark) NeuRenderer.Dark else NeuRenderer.Light
        NeuRenderer.draw(Canvas(bmp), half, half, radius, u, params(visual, pal, boot, left), pal)
        return bmp
    }

    /**
     * El botón sobre un fondo de esquinas redondeadas, como el icono de una app,
     * y ocupando casi todo el icono.
     */
    private fun renderIcon(context: Context, visual: WidgetVisual, dark: Boolean, boot: Float?, left: Long?): Bitmap {
        // Resolución suficiente para el icono más grande (80dp).
        val u = context.resources.displayMetrics.density * 0.5f
        val radius = 70 * u
        // Anillo exterior (radius + 17u, trazo de 5u) con un margen justo.
        val half = radius + 26 * u
        val size = (half * 2).toInt()
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val pal = if (dark) NeuRenderer.Dark else NeuRenderer.Light
        val canvas = Canvas(bmp)
        val corner = size * 0.3f
        val rect = android.graphics.RectF(0f, 0f, size.toFloat(), size.toFloat())
        val bg = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = pal.base }
        canvas.drawRoundRect(rect, corner, corner, bg)
        // Recorta las sombras al fondo para que no se salgan del icono.
        val clip = android.graphics.Path().apply {
            addRoundRect(rect, corner, corner, android.graphics.Path.Direction.CW)
        }
        canvas.clipPath(clip)
        NeuRenderer.draw(canvas, half, half, radius, u, params(visual, pal, boot, left), pal)
        return bmp
    }

    private fun params(visual: WidgetVisual, pal: NeuRenderer.Palette, boot: Float?, left: Long?): NeuRenderer.Params {
        // Con duración conocida, el anillo se llena como temporizador en vez del arco fijo
        // y en el centro se ven los segundos que faltan. Si tarda más de lo normal, el
        // anillo lleno parpadea (el widget se redibuja cada segundo mientras tanto).
        if ((visual == WidgetVisual.BUSY_ON || visual == WidgetVisual.BUSY_OFF) && boot != null) {
            val on = visual == WidgetVisual.BUSY_ON
            val blink = if (boot < 1f) 1f else if ((System.currentTimeMillis() / 1000) % 2 == 0L) 1f else 0.35f
            return NeuRenderer.Params(
                depth = if (on) 1f else 0.3f, scale = if (on) 0.94f else 0.97f, glow = 0f,
                timerProgress = boot, busyColor = if (on) pal.green else pal.amber, busyAlpha = blink,
                centerText = left?.takeIf { it > 0 }?.toString(),
            )
        }
        return when (visual) {
            WidgetVisual.OFF -> NeuRenderer.Params()
            WidgetVisual.ON -> NeuRenderer.Params(depth = 1f, scale = 0.94f, glow = 1f)
            WidgetVisual.BUSY_ON -> NeuRenderer.Params(depth = 1f, scale = 0.94f, glow = 0.35f,
                busyAngle = -90f, busyColor = pal.green)
            WidgetVisual.BUSY_OFF -> NeuRenderer.Params(depth = 0.3f, scale = 0.97f, glow = 0.2f,
                busyAngle = -90f, busyColor = pal.amber)
            WidgetVisual.CONFIRM -> NeuRenderer.Params(depth = 1f, scale = 0.94f, glow = 0.6f,
                hold = 1f, holdColor = pal.red)
            WidgetVisual.CHECKING -> NeuRenderer.Params(depth = 0.5f, scale = 0.97f, glow = 0.2f,
                busyAngle = -90f, busyColor = pal.iconOff)
        }
    }
}

/** Toque en el widget: misma lógica que el botón (apagar pide segundo toque). */
class WidgetTapAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        if (!ConfigRepository.get(context).isConfigured) {
            context.startActivity(
                context.packageManager.getLaunchIntentForPackage(context.packageName)
                    ?.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }
        PowerController.quickTap(context)
    }
}

class PowerWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PowerWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        RefreshWorker.schedule(context)
    }
}
