package net.coraxx.evbatteryinspector.car

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import net.coraxx.evbatteryinspector.app.AppModel

/**
 * Entry point for Android Auto, the counterpart of `CarPlaySceneDelegate`. The phone and the car
 * share one [AppModel], so a session started on either side shows up on both.
 */
class InspectorCarAppService : CarAppService() {
    override fun createHostValidator(): HostValidator =
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }

    override fun onCreateSession(): Session = InspectorCarSession()
}

/**
 * One connection to the car screen. Checks the model every second and redraws the screen on top
 * when the state changes at once, and with new values at most every [DATA_INTERVAL] ms, like on
 * CarPlay.
 */
class InspectorCarSession : Session() {
    private val handler = Handler(Looper.getMainLooper())
    private var signature = ""
    private var dataStamp: Long? = null
    private var lastDataRefresh = 0L
    private val model: AppModel get() = AppModel

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                handler.post(tick)
            }

            override fun onStop(owner: LifecycleOwner) {
                handler.removeCallbacks(tick)
            }
        })
    }

    override fun onCreateScreen(intent: Intent): Screen {
        AppModel.init(carContext.applicationContext)
        rememberState()
        return CarDashboardScreen(carContext, CarShared(carContext))
    }

    override fun onCarConfigurationChanged(newConfiguration: Configuration) {
        // Light or dark changed: draw everything again in the new style.
        carContext.getCarService(androidx.car.app.ScreenManager::class.java).top.invalidate()
    }

    private fun state(): String {
        val m = model
        return "${m.phase}|${m.notice ?: ""}|${m.profileID}|${m.isDemo}|${m.snapshot == null}|${m.charge?.ongoing ?: "-"}"
    }

    private fun rememberState() {
        signature = state()
        dataStamp = model.snapshot?.timestamp
        lastDataRefresh = System.currentTimeMillis()
    }

    private fun refresh() {
        val stateChanged = state() != signature
        val newData = model.snapshot?.timestamp != dataStamp
        val dataDue = System.currentTimeMillis() - lastDataRefresh >= DATA_INTERVAL
        if (!stateChanged && !(newData && dataDue)) return
        rememberState()
        carContext.getCarService(androidx.car.app.ScreenManager::class.java).top.invalidate()
    }

    companion object {
        /** How often new values reach the car screen; state changes such as connecting show at once. */
        const val DATA_INTERVAL = 2000L
    }
}

/** What every car screen needs: the shared model, the drawing style and whether this is a debug build. */
class CarShared(private val carContext: androidx.car.app.CarContext, val model: AppModel = AppModel) {
    private var art: CarArt? = null

    /** Debug builds offer the demo on the car screen, so it can be tried in the Desktop Head Unit. */
    val debug: Boolean get() = carContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    val artist: CarArt
        get() = art?.takeIf { it.dark == carContext.isDarkMode } ?: CarArt(carContext.isDarkMode).also { art = it }
}
