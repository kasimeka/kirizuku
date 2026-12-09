package moe.shizuku.manager.log

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** The one JSON shape: snake_case fields, enum values in lowercase, absent rather than null. */
@OptIn(ExperimentalSerializationApi::class)
internal val recordJson = Json {
    classDiscriminator = EVENT
    namingStrategy = JsonNamingStrategy.SnakeCase
    encodeDefaults = true
    explicitNulls = false
    ignoreUnknownKeys = true
    decodeEnumsCaseInsensitive = true
}

internal const val EVENT = "event"

internal const val REFUSED = "refused"

/** The serial name of each event's data class, as `event` carries it. */
internal val eventDescriptors: Map<String, SerialDescriptor> =
    Record.serializer().descriptor.getElementDescriptor(1).let { events ->
        (0 until events.elementsCount).associate { events.getElementName(it) to events.getElementDescriptor(it) }
    }

internal data class Rendered(val event: String, val line: String)

/** A record as one JSON line: `event` first, then the shared fields, then the event's own. */
internal fun render(envelope: Envelope, record: Record): Rendered {
    val body = recordJson.encodeToJsonElement(Record.serializer(), record).jsonObject
    val event = body.getValue(EVENT) as JsonPrimitive
    val descriptor = eventDescriptors.getValue(event.content)
    val refused = mutableListOf<String>()
    val fields = body.filterKeys { it != EVENT }.mapValues { (name, value) -> clean(name, value, descriptor, refused) }

    val shared = recordJson.encodeToJsonElement(Envelope.serializer(), envelope.withRefused(refused)).jsonObject
    val sharedFields = shared.mapValues { (name, value) ->
        lowercaseEnums(value, Envelope.serializer().descriptor, name)
    }
    return Rendered(
        event.content,
        JsonObject(linkedMapOf<String, JsonElement>(EVENT to event) + sharedFields + fields).toString(),
    )
}

private fun Envelope.withRefused(refused: List<String>): Envelope =
    if (refused.isEmpty()) this else copy(refused = refused)

private fun clean(
    name: String,
    value: JsonElement,
    parent: SerialDescriptor,
    refused: MutableList<String>,
): JsonElement {
    val lowered = lowercaseEnums(value, parent, name)
    return if (containsSecret(lowered)) {
        refused += name
        JsonPrimitive(REFUSED)
    } else {
        lowered
    }
}

private fun containsSecret(value: JsonElement): Boolean =
    when (value) {
        is JsonPrimitive -> value.isString && Secrets.looksSecret(value.content)
        is JsonArray -> value.any(::containsSecret)
        is JsonObject -> value.values.any(::containsSecret)
    }

/** Enum values go out lowercase; the decoder reads them case-insensitively. */
private fun lowercaseEnums(value: JsonElement, parent: SerialDescriptor, name: String): JsonElement {
    val index = jsonNames(parent).indexOf(name)
    return if (index < 0) value else lowercaseEnums(value, parent.getElementDescriptor(index))
}

@OptIn(ExperimentalSerializationApi::class)
private fun lowercaseEnums(value: JsonElement, descriptor: SerialDescriptor): JsonElement =
    when {
        descriptor.isInline -> lowercaseEnums(value, descriptor.getElementDescriptor(0))
        descriptor.kind == SerialKind.ENUM && value is JsonPrimitive && value.isString ->
            JsonPrimitive(value.content.lowercase())
        descriptor.kind == StructureKind.LIST && value is JsonArray ->
            JsonArray(value.map { lowercaseEnums(it, descriptor.getElementDescriptor(0)) })
        descriptor.kind == StructureKind.CLASS && value is JsonObject ->
            JsonObject(value.mapValues { (name, field) -> lowercaseEnums(field, descriptor, name) })
        else -> value
    }

/** The JSON names of a class's fields, in element order. */
@OptIn(ExperimentalSerializationApi::class)
internal fun jsonNames(descriptor: SerialDescriptor): List<String> =
    (0 until descriptor.elementsCount).map {
        JsonNamingStrategy.SnakeCase.serialNameForJson(descriptor, it, descriptor.getElementName(it))
    }

/** A stored line read back; [record] is null for an event this build does not know, such as a newer one. */
internal data class Decoded(val envelope: Envelope, val record: Record?, val event: String)

internal fun decode(line: String): Decoded? =
    runCatching {
            val fields = recordJson.parseToJsonElement(line).jsonObject
            val event = (fields[EVENT] as? JsonPrimitive)?.content ?: return null
            val envelope = recordJson.decodeFromJsonElement(Envelope.serializer(), fields)
            val record =
                if (event in eventDescriptors) {
                    runCatching { recordJson.decodeFromJsonElement(Record.serializer(), fields) }.getOrNull()
                } else {
                    null
                }
            Decoded(envelope, record, event)
        }
        .getOrElse { if (it is SerializationException || it is IllegalArgumentException) null else throw it }
