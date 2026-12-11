package org.remotehub.android.phoneremote

import java.nio.charset.StandardCharsets
import kotlin.math.abs

/**
 * Pure-Kotlin ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level M, Versions 1..=10).
 * Mirrors `v1/crates/phone-remote/src/qr.rs` bit-for-bit with zero external libraries.
 */
object QrCodeEncoder {
    data class QrMatrix(
        val size: Int,
        val modules: BooleanArray,
    ) {
        fun isDark(row: Int, col: Int): Boolean = modules[row * size + col]
    }

    private data class VersionSpec(
        val version: Int,
        val totalCodewords: Int,
        val ecPerBlock: Int,
        val g1Blocks: Int,
        val g1Data: Int,
        val g2Blocks: Int,
        val g2Data: Int,
        val alignment: IntArray,
    )

    private val VERSIONS_M = arrayOf(
        VersionSpec(1, 26, 10, 1, 16, 0, 0, intArrayOf()),
        VersionSpec(2, 44, 16, 1, 28, 0, 0, intArrayOf(6, 18)),
        VersionSpec(3, 70, 26, 1, 44, 0, 0, intArrayOf(6, 22)),
        VersionSpec(4, 100, 18, 2, 32, 0, 0, intArrayOf(6, 26)),
        VersionSpec(5, 134, 24, 2, 43, 0, 0, intArrayOf(6, 30)),
        VersionSpec(6, 172, 16, 4, 27, 0, 0, intArrayOf(6, 34)),
        VersionSpec(7, 196, 18, 4, 31, 0, 0, intArrayOf(6, 22, 38)),
        VersionSpec(8, 242, 22, 2, 38, 2, 39, intArrayOf(6, 24, 42)),
        VersionSpec(9, 292, 22, 3, 36, 2, 37, intArrayOf(6, 26, 46)),
        VersionSpec(10, 346, 26, 4, 43, 1, 44, intArrayOf(6, 28, 50)),
    )

    private fun gfMul(aIn: Int, bIn: Int): Int {
        var a = aIn and 0xFF
        var b = bIn and 0xFF
        var res = 0
        repeat(8) {
            if ((b and 1) != 0) res = res xor a
            val hi = (a and 0x80) != 0
            a = (a shl 1) and 0xFF
            if (hi) a = a xor 0x1D
            b = b ushr 1
        }
        return res
    }

    private fun rsGeneratorPoly(degree: Int): IntArray {
        var poly = intArrayOf(1)
        var root = 1
        repeat(degree) {
            val next = IntArray(poly.size + 1)
            for (i in poly.indices) {
                next[i] = next[i] xor poly[i]
                next[i + 1] = next[i + 1] xor gfMul(poly[i], root)
            }
            poly = next
            root = gfMul(root, 2)
        }
        return poly
    }

    private fun rsRemainder(data: IntArray, ecLen: Int): IntArray {
        val poly = rsGeneratorPoly(ecLen)
        val rem = IntArray(ecLen)
        for (b in data) {
            val factor = b xor rem[0]
            for (i in 0 until ecLen - 1) rem[i] = rem[i + 1]
            rem[ecLen - 1] = 0
            for (i in 0 until ecLen) {
                rem[i] = rem[i] xor gfMul(poly[i + 1], factor)
            }
        }
        return rem
    }

    private fun pickVersion(byteLen: Int): VersionSpec? {
        for (spec in VERSIONS_M) {
            val totalData = spec.g1Blocks * spec.g1Data + spec.g2Blocks * spec.g2Data
            val countBits = if (spec.version <= 9) 8 else 16
            if (4 + countBits + byteLen * 8 <= totalData * 8) return spec
        }
        return null
    }

