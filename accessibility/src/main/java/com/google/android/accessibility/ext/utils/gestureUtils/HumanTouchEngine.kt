package com.google.android.accessibility.ext.utils.gestureUtils

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.google.android.accessibility.ext.acc.XpqAcc
import com.google.android.accessibility.ext.utils.KeyguardUnLock
import kotlinx.coroutines.*
import java.lang.ref.WeakReference
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 统一拟人化手势与触控引擎 (支持点击、长按、滑动与拖拽)
 */
object HumanTouchEngine {

    // =========================================================================
    // 配置定义
    // =========================================================================

    /** 全局最大点击偏移（px）；<=0 表示不偏移，单次配置只能在此基础上更严格 */
    @JvmStatic
    var globalMaxClickOffsetPx: Double = 2.0

    /** 点击配置 */
    data class ClickConfig(
        val posStdPx: Double = 3.0,          // 落点高斯抖动标准差 (2~4px 最佳)
        val pressMeanMs: Double = 95.0,      // 按压时长期望值 (ms)
        val pressStdMs: Double = 15.0,       // 按压时长标准差 (ms)
        val microMoves: IntRange = 1..4,     // 按压停留期间的微观微移次数
        val maxOffsetPx: Double = 0.0,       // 单次最大偏移（<=0 使用全局上限）
    )

    /** 滑动/拖拽配置 */
    data class SwipeConfig(
        val durationMeanMs: Double = 450.0,  // 滑动时长期望值 (ms)
        val durationStdMs: Double = 50.0,    // 滑动时长标准差 (ms)
        val controlOffsetPx: Double = 60.0,  // 贝塞尔控制点弯曲幅度 (px)
        val jitterStdPx: Double = 1.2,       // 轨迹沿途微观噪点标准差 (px)
        val steps: Int = 35                  // 采样步数 (决定轨迹平滑度)
    )

    /**
     * 长按配置：按住时长必须越过系统长按阈值
     * [android.view.ViewConfiguration.getLongPressTimeout]()（默认 500ms）才会触发长按。
     * 不能复用 [ClickConfig]——它的时长在 buildClickGesture 里被钳到 ≤200ms。
     */
    data class LongClickConfig(
        val posStdPx: Double = 3.0,          // 落点高斯抖动标准差 (px)
        val pressMeanMs: Double = 700.0,     // 长按时长期望值 (ms)，须 > 500
        val pressStdMs: Double = 60.0,       // 长按时长标准差 (ms)
        val microMoves: IntRange = 0..2,     // 按住期间的微观微移次数（长按不宜多动）
        val maxOffsetPx: Double = 0.0,       // 单次最大偏移（<=0 使用全局上限）
    )

    // =========================================================================
    // 生命与作用域管理
    // =========================================================================

    private var serviceRef: WeakReference<AccessibilityService>? = null
    private var scope: CoroutineScope? = null

    /**
     * UiAutomation 模式下 attach() 不会被调用（无真实无障碍服务），
     * 而手势派发已走 [XpqAcc] 门面（不依赖具体 service 实例），
     * 故用此兜底 scope 跑协程，保证两条通道都能注入手势。
     */
    private val fallbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun activeScope(): CoroutineScope = scope ?: fallbackScope

    /** 绑定无障碍服务生命周期 */
    fun attach(service: AccessibilityService) {
        serviceRef = WeakReference(service)
        if (scope == null || !scope!!.isActive) {
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        }
    }

    /** 解绑服务并释放协程与内存资源 */
    fun detach() {
        serviceRef?.clear()
        serviceRef = null
        scope?.cancel()
        scope = null
    }

    fun isAttached(): Boolean = serviceRef?.get() != null
    fun addRandomDecimal(value: Float): Float {
        val decimalDigits = Random.nextInt(4, 6) // 4 或 5
        val scale = 10.0.pow(decimalDigits)

        val decimal = Random.nextInt(
            1,
            scale.toInt()
        ) / scale

        return value.toInt() + decimal.toFloat()
    }
    // =========================================================================
    // 外部调用入口：点击 (Click)
    // =========================================================================

    /**
     * 单次点击（带回调）
     * @return true 表示成功提交手势任务；false 表示服务未绑定或构建失败
     */
    @RequiresApi(Build.VERSION_CODES.N)
    @JvmStatic
    @JvmOverloads
    fun click(
        cx: Float,
        cy: Float,
        config: ClickConfig = ClickConfig(),
        onDone: ((Boolean) -> Unit)? = null
    ): Boolean {
        return dispatchAsync({ buildClickGesture(PointF(cx, cy), config) }, onDone)
    }

