// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDProtocol AdaptiveTiles, following the MIT-licensed
// decoder in andrewtheguy/remotex, © 2026 Andrew Chen.

package net.zzjin.luiginette.display

/** A most-significant-bit-first stream. A full rectangle has two, each with its own end marker. */
internal class AdaptiveBits(private val bytes: ByteArray, start: Int, private val end: Int = bytes.size) {
    private var next = start
    private var window = 0
    private var held = 0

    init {
        require(start in 0..end && end <= bytes.size) { "Invalid adaptive stream offset" }
    }

    /** Reads at most 24 bits, leaving at most seven for the next call. */
    fun get(count: Int): Int {
        while (held < count) {
            require(next < end) { "Short adaptive stream" }
            window = (window shl 8) or (bytes[next++].toInt() and 255)
            held += 8
        }
        held -= count
        return (window ushr held) and ((1 shl count) - 1)
    }

    fun bit(): Boolean = get(1) != 0

    fun tilesCovered(): Int {
        if (!bit()) return 1
        val short = get(4)
        if (short < 15) return short + 2
        val first = get(8)
        if (first < 128) return first + 17
        val second = get(8)
        val low = ((second and 127) shl 7) or (first and 127)
        return 17 + low + if (second < 128) 0 else get(8) shl 14
    }

    /** A unary prefix, low bits and, for non-zero values, a sign. */
    fun signedNumber(): Int {
        var ones = 0
        while (bit()) require(++ones < 39) { "Invalid adaptive coefficient" }
        val magnitude = when (ones) {
            0 -> if (bit()) 1 else return 0
            1 -> 2 + get(1)
            2 -> 4 + get(2)
            else -> 8 * (ones - 2) + get(3)
        }
        return if (bit()) -magnitude else magnitude
    }

    /** AC coefficients following the DC of a coarse tile, in natural order. */
    fun luminance(y: IntArray, precision: Int): Boolean {
        var k = 1
        while (k < 64) {
            val shift = omittedBits(k, precision)
            if (bit()) {
                var ones = 0
                while (bit()) {
                    ones++
                    // The viewer draws the coefficients so far but leaves the old record intact.
                    if (k >= 6 && ones == 19) return false
                    require(ones < 33) { "Invalid adaptive AC coefficient" }
                }
                val magnitude = when {
                    k < 6 && ones < 4 -> 2 + 4 * ones + get(2)
                    k < 6 -> 18 + 8 * (ones - 4) + get(3)
                    ones == 0 -> 2 + get(1)
                    ones == 1 -> 4 + get(2)
                    else -> 8 * (ones - 1) + get(3)
                }
                y[natural[k++]] = (if (bit()) -magnitude else magnitude) shl shift
                continue
            }
            when (get(2)) {
                0 -> k++
                2 -> y[natural[k++]] = 1 shl shift
                3 -> y[natural[k++]] = -1 shl shift
                else -> {
                    if (!bit()) break
                    val run = get(2)
                    k += run + 3
                    if (run == 3) {
                        do {
                            val more = get(3)
                            k += more
                            require(k < 64) { "Adaptive run outside tile" }
                        } while (more == 7)
                    }
                }
            }
        }
        return true
    }

    /** Refinement moves the signed byte further from zero. A zero needs its own sign. */
    fun refine(coefficient: Int, width: Int): Int {
        if (coefficient == 0) {
            if (width > 1) return signedNumber().toByte().toInt()
            return if (!bit()) 0 else if (bit()) -1 else 1
        }
        val more = get(width)
        return (if (coefficient < 0) coefficient - more else coefficient + more).toByte().toInt()
    }

    fun chroma(block: IntArray, dc: Int, count: Int) {
        block.fill(0)
        block[0] = refine(dc, 1)
        var k = 1
        while (k <= count) {
            val symbol = LuminanceAC.decode(this)
            val run = symbol ushr 4
            val size = symbol and 15
            if (size == 0) {
                if (run != 15) break
                k += 16
            } else {
                k += run
                val bits = get(size)
                val value = if (bits < (1 shl (size - 1))) bits + 1 - (1 shl size) else bits
                // The viewer maps a run beyond the last coefficient back onto that coefficient.
                block[natural[minOf(k, 63)]] = value
                k++
            }
        }
    }

    companion object {
        /** JPEG zigzag position to row-major index. */
        val natural = intArrayOf(
            0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5,
            12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6, 7, 14, 21, 28,
            35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51,
            58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63,
        )

        fun omittedBits(k: Int, precision: Int): Int = when {
            precision >= 15 -> if (k < precision) 1 else 3
            else -> if (k < precision) 3 else 4
        }
    }
}

/** Refinements use JPEG's standard luminance AC Huffman codes for both chroma channels. */
private object LuminanceAC {
    private val largest = IntArray(17) { -1 }
    private val offset = IntArray(17)
    private val symbols = intArrayOf(
        0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12, 0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07,
        0x22, 0x71, 0x14, 0x32, 0x81, 0x91, 0xa1, 0x08, 0x23, 0x42, 0xb1, 0xc1, 0x15, 0x52, 0xd1, 0xf0,
        0x24, 0x33, 0x62, 0x72, 0x82, 0x09, 0x0a, 0x16, 0x17, 0x18, 0x19, 0x1a, 0x25, 0x26, 0x27, 0x28,
        0x29, 0x2a, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49,
        0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5a, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69,
        0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7a, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89,
        0x8a, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a, 0xa2, 0xa3, 0xa4, 0xa5, 0xa6, 0xa7,
        0xa8, 0xa9, 0xaa, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3, 0xc4, 0xc5,
        0xc6, 0xc7, 0xc8, 0xc9, 0xca, 0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda, 0xe1, 0xe2,
        0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9, 0xea, 0xf1, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8,
        0xf9, 0xfa,
    )

    init {
        val counts = intArrayOf(0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 125)
        var code = 0
        var first = 0
        for (length in 1..16) {
            val count = counts[length - 1]
            if (count > 0) {
                offset[length] = first - code
                code += count
                largest[length] = code - 1
                first += count
            }
            code = code shl 1
        }
    }

    fun decode(bits: AdaptiveBits): Int {
        var code = 0
        for (length in 1..16) {
            code = (code shl 1) or bits.get(1)
            if (code <= largest[length]) {
                val index = code + offset[length]
                return if (index in symbols.indices) symbols[index] else 0
            }
        }
        // An unknown code consumes one extra bit and ends the block on Apple's viewer.
        bits.get(1)
        return 0
    }
}
