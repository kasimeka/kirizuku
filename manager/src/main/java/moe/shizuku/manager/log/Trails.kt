// listSerialDescriptor, for the list shape these fields render as.
@file:OptIn(ExperimentalSerializationApi::class)

package moe.shizuku.manager.log

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.listSerialDescriptor
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.encoding.decodeStructure
import kotlinx.serialization.encoding.encodeCollection

/*
 * The fields a unit of work adds to as it goes, held in fixed storage allocated with the record, so adding to them
 * allocates nothing. Each has a capacity, and what does not fit is counted rather than grown into.
 */

/** A set of one enum's values, rendered as the list of those present, in declaration order. */
@Serializable(with = FlagsSerializer::class)
class Flags<E : Enum<E>> internal constructor(internal var bits: Long) {
    constructor() : this(0L)

    @Synchronized
    fun add(value: E) {
        require(value.ordinal < Long.SIZE_BITS) { "an enum in a log record has at most ${Long.SIZE_BITS} values" }
        bits = bits or (1L shl value.ordinal)
    }

    @Synchronized
    fun remove(value: E) {
        bits = bits and (1L shl value.ordinal).inv()
    }

    operator fun contains(value: E): Boolean = bits and (1L shl value.ordinal) != 0L

    fun isEmpty(): Boolean = bits == 0L

    override fun equals(other: Any?): Boolean = other is Flags<*> && other.bits == bits

    override fun hashCode(): Int = bits.hashCode()

    override fun toString(): String = "Flags(${bits.toString(2)})"
}

class FlagsSerializer<E : Enum<E>>(element: KSerializer<E>) : KSerializer<Flags<E>> {
    private val names = element.descriptor

    override val descriptor: SerialDescriptor = listSerialDescriptor(element.descriptor)

    override fun serialize(encoder: Encoder, value: Flags<E>) {
        val present = (0 until names.elementsCount).filter { value.bits and (1L shl it) != 0L }
        encoder.encodeCollection(descriptor, present.size) {
            present.forEachIndexed { index, ordinal ->
                encodeStringElement(descriptor, index, names.getElementName(ordinal))
            }
        }
    }

    override fun deserialize(decoder: Decoder): Flags<E> =
        Flags<E>().also { flags ->
            decodeNames(decoder, descriptor, names) { ordinal -> flags.bits = flags.bits or (1L shl ordinal) }
        }
}

/** One enum's values in the order they happened, up to [capacity]; later ones are counted in [dropped]. */
@Serializable(with = SeqSerializer::class)
class Seq<E : Enum<E>>(private val capacity: Int) {
    private val ordinals = ByteArray(capacity)

    var size = 0
        private set

    var dropped = 0
        private set

    fun add(value: E) = addOrdinal(value.ordinal)

    @Synchronized
    internal fun addOrdinal(ordinal: Int) {
        if (size == capacity) {
            dropped++
            return
        }
        ordinals[size++] = ordinal.toByte()
    }

    internal fun ordinalAt(index: Int): Int = ordinals[index].toInt()

    override fun equals(other: Any?): Boolean =
        other is Seq<*> && other.size == size && (0 until size).all { other.ordinalAt(it) == ordinalAt(it) }

    override fun hashCode(): Int = (0 until size).fold(size) { hash, index -> hash * 31 + ordinalAt(index) }

    override fun toString(): String = "Seq(${(0 until size).map(::ordinalAt)})"
}

class SeqSerializer<E : Enum<E>>(element: KSerializer<E>) : KSerializer<Seq<E>> {
    private val names = element.descriptor

    override val descriptor: SerialDescriptor = listSerialDescriptor(element.descriptor)

    override fun serialize(encoder: Encoder, value: Seq<E>) {
        encoder.encodeCollection(descriptor, value.size) {
            for (index in 0 until value.size) {
                encodeStringElement(descriptor, index, names.getElementName(value.ordinalAt(index)))
            }
        }
    }

    override fun deserialize(decoder: Decoder): Seq<E> {
        val ordinals = mutableListOf<Int>()
        decodeNames(decoder, descriptor, names) { ordinals += it }
        return Seq<E>(ordinals.size).also { seq -> ordinals.forEach { seq.addOrdinal(it) } }
    }
}

internal inline fun decodeNames(
    decoder: Decoder,
    descriptor: SerialDescriptor,
    names: SerialDescriptor,
    crossinline onOrdinal: (Int) -> Unit,
) {
    decoder.decodeStructure(descriptor) {
        while (true) {
            val index = decodeElementIndex(descriptor)
            if (index == CompositeDecoder.DECODE_DONE) break
            // Rendered lowercase; an unknown name comes from a newer build and is skipped.
            val ordinal = names.getElementIndex(decodeStringElement(descriptor, index).uppercase())
            if (ordinal >= 0) onOrdinal(ordinal)
        }
    }
}

/** One port a start looked at: where it came from and what became of it. */
@Serializable data class PortTry(val port: Int, val source: PortSource, val verdict: PortVerdict)

enum class PortSource {
    TCP_PORT_PROPERTY,
    TLS_PROPERTY,
    REMEMBERED,
    APP_SETTING,
    MDNS,
    SCAN,
}

enum class PortVerdict {
    ANSWERED,
    ANNOUNCED,
    NOT_ANSWERING,
    FROM_ANOTHER_BOOT,
    NO_BOOT_RECORDED,
    CONNECTION_FAILED,
    REFUSED,
}

/** The ports a start tried, each (port, source, verdict) once, in order. */
@Serializable(with = PortTrailSerializer::class)
class PortTrail internal constructor(private val capacity: Int) {
    constructor() : this(CAPACITY)

    private val ports = IntArray(capacity)
    private val sources = ByteArray(capacity)
    private val verdicts = ByteArray(capacity)

    var size = 0
        private set

    var dropped = 0
        private set

    // A start's port search adds from several coroutines at once.
    @Synchronized
    fun add(port: Int, source: PortSource, verdict: PortVerdict) {
        val seen =
            (0 until size).any {
                ports[it] == port && sources[it].toInt() == source.ordinal && verdicts[it].toInt() == verdict.ordinal
            }
        if (seen) return
        if (size == capacity) {
            dropped++
            return
        }
        ports[size] = port
        sources[size] = source.ordinal.toByte()
        verdicts[size] = verdict.ordinal.toByte()
        size++
    }

    internal fun entries(): List<PortTry> =
        (0 until size).map {
            PortTry(ports[it], PortSource.entries[sources[it].toInt()], PortVerdict.entries[verdicts[it].toInt()])
        }

    override fun equals(other: Any?): Boolean = other is PortTrail && other.entries() == entries()

    override fun hashCode(): Int = entries().hashCode()

    override fun toString(): String = "PortTrail(${entries()})"

    companion object {
        /** Every candidate source, a few fresh searches, and room to spare. */
        const val CAPACITY = 16
    }
}

object PortTrailSerializer : KSerializer<PortTrail> {
    private val list = ListSerializer(PortTry.serializer())

    override val descriptor: SerialDescriptor = list.descriptor

    override fun serialize(encoder: Encoder, value: PortTrail) = list.serialize(encoder, value.entries())

    override fun deserialize(decoder: Decoder): PortTrail =
        PortTrail().also { trail -> list.deserialize(decoder).forEach { trail.add(it.port, it.source, it.verdict) } }
}
