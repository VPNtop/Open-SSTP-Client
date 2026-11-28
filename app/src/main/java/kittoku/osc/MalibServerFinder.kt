package kittoku.osc

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors

data class AutoServer(
    val host: String,
    val port: Int,
    val pingMs: Int,
    val source: String = ""
)

object MalibServerFinder {
    const val USER = "vpn"
    const val PASS = "vpn"

    const val SRC_SITE = "SITE"
    const val SRC_CACHE = "CACHE"
    const val SRC_SEED = "SEED"

    private val SITE_URLS = listOf("https://www.vpngate.net/en/", "https://gate.sabaat.ir/en")

    private val SEED_TEXT = """
public-vpn-213.opengw.net:443
public-vpn-221.opengw.net:443
public-vpn-68.opengw.net:443
public-vpn-109.opengw.net:443
public-vpn-131.opengw.net:443
public-vpn-257.opengw.net:443
public-vpn-158.opengw.net:443
public-vpn-258.opengw.net:443
public-vpn-198.opengw.net:443
public-vpn-184.opengw.net:443
public-vpn-76.opengw.net:443
public-vpn-209.opengw.net:443
public-vpn-183.opengw.net:443
vpn501671840.opengw.net:1285
vpn994870951.opengw.net:1856
vpn187166463.opengw.net:1750
vpn961954281.opengw.net:1890
public-vpn-95.opengw.net:443
vpn357871887.opengw.net:1938
vpn259839631.opengw.net:1624
vpn462090888.opengw.net:1721
vpn431360022.opengw.net:995
vpn876748329.opengw.net:1740
vpn459629870.opengw.net:1289
vpn692069292.opengw.net:1354
public-vpn-43.opengw.net:443
vpn854514241.opengw.net:995
public-vpn-94.opengw.net:443
public-vpn-45.opengw.net:443
vpn771740154.opengw.net:1317
"""

    private val SSTP_RE = Regex(
        """SSTP Hostname\s*:\s*(?:<[^>]*>|\s)*([A-Za-z0-9.\-]+)(?::(\d{2,5}))?""",
        RegexOption.IGNORE_CASE
    )
    private val HOST_RE = Regex("[A-Za-z0-9.\\-]+")

    private fun parseLines(text: String): List<Pair<String, Int>> =
        text.lines().mapNotNull { raw ->
            val line = raw.trim()
            val host = line.substringBefore(":").trim()
            val port = line.substringAfter(":", "443").trim().toIntOrNull() ?: 443
            if (host.isNotEmpty() && host.matches(HOST_RE)) host to port else null
        }.distinct()

    private fun parseHtml(html: String): List<Pair<String, Int>> =
        SSTP_RE.findAll(html)
            .map { it.groupValues[1] to (it.groupValues[2].toIntOrNull() ?: 443) }
            .distinct()
            .toList()

    private fun download(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 12000
        c.setRequestProperty("User-Agent", "Mozilla/5.0")
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    private fun fetchFresh(): List<Pair<String, Int>> {
        for (u in SITE_URLS) {
            val l = try { parseHtml(download(u)) } catch (e: Exception) { emptyList() }
            if (l.isNotEmpty()) return l
        }
        return emptyList()
    }

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("malib_servers", Context.MODE_PRIVATE)

    private fun saveCache(ctx: Context, list: List<Pair<String, Int>>) {
        val text = list.take(150).joinToString("\n") { "${it.first}:${it.second}" }
        prefs(ctx).edit().putString("list", text).apply()
    }

    private fun loadCache(ctx: Context): List<Pair<String, Int>> =
        parseLines(prefs(ctx).getString("list", "").orEmpty())

    private fun tcpPing(host: String, port: Int): Int = try {
        val t = System.nanoTime()
        Socket().use { it.connect(InetSocketAddress(host, port), 3000) }
        ((System.nanoTime() - t) / 1_000_000).toInt()
    } catch (e: Exception) {
        -1
    }

    private fun pickBest(list: List<Pair<String, Int>>, source: String): AutoServer? {
        if (list.isEmpty()) return null
        val pool = Executors.newFixedThreadPool(16)
        try {
            val futures = list.take(80).map { c ->
                pool.submit(Callable { AutoServer(c.first, c.second, tcpPing(c.first, c.second), source) })
            }
            return futures.map { it.get() }.filter { it.pingMs >= 0 }.minByOrNull { it.pingMs }
        } finally {
            pool.shutdown()
        }
    }

    private fun findBest(ctx: Context?): AutoServer? {
        val old = if (ctx != null) loadCache(ctx) else emptyList()
        val fresh = fetchFresh()

        if (fresh.isNotEmpty()) {
            if (ctx != null) saveCache(ctx, (fresh + old).distinct())
            pickBest(fresh, SRC_SITE)?.let { return it }
        }

        pickBest(old.take(50), SRC_CACHE)?.let { return it }
        return pickBest(parseLines(SEED_TEXT), SRC_SEED)
    }

    private fun runAsync(ctx: Context?, onResult: (AutoServer?) -> Unit) {
        Thread {
            val result = try { findBest(ctx) } catch (e: Exception) { null }
            Handler(Looper.getMainLooper()).post { onResult(result) }
        }.start()
    }

    fun findBestAsync(ctx: Context, onResult: (AutoServer?) -> Unit) =
        runAsync(ctx.applicationContext, onResult)

    fun findBestAsync(onResult: (AutoServer?) -> Unit) = runAsync(null, onResult)
}
