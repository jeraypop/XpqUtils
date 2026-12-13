package com.google.android.accessibility.ext.utils

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.fragment.app.FragmentActivity
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.android.accessibility.ext.R
import com.google.android.accessibility.ext.utils.LibCtxProvider.Companion.appContext
import com.google.android.accessibility.ext.utils.NotificationUtilXpq.copyToClipboard
import com.google.android.accessibility.ext.utils.NumberPickerDialog.dp
import com.google.android.accessibility.ext.wcapi.PayConfig
import com.google.android.accessibility.ext.wcapi.PricePlan
import com.google.android.accessibility.ext.wcapi.openDonate

/**
 * Company    : 
 * Author     : Lucas     联系WX:780203920
 * Date       : 2025/8/22  19:12
 * Description:This is ActivityUtils
 */
object ActivityUtils {

    fun startActivityForResult(activity: ComponentActivity) {
        val filePickerLauncher = activity.registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val data: Intent? = result.data
                //=============获取文件的真实路径======================
                // dealData(data)
                //=============获取文件的真实路径======================
            }
        }

        // 使用 launcher 启动文件选择器
        val intent = Intent(Intent.ACTION_GET_CONTENT)
        intent.type = "*/*"
        filePickerLauncher.launch(intent)
    }

    @SuppressLint("UnsafeOptInUsageError")
    @JvmStatic
    fun showVideoDialog(activity: Activity,videoUrl: String) {
        // 创建 Dialog 视图
        val dialogView = activity.layoutInflater.inflate(R.layout.dialog_video_player, null)
        val playerView = dialogView.findViewById<PlayerView>(R.id.playerView)

        // 创建播放器
        val player = ExoPlayer.Builder(activity).build()
        playerView.player = player
        player.setMediaItem(MediaItem.fromUri(Uri.parse(videoUrl)))
        player.prepare()
        player.playWhenReady = true

        //playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM

        // 构建对话框
        val dialog = AlertDialog.Builder(activity)
            .setView(dialogView)
            .setCancelable(true)
            .create()

        dialog.show()

        // 关闭时释放资源
        dialog.setOnDismissListener {
            player.release()
        }
    }
    /**
     * 获取特定包名应用的版本名称
     * */
    @JvmOverloads
    @JvmStatic
    fun getAppVersionName(context: Context = appContext, packageName: String = MMKVConst.XPQ_WX_PKG): String? {
        return try {
            val pm = context.packageManager
            val info = pm.getPackageInfo(packageName, 0)
            info.versionName  // 例如 "8.9.5"
        } catch (e: PackageManager.NameNotFoundException) {
            null  // 应用未安装
        }
    }
    /**
     * 获取特定包名应用的版本号
     * */
    @JvmOverloads
    @JvmStatic
    fun getAppVersionCode(context: Context = appContext, packageName: String = MMKVConst.XPQ_WX_PKG): Long {
        return try {
            val pm = context.packageManager
            val info = pm.getPackageInfo(packageName, 0)
            var versionCode = -1L

            // ① 优先尝试旧字段 versionCode
            try {
                @Suppress("DEPRECATION")
                versionCode = info.versionCode.toLong()
            } catch (_: Throwable) {
                // 某些 ROM 可能已删除旧字段
            }

            // ② 如果没取到，再尝试新版 API
            if (versionCode <= 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    versionCode = info.longVersionCode
                } catch (_: Throwable) {
                }
            }

            versionCode
        } catch (_: PackageManager.NameNotFoundException) {
            -1L
        }
    }


    @JvmStatic
    @JvmOverloads
    fun showWebViewDialog(activity: Context,url: String) {
        if (activity is FragmentActivity || activity is AppCompatActivity){
            val webFragment = WebDialogFragment.newInstance(url,true)
            webFragment.show(activity.supportFragmentManager, "web_dialog")
            webFragment.toggleDesktopMode()
        }else{
            // 如果不是，提示错误或使用其他方式
            AliveUtils.toast(msg = "网址已复制,请通过系统浏览器打开")
            copyToClipboard(url)
        }

    }



    @JvmStatic
    @JvmOverloads
    fun showKaWangDialog(activity: Context,xiaopu: String,weifk: String,isDan: Boolean = true, pricePlan: String = PricePlan.TIMER_ALARM) {

        //if (true)return //这些狗卡网，太坑，爱跑路
        fun tiaoZhuan(url: String) {
            copyToClipboard(url)
            AliveUtils.toast(msg = "网址已复制,可手动在浏览器打开")
            if (KeyguardUnLock.getSystemWeb()){
                try {
                    val intent = Intent().apply {
                        action = Intent.ACTION_VIEW
                        data = Uri.parse(url)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    activity.startActivity(intent)
                } catch (e: Exception) {
                    AliveUtils.toast(msg = "无法打开链接")
                }
            }else{
                //
                if (activity is FragmentActivity || activity is AppCompatActivity){
                    val webFragment = WebDialogFragment.newInstance(url)
                    webFragment.show(activity.supportFragmentManager, "web_dialog")
                    webFragment.toggleDesktopMode()
                }else{
                    // 如果不是，提示错误或使用其他方式
                    AliveUtils.toast(msg = "请通过系统浏览器打开")
                }

            }

        }
        val tip = if (isDan){""}else{"\n类似于用充值卡给手机号码充话费的模式:\n首先在本软件主界面点击左上角齿轮图标,注册一个账号(注册账号免费,未充值的账号可永久使用基础版免费功能),然后通过下面的两个入口去购买充值卡给账号充值会员可用时间\n"}

        val s1 = "PS:请确保基础版免费功能在你手机上可用,再开通会员,如果免费版在你手机上用不了(原因:可能是你设置不对,也可能是你用的本软件版本太旧),就先不要购买会员，去升级最新版本\n" + tip

        val s2 = "入口1和入口2(是第三方发卡网,这些卡网不稳定可能会打不开，也会收取手续费)均可购买会员(卡密)(查询订单)\n"

        val s2_1 = "入口3 人工发卡(直连客服，支持微信，支付宝付款，没有第三方卡网收取手续费，所以价格最低)"

        val s3 = "\n如果点击入口后,无法自动跳转打开浏览器,有2种方法解决:\n" +
                "❶.如果无法自动跳转到浏览器,请先找到【应用信息->权限管理->链式启动管理->允许本软件启动其它应用】\n" +
                "❷.可手动打开浏览器,然后粘贴网址(点击下面入口会自动复制)并打开"

        val root = ScrollView(activity)

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
        }

        val messageView1 = TextView(activity).apply {
            text = s1
            textSize = 14f
            setTextColor(Color.RED)
        }
        val messageView2 = TextView(activity).apply {
            text = s2
            textSize = 14f
            setTextColor(Color.BLUE)
        }
        val messageView2_1 = TextView(activity).apply {
            text = s2_1
            textSize = 14f
            setTextColor(Color.RED)
        }
        val messageView3 = TextView(activity).apply {
            text = s3
            textSize = 14f
        }
        val systemWeb = KeyguardUnLock.getSystemWeb()
        val switch = SwitchCompat(activity).apply {
            text = "通过系统浏览器打开"
            textSize = 14f
            showText = true
            textOn = "是"
            textOff = "否"
            setPadding(0, dp(context, 8), 0, dp(context, 8))
            //某些设备在 isChecked = xxx 时可能触发监听 初始化状态（防止误触发）
            setOnCheckedChangeListener(null)
            // 读取已保存状态
            isChecked = systemWeb

            // ★ 关键：切换即保存
            setOnCheckedChangeListener { _, isChecked ->
                messageView3.visibility = if (isChecked) View.VISIBLE else View.GONE
                KeyguardUnLock.setSystemWeb(isChecked)
            }
        }

        messageView3.visibility =
            if (systemWeb) View.VISIBLE else View.GONE

        content.addView(messageView1)
        content.addView(messageView2)
        content.addView(messageView2_1)
        content.addView(messageView3)
        content.addView(switch)
        root.addView(content)

        AlertDialog.Builder(activity)
            .setTitle("会员(卡密)购买入口")
            .setView(root)
            .setPositiveButton("入口1 小铺发卡") { _, _ ->
                if (switch.isChecked) {
                    // 保存状态
                }
                tiaoZhuan(xiaopu)
            }
            .setNegativeButton("入口2 微发卡网") { _, _ ->
                tiaoZhuan(weifk)
            }
            //待定
            .setNeutralButton("入口3 人工发卡(价格最低)") { _, _ ->
                //tiaoZhuan(weifk)
                activity.openDonate(
                    PayConfig(), zanshang = false,pricePlan = pricePlan
                //PayConfig(
                //    "fkx11204qu3e298yblfpx51",
                //    R.mipmap.alipay, R.mipmap.wechat
                //)
                )
            }
            .show()





    }

    // 创建带图片的对话框
    @JvmStatic
    @JvmOverloads
    fun showPicDialog(
        context: Context,
        title: String,
        message: String,
        imageResource: Int,
        onConfirm: () -> Unit,
        onCancel: () -> Unit
    ) {
        // 创建外部ScrollView来支持滚动
        val scrollView = ScrollView(context).apply {
            isFillViewport = true  // 让内容填充视口
        }

        // 创建自定义布局包含图片和文字
        val customLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 20), dp(context, 20), dp(context, 20), dp(context, 20))
        }

        // 添加图片
        val imageView = ImageView(context).apply {
            setImageResource(imageResource)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER
                setMargins(0, 0, 0, dp(context, 16))
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            maxWidth = context.resources.displayMetrics.widthPixels
        }
        customLayout.addView(imageView)

        // 添加说明文字
        val messageText = TextView(context).apply {
            text = message
            textSize = 14f
            setTextColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        customLayout.addView(messageText)

        // 将自定义布局添加到ScrollView中
        scrollView.addView(customLayout)

        // 创建带滚动功能的对话框
        AlertDialog.Builder(context)
            .setTitle(title)
            .setView(scrollView)
            .setPositiveButton("去设置") { _, _ ->
                onConfirm()
            }
            .setNegativeButton("取消") { _, _ ->
                onCancel()
            }
            .show()
    }



}