    private fun buildCodewords(payload: ByteArray, spec: VersionSpec): IntArray {
        val totalData = spec.g1Blocks * spec.g1Data + spec.g2Blocks * spec.g2Data
        val countBits = if (spec.version <= 9) 8 else 16
        val bits = ArrayList<Boolean>(totalData * 8)
        fun pushBits(valInt: Int, count: Int) {
            for (i in count - 1 downTo 0) bits.add(((valInt ushr i) and 1) != 0)
        }
        pushBits(0b0100, 4) // Byte mode
        pushBits(payload.size, countBits)
        for (b in payload) pushBits(b.toInt() and 0xFF, 8)
        val rem = (totalData * 8 - bits.size).coerceAtLeast(0).coerceAtMost(4)
        repeat(rem) { bits.add(false) }
        while (bits.size % 8 != 0) bits.add(false)

        val data = ArrayList<Int>(totalData)
        var idx = 0
        while (idx + 8 <= bits.size) {
            var byteVal = 0
            for (i in 0 until 8) {
                byteVal = (byteVal shl 1) or if (bits[idx + i]) 1 else 0
            }
            data.add(byteVal)
            idx += 8
        }
        val pad = intArrayOf(0xEC, 0x11)
        var pi = 0
        while (data.size < totalData) {
            data.add(pad[pi and 1])
            pi++
        }

        val dataBlocks = ArrayList<IntArray>()
        val ecBlocks = ArrayList<IntArray>()
        var offset = 0
        repeat(spec.g1Blocks) {
            val blk = IntArray(spec.g1Data) { i -> data[offset + i] }
            offset += spec.g1Data
            ecBlocks.add(rsRemainder(blk, spec.ecPerBlock))
            dataBlocks.add(blk)
        }
        repeat(spec.g2Blocks) {
            val blk = IntArray(spec.g2Data) { i -> data[offset + i] }
            offset += spec.g2Data
            ecBlocks.add(rsRemainder(blk, spec.ecPerBlock))
            dataBlocks.add(blk)
        }

        val maxData = maxOf(spec.g1Data, spec.g2Data)
        val out = IntArray(spec.totalCodewords)
        var outPos = 0
        for (i in 0 until maxData) {
            for (blk in dataBlocks) {
                if (i < blk.size) out[outPos++] = blk[i]
            }
        }
        for (i in 0 until spec.ecPerBlock) {
            for (ec in ecBlocks) {
                out[outPos++] = ec[i]
            }
        }
        return out
    }

    internal fun formatBitsM(mask: Int): Int {
        val data = mask and 0b111
        var rem = data shl 10
        for (i in 4 downTo 0) {
            if (((rem ushr (i + 10)) and 1) != 0) {
                rem = rem xor (0b101_0011_0111 shl i)
            }
        }
        return ((data shl 10) or rem) xor 0b101_0100_0001_0010
    }

    private fun versionBits(version: Int): Int {
        var rem = version shl 12
        for (i in 5 downTo 0) {
            if (((rem ushr (i + 12)) and 1) != 0) {
                rem = rem xor (0b1_1111_0010_0101 shl i)
            }
        }
        return (version shl 12) or rem
    }

    private fun maskCondition(mask: Int, r: Int, c: Int): Boolean = when (mask) {
        0 -> (r + c) % 2 == 0
        1 -> r % 2 == 0
        2 -> c % 3 == 0
        3 -> (r + c) % 3 == 0
        4 -> ((r / 2) + (c / 3)) % 2 == 0
        5 -> ((r * c) % 2) + ((r * c) % 3) == 0
        6 -> (((r * c) % 2) + ((r * c) % 3)) % 2 == 0
        else -> (((r + c) % 2) + ((r * c) % 3)) % 2 == 0
    }

    private fun penaltyScore(modules: BooleanArray, size: Int): Int {
        var score = 0
        for (r in 0 until size) {
            var run = 1
            for (c in 1 until size) {
                if (modules[r * size + c] == modules[r * size + c - 1]) {
                    run++
                } else {
                    if (run >= 5) score += 3 + (run - 5)
                    run = 1
                }
            }
            if (run >= 5) score += 3 + (run - 5)
        }
        for (c in 0 until size) {
            var run = 1
            for (r in 1 until size) {
                if (modules[r * size + c] == modules[(r - 1) * size + c]) {
                    run++
                } else {
                    if (run >= 5) score += 3 + (run - 5)
                    run = 1
                }
            }
            if (run >= 5) score += 3 + (run - 5)
        }
        for (r in 0 until size - 1) {
            for (c in 0 until size - 1) {
                val v = modules[r * size + c]
                if (v == modules[r * size + c + 1] &&
                    v == modules[(r + 1) * size + c] &&
                    v == modules[(r + 1) * size + c + 1]
                ) {
                    score += 3
                }
            }
        }
        var dark = 0
        for (b in modules) if (b) dark++
        val pct = (dark * 100) / modules.size
        score += (abs(pct - 50) / 5) * 10
        return score
    }

