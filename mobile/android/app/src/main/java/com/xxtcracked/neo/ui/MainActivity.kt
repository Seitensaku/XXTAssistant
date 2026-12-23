package com.xxtcracked.neo.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.xxtcracked.neo.BuildConfig
import com.xxtcracked.neo.runtime.AndroidCameraPermissionHelper
import com.xxtcracked.neo.runtime.AndroidCameraQrManager
import com.xxtcracked.neo.runtime.AndroidScreenShareManager
import com.xxtcracked.neo.runtime.AppUpdateDownloadManager
import com.xxtcracked.neo.runtime.CliPluginManager
import com.xxtcracked.neo.runtime.ExamPluginLauncher
import com.xxtcracked.neo.runtime.PythonBackendManager
import com.xxtcracked.neo.service.StudyLiveUpdateService
import com.xxtcracked.neo.ui.screens.XxtCrackedScreen
import com.xxtcracked.neo.ui.theme.XxtCrackedExpressiveTheme
import com.xxtcracked.neo.webview.GpsBridge
import java.io.File
import kotlin.math.hypot

class MainActivity : ComponentActivity() {

    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingFileChooserParams: WebChromeClient.FileChooserParams? = null
    private var pendingCameraPhotoUri: Uri? = null
    private var awaitingCameraPermissionForUpload = false
    private var showWebUploadChoiceDialog by mutableStateOf(false)
    private var showLiveUpdatePromoPrompt by mutableStateOf(false)

