package com.startickets.alert

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.startickets.alert.ui.AppRoot
import com.startickets.alert.ui.StarTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext: Application = application
    private val prefs = Prefs(application)

    val snapshot: StateFlow<Snapshot> = StatusStore.state
    val monitoring: StateFlow<Boolean> = StatusStore.monitoring

    private val _notifications = MutableStateFlow(prefs.notificationsEnabled)
    val notificationsEnabled: StateFlow<Boolean> = _notifications.asStateFlow()

    init {
        StatusStore.load(appContext)
        if (prefs.monitoringEnabled) {
            // Service normally survives; restart it if the process was killed. It polls immediately.
            if (!MonitorService.running) MonitorController.start(appContext)
        } else {
            checkNow() // one lightweight read so the screen isn't empty
        }
    }

    fun startMonitoring() = MonitorController.start(appContext)

    fun stopMonitoring() = MonitorController.stop(appContext)

    fun checkNow() {
        viewModelScope.launch { PollProcessor.poll(appContext) }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        prefs.notificationsEnabled = enabled
        _notifications.value = enabled
    }

    /** Returns false if notifications are blocked (permission or system setting). */
    fun sendTestNotification(): Boolean = Notifier.notifyTicketsAvailable(appContext, null, test = true)
}

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Notifier.ensureChannels(this)
        setContent { StarTheme { AppRoot(vm) } }
    }
}
