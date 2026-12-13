package com.google.android.accessibility.ext.utils

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log

/**
 * 微信跳转门面：打开公众号文章、拉起自家小程序。
 *
 * 小程序走**明文 URL Scheme**（微信自 2023-12-19 起支持自行拼接，无需调用平台接口）：
 * ```
 * weixin://dl/business/?appid=APPID&path=PATH&query=QUERY&env_version=release
 * ```
 * 选它而不是另外两条路的原因：
 * 1. 加密 Scheme / URL Link 的 `is_expire` 已被微信实质废除，最长只有 30 天，写死在代码里必然过期；
 * 2. OpenSDK 的 `WXLaunchMiniProgram` 要求移动应用在开放平台通过审核，**未上架的包每天只能跳 100 次**，
 *    且每个 flavor 的包名 + 签名都要单独注册一个应用；
 * 3. 明文 Scheme **没有有效期**、不受每天 50 万次生成量限制，只受小程序每天 300 万次打开上限。
 *
 * 前提（缺一个微信就只提示「对不起，当前页面无法访问」）：
 * 1. 在小程序后台「**左下角账号 → 账号设置 → 基本设置 → 隐私与安全 → 明文 Scheme 拉起此小程序**」
 *    里声明 [MINI_APP_PATH] 对应的页面 —— 入口不在左侧一级菜单的「设置」里；
 * 2. 声明的页面必须存在于**已发布版本**，且路径不可携带 query；
 * 3. **仅非个人主体小程序开放**（官方文档「开放范围」），个人主体根本没有这个入口。
 *
 * 包可见性已由库清单 `accessibility/src/main/AndroidManifest.xml` 的 `<queries>` 覆盖
 * （`com.tencent.mm` 已声明），Android 11+ 能正常解析到微信，宿主无需再改清单。
 *
 * **公众号文章的边界（实测 微信 8.0.76）**：微信已经不再注册 `http/https` 的 VIEW filter，
 * 所以外部 App 无法把文章「交给微信打开」，`ACTION_VIEW` 只会落到系统浏览器。
 * 也没有任何官方接口能直接关注公众号或进公众号主页。原文仍只能在浏览器里看。
 */
object WeChatJump {

    private const val TAG = "WeChatJump"

    /** 微信包名 */
    const val WX_PACKAGE: String = "com.tencent.mm"

    /** 公众号文章（需长期有效，文章被删除或账号迁移会失效） */
    const val MP_ARTICLE_URL: String = "https://mp.weixin.qq.com/s/woViYTifRtvTDLAV9ss1mg"

    /** 小程序 AppID */
    const val MINI_APP_ID: String = "wxf040278714a4d22f"

    /**
     * 小程序页面路径。小程序的页面没有后缀，`pages/index/index.html` 这种写法微信解析不到，
     * 传进来会被 [normalizePagePath] 去掉 `.html`；后台声明页面时也请填 `pages/index/index`。
     */
    const val MINI_APP_PATH: String = "pages/index/index"

    /**
     * 小程序名称，用于「去微信里打开」的引导文案和一键复制。
     * 留空时提示框退化为「请打开微信搜索小程序名称」，也不会显示复制按钮。
     */
    const val MINI_APP_NAME: String = ""

    /** release / trial / develop，分别对应正式版、体验版、开发版 */
    const val ENV_RELEASE: String = "release"

    /**
     * 是否可以直接用明文 Scheme 拉起小程序。
     *
     * 当前小程序是**个人主体**：后台没有「明文 Scheme 拉起此小程序」入口（官方开放范围仅限
     * 非个人主体），明文与加密 Scheme 都建不起来，只能引导用户去微信里打开（[showOpenGuide]）。
     * 转为企业主体并在后台声明页面后，把这里改成 true 即可，宿主调用处一行都不用动。
     */
    @JvmField
    var DIRECT_SCHEME_ENABLED: Boolean = false

    // ==================== 公众号文章 ====================

    /**
     * 用库内默认文章链接打开公众号文章。必须在 [LibCtxProvider] 初始化之后调用。
     *
     * @return true 表示已成功发起跳转
     */
    @JvmStatic
    fun openArticle(): Boolean = openArticle(null, MP_ARTICLE_URL, true)

