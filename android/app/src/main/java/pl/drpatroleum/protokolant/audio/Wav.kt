package pl.drpatroleum.protokolant.audio

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Pliki WAV 16 kHz, mono, 16 bit: dokładnie to, czego potrzebuje whisper. */
object Wav {
    const val SAMPLE_RATE = 16_000
    const val HEADER = 44

    fun header(dataBytes: Long): ByteArray {
        val b = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray(Charsets.US_ASCII))
        b.putInt((36 + dataBytes).coerceAtMost(0xFFFFFFFFL).toInt())
        b.put("WAVE".toByteArray(Charsets.US_ASCII))
        b.put("fmt ".toByteArray(Charsets.US_ASCII))
        b.putInt(16)
        b.putShort(1) // PCM
        b.putShort(1) // mono
        b.putInt(SAMPLE_RATE)
        b.putInt(SAMPLE_RATE * 2)
        b.putShort(2)
        b.putShort(16)
        b.put("data".toByteArray(Charsets.US_ASCII))
        b.putInt(dataBytes.coerceAtMost(0xFFFFFFFFL).toInt())
        return b.array()
    }

    /** Poprawia nagłówek po przerwanym nagrywaniu (np. gdy system zamknął aplikację). */
    fun fixHeader(file: File) {
        if (!file.exists() || file.length() < HEADER) return
        RandomAccessFile(file, "rw").use { raf ->
            var data = raf.length() - HEADER
            if (data % 2 != 0L) {
                raf.setLength(raf.length() - 1)
                data -= 1
            }
            raf.seek(0)
            raf.write(header(data))
        }
    }

    fun sampleCount(file: File): Long = ((file.length() - HEADER).coerceAtLeast(0)) / 2

    fun durationMs(file: File): Long = sampleCount(file) * 1000 / SAMPLE_RATE

    /** Czyta próbki [from, to) jako liczby zmiennoprzecinkowe -1..1. */
    fun readFloats(file: File, from: Long, to: Long): FloatArray {
        val n = (to - from).coerceAtLeast(0).toInt()
        val out = FloatArray(n)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(HEADER + from * 2)
            val buf = ByteArray(64 * 1024)
            var i = 0
            while (i < n) {
                val want = minOf(buf.size, (n - i) * 2)
                val got = raf.read(buf, 0, want)
                if (got <= 0) break
                var j = 0
                while (j + 1 < got && i < n) {
                    val s = ((buf[j + 1].toInt() shl 8) or (buf[j].toInt() and 0xFF)).toShort()
                    out[i++] = s / 32768f
                    j += 2
                }
            }
        }
        return out
    }

    /**
     * Szuka najcichszego miejsca w okolicy [target] (± [windowSamples]), żeby nie ciąć
     * nagrania w środku słowa. Zwraca numer próbki.
     */
    fun quietestPoint(file: File, target: Long, windowSamples: Long, total: Long): Long {
        val from = (target - windowSamples).coerceAtLeast(0)
        val to = (target + windowSamples).coerceAtMost(total)
        if (to - from < SAMPLE_RATE) return target.coerceIn(0, total)
        val samples = readFloats(file, from, to)
        return from + quietestIndex(samples, SAMPLE_RATE / 4)
    }

    /** Początek najcichszego okna o długości [frame] próbek (środek tego okna). */
    fun quietestIndex(samples: FloatArray, frame: Int): Int {
        if (samples.size <= frame) return samples.size / 2
        var best = Double.MAX_VALUE
        var bestAt = samples.size / 2
        var i = 0
        val step = frame / 2
        while (i + frame <= samples.size) {
            var e = 0.0
            for (k in i until i + frame) e += samples[k] * samples[k]
            if (e < best) {
                best = e
                bestAt = i + frame / 2
            }
            i += step
        }
        return bestAt
    }
}
