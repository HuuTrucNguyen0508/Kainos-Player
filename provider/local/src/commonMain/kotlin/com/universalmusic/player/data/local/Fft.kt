package com.universalmusic.player.data.local

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** In-place radix-2 FFT of [size] points, a power of two. The tables are kept, so reuse one. */
internal class Fft(private val size: Int) {
    private val cosTable = DoubleArray(size / 2) { cos(-2 * PI * it / size) }
    private val sinTable = DoubleArray(size / 2) { sin(-2 * PI * it / size) }

    init {
        require(size >= 2 && size and (size - 1) == 0) { "An FFT needs a power of two, not $size" }
    }

    fun transform(re: DoubleArray, im: DoubleArray) {
        require(re.size == size && im.size == size)
        var j = 0
        for (i in 1 until size) {
            var bit = size shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                re[i] = re[j].also { re[j] = re[i] }
                im[i] = im[j].also { im[j] = im[i] }
            }
        }
        var length = 2
        while (length <= size) {
            val half = length / 2
            val step = size / length
            for (start in 0 until size step length) {
                for (k in 0 until half) {
                    val wr = cosTable[k * step]; val wi = sinTable[k * step]
                    val a = start + k; val b = a + half
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr; im[b] = im[a] - ti
                    re[a] += tr; im[a] += ti
                }
            }
            length = length shl 1
        }
    }
}
