package com.company.streamdeckkiosk

import android.app.Application
import com.company.streamdeckkiosk.service.KioskGuardService

class KioskApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        KioskGuardService.ensureNotificationChannel(this)
    }
}
