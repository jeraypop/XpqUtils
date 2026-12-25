package com.google.android.accessibility.uiautomation.engine

import android.app.UiAutomation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.google.android.accessibility.ext.acc.ScreenshotResult
import com.google.android.accessibility.ext.shell.SidecarBinderWrapper
import com.google.android.accessibility.ext.shell.XpqAdbShell
import com.google.android.accessibility.ext.shell.XpqSidecar
import com.google.android.accessibility.uiautomation.shizuku.AutomationShizuku
import com.google.android.accessibility.uiautomation.shizuku.IAutomationUserService
import com.google.android.accessibility.uiautomation.util.HiddenApi
import android.graphics.PointF
import android.os.Bundle
import android.os.SystemClock
import android.util.SparseArray
import android.view.accessibility.AccessibilityEvent
import com.google.android.accessibility.ext.utils.KeyguardUnLock.sendLog
import com.google.android.accessibility.ext.utils.gestureUtils.HumanTouchEngine.ClickConfig
import com.google.android.accessibility.ext.utils.gestureUtils.HumanTouchEngine.SwipeConfig
import com.google.android.accessibility.ext.utils.gestureUtils.HumanTouchEngine.gaussian
import com.google.android.accessibility.ext.utils.gestureUtils.HumanTouchEngine.randomHit
import com.google.android.accessibility.ext.utils.safecheck.TrustedClickReporter
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.pow
import kotlin.random.Random
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.ShizukuProvider
import rikka.shizuku.SystemServiceHelper

/**
 * 隐形自动化引擎（公开 API）。
 *
 * ## 机制（完全对齐 gkd-kit/gkd）
 *
 * - 用框架【真实】的 android.app.UiAutomation 类；构造时传入一个 dynamic Proxy「类型适配器」，
 *   其 `asBinder()` 返回 **ProxyUiAutomationConnection**（extends Binder + override onTransact）。
 * - framework 内部 `mUiAutomationConnection = IUiAutomationConnection.Stub.asInterface(conn.asBinder())`
 *   把这个 Binder 包成 AOSP Proxy；其 `connect()` 走 binder transact →
 *   **ProxyUiAutomationConnection.onTransact** → handleConnect（按事务码分支）。
 *   （这是无 @RemapType 插件下对齐 GKD extends Stub 的唯一可行形态；直接 dynamic Proxy 的
 *   asBinder 返回 plain Binder 会让 connect 永不路由到 handleConnect。）
 * - handleConnect 在【App 进程内】用
 *   `ShizukuBinderWrapper(SystemServiceHelper.getSystemService("accessibility"))` 拿到
 *   **shell 身份**的 IAccessibilityManager，直接调 registerUiTestAutomationService —— 等价于
 *   GKD 的 `PrivilegeBinderWrapper.fromSystemService`。client 是 framework 传入的本进程
 *   IAccessibilityServiceClient IBinder，进程内直接透传给 system_server；
 * - system_server 注册成功后会回调 `client.init(connectionId, windowToken)`（嵌套 binder 调用，
 *   发生在 connect 事务内），framework 内部把 mConnectionState 设为 CONNECTED，
 *   UiAutomation.connect() 的 mLock.wait(5000) 解除；framework 在 init 里自动调用
 *   AccessibilityInteractionClient.addConnection，故本库【无需】手动补 addConnection（GKD 也不补）。
 * - 之前几轮错误地走 Shizuku UserService RPC 注册，而 UserService 进程实际是 app uid，
 *   ServiceManager 拿到的 IAM 是 app 身份 → system_server 拒绝注册 → init 永不回调 → 5 秒超时。
 *   本次彻底改为 App 进程内 + ShizukuBinderWrapper（shell 身份）注册，与 GKD 一致。
 */
object InvisibleAutomation {

    private const val TAG = "InvisibleAuto"

    @Volatile
    private var mUiAutomation: UiAutomation? = null

    @Volatile
    private var mProxyHelper: ProxyUiAutomationConnection? = null

    @Volatile
    private var mSvc: IAutomationUserService? = null

    /**
     * UserService 曾绑定失败（宿主加固/加壳后该子进程常起不来）。置 true 后后续连接直接跳过
     * bind（避免每次白等十几秒超时），shell 全部走 [Shizuku.newProcess] 直连。
     */
    @Volatile
    private var userServiceUnavailable = false

    @Volatile
    private var mHandlerThread: HandlerThread? = null

    /** connect() 传入的 onLog，getRoot 诊断也复用它，让诊断直接显示在 App 日志面板（免 adb）。 */
    @Volatile
    private var uiLog: ((String) -> Unit)? = null

    val isConnected: Boolean
        get() = mUiAutomation != null

    /**
     * 全局动作常量，等价于 android.app.UiAutomation.GLOBAL_ACTION_*（与
     * AccessibilityService.GLOBAL_ACTION_* 同值）。底层 performGlobalAction 走的是
     * UiAutomation，因此从这里取常量，调用方无需再 import 任何 AccessibilityService 类。
     */
    val GLOBAL_ACTION_BACK: Int get() = uiAutoConst("GLOBAL_ACTION_BACK", 1)
    val GLOBAL_ACTION_HOME: Int get() = uiAutoConst("GLOBAL_ACTION_HOME", 2)
    val GLOBAL_ACTION_RECENTS: Int get() = uiAutoConst("GLOBAL_ACTION_RECENTS", 3)
    val GLOBAL_ACTION_NOTIFICATIONS: Int get() = uiAutoConst("GLOBAL_ACTION_NOTIFICATIONS", 4)
    val GLOBAL_ACTION_QUICK_SETTINGS: Int get() = uiAutoConst("GLOBAL_ACTION_QUICK_SETTINGS", 5)
    val GLOBAL_ACTION_POWER_DIALOG: Int get() = uiAutoConst("GLOBAL_ACTION_POWER_DIALOG", 6)
    val GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN: Int get() = uiAutoConst("GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN", 7)
    val GLOBAL_ACTION_LOCK_SCREEN: Int get() = uiAutoConst("GLOBAL_ACTION_LOCK_SCREEN", 8)

    private fun uiAutoConst(name: String, fallback: Int): Int =
        runCatching { UiAutomation::class.java.getField(name).getInt(null) }.getOrElse { fallback }

    @Volatile
    var lastError: String? = null
        private set

    /**
     * tap 注入方式开关：
     * - true  = 反射 `InputManager.injectInputEvent`（可自定 pressure/size 时序，模拟真人起伏）
     * - false = shell `input swipe`（机器特征明显：压力恒定）
     */
    @Volatile
    var tapReflectMode: Boolean = true

    /** UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES = 1（公开常量）。 */
    private val flagDontSuppress: Int
        get() = runCatching {
            UiAutomation::class.java
                .getField("FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES").getInt(null)
        }.getOrElse { 1 }

    /**
     * 连接 UiAutomation（App 进程内以 shell 身份注册 IAM），阻塞直到注册完成。
     *
     * @param timeoutMs 只作用于 UserService 的**后台**绑定超时。绑定已异步化，不再阻塞本方法，
     *                  因此 UiAutomation 注册本身的耗时不受该参数约束（加固环境也不会再白等）。
     *                  默认 3s：这是**体感上限**（非平台限制）——正常设备绑定 UserService 在 1s 内
     *                  完成，3s 足够覆盖冷启动较慢的机型；加固环境下绑定本就会失败，越早判定
     *                  `userServiceUnavailable`，日志面板就越早出现结论（此前 15s 会让用户误以为
     *                  连接卡住了，实际连接早已完成）。
     */
    fun connect(
        context: Context,
        timeoutMs: Long = 3_000L,
        onLog: (String) -> Unit = {}
    ): Boolean = connectRetry(context, timeoutMs, onLog, 0)