    /**
     * 单次点击（协程挂起版）
     * @return true 表示手势派发成功且已完成（onCompleted）；false 表示被取消或派发失败
     */
    @RequiresApi(Build.VERSION_CODES.N)
    suspend fun clickAsync(cx: Float, cy: Float, config: ClickConfig = ClickConfig()): Boolean {
        val gesture = buildClickGesture(PointF(cx, cy), config)
        return performGesture(gesture)
    }

    // =========================================================================
    // 外部调用入口：长按 (LongClick)
    // =========================================================================

    /**
     * 单次长按（带回调）
     * @return true 表示成功提交手势任务；false 表示服务未绑定或构建失败
     */
    @RequiresApi(Build.VERSION_CODES.N)
    @JvmStatic
    @JvmOverloads
    fun longClick(
        cx: Float,
        cy: Float,
        config: LongClickConfig = LongClickConfig(),
        onDone: ((Boolean) -> Unit)? = null
    ): Boolean {
        return dispatchAsync({ buildLongClickGesture(PointF(cx, cy), config) }, onDone)
    }

    /**
     * 单次长按（协程挂起版）
     * @return true 表示手势派发成功且已完成（onCompleted）；false 表示被取消或派发失败
     */
    @RequiresApi(Build.VERSION_CODES.N)
    suspend fun longClickAsync(
        cx: Float,
        cy: Float,
        config: LongClickConfig = LongClickConfig()
    ): Boolean {
        val gesture = buildLongClickGesture(PointF(cx, cy), config)
        return performGesture(gesture)
    }

    // =========================================================================
    // 外部调用入口：滑动/拖拽 (Swipe)
    // =========================================================================

    /**
     * 滑动手势（带回调）
     * @return true 表示成功提交手势任务；false 表示服务未绑定或构建失败
     */
    @RequiresApi(Build.VERSION_CODES.N)
    @JvmStatic
    @JvmOverloads
    fun swipe(
        start: PointF,
        end: PointF,
        config: SwipeConfig = SwipeConfig(),
        onDone: ((Boolean) -> Unit)? = null
    ): Boolean {
        return dispatchAsync({ buildSwipeGesture(start, end, config) }, onDone)
    }

    /**
     * 滑动手势（协程挂起版）
     * @return true 表示手势派发成功且已完成（onCompleted）；false 表示被取消或派发失败
     */
    @RequiresApi(Build.VERSION_CODES.N)
    suspend fun swipeAsync(
        start: PointF,
        end: PointF,
        config: SwipeConfig = SwipeConfig()
    ): Boolean {
        val gesture = buildSwipeGesture(start, end, config)
        return performGesture(gesture)
    }

    // =========================================================================
    // 手势构建算法逻辑
    // =========================================================================

    /** 计算本次生效的最大偏移：全局为硬上限，单次配置只能更小 */
    private fun effectiveMaxOffset(perCall: Double): Double {
        val global = globalMaxClickOffsetPx
        if (global <= 0.0) return 0.0
        return if (perCall <= 0.0) global else minOf(global, perCall)
    }

    /** 将落点限制在目标点为圆心、maxOffset 为半径的范围内；maxOffset<=0 时返回目标点 */
    private fun clampToMaxOffset(target: PointF, rawX: Float, rawY: Float, maxOffset: Double): PointF {
        if (maxOffset <= 0.0) {
            return PointF(target.x.coerceAtLeast(1f), target.y.coerceAtLeast(1f))
        }
        var dx = rawX - target.x
        var dy = rawY - target.y
        val dist = sqrt(dx * dx + dy * dy)
        if (dist > maxOffset && dist > 0f) {
            val scale = (maxOffset / dist).toFloat()
            dx *= scale
            dy *= scale
        }
        return PointF((target.x + dx).coerceAtLeast(1f), (target.y + dy).coerceAtLeast(1f))
    }

