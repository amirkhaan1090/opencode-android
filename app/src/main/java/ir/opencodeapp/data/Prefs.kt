package ir.opencodeapp.data

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** UI settings (plain SharedPreferences) exposed as flows so Compose recomposes on change. */
class Prefs(ctx: Context) {
    private val p = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    private val _lang = MutableStateFlow(p.getString("lang", "fa")!!)
    val lang: StateFlow<String> = _lang
    private val _theme = MutableStateFlow(p.getString("theme", "system")!!)
    val theme: StateFlow<String> = _theme
    private val _dynamic = MutableStateFlow(p.getBoolean("dynamic", false))
    val dynamic: StateFlow<Boolean> = _dynamic

    fun setLang(v: String) { p.edit().putString("lang", v).apply(); _lang.value = v }
    fun setTheme(v: String) { p.edit().putString("theme", v).apply(); _theme.value = v }
    fun setDynamic(v: Boolean) { p.edit().putBoolean("dynamic", v).apply(); _dynamic.value = v }

    /** "provider/model" chosen for a project; null = the server's default. */
    fun model(dir: String): String? = p.getString("model:$dir", null)
    fun setModel(dir: String, v: String) = p.edit().putString("model:$dir", v).apply()
    fun agent(dir: String): String = p.getString("agent:$dir", "build")!!
    fun setAgent(dir: String, v: String) = p.edit().putString("agent:$dir", v).apply()

    /** Custom (OpenAI-compatible) providers as JSON, without keys (keys live in [SecureKeys]). */
    fun customProviders(): String = p.getString("customProviders", "[]")!!
    fun setCustomProviders(v: String) = p.edit().putString("customProviders", v).apply()
}

/** Provider API keys, encrypted with the Android Keystore (also pushed to the server's /auth on every start). */
class SecureKeys(ctx: Context) {
    private val prefs = runCatching {
        EncryptedSharedPreferences.create(ctx, "keys", MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV, EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    }.getOrElse { ctx.getSharedPreferences("keys_fallback", Context.MODE_PRIVATE) }

    fun providerKeys(): Map<String, String> = prefs.all.filterKeys { it.startsWith("provider.") }
        .mapNotNull { (k, v) -> (v as? String)?.takeIf { it.isNotBlank() }?.let { k.removePrefix("provider.") to it } }.toMap()
    fun setProviderKey(id: String, key: String?) {
        prefs.edit().apply { if (key.isNullOrBlank()) remove("provider.$id") else putString("provider.$id", key) }.apply()
    }
}
