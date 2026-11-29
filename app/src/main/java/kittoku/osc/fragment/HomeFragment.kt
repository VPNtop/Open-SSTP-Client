package kittoku.osc.fragment

import android.app.Activity
import android.content.Intent
import android.net.TrafficStats
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import kittoku.osc.MalibServerFinder
import kittoku.osc.R
import kittoku.osc.preference.OscPrefKey
import kittoku.osc.preference.checkPreferences
import kittoku.osc.preference.custom.HomeConnectorPreference
import kittoku.osc.preference.toastInvalidSetting
import kittoku.osc.service.ACTION_VPN_CONNECT
import kittoku.osc.service.ACTION_VPN_DISCONNECT
import kittoku.osc.service.SstpVpnService
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale


class HomeFragment : PreferenceFragmentCompat() {
    private var searchDone = false

    private val uiHandler = Handler(Looper.getMainLooper())
    private var statsPref: Preference? = null
    private var lastRx = -1L
    private var lastTx = -1L
    private var tick = 0
    private var running = false
    @Volatile private var pinging = false
    @Volatile private var lastPing = -1

    private val statsRunnable = object : Runnable {
        override fun run() {
            if (!isAdded || !running) return
            updateStats()
            uiHandler.postDelayed(this, 1000)
        }
    }

    private val preparationLauncher = registerForActivityResult(StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            startVpnService(ACTION_VPN_CONNECT)
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.home, rootKey)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        attachConnectorListener()
        addStatsPreference()
        autoFillBestServer()
    }

    override fun onResume() {
        super.onResume()
        running = true
        uiHandler.removeCallbacks(statsRunnable)
        uiHandler.post(statsRunnable)
    }

    override fun onPause() {
        super.onPause()
        running = false
        uiHandler.removeCallbacks(statsRunnable)
    }

    private fun addStatsPreference() {
        try {
            val p = Preference(requireContext())
            p.key = "MALIB_STATS"
            p.title = "Speed & Ping"
            p.summary = "-"
            p.isSelectable = false
            p.isIconSpaceReserved = false
            p.order = Int.MAX_VALUE
            preferenceScreen.addPreference(p)
            statsPref = p
        } catch (e: Exception) {
            statsPref = null
        }
    }

    private fun isSwitchOn(): Boolean = try {
        preferenceManager.sharedPreferences?.getBoolean(OscPrefKey.HOME_CONNECTOR.name, false) ?: false
    } catch (e: Exception) {
        false
    }

    private fun formatSpeed(kbPerSec: Double): String =
        if (kbPerSec >= 1024) String.format(Locale.US, "%.1f MB/s", kbPerSec / 1024)
        else String.format(Locale.US, "%.0f KB/s", kbPerSec)

    private fun measurePing() {
        if (pinging) return
        pinging = true
        Thread {
            lastPing = try {
                val t = System.nanoTime()
                Socket().use { it.connect(InetSocketAddress("1.1.1.1", 443), 2000) }
                ((System.nanoTime() - t) / 1_000_000).toInt()
            } catch (e: Exception) {
                -1
            }
            pinging = false
        }.start()
    }

    private fun updateStats() {
        val pref = statsPref ?: return

        if (!isSwitchOn()) {
            pref.summary = "-"
            lastRx = -1L
            lastTx = -1L
            lastPing = -1
            tick = 0
            return
        }

        val uid = Process.myUid()
        val rx = TrafficStats.getUidRxBytes(uid)
        val tx = TrafficStats.getUidTxBytes(uid)

        var down = 0.0
        var up = 0.0
        if (lastRx >= 0 && lastTx >= 0 && rx >= 0 && tx >= 0) {
            down = (rx - lastRx).coerceAtLeast(0) / 1024.0
            up = (tx - lastTx).coerceAtLeast(0) / 1024.0
        }
        lastRx = rx
        lastTx = tx

        if (tick % 3 == 0) measurePing()
        tick++

        val pingText = if (lastPing >= 0) "$lastPing ms" else "-"
        pref.summary = "Down ${formatSpeed(down)}    Up ${formatSpeed(up)}    Ping: $pingText"
    }

    private fun setText(key: OscPrefKey, value: String) {
        val pref = findPreference<EditTextPreference>(key.name)
        if (pref != null) {
            pref.text = value
        } else {
            preferenceManager.sharedPreferences!!.edit().putString(key.name, value).apply()
        }
    }

    private fun setPort(port: Int) {
        val prefs = preferenceManager.sharedPreferences!!
        val key = OscPrefKey.SSL_PORT.name
        val editor = prefs.edit()
        if (prefs.all[key] is Int) editor.putInt(key, port) else editor.putString(key, port.toString())
        editor.apply()
    }

    // Use a fixed public DNS server instead of the one given by the VPN server
    private fun setCustomDns(address: String) {
        val prefs = preferenceManager.sharedPreferences!!
        prefs.edit()
            .putBoolean(OscPrefKey.DNS_DO_USE_CUSTOM_SERVER.name, true)
            .putString(OscPrefKey.DNS_CUSTOM_ADDRESS.name, address)
            .apply()
    }

    private fun sourceLabel(source: String): String = when (source) {
        MalibServerFinder.SRC_SITE -> "Source: website (fresh list)"
        MalibServerFinder.SRC_CACHE -> "Source: saved list"
        MalibServerFinder.SRC_SEED -> "Source: built-in list"
        else -> ""
    }

    private fun autoFillBestServer() {
        searchDone = false
        Toast.makeText(requireContext(), "Finding the best server...", Toast.LENGTH_SHORT).show()

        MalibServerFinder.findBestAsync(requireContext()) { server ->
            if (!isAdded) return@findBestAsync
            searchDone = true

            if (server == null) {
                Toast.makeText(
                    requireContext(),
                    "No server found. On first run, turn on another VPN once and reopen the app.",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                setText(OscPrefKey.HOME_HOSTNAME, server.host)
                setText(OscPrefKey.HOME_USERNAME, MalibServerFinder.USER)
                setText(OscPrefKey.HOME_PASSWORD, MalibServerFinder.PASS)
                setPort(server.port)
                setCustomDns("1.1.1.1")
                Toast.makeText(
                    requireContext(),
                    "Ready: ${server.host} (${server.pingMs} ms)\n${sourceLabel(server.source)}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun startVpnService(action: String) {
        val intent = Intent(requireContext(), SstpVpnService::class.java).setAction(action)

        if (action == ACTION_VPN_CONNECT && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            requireContext().startForegroundService(intent)
        } else {
            requireContext().startService(intent)
        }
    }

    private fun attachConnectorListener() {
        findPreference<HomeConnectorPreference>(OscPrefKey.HOME_CONNECTOR.name)!!.also {
            it.onPreferenceChangeListener = Preference.OnPreferenceChangeListener { _, newState ->
                if (newState == true) {
                    if (!searchDone) {
                        Toast.makeText(requireContext(), "Please wait, still looking for a server", Toast.LENGTH_SHORT).show()
                        return@OnPreferenceChangeListener false
                    }

                    checkPreferences(preferenceManager.sharedPreferences!!)?.also { message ->
                        toastInvalidSetting(message, requireContext())
                        return@OnPreferenceChangeListener false
                    }

                    VpnService.prepare(requireContext())?.also { intent ->
                        preparationLauncher.launch(intent)
                    } ?: startVpnService(ACTION_VPN_CONNECT)
                } else {
                    startVpnService(ACTION_VPN_DISCONNECT)
                }

                true
            }
        }
    }
}
