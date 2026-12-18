package dev.permalan.p2p

/**
 * Last known P2P diagnostic state, filled where signaling/candidate information is already logged,
 * and read by the client status panel. All fields are written from background threads and read
 * from the render thread, hence @Volatile.
 */
object P2pDiagnostics {
    /** One of "mapped", "no_router", "refused", "cgnat". */
    @Volatile
    var upnp: String? = null

    /** One of "consistent", "varies", "unknown". */
    @Volatile
    var natMapping: String? = null

    /** Per-type candidate counts (Candidates.formatKindCounts). */
    @Volatile
    var localCandidates: String? = null

    @Volatile
    var listening: Boolean = false

    @Volatile
    var lastRequestAtMillis: Long? = null

    @Volatile
    var lastRequestPeer: String? = null

    /** One of "ntfy", "drive". */
    @Volatile
    var lastRequestVia: String? = null

    /** Set by P2pHost while the ntfy subscriber is running; cleared on stop. */
    @Volatile
    var ntfyStateProvider: (() -> String)? = null

    /** Set by P2pHost while its relay client runs: the relay's URL and state; cleared on stop. */
    @Volatile
    var relayProvider: (() -> Pair<String, String>)? = null

    /** The host's relay as (url, state), or null when the relay is off or stopped. */
    val relay: Pair<String, String>?
        get() = relayProvider?.invoke()

    /** Current ntfy subscriber state, or null when ntfy is disabled/stopped. */
    val ntfy: String?
        get() = ntfyStateProvider?.invoke()

    /** Host: time from request file creation/age to acceptance, if available. */
    @Volatile
    var lastSignalDelayMs: Long? = null

    /** P2pPunchStats.describe() text. */
    @Volatile
    var lastPunch: String? = null

    @Volatile
    var lastPunchAtMillis: Long? = null

    /** One of "connected", "failed", "no_answer". */
    @Volatile
    var lastResult: String? = null

    fun reset() {
        upnp = null
        natMapping = null
        localCandidates = null
        listening = false
        lastRequestAtMillis = null
        lastRequestPeer = null
        lastRequestVia = null
        lastSignalDelayMs = null
        lastPunch = null
        lastPunchAtMillis = null
        lastResult = null
    }
}
