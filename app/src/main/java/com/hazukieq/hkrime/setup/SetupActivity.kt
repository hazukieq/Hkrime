package com.hazukieq.hkrime.setup

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.fragment.app.Fragment
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.blankj.utilcode.util.NotificationUtils
import com.blankj.utilcode.util.ToastUtils
import com.hazukieq.hkrime.R
import com.hazukieq.hkrime.databinding.ActivitySetupBinding
import com.hazukieq.hkrime.settings.PrefMainActivity
import com.permissionx.guolindev.PermissionX
import timber.log.Timber

class SetupActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySetupBinding
    private lateinit var viewPager: ViewPager2
    private var previewMode: Boolean = false
    private val dots = ArrayList<View>(SetupFragment.TOTAL_PAGES)
    private var privacyDialog: com.hazukieq.hkrime.ime.dialog.ModernListDialog? = null
    private var privacyWebView: android.webkit.WebView? = null

    companion object {
        private var binaryCount = false
        private const val NOTIFY_ID = 87463
        private const val EXTRA_PREVIEW = "extra_preview"

        fun shouldSetup() = !binaryCount && SetupPage.hasUndonePage()

        fun startPreview(context: Context) {
            context.startActivity(
                Intent(context, SetupActivity::class.java).putExtra(EXTRA_PREVIEW, true),
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySetupBinding.inflate(layoutInflater)
        setContentView(binding.root)
        tuneSystemBars()

        previewMode = intent.getBooleanExtra(EXTRA_PREVIEW, false)
        viewPager = binding.viewpager
        viewPager.adapter = Adapter()
        viewPager.offscreenPageLimit = 1

        buildIndicatorDots()
        stylePrimaryButton(binding.primaryButton)

        binding.skipButton.setOnClickListener {
            val lastIndex = SetupFragment.TOTAL_PAGES - 1
            if (previewMode) {
                finish()
            } else if (viewPager.currentItem < lastIndex) {
                viewPager.setCurrentItem(lastIndex, true)
            } else {
                enterMainApp()
            }
        }

        binding.primaryButton.setOnClickListener {
            val lastIndex = SetupFragment.TOTAL_PAGES - 1
            if (viewPager.currentItem < lastIndex) {
                viewPager.setCurrentItem(viewPager.currentItem + 1, true)
            } else if (previewMode) {
                finish()
            } else {
                enterMainApp()
            }
        }

        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                updateIndicator(position)
                refreshBottomAction()
                syncCurrentFragment()
            }
        })

        updateIndicator(0)
        refreshBottomAction()
        binaryCount = true
    }

    override fun onResume() {
        NotificationUtils.cancel(NOTIFY_ID)
        super.onResume()
        syncCurrentFragment()
        refreshBottomAction()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            syncCurrentFragment()
            refreshBottomAction()
        }
    }

    override fun onPause() {
        if (!previewMode && SetupPage.hasUndonePage(this)) {
            NotificationUtils.notify(NOTIFY_ID) { param ->
                param.setSmallIcon(R.drawable.ic_trime_status)
                    .setContentTitle(getText(R.string.trime_app_name))
                    .setContentText(getText(R.string.setup__notify_hint))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setContentIntent(
                        PendingIntent.getActivity(
                            this,
                            0,
                            Intent(this, javaClass),
                            PendingIntent.FLAG_IMMUTABLE,
                        ),
                    )
                    .setAutoCancel(true)
            }
        }
        super.onPause()
    }

    override fun onDestroy() {
        releasePrivacyDialog()
        super.onDestroy()
    }

    fun showPrivacyPolicyDialog() {
        releasePrivacyDialog()
        val webView = android.webkit.WebView(this).apply {
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                dp(420),
            )
            setBackgroundColor(Color.TRANSPARENT)
            loadUrl("file:///android_asset/license/privacy_policy.html")
        }
        privacyWebView = webView
        val dialog = com.hazukieq.hkrime.ime.dialog.ModernListDialog.custom(
            this,
            getString(R.string.about__privacy_policy),
            webView,
        )
        dialog.setOnDismissListener { releasePrivacyDialog() }
        privacyDialog = dialog
        dialog.show()
    }

    private fun releasePrivacyDialog() {
        val d = privacyDialog
        privacyDialog = null
        d?.setOnDismissListener(null)
        d?.dismiss()
        val w = privacyWebView ?: return
        privacyWebView = null
        (w.parent as? android.view.ViewGroup)?.removeView(w)
        w.stopLoading()
        w.destroy()
    }

    fun requestStoragePermission() {
        val requestList = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q
        ) {
            requestList.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            requestList.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else if (Build.VERSION.SDK_INT > Build.VERSION_CODES.Q) {
            requestList.add(Manifest.permission.MANAGE_EXTERNAL_STORAGE)
        }
        if (requestList.isEmpty() || SetupPage.hasStoragePermission(this)) {
            LaunchActivity.setup(this, "isAll", true)
            syncCurrentFragment()
            refreshBottomAction()
            return
        }
        PermissionX.init(this)
            .permissions(requestList)
            .onExplainRequestReason { scope, deniedList ->
                scope.showRequestReasonDialog(
                    deniedList,
                    getString(R.string.external_storage_access_required),
                    getString(android.R.string.ok),
                    getString(android.R.string.cancel),
                )
            }
            .request { allGranted, _, deniedList ->
                if (allGranted) {
                    LaunchActivity.setup(this, "isAll", true)
                    ToastUtils.showShort(R.string.external_storage_permission_granted)
                } else {
                    Timber.w("存储权限被拒绝：%s", deniedList)
                    ToastUtils.showShort(R.string.external_storage_permission_not_available)
                }
                syncCurrentFragment()
                refreshBottomAction()
            }
    }

    fun refreshBottomAction() {
        val lastIndex = SetupFragment.TOTAL_PAGES - 1
        val onLast = viewPager.currentItem == lastIndex
        binding.skipButton.visibility = if (previewMode && onLast) View.INVISIBLE else View.VISIBLE
        binding.primaryButton.text = when {
            !onLast -> getString(R.string.setup__next)
            previewMode -> getString(R.string.setup__done)
            !SetupPage.hasUndonePage(this) -> getString(R.string.setup__start_using)
            else -> getString(R.string.setup__enter_settings)
        }
    }

    private fun enterMainApp() {
        if (SetupPage.hasStoragePermission(this)) {
            LaunchActivity.setup(this, "isAll", true)
        }
        startActivity(
            Intent(this, PrefMainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }

    private fun syncCurrentFragment() {
        val fragment = supportFragmentManager.findFragmentByTag("f${viewPager.currentItem}")
        if (fragment is SetupFragment && fragment.view != null) {
            fragment.sync()
        }
    }

    private fun buildIndicatorDots() {
        binding.pageIndicator.removeAllViews()
        dots.clear()
        repeat(SetupFragment.TOTAL_PAGES) {
            val dot = View(this)
            binding.pageIndicator.addView(
                dot,
                LinearLayout.LayoutParams(dp(7), dp(7)).apply {
                    marginStart = dp(4)
                    marginEnd = dp(4)
                },
            )
            dots.add(dot)
        }
    }

    private fun updateIndicator(selected: Int) {
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val inactiveColor = if (night) 0xFF3A3A3C.toInt() else 0xFFD1D1D6.toInt()
        val activeColor = 0xFF007AFF.toInt()
        dots.forEachIndexed { i, dot ->
            val active = i == selected
            val lp = dot.layoutParams as LinearLayout.LayoutParams
            lp.width = if (active) dp(22) else dp(7)
            lp.height = dp(7)
            dot.layoutParams = lp
            dot.background = GradientDrawable().apply {
                cornerRadius = dp(4).toFloat()
                setColor(if (active) activeColor else inactiveColor)
            }
        }
    }

    private fun stylePrimaryButton(button: TextView) {
        val shape = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(0xFF007AFF.toInt())
        }
        button.background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape, null)
    }

    private fun tuneSystemBars() {
        val bg = getColor(R.color.modern_bg)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            if (!night) {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility =
                    window.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            }
        }
    }

    private fun dp(v: Number): Int =
        (v.toFloat() * resources.displayMetrics.density + 0.5f).toInt()

    private inner class Adapter : FragmentStateAdapter(this) {
        override fun getItemCount(): Int = SetupFragment.TOTAL_PAGES

        override fun createFragment(position: Int): Fragment =
            SetupFragment.newInstance(position)
    }
}