    fun encode(text: String): QrMatrix? {
        val payload = text.toByteArray(StandardCharsets.UTF_8)
        val spec = pickVersion(payload.size) ?: return null
        val size = spec.version * 4 + 17
        val base = BooleanArray(size * size)
        val isFunc = BooleanArray(size * size)

        fun setFn(r: Int, c: Int, dark: Boolean) {
            base[r * size + c] = dark
            isFunc[r * size + c] = true
        }

        fun placeFinder(top: Int, left: Int) {
            for (dr in -1..7) {
                for (dc in -1..7) {
                    val rr = top + dr
                    val cc = left + dc
                    if (rr !in 0 until size || cc !in 0 until size) continue
                    val dark = if (dr in 0..6 && dc in 0..6) {
                        maxOf(abs(dr - 3), abs(dc - 3)) != 2
                    } else {
                        false
                    }
                    setFn(rr, cc, dark)
                }
            }
        }

        fun placeAlignment(cr: Int, cc: Int) {
            for (dr in -2..2) {
                for (dc in -2..2) {
                    setFn(cr + dr, cc + dc, maxOf(abs(dr), abs(dc)) != 1)
                }
            }
        }

        fun drawFormat(modules: BooleanArray, funcFlags: BooleanArray?, mask: Int) {
            val bits = formatBitsM(mask)
            fun put(r: Int, c: Int, dark: Boolean) {
                modules[r * size + c] = dark
                if (funcFlags != null) funcFlags[r * size + c] = true
            }
            for (i in 0..5) put(8, i, ((bits ushr (14 - i)) and 1) != 0)
            put(8, 7, ((bits ushr 8) and 1) != 0)
            put(8, 8, ((bits ushr 7) and 1) != 0)
            put(7, 8, ((bits ushr 6) and 1) != 0)
            for (i in 0..5) put(5 - i, 8, ((bits ushr (5 - i)) and 1) != 0)
            for (i in 0..6) put(size - 1 - i, 8, ((bits ushr (14 - i)) and 1) != 0)
            for (i in 0..7) put(8, size - 8 + i, ((bits ushr (7 - i)) and 1) != 0)
            put(size - 8, 8, true)
        }

        for (i in 0 until size) {
            setFn(6, i, i % 2 == 0)
            setFn(i, 6, i % 2 == 0)
        }
        placeFinder(0, 0)
        placeFinder(0, size - 7)
        placeFinder(size - 7, 0)

        val lastAlign = (spec.alignment.size - 1).coerceAtLeast(0)
        for (i in spec.alignment.indices) {
            for (j in spec.alignment.indices) {
                val atFinder = (i == 0 && j == 0) || (i == 0 && j == lastAlign) || (i == lastAlign && j == 0)
                if (!atFinder) placeAlignment(spec.alignment[i], spec.alignment[j])
            }
        }

        drawFormat(base, isFunc, 0)
        if (spec.version >= 7) {
            val bits = versionBits(spec.version)
            for (i in 0 until 18) {
                val dark = ((bits ushr i) and 1) != 0
                val a = size - 11 + (i % 3)
                val b = i / 3
                setFn(a, b, dark)
                setFn(b, a, dark)
            }
        }

        val codewords = buildCodewords(payload, spec)
        var bitIdx = 0
        val totalBits = codewords.size * 8
        var right = size - 1
        var upward = true
        while (right >= 1) {
            if (right == 6) right -= 1
            for (vert in 0 until size) {
                val r = if (upward) size - 1 - vert else vert
                for (dx in 0..1) {
                    val c = right - dx
                    if (!isFunc[r * size + c]) {
                        val dark = if (bitIdx < totalBits) {
                            val cw = codewords[bitIdx ushr 3]
                            ((cw ushr (7 - (bitIdx and 7))) and 1) != 0
                        } else {
                            false
                        }
                        base[r * size + c] = dark
                        bitIdx++
                    }
                }
            }
            upward = !upward
            right -= 2
        }

        var bestScore = Int.MAX_VALUE
        var best = base
        for (mask in 0..7) {
            val cand = base.copyOf()
            for (r in 0 until size) {
                for (c in 0 until size) {
                    if (!isFunc[r * size + c] && maskCondition(mask, r, c)) {
                        cand[r * size + c] = !cand[r * size + c]
                    }
                }
            }
            drawFormat(cand, null, mask)
            val score = penaltyScore(cand, size)
            if (score < bestScore) {
                bestScore = score
                best = cand
            }
        }
        return QrMatrix(size, best)
    }
}
