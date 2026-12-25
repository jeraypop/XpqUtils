package com.google.android.accessibility.ext.acc

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.os.Handler
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * 无障碍能力原子抽象。
 *
 * 只有「取根/窗口/焦点、全局动作、手势注入」这三个通道相关能力需要抽象；
 * 节点查询/点击（AccessibilityNodeInfo 本身的 findNodesById / performAction）跨通道通用，不在此列。
 *
 * 切换见 [XpqAcc]。宿主业务代码零改动，只通过 [XpqAcc] 一次性配置模式。
 */
interface AccDriver {
    val mode: EngineMode
    val isConnected: Boolean

    fun connect(onLog: (String) -> Unit = {}): Boolean
    fun disconnect()

    fun rootInActiveWindow(): AccessibilityNodeInfo?
    fun windows(): List<AccessibilityWindowInfo>?
    fun findFocus(focusType: Int): AccessibilityNodeInfo?

    fun performGlobalAction(action: Int): Boolean
    fun dispatchGesture(
        gesture: GestureDescription,
        callback: AccessibilityService.GestureResultCallback?,
        handler: Handler?
    ): Boolean

    // ---- final 能力的通道无关门面（AccessibilityService 的这几个方法为 final，代理实例覆盖不了）----

    /**
     * 读取当前通道的 [AccessibilityServiceInfo]。
     * 无障碍通道 = 真实服务的 serviceInfo；UiAutomation 通道没有这个概念，返回 null。
     */
    fun getServiceInfo(): AccessibilityServiceInfo?

    /**
     * 写入 [AccessibilityServiceInfo]（宿主用它做事件订阅/过滤的动态调整）。
     * 无障碍通道 = 真实服务 setServiceInfo；
     * UiAutomation 通道 = 无效（事件订阅由 system_server 侧注册决定），实现为空，桥接层仍会收到全量事件。
     */
    fun setServiceInfo(info: AccessibilityServiceInfo?)

    /** 关闭自身。无障碍通道 = 真实服务 disableSelf；UiAutomation 通道 = 断开连接。 */
    fun disableSelf()

    /**
     * 文本输入原子能力：把 [text] 写入 [node] 命中的输入框。
     * 无障碍通道 = FOCUS + ACTION_SET_TEXT；UiAutomation 通道 = 点击聚焦后走 shell 输入/粘贴。
     * 与 [dispatchGesture] 一样由 [XpqAcc] 门面按当前通道分流。
     *
     * @param clearFirst true = 输入前先清空原内容（两通道语义对齐）：
     *                   无障碍通道走节点级 SET_TEXT ""；UiAutomation 通道走 shell 全选+DEL。
     */
    fun inputText(node: AccessibilityNodeInfo?, text: String, clearFirst: Boolean = true): Boolean

    /**
     * 粘贴式输入：无障碍通道 = 清空后 FOCUS + PASTE（或按 scheme 走 SET_TEXT，本来就先清空）；
     * UiAutomation 通道 = 点击聚焦后走剪贴板粘贴（[clearFirst]=true 时粘贴前先 shell 清空）。
     */
    fun inputTextPaste(
        node: AccessibilityNodeInfo?,
        byClipboard: Boolean,
        text: String,
        clearFirst: Boolean = true
    ): Boolean

    /**
     * 延迟输入：无障碍通道 = sleep 后 SET_TEXT；UiAutomation 通道 = 点击聚焦后走 shell 注入。
     * [clearFirst] 语义同 [inputText]。
     */
    fun inputTextNew(node: AccessibilityNodeInfo?, text: String, clearFirst: Boolean = true): Boolean

    /**
     * 事件桥接：UiAutomation 通道把无障碍事件转发到宿主回调；
     * 无障碍通道由系统直接回调 SelectToSpeakServiceAbstract，此方法留空。
     */
    fun setOnAccessibilityEventListener(listener: ((AccessibilityEvent) -> Unit)?)

    /**
     * 截取当前屏幕（默认显示屏），返回统一结果。
     *
     * - 无障碍通道：`AccessibilityService.takeScreenshot`（需服务配置声明 `canTakeScreenshot="true"`）；
     * - UiAutomation 通道：经系统侧 `IAccessibilityServiceConnection.takeScreenshot` 由 system_server 捕获。
     *
     * 无障碍通道受系统截图间隔限制（约 333ms，过快调用返回错误码 3）；
     * UiAutomation 通道经 shell 侧窗口捕获，不受该间隔限制。
     * 同步阻塞（内部等待回调，最多 5 秒），请勿在主线程调用。
     */
    fun takeScreenshot(): ScreenshotResult
}

/**
 * 截图结果：成功时 [bitmap] 非空；失败时 [errorCode]/[error] 说明原因。
 *
 * 错误码：1~6 与 `AccessibilityService.ERROR_TAKE_SCREENSHOT_*` 对齐（由系统返回）；
 * 负数为本库本地错误（见 companion）。
 */
class ScreenshotResult(
    val bitmap: Bitmap?,
    val errorCode: Int,
    val error: String?
) {
    val isSuccess: Boolean get() = bitmap != null

    companion object {
        const val ERROR_NOT_CONNECTED = -1
        const val ERROR_UNSUPPORTED = -2
        const val ERROR_TIMEOUT = -3
        const val ERROR_INTERNAL = -4

        /** 系统返回：两次截图间隔过短（约需间隔 [MIN_INTERVAL_MS]）。 */
        const val ERROR_INTERVAL_TIME_SHORT = 3

        /** 系统限制的连续截图最小间隔（AccessibilityService 截图请求间隔，毫秒）。 */
        const val MIN_INTERVAL_MS = 333L

        fun success(bitmap: Bitmap): ScreenshotResult = ScreenshotResult(bitmap, 0, null)

        fun failure(errorCode: Int, error: String): ScreenshotResult =
            ScreenshotResult(null, errorCode, error)
    }
}

internal fun accessibilityScreenshotErrorMessage(code: Int): String = when (code) {
    1 -> "截图失败：内部错误"
    2 -> "截图失败：无无障碍截图权限（服务配置需声明 canTakeScreenshot=\"true\"）"
    3 -> "截图失败：间隔过短（系统限制约 333ms）"
    4 -> "截图失败：无效的显示 ID"
    5 -> "截图失败：无效的窗口 ID"
    6 -> "截图失败：窗口包含安全内容（FLAG_SECURE）"
    else -> "截图失败：未知错误($code)"
}

enum class EngineMode { ACCESSIBILITY_SERVICE, UIAUTOMATION }

/**
 * UiAutomation 模式下输入文本的底层策略（仅 UiAutomation 通道有意义；无障碍通道固定用 ACTION_SET_TEXT）。
 * 两种方案均先点击输入框获取 IME 焦点，再注入文本，用于测试后选定最终方案。
 */
enum class InputTextStrategy {
    /** 剪贴板 + shell `input keyevent 279`(KEYCODE_PASTE)：支持中文/任意字符。 */
    CLIPBOARD_PASTE,

    /** shell `input text`：最简单，但仅支持 ASCII（中文会失败，空格需转义 %s）。 */
    SHELL_INPUT_TEXT,
}
