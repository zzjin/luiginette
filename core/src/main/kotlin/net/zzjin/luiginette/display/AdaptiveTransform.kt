// Copyright © 2026 Turing Software, LLC
// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: Apache-2.0
//
// Kotlin adaptation of Marionette's ARDProtocol AdaptiveTiles, following the MIT-licensed
// decoder in andrewtheguy/remotex, © 2026 Andrew Chen.

package net.zzjin.luiginette.display

/** JPEG's accurate integer inverse DCT. One decoder reuses the workspace across all three channels. */
internal class AdaptiveTransform {
    private val workspace = IntArray(64)
    private val line = LongArray(8)

    /** Both inputs are in natural order. The column pass retains two extra bits of precision. */
    fun inverse(coefficients: IntArray, quantisation: IntArray, samples: IntArray) {
        for (column in 0 until 8) {
            var row = 1
            while (row < 8 && coefficients[row * 8 + column] == 0) row++
            if (row == 8) {
                val dc = (coefficients[column] * quantisation[column]) shl 2
                for (i in 0 until 8) workspace[i * 8 + column] = dc
            } else {
                for (i in 0 until 8) {
                    val index = i * 8 + column
                    line[i] = coefficients[index].toLong() * quantisation[index]
                }
                butterfly()
                for (i in 0 until 8) workspace[i * 8 + column] = descale(line[i], 13 - 2)
            }
        }
        for (start in 0 until 64 step 8) {
            var column = 1
            while (column < 8 && workspace[start + column] == 0) column++
            if (column == 8) {
                samples.fill(limit(descale(workspace[start].toLong(), 2 + 3)), start, start + 8)
            } else {
                for (i in 0 until 8) line[i] = workspace[start + i].toLong()
                butterfly()
                for (i in 0 until 8) samples[start + i] = limit(descale(line[i], 13 + 2 + 3))
            }
        }
    }

    private fun descale(value: Long, bits: Int) = ((value + (1L shl (bits - 1))) shr bits).toInt()

    // The reference decoder indexes its output range table with the low ten bits.
    private fun limit(value: Int): Int {
        val index = value and 1023
        return when {
            index < 128 -> index + 128
            index < 512 -> 255
            index < 896 -> 0
            else -> index - 896
        }
    }

    /** One row or column, with 13 fractional bits in the multipliers. */
    private fun butterfly() {
        val z1 = (line[2] + line[6]) * 4433
        val tmp2 = z1 - line[6] * 15137
        val tmp3 = z1 + line[2] * 6270
        val tmp0 = (line[0] + line[4]) shl 13
        val tmp1 = (line[0] - line[4]) shl 13
        val tmp10 = tmp0 + tmp3
        val tmp13 = tmp0 - tmp3
        val tmp11 = tmp1 + tmp2
        val tmp12 = tmp1 - tmp2
        val s1 = line[7] + line[1]
        val s2 = line[5] + line[3]
        val s3 = line[7] + line[3]
        val s4 = line[5] + line[1]
        val z5 = (s3 + s4) * 9633
        val m1 = s1 * -7373
        val m2 = s2 * -20995
        val m3 = s3 * -16069 + z5
        val m4 = s4 * -3196 + z5
        val t0 = line[7] * 2446 + m1 + m3
        val t1 = line[5] * 16819 + m2 + m4
        val t2 = line[3] * 25172 + m2 + m3
        val t3 = line[1] * 12299 + m1 + m4
        line[0] = tmp10 + t3
        line[1] = tmp11 + t2
        line[2] = tmp12 + t1
        line[3] = tmp13 + t0
        line[4] = tmp13 - t0
        line[5] = tmp12 - t1
        line[6] = tmp11 - t2
        line[7] = tmp10 - t3
    }
}