    /**
     * 打开公众号文章（落在系统浏览器，不会进微信）。
     *
     * 微信 8.0.x 已不再注册 `http/https` 的 VIEW filter，硬指定包名只会解析失败；
     * 这里先查它到底能不能接（老版本微信可以），能接就优先微信，否则交给系统默认浏览器。
     * 必须在主线程或任意有 UI 的线程调用 —— `startActivity` 需要 context 可用。
     *
     * 注意：只能「打开文章」，微信没有任何官方接口能直接关注公众号或进公众号主页。
     */
    @JvmStatic
    @JvmOverloads
    @Suppress("DEPRECATION")
    fun openArticle(
        context: Context?,
        url: String = MP_ARTICLE_URL,
        showToast: Boolean = true
    ): Boolean {
        val ctx = resolveContext(context) ?: return false
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        val toWx = Intent(view).setPackage(WX_PACKAGE)
        val wxHandles = runCatching {
            ctx.packageManager.queryIntentActivities(toWx, 0).isNotEmpty()
        }.getOrDefault(false)
        if (wxHandles && launch(ctx, toWx)) return true
        if (launch(ctx, view)) return true
        if (showToast) AliveUtils.toast(ctx, "打开失败，请稍后重试")
        return false
    }

    // ==================== 小程序 ====================

    /** 用库内默认参数拉起小程序。必须在 [LibCtxProvider] 初始化之后调用。 */
    @JvmStatic
    fun openMiniProgram(): Boolean = openMiniProgram(null, MINI_APP_ID, MINI_APP_PATH, "", true)

