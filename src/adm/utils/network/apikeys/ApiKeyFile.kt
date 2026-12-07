package com.adm.utils.network.apikeys

import com.google.gson.GsonBuilder

/**
 * Shape of `config/engineerclient/api-keys.json`.
 *
 * Every field is nullable on purpose: Gson bypasses Kotlin constructors, so a missing JSON field
 * must not turn into a null assigned to a non-null Kotlin field.
 */
data class ApiKeyFile(
    /** header (default) | bearer | query */
    val placement: String? = null,
    /** Header name for [KeyPlacement.HEADER]. */
    val header: String? = null,
    /** Query parameter name for [KeyPlacement.QUERY]. */
    val queryParam: String? = null,
    val keys: List<Entry>? = null,
) {
    data class Entry(
        val id: String? = null,
        val owner: String? = null,
        val key: String? = null,
        val priority: Int? = null,
        val capacityPerMinute: Int? = null,
    )
}

fun parseApiKeyFile(json: String): ApiKeyFile =
    GsonBuilder().create().fromJson(json, ApiKeyFile::class.java) ?: ApiKeyFile()
