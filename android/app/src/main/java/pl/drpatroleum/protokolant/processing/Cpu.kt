package pl.drpatroleum.protokolant.processing

import java.io.File

object Cpu {
    /**
     * Liczba wątków do obliczeń: tylko szybkie rdzenie (w telefonach rdzenie mają różne
     * taktowania; wolne rdzenie spowalniają całość, bo wszyscy czekają na najwolniejszego).
     */
    fun recommendedThreads(): Int {
        val freqs = (0 until Runtime.getRuntime().availableProcessors()).mapNotNull { i ->
            runCatching {
                File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
            }.getOrNull()
        }
        if (freqs.isEmpty()) return (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
        val max = freqs.max()
        val fast = freqs.count { it >= max * 0.75 }
        return fast.coerceIn(2, 6)
    }
}