    /** 构建点击 Path 与 GestureDescription */
    @RequiresApi(Build.VERSION_CODES.N)
    fun buildClickGesture(target: PointF, config: ClickConfig = ClickConfig()): GestureDescription {
        val maxOffset = effectiveMaxOffset(config.maxOffsetPx)
        val curr = clampToMaxOffset(
            target,
            (target.x + gaussian(0.0, config.posStdPx)).toFloat(),
            (target.y + gaussian(0.0, config.posStdPx)).toFloat(),
            maxOffset
        )
        var finalPoint = curr
        Log.e("调用栈", "buildClickGesture =原始：(${target.x}, ${target.y})，偏移后： (${curr.x}, ${curr.y})，最大偏移：${maxOffset}")
        val path = Path().apply {
            moveTo(curr.x, curr.y)
            repeat(config.microMoves.random()) {
                val raw = if (randomHit()) {
                    curr
                } else {
                    PointF(
                        curr.x + gaussian(0.0, 0.5).toFloat(),
                        curr.y + gaussian(0.0, 0.5).toFloat()
                    )
                }
                finalPoint = clampToMaxOffset(target, raw.x, raw.y, maxOffset)
                lineTo(finalPoint.x, finalPoint.y)
            }
        }
        // 统一显示点击指示器：用限制后的最终落点，保证与实际点击位置一致
        KeyguardUnLock.showClickIndicator(x = finalPoint.x.toInt(), y = finalPoint.y.toInt())
        val duration = gaussian(config.pressMeanMs, config.pressStdMs).toLong().coerceIn(50L, 200L)
        return GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, duration)).build()
    }

    /**
     * 构建长按 Path 与 GestureDescription（结构同点击：落点高斯抖动 + 微移 + 指示器）。
     * 与点击的区别：时长钳制为 550~3000ms——下限越过系统长按阈值 500ms，上限给足长按余量。
     * 微移幅度仍 ≤1px（远小于 touch slop），不会打断长按判定。
     */
    @RequiresApi(Build.VERSION_CODES.N)
    fun buildLongClickGesture(target: PointF, config: LongClickConfig = LongClickConfig()): GestureDescription {
        val maxOffset = effectiveMaxOffset(config.maxOffsetPx)
        val curr = clampToMaxOffset(
            target,
            (target.x + gaussian(0.0, config.posStdPx)).toFloat(),
            (target.y + gaussian(0.0, config.posStdPx)).toFloat(),
            maxOffset
        )
        var finalPoint = curr
        val path = Path().apply {
            moveTo(curr.x, curr.y)
            repeat(config.microMoves.random()) {
                val raw = if (randomHit()) {
                    curr
                } else {
                    PointF(
                        curr.x + gaussian(0.0, 0.5).toFloat(),
                        curr.y + gaussian(0.0, 0.5).toFloat()
                    )
                }
                finalPoint = clampToMaxOffset(target, raw.x, raw.y, maxOffset)
                lineTo(finalPoint.x, finalPoint.y)
            }
        }
        // 统一显示点击指示器：用限制后的最终落点，保证与实际按压位置一致
        KeyguardUnLock.showClickIndicator(x = finalPoint.x.toInt(), y = finalPoint.y.toInt())
        val duration = gaussian(config.pressMeanMs, config.pressStdMs).toLong().coerceIn(550L, 3000L)
        return GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, duration)).build()
    }

    /** 构建三阶贝塞尔 + Ease-InOut 变速滑动 Path */
    @RequiresApi(Build.VERSION_CODES.N)
    fun buildSwipeGesture(start: PointF, end: PointF, config: SwipeConfig = SwipeConfig()): GestureDescription {
        val realStart = PointF(
            (start.x + gaussian(0.0, 3.0)).toFloat().coerceAtLeast(1f),
            (start.y + gaussian(0.0, 3.0)).toFloat().coerceAtLeast(1f)
        )
        val realEnd = PointF(
            (end.x + gaussian(0.0, 4.0)).toFloat().coerceAtLeast(1f),
            (end.y + gaussian(0.0, 4.0)).toFloat().coerceAtLeast(1f)
        )

        val dx = realEnd.x - realStart.x
        val dy = realEnd.y - realStart.y
        val dist = sqrt(dx * dx + dy * dy)

        // 真实滑动是朝单一方向弯的弧线（手腕/拇指圆弧），而非 x/y 两轴各自随机偏移。
        // 用垂直于滑动方向的单位法向量，让两个控制点朝同一侧一致偏置，形成自然弧线。
        val nx = if (dist > 0f) -dy / dist else 0f
        val ny = if (dist > 0f) dx / dist else 0f

        // 弯曲幅度：σ=controlOffsetPx/3、边界=controlOffsetPx 的高斯。
        // 之前 gaussian(0.0, 60.0) 会因默认 maxOffset=10 被钳到 ±10，弧线几乎消失。
        val bend = gaussian(0.0, config.controlOffsetPx / 3.0, config.controlOffsetPx).toFloat()

        val p1 = PointF(
            realStart.x + dx * 0.25f + nx * bend,
            realStart.y + dy * 0.25f + ny * bend
        )
        val p2 = PointF(
            realStart.x + dx * 0.75f + nx * bend,
            realStart.y + dy * 0.75f + ny * bend
        )

        val path = Path().apply {
            moveTo(realStart.x, realStart.y)
            for (i in 1..config.steps) {
                val linearProgress = i.toFloat() / config.steps
                val easedProgress = easeInOutCubic(linearProgress)
                val bezierPt = calculateCubicBezierPoint(easedProgress, realStart, p1, p2, realEnd)

                val jitterX = if (i == config.steps) 0.0 else gaussian(0.0, config.jitterStdPx)
                val jitterY = if (i == config.steps) 0.0 else gaussian(0.0, config.jitterStdPx)

                lineTo((bezierPt.x + jitterX).toFloat().coerceAtLeast(0f), (bezierPt.y + jitterY).toFloat().coerceAtLeast(0f)
                )
            }
        }

        val duration = gaussian(config.durationMeanMs, config.durationStdMs).toLong().coerceIn(200L, 1200L)
        return GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, duration)).build()
    }

    // =========================================================================
    // 内部执行与通用数学工具
    // =========================================================================

    @RequiresApi(Build.VERSION_CODES.N)
    private fun dispatchAsync(
        gestureBlock: () -> GestureDescription,
        onDone: ((Boolean) -> Unit)?
    ): Boolean {
        // 无障碍模式用 attach 的 scope；UiAutomation 模式用 fallbackScope。
        // 派发本身已走 XpqAcc 门面，不再依赖 service 实例，故不因 serviceRef 为空而失败。
        val currentScope = activeScope()

        currentScope.launch {
            val success = performGesture(gestureBlock())
            onDone?.let {
                withContext(Dispatchers.Main) { it(success) }
            }
        }
        return true
    }

    @RequiresApi(Build.VERSION_CODES.N)
    private suspend fun performGesture(gesture: GestureDescription): Boolean {
        return performGestureInternal(gesture)
    }

    @RequiresApi(Build.VERSION_CODES.N)
    private suspend fun performGestureInternal(
        gesture: GestureDescription
    ): Boolean {
        return suspendCancellableCoroutine { cont ->
            try {
                val dispatched = XpqAcc.dispatchGesture(
                    gesture,
                    object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(g: GestureDescription) {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onCancelled(g: GestureDescription) {
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                    null
                )
                if (!dispatched && cont.isActive) {
                    cont.resume(false)
                }
            } catch (_: Throwable) {
                if (cont.isActive) cont.resume(false)
            }
        }
    }

    /** 贝塞尔曲线计算 */
    private fun calculateCubicBezierPoint(t: Float, p0: PointF, p1: PointF, p2: PointF, p3: PointF): PointF {
        val u = 1 - t
        val tt = t * t
        val uu = u * u
        val uuu = uu * u
        val ttt = tt * t
        val x = uuu * p0.x + 3 * uu * t * p1.x + 3 * u * tt * p2.x + ttt * p3.x
        val y = uuu * p0.y + 3 * uu * t * p1.y + 3 * u * tt * p2.y + ttt * p3.y
        return PointF(x, y)
    }

    /** 缓动函数 (Ease-InOut Cubic) */
    private fun easeInOutCubic(x: Float): Float =
        if (x < 0.5f) 4f * x * x * x else 1f - (-2f * x + 2f).pow(3) / 2f

    /** 高斯分布（Box-Muller 变换） */
    @JvmStatic
    fun gaussian(mean: Double = 0.0, std: Double = 3.0, maxOffset: Double = 10.0): Double {
        val u1 = Random.nextDouble().coerceAtLeast(1e-9)
        val u2 = Random.nextDouble()
        val value = mean + std * sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
        return value.coerceIn(mean - maxOffset, mean + maxOffset)
    }

    /**
     * 概率命中：生成 1~100 整数，<= factor 即命中。
     * factor >= 100 恒命中；factor == 0 恒不命中（由调用方前置短路提前返回）。
     */
    @JvmStatic
    @JvmOverloads
    fun randomHit(factor: Int = 36): Boolean = factor >= 100 || Random.nextInt(1, 101) <= factor


    /** 拟人高斯随机延迟 (ms) 1000 ～ 1800 ms*/
    @JvmStatic
    @JvmOverloads
    fun randomDelayMs(base: Long = 1000, jitter: Long = 800): Long {
        val mean = base + jitter / 2.0
        val std = jitter / 4.0
        return gaussian(mean, std).toLong().coerceIn(base, base + jitter)
    }
}