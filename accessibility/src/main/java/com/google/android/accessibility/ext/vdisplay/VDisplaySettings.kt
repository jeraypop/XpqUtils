package com.google.android.accessibility.ext.vdisplay

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.accessibility.ext.utils.ActivityUtils
import com.google.android.accessibility.ext.utils.safecheck.OverlayPermissionHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 虚拟屏设置：总开关 + 锁屏时是否解锁主屏 + 是否显示预览。
 *
 * - 启用虚拟屏：任务是否在副屏执行；
 * - 解锁主屏：开启时锁屏任务先亮屏/解锁主屏（之后走剪贴板粘贴）；
 *   关闭时保持锁屏执行（锁屏下的文本输入走节点 ACTION_SET_TEXT）；
 * - 显示虚拟屏预览：任务运行时右上角是否显示副屏实时画面。
 */
object VDisplaySettings {
    private const val PREFS = "xpq_vdisplay"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_UNLOCK = "unlock"
    private const val KEY_PREVIEW = "preview"
    private const val KEY_DUAL = "dual"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    fun shouldUnlock(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_UNLOCK, true)

    fun isPreviewEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_PREVIEW, true)

    /** 是否启动分身版应用；默认 false，即启动主应用版本。 */
    fun isDualEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_DUAL, false)

    private fun enabledText(enabled: Boolean): String =
        if (enabled) "开启后任务在副屏默默执行，不影响操作设备"
        else "任务在主屏执行，在此期间操作设备会打断任务"

    private fun unlockText(unlocked: Boolean): String =
        if (unlocked) "需要解锁设备后才会执行任务，已开启"
        else "锁屏下就能执行任务，但被检测到几率大一点，推荐开启"

    private fun previewText(preview: Boolean): String =
        if (preview) "已显示预览窗：可拖动调整位置/大小，任务运行时显示副屏实时画面"
        else "任务默默地在虚拟屏执行，关闭不影响执行"

    private fun dualText(dual: Boolean): String =
        if (dual) "启动应用的分身版"
        else "启动应用的主版本"

    private fun subtitle(context: Context, text: String) = TextView(context).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(0xFF666666.toInt())
        setPadding(0, (2 * context.resources.displayMetrics.density).toInt(), 0, 0)
    }

    /** 一行设置：左侧「主标题 + 副标题」，右侧开关。 */
    private fun row(context: Context, title: String, subtitleView: TextView, switch: Switch): LinearLayout {
        val dp = context.resources.displayMetrics.density
        val left = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        left.addView(TextView(context).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(0xFF000000.toInt())
            setTypeface(typeface, Typeface.BOLD)
        })
        left.addView(subtitleView)
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (10 * dp).toInt(), 0, (10 * dp).toInt())
            addView(left)
            addView(switch)
        }
    }

    private const val PREVIEW_VIDEO_URL =
        "https://raw.githubusercontent.com/miaoqidong/sendMsg/main/xuni.mp4"
    private const val PREVIEW_VIDEO_URL_BACKUP =
        "https://gitlab.com/mytiper/send/-/raw/master/public/xuni.mp4"
    private const val VIDEO_CACHE_DIR = "xpq_preview_video"
    private const val VIDEO_CHECK_TIMEOUT_MS = 3_000
    private const val VIDEO_DOWNLOAD_TIMEOUT_MS = 15_000
    private const val VIDEO_TTL_MS = 24L * 60 * 60 * 1000

    @Volatile
    private var videoPreparing = false

    /**
     * 任意远程视频（虚拟屏演示视频 / 模式选择视频教程等）的统一播放入口，
     * 与虚拟屏演示视频同一套逻辑：首次下载到 `cacheDir`，之后每次点击只发一个 HEAD 校验
     * （ETag / Last-Modified），没更新就直接用内置播放器播本地文件；断了网也能播缓存。
     */
    @JvmStatic
    @JvmOverloads
    fun playRemoteVideo(
        activity: Activity,
        url: String,
        loadingText: String = "为了避免播放卡顿，正在缓存视频教程…",
        failText: String = "演示视频加载失败，请检查网络"
    ) {
        playRemoteVideos(activity, listOf(url), loadingText, failText)
    }

    /** 下载被用户取消时抛出，用于区分「取消」与「地址失败」（后者要换下一个地址）。 */
    private class VideoCanceledException : Exception()

    /**
     * 多地址版：GitHub raw 地址会自动展开出常用镜像（jsDelivr / gitmirror / ghproxy 等），
     * 并发测速后按延迟从快到慢依次尝试，失败自动换下一个，任一成功即播放；
     * 若某个地址已有本地缓存则优先直接用它（不再测速）。
     * 下载/准备期间显示带进度和已缓存大小的提示对话框，可点「取消」中止。
     */
    @JvmStatic
    @JvmOverloads
    fun playRemoteVideos(
        activity: Activity,
        urls: List<String>,
        loadingText: String = "为了避免播放卡顿，正在缓存视频教程…",
        failText: String = "演示视频加载失败，请检查网络"
    ) {
        if (videoPreparing || urls.isEmpty()) return
        videoPreparing = true

        val canceled = AtomicBoolean(false)
        val mainHandler = Handler(Looper.getMainLooper())
        val density = activity.resources.displayMetrics.density
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = true
        }
        val statusView = TextView(activity).apply {
            text = "$loadingText\n正在检测最快的线路…"
            textSize = 14f
            setTextColor(0xFF212121.toInt())
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * density).toInt(), (16 * density).toInt(), (20 * density).toInt(), (4 * density).toInt())
            addView(statusView)
            addView(
                progressBar,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (8 * density).toInt()
                ).apply { topMargin = (12 * density).toInt() }
            )
        }
        val loadingDialog = AlertDialog.Builder(activity)
            .setView(box)
            .setNegativeButton("取消") { _, _ -> canceled.set(true) }
            .setOnCancelListener { canceled.set(true) }
            .setCancelable(false)
            .create()
        runCatching { loadingDialog.show() }

        CoroutineScope(Dispatchers.IO).launch {
            val ctx = activity.applicationContext
            val candidates = urls.flatMap { expandGitHubMirrors(it) }.distinct()
            val cachedUrl = candidates.firstOrNull { cachedVideoFile(ctx, it) != null }
            val ordered = if (cachedUrl != null) {
                listOf(cachedUrl) + (candidates - cachedUrl)
            } else {
                runCatching { rankByLatency(candidates) }.getOrDefault(candidates)
            }

            var lastUiAt = 0L
            var file: File? = null
            for (url in ordered) {
                if (canceled.get()) break
                var attemptStartAt = 0L
                val onProgress: (Long, Long) -> Unit = { downloaded, total ->
                    if (attemptStartAt == 0L) attemptStartAt = SystemClock.elapsedRealtime()
                    val now = SystemClock.elapsedRealtime()
                    val finished = total > 0 && downloaded >= total
                    if (now - lastUiAt >= 150 || finished) {
                        lastUiAt = now
                        val elapsed = (now - attemptStartAt).coerceAtLeast(1L)
                        val percent = if (total > 0) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else -1
                        val speed = formatBytes(downloaded * 1000L / elapsed)
                        val cachedText = if (total > 0) {
                            "已缓存 ${formatBytes(downloaded)} / ${formatBytes(total)}（$percent%）· $speed/s"
                        } else {
                            "已缓存 ${formatBytes(downloaded)} · $speed/s"
                        }
                        mainHandler.post {
                            if (!canceled.get() && loadingDialog.isShowing) {
                                statusView.text = cachedText
                                if (percent >= 0) {
                                    progressBar.isIndeterminate = false
                                    progressBar.progress = percent
                                } else {
                                    progressBar.isIndeterminate = true
                                }
                            }
                        }
                    }
                }
                val resolved = try {
                    resolvePreviewVideo(ctx, url, { canceled.get() }, onProgress)
                } catch (e: VideoCanceledException) {
                    break
                } catch (e: Throwable) {
                    null
                }
                if (resolved != null && resolved.length() > 0) {
                    file = resolved
                    break
                }
            }
            withContext(Dispatchers.Main) {
                videoPreparing = false
                runCatching { if (loadingDialog.isShowing) loadingDialog.dismiss() }
                if (canceled.get()) return@withContext
                if (file != null) {
                    runCatching {
                        ActivityUtils.showVideoDialog(activity, file.toURI().toString())
                    }.onFailure { Log.w("VDisplaySettings", "show video dialog failed", it) }
                } else {
                    Toast.makeText(activity, failText, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "${bytes} B"
    }

    /** 给 GitHub raw 地址补充常用镜像；非 GitHub 地址原样返回。 */
    private fun expandGitHubMirrors(url: String): List<String> {
        val prefix = "https://raw.githubusercontent.com/"
        if (!url.startsWith(prefix)) return listOf(url)
        val parts = url.removePrefix(prefix).split("/", limit = 4)
        if (parts.size < 4) return listOf(url)
        val user = parts[0]
        val repo = parts[1]
        val branch = parts[2]
        val path = parts[3]
        return listOf(
            url,
            "https://cdn.jsdelivr.net/gh/$user/$repo@$branch/$path",
            "https://raw.gitmirror.com/$user/$repo/$branch/$path",
            "https://ghfast.top/$url",
            "https://ghproxy.net/$url",
            "https://gh-proxy.com/$url",
            "https://mirror.ghproxy.com/$url",
        )
    }

    /** 并发 HEAD 测速，返回按延迟升序排列的地址；测速失败的排在最后。 */
    private suspend fun rankByLatency(urls: List<String>): List<String> = coroutineScope {
        urls.map { url ->
            async(Dispatchers.IO) { url to probeLatency(url) }
        }.awaitAll()
            .sortedWith(compareBy({ it.second == null }, { it.second ?: Long.MAX_VALUE }))
            .map { it.first }
    }

    /** HEAD 探测单个地址的耗时（毫秒）；失败返回 null。 */
    private fun probeLatency(url: String): Long? = runCatching {
        val start = System.nanoTime()
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "HEAD"
        conn.connectTimeout = 1500
        conn.readTimeout = 1500
        conn.instanceFollowRedirects = true
        try {
            val code = conn.responseCode
            if (code !in 200..399) return@runCatching null
        } finally {
            conn.disconnect()
        }
        (System.nanoTime() - start) / 1_000_000L
    }.getOrNull()

    private fun cachedVideoFile(context: Context, url: String): File? {
        val dir = File(context.cacheDir, VIDEO_CACHE_DIR)
        val file = File(dir, "${md5(url)}.mp4")
        return file.takeIf { it.exists() && it.length() > 0 }
    }

    private fun playPreviewVideo(activity: Activity) {
        // GitHub raw（自动展开镜像并测速选最快）+ GitLab 备用地址
        playRemoteVideos(activity, listOf(PREVIEW_VIDEO_URL, PREVIEW_VIDEO_URL_BACKUP))
    }

    /** 返回可直接播放的本地文件；网络不可用但有缓存时也返回缓存。 */
    private fun resolvePreviewVideo(
        context: Context,
        url: String,
        isCanceled: () -> Boolean = { false },
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }
    ): File? {
        val dir = File(context.cacheDir, VIDEO_CACHE_DIR)
        if (!dir.exists() && !dir.mkdirs()) return null
        val key = md5(url)
        val file = File(dir, "$key.mp4")
        val meta = File(dir, "$key.meta")
        val cached = file.exists() && file.length() > 0
        val props = readMeta(meta)

        if (cached) {
            // false=没变化 / null=校验失败(多半断网) → 都直接播本地；true=有更新才重新下载
            when (checkRemoteVideo(meta, props, url)) {
                true -> Unit
                else -> return file
            }
        }

        val tmp = File(dir, "$key.tmp")
        val newProps = downloadVideo(tmp, url, isCanceled, onProgress) ?: return if (cached) file else null
        if (!tmp.renameTo(file)) {
            tmp.delete()
            return if (cached) file else null
        }
        writeMeta(meta, newProps)
        return file
    }

    /**
     * HEAD 校验远端是否更新。
     * @return true=有更新 / false=未更新（含 304）/ null=校验失败（网络错误等）
     */
    private fun checkRemoteVideo(meta: File, props: Map<String, String>, url: String): Boolean? = runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "HEAD"
        conn.connectTimeout = VIDEO_CHECK_TIMEOUT_MS
        conn.readTimeout = VIDEO_CHECK_TIMEOUT_MS
        props["etag"]?.takeIf { it.isNotEmpty() }?.let { conn.setRequestProperty("If-None-Match", it) }
        props["lastModified"]?.takeIf { it.isNotEmpty() }
            ?.let { conn.setRequestProperty("If-Modified-Since", it) }
        when (conn.responseCode) {
            HttpURLConnection.HTTP_NOT_MODIFIED -> return@runCatching false
            HttpURLConnection.HTTP_OK -> Unit
            else -> return@runCatching null
        }
        val etag = conn.getHeaderField("ETag")
        val lastModified = conn.getHeaderField("Last-Modified")
        val length = conn.getHeaderField("Content-Length")
        val cachedEtag = props["etag"].orEmpty()
        val cachedLastModified = props["lastModified"].orEmpty()
        val cachedLength = props["length"].orEmpty()
        val checkedAt = props["checkedAt"]?.toLongOrNull() ?: 0L
        val changed = when {
            !etag.isNullOrEmpty() && cachedEtag.isNotEmpty() -> etag != cachedEtag
            !lastModified.isNullOrEmpty() && cachedLastModified.isNotEmpty() ->
                lastModified != cachedLastModified ||
                    (!length.isNullOrEmpty() && cachedLength.isNotEmpty() && length != cachedLength)
            // 服务器没有可用校验头：按 TTL 兜底
            else -> System.currentTimeMillis() - checkedAt > VIDEO_TTL_MS
        }
        if (!changed) writeMeta(meta, props + ("checkedAt" to System.currentTimeMillis().toString()))
        changed
    }.getOrElse { null }

    /** 下载到临时文件；成功返回元信息（ETag/Last-Modified/长度/校验时间），失败返回 null。 */
    private fun downloadVideo(
        tmp: File,
        url: String,
        isCanceled: () -> Boolean = { false },
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }
    ): Map<String, String>? = runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = VIDEO_DOWNLOAD_TIMEOUT_MS
        conn.readTimeout = VIDEO_DOWNLOAD_TIMEOUT_MS
        if (conn.responseCode !in 200..299) {
            tmp.delete()
            return@runCatching null
        }
        val total = conn.contentLength.toLong().coerceAtLeast(0L)
        conn.inputStream.use { input ->
            tmp.outputStream().use { output ->
                val buffer = ByteArray(16 * 1024)
                var downloaded = 0L
                while (true) {
                    if (isCanceled()) throw VideoCanceledException()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    downloaded += count
                    onProgress(downloaded, total)
                }
            }
        }
        mapOf(
            "etag" to conn.getHeaderField("ETag").orEmpty(),
            "lastModified" to conn.getHeaderField("Last-Modified").orEmpty(),
            "length" to tmp.length().toString(),
            "checkedAt" to System.currentTimeMillis().toString(),
        )
    }.getOrElse {
        tmp.delete()
        if (it is VideoCanceledException) throw it
        null
    }

    private fun readMeta(meta: File): Map<String, String> = runCatching {
        if (!meta.exists()) emptyMap() else meta.readLines().mapNotNull { line ->
            val index = line.indexOf('=')
            if (index <= 0) null else line.substring(0, index) to line.substring(index + 1)
        }.toMap()
    }.getOrDefault(emptyMap())

    private fun writeMeta(meta: File, props: Map<String, String>) = runCatching {
        meta.writeText(props.entries.joinToString("\n") { "${it.key}=${it.value}" })
    }

    private fun md5(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }

    /**
     * 显示预览窗；没有悬浮窗权限时先尝试用 shell(appops) 自动开启，
     * 仍然失败就提示用户去系统设置手动授权。必须在主线程调用。
     */
    private fun showPreview(context: Context) {
        if (XpqVDisplayPreview.show(context, null)) return
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            val result = OverlayPermissionHelper.enableOverlayPermission(app)
            Log.i("VDisplaySettings", "overlay permission: ${result.message}")
            val shown = withContext(Dispatchers.Main) { XpqVDisplayPreview.show(context, null) }
            if (shown) return@launch
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    app,
                    "预览需要悬浮窗权限，请在系统设置里允许后重新打开本设置",
                    Toast.LENGTH_LONG,
                ).show()
                runCatching {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${app.packageName}"),
                    )
                    val activity = context as? Activity
                    if (activity != null) {
                        activity.startActivity(intent)
                    } else {
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        app.startActivity(intent)
                    }
                }.onFailure { Log.w("VDisplaySettings", "open overlay settings failed", it) }
            }
        }
    }

    /**
     * @param showDualSwitch 是否显示第 4 个开关「启动分身版」。
     * 不显示时由宿主自己决定启动主应用还是分身版（如 autosend-AD 按双开坐标判断）。
     */
    @JvmOverloads
    fun showDialog(context: Context, showDualSwitch: Boolean = false) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val dp = context.resources.displayMetrics.density
        val padding = (20 * dp).toInt()
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
        }

        root.addView(TextView(context).apply {
            val tip = "前提：需要WIFI模式 且 Android 11+(推荐14+)。" +
                "任务在虚拟屏(副屏：平常看不见的)运行，主屏(我们平常看到的就是主屏)可正常使用(比如刷视频，玩游戏等)。"
            val linkText = "点击查看效果"
            val spannable = SpannableString(tip + linkText)
            spannable.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) {
                    val activity = context as? Activity ?: return
                    playPreviewVideo(activity)
                }

                override fun updateDrawState(ds: TextPaint) {
                    super.updateDrawState(ds)
                    ds.color = 0xFF1976D2.toInt()
                    ds.isUnderlineText = true
                }
            }, tip.length, spannable.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text = spannable
            movementMethod = LinkMovementMethod.getInstance()
            highlightColor = 0
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFF888888.toInt())
            setLineSpacing(0f, 1.2f)
            setPadding(0, 0, 0, (12 * dp).toInt())
        })

        val enabledSwitch = Switch(context).apply { isChecked = prefs.getBoolean(KEY_ENABLED, false) }
        val unlockSwitch = Switch(context).apply {
            isChecked = prefs.getBoolean(KEY_UNLOCK, true)
            isEnabled = enabledSwitch.isChecked
        }
        val previewSwitch = Switch(context).apply {
            isChecked = prefs.getBoolean(KEY_PREVIEW, true)
            isEnabled = enabledSwitch.isChecked
        }
        val unlockSubtitle = subtitle(context, unlockText(prefs.getBoolean(KEY_UNLOCK, true)))
        val enabledSubtitle = subtitle(context, enabledText(prefs.getBoolean(KEY_ENABLED, false)))
        val previewSubtitle = subtitle(context, previewText(prefs.getBoolean(KEY_PREVIEW, true)))

        // 第 4 个开关：由宿主决定是否需要（不需要时启动主应用还是分身版由宿主自己判断）
        val dualSwitch = if (showDualSwitch) Switch(context).apply {
            isChecked = prefs.getBoolean(KEY_DUAL, false)
            isEnabled = enabledSwitch.isChecked
        } else null
        val dualSubtitle = if (showDualSwitch) {
            subtitle(context, dualText(prefs.getBoolean(KEY_DUAL, false)))
        } else null

        // 切换即时写入，不依赖“确定”
        enabledSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(KEY_ENABLED, checked).apply()
            unlockSwitch.isEnabled = checked
            previewSwitch.isEnabled = checked
            dualSwitch?.isEnabled = checked
            enabledSubtitle.text = enabledText(checked)
            // 关掉虚拟屏后保留预览窗没有意义
            if (!checked) XpqVDisplayPreview.hide()
        }
        unlockSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(KEY_UNLOCK, checked).apply()
            unlockSubtitle.text = unlockText(checked)
        }
        previewSwitch.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(KEY_PREVIEW, checked).apply()
            previewSubtitle.text = previewText(checked)
            // 打开预览开关就立刻把预览窗显示出来，方便调整大小/位置；关闭则收起
            if (checked) showPreview(context) else XpqVDisplayPreview.hide()
        }
        dualSwitch?.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(KEY_DUAL, checked).apply()
            dualSubtitle?.text = dualText(checked)
        }

        root.addView(row(context, "启用虚拟屏", enabledSubtitle, enabledSwitch))
        root.addView(row(context, "解锁设备", unlockSubtitle, unlockSwitch))
        root.addView(row(context, "显示虚拟屏预览", previewSubtitle, previewSwitch))
        if (dualSwitch != null && dualSubtitle != null) {
            root.addView(row(context, "启动分身版", dualSubtitle, dualSwitch))
        }

        // 预览已开启时，打开设置就先把预览窗摆出来，方便直接调整位置/大小
        if (enabledSwitch.isChecked && previewSwitch.isChecked) XpqVDisplayPreview.show(context, null)
        AlertDialog.Builder(context)
            .setTitle("虚拟(副)屏设置")
            .setView(root)
            .setPositiveButton("确定", null)
            .show()
    }
}
