package com.hazukieq.hkrime.setup

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.util.SpvalueStorage

/**
 * 品牌啟動頁：完成入場動畫後，已初始化則進主設定頁，首次啟動進歡迎引導頁。
 */
class LaunchActivity : AppCompatActivity() {

    private fun tuneSystemBars() {
        // 啟動頁：透明狀態欄/導航欄；淺色模式用深色圖標，避免白字看不清。
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val night = (resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            var flags = window.decorView.systemUiVisibility or
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            if (!night) flags = flags or android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            window.decorView.systemUiVisibility = flags
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_launch)
        tuneSystemBars()
        playIntro()

        // 品牌啟動頁：停留一小段（配合入場動畫），已完成引導直接進主頁，首次啟動進現代歡迎引導頁。
        Handler(Looper.getMainLooper()).postDelayed({
            if (shouldSetup(this)) {
                startActivity(
                    Intent(this, com.hazukieq.hkrime.settings.PrefMainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
                finish()
            } else {
                openSetup()
            }
        }, 520)
    }

    /** 啟動頁入場：圖標淡入+輕微放大，文字依次淡入（總時長 ~520ms，不打斷原有流程）。 */
    private fun playIntro() {
        val icon = findViewById<android.view.View>(R.id.launch_icon)
        val name = findViewById<android.view.View>(R.id.launch_name)
        val tagline = findViewById<android.view.View>(R.id.launch_tagline)
        val version = findViewById<android.view.View>(R.id.launch_version)
        findViewById<android.widget.TextView>(R.id.launch_version)?.text =
            "v" + com.hazukieq.hkrime.BuildConfig.VERSION_NAME

        icon.apply {
            alpha = 0f
            scaleX = 0.92f
            scaleY = 0.92f
            animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(
                android.view.animation.DecelerateInterpolator(),
            ).start()
        }
        listOf(name to 120L, tagline to 200L, version to 280L).forEach { (view, delay) ->
            view.alpha = 0f
            view.animate().alpha(1f).setStartDelay(delay).setDuration(320).start()
        }
    }

    private fun openSetup() {
        startActivity(Intent(this, SetupActivity::class.java))
        finish()
    }

    companion object {
        fun shouldSetup(context: Context): Boolean {
            val sputil = SpvalueStorage.getInstance(context)
            return sputil?.getBooleanValue("isAll", false) ?: false
        }

        fun setup(context: Context, string: String, boolean: Boolean) {
            val sputil = SpvalueStorage.getInstance(context)
            sputil?.setBooleanValue(string, boolean)
        }
    }
}
