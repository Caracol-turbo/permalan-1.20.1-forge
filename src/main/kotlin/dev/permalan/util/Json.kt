package dev.permalan.util

import com.google.gson.Gson
import com.google.gson.GsonBuilder

/** Shared Gson instances (Gson is thread-safe). Files that need another configuration build their own. */
object Json {
    /** Gson defaults. */
    val default: Gson = Gson()

    /** HTML escaping off, nulls omitted. */
    val compact: Gson = GsonBuilder().disableHtmlEscaping().create()

    /** HTML escaping off, nulls written. */
    val withNulls: Gson = GsonBuilder().disableHtmlEscaping().serializeNulls().create()
}
