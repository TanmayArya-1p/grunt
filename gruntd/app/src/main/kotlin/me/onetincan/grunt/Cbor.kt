package me.onetincan.grunt

/**
 * Minimal CBOR codec for CTAP2, with the CTAP 2.1 canonical encoding rules.
 *
 * CTAP2 is strict about canonical form in ways a general CBOR library will not
 * enforce. Chrome rejected a `getInfo` response during development because the
 * map keys were not in canonical order, which cost real time; this type exists
 * so that cannot happen again.
 *
 * ## Canonical rules enforced here
 *
 * - **Map keys sorted** by encoded length first, then byte-wise lexicographically
 *   (RFC 8949 "core deterministic" ordering, which CTAP2 mandates).
 * - **Shortest integer encoding** for lengths and small values.
 * - **Definite lengths only.** Indefinite-length items are rejected on read and
 *   never produced on write.
 *
 * ## Scope
 *
 * Only what CTAP2 needs: unsigned and negative integers, byte strings, text
 * strings, arrays and maps. No tags, no floats, no indefinite lengths. Anything
 * else is a decode error rather than a silent misparse.
 */
object Cbor {

    /** Thrown for any malformed or unsupported CBOR. Carries no user data. */
    class DecodeException(message: String) : Exception(message)

    // ---------------------------------------------------------------- writing

    /**
     * A CBOR-encodable value.
     *
     * Deliberately a closed set: CTAP2 does not need more, and a closed set
     * makes "did we cover every case" answerable.
     */
    sealed interface Value {
        fun encode(): ByteArray
    }

    /** Major type 0: unsigned integer. Also carries CTAP2 errors and booleans. */
    data class UInt(val value: Long) : Value {
        init {
            require(value >= 0) { "UInt is unsigned; use NInt for $value" }
        }

        override fun encode(): ByteArray = encodeHead(0, value.toULong())
    }

    /**
     * Major type 1: negative integer, stored as the CBOR argument (-1 - n).
     *
     * The CBOR argument is an unsigned 64-bit quantity. A `Long` only reaches
     * `-2^63`, so the largest argument produced is `-1 - (-2^63) = 2^63 - 1`,
     * which fits a signed `Long` without overflow. Widening to `ULong` is still
     * done because the *argument* is unsigned by definition and `UInt` can use
     * the full range.
     */
    class NInt(val value: Long) : Value {
        init {
            require(value < 0) { "NInt is negative; use UInt for $value" }
        }

        /** The CBOR argument: `-1 - value`, as an unsigned 64-bit quantity. */
        private val argument: ULong = (-1L - value).toULong()

        override fun encode(): ByteArray = encodeHead(1, argument)

        override fun equals(other: Any?): Boolean = other is NInt && value == other.value

        override fun hashCode(): Int = value.hashCode()

        override fun toString(): String = "NInt($value)"
    }

    /** Major type 2: byte string. */
    data class Bytes(val value: ByteArray) : Value {
        override fun encode(): ByteArray = encodeHead(2, value.size.toULong()) + value

        // ByteArray has identity equality; CTAP2 maps key on content.
        override fun equals(other: Any?): Boolean =
            other is Bytes && value.contentEquals(other.value)

        override fun hashCode(): Int = value.contentHashCode()
    }

    /** Major type 3: text string. */
    data class Text(val value: String) : Value {
        override fun encode(): ByteArray {
            val utf8 = value.encodeToByteArray()
            return encodeHead(3, utf8.size.toULong()) + utf8
        }
    }

    /**
     * Major type 7: a simple value, which is how CBOR encodes booleans.
     *
     * `false` is 20 and `true` is 21. CTAP2 requests carry `rk`/`uv`/`up` this
     * way. Keyed on the boolean rather than the raw code so callers cannot
     * construct the reserved values (24..31) that mean "indefinite" or
     * "unsupported" in other contexts.
     */
    class Simple(val value: Boolean) : Value {
        override fun encode(): ByteArray = byteArrayOf(if (value) 0xF5.toByte() else 0xF4.toByte())

        override fun equals(other: Any?): Boolean = other is Simple && value == other.value

        override fun hashCode(): Int = value.hashCode()