    /**
     * 通过明文 URL Scheme 拉起小程序。
     *
     * @param appId     小程序 AppID
     * @param path      页面路径，允许带前导 `/` 或 `.html` 后缀，内部会规范化
     * @param query     页面参数，如 `id=1&from=app`，可带前导 `?`
     * @param showToast 失败时是否给出提示
     */
    @JvmStatic
    @JvmOverloads
    fun openMiniProgram(
        context: Context?,
        appId: String = MINI_APP_ID,
        path: String = MINI_APP_PATH,
        query: String = "",
        showToast: Boolean = true
    ): Boolean {
        val ctx = resolveContext(context) ?: return false
        if (!isWeChatInstalled(ctx)) {
            if (showToast) AliveUtils.toast(ctx, "未检测到微信，请先安装微信")
            return false
        }
        val scheme = buildMiniProgramScheme(appId, path, query)
        Log.i(TAG, "拉起小程序: $scheme")
        if (launch(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(scheme)))) return true
        if (showToast) AliveUtils.toast(ctx, "打开小程序失败，请稍后重试")
        return false
    }

    /** 拼出明文 Scheme，便于外部复用（例如写进二维码或服务端下发） */
    @JvmStatic
    @JvmOverloads
    fun buildMiniProgramScheme(
        appId: String = MINI_APP_ID,
        path: String = MINI_APP_PATH,
        query: String = "",
        envVersion: String = ENV_RELEASE
    ): String {
        val page = normalizePagePath(path)
        val sb = StringBuilder("weixin://dl/business/?appid=").append(appId)
        // path 里的 `/` 必须保留：Uri.encode 全量编码会把 "/" 变成 %2F，微信识别不到页面
        if (page.isNotEmpty()) sb.append("&path=").append(Uri.encode(page, "/"))
        val q = query.trim().removePrefix("?")
        if (q.isNotEmpty()) sb.append("&query=").append(Uri.encode(q))
        sb.append("&env_version=").append(envVersion)
        return sb.toString()
    }

    /** 微信是否已安装（库清单已声明 com.tencent.mm 的包可见性，Android 11+ 也能查到） */
    @JvmStatic
    @JvmOverloads
    @Suppress("DEPRECATION")
    fun isWeChatInstalled(context: Context? = null): Boolean {
        val ctx = resolveContext(context) ?: return false
        return runCatching {
            ctx.packageManager.getPackageInfo(WX_PACKAGE, 0)
            true
        }.getOrDefault(false)
    }

    // ==================== 入口（宿主只需要调这一个） ====================

    /**
     * 打开小程序的统一入口：能直跳就直跳，不能就弹引导。
     *
     * 宿主只调它，[DIRECT_SCHEME_ENABLED] 的取值决定走哪条 —— 将来主体变更完成、
     * 后台声明好页面，把那个常量改成 true 就自动切回直接拉起，这里和宿主都不用改。
     */
    @JvmStatic
    @JvmOverloads
    fun openMiniProgramSmart(
        context: Context?,
        name: String = MINI_APP_NAME,
        appId: String = MINI_APP_ID,
        path: String = MINI_APP_PATH,
        query: String = "",
        showToast: Boolean = true
    ): Boolean {
        val ctx = resolveContext(context) ?: return false
        if (DIRECT_SCHEME_ENABLED) return openMiniProgram(ctx, appId, path, query, showToast)
        return showOpenGuide(ctx, name)
    }

    /**
     * 弹窗引导用户去微信里打开小程序：一键复制名称并打开微信，用户粘贴到搜索框即可。
     *
     * 之所以不做成自动跳转：微信不允许外部应用打开小程序，个人主体连 Scheme 都没有，
     * 强行拼链接只会得到「当前页面无法访问」。这里是唯一不依赖资质、也不会失败得莫名其妙的做法。
     *
     * @return true 表示弹窗已展示（没有可用界面时退化为 toast）
     */
    @JvmStatic
    @JvmOverloads
    fun showOpenGuide(context: Context?, name: String = MINI_APP_NAME): Boolean {
        val ctx = resolveContext(context) ?: return false
        val hasName = name.isNotBlank()
        if (ctx !is Activity || ctx.isFinishing || ctx.isDestroyed) {
            // 没有可用的界面（例如在 Service / 后台触发）：给一句能照做的提示，不硬弹窗
            AliveUtils.toast(
                ctx,
                if (hasName) "请在微信中搜索「$name」打开小程序" else "请打开微信，搜索小程序名称进入"
            )
            return false
        }
        val message = if (hasName) {
            "微信不允许其他应用直接打开小程序。\n\n" +
                    "点下面的按钮，会把小程序名称复制好，并帮你打开微信。\n" +
                    "在微信顶部搜索框长按粘贴，搜到的第一个小程序就是它。"
        } else {
            "微信不允许其他应用直接打开小程序。\n\n" +
                    "请打开微信，在顶部搜索框搜索小程序名称进入。"
        }
        val dialog = AlertDialog.Builder(ctx, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
            .setTitle("在微信里打开小程序")
            .setMessage(message)
            .setPositiveButton(if (hasName) "复制并打开微信" else "打开微信") { _, _ ->
                val copied = hasName && copyText(ctx, name)
                val opened = launchWeChat(ctx)
                if (copied) {
                    AliveUtils.toast(ctx, "名称已复制，粘贴到微信搜索框即可")
                } else if (!opened) {
                    AliveUtils.toast(ctx, "未检测到微信，请先安装微信")
                }
            }
            .setNegativeButton("取消", null)
            .create()
        // 弹窗按钮文字色显式指定，避免某些机型主题下是白字看不见
        dialog.setOnShowListener {
            runCatching {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(0xFF212121.toInt())
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(0xFF757575.toInt())
            }
        }
        return runCatching {
            dialog.show()
            true
        }.getOrElse { t ->
            Log.w(TAG, "引导弹窗展示失败", t)
            false
        }
    }

    // ==================== 内部实现 ====================

    /**
     * 只做两件事：去空白、去 `.html` 后缀（小程序页面没有后缀，带了必然找不到页面）。
     *
     * **不动前导 `/`**：微信按后台声明的 path 匹配，官方文档只要求「已发布版本存在的页面、
     * 不可携带 query」，没有规定斜杠，社区里两种写法都有成功案例。保留调用方传入的原样，
     * 才能和后台的声明完全一致，不做没有依据的变换。
     */
    private fun normalizePagePath(path: String): String {
        val p = path.trim()
        return if (p.endsWith(".html")) p.removeSuffix(".html") else p
    }

    /** 非 Activity 的 Context 必须带 NEW_TASK，否则直接抛异常 */
    private fun launch(ctx: Context, intent: Intent): Boolean {
        val i = Intent(intent)
        if (ctx !is Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            ctx.startActivity(i)
            true
        }.getOrElse { t ->
            Log.w(TAG, "startActivity 失败: ${i.data}", t)
            false
        }
    }

    /** 复制文本到剪贴板；失败静默返回 false（部分系统限制了后台读剪贴板） */
    private fun copyText(ctx: Context, text: String): Boolean = runCatching {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return false
        cm.setPrimaryClip(ClipData.newPlainText("小程序名称", text))
        true
    }.getOrDefault(false)

    /** 打开微信主界面（不是某个页面），让用户自己粘贴搜索 */
    private fun launchWeChat(ctx: Context): Boolean {
        val intent = runCatching {
            ctx.packageManager.getLaunchIntentForPackage(WX_PACKAGE)
        }.getOrNull() ?: return false
        if (ctx !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            ctx.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    /** 默认参数兜底 appContext；未初始化时不抛异常，安静返回 null */
    private fun resolveContext(context: Context?): Context? =
        context ?: runCatching { LibCtxProvider.appContext }.getOrNull()
}
