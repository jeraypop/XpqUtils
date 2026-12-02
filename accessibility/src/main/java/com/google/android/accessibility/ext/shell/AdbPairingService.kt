package com.google.android.accessibility.ext.shell

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.google.android.accessibility.ext.utils.AliveUtils

/**
 * 配对方式二：**通知栏里输入配对码**（对齐 Shizuku 的做法）。
 *
 * 为什么不总是用浮窗（[AdbPairOverlay]）：部分 ROM 不允许第三方悬浮窗盖在「设置」之上 ——
 * 权限有、`addView` 也成功，但界面上就是看不见，用户没法在系统配对弹窗还开着的时候把码填进来。
 * 通知栏没有这个限制：下拉通知栏不会让设置页进入后台，配对服务始终存活。
 *
 * 流程：
 *  1. 前台服务后台 mDNS 轮询配对服务（系统「使用配对码配对设备」弹窗打开后才存在）；
 *  2. 发现后发一条带 RemoteInput 的通知，点「输入配对码」展开输入框；
 *  3. 输入 6 位码 → 设置页仍在前台 → 配对完成并自动连接。
 *
 * 通知里携带的是发现那一刻的 host/port，避免二次发现拿到新端口。
 */
class AdbPairingService : Service() {

    companion object {
        private const val TAG = "XpqAdbShell"
        private const val CHANNEL = "xpq_adb_pairing"
        private const val NOTIFICATION_ID = 0x5851
        /**
         * 结果通知必须换一个 id：`stopSelf()` 会连带撤销**前台**通知，
         * 用同一个 id 时「配对失败 / 没有等到配对窗口」刚发出去就被自己撤掉了，用户只剩一个 toast。
         */
        private const val RESULT_ID = NOTIFICATION_ID + 1
        private const val KEY_CODE = "pairing_code"
        private const val EXTRA_HOST = "pairing_host"
        private const val EXTRA_PORT = "pairing_port"
        private const val ACTION_START = "com.google.android.accessibility.ext.shell.PAIR_START"
        private const val ACTION_INPUT = "com.google.android.accessibility.ext.shell.PAIR_INPUT"
        private const val ACTION_CANCEL = "com.google.android.accessibility.ext.shell.PAIR_CANCEL"
        private const val SEARCH_TIMEOUT_MS = 120_000L

        /**
         * 通知是否可见。
         *
         * Android 13+ 用户可能拒绝了通知权限，此时整条链路是「静默失效」：
         * 配对服务在后台等，用户却一个入口都看不到。调用方必须先问这一句。
         */
        @JvmStatic
        fun canNotify(context: Context): Boolean = runCatching {
            context.getSystemService(NotificationManager::class.java)
                ?.areNotificationsEnabled() == true
        }.getOrDefault(false)

        /** 启动配对流程（发现 + 等用户在通知栏输入配对码）。 */
        @JvmStatic
        fun start(context: Context) {
            runCatching {
                // 上一轮留下的「配对失败 / 没有等到配对窗口」先清掉，免得和新流程混在一起
                context.getSystemService(NotificationManager::class.java)?.cancel(RESULT_ID)
            }
            runCatching {
                val intent = Intent(context, AdbPairingService::class.java).setAction(ACTION_START)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { Log.w(TAG, "pairing service start failed", it) }
        }

        /** 收起通知并结束服务（用户取消 / 宿主放弃）。 */
        @JvmStatic
        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, AdbPairingService::class.java)) }
            runCatching {
                context.getSystemService(NotificationManager::class.java)
                    ?.run { cancel(NOTIFICATION_ID); cancel(RESULT_ID) }
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var searching = false

    private val nm by lazy { getSystemService(NotificationManager::class.java) }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "ADB 配对", NotificationManager.IMPORTANCE_HIGH).apply {
                        setSound(null, null)
                        setShowBadge(false)
                    }
                )
            }
        }
    }

    /** minSdk 24：API 26 以下没有 channel 构造器。 */
    private fun newBuilder(): Notification.Builder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setPriority(Notification.PRIORITY_HIGH)
        }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                startForegroundSafe(searchingNotification())
                beginSearch()
            }
            ACTION_INPUT -> {
                val code = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(KEY_CODE)?.toString()?.trim().orEmpty()
                val host = intent.getStringExtra(EXTRA_HOST) ?: "127.0.0.1"
                val port = intent.getIntExtra(EXTRA_PORT, -1)
                if (port > 0 && code.isNotEmpty()) {
                    doPair(host, port, code)
                } else {
                    // 空码（用户直接发送没填）：回到等待状态，别把服务晾死
                    startForegroundSafe(searchingNotification())
                    beginSearch()
                }
            }
            ACTION_CANCEL -> {
                cancelNotification()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_REDELIVER_INTENT
    }

    private fun startForegroundSafe(notification: Notification) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID, notification,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure { Log.w(TAG, "startForeground failed", it) }
    }

    /** 后台轮询发现配对服务；配对服务只在系统配对弹窗打开时存在。 */
    private fun beginSearch() {
        if (searching) return
        searching = true
        Log.i(TAG, "pairing discovery started")
        val deadline = System.currentTimeMillis() + SEARCH_TIMEOUT_MS
        Thread {
            while (searching && System.currentTimeMillis() < deadline) {
                val found = runCatching {
                    AdbMdns.discover(applicationContext, AdbMdns.PAIRING, 3_000L)
                }.getOrNull()
                if (found != null && found.second > 0) {
                    Log.i(TAG, "pairing service found ${found.first}:${found.second}")
                    handler.post { notifyInput(found.first, found.second) }
                    return@Thread
                }
            }
            if (searching) {
                searching = false
                handler.post {
                    nm.notify(
                        RESULT_ID,
                        resultNotification(
                            "配对超时",
                            "请重新打开无线调试的「使用配对码配对设备」"
                        )
                    )
                    stopSelf()
                }
            }
        }.apply {
            isDaemon = true
            name = "xpq-adb-pair-search"
        }.start()
    }

    /** 发「找到配对服务」通知：点「输入配对码」展开输入框（RemoteInput）。 */
    private fun notifyInput(host: String, port: Int) {
        searching = false
        val reply = Intent(this, AdbPairingService::class.java).setAction(ACTION_INPUT)
            .putExtra(EXTRA_HOST, host)
            .putExtra(EXTRA_PORT, port)
        // RemoteInput 的 PendingIntent 必须是 mutable，否则系统塞不进输入结果
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        val pi = PendingIntent.getService(this, 1, reply, flags)
        val input = RemoteInput.Builder(KEY_CODE)
            .setLabel("6 位配对码")
            .build()
        // icon 传 null 在部分 ROM 上会崩，统一给个系统图标
        val action = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_dialog_info), "输入配对码", pi
        ).addRemoteInput(input).build()
        val n = newBuilder()
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("找到配对服务，请输入配对码")
            .setContentText("端口 ${port}（在通知栏输入，别离开设置页）")
            .setOngoing(true)
            .addAction(action)
            .build()
        nm.notify(NOTIFICATION_ID, n)
    }

    private fun doPair(host: String, port: Int, code: String) {
        startForegroundSafe(
            newBuilder()
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("正在配对…")
                .build()
        )
        Thread {
            // 和浮窗走同一条路径：错误分类、中文提示、连接重试全在 XpqAdbShell 里，
            // 否则两套实现会出现「浮窗能连、通知连不上」这种对不上的行为。
            val paired = runCatching {
                XpqAdbShell.pair(applicationContext, host, port, code)
            }.getOrDefault(false)
            val connected = paired && runCatching {
                XpqAdbShell.connectAfterPair(applicationContext)
            }.getOrDefault(false)

            handler.post {
                val title = when {
                    !paired -> "配对失败"
                    connected -> "配对并连接成功"
                    else -> "配对成功，连接失败"
                }
                val text = when {
                    !paired -> XpqAdbShell.lastError ?: "端口或配对码不对"
                    connected -> "之后启动/重启会自动重连"
                    else -> XpqAdbShell.lastError ?: "请稍后重试"
                }
                nm.notify(RESULT_ID, resultNotification(title, text))
                AliveUtils.toast(msg = title)
                stopSelf()
            }
        }.apply {
            isDaemon = true
            name = "xpq-adb-pair"
        }.start()
    }

    private fun searchingNotification(): Notification =
        newBuilder()
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("正在查找配对服务…")
            .setContentText("请打开 开发者选项 → 无线调试 → 使用配对码配对设备")
            .setOngoing(true)
            // 等待态最长 2 分钟，没有取消入口就只能干等
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_dialog_info),
                    "取消", cancelPendingIntent()
                ).build()
            )
            .build()

    private fun cancelPendingIntent(): PendingIntent =
        PendingIntent.getService(
            this, 2,
            Intent(this, AdbPairingService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_IMMUTABLE else 0)
        )

    private fun resultNotification(title: String, text: String): Notification =
        newBuilder()
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .build()

    private fun cancelNotification() {
        runCatching { nm.cancel(NOTIFICATION_ID) }
    }

    override fun onDestroy() {
        searching = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
