package com.google.android.accessibility.ext.acc

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.google.android.accessibility.ext.utils.KeyguardUnLock.sendLog
import com.google.android.accessibility.ext.utils.NotificationUtilXpq.copyToClipboard
import com.google.android.accessibility.ext.utils.gestureUtils.HumanTouchEngine
import com.google.android.accessibility.ext.utils.verificationcode.LoginConfig
import com.google.android.accessibility.inputmethod.KeepAliveInputMethod
import com.google.android.accessibility.selecttospeak.accessibilityService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * 传统无障碍服务通道：直接包装全局 [accessibilityService] 实例（现有行为，零改动）。
 */
object A11yDriver : AccDriver {

    override val mode get() = EngineMode.ACCESSIBILITY_SERVICE
    override val isConnected get() = accessibilityService != null

    private fun svc(): AccessibilityService? = accessibilityService

    override fun connect(onLog: (String) -> Unit): Boolean {
        val ok = isConnected
        onLog(if (ok) "无障碍通道已就绪（服务已开启）" else "无障碍通道未就绪（请在系统设置开启无障碍服务）")
        return ok
    }

    override fun disconnect() {
        // 无障碍服务由系统常驻，不主动断开
    }

    override fun rootInActiveWindow(): AccessibilityNodeInfo? = svc()?.rootInActiveWindow
    override fun windows(): List<AccessibilityWindowInfo>? = svc()?.windows
    override fun findFocus(focusType: Int): AccessibilityNodeInfo? = svc()?.findFocus(focusType)

    override fun performGlobalAction(action: Int): Boolean =
        svc()?.performGlobalAction(action) ?: false

    override fun dispatchGesture(
        gesture: GestureDescription,
        callback: AccessibilityService.GestureResultCallback?,
        handler: Handler?
    ): Boolean = svc()?.dispatchGesture(gesture, callback, handler) ?: false

    override fun getServiceInfo(): AccessibilityServiceInfo? = svc()?.serviceInfo

    override fun setServiceInfo(info: AccessibilityServiceInfo?) {
        svc()?.serviceInfo = info
    }

    override fun disableSelf() {
        svc()?.disableSelf()
    }

    override fun inputText(node: AccessibilityNodeInfo?, text: String, clearFirst: Boolean): Boolean {
        if (node == null) return false
        if (clearFirst) clearNode(node)
        if (KeepAliveInputMethod.imeIsActive != null){
            imeInput(node,text)
            return true
        }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        //node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    override fun inputTextPaste(
        node: AccessibilityNodeInfo?,
        byClipboard: Boolean,
        text: String,
        clearFirst: Boolean
    ): Boolean {
        if (node == null) return false
        // 本通道粘贴语义固定"先清空再粘贴"，clearFirst 参数为 no-op（恒清空）
        if (KeepAliveInputMethod.imeIsActive != null){
            imeInput(node,text)
            return true
        }
        val bundle = Bundle()
        // 已粘贴过或输入框已有内容时先清空
        bundle.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, bundle)
        // 复制到系统剪贴板（byClipboard=false 时原逻辑也统一复制，保持一致）
        copyToClipboard(text = text)
        return when (LoginConfig.getScheme()) {
            1 -> {
                // 方案1：焦点 + 粘贴系统剪贴板
                //node.performAction(AccessibilityNodeInfo.FOCUS_INPUT)
                node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }
            else -> {
                // 方案2 及默认：bundle 携带文本 SET_TEXT
                bundle.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, bundle)
            }
        }
    }

    override fun inputTextNew(node: AccessibilityNodeInfo?, text: String, clearFirst: Boolean): Boolean {
        if (node == null) return false
        SystemClock.sleep(250 + Random.nextLong(200)) // 250~450ms 随机
        if (clearFirst) clearNode(node)
        if (KeepAliveInputMethod.imeIsActive != null){
            imeInput(node,text)
            return true
        }else{
            sendLog("通过无障碍粘贴文字，很容易被检测到，推荐开启 输入法保活 这个设置")
        }
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
    }

    /** 节点级清空：SET_TEXT 置空串（无障碍通道自身就是节点操作链路，无额外暴露）。 */
    private fun clearNode(node: AccessibilityNodeInfo): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    override fun setOnAccessibilityEventListener(listener: ((AccessibilityEvent) -> Unit)?) {
        // 无障碍通道由系统直接回调 SelectToSpeakServiceAbstract.onAccessibilityEvent，无需桥接
    }

    private val screenshotLock = Any()

    /**
     * 无障碍通道截图：调用系统公开的 `AccessibilityService.takeScreenshot`，
     * 并由 system_server 侧捕获后回传 HardwareBuffer，这里转成 ARGB_8888 软件 Bitmap。
     *
     * 需要宿主无障碍服务配置声明 `android:canTakeScreenshot="true"`，否则系统返回错误码 2。
     * 同步等待回调（最多 5 秒），串行执行，勿在主线程调用。
     */
    override fun takeScreenshot(): ScreenshotResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return ScreenshotResult.failure(
                ScreenshotResult.ERROR_UNSUPPORTED, "截图仅支持 Android 11 及以上系统"
            )
        }
        val service = svc() ?: return ScreenshotResult.failure(
            ScreenshotResult.ERROR_NOT_CONNECTED, "无障碍服务未连接"
        )
        synchronized(screenshotLock) {
            val latch = CountDownLatch(1)
            var bitmap: Bitmap? = null
            var errorCode = ScreenshotResult.ERROR_INTERNAL
            var error: String? = "截图超时"
            try {
                service.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    java.util.concurrent.Executor { it.run() },
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                            val buffer = screenshot.hardwareBuffer
                            try {
                                val wrapped = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                                val copy = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                                wrapped?.recycle()
                                if (copy != null) {
                                    copy.setHasAlpha(false)
                                    bitmap = copy
                                    errorCode = 0
                                    error = null
                                } else {
                                    errorCode = ScreenshotResult.ERROR_INTERNAL
                                    error = "硬件位图转换失败"
                                }
                            } catch (t: Throwable) {
                                errorCode = ScreenshotResult.ERROR_INTERNAL
                                error = "截图转换异常：${t.javaClass.simpleName}: ${t.message}"
                            } finally {
                                runCatching { buffer.close() }
                            }
                            latch.countDown()
                        }

                        override fun onFailure(code: Int) {
                            errorCode = code
                            error = accessibilityScreenshotErrorMessage(code)
                            latch.countDown()
                        }
                    }
                )
            } catch (t: Throwable) {
                Log.w("A11yDriver", "takeScreenshot 调用失败", t)
                return ScreenshotResult.failure(
                    ScreenshotResult.ERROR_INTERNAL,
                    "截图调用异常：${t.javaClass.simpleName}: ${t.message}"
                )
            }
            if (!latch.await(5, TimeUnit.SECONDS)) {
                return ScreenshotResult.failure(ScreenshotResult.ERROR_TIMEOUT, "截图超时（5 秒）")
            }
            val bmp = bitmap
            return if (bmp != null) ScreenshotResult.success(bmp)
            else ScreenshotResult.failure(errorCode, error ?: "截图失败")
        }
    }

    fun imeInput(node: AccessibilityNodeInfo?, str: String){
        if (node == null) return
        accessibilityService?.gestureClick(node)
        KeepAliveInputMethod.commitText(str)
        sendLog("通过输入法输入文本: $str")
        Log.e("输入法输入", "imeInput: ")
    }
}
