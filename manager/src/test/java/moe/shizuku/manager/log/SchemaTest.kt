package moe.shizuku.manager.log

import java.io.File
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The checked-in schema file is generated from the record types; this fails when the two differ. To accept a change to
 * the records, run the tests once with KIRIZUKU_WRITE_LOG_SCHEMA=1, which writes the file, and commit it.
 */
class SchemaTest {

    private val schemaFile = File("../docs/log-schema.json")

    private val pretty = Json { prettyPrint = true }

    @Test
    fun `the checked-in schema is the one the record types generate`() {
        val generated = pretty.encodeToString(JsonElement.serializer(), generateSchema()) + "\n"
        if (System.getenv("KIRIZUKU_WRITE_LOG_SCHEMA") == "1") schemaFile.writeText(generated)
        assertTrue("${schemaFile.path} is missing; generate it (see the class comment)", schemaFile.exists())
        assertEquals("the records changed; regenerate ${schemaFile.path}", generated, schemaFile.readText())
    }

    @Test
    fun `every event has a sample, so every event is checked`() {
        val sampled = samples().map { render(sampleEnvelope(), it).event }.toSet()
        assertEquals(eventDescriptors.keys, sampled)
    }

    @Test
    fun `every event's record, shared fields filled in, matches the schema file`() {
        val schema = Json.parseToJsonElement(schemaFile.readText()).jsonObject
        samples().forEach { record ->
            val line = Json.parseToJsonElement(render(sampleEnvelope(), record).line).jsonObject
            val problems = validate(line, schema)
            assertTrue("${record::class.simpleName}: $problems", problems.isEmpty())
        }
    }

    @Test
    fun `a stored line, with its mirror state, matches the schema file too`() {
        val schema = Json.parseToJsonElement(schemaFile.readText()).jsonObject
        val store = store()
        Log.sink = store
        try {
            Log.event(ServerStateChange(ServerState.STOPPED, ServerState.STARTING))
        } finally {
            Log.sink = Sink.Nowhere
        }
        val line = Json.parseToJsonElement(store.entries().single().json).jsonObject
        assertEquals(emptyList<String>(), validate(line, schema))
    }

    @Test
    fun `no field is named like a secret, and no event field shadows a shared one`() {
        val shared = jsonNames(Envelope.serializer().descriptor).toSet() + EVENT
        eventDescriptors.forEach { (event, descriptor) ->
            jsonNames(descriptor).forEach { name ->
                assertFalse("$event.$name is named like a secret", Secrets.forbiddenName(name))
                assertFalse("$event.$name is also a shared field", name in shared)
            }
        }
        shared.forEach { assertFalse("$it is named like a secret", Secrets.forbiddenName(it)) }
    }

    @Test
    fun `a line with an unknown field or a wrong type fails the check`() {
        val schema = Json.parseToJsonElement(schemaFile.readText()).jsonObject
        val line = Json.parseToJsonElement(render(sampleEnvelope(), BootEvent(BootWhat.BOOT_COMPLETED)).line).jsonObject
        val extra = JsonObject(line + ("message" to JsonPrimitive("free text")))
        val wrong = JsonObject(line + ("what" to JsonPrimitive("rebooted")))
        assertFalse(validate(extra, schema).isEmpty())
        assertFalse(validate(wrong, schema).isEmpty())
    }
}

internal fun sampleEnvelope() =
    envelope(testEnvironment, Stamp(RecordId(7), RecordId(3), 1_800_000_000_000L, 5_000L, true, 12L), Level.INFO)

private fun generateSchema(): JsonObject = buildJsonObject {
    put("schema", SCHEMA_VERSION)
    put(
        "event",
        buildJsonObject {
            put("type", "enum")
            put("values", strings(eventDescriptors.keys.sorted()))
        },
    )
    put("shared", fields(Envelope.serializer().descriptor))
    put("events", JsonObject(eventDescriptors.toSortedMap().mapValues { (_, descriptor) -> fields(descriptor) }))
    put(
        "forbidden",
        buildJsonObject {
            put("name_words", strings(Secrets.FORBIDDEN_NAME_WORDS))
            put("name_parts", strings(Secrets.FORBIDDEN_NAME_PARTS))
            put("value_shapes", strings(Secrets.FORBIDDEN_VALUE_SHAPES))
        },
    )
}

