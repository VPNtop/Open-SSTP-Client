package kittoku.osc

import android.os.Handler
import android.os.Looper
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors

data class AutoServer(val host: String, val port: Int, val pingMs: Int)

object MalibServerFinder {
    const val USER = "vpn"
    const val PASS = "vpn"

    private val SOURCES = listOf("https://www.vpngate.net/en/", "https://gate.sabaat.ir/en")

    private val SSTP_RE = Regex(
        """SSTP Hostname\s*:\s*(?:<[^>]*>|\s)*([A-Za-z0-9.\-]+)(?::(\d{2,5}))?""",
        RegexOption.IGNORE_CASE
    )

    private fun parse(html: String): List<Pair<String, Int>> =
        SSTP_RE.findAll(html)
            .map { it.groupValues[1] to (it.groupValues[2].toIntOrNull() ?: 443) }
            .distinct()
            .toList()

    private fun download(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 15000
        c.setRequestProperty("User-Agent", "Mozilla/5.0")
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    private fun tcpPing(host: String, port: Int): Int = try {
        val t = System.nanoTime()
        Socket().use { it.connect(InetSocketAddress(host, port), 3000) }
        ((System.nanoTime() - t) / 1_000_000).toInt()
    } catch (e: Exception) {
        -1
    }

    fun findBest(): AutoServer? {
        var candidates: List<Pair<String, Int>> = emptyList()
        for (src in SOURCES) {
            candidates = try { parse(download(src)) } catch (e: Exception) { emptyList() }
            if (candidates.isNotEmpty()) break
        }
        if (candidates.isEmpty()) return null

        val pool = Executors.newFixedThreadPool(12)
        try {
            val futures = candidates.take(40).map { c ->
                pool.submit(Callable { AutoServer(c.first, c.second, tcpPing(c.first, c.second)) })
            }
            return futures.map { it.get() }.filter { it.pingMs >= 0 }.minByOrNull { it.pingMs }
        } finally {
            pool.shutdown()
        }
    }

    fun findBestAsync(onResult: (AutoServer?) -> Unit) {
        Thread {
            val result = try { findBest() } catch (e: Exception) { null }
            Handler(Looper.getMainLooper()).post { onResult(result) }
        }.start()
    }
}
