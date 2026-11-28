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

    // اول لیست آماده‌ی گیت‌هاب (بدون نیاز به فیلترشکن دوم)
    private val LIST_URLS = listOf(
        "https://raw.githubusercontent.com/VPNtop/Open-SSTP-Client/main/servers.txt",
        "https://cdn.jsdelivr.net/gh/VPNtop/Open-SSTP-Client@main/servers.txt"
    )

    // آخرین راه: خود سایت VPN Gate
    private val SITE_URLS = listOf("https://www.vpngate.net/en/", "https://gate.sabaat.ir/en")

    private val SSTP_RE = Regex(
        """SSTP Hostname\s*:\s*(?:<[^>]*>|\s)*([A-Za-z0-9.\-]+)(?::(\d{2,5}))?""",
        RegexOption.IGNORE_CASE
    )
    private val HOST_RE = Regex("[A-Za-z0-9.\\-]+")

    private fun parseList(text: String): List<Pair<String, Int>> =
        text.lines().map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { line ->
            val host = line.substringBefore(":")
            val port = line.substringAfter(":", "443").toIntOrNull() ?: 443
            if (host.matches(HOST_RE)) host to port else null
        }.distinct()

    private fun parseHtml(html: String): List<Pair<String, Int>> =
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

    private fun loadCandidates(): List<Pair<String, Int>> {
        for (u in LIST_URLS) {
            val l = try { parseList(download(u)) } catch (e: Exception) { emptyList() }
            if (l.isNotEmpty()) return l
        }
        for (u in SITE_URLS) {
            val l = try { parseHtml(download(u)) } catch (e: Exception) { emptyList() }
            if (l.isNotEmpty()) return l
        }
        return emptyList()
    }

    private fun tcpPing(host: String, port: Int): Int = try {
        val t = System.nanoTime()
        Socket().use { it.connect(InetSocketAddress(host, port), 3000) }
        ((System.nanoTime() - t) / 1_000_000).toInt()
    } catch (e: Exception) {
        -1
    }

    fun findBest(): AutoServer? {
        val candidates = loadCandidates()
        if (candidates.isEmpty()) return null

        val pool = Executors.newFixedThreadPool(16)
        try {
            val futures = candidates.take(60).map { c ->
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