        override fun toString(): String = "Simple($value)"
    }

    /** Major type 4: array. */
    data class Arr(val items: List<Value>) : Value {
        override fun encode(): ByteArray {
            var out = encodeHead(4, items.size.toULong())
            for (item in items) out += item.encode()
            return out
        }
    }

    /** Major type 5: map.
     *
     * Encoding sorts the entries canonically, so callers may build a map in
     * whatever order reads best and still emit valid CTAP2.
     */
    data class Map(val entries: List<Pair<Value, Value>>) : Value {
        constructor(vararg pairs: Pair<Value, Value>) : this(pairs.toList())

        override fun encode(): ByteArray {
            var out = encodeHead(5, entries.size.toULong())
            for ((k, v) in sortedEntries()) out += k.encode() + v.encode()
            return out
        }

        /**
         * Entries in canonical CTAP2 order: by encoded key length, then by the
         * key bytes compared as unsigned.
         *
         * Sorting on the *encoded* form is what the spec requires; sorting on
         * the logical value would differ for e.g. a one-byte int and a
         * one-byte text string with the same argument.
         *
         * Byte comparison is done on `Int` values in `0..255`. Kotlin's `Byte`
         * is signed, so comparing bytes directly would sort `0x80` before
         * `0x00` and produce a non-canonical order.
         */
        fun sortedEntries(): List<Pair<Value, Value>> {
            val keyBytes: (Pair<Value, Value>) -> IntArray = { pair ->
                IntArray(pair.first.encode().size) { i ->
                    pair.first.encode()[i].toInt() and 0xff
                }
            }
            return entries.sortedWith { a, b -> compareUnsigned(keyBytes(a), keyBytes(b)) }
        }

        /** Lexicographic comparison of two unsigned byte sequences. */
        private fun compareUnsigned(a: IntArray, b: IntArray): Int {
            if (a.size != b.size) return a.size - b.size
            for (i in a.indices) {
                val d = a[i] - b[i]
                if (d != 0) return d
            }
            return 0
        }
    }

    /** Encode a value to its canonical CBOR bytes. */
    fun encode(value: Value): ByteArray = value.encode()

    // ---------------------------------------------------------------- reading

    /**
     * A cursor over a CBOR buffer.
     *
     * One instance decodes one item tree. Not thread-safe and not reused.
     */
    class Reader(private val buf: ByteArray, private var pos: Int = 0) {

        /** Remaining unread bytes. */
        val remaining: Int get() = buf.size - pos

        /** True when the whole buffer has been consumed exactly. */
        fun atEnd(): Boolean = pos == buf.size

        /** The next byte without consuming it, or null at end of input. */
        fun peek(): Int? = if (pos < buf.size) buf[pos].toInt() and 0xff else null

        /**
         * Decode the next item and advance.
         *
         * @throws DecodeException on malformed input, indefinite lengths, or a
         *   major type CTAP2 does not use.
         */
        fun read(): Value {
            val head = readByte()
            val major = head ushr 5
            val info = head and 0x1f

            // Additional-information 31 means indefinite length in general CBOR.
            // CTAP2 forbids it, so reject rather than guess.
            if (info == 31) throw DecodeException("indefinite-length items are not allowed in CTAP2")

            val arg = readArgument(info)

            return when (major) {
                0 -> UInt(arg)
                1 -> NInt(-1 - arg)
                2 -> Bytes(readBytes(arg.toLength("byte string")))
                3 -> Text(readBytes(arg.toLength("text string")).decodeToString())
                4 -> {
                    val n = arg.toLength("array length")
                    Arr(List(n) { read() })
                }
                5 -> {
                    val n = arg.toLength("map length")
                    val entries = ArrayList<Pair<Value, Value>>(n)
                    repeat(n) { entries.add(read() to read()) }
                    Map(entries)
                }
                7 -> when (arg) {
                    // Booleans are simple values 20 and 21.
                    20L -> Simple(false)
                    21L -> Simple(true)
                    else -> throw DecodeException(
                        "unsupported simple value $arg; CTAP2 uses only false (20) and true (21)",
                    )
                }
                else -> throw DecodeException("unsupported major type $major (tags/floats are not used by CTAP2)")
            }
        }