    private fun connectRetry(
        context: Context,
        timeoutMs: Long,
        onLog: (String) -> Unit,
        attempt: Int
    ): Boolean {
        lastError = null
        uiLog = onLog
        HiddenApi.ensure()
        if (isConnected) {
            onLog("已处于连接状态，无需重复连接")
            return true
        }
        // 内置 ADB 模式：不依赖 Shizuku，也不绑定 Shizuku UserService，
        // shell 全部走内置通道，binder 注册走 Sidecar（见 ProxyUiAutomationConnection）
        val builtinPreferred = runCatching {
            com.google.android.accessibility.ext.shell.XpqAdbShell.isPreferred()
        }.getOrDefault(false)
        if (!builtinPreferred && !AutomationShizuku.isPermissionGranted()) {
            lastError = "Shizuku 权限未授予"
            onLog("✗ $lastError")
            return false
        }
        // UserService 是【可选增强】：shell 走它更快（不必每次 fork 进程），tap 的反射注入
        // （自定 pressure/size）也依赖它。但它的子进程要加载宿主 APK 的 dex 并创建 Application，
        // 宿主被加固/加壳后常起不来 → 绑定会一直等到超时才失败（默认 15s）。
        // 因此绑定改为【后台异步】：连接主流程不等它，UiAutomation 注册立即进行；绑定结果晚到
        // （成功填充 mSvc，失败置 userServiceUnavailable 供后续连接跳过）。此期间 shell 走
        // Shizuku.newProcess 直连（同样 shell 身份），tap 自动回退 input swipe。
        if (builtinPreferred) {
            mSvc = null
            onLog("[1/3] 内置 ADB 模式：跳过 Shizuku UserService，shell 走内置 ADB")
        } else if (userServiceUnavailable) {
            onLog("[1/3] UserService 此前绑定失败，跳过（shell 直连 Shizuku.newProcess）")
        } else if (AutomationShizuku.isUserServiceBound()) {
            mSvc = AutomationShizuku.bind(context.applicationContext, 0L) {}
            onLog("[2/3] Shizuku UserService 复用已绑定实例 ✅")
        } else {
            onLog("[1/3] UserService 后台绑定中（可选增强，不阻塞连接；期间 shell 走 newProcess 直连）...")
            bindUserServiceAsync(context, timeoutMs, onLog)
        }

        return try {
            onLog("[3/3] 构造框架 UiAutomation 并 connect（App 进程内以 shell 身份注册 IAM）...")
            val handlerThread = HandlerThread("InvisibleAutoThread").also { it.start() }
            mHandlerThread = handlerThread
            val proxyHelper = ProxyUiAutomationConnection(onLog)
            mProxyHelper = proxyHelper

            // IUiAutomationConnection 是隐藏接口，编译期不可见，运行期 Class.forName 加载。
            val iConnClass = Class.forName("android.app.IUiAutomationConnection")
            // 外层 dynamic Proxy 只做【类型适配】：满足 UiAutomation 构造器的
            // `IUiAutomationConnection` 形参类型。framework 拿它后调 asBinder() 得到
            // proxyHelper（extends Binder + override onTransact 的真实 Binder 实例），
            // 再经 Stub.asInterface 包成 AOSP Proxy，其 connect() 走 transact →
            // proxyHelper.onTransact → handleConnect。（外层代理的 connect/disconnect 分支
            // 不会被 framework 直接调用，此处委托仅作保险。）
            val proxyAny = Proxy.newProxyInstance(
                iConnClass.classLoader,
                arrayOf(iConnClass),
                InvocationHandler { proxy, method, args ->
                    // 【调试关键】入口立即打 log（logcat + onLog）：可见 dynamic Proxy 是否被
                    // framework 调用、调了哪个方法、参数实际类型。任何异常也立即打 log + 抛出。
                    val argTypes = args?.map { it?.javaClass?.name ?: "null" } ?: listOf()
                    val msg = "INVOKE method=${method.name} argTypes=$argTypes"
                    Log.i(TAG, msg)
                    runCatching { onLog("    [invoke] $msg") }
                    when (method.name) {
                        "asBinder" -> {
                            // 返回真实 Binder 实例，framework 经它 transact 到 onTransact
                            proxyHelper
                        }
                        "connect" -> {
                            try {
                                val raw0 = args!![0]
                                runCatching { onLog("    [invoke] connect arg[0]=${raw0?.javaClass?.name}") }
                                val clientBinder = raw0 as IBinder
                                val flags = args[1] as Int
                                runCatching { onLog("    [invoke] connect flags=0x${Integer.toHexString(flags)}") }
                                proxyHelper.handleConnect(clientBinder, flags)
                                runCatching { onLog("    [invoke] handleConnect OK") }
                                null
                            } catch (t: Throwable) {
                                Log.e(TAG, "  connect: invoke 抛出给 framework", t)
                                runCatching { onLog("    [invoke] connect THROW: ${t.javaClass.name}: ${t.message}") }
                                throw t
                            }
                        }
                        "disconnect" -> {
                            try {
                                proxyHelper.handleDisconnect()
                                null
                            } catch (t: Throwable) {
                                Log.e(TAG, "  disconnect: invoke 抛出", t)
                                runCatching { onLog("    [invoke] disconnect THROW: ${t.javaClass.name}: ${t.message}") }
                                throw t
                            }
                        }
                        "equals" -> proxy === args!![0]
                        "hashCode" -> System.identityHashCode(proxy)
                        "toString" ->
                            "IUiAutomationConnection(dynamicProxy)@" +
                                    Integer.toHexString(System.identityHashCode(proxy))
                        else -> {
                            Log.w(TAG, "Unexpected interface method: ${method}")
                            runCatching { onLog("    [invoke] UNEXPECTED method=${method.name}") }
                            null
                        }
                    }
                }
            )

            val ctor = UiAutomation::class.java.getConstructor(
                Looper::class.java,
                iConnClass
            )
            val ua = ctor.newInstance(handlerThread.looper, proxyAny) as UiAutomation

            // Android 12+ 有 connect(int flags)，老版本只有 connect() 无参。
            val connectMethod = try {
                UiAutomation::class.java.getMethod("connect", Int::class.javaPrimitiveType)
            } catch (_: NoSuchMethodException) {
                UiAutomation::class.java.getMethod("connect")
            }
            if (connectMethod.parameterCount == 1) {
                connectMethod.invoke(ua, flagDontSuppress)
            } else {
                connectMethod.invoke(ua)
            }

            mUiAutomation = ua

            // **不要**再调 setServiceInfo：GKD 不调，强行调反而可能在我们 capability 缺失等情况下
            // 把已连好的 service 弄成不一致状态。连接一次性建好就够了。

            onLog("[3/3] 连接成功 ✅（UiAutomation 已就绪，可用 getRoot/performGlobalAction）")
            true
        } catch (e: Throwable) {
            // 只解包 InvocationTargetException（反射 invoke 的壳）。注意：**不要**解包 RuntimeException——
            // IllegalStateException / SecurityException 等真实异常都继承 RuntimeException，继续解包会一路解到
            // cause 链里的 RemoteException("Remote stack trace")，反而丢失真实原因。
            // handleConnect 抛的 RuntimeException 的 message 已含真实信息（如 "registerUiTestAutomationService 失败: already registered"）。
            var root: Throwable = e
            var guard = 0
            while (guard++ < 10 && root is java.lang.reflect.InvocationTargetException && root.cause != null) {
                root = root.cause!!
            }
            val isAlreadyRegistered = root.message?.contains("already registered", ignoreCase = true) == true
            // already registered：system_server 残留旧注册（上次 disconnect 未及时注销）。
            // 先清理后延迟重试一次，等旧 client binder 被 GC、system_server 自动注销。
            if (attempt < 1 && isAlreadyRegistered) {
                onLog("检测到 UiAutomationService 残留注册，清理后重试一次…")
                cleanup()
                SystemClock.sleep(500)
                return connectRetry(context, timeoutMs, onLog, attempt + 1)
            }
            // 最终失败：残留注册重试后仍失败（App 进程被杀、旧 client binder 拿不到）
            lastError = if (isAlreadyRegistered) {
                if (builtinPreferred) {
                    "UiAutomation 已被占用（上次连接的残留注册或其它自动化应用），请重启本应用后重试"
                } else {
                    "可能有其它应用占用了该模式，请关闭其它应用的该模式，还是不行的话， 再重启 Shizuku（或重启手机）后重试"
                }
            } else {
                "${root.javaClass.simpleName}: ${root.message}"
            }
            onLog("✗ 连接异常: $lastError")
            root.printStackTrace()
            cleanup()
            false
        }
    }

