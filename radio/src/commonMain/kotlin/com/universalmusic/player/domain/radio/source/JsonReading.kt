package com.universalmusic.player.domain.radio.source

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// These services are undocumented or change without notice. Reading field by field leaves out one
// odd entry, where decoding into classes would reject the whole answer for it.

internal operator fun JsonElement?.get(field: String): JsonElement? = (this as? JsonObject)?.get(field)

/** The entries of a list; empty for anything else. */
internal val JsonElement?.items: List<JsonElement> get() = (this as? JsonArray).orEmpty()

internal val JsonElement?.text: String?
    get() = (this as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

internal val JsonElement?.number: Long? get() = text?.toDoubleOrNull()?.toLong()

/** The answer as the list it should be; an error object must not read as "nothing found". */
internal fun JsonElement.itemsOrThrow(host: RadioHost): List<JsonElement> =
    this as? JsonArray ?: throw RadioLookupException("$host answered in an unknown form")

/** Every value under [field] at any depth, in document order, without looking under [skip]. */
internal fun JsonElement?.everywhere(field: String, skip: String? = null): Sequence<JsonElement> = sequence {
    when (val element = this@everywhere) {
        is JsonObject -> element.forEach { (name, value) ->
            when (name) {
                field -> yield(value)
                skip -> Unit
                else -> yieldAll(value.everywhere(field, skip))
            }
        }
        is JsonArray -> element.forEach { yieldAll(it.everywhere(field, skip)) }
        else -> Unit
    }
}
