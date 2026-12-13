package com.google.android.accessibility.ext.wcapi

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.android.accessibility.ext.BuildConfig
import com.android.accessibility.ext.R
import com.android.accessibility.ext.databinding.ZhiActivityXpqBinding
import com.google.android.accessibility.ext.activity.XpqBaseActivity
import com.google.android.accessibility.ext.utils.AliveUtils.toast
import com.google.android.accessibility.ext.utils.MMKVUtil
import com.google.android.accessibility.ext.utils.NotificationUtilXpq.copyToClipboard
import kotlin.math.hypot


/**
 *
 * 1.如果传 bindingInflater = ZhiActivityXpqBinding::inflate
 * 在initView()方法中可以用requireBinding() 也可以用 findviewbyid
 *
 * 2.如果传 layoutId = R.layout.zhi_activity_xpq
 *  在initView()方法中,只可以用 findviewbyid
 *
 *  3.如果走onCreate()方法,还是跟以前一样的用法 传什么都无所谓
 * */
class ZhiActivity : XpqBaseActivity<ZhiActivityXpqBinding>(
//    bindingInflater = ZhiActivityXpqBinding::inflate
//            ,
    layoutId = R.layout.zhi_activity_xpq
) {
    private var mZhiWay = 0
    // 系统栏安全区：胶囊拖动时要靠它们限制边界
    private var insetLeft = 0
    private var insetTop = 0
    private var insetRight = 0
    private var insetBottom = 0
    /** 正在被拖动的胶囊；非空时不响应 insets 变化，避免拖动中被拽走 */
    private var activeCapsule: View? = null
    private val binding: ZhiActivityXpqBinding by lazy { ZhiActivityXpqBinding.inflate(layoutInflater) }
    @SuppressLint("NewApi")
    public override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        // 宿主基类统一调用了 enableEdgeToEdge()，内容会画到状态栏 / 导航栏下面。
        // 这里用 insets 给内容让出安全区，padding 加在带背景的 zhi_bg 上，
        // 保证安全区的底色与页面背景一致（切到支付宝变蓝时也一起变）。
        val baseBottomPadding = binding.zhiBg.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            insetLeft = bars.left
            insetTop = bars.top
            insetRight = bars.right
            insetBottom = bars.bottom
            binding.zhiBg.setPadding(
                bars.left, bars.top, bars.right, bars.bottom + baseBottomPadding
            )
            // 首次分发 / 横竖屏切换时把胶囊重新夹回安全区，避免被拖到状态栏下面找不回来
            if (activeCapsule == null) {
                clampCapsule(binding.contactCapsule)
                clampCapsule(binding.priceCapsule)
            }
            insets
        }
        val config = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            intent.getSerializableExtra(BuildConfig.EXTRA_KEY_PAY_CONFIG, PayConfig::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getSerializableExtra(BuildConfig.EXTRA_KEY_PAY_CONFIG)
        }
