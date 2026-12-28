package com.xxtcracked.mobile.plugin.exam

import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

class ExamQuickLaunchActivity : ComponentActivity() {

    companion object {
        private const val CHAOXING_PKG = "com.chaoxing.mobile"
    }

    private var launchedConsent = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var a11yWaitAttempts = 0

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            val serviceIntent = Intent(this, ExamScreenCaptureService::class.java).apply {
                action = ExamScreenCaptureService.ACTION_START
                putExtra(ExamScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ExamScreenCaptureService.EXTRA_RESULT_DATA, data)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            ExamLiveUpdateService.start(applicationContext)
            launchChaoxing()
        } else {
            Toast.makeText(this, "已取消屏幕截图授权", Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleQuickLaunch()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!launchedConsent) {
            handleQuickLaunch()
        }
    }

    private fun handleQuickLaunch() {
        val hasNotifications = ExamLiveUpdateBrandHelper.areBasicNotificationsEnabled(this)
        val hasA11y = ExamAccessibilityService.isConnected()

        if (hasNotifications && !hasA11y && ExamAccessibilityService.isEnabledInSystemSettings(this) && a11yWaitAttempts < 12) {
            a11yWaitAttempts++
            mainHandler.postDelayed({
                if (!isFinishing && !isDestroyed) {
                    handleQuickLaunch()
                }
            }, 100L)
            return
        }

        if (!hasNotifications || !hasA11y) {
            startActivity(Intent(this, ExamSetupActivity::class.java))
            finish()
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || ExamScreenCaptureHolder.isReady()) {
            ExamLiveUpdateService.start(applicationContext)
            launchChaoxing()
            finish()
            return
        }

        if (launchedConsent) return
        launchedConsent = true

        val mpm = getSystemService(MediaProjectionManager::class.java)
        if (mpm == null) {
            Toast.makeText(this, "当前系统不支持屏幕采集", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }

        runCatching {
            projectionLauncher.launch(captureIntent)
        }.onFailure { err ->
            Toast.makeText(this, "无法发起截图授权：${err.message}", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun launchChaoxing() {
        val launchIntent = packageManager.getLaunchIntentForPackage(CHAOXING_PKG)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (launchIntent != null) {
            startActivity(launchIntent)
        } else {
            Toast.makeText(
                this,
                "实时窗已启动，未检测到学习通（$CHAOXING_PKG）",
                Toast.LENGTH_LONG,
            ).show()
        }
    }
}
