package com.hazukieq.hkrime.settings

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.hazukieq.hkrime.R

/**
 * 應用內離線 Wiki 預覽頁：直接加載打包於 `assets/wiki/index.html` 的完整用戶指南，
 * 無需聯網即可瀏覽；僅點擊外部 http(s) 連結時喚起系統瀏覽器。
 */
class WikiActivity : AppCompatActivity() {

    private var webView: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.pref_activity)

        window.statusBarColor = getColor(R.color.modern_bg)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            if (!night) {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility =
                    window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            }
        }

        findViewById<View>(R.id.header_deploy).visibility = View.GONE
        findViewById<View>(R.id.header_about).visibility = View.GONE
        findViewById<TextView>(R.id.header_title).setText(R.string.pref_wiki)
        findViewById<TextView>(R.id.header_subtitle).setText(R.string.trime_app_name)
        findViewById<ImageButton>(R.id.header_back).apply {
            visibility = View.VISIBLE
            setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        }

        val container = findViewById<FrameLayout>(R.id.preference)
        val wv = WebView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(Color.TRANSPARENT)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = false
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.setSupportZoom(true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return false
                    return handleExternalUri(uri)
                }

                @Deprecated("Deprecated in Java")
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    if (url.isNullOrBlank()) return false
                    return handleExternalUri(Uri.parse(url))
                }
            }
            loadUrl(WIKI_ASSET_URL)
        }
        webView = wv
        container.addView(wv)
    }

    private fun handleExternalUri(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase()
        if (scheme == "http" || scheme == "https") {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, uri))
            }
            return true
        }
        return false
    }

    override fun onDestroy() {
        val wv = webView
        webView = null
        if (wv != null) {
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.stopLoading()
            wv.destroy()
        }
        super.onDestroy()
    }

    companion object {
        private const val WIKI_ASSET_URL = "file:///android_asset/wiki/index.html"
    }
}