//        val config = intent.getSerializableExtra(BuildConfig.EXTRA_KEY_PAY_CONFIG.restoreAllIllusion())
        config ?: throw IllegalStateException("Config Errol!!!")
        // 赞赏 / 付款决定用哪套文案（只有文案不同，布局与交互一致）；未传时默认赞赏，老调用方行为不变
        val zanshang = intent.getBooleanExtra(EXTRA_KEY_ZANSHANG, true)
        val weiTitle = if (zanshang) R.string.wei_zhi_title else R.string.wei_shou_title
        val aliTitle = if (zanshang) R.string.ali_zhi_title else R.string.ali_shou_title
        // 支付宝页说明与微信页同样式（三步截屏扫码），赞赏/付款两种模式共用
        val aliTipRes = R.string.ali_sao_tip
        val aliBtnRes = if (zanshang) R.string.ali_zhi_sao else R.string.ali_shou_sao
        binding.tip.setText(if (zanshang) R.string.act_switch else R.string.act_switch_shou)
        if (config is PayConfig) {
            binding.zhiBg.setOnClickListener {
                if (mZhiWay == 0) {
                    binding.zhiBg.setBackgroundResource(R.color.common_blue)
                    binding.zhiTitle.setText(aliTitle)
                    binding.zhiSummery.text = config.aliTip ?: getString(aliTipRes)
                    binding.qaImageView.setImageResource(config.aliQaImage)
                    binding.zhiBtn.text = config.aliSao ?: getString(aliBtnRes)
                    // 微信码 / 支付宝码互斥：切到哪边就只显示哪边的三张
                    binding.qaImageZanshang.visibility = View.GONE
                    binding.qaImageShoukuan.visibility = View.GONE
                    binding.qaImageAliZanshang.visibility = View.VISIBLE
                    binding.qaImageAliShoukuan.visibility = View.VISIBLE
                } else {
                    binding.zhiBg.setBackgroundResource(R.drawable.common_bg_xpq)
                    binding.zhiTitle.setText(weiTitle)
                    binding.zhiSummery.text = config.weChatTip ?: getString(R.string.wei_zhi_tip)
                    binding.qaImageView.setImageResource(config.weChatQaImage)
                    binding.zhiBtn.text = config.aliSao ?: getString(R.string.wei_zhi_sao)
                    binding.qaImageZanshang.visibility = View.VISIBLE
                    binding.qaImageShoukuan.visibility = View.VISIBLE
                    binding.qaImageAliZanshang.visibility = View.GONE
                    binding.qaImageAliShoukuan.visibility = View.GONE
                }
                mZhiWay = ++mZhiWay % 2
            }
            binding.zhiBtn.setOnClickListener {
                if (mZhiWay == 0) {
                    startWeZhi(binding.zhiBg)
                } else {
                    // 与微信页一致：先截图保存到相册，再唤起支付宝
                    startAliPay(binding.zhiBg, config.aliZhiKey)
                }
            }
            binding.zhiBg.setBackgroundResource(R.drawable.common_bg_xpq)
            binding.zhiTitle.setText(weiTitle)
            binding.zhiSummery.text = config.weChatTip ?: getString(R.string.wei_zhi_tip)
            binding.qaImageView.setImageResource(config.weChatQaImage)
            // 初始就是微信页，按钮文案与切回微信时保持一致（否则会显示上一屏的「去赞赏/去付款」）
            binding.zhiBtn.text = config.aliSao ?: getString(R.string.wei_zhi_sao)
            val animator = ObjectAnimator.ofFloat(binding.tip, "alpha", 0f, 0.66f, 1.0f, 0f)
            animator.duration = 2888
            animator.repeatCount = 6
            animator.interpolator = AccelerateDecelerateInterpolator()
            animator.repeatMode = ValueAnimator.REVERSE
            // 添加完整的动画监听器
            animator.addListener(object : android.animation.Animator.AnimatorListener {
                override fun onAnimationStart(animation: android.animation.Animator) {
                    // 动画开始时的处理
                }

                override fun onAnimationEnd(animation: android.animation.Animator) {
                    // 动画结束后重置透明度为1（完全不透明）
                    binding.tip.alpha = 1.0f
                }

                override fun onAnimationCancel(animation: android.animation.Animator) {
                    // 动画被取消时的处理
                }

                override fun onAnimationRepeat(animation: android.animation.Animator) {
                    // 动画重复时的处理
                }
            })
            animator.start()
            setupContactBubble(config)
            setupPriceBubble(
                plan = intent.getStringExtra(EXTRA_KEY_PRICE_PLAN) ?: PricePlan.TIMER_ALARM,
                zanshang = zanshang,
            )
        }
        // 布局完成后再按剩余空间放大二维码（见 applyAdaptiveQrSize）
        binding.root.post { applyAdaptiveQrSize() }
    }

    /**
     * 空间富余时把三张二维码等比放大并适当拉开间距；空间不足时保持基础尺寸，
     * 由外层 ScrollView 兜底滚动。
     *
     * 不用 layout_weight 的原因：ScrollView 在小屏用 UNSPECIFIED 测量，0dp+weight 会塌成 0；
     * 而在正常屏用 EXACTLY 测量，负的 delta 又会把二维码压小。运行时算一次最可控。
     */
    private fun applyAdaptiveQrSize() {
        val scroll = binding.root
        val viewportH = scroll.height
        if (viewportH <= 0) return

        val density = resources.displayMetrics.density
        val baseSize = (112 * density).toInt()
        val baseGap = (6 * density).toInt()
        val maxSize = (240 * density).toInt()
        val maxGapGrow = (26 * density).toInt()

        // 用「不限高」重新量一次，得到基础尺寸下的自然内容高度
        val widthSpec = View.MeasureSpec.makeMeasureSpec(
            (scroll.width - scroll.paddingLeft - scroll.paddingRight).coerceAtLeast(0),
            View.MeasureSpec.AT_MOST
        )
        binding.zhiBg.measure(widthSpec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val extra = viewportH - binding.zhiBg.measuredHeight
        if (extra <= 0) return

        // 微信、支付宝各自三张码（主码共用 qa_image_view），同尺寸一起调整，
        // 这样切换 tab 时观感完全一致
        val images = listOf(
            binding.qaImageView,
            binding.qaImageZanshang,
            binding.qaImageShoukuan,
            binding.qaImageAliZanshang,
            binding.qaImageAliShoukuan,
        )
        val gapGrow = minOf(extra / 8, maxGapGrow)
        // 同屏只有 3 张，所以按 3 平分；两张间距
        val sizeGrow = minOf((extra - 2 * gapGrow) / 3, maxSize - baseSize)
        if (sizeGrow <= 0) return

        val newSize = baseSize + sizeGrow
        images.forEach { iv ->
            iv.layoutParams = iv.layoutParams.apply {
                width = newSize
                height = newSize
            }
        }
        // 只拉开同屏相邻两张码之间的间距，第一张与标题的间距保持不变
        listOf(
            binding.qaImageZanshang,
            binding.qaImageShoukuan,
            binding.qaImageAliZanshang,
            binding.qaImageAliShoukuan,
        ).forEach { iv ->
            (iv.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.topMargin = baseGap + gapGrow
                iv.layoutParams = lp
            }
        }
    }

    // ---------------- 可拖动的悬浮胶囊（联系我们 / 会员价格） ----------------

    /**
     * 胶囊与气泡卡片都是 ScrollView 的兄弟节点：
     * 1. 不会跟着页面滚动；
     * 2. 不会被 startWeZhi / startAliPay 截进保存到相册的二维码图片里。
     */
    private fun setupContactBubble(config: PayConfig) {
        val wechatId = config.wechatId.trim()
        val qq = config.qq.trim()
        val official = config.officialAccount.trim()

        binding.contactWechat.apply {
            visibility = if (wechatId.isEmpty()) View.GONE else View.VISIBLE
            text = "微信：$wechatId"
            setOnClickListener { openWeChatContact(wechatId) }
        }
        binding.contactQq.apply {
            visibility = if (qq.isEmpty()) View.GONE else View.VISIBLE
            text = "QQ：$qq"
            setOnClickListener { openQqContact(qq) }
        }
        binding.contactOfficial.apply {
            visibility = if (official.isEmpty()) View.GONE else View.VISIBLE
            text = "公众号：$official"
            // 先复制公众号名称再走关注接口：接口失败时用户还能去微信搜索
            setOnClickListener {
                copyToClipboard(text = official, context = this@ZhiActivity)
                openWeChatToFollowInterface(getWCField[6].first.restoreAllIllusion())
            }
        }

        // 关闭按钮与再次点击胶囊一致：只收起卡片，胶囊本身保留
        binding.contactClose.setOnClickListener {
            toggleFloatingCard(binding.contactCapsule, binding.contactCard)
        }

        // tag 存基础文案，展开/收起时由 toggleFloatingCard 追加 ▾ / ▴
        binding.contactCapsule.tag = "联系我们"
        bindDraggableCapsule(
            capsule = binding.contactCapsule,
            card = binding.contactCard,
            keyX = KEY_CONTACT_X,
            keyY = KEY_CONTACT_Y,
            defaultYRatio = 0.62f,
            nudgeDelayMs = 600L,
        )
    }

    /**
     * 会员价格胶囊：价格行按 [plan] 动态生成，标题为「{plan}会员价格」。
     * 赞赏界面不展示该胶囊；传空串或未识别的方案时同样隐藏，避免弹出空卡片。
     */
    private fun setupPriceBubble(plan: String, zanshang: Boolean) {
        if (zanshang) {
            binding.priceCapsule.visibility = View.GONE
            binding.priceCard.visibility = View.GONE
            return
        }

        val prices = priceListFor(plan)
        if (prices.isEmpty()) {
            binding.priceCapsule.visibility = View.GONE
            binding.priceCard.visibility = View.GONE
            return
        }

        binding.priceTitle.text = "${plan.trim()}会员价格"

        val rows = binding.priceRows
        rows.removeAllViews()
        prices.forEach { price ->
            rows.addView(TextView(this).apply {
                text = price
                textSize = 14f
                setTextColor(0xFFE0E0E0.toInt())
                setPadding(0, dp(6), 0, dp(6))
            })
        }

        binding.priceClose.setOnClickListener {
            toggleFloatingCard(binding.priceCapsule, binding.priceCard)
        }
        binding.priceCapsule.tag = "会员价格"
        bindDraggableCapsule(
            capsule = binding.priceCapsule,
            card = binding.priceCard,
            keyX = KEY_PRICE_X,
            keyY = KEY_PRICE_Y,
            defaultYRatio = 0.45f,
            nudgeDelayMs = 1100L,
        )
    }

    /** 价格方案 -> 展示文案。键值由宿主通过 PayConfig.pricePlan 传入。 */
    private fun priceListFor(plan: String): List<String> = when (plan.trim()) {
        PricePlan.TIMER_ALARM -> listOf(
            "VIP：10 元 / 月",
            "VIP：110 元 / 年",
            "SVIP：20 元 / 月",
            "SVIP：220 元 / 年",
        )
        PricePlan.WXZL -> listOf(
            "VIP：6 元 / 月",
            "VIP：60 元 / 年",
            "SVIP：10 元 / 月",
            "SVIP：110 元 / 年",
        )
        PricePlan.QXZL -> listOf(
            "VIP：10 元 / 月",
            "SVIP：20 元 / 月",
        )
        PricePlan.QAZ -> listOf(
            "VIP：10 元 / 月",
            "VIP：110 元 / 年",
        )
        else -> emptyList()
    }

    /** 让胶囊可自由拖动、松手记住位置，点击则展开/收起对应卡片。 */
    private fun bindDraggableCapsule(
        capsule: View,
        card: View,
        keyX: String,
        keyY: String,
        defaultYRatio: Float,
        nudgeDelayMs: Long,
    ) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0f
        var startY = 0f
        var moved = false

        capsule.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = capsule.translationX
                    startY = capsule.translationY
                    moved = false
                    activeCapsule = capsule
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    // 超过 touchSlop 才算拖动，否则松手仍按点击处理
                    if (!moved && hypot(dx, dy) > touchSlop) moved = true
                    if (moved) {
                        capsule.translationX = startX + dx
                        capsule.translationY = startY + dy
                        clampCapsule(capsule)
                        if (card.visibility == View.VISIBLE) positionFloatingCard(capsule, card)
                    }
                    // 必须消费事件：否则会冒泡到 zhi_bg，拖动变成"点击切换微信/支付宝"
                    true
                }
                MotionEvent.ACTION_UP -> {
                    activeCapsule = null
                    if (moved) saveCapsulePosition(capsule, keyX, keyY)
                    else toggleFloatingCard(capsule, card)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    activeCapsule = null
                    true
                }
                else -> false
            }
        }

        // 首次布局完成后再定位：默认贴右边缘
        binding.root.post {
            val savedX = MMKVUtil.get(keyX, -1f)
            val savedY = MMKVUtil.get(keyY, -1f)
            if (savedX >= 0f && savedY >= 0f) {
                capsule.translationX = savedX * binding.root.width
                capsule.translationY = savedY * binding.root.height
            } else {
                capsule.translationX = maxCapsuleX(capsule).toFloat()
                capsule.translationY = (binding.root.height * defaultYRatio)
                    .coerceIn(minCapsuleY(capsule).toFloat(), maxCapsuleY(capsule).toFloat())
            }
            clampCapsule(capsule)
            // 首次进入轻微跳两下，提示"这里可以点"；只播一次，不循环
            nudgeCapsule(capsule, nudgeDelayMs)
        }
    }

    private fun toggleFloatingCard(capsule: View, card: View) {
        val expand = card.visibility != View.VISIBLE
        card.visibility = if (expand) View.VISIBLE else View.GONE
        if (expand) positionFloatingCard(capsule, card)
        // 箭头跟随展开状态：收起 ▾ / 展开 ▴
        val base = capsule.tag as? String
        if (base != null && capsule is TextView) {
            capsule.text = if (expand) "$base ▴" else "$base ▾"
        }
    }

    /** 胶囊轻微弹跳几次，仅作首次引导，不常驻循环。 */
    private fun nudgeCapsule(capsule: View, delayMs: Long) {
        capsule.postDelayed({
            if (!capsule.isAttachedToWindow || capsule.visibility != View.VISIBLE) return@postDelayed
            // 弹 4 下，振幅逐次衰减，最后回到 1
            val frames = floatArrayOf(
                1f, 1.12f, 0.95f, 1.06f, 0.97f, 1.08f, 0.96f, 1.04f, 1f
            )
            val scaleX = ObjectAnimator.ofFloat(capsule, View.SCALE_X, *frames)
            val scaleY = ObjectAnimator.ofFloat(capsule, View.SCALE_Y, *frames)
            AnimatorSet().apply {
                playTogether(scaleX, scaleY)
                duration = 3600
                interpolator = AccelerateDecelerateInterpolator()
                start()
            }
        }, delayMs)
    }

    /** 气泡卡片跟随胶囊：优先放下方，空间不够放上方；左右夹在安全区内。 */
    private fun positionFloatingCard(capsule: View, card: View) {
        val rootW = binding.root.width
        val rootH = binding.root.height
        if (rootW <= 0 || rootH <= 0) return

        val cardWidth = card.layoutParams.width.takeIf { it > 0 } ?: dp(236)
        card.measure(
            View.MeasureSpec.makeMeasureSpec(cardWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val cardHeight = card.measuredHeight
        val margin = dp(8)

        val maxCardX = (rootW - insetRight - cardWidth - margin)
            .coerceAtLeast(insetLeft + margin)
        val x = (capsule.translationX + capsule.width / 2f - cardWidth / 2f)
            .coerceIn((insetLeft + margin).toFloat(), maxCardX.toFloat())

        val below = capsule.translationY + capsule.height + margin
        val above = capsule.translationY - cardHeight - margin
        val y = if (below + cardHeight <= rootH - insetBottom - margin) below
        else above.coerceAtLeast((insetTop + margin).toFloat())

        card.translationX = x
        card.translationY = y
    }

    private fun clampCapsule(capsule: View?) {
        capsule ?: return
        if (capsule.width <= 0 || binding.root.width <= 0) return
        capsule.translationX = capsule.translationX
            .coerceIn(minCapsuleX(capsule).toFloat(), maxCapsuleX(capsule).toFloat())
        capsule.translationY = capsule.translationY
            .coerceIn(minCapsuleY(capsule).toFloat(), maxCapsuleY(capsule).toFloat())
    }

    private fun minCapsuleX(capsule: View) = insetLeft + dp(4)
    private fun maxCapsuleX(capsule: View) =
        (binding.root.width - insetRight - capsule.width - dp(4))
            .coerceAtLeast(minCapsuleX(capsule))

    private fun minCapsuleY(capsule: View) = insetTop + dp(4)
    private fun maxCapsuleY(capsule: View) =
        (binding.root.height - insetBottom - capsule.height - dp(4))
            .coerceAtLeast(minCapsuleY(capsule))

    /** 位置按屏幕比例存：换分辨率或横竖屏后仍能落到大致相同的位置。 */
    private fun saveCapsulePosition(capsule: View, keyX: String, keyY: String) {
        val w = binding.root.width
        val h = binding.root.height
        if (w <= 0 || h <= 0) return
        MMKVUtil.put(keyX, capsule.translationX / w)
        MMKVUtil.put(keyY, capsule.translationY / h)
    }

    /**
     * 微信号没有官方「加好友」深链，能做的只有：
     * 复制到剪贴板 + 拉起微信，让用户搜索添加。失败也不影响复制。
     */
    private fun openWeChatContact(id: String) {
        copyAndOpenWeChat(id, "微信号已复制，去微信搜索添加")
    }

    private fun copyAndOpenWeChat(text: String, openedHint: String) {
        copyToClipboard(text = text, context = this)
        val opened = runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("weixin://")))
        }.isSuccess
        toast(msg = if (opened) openedHint else "已复制：$text")
    }

    /**
     * QQ 先试 wpa 临时会话深链（对开通了临时会话的号有效），
     * 失败则退回到「复制号码 + 拉起 QQ」，由用户自行搜索。
     */
    private fun openQqContact(qq: String) {
        copyToClipboard(text = qq, context = this)
        val opened = runCatching {
            startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("mqqwpa://im/chat?chat_type=wpa&uin=$qq&version=1&src_type=web")
                )
            )
        }.isSuccess || runCatching {
            startActivity(
                packageManager.getLaunchIntentForPackage(QQ_PACKAGE) ?: error("QQ 未安装")
            )
        }.isSuccess
        toast(msg = if (opened) "QQ号已复制，去QQ搜索添加" else "QQ号已复制，请手动打开QQ搜索")
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val KEY_CONTACT_X = "zhi_contact_bubble_x"
        const val KEY_CONTACT_Y = "zhi_contact_bubble_y"
        const val KEY_PRICE_X = "zhi_price_bubble_x"
        const val KEY_PRICE_Y = "zhi_price_bubble_y"
        const val QQ_PACKAGE = "com.tencent.mobileqq"
    }

    override fun initView_Xpq() {
        
    }

    override fun initData_Xpq() {

    }
}