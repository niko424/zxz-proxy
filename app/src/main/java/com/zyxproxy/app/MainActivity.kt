package com.zyxproxy.app

import android.annotation.SuppressLint
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView

    private val vpnConsent = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == RESULT_OK) pending?.let { startVpnService(it) }
        pending = null
    }

    private var pending: VpnConfig? = null

    data class VpnConfig(
        val user: String, val pass: String,
        val host: String, val port: Int, val proto: String
    )

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)

        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.settings.allowFileAccess = true
        web.webChromeClient = WebChromeClient()
        web.webViewClient = WebViewClient()
        web.addJavascriptInterface(Bridge(), "Android")

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 10)
        }

        web.loadUrl(BuildConfig.DASHBOARD_URL)
    }

    inner class Bridge {
        @JavascriptInterface
        fun startVpn(user: String, pass: String, host: String, port: Int, proto: String) {
            runOnUiThread {
                val cfg = VpnConfig(user, pass, host, port, proto)
                val intent = VpnService.prepare(this@MainActivity)
                if (intent != null) {
                    pending = cfg
                    vpnConsent.launch(intent)
                } else {
                    startVpnService(cfg)
                }
            }
        }

        @JavascriptInterface
        fun stopVpn() {
            runOnUiThread {
                startService(Intent(this@MainActivity, ZyxVpnService::class.java)
                    .setAction(ZyxVpnService.ACTION_STOP))
            }
        }
    }

    private fun startVpnService(cfg: VpnConfig) {
        val i = Intent(this, ZyxVpnService::class.java).apply {
            action = ZyxVpnService.ACTION_START
            putExtra("user", cfg.user)
            putExtra("pass", cfg.pass)
            putExtra("host", cfg.host)
            putExtra("port", cfg.port)
            putExtra("proto", cfg.proto)
        }
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }
}
