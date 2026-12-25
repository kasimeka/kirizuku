package moe.shizuku.manager.ext.vm

/** Typed Lua value carried across the TLV bridge. */
sealed interface LuaValue {
    data object Nil : LuaValue

    @JvmInline value class Bool(val value: Boolean) : LuaValue

    @JvmInline value class IntVal(val value: Long) : LuaValue

    @JvmInline value class DoubleVal(val value: Double) : LuaValue

    @JvmInline value class Str(val value: String) : LuaValue

    class Bytes(val value: ByteArray) : LuaValue {
        override fun equals(other: Any?): Boolean = other is Bytes && value.contentEquals(other.value)

        override fun hashCode(): Int = value.contentHashCode()

        override fun toString(): String = "Bytes(size=${value.size})"
    }

    @JvmInline value class Array(val items: List<LuaValue>) : LuaValue

    @JvmInline value class MapVal(val entries: Map<String, LuaValue>) : LuaValue

    companion object {
        fun of(value: Boolean): LuaValue = Bool(value)

        fun of(value: Int): LuaValue = IntVal(value.toLong())

        fun of(value: Long): LuaValue = IntVal(value)

        fun of(value: Double): LuaValue = DoubleVal(value)

        fun of(value: String): LuaValue = Str(value)

        fun of(value: ByteArray): LuaValue = Bytes(value)

        fun array(vararg items: LuaValue): Array = Array(items.toList())

        fun map(vararg pairs: Pair<String, LuaValue>): MapVal = MapVal(linkedMapOf(*pairs))
    }
}

fun LuaValue?.asStrOrNull(): String? = (this as? LuaValue.Str)?.value

fun LuaValue?.asBoolOrNull(): Boolean? = (this as? LuaValue.Bool)?.value

fun LuaValue?.asLongOrNull(): Long? = (this as? LuaValue.IntVal)?.value

fun LuaValue?.asIntOrNull(): Int? = (this as? LuaValue.IntVal)?.value?.toInt()

fun LuaValue?.asDoubleOrNull(): Double? =
    when (this) {
        is LuaValue.DoubleVal -> value
        is LuaValue.IntVal -> value.toDouble()
        else -> null
    }

fun LuaValue?.asArrayOrNull(): List<LuaValue>? = (this as? LuaValue.Array)?.items

fun LuaValue?.asMapOrNull(): Map<String, LuaValue>? = (this as? LuaValue.MapVal)?.entries

fun LuaValue?.asBytesOrNull(): ByteArray? = (this as? LuaValue.Bytes)?.value