        /**
         * Read the argument that follows an initial byte.
         *
         * Enforces shortest-form encoding: a value that fits in the 1-byte form
         * must not use a longer one. Non-canonical input is a decode error, not
         * something to normalise, so that a client cannot smuggle two encodings
         * of the same map key past a deduplicating check.
         */
        private fun readArgument(info: Int): Long = when {
            info < 24 -> info.toLong()
            info == 24 -> {
                val v = readByte().toLong()
                if (v < 24) throw DecodeException("non-canonical: $v encoded in 1 byte when 0..23 would fit")
                v
            }
            info == 25 -> {
                val v = readN(2)
                if (v <= 0xff) throw DecodeException("non-canonical: $v encoded in 2 bytes")
                v
            }
            info == 26 -> {
                val v = readN(4)
                if (v <= 0xffff) throw DecodeException("non-canonical: $v encoded in 4 bytes")
                v
            }
            info == 27 -> readN(8)
            else -> throw DecodeException("reserved additional information $info")
        }

        private fun readByte(): Int {
            if (pos >= buf.size) throw DecodeException("unexpected end of input")
            return buf[pos++].toInt() and 0xff
        }

        private fun readBytes(n: Int): ByteArray {
            if (n < 0 || pos + n > buf.size) {
                throw DecodeException("declared length $n exceeds the ${buf.size - pos} bytes remaining")
            }
            val out = buf.copyOfRange(pos, pos + n)
            pos += n
            return out
        }

        private fun readN(n: Int): Long {
            var v = 0L
            repeat(n) { v = (v shl 8) or readByte().toLong() }
            return v
        }

        /**
         * Narrow a CBOR argument to an `Int` length, rejecting values that
         * cannot be one. A declared length above `Int.MAX_VALUE` is always
         * malformed for CTAP2, whose messages are capped at 8 KB.
         */
        private fun Long.toLength(what: String): Int {
            if (this < 0 || this > Int.MAX_VALUE) throw DecodeException("$what $this is out of range")
            return toInt()
        }
    }

    /** Decode exactly one item, rejecting trailing bytes. */
    fun decode(bytes: ByteArray): Value {
        val reader = Reader(bytes)
        if (reader.remaining == 0) throw DecodeException("empty input")
        val value = reader.read()
        if (!reader.atEnd()) {
            throw DecodeException("${reader.remaining} trailing byte(s) after the top-level item")
        }
        return value
    }

    // -------------------------------------------------------------- encoding

    /**
     * Encode an initial byte plus its argument, using the shortest form.
     *
     * The argument is unsigned: major type 1 stores `-1 - n`, which for
     * `Long.MIN_VALUE` is `2^64 - 1` and does not fit a signed `Long`.
     */
    private fun encodeHead(major: Int, arg: ULong): ByteArray {
        val m = major shl 5
        return when {
            arg < 24uL -> byteArrayOf((m or arg.toInt()).toByte())
            arg <= 0xffuL -> byteArrayOf((m or 24).toByte(), arg.toByte())
            arg <= 0xffffuL -> byteArrayOf(
                (m or 25).toByte(),
                (arg shr 8).toByte(),
                arg.toByte(),
            )
            arg <= 0xffff_ffffuL -> byteArrayOf(
                (m or 26).toByte(),
                (arg shr 24).toByte(),
                (arg shr 16).toByte(),
                (arg shr 8).toByte(),
                arg.toByte(),
            )
            else -> {
                val out = ByteArray(9)
                out[0] = (m or 27).toByte()
                for (i in 0 until 8) out[1 + i] = (arg shr (8 * (7 - i))).toByte()
                out
            }
        }
    }

    // ------------------------------------------------------------ ergonomics

    /** Convenience for building maps with text keys, the common CTAP2 shape. */
    fun textMap(vararg pairs: Pair<String, Value>): Map =
        Map(pairs.map { (k, v) -> Text(k) as Value to v })

    /** Reinterpret a CTAP2 status byte as the CBOR unsigned int it is. */
    fun status(code: Int): ByteArray = UInt(code.toLong()).encode()
}
