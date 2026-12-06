package io.furryr.addon.fixture.producer

import android.content.Context
import android.content.Intent
import io.furryr.file.addon.AddonService

/** Declared in the fixture manifest; the host runs it through a service slot. */
class ProducerService : AddonService {
    override fun onCreate(context: Context) {
        android.util.Log.i("ProducerService", "created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        android.util.Log.i("ProducerService", "start $startId ${intent?.action.orEmpty()}")
        return android.app.Service.START_STICKY
    }
}