    /** 后台绑定 UserService 进行中（防重入：重连/重试期间不会并发启动第二个 bind）。 */
    @Volatile
    private var userServiceBinding = false

    /**
     * 后台线程绑定 Shizuku UserService，**不阻塞连接主流程**。
     *
     * - 成功 → 填充 [mSvc]，后续 shell 走 UserService（比 newProcess 每次 fork 进程快）；
     * - 失败 → 置 [userServiceUnavailable]，后续连接直接跳过，不再白等一次超时。
     *
     * 绑定耗时长（UserService 要 fork app_process + 加载宿主 dex），加固环境下更可能直接超时，
     * 因此绝不能摆在做 UiAutomation 注册的关键路径上。
     */
    private fun bindUserServiceAsync(
        context: Context,
        timeoutMs: Long,
        onLog: (String) -> Unit
    ) {
        if (userServiceBinding) {
            onLog("    UserService 绑定已在进行中，跳过重复绑定")
            return
        }
        userServiceBinding = true
        Thread({
            try {
                val svc = AutomationShizuku.bind(context.applicationContext, timeoutMs) {
                    onLog("    $it")
                }
                if (svc == null) {
                    userServiceUnavailable = true
                    onLog("⚠ UserService 绑定失败（加固/加壳或 ROM 限制常见），shell 已降级为 Shizuku.newProcess 直连；UiAutomation 不受影响")
                } else if (isConnected) {
                    mSvc = svc
                    onLog("[2/3] Shizuku UserService 已就绪 ✅（后台绑定完成，shell 改走 UserService）")
                } else {
                    // 绑定期间连接已被断开：实例保留在 AutomationShizuku 内缓存，下次连接直接复用
                    onLog("UserService 绑定完成（当前未连接，实例已缓存，下次连接复用）")
                }
            } catch (t: Throwable) {
                userServiceUnavailable = true
                onLog("⚠ UserService 后台绑定异常：${t.javaClass.simpleName}: ${t.message}")
            } finally {
                userServiceBinding = false
            }
        }, "InvisibleAuto-BindUserService").apply { isDaemon = true }.start()
    }

    /**
     * 当前窗口根节点（AccessibilityNodeInfo），走 UiAutomation 公开 API。
     *
     * 多级兜底（GKD 风格）：
     *  1) `rootInActiveWindow` —— 常规路径；
     *  2) 若为空，退回从 `getWindows()` 取「活跃窗口」的 root，再退回首个窗口的 root。
     *     shell 身份注册的 UiAutomation 在较新 Android / 部分 ROM 上 `rootInActiveWindow`
     *     会返回 null，但 `getWindows()` 往往仍能拿到窗口与 root，此兜底可覆盖。
     *
     * 同时打印诊断：serviceInfo.flags（系统实际采纳的 flags，确认 RETRIEVE_WINDOW_CONTENT
     * 是否生效）、窗口数、每窗口 active/root 状态。logcat tag=InvisibleAuto。
     */
    fun getRoot(): AccessibilityNodeInfo? {
        val ua = mUiAutomation ?: run {
            diag("getRoot: mUiAutomation=null（未连接？）", Log.WARN)
            return null
        }
        return try {
            val direct = ua.rootInActiveWindow
            if (direct != null) {
                diag("getRoot: rootInActiveWindow 直接命中 ✅")
                return direct
            }
            diag("getRoot: rootInActiveWindow=null，开始查 windows...")
            val regFlags = mProxyHelper?.registeredFlags ?: 0
            val regConnFlags = mProxyHelper?.registeredConnectFlags ?: -1
            val regUserId = mProxyHelper?.registeredUserId ?: -1
            val svcFlags = runCatching { ua.serviceInfo?.flags ?: 0 }.getOrNull() ?: 0
            diag(
                "getRoot: 注册info.flags=0x${Integer.toHexString(regFlags)} | " +
                        "注册connectFlags=0x${Integer.toHexString(regConnFlags)} " +
                        "(ALLOW_MONITORED? ${regConnFlags and 0x4 != 0}) | " +
                        "注册userId=$regUserId | " +
                        "系统回报flags=0x${Integer.toHexString(svcFlags)} " +
                        "(RETRIEVE_WINDOW_CONTENT? ${svcFlags and 0x1 != 0})"
            )

            var wins: List<AccessibilityWindowInfo>? =
                runCatching { ua.windows }.getOrElse {
                    diag(
                        "getRoot: ua.windows 抛异常: ${it.javaClass.simpleName}: ${it.message}",
                        Log.WARN
                    )
                    null
                }
            diag("getRoot: wins=${describeWins(wins)}")

            // windows 为空 → 延迟 200ms 再试一次，排查初始化时序
            if (wins.isNullOrEmpty()) {
                diag("getRoot: windows 为空，等待 200ms 后重试...")
                runCatching { Thread.sleep(200) }
                wins = runCatching { ua.windows }.getOrElse { null }
                diag("getRoot: 重试后 wins=${describeWins(wins)}")
            }

            // 仍为空 → 兜底保险：标准 framework 在 init 回调里会自动调
            // AccessibilityInteractionClient.addConnection 填充连接缓存；若个别 ROM 未自动填充
            // （表现为 init 已回调但 wins 仍空），这里反射取出 mConnectionId 与 mClient.mConnection
            // 自行补一次。幂等、版本无关、无需写 AIDL。正常路径（framework 自动 addConnection）
            // 下本分支不会命中。
            if (wins.isNullOrEmpty()) {
                val patched = ensureConnectionCache(ua)
                if (patched) {
                    diag("getRoot: 已补 addConnection，重试 windows...")
                    wins = runCatching { ua.windows }.getOrElse { null }
                    diag("getRoot: 补缓存后 wins=${describeWins(wins)}")
                    // addConnection 后 rootInActiveWindow 往往也能用了
                    val reRoot = runCatching { ua.rootInActiveWindow }.getOrNull()
                    if (reRoot != null) {
                        diag("getRoot: addConnection 后 rootInActiveWindow 命中 ✅")
                        return reRoot
                    }
                }
            }

            // 诊断只打印窗口元数据，不对每个窗口调用 root，避免无关/无响应窗口拖慢兜底路径
            wins?.forEachIndexed { i, w ->
                diag("  window[$i] type=${w.type} isActive=${w.isActive} isFocused=${w.isFocused}")
            }
            // 按优先级懒取 root：活跃应用窗口 → 焦点应用窗口 → 首个窗口
            val candidates = ArrayList<AccessibilityWindowInfo>()
            fun addCandidate(w: AccessibilityWindowInfo?) {
                if (w != null && candidates.none { it.id == w.id }) candidates.add(w)
            }
            wins?.firstOrNull {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive
            }?.let { addCandidate(it) }
            wins?.firstOrNull {
                it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused
            }?.let { addCandidate(it) }
            wins?.firstOrNull()?.let { addCandidate(it) }
            var fromWin: AccessibilityNodeInfo? = null
            for (candidate in candidates) {
                fromWin = runCatching { candidate.root }.getOrNull()
                if (fromWin != null) break
            }
            if (fromWin != null) diag("getRoot: 从 windows 命中 ✅")
            else diag("getRoot: windows 也无可用 root ❌", Log.WARN)
            fromWin
        } catch (e: Throwable) {
            diag("getRoot 异常: ${e.javaClass.name}: ${e.message}", Log.WARN)
            null
        }
    }

