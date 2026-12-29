package ir.opencodeapp

import android.app.Application
import ir.opencodeapp.data.Prefs
import ir.opencodeapp.data.SecureKeys
import ir.opencodeapp.remote.ConnLink
import ir.opencodeapp.remote.RemoteHost
import ir.opencodeapp.remote.ServerStore
import ir.opencodeapp.ui.Hub
import kotlinx.coroutines.flow.MutableStateFlow

class App : Application() {
    lateinit var prefs: Prefs; private set
    lateinit var keys: SecureKeys; private set
    lateinit var servers: ServerStore; private set
    lateinit var remote: RemoteHost; private set
    lateinit var hub: Hub; private set
    /** A connection link opened from outside (opencode-remote://connect?...), waiting to fill the connect form. */
    val pendingLink = MutableStateFlow<String?>(null)

    fun onLink(link: String?) { if (link != null && link.startsWith(ConnLink.SCHEME + ":")) pendingLink.value = link }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        keys = SecureKeys(this)
        servers = ServerStore(this)
        remote = RemoteHost()
        hub = Hub(this, remote)
        servers.last()?.let { c -> servers.password(c.id)?.let { remote.connect(c, it) } }
    }
}
