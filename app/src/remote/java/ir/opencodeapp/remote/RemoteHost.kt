package ir.opencodeapp.remote

import ir.opencodeapp.api.ApiException
import ir.opencodeapp.api.OpenCodeClient
import ir.opencodeapp.engine.ServerHost
import ir.opencodeapp.engine.ServerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** A remote `opencode serve` (usually behind the bridge's reverse proxy). */
class RemoteHost : ServerHost {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<ServerState>(ServerState.Stopped)
    override val state: StateFlow<ServerState> = _state
    private val _current = MutableStateFlow<ServerConfig?>(null)
    val current: StateFlow<ServerConfig?> = _current
    private var job: Job? = null

    override fun log(line: String) { android.util.Log.i("OpenCodeRemote", line) }

    sealed interface Check {
        data class Ok(val version: String) : Check
        /** [fingerprint] is the certificate the server presented, when TLS was the problem. */
        data class Fail(val message: String, val detail: String, val fingerprint: String?) : Check
    }

    /** Health plus an authenticated call (health alone may not need the password). */
    suspend fun check(c: ServerConfig, password: String): Pair<Check, OpenCodeClient?> {
        var seen: String? = null
        return try {
            val client = OpenCodeClient(c.url, password = password.ifEmpty { null }, username = c.user, http = http(c.fingerprint) { seen = it })
            val h = client.health()
            if (!h.healthy) return Check.Fail("سرور پاسخ داد ولی سالم نیست.", "", null) to null
            client.projects()
            Check.Ok(h.version) to client
        } catch (e: Throwable) {
            Check.Fail(message(e), e.toString(), seen) to null
        }
    }

    fun connect(c: ServerConfig, password: String) {
        job?.cancel()
        _current.value = c
        _state.value = ServerState.Starting
        job = scope.launch {
            when (val r = check(c, password)) {
                else -> {
                    val (res, client) = r
                    _state.value = when (res) {
                        is Check.Ok -> ServerState.Running(client!!, res.version, client.base.port)
                        is Check.Fail -> ServerState.Failed(res.message, res.detail)
                    }
                }
            }
        }
    }

    fun disconnect() { job?.cancel(); _current.value = null; _state.value = ServerState.Stopped }

    companion object {
        /** System trust, plus the one pinned self-signed certificate when [pin] is set. [seen] receives the leaf's SHA-256. */
        fun http(pin: String?, seen: (String) -> Unit): OkHttpClient {
            val sys = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
                .trustManagers.filterIsInstance<X509TrustManager>().first()
            val tm = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = sys.checkClientTrusted(chain, authType)
                override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                    val fp = ConnLink.sha256(chain[0].encoded)
                    seen(fp)
                    if (pin != null && fp == pin) return
                    sys.checkServerTrusted(chain, authType)
                }
                override fun getAcceptedIssuers(): Array<X509Certificate> = sys.acceptedIssuers
            }
            val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
            val def = HttpsURLConnection.getDefaultHostnameVerifier()
            return OkHttpClient.Builder().sslSocketFactory(ssl.socketFactory, tm).hostnameVerifier { host, session ->
                (pin != null && runCatching { ConnLink.sha256(session.peerCertificates[0].encoded) == pin }.getOrDefault(false)) || def.verify(host, session)
            }.build()
        }

        fun message(e: Throwable): String {
            val chain = generateSequence(e) { it.cause }.toList()
            return when {
                chain.any { it is ApiException && it.code == 401 } -> "نام کاربری یا رمز عبور اشتباه است."
                chain.any { it is ApiException } -> "سرور پاسخ نامعتبر داد (HTTP ${(chain.first { it is ApiException } as ApiException).code}). آیا این آدرس واقعاً سرور OpenCode است؟"
                chain.any { it is CertificateException || it is SSLException } ->
                    "گواهی امنیتی (TLS) سرور تأیید نشد. اگر گواهی خودامضاست، اثر انگشت آن را با خروجی نصب مقایسه کن و «اعتماد به گواهی» را روشن کن."
                chain.any { it is UnknownHostException } -> "نام سرور پیدا نشد. آدرس یا اتصال اینترنت را بررسی کن."
                chain.any { it is ConnectException || it is NoRouteToHostException || it is SocketTimeoutException } ->
                    "سرور در دسترس نیست. آدرس، پورت، فایروال یا تونل SSH/VPN را بررسی کن."
                else -> "اتصال ناموفق بود: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }
}