    // Non-blocking double-tap detector for the ghosted top status pill on Sign / Settings tabs
    @Volatile
    private var ghostPillBounds: Rect? = null
    @Volatile
    private var onGhostPillDoubleTap: (() -> Unit)? = null
    private var lastGhostTapTimeMs: Long = 0L
    private var lastGhostTapX: Float = 0f
    private var lastGhostTapY: Float = 0f

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        refreshLiveUpdatePromoEligibility()
    }

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val granted = grants.values.any { it }
        GpsBridge.onLocationPermissionResult(granted)
    }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (awaitingCameraPermissionForUpload) {
            awaitingCameraPermissionForUpload = false
            if (granted) {
                launchCameraForPendingUpload()
            } else {
                cancelPendingFileChooser()
            }
            return@registerForActivityResult
        }
        AndroidCameraPermissionHelper.onPermissionResult(granted)
        AndroidCameraQrManager.onPermissionResult(granted)
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        pendingFileCallback?.onReceiveValue(uris)
        pendingFileCallback = null
        pendingFileChooserParams = null
    }

    private val takePictureLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture(),
    ) { success ->
        val uri = pendingCameraPhotoUri
        pendingCameraPhotoUri = null
        val result = if (success && uri != null) arrayOf(uri) else null
        pendingFileCallback?.onReceiveValue(result)
        pendingFileCallback = null
        pendingFileChooserParams = null
    }

    private val screenShareLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        AndroidScreenShareManager.onProjectionResult(this, result.resultCode, result.data)
    }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        StudyLiveUpdateService.markUserSessionActive(true)
        AppUpdateDownloadManager.cleanupIncompleteOnStartup(applicationContext)
        enableEdgeToEdge()

        PythonBackendManager.ensureStarted(this)
        PythonBackendManager.chaoxingController?.attachActivityContext(this)
        AndroidCameraPermissionHelper.setPermissionRequester {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
        AndroidCameraQrManager.setPermissionRequester {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
        AndroidScreenShareManager.setRequestConsentHandler {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            if (mpm == null) {
                AndroidScreenShareManager.onCaptureError("NotSupportedError", "当前设备不支持系统屏幕共享")
            } else {
                runCatching {
                    val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        mpm.createScreenCaptureIntent(
                            MediaProjectionConfig.createConfigForDefaultDisplay(),
                        )
                    } else {
                        mpm.createScreenCaptureIntent()
                    }
                    screenShareLauncher.launch(captureIntent)
                }.onFailure { err ->
                    AndroidScreenShareManager.onCaptureError("AbortError", "无法打开屏幕共享授权窗：${err.message}")
                }
            }
        }
        PythonBackendManager.chaoxingController?.setFileChooserHandler { callback, params ->
            pendingFileCallback?.onReceiveValue(null)
            pendingFileCallback = callback
            pendingFileChooserParams = params
            showWebUploadChoiceDialog = true
            true
        }

        requestNotificationPermissionIfNeeded()
        refreshLiveUpdatePromoEligibility()

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            XxtCrackedExpressiveTheme {
                XxtCrackedScreen(
                    windowSizeClass = windowSizeClass,
                    showLiveUpdatePromoPrompt = showLiveUpdatePromoPrompt,
                    onRequestLiveUpdatePermission = { openLiveUpdatePromotionSettings() },
                    onRequestLocationPermission = {
                        locationPermissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                            )
                        )
                    },
                    onMoveToBackground = {
                        PythonBackendManager.chaoxingController?.keepAliveInBackground()
                        moveTaskToBack(true)
                    },
                    onRegisterGhostPillHandler = { bounds, onDoubleTap ->
                        ghostPillBounds = bounds
                        onGhostPillDoubleTap = onDoubleTap
                    },
                )
                if (showWebUploadChoiceDialog) {
                    AlertDialog(
                        onDismissRequest = { cancelPendingFileChooser() },
                        title = { Text("选择上传方式") },
                        text = {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text("请选择使用相机拍照，或从手机相册/文件中上传照片。")
                                Button(
                                    onClick = {
                                        showWebUploadChoiceDialog = false
                                        launchCameraForPendingUpload()
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("拍照")
                                }
                                OutlinedButton(
                                    onClick = {
                                        showWebUploadChoiceDialog = false
                                        launchPhotoPickerForPendingUpload()
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("上传照片")
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { cancelPendingFileChooser() }) {
                                Text("取消")
                            }
                        },
                    )
                }
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val bounds = ghostPillBounds
        if (bounds != null && ev.actionMasked == MotionEvent.ACTION_DOWN) {
            val pt = Offset(ev.x, ev.y)
            if (bounds.contains(pt)) {
                val now = SystemClock.uptimeMillis()
                val dt = now - lastGhostTapTimeMs
                val dist = hypot(ev.x - lastGhostTapX, ev.y - lastGhostTapY)
                if (dt in 40L..360L && dist < 120f) {
                    // Quick double-tap inside the ghosted pill returns to the task page.
                    lastGhostTapTimeMs = 0L
                    onGhostPillDoubleTap?.invoke()
                    return true
                }
                // First tap: record timestamp and let the touch pass completely untouched to buttons below!
                lastGhostTapTimeMs = now
                lastGhostTapX = ev.x
                lastGhostTapY = ev.y
            } else {
                lastGhostTapTimeMs = 0L
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onStart() {
        super.onStart()
        StudyLiveUpdateService.markUserSessionActive(true)
        if (!PythonBackendManager.uiUrl.value.isNullOrBlank()) {
            StudyLiveUpdateService.postUpdate(applicationContext)
        }
    }

    override fun onResume() {
        super.onResume()
        AppUpdateDownloadManager.resumePendingInstallIfPermitted(this)
        refreshLiveUpdatePromoEligibility()
        PythonBackendManager.chaoxingController?.keepAliveInBackground()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            CliPluginManager.refreshAll(this)
            ExamPluginLauncher.refresh(this)
            // Android 10-17 requires window focus before reading ClipboardManager; delay briefly
            // so the IME/window focus transition settles when returning from the system browser.
            window?.decorView?.postDelayed(
                { PythonBackendManager.notifyWindowFocusGained() },
                160L,
            )
        }
    }

    override fun onStop() {
        super.onStop()
        AndroidCameraQrManager.dismissByUser()
        PythonBackendManager.chaoxingController?.keepAliveInBackground()
    }

    override fun onDestroy() {
        if (isFinishing) {
            PythonBackendManager.stopAgyDaemon()
        }
        cancelPendingFileChooser()
        AndroidCameraPermissionHelper.setPermissionRequester(null)
        AndroidCameraQrManager.setPermissionRequester(null)
        AndroidScreenShareManager.setRequestConsentHandler(null)
        PythonBackendManager.chaoxingController?.setFileChooserHandler(null)
        PythonBackendManager.chaoxingController?.detachActivityContext()
        super.onDestroy()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun refreshLiveUpdatePromoEligibility() {
        showLiveUpdatePromoPrompt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            runCatching {
                val nm = getSystemService(NotificationManager::class.java)
                nm != null && !nm.canPostPromotedNotifications()
            }.getOrDefault(false)
        } else {
            false
        }
    }

    private fun openLiveUpdatePromotionSettings() {
        com.xxtcracked.neo.runtime.LiveUpdateBrandHelper.openBrandLiveUpdateSettings(this)
    }

    private fun cancelPendingFileChooser() {
        showWebUploadChoiceDialog = false
        awaitingCameraPermissionForUpload = false
        pendingCameraPhotoUri = null
        pendingFileChooserParams = null
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = null
    }

    private fun launchCameraForPendingUpload() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            awaitingCameraPermissionForUpload = true
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            return
        }
        runCatching {
            val dir = File(cacheDir, "camera_uploads").apply { mkdirs() }
            val photoFile = File(dir, "exam_photo_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", photoFile)
            pendingCameraPhotoUri = uri
            takePictureLauncher.launch(uri)
        }.onFailure {
            cancelPendingFileChooser()
        }
    }

    private fun launchPhotoPickerForPendingUpload() {
        val params = pendingFileChooserParams
        val acceptTypes = params?.acceptTypes?.filter { it.isNotBlank() }.orEmpty()
        val requestsNonImageOnly = acceptTypes.isNotEmpty() &&
            acceptTypes.none { it.startsWith("image/", ignoreCase = true) || it == "*/*" }
        val pickerIntent = if (requestsNonImageOnly && params != null) {
            runCatching { params.createIntent() }.getOrNull()
        } else {
            null
        } ?: Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        runCatching {
            fileChooserLauncher.launch(pickerIntent)
        }.onFailure {
            cancelPendingFileChooser()
        }
    }
}
