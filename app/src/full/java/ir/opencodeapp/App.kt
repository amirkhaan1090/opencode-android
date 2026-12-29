package ir.opencodeapp

import android.app.Application
import ir.opencodeapp.data.Prefs
import ir.opencodeapp.data.SecureKeys
import ir.opencodeapp.engine.Engine
import ir.opencodeapp.linux.LinuxEnvironment
import ir.opencodeapp.ui.Hub

class App : Application() {
    lateinit var linux: LinuxEnvironment; private set
    lateinit var engine: Engine; private set
    lateinit var prefs: Prefs; private set
    lateinit var keys: SecureKeys; private set
    lateinit var hub: Hub; private set

    /** Connection links are only used by OpenCode Remote. */
    fun onLink(@Suppress("UNUSED_PARAMETER") link: String?) {}

    override fun onCreate() {
        super.onCreate()
        linux = LinuxEnvironment(this)
        prefs = Prefs(this)
        keys = SecureKeys(this)
        engine = Engine(this, linux, keys)
        hub = Hub(this, engine)
    }
}
