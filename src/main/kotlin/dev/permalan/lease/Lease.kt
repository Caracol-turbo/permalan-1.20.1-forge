package dev.permalan.lease

import com.google.gson.Gson
import com.google.gson.GsonBuilder

data class Holder(val id: String, val name: String)

data class Transport(val type: String, val addr: String)      // e.g. "p2p", "e4mc", "upnp", "lan"

enum class LeaseState { HOSTING, STARTING, HANDOFF, IDLE }

data class Lease(
    val epoch: Long,
    val head: String?,                 // path of the newest manifest, null before the first upload
    val holder: Holder?,
    val state: LeaseState,
    val handoffTo: Holder?,
    val transports: List<Transport>,
    val heartbeatMillis: Long,
    val modsHash: String,
    val mcVersion: String,
    val coordinator: String? = null,
    val hostingSinceMillis: Long? = null,   // when state became HOSTING (server clock); null on old leases
    val startPhase: String? = null,         // "downloading" | "confirming" | "opening" while the host starts; null on old leases
    val startProgress: Int? = null,         // 0-100, only while startPhase == "downloading"
)

object LeaseJson {
    private val gson: Gson = GsonBuilder().disableHtmlEscaping().create()

    fun toJson(l: Lease): ByteArray = gson.toJson(l).toByteArray(Charsets.UTF_8)

    fun fromJson(b: ByteArray): Lease = gson.fromJson(String(b, Charsets.UTF_8), Lease::class.java)
}
