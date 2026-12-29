package ir.opencodeapp.remote

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Saved servers in plain prefs; their passwords encrypted with an Android Keystore key. */
class ServerStore(ctx: Context) {
    private val p = ctx.getSharedPreferences("servers", Context.MODE_PRIVATE)
    private val secret = EncryptedSharedPreferences.create(ctx, "server_secrets",
        MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV, EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    private val _list = MutableStateFlow(ConnLink.decodeList(p.getString("list", null)))
    val list: StateFlow<List<ServerConfig>> = _list

    fun save(c: ServerConfig, password: String) {
        _list.value = _list.value.filter { it.id != c.id } + c
        p.edit().putString("list", ConnLink.encodeList(_list.value)).apply()
        secret.edit().putString("pass.${c.id}", password).apply()
    }

    fun remove(id: String) {
        _list.value = _list.value.filter { it.id != id }
        p.edit().putString("list", ConnLink.encodeList(_list.value)).apply()
        if (p.getString("last", null) == id) p.edit().remove("last").apply()
        secret.edit().remove("pass.$id").apply()
    }

    fun password(id: String): String? = secret.getString("pass.$id", null)
    fun setLast(id: String?) { p.edit().apply { if (id == null) remove("last") else putString("last", id) }.apply() }
    fun last(): ServerConfig? = p.getString("last", null)?.let { id -> _list.value.firstOrNull { it.id == id } }
}
