package com.pcpower.app.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Estado visual del botón. */
enum class ButtonVisual { UNKNOWN, OFF, ON, STARTING, STOPPING }

/**
 * Botón de encendido físico:
 *  - apagado: levantado, icono gris
 *  - encendido: hundido (escala 0,94), icono y anillo verdes con brillo
 *  - pulsar: se hunde con muelle + vibración; encender con un toque,
 *    apagar manteniendo pulsado 1 s (el anillo se va llenando)
 */
@Composable
fun PowerButton(
    visual: ButtonVisual,
    onTurnOn: () -> Unit,
    onTurnOff: () -> Unit,
    onHint: (String) -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 210.dp,
    /**
     * Encendiéndose o apagándose: inicio de la orden y lo que suele tardar
     * (temporizador en el anillo). typicalMs null = sin temporizador.
     */
    timerStart: Long = 0,
    typicalMs: Long? = null,
) {
    val pal = LocalNeuPalette.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val currentVisual by rememberUpdatedState(visual)
    val turnOn by rememberUpdatedState(onTurnOn)
    val turnOff by rememberUpdatedState(onTurnOff)
    val hint by rememberUpdatedState(onHint)

    var fingerDown by remember { mutableStateOf(false) }
    val hold = remember { Animatable(0f) }

    // Hundido mientras está encendido o encendiéndose.
    val sunk = visual == ButtonVisual.ON || visual == ButtonVisual.STARTING
    val depth by animateFloatAsState(
        targetValue = if (sunk) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMediumLow),
        label = "depth",
    )
    val press by animateFloatAsState(
        targetValue = if (fingerDown) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.4f, stiffness = Spring.StiffnessMedium),
        label = "press",
    )
    val glow by animateFloatAsState(
        targetValue = when (visual) {
            ButtonVisual.ON -> 1f
            ButtonVisual.STARTING -> 0.35f
            ButtonVisual.STOPPING -> 0.2f
            else -> 0f
        },
        animationSpec = tween(700),
        label = "glow",
    )

    // Arco giratorio y pulso mientras está en proceso.
    val busy = visual == ButtonVisual.STARTING || visual == ButtonVisual.STOPPING ||
        visual == ButtonVisual.UNKNOWN
    val infinite = rememberInfiniteTransition(label = "busy")
    val angle by infinite.animateFloat(
        0f, 360f, infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "angle",
    )
    val pulse by infinite.animateFloat(
        0.35f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "pulse",
    )

    // Temporizador: el anillo se llena según lo que suele tardar el PC en
    // encenderse (verde) o en apagarse (ámbar).
    val timed = (visual == ButtonVisual.STARTING || visual == ButtonVisual.STOPPING) &&
        timerStart > 0 && typicalMs != null && typicalMs > 0
    var timerProgress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(timed, timerStart, typicalMs) {
        if (!timed) return@LaunchedEffect
        while (true) {
            withFrameMillis { }
            timerProgress = (System.currentTimeMillis() - timerStart).toFloat() / typicalMs!!
        }
    }

    // Si el estado cambia (p. ej. el apagado ya se ha enviado), limpiar el gesto.
    LaunchedEffect(visual) {
        if (visual != ButtonVisual.ON) hold.snapTo(0f)
    }

    val desc = when (visual) {
        ButtonVisual.ON -> "PC encendido. Mantén pulsado para apagar"
        ButtonVisual.OFF -> "PC apagado. Toca para encender"
        ButtonVisual.STARTING -> "Encendiendo"
        ButtonVisual.STOPPING -> "Apagando"
        ButtonVisual.UNKNOWN -> "Comprobando"
    }

    Canvas(
        modifier = modifier
            .size(size + (NeuRenderer.MARGIN_DP * 2).dp)
            .semantics {
                contentDescription = desc
                role = Role.Button
                onClick {
                    when (currentVisual) {
                        ButtonVisual.OFF, ButtonVisual.UNKNOWN -> turnOn()
                        ButtonVisual.ON -> turnOff()
                        else -> Unit
                    }
                    true
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    fingerDown = true
                    haptic(view, HapticFeedbackConstants.VIRTUAL_KEY)
                    when (currentVisual) {
                        ButtonVisual.OFF, ButtonVisual.UNKNOWN -> {
                            val up = waitForUpOrCancellation()
                            fingerDown = false
                            if (up != null) {
                                haptic(view, confirmHaptic())
                                turnOn()
                            }
                        }
                        ButtonVisual.ON -> {
                            var done = false
                            val job: Job = scope.launch {
                                hold.animateTo(1f, tween(1000, easing = LinearEasing))
                                done = true
                                haptic(view, HapticFeedbackConstants.LONG_PRESS)
                                turnOff()
                            }
                            waitForUpOrCancellation()
                            fingerDown = false
                            if (!done) {
                                job.cancel()
                                scope.launch { hold.animateTo(0f, tween(250)) }
                                hint("Mantén pulsado 1 segundo para apagar")
                            }
                        }
                        else -> {
                            waitForUpOrCancellation()
                            fingerDown = false
                        }
                    }
                }
            },
    ) {
        val u = density
        val radius = (size.toPx()) / 2f
        val params = NeuRenderer.Params(
            depth = depth.coerceIn(0f, 1f),
            // depth sin recortar da el rebote del muelle en la escala
            scale = (1f - 0.06f * depth) * press,
            glow = glow.coerceIn(0f, 1f),
            busyAngle = if (busy && !timed) angle - 90f else null,
            // Mientras va en plazo, fijo; si tarda más de lo normal, el anillo lleno late.
            busyAlpha = if (timed && timerProgress < 1f) 1f else pulse,
            timerProgress = if (timed) timerProgress else null,
            busyColor = if (visual == ButtonVisual.STOPPING) pal.amber
            else if (visual == ButtonVisual.UNKNOWN) pal.iconOff else pal.green,
            hold = hold.value,
            holdColor = pal.red,
        )
        drawIntoCanvas { c ->
            NeuRenderer.draw(c.nativeCanvas, center.x, center.y, radius, u, params, pal)
        }
    }
}

private fun confirmHaptic() =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM
    else HapticFeedbackConstants.LONG_PRESS

private fun haptic(view: View, type: Int) {
    view.performHapticFeedback(type)
}
