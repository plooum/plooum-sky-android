package fr.plooum.sky

import android.app.Application
import fr.plooum.sky.launches.Launches

class SkyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // The hourly launch refresh (kept if already scheduled).
        Launches.schedule(this)
    }
}
