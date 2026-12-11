package com.pcpower.app.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pcpower.app.data.StateStore
import com.pcpower.app.data.Transition
import com.pcpower.app.power.PowerController
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/**
 * Tras pulsar encender/apagar, comprueba cada 3 s hasta confirmar el nuevo
 * estado. Así el widget se actualiza aunque la app esté cerrada. Si la
 * transición se da por fallida, sigue mirando (cada 5 s) mientras corre el
 * cronómetro, para avisar si el PC llega tarde ("Sigo atento").
 */
class ConfirmWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val start = System.currentTimeMillis()
        // Lo más largo: respaldo de Alexa + un plazo completo, o el cronómetro; con margen.
        val limit = PowerController.MAX_ALEXA_FALLBACK_MS + PowerController.MAX_MEASURE_MS + 15_000
        var s = StateStore.get(applicationContext)
        while (System.currentTimeMillis() - start < limit) {
            delay(if (s.transition == Transition.NONE) 5_000 else 3_000)
            PowerController.alexaFallbackIfDue(applicationContext)
            s = PowerController.refresh(applicationContext)
            if (!PowerController.keepWatching(s)) break
        }
        return Result.success()
    }

    companion object {
        fun enqueue(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "confirm", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<ConfirmWorker>().build(),
            )
        }
    }
}

/** Comprobación periódica cada 15 min (mínimo que permite Android). */
class RefreshWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        runCatching { PowerController.refresh(applicationContext) }
        return Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "refresh", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<RefreshWorker>(15, TimeUnit.MINUTES).build(),
            )
        }
    }
}

/** Quita el "¿Apagar? Toca otra vez" del widget/tile pasados 5 s. */
class ResetConfirmWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        StateStore.update(applicationContext) {
            if (it.confirmOffUntil != 0L && !it.confirmingOff) it.copy(confirmOffUntil = 0) else it
        }
        PowerController.notifyViews(applicationContext)
        return Result.success()
    }

    companion object {
        fun enqueue(context: Context, delayMs: Long) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "reset_confirm", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<ResetConfirmWorker>()
                    .setInitialDelay(delayMs + 300, TimeUnit.MILLISECONDS)
                    .build(),
            )
        }
    }
}
