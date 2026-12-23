package com.monitoreosc

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.monitoreosc.musician.LinkStatus
import com.monitoreosc.musician.MusicianSession
import com.monitoreosc.ui.MscTheme
import com.monitoreosc.ui.MusicianApp
import com.monitoreosc.ui.MusicianRuntime
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var wifi: WifiBinding
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        super.onCreate(savedInstanceState)
        wifi = WifiBinding(this).also { it.start() }
        if (savedInstanceState == null) readInvitation(intent)

        lifecycleScope.launch {
            MusicianRuntime.session.ui.map { it.status != LinkStatus.Idle && it.status != LinkStatus.Rejected }.distinctUntilChanged().collect { busy ->
                // El WiFi de baja latencia de Android solo funciona con la pantalla encendida.
                if (busy) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (busy) requestNotifications()
            }
        }
        setContent { MscTheme { MusicianApp() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readInvitation(intent)
    }

    override fun onDestroy() {
        // Con música sonando, el servicio sigue y necesita el WiFi.
        if (MusicianRuntime.session.ui.value.status == LinkStatus.Idle) wifi.stop()
        super.onDestroy()
    }

    private fun readInvitation(intent: Intent?) {
        intent?.data?.toString()?.let { MusicianSession.parseAddress(it) }?.let { MusicianRuntime.invitation.value = it }
    }

    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