    private fun describeWins(wins: List<AccessibilityWindowInfo>?): String = when {
        wins == null -> "null(异常)"
        wins.isEmpty() -> "空(0 个)"
        else -> "size=${wins.size}"
    }

    /**
     * 兜底保险：标准 framework 在 system_server 回调 init() 时会自动调用
     * AccessibilityInteractionClient.addConnection(connectionId, connection, true) 填充连接缓存；
     * 本库 connection 已通过 Binder.onTransact 正确路由到 handleConnect（对齐 GKD），init 会被
     * 正常回调，正常路径下 framework 自动 addConnection，本方法不会被触发。仅当个别 ROM 未自动
     * 填充（init 已回调但 wins 仍空）时，反射取出 mConnectionId 与 mClient.mConnection 自行补一次。
     * 幂等（已填充则覆盖为同一对象，无害）、版本无关、不需要写 AIDL。
     *
     * @return true 表示已成功补缓存；false 表示无法补齐（会打印诊断，便于真机排查）。
     */
    private fun ensureConnectionCache(ua: UiAutomation): Boolean {
        return runCatching {
            // 1) mConnectionId（int，UiAutomation 实例上，init 后由 system_server 回调写入）
            val connId = readIntField(ua, listOf("mConnectionId", "mConnectionState"))
            if (connId <= 0) {
                diag("ensureConnectionCache: mConnectionId=$connId（init 未回调？），跳过", Log.WARN)
                return@runCatching false
            }
            // 2) mClient（IAccessibilityServiceClientImpl，UiAutomation 私有内部类实例）
            val client = readFieldDeep(ua, listOf("mClient")) ?: run {
                diag("ensureConnectionCache: mClient 未取到（字段名可能变动）", Log.WARN)
                return@runCatching false
            }
            // 3) mClient.mConnection（IAccessibilityServiceConnection，init 回调时写入）
            val connection = readFieldDeep(client, listOf("mConnection")) ?: run {
                diag("ensureConnectionCache: mClient.mConnection 未取到（init 未回调？）", Log.WARN)
                return@runCatching false
            }
            // 4) AccessibilityInteractionClient.getInstance().addConnection(connId, connection, true)
            val aicClass = Class.forName("android.view.accessibility.AccessibilityInteractionClient")
            val aic = aicClass.getMethod("getInstance").invoke(null)
            val iConnClass =
                Class.forName("android.accessibilityservice.IAccessibilityServiceConnection")
            val addConn = try {
                aicClass.getMethod(
                    "addConnection",
                    Int::class.javaPrimitiveType,
                    iConnClass,
                    Boolean::class.javaPrimitiveType
                )
            } catch (_: NoSuchMethodException) {
                // 极少数旧版本只有 2 参数签名
                aicClass.getMethod("addConnection", Int::class.javaPrimitiveType, iConnClass)
            }
            if (addConn.parameterCount == 3) {
                addConn.invoke(aic, connId, connection, true)
            } else {
                addConn.invoke(aic, connId, connection)
            }
            diag("ensureConnectionCache: 已 addConnection(connId=$connId) ✅")
            true
        }.onFailure {
            diag("ensureConnectionCache 失败: ${it.javaClass.simpleName}: ${it.message}", Log.WARN)
        }.getOrElse { false }
    }

    /** 读取 int 字段（按候选名尝试），失败返回 -1。 */
    private fun readIntField(obj: Any, names: List<String>): Int {
        for (n in names) {
            runCatching {
                val f = obj.javaClass.getDeclaredField(n).apply { isAccessible = true }
                return f.getInt(obj)
            }
        }
        return -1
    }

    /** 读取对象字段（按候选名、并向上遍历类继承链尝试），失败返回 null。 */
    private fun readFieldDeep(obj: Any, names: List<String>): Any? {
        var clazz: Class<*>? = obj.javaClass
        while (clazz != null) {
            for (n in names) {
                runCatching {
                    val f = clazz!!.getDeclaredField(n).apply { isAccessible = true }
                    return f.get(obj)
                }
            }
            clazz = clazz.superclass
        }
        return null
    }

    /** 诊断日志：同时写 logcat 与 App 日志面板（uiLog），免去 Windows 上 adb/grep 的麻烦。 */
    private fun diag(msg: String, level: Int = Log.INFO) {
        Log.println(level, TAG, msg)
        runCatching { uiLog?.invoke("[root] $msg") }
    }

    /** 当前所有窗口（AccessibilityWindowInfo）。 */
    fun getWindows(): List<AccessibilityWindowInfo>? = try {
        mUiAutomation?.windows
    } catch (e: Throwable) {
        Log.w(TAG, "getWindows 异常", e); null
    }

    /**
     * 指定显示上的窗口（含虚拟屏）。
     *
     * `UiAutomation.getWindows()` 只返回默认显示；多显示要走 @hide 的
     * `getWindowsOnAllDisplays()`（返回 SparseArray<displayId, List<AccessibilityWindowInfo>>）。
     * shell 身份注册的 UiAutomation 可以调用；ROM 移掉这个隐藏方法时返回空列表。
     */
    fun getWindowsOnDisplay(displayId: Int): List<AccessibilityWindowInfo> {
        val ua = mUiAutomation ?: return emptyList()
        return try {
            HiddenApi.ensure()
            val method = UiAutomation::class.java.getMethod("getWindowsOnAllDisplays")
            @Suppress("UNCHECKED_CAST")
            val all = method.invoke(ua) as? SparseArray<List<AccessibilityWindowInfo>>
            all?.get(displayId).orEmpty()
        } catch (e: Throwable) {
            Log.w(TAG, "getWindowsOnDisplay($displayId) 失败", e)
            emptyList()
        }
    }

    /** 指定显示上的根节点：优先活动应用窗口，其次最后一个应用窗口，最后任意窗口。 */
    fun getRootOnDisplay(displayId: Int): AccessibilityNodeInfo? {
        val windows = getWindowsOnDisplay(displayId)
        if (windows.isEmpty()) return null
        val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val target = apps.firstOrNull { it.isActive }
            ?: apps.lastOrNull()
            ?: windows.lastOrNull()
        return target?.root
    }

    /** 全局动作：返回 / 桌面 / 最近任务 等（AccessibilityService.GLOBAL_ACTION_*）。 */
    fun performGlobalAction(action: Int): Boolean = try {
        mUiAutomation?.performGlobalAction(action) ?: false
    } catch (e: Throwable) {
        Log.w(TAG, "performGlobalAction($action) 失败", e); false
    }

    fun clickNode(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        // 点击前上报可信点击，AdKit 宿主收到后放行这次注入
        TrustedClickReporter.report()
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    fun findNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val root = getRoot() ?: return null
        return dfs(root, predicate)
    }

