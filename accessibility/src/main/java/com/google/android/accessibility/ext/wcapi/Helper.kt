package com.google.android.accessibility.ext.wcapi
import android.annotation.SuppressLint
import android.content.Context
import androidx.annotation.DrawableRes
import com.android.accessibility.ext.R
import com.google.android.accessibility.ext.utils.MMKVConst.ALI_KEY

import java.io.Serializable
/**
 * weChat to scan
 */
fun Context.openWeChatScan() {
    go(goWeChatLauncherUI(), getString(R.string.wechat_is_not_installed))
}

/**
 * weChat to follow interface
 * @param originalId WeChat public article url attr, pls check wiki
 */
fun Context.openWeChatToFollowInterface(originalId: String) {
    goAndCash(goWeChatLauncherUI(originalId), getString(R.string.wechat_is_not_installed))
}

/**
 * aliPay scan
 */
@SuppressLint("NewApi")
fun Context.openAliPayScan() {
    goAndCash(goAliPayScan(), getString(R.string.open_failed))
}

/**
 * aliPay payment code
 */
@SuppressLint("NewApi")
fun Context.openAliPayBarCode() {
    goAndCash(goAliPayBarCode(), getString(R.string.open_failed))
}

/**
 * 会员价格方案标识，配合 [openDonate] 的 pricePlan 参数使用，避免宿主手写字符串写错。
 */
object PricePlan {
    /** 定时闹钟（默认）：VIP 10 元/月、VIP 110 元/年、SVIP 20 元/月、SVIP 220 元/年 */
    const val TIMER_ALARM = "定时闹钟"

    /** wxzl：VIP 6 元/月、VIP 60 元/年、SVIP 10 元/月、SVIP 110 元/年 */
    const val WXZL = "wxzl"

    /** qxzl：VIP 10 元/月、SVIP 20 元/月 */
    const val QXZL = "qxzl"

    /** qaz：VIP 10 元/月、VIP 110 元/年 */
    const val QAZ = "qaz"
}

/**
 * donate / receive
 *
 * @param config pay data
 * @param zanshang true = 赞赏界面（默认）；false = 付款界面
 * @param pricePlan 会员价格方案，取值见 [PricePlan]；
 *                  传空串或未识别的值时不显示「会员价格」悬浮胶囊。
 */
@JvmOverloads
fun Context.openDonate(
    config: PayConfig,
    zanshang: Boolean = true,
    pricePlan: String = PricePlan.TIMER_ALARM,
) {
    goAndCash(
        payIntent(this, config, zanshang, pricePlan),
        getString(if (zanshang) R.string.open_donation_failed else R.string.open_receipt_failed)
    )
}

/**
 * donate data
 */
data class PayConfig(
    val aliZhiKey: String = ALI_KEY,
    @DrawableRes val aliQaImage: Int = R.drawable.ic_zhifubao_xpq,
    @DrawableRes val weChatQaImage: Int = R.drawable.ic_weixin_xpq,
    val weChatTip: String? = null,
    val aliTip: String? = null,
    val aliSao: String? = null,
    /** 「联系我们」卡片里的微信号；传空串则不显示该行 */
    val wechatId: String = "L776366664",
    /** 「联系我们」卡片里的 QQ 号；传空串则不显示该行 */
    val qq: String = "757287563",
    /** 「联系我们」卡片里的微信公众号名称；传空串则不显示该行 */
    val officialAccount: String = "秒启动App"
): Serializable