package com.pcpower.app

import android.app.Application
import com.pcpower.app.work.RefreshWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class PcPowerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Comprobación periódica (cada 15 min) para que el widget y el tile no se queden viejos.
        RefreshWorker.schedule(this)
    }

    companion object {
        /** Ámbito para trabajos cortos lanzados desde el tile o el widget. */
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
