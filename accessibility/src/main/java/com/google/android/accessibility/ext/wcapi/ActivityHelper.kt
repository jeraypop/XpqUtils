package com.google.android.accessibility.ext.wcapi

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.view.View
import android.widget.Toast
import com.android.accessibility.ext.R
import com.google.android.accessibility.ext.donate.ScreenshotHelper
import com.google.android.accessibility.ext.utils.AliveUtils.toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
internal fun Activity.goAliPayClient(urlCode: String) {
    // 先尝试 urlCode 深链；解析失败（urlCode 非法）或没有应用能处理该 Intent 时，
    // 退回支付宝扫一扫，让用户手动扫码，避免整个流程直接断掉。
    val launched = try {
        startActivity(goAliPay(urlCode))
        true
    } catch (e: ActivityNotFoundException) {
        // 深链本身没问题，只是设备上没有能处理它的应用（通常是没装支付宝）
        toast(msg = getString(R.string.alipay_is_not_installed))
        false
    } catch (e: Exception) {
        false
    }
    if (launched) return
    // 扫一扫也打不开时，明确提示用户自己手动去开支付宝
    if (!tryOpenAliPayScan()) {
        toast(msg = getString(R.string.open_alipay_manually))
    }
}

/** 尝试拉起支付宝扫一扫；只返回是否成功发起，失败交给调用方决定提示什么。 */
private fun Activity.tryOpenAliPayScan(): Boolean = try {
    startActivity(
        goAliPayScan().apply {
            action = Intent.ACTION_VIEW
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
    )
    true
} catch (e: Exception) {
    false
}


@SuppressLint("NewApi")
internal fun Activity.startWeZhi(targetView: View) {
    CoroutineScope(Dispatchers.Main).launch {
        // 在后台线程中执行截图操作
        withContext(Dispatchers.IO) {
            val fileName = "screenshot_" + System.currentTimeMillis() + ".png"
            ScreenshotHelper.captureAndSaveToGallery(this@startWeZhi, targetView, fileName)
        }

        // 回到主线程执行UI操作；和支付宝页一致：扫一扫打不开就提示手动打开微信
        if (tryOpenWeChatScan()) {
            toast(msg = "在相册中选择二维码扫描")
        } else {
            toast(msg = getString(R.string.open_wechat_manually))
        }
    }
}

/** 尝试拉起微信扫一扫；只返回是否成功发起，失败交给调用方决定提示什么。 */
private fun Activity.tryOpenWeChatScan(): Boolean = try {
    startActivity(
        goWeChatLauncherUI().apply {
            action = Intent.ACTION_VIEW
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
    )
    true
} catch (e: ActivityNotFoundException) {
    // 深链本身没问题，只是设备上没有能处理它的应用（通常是没装微信）
    toast(msg = getString(R.string.wechat_is_not_installed))
    false
} catch (e: Exception) {
    false
}

/**
 * 支付宝页：与微信页保持一致——先把当前页面（三张二维码）截图存相册，再唤起支付宝。
 */
@SuppressLint("NewApi")
internal fun Activity.startAliPay(targetView: View, urlCode: String) {
    CoroutineScope(Dispatchers.Main).launch {
        withContext(Dispatchers.IO) {
            val fileName = "screenshot_" + System.currentTimeMillis() + ".png"
            ScreenshotHelper.captureAndSaveToGallery(this@startAliPay, targetView, fileName)
        }

        goAliPayClient(urlCode)
    }
}