private fun strings(values: Iterable<String>) = buildJsonArray { values.forEach { add(JsonPrimitive(it)) } }

private fun fields(descriptor: SerialDescriptor): JsonObject =
    JsonObject(
        jsonNames(descriptor)
            .mapIndexed { index, name ->
                val element = descriptor.getElementDescriptor(index)
                name to JsonObject(type(element) + ("required" to JsonPrimitive(!element.isNullable)))
            }
            .toMap()
    )

@OptIn(ExperimentalSerializationApi::class)
private fun type(descriptor: SerialDescriptor): JsonObject =
    when {
        descriptor.isInline -> type(descriptor.getElementDescriptor(0))
        descriptor.kind == PrimitiveKind.STRING -> buildJsonObject { put("type", "string") }
        descriptor.kind == PrimitiveKind.INT || descriptor.kind == PrimitiveKind.LONG ->
            buildJsonObject { put("type", "integer") }
        descriptor.kind == PrimitiveKind.BOOLEAN -> buildJsonObject { put("type", "boolean") }
        descriptor.kind == SerialKind.ENUM ->
            buildJsonObject {
                put("type", "enum")
                put("values", strings(descriptor.elementNames.map { it.lowercase() }))
            }
        descriptor.kind == StructureKind.LIST ->
            buildJsonObject {
                put("type", "list")
                put("items", type(descriptor.getElementDescriptor(0)))
            }
        descriptor.kind == StructureKind.CLASS || descriptor.kind == StructureKind.OBJECT ->
            buildJsonObject {
                put("type", "object")
                put("fields", fields(descriptor))
            }
        else -> error("no schema type for ${descriptor.serialName} (${descriptor.kind})")
    }

/** What is wrong with [line] against [schema]; empty when nothing is. */
internal fun validate(line: JsonObject, schema: JsonObject): List<String> {
    val event = line[EVENT]?.jsonPrimitive?.content ?: return listOf("no event")
    val eventFields = schema.getValue("events").jsonObject[event]?.jsonObject ?: return listOf("unknown event $event")
    val shared = schema.getValue("shared").jsonObject
    return checkFields(line - EVENT, JsonObject(shared + eventFields), event)
}

private fun checkFields(values: Map<String, JsonElement>, fields: JsonObject, at: String): List<String> {
    val unknown = (values.keys - fields.keys).map { "$at.$it is not in the schema" }
    val missing =
        fields
            .filter { (name, spec) ->
                spec.jsonObject.getValue("required").jsonPrimitive.content == "true" && name !in values
            }
            .map { "$at.${it.key} is required" }
    val wrong =
        values
            .filterKeys { it in fields }
            .flatMap { (name, value) -> checkType(value, fields.getValue(name).jsonObject, "$at.$name") }
    return unknown + missing + wrong
}

private fun checkType(value: JsonElement, spec: JsonObject, at: String): List<String> {
    val primitive = value as? JsonPrimitive
    val wrong = listOf("$at has the wrong type: $value")
    fun unless(ok: Boolean) = if (ok) emptyList() else wrong
    return when (spec.getValue("type").jsonPrimitive.content) {
        "string" -> unless(primitive?.isString == true)
        "integer" -> unless(primitive?.isString == false && primitive.longOrNull != null)
        "boolean" -> unless(primitive?.isString == false && primitive.booleanOrNull != null)
        "enum" ->
            unless(
                primitive?.isString == true &&
                    spec.getValue("values").jsonArray.any { it.jsonPrimitive.content == primitive.content }
            )
        "list" ->
            (value as? JsonArray)?.flatMapIndexed { index, item ->
                checkType(item, spec.getValue("items").jsonObject, "$at[$index]")
            } ?: wrong
        "object" -> (value as? JsonObject)?.let { checkFields(it, spec.getValue("fields").jsonObject, at) } ?: wrong
        else -> wrong
    }
}
