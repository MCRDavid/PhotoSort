package uk.daviduk.photosort.core

/**
 * The few useful lines of the report Android keeps when a library crashes ("tombstone"). Its
 * layout is published as debuggerd/proto/tombstone.proto in Android's source. The report also
 * holds memory, open files and logs, which could name a photo. Those are never read here.
 */
object CrashReport {
    fun summary(report: ByteArray): String? = try {
        val all = fields(report)
        val tid = all.number(6)
        val signal = all.part(10)?.let { fields(it).text(2) }
        val abort = all.text(14)?.let(::clean)
        val causes = all.parts(15).mapNotNull { fields(it).text(1)?.let(::clean) }
        val thread = all.parts(16).map(::fields).firstOrNull { it.number(1) == tid }?.part(2)?.let(::fields)
        val frames = thread?.parts(4).orEmpty().take(16).map { f ->
            val frame = fields(f)
            val library = frame.text(6).orEmpty().substringAfterLast('/').substringAfterLast('!')
            val function = frame.text(4).orEmpty().ifEmpty { "+%x".format(frame.number(1) ?: 0L) }
            "  at $library ${function.take(120)}"
        }
        (listOfNotNull(signal, abort?.takeIf { it.isNotEmpty() }, thread?.text(2)?.let { "in ${clean(it)}" }) + causes + frames)
            .joinToString("\n").ifEmpty { null }
    } catch (_: RuntimeException) { null }

    /** Without anything that looks like a path or a file name. */
    private fun clean(text: String) =
        text.lineSequence().first().replace(Regex("""[^\s'"(]*/\S.*?(?=['":,;)]|$)"""), "(path)").replace(Regex("""(?i)[^'":(]*\.(jpe?g|png|heic|webp|gif|dng|avif|heif|bmp)\b"""), "(file)").take(200)

    private class Field(val number: Int, val value: Long, val bytes: ByteArray?)

    private fun List<Field>.number(n: Int) = firstOrNull { it.number == n && it.bytes == null }?.value
    private fun List<Field>.parts(n: Int) = filter { it.number == n }.mapNotNull { it.bytes }
    private fun List<Field>.part(n: Int) = parts(n).firstOrNull()
    private fun List<Field>.text(n: Int) = part(n)?.toString(Charsets.UTF_8)

    /** Splits one message of the usual protocol buffer layout into its fields. */
    private fun fields(b: ByteArray): List<Field> {
        val out = ArrayList<Field>()
        var i = 0
        fun varint(): Long {
            var v = 0L; var shift = 0
            while (true) {
                val x = b[i++].toInt()
                v = v or ((x and 127).toLong() shl shift)
                if (x >= 0) return v
                shift += 7
                require(shift < 64)
            }
        }
        while (i < b.size) {
            val tag = varint(); val n = (tag ushr 3).toInt()
            when ((tag and 7).toInt()) {
                0 -> out += Field(n, varint(), null)
                1 -> { require(i + 8 <= b.size); i += 8 }
                2 -> {
                    val size = varint(); require(size in 0..(b.size - i).toLong())
                    out += Field(n, 0, b.copyOfRange(i, i + size.toInt())); i += size.toInt()
                }
                5 -> { require(i + 4 <= b.size); i += 4 }
                else -> throw IllegalArgumentException()
            }
        }
        return out
    }
}
