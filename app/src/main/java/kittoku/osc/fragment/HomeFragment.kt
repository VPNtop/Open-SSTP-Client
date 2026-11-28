package kittoku.osc.fragment

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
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


class HomeFragment : PreferenceFragmentCompat() {
    private var searchDone = false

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
        autoFillBestServer()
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

    private fun sourceLabel(source: String): String = when (source) {
        MalibServerFinder.SRC_SITE -> "از سایت (لیست تازه)"
        MalibServerFinder.SRC_CACHE -> "از حافظه‌ی گوشی"
        MalibServerFinder.SRC_SEED -> "از لیست اولیه‌ی اپ"
        else -> ""
    }

    private fun autoFillBestServer() {
        searchDone = false
        Toast.makeText(requireContext(), "در حال یافتن بهترین سرور…", Toast.LENGTH_SHORT).show()

        MalibServerFinder.findBestAsync(requireContext()) { server ->
            if (!isAdded) return@findBestAsync
            searchDone = true

            if (server == null) {
                Toast.makeText(requireContext(), "سرور جدید پیدا نشد؛ از تنظیمات قبلی استفاده می‌شود", Toast.LENGTH_LONG).show()
            } else {
                setText(OscPrefKey.HOME_HOSTNAME, server.host)
                setText(OscPrefKey.HOME_USERNAME, MalibServerFinder.USER)
                setText(OscPrefKey.HOME_PASSWORD, MalibServerFinder.PASS)
                setPort(server.port)
                Toast.makeText(
                    requireContext(),
                    "آماده: ${server.host} (${server.pingMs} ms)\n${sourceLabel(server.source)}",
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
                        Toast.makeText(requireContext(), "چند ثانیه صبر کنید؛ سرور هنوز پیدا نشده", Toast.LENGTH_SHORT).show()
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
