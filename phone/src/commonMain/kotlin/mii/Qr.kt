package mii

/** A QR code: [size] modules on each side, without the white edge of 4 that has to be around it. */
class Qr(val size: Int, private val dark: BooleanArray) {
    operator fun get(x: Int, y: Int): Boolean = dark[y * size + x]

    /** The dark modules of each row as runs, each as x, y and how many, which is less to draw. */
    fun runs(): List<Triple<Int, Int, Int>> = buildList {
        val side = this@Qr.size // the list has a size too
        for (y in 0 until side) {
            var x = 0
            while (x < side) {
                val from = x
                while (x < side && get(x, y)) x++
                if (x > from) add(Triple(from, y, x - from)) else x++
            }
        }
    }
}

/** For error correction M, by version: all codewords for data, those for correction in each block, and the number of blocks. */
private val VERSIONS = listOf(Triple(16, 10, 1), Triple(28, 16, 1), Triple(44, 26, 1), Triple(64, 18, 2), Triple(86, 24, 2), Triple(108, 16, 4))

/** Writes [text] as a QR code that can still be read with 15% of it damaged. Up to 106 bytes, which is more than any link here. */
fun qrOf(text: String): Qr {
    val bytes = text.encodeToByteArray()
    val at = VERSIONS.indexOfFirst { bytes.size + 2 <= it.first }
    require(at >= 0) { "Too long for a QR code" }
    val (room, correction, blocks) = VERSIONS[at]
    val version = at + 1

    // The text, with how it is written and how long it is before it, and filled up after it.
    val bits = mutableListOf<Boolean>()
    fun put(value: Int, count: Int) { for (i in count - 1 downTo 0) bits += (value shr i) and 1 == 1 }
    put(4, 4)
    put(bytes.size, 8)
    for (b in bytes) put(b.toInt() and 0xff, 8)
    put(0, 4)
    val data = bits.chunked(8).map { it.fold(0) { sum, bit -> sum * 2 + if (bit) 1 else 0 } }.toMutableList()
    var fill = 0xEC
    while (data.size < room) { data += fill; fill = fill xor 0xFD } // 0xEC and 0x11 in turn

    // In all these versions the blocks are as long as each other, and are sent in turn.
    val parts = data.chunked(room / blocks)
    val checks = parts.map { remainder(it, correction) }
    val words = (0 until room / blocks).flatMap { i -> parts.map { it[i] } } + (0 until correction).flatMap { i -> checks.map { it[i] } }

    val size = 17 + 4 * version
    val dark = BooleanArray(size * size)
    val fixed = BooleanArray(size * size)
    fun set(x: Int, y: Int, on: Boolean) { dark[y * size + x] = on; fixed[y * size + x] = true }
    for (i in 0 until size) { set(6, i, i % 2 == 0); set(i, 6, i % 2 == 0) }
    for ((cx, cy) in listOf(3 to 3, size - 4 to 3, 3 to size - 4)) for (dy in -4..4) for (dx in -4..4) {
        val far = maxOf(if (dx < 0) -dx else dx, if (dy < 0) -dy else dy)
        if (cx + dx in 0 until size && cy + dy in 0 until size) set(cx + dx, cy + dy, far != 2 && far != 4)
    }
    if (version > 1) for (dy in -2..2) for (dx in -2..2) set(size - 7 + dx, size - 7 + dy, maxOf(if (dx < 0) -dx else dx, if (dy < 0) -dy else dy) != 1)
    fun format(mask: Int) {
        var rest = mask // correction M is written as 00, so only the mask is left
        repeat(10) { rest = (rest shl 1) xor ((rest shr 9) * 0x537) }
        val all = ((mask shl 10) or rest) xor 0x5412
        fun bit(i: Int) = (all shr i) and 1 == 1
        for (i in 0..5) set(8, i, bit(i))
        set(8, 7, bit(6)); set(8, 8, bit(7)); set(7, 8, bit(8))
        for (i in 9..14) set(14 - i, 8, bit(i))
        for (i in 0..7) set(size - 1 - i, 8, bit(i))
        for (i in 8..14) set(8, size - 15 + i, bit(i))
        set(8, size - 8, true)
    }
    format(0) // keeps its place free

    var i = 0
    var right = size - 1
    while (right >= 1) {
        if (right == 6) right = 5
        for (step in 0 until size) for (j in 0..1) {
            val x = right - j
            val y = if ((right + 1) and 2 == 0) size - 1 - step else step
            if (!fixed[y * size + x] && i < words.size * 8) { dark[y * size + x] = (words[i / 8] shr (7 - i % 8)) and 1 == 1; i++ }
        }
        right -= 2
    }

    // Of the eight patterns that may lie over it, the one that is the easiest to read.
    fun over(mask: Int) { for (y in 0 until size) for (x in 0 until size) if (!fixed[y * size + x] && covers(mask, x, y)) dark[y * size + x] = !dark[y * size + x] }
    val best = (0..7).minBy { mask -> over(mask); format(mask); penalty(size, dark).also { over(mask) } }
    over(best)
    format(best)
    return Qr(size, dark)
}

private fun covers(mask: Int, x: Int, y: Int) = when (mask) {
    0 -> (x + y) % 2 == 0
    1 -> y % 2 == 0
    2 -> x % 3 == 0
    3 -> (x + y) % 3 == 0
    4 -> (x / 3 + y / 2) % 2 == 0
    5 -> x * y % 2 + x * y % 3 == 0
    6 -> (x * y % 2 + x * y % 3) % 2 == 0
    else -> ((x + y) % 2 + x * y % 3) % 2 == 0
}

private fun penalty(size: Int, dark: BooleanArray): Int {
    var sum = 0
    for (turned in listOf(false, true)) for (a in 0 until size) {
        fun at(b: Int) = if (turned) dark[b * size + a] else dark[a * size + b]
        var run = 1
        for (b in 1..size) if (b < size && at(b) == at(b - 1)) run++ else { if (run >= 5) sum += run - 2; run = 1 }
        // Something that looks like a corner.
        for (b in 0..size - 11) for (pattern in listOf("10111010000", "00001011101")) if (pattern.indices.all { at(b + it) == (pattern[it] == '1') }) sum += 40
    }
    for (y in 0 until size - 1) for (x in 0 until size - 1) {
        val one = dark[y * size + x]
        if (dark[y * size + x + 1] == one && dark[(y + 1) * size + x] == one && dark[(y + 1) * size + x + 1] == one) sum += 3
    }
    val share = dark.count { it } * 100 / dark.size - 50
    return sum + (if (share < 0) -share else share) / 5 * 10
}

/** The codewords that correct mistakes in [data]: Reed-Solomon in the field that QR codes use. */
private fun remainder(data: List<Int>, count: Int): List<Int> {
    fun times(a: Int, b: Int): Int {
        var z = 0
        for (i in 7 downTo 0) { z = (z shl 1) xor ((z shr 7) * 0x11D); if ((b shr i) and 1 == 1) z = z xor a }
        return z
    }
    val divisor = IntArray(count).also { it[count - 1] = 1 }
    var root = 1
    repeat(count) {
        for (j in 0 until count) { divisor[j] = times(divisor[j], root); if (j + 1 < count) divisor[j] = divisor[j] xor divisor[j + 1] }
        root = times(root, 2)
    }
    val rest = IntArray(count)
    for (b in data) {
        val factor = b xor rest[0]
        for (j in 0 until count) rest[j] = (if (j + 1 < count) rest[j + 1] else 0) xor times(divisor[j], factor)
    }
    return rest.toList()
}
