package com.lurebat.keyboard71

/**
 * Reads the few harmless fields of Android's native crash record (a protobuf,
 * system/core/debuggerd/proto/tombstone.proto): the signal and the crashed
 * thread's call stack. The record also holds registers, memory and log lines,
 * which can contain typed text; those fields are skipped unread.
 */
object Tombstone {
    private class Reader(private val data: ByteArray, private var at: Int = 0, private val end: Int = data.size) {
        fun more() = at < end

        fun varint(): Long {
            var value = 0L
            var shift = 0
            while (true) {
                if (at >= end || shift > 63) throw IllegalArgumentException("bad record")
                val b = data[at++].toInt()
                value = value or ((b and 0x7f).toLong() shl shift)
                if (b >= 0) return value
                shift += 7
            }
        }

        private fun take(n: Long): Int {
            if (n < 0 || n > end - at) throw IllegalArgumentException("bad record")
            return at.also { at += n.toInt() }
        }

        fun message(): Reader = varint().let { n -> take(n).let { Reader(data, it, it + n.toInt()) } }
        fun string(): String = varint().let { n -> String(data, take(n), n.toInt(), Charsets.UTF_8) }

        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> take(8)
                2 -> take(varint())
                5 -> take(4)
                else -> throw IllegalArgumentException("bad record")
            }
        }

        /** Calls [field] with each field's number; it returns whether it read the value. */
        inline fun fields(field: (Int, Int) -> Boolean) {
            while (more()) {
                val tag = varint().toInt()
                if (!field(tag ushr 3, tag and 7)) skip(tag and 7)
            }
        }
    }

    private class CrashedThread(val name: String, val frames: List<String>)

    fun describe(record: ByteArray): List<String> = try {
        parse(record)
    } catch (e: IllegalArgumentException) {
        listOf("(Android's crash record could not be read)")
    }

    private fun parse(record: ByteArray): List<String> {
        var crashed = 0L
        var signal = ""
        val threads = HashMap<Long, CrashedThread>()
        val reader = Reader(record)
        reader.fields { number, wire ->
            when {
                number == 6 && wire == 0 -> { crashed = reader.varint(); true }
                number == 10 && wire == 2 -> { signal = signal(reader.message()); true }
                number == 16 && wire == 2 -> {
                    val entry = reader.message()
                    var id = 0L
                    var thread: CrashedThread? = null
                    entry.fields { n, w ->
                        when {
                            n == 1 && w == 0 -> { id = entry.varint(); true }
                            n == 2 && w == 2 -> { thread = thread(entry.message()); true }
                            else -> false
                        }
                    }
                    thread?.let { threads[id] = it }
                    true
                }
                else -> false
            }
        }
        val thread = threads[crashed] ?: return listOf(signal).filter { it.isNotEmpty() }
        return listOf("$signal on thread ${thread.name}") + thread.frames.map { "  $it" }
    }

    private fun signal(m: Reader): String {
        var name = ""
        var code = ""
        m.fields { n, w ->
            when {
                n == 2 && w == 2 -> { name = m.string(); true }
                n == 4 && w == 2 -> { code = m.string(); true }
                else -> false
            }
        }
        return "$name ($code)"
    }

    private fun thread(m: Reader): CrashedThread {
        var name = ""
        val frames = ArrayList<String>()
        m.fields { n, w ->
            when {
                n == 2 && w == 2 -> { name = m.string(); true }
                n == 4 && w == 2 && frames.size < 40 -> { frames += frame(m.message()); true }
                else -> false
            }
        }
        return CrashedThread(name, frames)
    }

    private fun frame(m: Reader): String {
        var pc = 0L
        var function = ""
        var offset = 0L
        var file = ""
        m.fields { n, w ->
            when {
                n == 1 && w == 0 -> { pc = m.varint(); true }
                n == 4 && w == 2 -> { function = m.string(); true }
                n == 5 && w == 0 -> { offset = m.varint(); true }
                n == 6 && w == 2 -> { file = m.string(); true }
                else -> false
            }
        }
        val place = file.substringAfterLast('/')
        return "%08x %s%s".format(pc, place, if (function.isEmpty()) "" else " $function+$offset")
    }
}