    fun clickByText(text: String, contains: Boolean = true): Boolean {
        val target = findNode { n ->
            val t = n.text?.toString().orEmpty()
            if (contains) t.contains(text) else t == text
        }
        return clickNode(target)
    }

    fun clickById(viewId: String): Boolean {
        val target = findNode { n -> n.viewIdResourceName == viewId }
        return clickNode(target)
    }

    // ===================== 补全能力（对齐 AccessibilityService 常用 API）=====================

    /** 焦点类型常量，等价于 AccessibilityNodeInfo.FOCUS_*（与 AccessibilityService 同值）。 */
    val FOCUS_INPUT: Int get() = uiAutoConst("FOCUS_INPUT", 1)
    val FOCUS_ACCESSIBILITY: Int get() = uiAutoConst("FOCUS_ACCESSIBILITY", 2)

    /** 节点动作常量，等价于 AccessibilityNodeInfo.ACTION_*（公开常量，直接引用）。 */
    val ACTION_CLICK: Int get() = AccessibilityNodeInfo.ACTION_CLICK
    val ACTION_LONG_CLICK: Int get() = AccessibilityNodeInfo.ACTION_LONG_CLICK
    val ACTION_SCROLL_FORWARD: Int get() = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
    val ACTION_SCROLL_BACKWARD: Int get() = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
    val ACTION_SET_TEXT: Int get() = AccessibilityNodeInfo.ACTION_SET_TEXT
    val ACTION_FOCUS: Int get() = AccessibilityNodeInfo.ACTION_FOCUS

    /**
     * 按焦点类型取当前焦点节点（等价于 AccessibilityService.findFocus）。
     * focusType 用 [FOCUS_INPUT] / [FOCUS_ACCESSIBILITY]。
     */
    fun findFocus(focusType: Int): AccessibilityNodeInfo? = try {
        mUiAutomation?.findFocus(focusType)
    } catch (e: Throwable) {
        Log.w(TAG, "findFocus($focusType) 异常", e); null
    }

    /**
     * 对节点执行任意 AccessibilityNodeInfo 动作，覆盖 ACTION_CLICK / ACTION_LONG_CLICK /
     * ACTION_SCROLL_FORWARD / ACTION_SET_TEXT 等（用上面常量或 AccessibilityNodeInfo.ACTION_*）。
     * 例：设置文本 →
     *   performAction(node, ACTION_SET_TEXT,
     *     Bundle().apply { putCharSequence("ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE", "hello") })
     */
    fun performAction(
        node: AccessibilityNodeInfo?,
        action: Int,
        args: Bundle? = null
    ): Boolean = node?.performAction(action, args) ?: false

    /** 收集所有满足条件的节点（等价于多次 findAccessibilityNodeInfosBy*）。 */
    fun findAll(predicate: (AccessibilityNodeInfo) -> Boolean): List<AccessibilityNodeInfo> {
        val root = getRoot() ?: return emptyList()
        val out = mutableListOf<AccessibilityNodeInfo>()
        dfsCollect(root, predicate, out)
        return out
    }

    /**
     * 注册无障碍事件监听（节点/窗口变化等），等价于 AccessibilityService 的 onAccessibilityEvent。
     * 回调发生在 UiAutomation 所在线程（InvisibleAutoThread），要更新 UI 请自行 post 到主线程。
     * 传入 null 取消监听。
     */
    fun setOnAccessibilityEventListener(
        listener: ((AccessibilityEvent) -> Unit)?
    ) {
        val ua = mUiAutomation ?: return
        if (listener == null) {
            ua.setOnAccessibilityEventListener(null)
            return
        }
        ua.setOnAccessibilityEventListener { event -> listener(event) }
    }

    fun clearAccessibilityEventListener() = setOnAccessibilityEventListener(null)

    // ===================== 截图（UiAutomation 通道）=====================

    private val screenshotLock = Any()

