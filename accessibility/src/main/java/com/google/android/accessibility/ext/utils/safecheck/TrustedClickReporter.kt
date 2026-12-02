package com.google.android.accessibility.ext.utils.safecheck

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.android.accessibility.ext.acc.XpqAcc
import com.google.android.accessibility.ext.utils.LibCtxProvider.Companion.appContext

/**
 * 可信点击上报：点击前向目标 App 发一条广播，AdKit 收到后在有效期内放行注入点击。
 *
 * 背景：无障碍注入的点击在目标进程里没有调用方身份（调用栈只有系统输入分发），
 * 只能由点击方主动报备。两个库各自归入自己的宿主，宿主不需要写任何代码。
 *
 * 说明：宿主签名各不相同，这里不做签名校验（AdKit 侧同样不校验），
 * 属于「可用性优先」的选择。
 */
object TrustedClickReporter {

    /** 与 AdKit 的 TrustedClickRegistry.ACTION 保持一致 */
    private const val ACTION = "com.jeraypop.adkit.action.TRUSTED_CLICK"

    private const val EXTRA_TTL = "ttl"

    /** 与 AdKit 侧一致：5 秒窗口 */
    private const val TTL_MS = 5_000L

    private const val TAG = "XpqUtils"

    /**
     * 发一次可信点击上报。
     *
     * @param context 优先用调用方自己的 Context，拿不到就退回库里的 appContext
     */
    @JvmStatic
    @JvmOverloads
    fun report(context: Context? = null) {
        val ctx = context ?: runCatching { appContext }.getOrNull() ?: return
        runCatching {
            val intent = Intent(ACTION).putExtra(EXTRA_TTL, TTL_MS)
            // 只发给当前前台应用；拿不到包名时不指定（由系统分发给所有已注册宿主）
            val pkg = runCatching { XpqAcc.rootInActiveWindow()?.packageName?.toString() }.getOrNull()
            if (!pkg.isNullOrBlank()) intent.setPackage(pkg)
            ctx.sendBroadcast(intent)
            Log.d(TAG, "可信点击上报 pkg=$pkg")
        }.onFailure { Log.w(TAG, "可信点击上报失败：${it.message}") }
    }
}
