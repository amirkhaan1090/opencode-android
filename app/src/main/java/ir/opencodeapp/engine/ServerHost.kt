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
}