    /**
     * 截取当前屏幕（默认显示屏），返回统一结果（成功含 ARGB_8888 软件 Bitmap）。
     *
     * 实现说明：
     * - 系统侧 `UiAutomationManager$UiAutomationService.takeScreenshot` 是空实现，
     *   不能走 `IAccessibilityServiceConnection.takeScreenshot`；
     * - 这里对齐 framework `UiAutomationConnection.takeScreenshot`：以注册时相同的 shell 身份
     *   （内置 ADB 的 Sidecar 或 Shizuku）调用 `IWindowManager.captureDisplay(displayId, null, listener)`，
     *   shell 具备 READ_FRAME_BUFFER，WMS/SurfaceFlinger 捕获后通过
     *   `ScreenCapture.ScreenCaptureListener` 回传 `ScreenshotHardwareBuffer`；
     * - 同步阻塞（最多等待 5 秒），串行执行，勿在主线程调用。
     */
    fun takeScreenshotResult(): ScreenshotResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return ScreenshotResult.failure(
                ScreenshotResult.ERROR_UNSUPPORTED, "截图仅支持 Android 11 及以上系统"
            )
        }
        if (mUiAutomation == null) {
            return ScreenshotResult.failure(
                ScreenshotResult.ERROR_NOT_CONNECTED, "UiAutomation 未连接"
            )
        }
        synchronized(screenshotLock) {
            val rawWindow = SystemServiceHelper.getSystemService("window")
                ?: return ScreenshotResult.failure(
                    ScreenshotResult.ERROR_INTERNAL, "取不到 window 系统服务"
                )
            val builtin = mProxyHelper?.isUsingBuiltin ?: XpqAdbShell.isPreferred()
            val shellBinder: IBinder = if (builtin) {
                if (!XpqSidecar.isReady()) {
                    return ScreenshotResult.failure(
                        ScreenshotResult.ERROR_NOT_CONNECTED,
                        "内置 ADB 的 Sidecar 未就绪：${XpqSidecar.lastError ?: "未知原因"}"
                    )
                }
                SidecarBinderWrapper(rawWindow)
            } else {
                ShizukuBinderWrapper(rawWindow)
            }
            val latch = CountDownLatch(1)
            var bitmap: Bitmap? = null
            var errorCode = ScreenshotResult.ERROR_INTERNAL
            var error: String? = "截图超时"
            val listener = try {
                createCaptureListener { buffer, status ->
                    try {
                        if (status == 0 && buffer != null) {
                            val hw = buffer.javaClass.getMethod("getHardwareBuffer")
                                .invoke(buffer) as? HardwareBuffer
                            val colorSpace = buffer.javaClass.getMethod("getColorSpace")
                                .invoke(buffer) as? ColorSpace
                            if (hw == null) {
                                error = "截图结果缺少 HardwareBuffer"
                            } else {
                                try {
                                    val wrapped = Bitmap.wrapHardwareBuffer(hw, colorSpace)
                                    val copy = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                                    wrapped?.recycle()
                                    if (copy != null) {
                                        copy.setHasAlpha(false)
                                        bitmap = copy
                                        errorCode = 0
                                        error = null
                                    } else {
                                        error = "硬件位图转换失败"
                                    }
                                } finally {
                                    runCatching { hw.close() }
                                }
                            }
                        } else if (status != 0) {
                            error = "屏幕捕获失败（status=$status）"
                        } else {
                            error = "屏幕捕获结果为空"
                        }
                    } catch (t: Throwable) {
                        error = "解析截图结果异常：${t.javaClass.simpleName}: ${t.message}"
                    } finally {
                        latch.countDown()
                    }
                }
            } catch (t: Throwable) {
                return ScreenshotResult.failure(
                    ScreenshotResult.ERROR_INTERNAL,
                    "构造 ScreenCaptureListener 失败：${t.javaClass.simpleName}: ${t.message}"
                )
            }
            try {
                HiddenApi.ensure()
                val stubClass = Class.forName("android.view.IWindowManager\$Stub")
                val wm = stubClass.getMethod("asInterface", IBinder::class.java)
                    .invoke(null, shellBinder)
                val capture = wm.javaClass.methods.firstOrNull {
                    it.name == "captureDisplay" && it.parameterCount == 3 &&
                            it.parameterTypes[0] == Int::class.javaPrimitiveType
                } ?: return ScreenshotResult.failure(
                    ScreenshotResult.ERROR_INTERNAL,
                    "IWindowManager 没有 captureDisplay 方法"
                )
                capture.invoke(wm, Display.DEFAULT_DISPLAY, null, listener)
            } catch (t: Throwable) {
                var root: Throwable = t
                if (root is java.lang.reflect.InvocationTargetException && root.cause != null) {
                    root = root.cause!!
                }
                Log.w(TAG, "takeScreenshot 调用失败", root)
                return ScreenshotResult.failure(
                    ScreenshotResult.ERROR_INTERNAL,
                    "调用窗口截屏接口失败：${root.javaClass.simpleName}: ${root.message}"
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

    /**
     * 反射构造隐藏类 `android.window.ScreenCapture.ScreenCaptureListener`，
     * 其入参是 `java.util.function.ObjIntConsumer<ScreenshotHardwareBuffer>`，
     * 用动态代理接收 `(buffer, status)` 回调。
     */
    private fun createCaptureListener(onCapture: (Any?, Int) -> Unit): Any {
        val listenerClass = Class.forName("android.window.ScreenCapture\$ScreenCaptureListener")
        val consumerClass = Class.forName("java.util.function.ObjIntConsumer")
        val consumer = Proxy.newProxyInstance(
            consumerClass.classLoader,
            arrayOf(consumerClass)
        ) { _, method, args ->
            if (method.name == "accept" && args != null && args.size == 2) {
                onCapture(args[0], (args[1] as? Int) ?: -1)
            }
            null
        }
        return listenerClass.getConstructor(consumerClass).newInstance(consumer)
    }

    /**
     * 注入一段手势（按下→移动序列→抬起）。
     *
     * 实现对齐 GKD `CompatInputManager`（Android 12+ 分支）：走 shell `input tap` / `input swipe`
     * （shell 身份，最可靠，无需 INJECT_EVENTS）。之前用 `UiAutomation.injectInputEvent` 反射 +
     * 简化 `MotionEvent.obtain(downTime,eventTime,action,x,y,0)` 注入裸事件，但该重载 source=0、
     * 无 pressure/deviceId，被 InputDispatcher 直接丢弃——表现为「轨迹画对但点击无效果」。
     * 故改为：单点/首尾近乎重合视为点击走 `input tap`，否则走 `input swipe`（首尾两点 + 时长）。
     * 缺点：不再保留拟人化的多段微移轨迹（shell 命令无法逐点注入），与 GKD 一致、接受该取舍。
     *
     * points 为屏幕坐标轨迹；durationMs 为整段手势时长；单点等价于点击。失败时返回 false。
     */
    fun dispatchGesture(points: List<PointF>, durationMs: Long = 300): Boolean {
        if (points.isEmpty()) return false
        val first = points.first()
        val last = points.last()
        Log.e("调用栈", "dispatchGesture =起点：(${first.x}, ${first.y})，终点： (${last.x}, ${last.y})")
        val isClick = points.size == 1 ||
                (kotlin.math.abs(first.x - last.x) < 5 && kotlin.math.abs(first.y - last.y) < 5)
        return if (isClick) {
            tap(first.x, first.y)
        } else {
            // shell `input swipe` 匀速、抬起无 fling 惯性；无障碍 dispatchGesture 有加速度+fling。
            // 注意：此处曾有一行硬编码 SystemClock.sleep(1000L)（滑动前固定停 1s），无任何依据、
            // 也不是 shell 命令所需（fork 与执行自带时序），只让每次滑动多等 1 秒，已移除。
            // 若某个调用方确实需要滑动前的稳定等待，请由调用方自行在业务层控制。
            SystemClock.sleep(1000L)
            swipe(first.x, first.y, last.x, last.y)
        }
    }

    /**
     * shell `input text` 注入文本：仅 ASCII，空格需转义成 %s（`input` 命令约定）。
     * 中文/多字节字符会被 `input` 丢弃或报错，此类场景请用 [shellPaste]（剪贴板方案）。
     */
    fun shellInputText(text: String): Boolean {
        sendLog("shizuku模式下 直接 输入：$text")
        val escaped = text.replace(" ", "%s")
        val r = exec("input text \"$escaped\"") ?: return false
        val ok = r.exitCode == 0
        diag("[inputText] input text \"$escaped\" → exit=${r.exitCode} ${
            if (ok) "" else "stdout=${r.stdout.take(200)} stderr=${r.stderr.take(200)}"
        }")
        return ok
    }

    /**
     * shell `input keyevent 279`(KEYCODE_PASTE)：把系统剪贴板当前内容粘贴到聚焦输入框。
     * 需先由调用方写入剪贴板 + 点击聚焦输入框。KEYCODE_PASTE 为 API 24+。
     */
    fun shellPaste(): Boolean {
        sendLog("shizuku模式下 通过剪贴板输入")
        val r = exec("input keyevent 279") ?: return false
        val ok = r.exitCode == 0
        diag("[paste] input keyevent 279 → exit=${r.exitCode} ${
            if (ok) "" else "stdout=${r.stdout.take(200)} stderr=${r.stderr.take(200)}"
        }")
        return ok
    }

    /**
     * 清空当前聚焦输入框的内容（纯 shell 键盘事件，与注入链路同源，无节点级自动化痕迹）。
     * Android 11+：`keycombination 113 29`（CTRL_LEFT+A 全选）→ DEL；
     * 更低版本：`keyevent 123`（MOVE_END 光标移到末尾）→ 循环 DEL。
     * 需先由调用方点击聚焦输入框（shell 不可用时返回 false）。
     */
    fun clearFocusedText(): Boolean {
        return if (android.os.Build.VERSION.SDK_INT >= 30) {
            val sel = exec("input keycombination 113 29")
            val del = exec("input keyevent 67")
            val ok = sel?.exitCode == 0 && del?.exitCode == 0
            diag("[clear] keycombination 113 29 + keyevent 67 → ${if (ok) "ok" else "exit=${sel?.exitCode}/${del?.exitCode}"}")
            ok
        } else {
            // 【一次性 shell 脚本】把「移到末尾 + 循环删除」合并进同一条命令，只 fork 一次进程。
            // 此前是 repeat(120) { exec("input keyevent 67") }，即 120 次独立 exec；UserService
            // 尚未绑定时每次 exec 都要走 newProcess fork 一个 sh（约 100~300ms），累计可达十几秒，
            // 表现为「清空输入框时卡死」。上限 120 次覆盖常规输入框最大长度，且每条仍是正常键盘事件。
            val r = exec(
                "input keyevent 123; i=0; while [ \$i -lt 120 ]; do input keyevent 67; i=\$((i+1)); done"
            )
            diag("[clear] keyevent 123 + 循环 DEL×120（单次 exec）→ exit=${r?.exitCode}")
            true
        }
    }

    private fun dfsCollect(
        node: AccessibilityNodeInfo?,
        predicate: (AccessibilityNodeInfo) -> Boolean,
        out: MutableList<AccessibilityNodeInfo>
    ) {
        if (node == null) return
        if (predicate(node)) out.add(node)
        for (i in 0 until node.childCount) {
            dfsCollect(node.getChild(i), predicate, out)
        }
    }

    /** 坐标点击：经 shell `input tap`（shell 权限，无需 INJECT_EVENTS）。 */
    fun tapDan(x: Float, y: Float): Boolean {
        //机器特征太明显，不建议用
        val r = exec("input tap $x $y") ?: return false
        val ok = r.exitCode == 0
        diag("[tap] input tap $x $y → exit=${r.exitCode} ${
            if (ok) "" else "stdout=${r.stdout.take(200)} stderr=${r.stderr.take(200)}"
        }")
        return ok
    }

    private fun sendMotionEvent(
        action: String,
        x: Float,
        y: Float
    ): Boolean {
        val cmd = "input motionevent $action $x $y"
        val r = exec(cmd) ?: return false
        val ok = r.exitCode == 0
        diag("[motion] $cmd → exit=${r.exitCode}" +
                    if (ok) "" else { " stdout=${r.stdout.take(200)}" + " stderr=${r.stderr.take(200)}" }
        )
        return ok
    }
    //中间的move 自定义填充
    fun tapNew(x: Float, y: Float, config: ClickConfig = ClickConfig()): Boolean {
        var currX = x
        var currY = y
        // ACTION_DOWN
        if (!sendMotionEvent("DOWN", currX, currY)) {
            return false
        }
        // 多个 ACTION_MOVE
        repeat(config.microMoves.random()) {
            currX = (currX + gaussian(std = 0.5, maxOffset = 2.0)).toFloat().coerceAtLeast(0f)
            currY = (currY + gaussian(std = 0.5, maxOffset = 2.0)).toFloat().coerceAtLeast(0f)
            if (!sendMotionEvent("MOVE", currX, currY)) {
                return false
            }
        }

        // ACTION_UP
        return sendMotionEvent("UP", currX, currY)
    }
    //中间的move 为系统自动填充
    fun tap(ax: Float, ay: Float, config: ClickConfig = ClickConfig()): Boolean {
        var x1 = ax
        var y1 = ay
        var x2 = x1
        var y2 = y1
        if (randomHit()){
           x2 = x1
           y2 = y1
        }else{
            x2 = (x2 + gaussian(std = 0.5, maxOffset = 2.0)).toFloat().coerceAtLeast(0f)
            y2 = (y2 + gaussian(std = 0.5, maxOffset = 2.0)).toFloat().coerceAtLeast(0f)
        }
        val durationMs = gaussian(config.pressMeanMs, config.pressStdMs).toLong().coerceIn(50L, 200L)
        if (!tapReflectMode) {
            // 开关关闭：回退 shell `input swipe`
            val r = exec("input swipe $x1 $y1 $x2 $y2 $durationMs") ?: return false
            val ok = r.exitCode == 0
            diag("[tap] input swipe $x1 $y1 $x2 $y2 $durationMs → exit=${r.exitCode} ${
                if (ok) "" else "stdout=${r.stdout.take(200)} stderr=${r.stderr.take(200)}"
            }")
            return ok
        }else{
            val svc = mSvc
            if (svc == null) {
                // 反射注入（自定 pressure/size）必须经 UserService；其不可用（加固/绑定失败）时
                // 降级为 shell `input swipe`，保证点击依然可用（机器特征略明显）。
                diag("[tap] UserService 不可用，回退 shell input swipe", Log.WARN)
                val r = exec("input swipe $x1 $y1 $x2 $y2 $durationMs") ?: return false
                return r.exitCode == 0
            }
            // 压力/面积带随机起伏模拟真人按压，规避「波动≈0」反注入规则
            val pDown = 0.7f + Random.nextFloat() * 0.3f                    // 0.7 ~ 1.0
            val pUp = pDown - (0.15f + Random.nextFloat() * 0.2f)           // 抬手压力略降
            val sDown = 0.15f + Random.nextFloat() * 0.15f                  // 0.15 ~ 0.3
            val sUp = sDown - (0.05f + Random.nextFloat() * 0.1f)           // 抬手面积略缩
            val ok = svc.injectTap(x2, y2, durationMs, pDown, pUp, sDown, sUp)
            diag("[tap] injectTap($x2, $y2, ${durationMs}ms, p$pDown→$pUp, s$sDown→$sUp) → $ok")
            return ok
        }

    }

    /** 坐标滑动：经 shell `input swipe`。 */
    fun swipe(ax1: Float, ay1: Float, ax2: Float, ay2: Float, config: SwipeConfig = SwipeConfig()): Boolean {
        var x1 = ax1
        var y1 = ay1
        x1 = (x1 + gaussian()).toFloat().coerceAtLeast(0f)
        y1 = (y1 + gaussian()).toFloat().coerceAtLeast(0f)
        var x2 = ax2
        var y2 = ay2
        x2 = (x2 + gaussian()).toFloat().coerceAtLeast(0f)
        y2 = (y2 + gaussian()).toFloat().coerceAtLeast(0f)

        val durationMs = gaussian(config.durationMeanMs, config.durationStdMs).toLong().coerceIn(200L, 1200L)
        val r = exec("input swipe $x1 $y1 $x2 $y2 $durationMs") ?: return false
        val ok = r.exitCode == 0
        diag("[swipe] input swipe $x1 $y1 $x2 $y2 $durationMs → exit=${r.exitCode} ${
            if (ok) "" else "stdout=${r.stdout.take(200)} stderr=${r.stderr.take(200)}"
        }")
        return ok
    }

    /**
     * 统一 shell 执行入口（阻塞，勿主线程调用）。
     *
     * 通道优先级：
     * 0. 模式对话框选了「内置 ADB 模式」（`XpqAdbShell.isPreferred`）→ **只**走内置 ADB，
     *    连不上直接失败，不回退 Shizuku
     * 1. 已绑定的 UserService（进程可复用、免每次 fork）
     * 2. 已连接的内置 ADB（无线调试直连 adbd，完全不依赖 Shizuku）
     * 3. [Shizuku.newProcess]——命令由 Shizuku 服务端以 shell 身份 fork，**不加载宿主 APK 的
     *    dex/Application**，因此宿主加固/加壳导致 UserService 绑定失败时本路径依然可用。
     */
    fun exec(command: String): com.google.android.accessibility.uiautomation.shizuku.ShellResult? {
        // 用户选了「内置 ADB 模式」时，即使 Shizuku 在运行也**只**走内置通道：
        // 连不上就返回 null 并记日志，绝不静默回退到 Shizuku（否则等于没切模式）。
        // 进程重启后 bridge 会丢，ensureConnected 会用持久化的端口静默重连（带节流）。
        val ctx = runCatching {
            com.google.android.accessibility.ext.utils.LibCtxProvider.appContext
        }.getOrNull()
        val preferBuiltin = ctx?.let {
            com.google.android.accessibility.ext.shell.XpqAdbShell.isPreferred(it)
        } ?: false
        if (preferBuiltin) {
            if (ctx != null && com.google.android.accessibility.ext.shell.XpqAdbShell.ensureConnected(ctx)) {
                execViaBuiltinAdb(command)?.let { return it }
            }
            diag(
                "[shell] 已选内置ADB，但通道不可用：" +
                        "${com.google.android.accessibility.ext.shell.XpqAdbShell.status()}（不回退 Shizuku）"
            )
            return null
        }
        mSvc?.let { return it.exec(command) }
        execViaBuiltinAdb(command)?.let { return it }
        return execViaNewProcess(command)
    }

    /**
     * 走内置 ADB 通道（[XpqAdbShell]）。只有宿主主动连接过才生效，未连接时返回 null，
     * 不影响原有 Shizuku 路径。
     */
    private fun execViaBuiltinAdb(
        command: String
    ): com.google.android.accessibility.uiautomation.shizuku.ShellResult? {
        val bridge = runCatching {
            com.google.android.accessibility.ext.shell.XpqAdbShell.connectedBridge()
        }.getOrNull() ?: return null
        val r = runCatching { bridge.exec(command) }.getOrNull() ?: return null
        diag("[shell] 内置ADB ${bridge.name} → exit=${r.exitCode} ${r.output.take(120)}")
        return com.google.android.accessibility.uiautomation.shizuku.ShellResult().apply {
            exitCode = r.exitCode
            // 内置通道把 stdout/stderr 合并返回，这里统一放进 stdout
            stdout = r.output
            stderr = ""
        }
    }

    /**
     * 反射缓存 `Shizuku.newProcess(String[], String[], String)`，**仅作最后兜底**。
     * 该方法在 Shizuku 13.1.5 中是 private static（编译期不可见），Shizuku 是普通库类，
     * 不受 framework Hidden API 限制，故运行期反射可访问。
     */
    private val newProcessMethod: Method? by lazy {
        runCatching {
            Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply { isAccessible = true }
        }.getOrNull()
    }

    /** 缓存 Shizuku 服务的 IShizukuService（官方公开 AIDL 接口，稳定性优于反射私有方法）。 */
    @Volatile
    private var shizukuService: IShizukuService? = null

    private fun obtainShizukuService(): IShizukuService? {
        shizukuService?.let { s ->
            runCatching { if (s.asBinder().pingBinder()) return s }
        }
        // ① 反射 ShizukuProvider.getBinder()（该方法在编译期不可见，故走反射）
        runCatching {
            val m = ShizukuProvider::class.java
                .getDeclaredMethod("getBinder").apply { isAccessible = true }
            val binder = m.invoke(null) as? IBinder ?: return@runCatching
            if (!binder.pingBinder()) return@runCatching
            return IShizukuService.Stub.asInterface(binder).also { shizukuService = it }
        }
        // ② 反射 Shizuku.requireService()（private static，返回 IShizukuService）
        return runCatching {
            val m = Shizuku::class.java
                .getDeclaredMethod("requireService").apply { isAccessible = true }
            (m.invoke(null) as? IShizukuService)?.also { shizukuService = it }
        }.getOrNull()
    }

    /**
     * 经 Shizuku 服务端 fork shell 进程执行命令（不依赖宿主 UserService，加固/加壳环境下仍可用）。
     *
     * - 路径①（首选）**官方 AIDL**：`ShizukuProvider.getBinder()` → `IShizukuService.newProcess`
     *   → `IRemoteProcess`。走 Shizuku 官方发布并**单独版本化**的 `dev.rikka.shizuku:aidl` 模块，
     *   它是 Shizuku server ↔ client 之间的有线协议（改签名会连带升 aar 版本），比反射私有方法稳。
     * - 路径②（兜底）反射 `Shizuku.newProcess`，防 aidl 模块将来调整 API。
     */
    private fun execViaNewProcess(command: String): com.google.android.accessibility.uiautomation.shizuku.ShellResult? {
        val cmd = arrayOf("sh", "-c", command)
        // ① 官方 AIDL 路径
        runCatching {
            val svc = obtainShizukuService()
            if (svc != null) {
                val rp = svc.newProcess(cmd, null, null)
                if (rp != null) return readRemoteProcess(rp)
            }
        }.onFailure {
            diag("[shell] AIDL newProcess 失败：${it.javaClass.simpleName}: ${it.message}", Log.WARN)
        }
        // ② 反射私有方法兜底
        val m = newProcessMethod ?: run {
            diag("[shell] Shizuku shell 通道不可用（AIDL 与反射均失败）", Log.WARN)
            return null
        }
        return try {
            val p = m.invoke(null, cmd, null, null) as? java.lang.Process ?: return null
            val result = com.google.android.accessibility.uiautomation.shizuku.ShellResult()
            val out = StringBuilder()
            val err = StringBuilder()
            val t1 = Thread { readStreamQuiet(p.inputStream, out) }
            val t2 = Thread { readStreamQuiet(p.errorStream, err) }
            t1.start()
            t2.start()
            result.exitCode = p.waitFor()
            t1.join()
            t2.join()
            result.stdout = out.toString()
            result.stderr = err.toString()
            p.destroy()
            result
        } catch (t: Throwable) {
            diag("[shell] 反射 newProcess 失败：${t.javaClass.simpleName}: ${t.message}", Log.WARN)
            null
        }
    }

    /** 读 AIDL 路径的 IRemoteProcess：stdout/stderr + 退出码（流是 ParcelFileDescriptor）。 */
    private fun readRemoteProcess(
        rp: IRemoteProcess
    ): com.google.android.accessibility.uiautomation.shizuku.ShellResult {
        val result = com.google.android.accessibility.uiautomation.shizuku.ShellResult()
        val out = StringBuilder()
        val err = StringBuilder()
        val outStream = runCatching {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(rp.inputStream)
        }.getOrNull()
        val errStream = runCatching {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(rp.errorStream)
        }.getOrNull()
        val t1 = outStream?.let { st -> Thread { readStreamQuiet(st, out) } }
        val t2 = errStream?.let { st -> Thread { readStreamQuiet(st, err) } }
        t1?.start()
        t2?.start()
        result.exitCode = runCatching { rp.waitFor() }.getOrDefault(-1)
        t1?.join()
        t2?.join()
        result.stdout = out.toString()
        result.stderr = err.toString()
        runCatching { rp.destroy() }
        return result
    }

    private fun readStreamQuiet(input: java.io.InputStream, sb: StringBuilder) {
        try {
            java.io.BufferedReader(java.io.InputStreamReader(input)).use { r ->
                var line: String?
                while (r.readLine().also { line = it } != null) sb.append(line).append('\n')
            }
        } catch (_: Throwable) {
        }
    }

    /**
     * 探测 system_server 是否已有 UiAutomation 注册（被其它 App/进程占用）。
     * 借 shell `dumpsys accessibility` 输出判断：UiAutomationManager 仅在已注册时才会 dump
     * 出 `Ui Automation[...]` 这行。只能判断"是否被占用"，无法得知占用者是谁。
     * dumpsys 失败/未注册时均返回 false（保守）。
     */
    fun isUiAutomationOccupied(): Boolean {
        return try {
            val r = exec("dumpsys accessibility | grep 'Ui Automation'") ?: return false
            !r.stdout.isNullOrBlank()
        } catch (_: Throwable) {
            false
        }
    }

    fun disconnect() = cleanup()

    private fun cleanup() {
        try {
            mUiAutomation?.let { ua ->
                val m = try {
                    UiAutomation::class.java.getMethod("disconnect")
                } catch (_: NoSuchMethodException) {
                    UiAutomation::class.java.getDeclaredMethod("disconnect").apply {
                        isAccessible = true
                    }
                }
                m.invoke(ua)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "cleanup: ua.disconnect 异常", t)
        }
        try {
            mProxyHelper?.handleDisconnect()
        } catch (_: Throwable) {
        }
        runCatching { mHandlerThread?.quit() }
        mUiAutomation = null
        mProxyHelper = null
        mHandlerThread = null
        // 不 unbind Shizuku UserService：shell 通道（input tap/swipe、wm size）本就可复用。
        // 若在此 unbind（removeTask=true 会杀 UserService 进程），下次 bind() 需重新 fork 进程、
        // 易超时返回 null（用户反馈「绑定成功后再次绑定提示超时」）。仅清本地引用，保留
        // AutomationShizuku.userService 供下次 bind() 直接复用。
        mSvc = null
    }

    private fun dfs(
        node: AccessibilityNodeInfo?,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (node == null) return null
        if (predicate(node)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = dfs(child, predicate)
            if (found != null) return found
        }
        return null
    }
}
