package com.monitoreosc

import android.app.Application
import com.monitoreosc.engine.AndroidPlatform
import com.monitoreosc.engine.PlatformNetwork

class MonitoreoApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AndroidPlatform.init(this)
        PlatformNetwork.lowLatencyWifiLockFactory = { WifiLowLatencyLock(this).acquire() }
        AndroidPlatform.onConnect = { server -> ListeningService.start(this, server) }
        AndroidPlatform.onDisconnect = { ListeningService.stop(this) }
    }
}
