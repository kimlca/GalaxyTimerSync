package de.timersync.phone

import android.app.Application
import de.timersync.common.CrashRecorder

/** Records crashes in the permanent log (DiagnosticLog); nothing else runs here. */
class TimerSyncApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashRecorder.install(this, "phone")
    }
}
