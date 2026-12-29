package ir.opencodeapp.engine

import ir.opencodeapp.api.OpenCodeClient
import kotlinx.coroutines.flow.StateFlow

/** The OpenCode server the UI talks to: local (proot) in the full app, a remote host in OpenCode Remote. */
sealed interface ServerState {
    data object Stopped : ServerState
    data object Starting : ServerState
    data class Running(val client: OpenCodeClient, val version: String, val port: Int) : ServerState
    data class Failed(val message: String, val detail: String) : ServerState
}

interface ServerHost {
    val state: StateFlow<ServerState>
    fun log(line: String)
    /** Full app only: edits the server's global opencode.json on disk (merge). false = not possible here (remote). */
    fun editGlobalConfig(edit: (kotlinx.serialization.json.JsonObject) -> kotlinx.serialization.json.JsonObject): Boolean = false
    /** Restarts a local server so it re-reads its config; no-op for a remote server. */
    fun restartServer() {}
}
