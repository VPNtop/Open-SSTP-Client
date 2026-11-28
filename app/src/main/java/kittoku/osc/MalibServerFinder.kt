package kittoku.osc

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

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
    const val SRC_SEED = "SEED" // دیگر استفاده نمی‌شود، فقط برای سازگاری

    private val SITE_URLS = listOf("https://www.vpngate.net/en/", "https://gate.sabaat.ir/en")

    private val SSTP_RE = Regex(
        """SSTP Hostname\s*:\s*(?:<[^>]*>|\s)*([A-Za-z0-9.\-]+)(?::(\d{2,5}))?""",
        RegexOption.IGNORE_CASE
    )
    private val HOST_RE = Regex("[A-Za-z0-9.\\-]+")

    private fun parseHtml(html: String): List<Pair<String, Int>> =
        SSTP_RE.findAll(html)
            .map { it.groupValues[1] to (it.groupValues[2].toIntOrNull() ?: 443) }
            .distinct()
            .toList()

    private fun parseLines(text: String): List<Pair<String, Int>> =
        text.lines().mapNotNull { raw ->
            val line = raw.trim()
            val host = line.substringBefore(":").trim()
            val port = line.substringAfter(":", "443").trim().toIntOrNull() ?: 443
            if (host.isNotEmpty() && host.matches(HOST_RE)) host to port else null
        }

    private fun download(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 12000
        c.setRequestProperty("User-Agent", "Mozilla/5.0")
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    // دو سرور اول لیست SSTP سایت، به ترتیب خود سایت
    private fun fetchTop(): List<Pair<String, Int>> {
        for (u in SITE_URLS) {
            val l = try { parseHtml(download(u)) } catch (e: Exception) { emptyList() }
            if (l.isNotEmpty()) return l.take(2)
        }
        return emptyList()
    }

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("malib_servers", Context.MODE_PRIVATE)

    private fun saveTop(ctx: Context, list: List<Pair<String, Int>>) {
        val text = list.joinToString("\n") { "${it.first}:${it.second}" }
        prefs(ctx).edit().putString("top", text).apply()
    }

    private fun loadTop(ctx: Context): List<Pair<String, Int>> =
        parseLines(prefs(ctx).getString("top", "").orEmpty()).take(2)

    private fun tcpPing(host: String, port: Int): Int = try {
        val t = System.nanoTime()
        Socket().use { it.connect(InetSocketAddress(host, port), 3000) }
        ((System.nanoTime() - t) / 1_000_000).toInt()
    } catch (e: Exception) {
        -1
    }

    // به ترتیب لیست، اولین سروری که جواب بدهد
    private fun firstReachable(list: List<Pair<String, Int>>, source: String): AutoServer? {
        for (c in list) {
            val p = tcpPing(c.first, c.second)
            if (p >= 0) return AutoServer(c.first, c.second, p, source)
        }
        return null
    }

    private fun find(ctx: Context): AutoServer? {
        val old = loadTop(ctx)
        val fresh = fetchTop()
        if (fresh.isNotEmpty()) {
            saveTop(ctx, fresh)
            firstReachable(fresh, SRC_SITE)?.let { return it }
        }
        return firstReachable(old, SRC_CACHE)
    }

    fun findBestAsync(ctx: Context, onResult: (AutoServer?) -> Unit) {
        val appCtx = ctx.applicationContext
        Thread {
            val result = try { find(appCtx) } catch (e: Exception) { null }
            Handler(Looper.getMainLooper()).post { onResult(result) }
        }.start()
    }
}
