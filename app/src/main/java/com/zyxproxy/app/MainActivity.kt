package com.zyxproxy.app

import android.annotation.SuppressLint
import android.content.Intent
import android.net.VpnService
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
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

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            userAgentString = "$userAgentString ZyxProxyApp/1.0"
        }
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            override fun onReceivedError(
                view: WebView?, request: WebResourceRequest?, error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                Toast.makeText(
                    this@MainActivity,
                    "ERR ${error?.errorCode}: ${error?.description}",
                    Toast.LENGTH_LONG
                ).show()
            }
            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                handler?.proceed()
            }
        }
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
                val i = Intent(this@MainActivity, ZyxVpnService::class.java)
                    .setAction(ZyxVpnService.ACTION_STOP)
                startService(i)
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
