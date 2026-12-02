package com.google.android.accessibility.ext.acc

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.text.TextUtils
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import com.google.android.accessibility.ext.default
import com.google.android.accessibility.ext.removeTrailingNumber
import com.google.android.accessibility.ext.utils.KeyguardUnLock
import com.google.android.accessibility.ext.utils.gestureUtils.HumanTouchEngine
import com.google.android.accessibility.ext.utils.safecheck.TrustedClickReporter
import com.google.android.accessibility.selecttospeak.SelectToSpeakServiceAbstract.Companion.copyNodeCompat
import com.google.android.accessibility.selecttospeak.SelectToSpeakServiceAbstract.Companion.recycleCompat
import kotlinx.coroutines.delay

//fun AccessibilityService.findById(id: String): AccessibilityNodeInfo? {
//    return rootInActiveWindow?.findNodesById(id)?.firstOrNull()
//}
fun AccessibilityService.findById(id: String): AccessibilityNodeInfo? {
    val raw = XpqAcc.rootInActiveWindow()
        ?.findNodesById(id)
        ?.firstOrNull()
        ?: return null

    val safe = copyNodeCompat(raw)
    recycleCompat(raw)
    return safe
}




//fun AccessibilityService?.findNodesById(id: String): List<AccessibilityNodeInfo> {
//    return this?.rootInActiveWindow?.findNodesById(id) ?: listOf()
//}
fun AccessibilityService?.findNodesById(id: String): List<AccessibilityNodeInfo> {
    this ?: return emptyList()
    val rawList = XpqAcc.rootInActiveWindow()?.findNodesById(id) ?: return emptyList()

    if (rawList.isEmpty()) return emptyList()

    val result = ArrayList<AccessibilityNodeInfo>(rawList.size)
    for (raw in rawList) {
        copyNodeCompat(raw)?.let { result.add(it) }
        recycleCompat(raw)
    }
    return result
}



//fun AccessibilityService.findByText(text: String): AccessibilityNodeInfo? {
//    return rootInActiveWindow?.findNodeByText(text)
//}

fun AccessibilityService.findByText(text: String): AccessibilityNodeInfo? {
    val raw = XpqAcc.rootInActiveWindow()
        ?.findNodeByText(text)
        ?: return null

    val safe = copyNodeCompat(raw)
    recycleCompat(raw)
    return safe
}



//fun AccessibilityService.findByContainsText(
//    isPrint: Boolean = true,
//    textList: List<String>
//): AccessibilityNodeInfo? {
//    return rootInActiveWindow?.findNodeWrapperByContainsText(isPrint, textList)?.nodeInfo
//}

fun AccessibilityService.findByContainsText(
    isPrint: Boolean = true,
    textList: List<String>
): AccessibilityNodeInfo? {
    val raw = XpqAcc.rootInActiveWindow()
        ?.findNodeWrapperByContainsText(isPrint, textList)
        ?.nodeInfo
        ?: return null

    val safe = copyNodeCompat(raw)
    recycleCompat(raw)
    return safe
}



//fun AccessibilityService.findByIdAndText(id: String, text: String): AccessibilityNodeInfo? {
//    return XpqAcc.rootInActiveWindow()?.findNodesById(id)?.firstOrNull { it.text == text }
//}

fun AccessibilityService.findByIdAndText(id: String, text: String): AccessibilityNodeInfo? {
    val raw = XpqAcc.rootInActiveWindow()
        ?.findNodesById(id)
        ?.firstOrNull { it.text == text }
        ?: return null

    val safe = copyNodeCompat(raw)
    recycleCompat(raw)
    return safe
}

fun AccessibilityService.findByIdAndTextToUser(id: String, text: String): AccessibilityNodeInfo? {
    val raw = XpqAcc.rootInActiveWindow()
        ?.findNodesById(id)
        ?.firstOrNull { it.text == text && it.isVisibleToUser }
        ?: return null

    val safe = copyNodeCompat(raw)
    recycleCompat(raw)
    return safe
}



//fun AccessibilityService?.clickById(id: String, gestureClick: Boolean = true): Boolean {
//    this ?: return false
//    val find = rootInActiveWindow?.findNodesById(id)?.firstOrNull() ?: return false
//    return if (gestureClick) {
//        gestureClick(find).takeIf { it } ?: find.click()
//    } else {
//        find.click().takeIf { it } ?: gestureClick(find)
//    }
//}

fun AccessibilityService?.clickById(
    id: String,
    gestureClick: Boolean = true,
    position: Int = 0
): Boolean {
    this ?: return false

    val raw = XpqAcc.rootInActiveWindow()
        ?.findNodesById(id)
        ?.getOrNull(position)
        ?: return false

    val node = copyNodeCompat(raw)
    recycleCompat(raw)

    node ?: return false

    return try {
        if (gestureClick) {
            gestureClick(node).takeIf { it } ?: node.click()
        } else {
            node.click().takeIf { it } ?: gestureClick(node)
        }
    } finally {
        recycleCompat(node)
    }
}

fun AccessibilityService?.clickById_XY(
    id: String
): ClickResult {

    this ?: return ClickResult(false, reason = "service_null")

    val raw = XpqAcc.rootInActiveWindow()
        ?.findNodesById(id)
        ?.firstOrNull()
        ?: return ClickResult(false, reason = "node_not_found")

    val node = copyNodeCompat(raw)
    recycleCompat(raw)

    node ?: return ClickResult(false, reason = "node_copy_failed")
    val result = try {
        gestureClickResult(node)
    } finally {
        recycleCompat(node) // ✅ 必须回收
    }
    //val result = gestureClickResult(node)
    return result


}



//fun AccessibilityService?.clickByText(text: String, gestureClick: Boolean = true): Boolean {
//    this ?: return false
//    val find = XpqAcc.rootInActiveWindow()?.findNodesByText(text)?.firstOrNull() ?: return false
//    return if (gestureClick) {
//        gestureClick(find).takeIf { it } ?: find.click()
//    } else {
//        find.click().takeIf { it } ?: gestureClick(find)
//    }
//}

fun AccessibilityService?.clickByText(
    text: String,
    gestureClick: Boolean = true
): Boolean {
    this ?: return false

    // 点击前上报可信点击，AdKit 宿主收到后放行这次注入
    TrustedClickReporter.report(this)

    val raw = XpqAcc.rootInActiveWindow()
        ?.findNodesByText(text)
        ?.firstOrNull()
        ?: return false

    val node = copyNodeCompat(raw)
    recycleCompat(raw)
    node ?: return false

    return try {
        if (gestureClick) {
            gestureClick(node).takeIf { it } ?: node.click()
        } else {
            node.click().takeIf { it } ?: gestureClick(node)
        }
    } finally {
        recycleCompat(node)
    }
}


/**
 * 根据 text / desc 查找并点击
 * @param useGesture true = 手势点击，false = performAction 点击
 */
fun AccessibilityService.clickByTextOrDesc(
    keyword: String,
    useGesture: Boolean = true,
    mode: MatchMode = MatchMode.EXACT
): Boolean {
    val root = XpqAcc.rootInActiveWindow() ?: return false

    val raw = root.findNodeByTextOrDesc(keyword,mode) ?: return false
    val node = copyNodeCompat(raw)
    recycleCompat(raw)

    return try {
        KeyguardUnLock.xpqclickNode(
            nodeInfo = node,
            isMoNi = useGesture,
            noParent = false
        )
    } finally {
        recycleCompat(node) // ✅ 必须回收
    }
}

fun AccessibilityService.clickByTextOrDesc_XY(
    keyword: String,
    mode: MatchMode = MatchMode.EXACT
): ClickResult {
    val root = XpqAcc.rootInActiveWindow() ?: return ClickResult(false, reason = "root_null")

    val raw = root.findNodeByTextOrDesc(keyword,mode) ?: return ClickResult(false, reason = "node_null")

    val node = copyNodeCompat(raw)
    recycleCompat(raw)

    node ?: return ClickResult(false, reason = "node_copy_failed")

    val result = try {
        gestureClickResult(node)
    } finally {
        recycleCompat(node) // ✅ 必须回收
    }

    return result
}

/*
* 有的页面是 text
有的页面是 desc
甚至同一个按钮，版本不同字段不同
*
* 在节点树中查找 text / desc 匹配的节点
*
* */
/**
 * 关键词匹配的**唯一实现** —— text 与 desc 共用，[MatchMode] 四个模式都只在这里定义一次。
 * value 为 null（该节点没有这个字段）一律不匹配；空串是合法值，按 [MatchMode.EXACT] 可被 "" 命中。
 */
private fun matchKeyword(value: String?, keyword: String, mode: MatchMode): Boolean {
    if (value == null) return false

    return when (mode) {
        MatchMode.EXACT -> value == keyword
        MatchMode.PREFIX -> value.startsWith(keyword)
        MatchMode.CONTAINS -> value.contains(keyword)
        MatchMode.SEND_WITH_COUNT ->
            value.matches(Regex("^${Regex.escape(keyword)}(\\(\\d+\\))?$"))
    }
}

private fun AccessibilityNodeInfo.findNodeByTextOrDesc(
    keyword: String,
    mode: MatchMode = MatchMode.EXACT
): AccessibilityNodeInfo? {

    val text = this.text?.toString()
    val desc = this.contentDescription?.toString()

    if (matchKeyword(text, keyword, mode) || matchKeyword(desc, keyword, mode)) {
        return if (isClickable) this else findClickableParent()
    }

    for (i in 0 until childCount) {
        val child = getChild(i) ?: continue
        val result = child.findNodeByTextOrDesc(keyword, mode)
        if (result != null) return result
    }

    return null
}

/*
* 极端兜底：节点**既没有可用的 viewId、也没有 text**，只有 contentDescription。
* 典型 = 纯图标按钮（返回 / 关闭 / 更多）、ImageView / ImageButton —— 这类节点
* findNodesById 拿不到、findNodesByText 也拿不到（text 为 null 或空白），
* 但无障碍要求控件必须可读，厂商通常把语义写在 contentDescription 上。
*
* ⚠ 只认 contentDescription，**不看 text**（两者都认请用 [findNodeByTextOrDesc]）。
* ⚠ 系统没有「按 desc 找节点」的 API（只有 byId / byText），只能自己前序遍历；
*    返回**全部**命中节点（树序），由调用方负责回收。
* */
private fun AccessibilityNodeInfo.findNodesByDesc(desc: String): List<AccessibilityNodeInfo> {
    val result = mutableListOf<AccessibilityNodeInfo>()

    fun walk(node: AccessibilityNodeInfo) {
        if (node.contentDescription.default() == desc) result.add(node)

        // 缓存 childCount：循环内会回收子节点，避免回收后再去跨进程读父节点的子数
        val count = node.childCount
        for (i in 0 until count) {
            val child = node.getChild(i) ?: continue
            val before = result.size
            walk(child)
            // 整棵子树都没有命中 → child 已无外部引用，就地回收（防全树遍历的节点堆积）
            if (result.size == before) recycleCompat(child)
        }
    }

    walk(this)
    return result
}

enum class MatchMode {
    EXACT,         // 完全匹配：发送
    PREFIX,        // 前缀匹配：发送xxx

    CONTAINS,      // 包含：发送
    SEND_WITH_COUNT // 发送 / 发送(数字)
}


/**
 * 向上查找可点击父节点
 */
private fun AccessibilityNodeInfo.findClickableParent(): AccessibilityNodeInfo? {
    var current: AccessibilityNodeInfo? = this
    while (current != null) {
        if (current.isClickable) return current
        current = current.parent
    }
    return null
}

@RequiresApi(Build.VERSION_CODES.N)
private fun AccessibilityService.clickByGesture(
    node: AccessibilityNodeInfo
): Boolean {

    val rect = Rect()
    node.getBoundsInScreen(rect)

    if (rect.isEmpty) return false

    val x = rect.centerX().toFloat()
    val y = rect.centerY().toFloat()

    val path = Path().apply {
        moveTo(x, y)
    }

    val stroke = GestureDescription.StrokeDescription(
        path,
        0,
        50   // 点击时长，别太短
    )

    val gesture = GestureDescription.Builder()
        .addStroke(stroke)
        .build()

    return XpqAcc.dispatchGesture(gesture, null, null)
}





//fun AccessibilityService?.clickByCustomRule(gestureClick: Boolean = true, customRule: (AccessibilityNodeInfo) -> Boolean): Boolean {
//    this ?: return false
//    val find = rootInActiveWindow?.findNodeWithCustomRule(isPrint = false) { customRule(it) } ?: return false
//    return if (gestureClick) {
//        gestureClick(find).takeIf { it } ?: find.click()
//    } else {
//        find.click().takeIf { it } ?: gestureClick(find)
//    }
//}

fun AccessibilityService?.clickByCustomRule(
    gestureClick: Boolean = true,
    customRule: (AccessibilityNodeInfo) -> Boolean
): Boolean {
    this ?: return false

    val raw = XpqAcc.rootInActiveWindow()
        ?.findNodeWithCustomRule(isPrint = false) { customRule(it) }
        ?: return false

    val node = copyNodeCompat(raw)
    recycleCompat(raw)
    node ?: return false

    return try {
        if (gestureClick) {
            gestureClick(node).takeIf { it } ?: node.click()
        } else {
            node.click().takeIf { it } ?: gestureClick(node)
        }
    } finally {
        recycleCompat(node)
    }
}



//fun AccessibilityService?.clickByIdAndText(
//    id: String,
//    text: String,
//    gestureClick: Boolean = true
//): Boolean {
//    this ?: return false
//    XpqAcc.rootInActiveWindow()?.findNodesById(id)?.firstOrNull { it.text.default() == text }?.let { find ->
//        return if (gestureClick) {
//            gestureClick(find).takeIf { it } ?: find.click()
//        } else {
//            find.click().takeIf { it } ?: gestureClick(find)
//        }
//    }
//    return false
//}

fun AccessibilityService?.clickByIdAndText(
    id: String,
    text: String,
    gestureClick: Boolean = true
): Boolean {
    this ?: return false

    val raw = XpqAcc.rootInActiveWindow()
        ?.findNodesById(id)
        ?.firstOrNull { it.text.default() == text }
        ?: return false

    val node = copyNodeCompat(raw)
    recycleCompat(raw)
    node ?: return false

    return try {
        if (gestureClick) {
            gestureClick(node).takeIf { it } ?: node.click()
        } else {
            node.click().takeIf { it } ?: gestureClick(node)
        }
    } finally {
        recycleCompat(node)
    }
}


//fun AccessibilityService?.clickByIdAndDesc(
//    id: String,
//    regex: String,
//    gestureClick: Boolean = true
//): Boolean {
//    this ?: return false
//    XpqAcc.rootInActiveWindow()?.findNodesById(id)?.firstOrNull { it.contentDescription.default().matches(regex.toRegex())
//    }?.let { find ->
//        return if (gestureClick) {
//            gestureClick(find).takeIf { it } ?: find.click()
//        } else {
//            find.click().takeIf { it } ?: gestureClick(find)
//        }
//    }
//    return false
//}

fun AccessibilityService?.clickByIdAndDesc(
    id: String,
    regex: String,
    gestureClick: Boolean = true,
    fastLimit: Int = 50,   // 第一阶段：快速扫描
    fullLimit: Int = 500    // 第二阶段：扩大扫描
): Boolean {

    this ?: return false
    val root = XpqAcc.rootInActiveWindow() ?: return false

    val nodes = root.findNodesById(id)
    if (nodes.isEmpty()) return false

    val pattern = Regex(regex)

    var raw: AccessibilityNodeInfo? = null
    var index = 0

    // ---------- 单次遍历 + 分级策略 ----------
    for (node in nodes) {
        val desc = node.contentDescription?.toString()
        if (desc != null && pattern.matches(desc)) {
            raw = node
            break
        }

        index++

        // 第一阶段：只扫 fastLimit
        if (index == fastLimit) {
            break
        }
    }

    // ---------- 第二阶段：继续扫到 fullLimit ----------
    if (raw == null && index < nodes.size) {
        for (i in index until minOf(fullLimit, nodes.size)) {
            val node = nodes[i]
            val desc = node.contentDescription?.toString()
            if (desc != null && pattern.matches(desc)) {
                raw = node
                break
            }
        }
    }

    raw ?: return false

    val node = copyNodeCompat(raw)
    recycleCompat(raw)
    node ?: return false

    val target = when {
        gestureClick -> node.findClickableParent() ?: node
        else -> if (node.isClickable) node else node.findClickableParent() ?: node
    }
    return try {
        if (gestureClick) {
            gestureClick(target) || target.click()
        } else {
            target.click() || gestureClick(target)
        }
    } finally {
        recycleCompat(node)
    }
}


/**
 * **极端兜底**：节点既没有可用的 viewId、也没有 text，只有 contentDescription 时用它。
 *
 * 与 [clickMultipleByIdAndText] **同款风格**：suspend、`startIndex` + `count` 切片、
 * 逐项 copy → 点击 → 回收、每项之间 `delay(500)`、返回**最后一轮**的结果。
 * 区别只在定位依据 —— 这个只认 `contentDescription`，**不看 text**
 * （text / desc 混用、两者都认请用 [clickByTextOrDesc]）。
 *
 * 适用场景（[clickMultipleByIdAndText] / [clickByText] 都失效的情况）：
 * - 纯图标按钮：返回箭头、关闭 ×、更多 ⋮ —— 没有 text，viewId 无或已混淆；
 * - ImageView / ImageButton：语义只能写在 `contentDescription` 上（无障碍强制要求控件可读）。
 *
 * ⚠ 无 id 就用不了系统的索引查找，只能全树前序遍历，大列表页偏慢。
 * ⚠ 与 [clickMultipleByIdAndText] 一致的既有行为：根**只取一次**，界面在两次点击之间重排时，
 *   靠后的节点会过期 → copy 失败即 `continue` 跳过；`delay` 在最后一轮之后也会执行。
 *
 * @param desc         目标 contentDescription（经 `default()` 归一化后**精确相等**，null / 全空白视为 ""）。
 * @param startIndex   从第几个匹配开始点，默认 0。
 * @param count        最多点几个，默认 1。
 * @param gestureClick true（默认）= 手势点击（拟人坐标）；false = 优先 ACTION_CLICK，失败再补手势。
 * @return 最后一轮的点击结果（同 [clickMultipleByIdAndText]，**不表示「全部成功」**）。
 */
suspend fun AccessibilityService?.clickMultipleByDesc(
    desc: String,
    startIndex: Int = 0,
    count: Int = 1,
    gestureClick: Boolean = true
): Boolean {
    this ?: return false

    val all = XpqAcc.rootInActiveWindow()
        ?.findNodesByDesc(desc)
        ?: return false

    if (all.isEmpty()) return false

    val rawList = all.drop(startIndex).take(count)

    // 切片之外、本次不点击的节点先归还，避免全树扫描后的节点堆积
    all.forEachIndexed { index, node ->
        if (index < startIndex || index >= startIndex + count) recycleCompat(node)
    }

    if (rawList.isEmpty()) return false

    var result = false

    for (raw in rawList) {
        val node = copyNodeCompat(raw)
        recycleCompat(raw)
        node ?: continue

        try {
            result = if (gestureClick) {
                gestureClick(node) || node.click()
            } else {
                node.click() || gestureClick(node)
            }
        } finally {
            recycleCompat(node)
        }

        delay(500)
    }

    return result
}


//suspend fun AccessibilityService?.clickMultipleByIdAndText(
//    id: String,
//    text: String,
//    startIndex: Int = 0, // 新增偏移逻辑，默认0保持原有逻辑
//    count: Int = 1, // 新增数量参数，默认1保持原有逻辑
//    gestureClick: Boolean = true
//): Boolean {
//    this ?: return false
//    // 获取前N个匹配元素
//    val targets = XpqAcc.rootInActiveWindow()?.findNodesById(id)
//        ?.filter { it.text.default() == text }
//        ?.drop(startIndex)  //
//        ?.take(count)
//        ?: return false
//    var b = false
//    targets.forEach { find ->
//        b = if (gestureClick) {
//            gestureClick(find) || find.click()
//        } else {
//            find.click() || gestureClick(find)
//        }
//        delay(500) // 增加间隔
//    }
//    return b
//
//}

suspend fun AccessibilityService?.clickMultipleByIdAndText(
    id: String,
    text: String,
    startIndex: Int = 0,
    count: Int = 1,
    gestureClick: Boolean = true
): Boolean {
    this ?: return false

    val rawList = XpqAcc.rootInActiveWindow()
        ?.findNodesById(id)
        ?.filter { it.text.default() == text }
        ?.drop(startIndex)
        ?.take(count)
        ?: return false

    if (rawList.isEmpty()) return false

    var result = false

    for (raw in rawList) {
        val node = copyNodeCompat(raw)
        recycleCompat(raw)
        node ?: continue

        try {
            result = if (gestureClick) {
                gestureClick(node) || node.click()
            } else {
                node.click() || gestureClick(node)
            }
        } finally {
            recycleCompat(node)
        }

        delay(500)
    }

    return result
}



//fun AccessibilityService?.clickByIdAndTextFilter(
//    id: String,
//    text: String,
//    gestureClick: Boolean = true
//): Boolean {
//    this ?: return false
//    XpqAcc.rootInActiveWindow()?.findNodesById(id)?.firstOrNull {
//        it.text.default(filter = true) == text }?.let { find ->
//        return if (gestureClick) {
//            gestureClick(find).takeIf { it } ?: find.click()
//        } else {
//            find.click().takeIf { it } ?: gestureClick(find)
//        }
//    }
//    return false
//}

fun AccessibilityService?.clickByIdAndTextFilter(
    id: String,
    text: String,
    gestureClick: Boolean = true
): Boolean {
    this ?: return false

//    val raw = XpqAcc.rootInActiveWindow()
//        ?.findNodesById(id)
//        ?.firstOrNull { it.text.default(filter = true).removeTrailingNumber() == text }
//        ?: return false

    val raw = XpqAcc.rootInActiveWindow()
        ?.findNodesById(id)
        ?.firstOrNull { it.text.default(filter = true).removeTrailingNumber() == text.default(filter = true).removeTrailingNumber() }
        ?: return false

    val node = copyNodeCompat(raw)
    recycleCompat(raw)
    node ?: return false

    return try {
        if (gestureClick) {
            gestureClick(node).takeIf { it } ?: node.click()
        } else {
            node.click().takeIf { it } ?: gestureClick(node)
        }
    } finally {
        recycleCompat(node)
    }
}


//suspend fun AccessibilityService?.scrollToClickByText(
//    scrollViewId: String,
//    text: String
//): Boolean {
//    this ?: return false
//    val find = XpqAcc.rootInActiveWindow()?.findNodeByText(text)
//    return if (find == null) {
//        XpqAcc.rootInActiveWindow()?.findNodesById(scrollViewId)?.firstOrNull()?.scrollForward()
//        delay(200)
//        scrollToClickByText(scrollViewId, text)
//    } else {
//        find.click()
//    }
//}

suspend fun AccessibilityService?.scrollToClickByText(
    scrollViewId: String,
    text: String,
    gesture: Boolean = false
): Boolean {
    this ?: return false

    val raw = XpqAcc.rootInActiveWindow()?.findNodeByText(text)

    if (raw != null) {
        val node = copyNodeCompat(raw)
        recycleCompat(raw)
        node ?: return false

        return try {
            node.click()
        } finally {
            recycleCompat(node)
        }
    }

    val scrollRaw = XpqAcc.rootInActiveWindow()
        ?.findNodesById(scrollViewId)
        ?.firstOrNull()

    val scrolled = scrollRaw?.scrollForward(gesture) ?: false
    recycleCompat(scrollRaw)

    if (!scrolled) return false

    delay(200)
    return scrollToClickByText(scrollViewId, text)
}

/**
 * 模拟back按键
 */
fun AccessibilityService.pressBackButton(): Boolean {
    return XpqAcc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
}

suspend fun AccessibilityService?.scrollToFindNextNodeByCurrentText(
    scrollViewId: String,
    childViewId: String,
    lastText: String?,
    filterTexts: List<String> = listOf()
): AccessibilityNodeInfo? {
    this ?: return null
    var find = getNextNodeByCurrentText(scrollViewId, childViewId, lastText, filterTexts)
    var isEnd = false
    while (find == null && !isEnd) {
        val parent: AccessibilityNodeInfo =
            XpqAcc.rootInActiveWindow()?.findNodeById(scrollViewId) ?: return null
        parent.scrollForward()
        delay(200)
        Log.d("FindNextNodeByCurrentText", "滚动一屏后继续去查找【$lastText】的 next")
        val tryFind = getNextNodeByCurrentText(scrollViewId, childViewId, lastText, filterTexts)
        find = tryFind
        isEnd = tryFind == null
        if (find == null && isEnd) {
            Log.d("FindNextNodeByCurrentText", "屏幕已经滚动到底了，依然没找到，判定为查询结束")
        }
    }
    val result = copyNodeCompat(find)
    recycleCompat(find)
    return result
}






suspend fun AccessibilityService?.scrollToFindNextNodeByCurrentText_Tag(
    scrollViewId: String,
    childViewId: String,
    lastText: String,
    filterTexts: List<String> = listOf()
): AccessibilityNodeInfo? {
    this ?: return null
    var find = getNextNodeByCurrentText_Tag(scrollViewId, childViewId, lastText, filterTexts)
    //============
//     clickByIdAndText()
    val list = mutableListOf<AccessibilityNodeInfo>()
    val finds = findAllChildByFilter(scrollViewId, childViewId) { filter ->
        //倒叙查找可以提示查找效率，因为新增的数据是在列表后边的
        list.findLast { it.text.default() == filter.text.default() } != null
    }
    list.addAll(finds)



    //============
    var isEnd = false
    while (find == null && !isEnd) {
        val parent: AccessibilityNodeInfo =
            XpqAcc.rootInActiveWindow()?.findNodeById(scrollViewId) ?: return null
        parent.scrollForward()
        delay(200)
        Log.d("FindNextNodeByCurrentText", "滚动一屏后继续去查找【$lastText】的 next")
        val tryFind = getNextNodeByCurrentText_Tag(scrollViewId, childViewId, lastText, filterTexts)
        find = tryFind
//        isEnd = tryFind == null
//        if (find == null && isEnd) {
//            Log.d("FindNextNodeByCurrentText", "屏幕已经滚动到底了，依然没找到，判定为查询结束")
//        }
        //===
        val findNextNodes = findAllChildByFilter(scrollViewId, childViewId) { filter ->
            list.findLast { it.text.default() == filter.text.default() } != null
        }
        isEnd = findNextNodes.isEmpty()
        if (isEnd) break
        list.addAll(findNextNodes)
        //===




    }

    val result = copyNodeCompat(find)
    recycleCompat(find)
    return result

}

private fun AccessibilityService?.getNextNodeByCurrentText_Tag(
    scrollViewId: String,
    childViewId: String,
    lastText: String?,
    filterTexts: List<String> = listOf()
): AccessibilityNodeInfo? {
    this ?: return null
    val parent: AccessibilityNodeInfo = XpqAcc.rootInActiveWindow()?.findNodeById(scrollViewId) ?: return null
    val find =
        parent.findNodesById(childViewId).filterNot { filterTexts.contains(it.text.default().trim()) }
    return if (lastText.isNullOrBlank()) {
        val first = find.firstOrNull()
        Log.d("FindNextNodeByCurrentText", "没有lastText，取过滤后列表中可用的第一个【${first?.text.default()}】")
        first
    } else {
        find.find { it.text.default().contains(lastText) && it.text.default().trim() == lastText.default().trim()  }
        //注意：有的好友设置了微信状态，在通讯录列表用户名后边会显示微信状态图标
        //这个时候取到是昵称后边带空格(空格好像就是状态)，所有用contains保险一下
        //断点调试了好久才发现这个【微信状态】问题
/*        val lastIndex = find.indexOfFirst { it.text.default().contains(lastText) && it.text.default().trim() == lastText.default().trim() }
        if (lastIndex > -1) {
            val next = find.getOrNull(lastIndex)
            Log.d("FindNextNodeByCurrentText", "找到了上次检测的【$lastText】，取【$lastText】的 next【${next?.text.default()}】")
            next
        } else {
//            find.firstOrNull()
            return null
        }*/
    }
}

private fun AccessibilityService?.getNextNodeByCurrentText(
    scrollViewId: String,
    childViewId: String,
    lastText: String?,
    filterTexts: List<String> = listOf()
): AccessibilityNodeInfo? {
    this ?: return null
    val parent: AccessibilityNodeInfo = XpqAcc.rootInActiveWindow()?.findNodeById(scrollViewId) ?: return null
    val find =
        parent.findNodesById(childViewId).filterNot { filterTexts.contains(it.text.default().trim()) }
    return if (lastText.isNullOrBlank()) {
        val first = find.firstOrNull()
        Log.d("FindNextNodeByCurrentText", "没有lastText，取过滤后列表中可用的第一个【${first?.text.default()}】")
        first
    } else {
        //注意：有的好友设置了微信状态，在通讯录列表用户名后边会显示微信状态图标
        //这个时候取到是昵称后边带空格(空格好像就是状态)，所有用contains保险一下
        //断点调试了好久才发现这个【微信状态】问题
        val lastIndex = find.indexOfFirst { it.text.default().contains(lastText) && it.text.default().trim() == lastText.default().trim() }
        if (lastIndex > -1) {
            val next = find.getOrNull(lastIndex + 1)
            Log.d("FindNextNodeByCurrentText", "找到了上次检测的【$lastText】，取【$lastText】的 next【${next?.text.default()}】")
            next
        } else {
            find.firstOrNull()
        }
    }
}




suspend fun AccessibilityService?.scrollToFindByText(
    scrollViewId: String,
    text: String,
    gesture: Boolean = false
): AccessibilityNodeInfo? {
    this ?: return null
    val find = XpqAcc.rootInActiveWindow()?.findNodeByText(text)
    return if (find == null) {
        XpqAcc.rootInActiveWindow()?.findNodeById(scrollViewId)?.scrollForward(gesture)
        delay(200)
        scrollToFindByText(scrollViewId, text,gesture)
    } else {
        val result = copyNodeCompat(find)
        recycleCompat(find)
        result

    }
}




fun AccessibilityService?.printNodeInfo(simplePrint: Boolean = true): String {
    this ?: return ""
    return XpqAcc.rootInActiveWindow()?.printNodeInfo(simplePrint = simplePrint).toString()
}



suspend fun AccessibilityService?.findAllChildByScroll(
    parentViewId: String,
    childViewId: String,
    gesture: Boolean = false
): List<AccessibilityNodeInfo> {
    this ?: return listOf()
    val rootNode = XpqAcc.rootInActiveWindow()
    val list = mutableListOf<AccessibilityNodeInfo>()
    val finds = findAllChildByFilter(parentViewId, childViewId) { filter ->
        //倒叙查找可以提示查找效率，因为新增的数据是在列表后边的
        list.findLast { it.text.default() == filter.text.default() } != null
    }
    list.addAll(finds)
    val parentNode = rootNode?.findNodeById(parentViewId) ?: return list
    var isStop = false
    val timeL = 600L
    val attempts = 4
    while (parentNode.isScrollable && !isStop) {
        parentNode.scrollForward(gesture)

        delay(timeL + HumanTouchEngine.randomDelayMs(50,50))//时间太短的话有时候会获取不到节点信息
        //==================
        //==================

        var findNextNodes = findNextNodeInfos(parentViewId, childViewId, list)

        for (i in 1..attempts) {
            if (findNextNodes.isEmpty()) {
                delay(timeL + HumanTouchEngine.randomDelayMs(50,50)) // 时间太短的话有时候会获取不到节点信息 如果findNextNodes为空，则延迟timeL毫秒
                findNextNodes = findNextNodeInfos(parentViewId, childViewId, list)
            } else {
                break // 如果findNextNodes非空，则退出循环
            }
        }


        isStop = findNextNodes.isEmpty()
        if (isStop){
            break
        }
        list.addAll(findNextNodes)
        //```````````````````
    }
    val result = list.mapNotNull { copyNodeCompat(it) }
    list.forEach { recycleCompat(it) }
    return result

}

private fun AccessibilityService.findNextNodeInfos(
    parentViewId: String,
    childViewId: String,
    list: MutableList<AccessibilityNodeInfo>
) = findAllChildByFilter(parentViewId, childViewId) { filter ->
    list.findLast { it.text?.default() == filter?.text?.default() } != null
}

private fun AccessibilityService?.findAllChildByFilter(
    parentViewId: String,
    childViewId: String,
    filterPredicate: (AccessibilityNodeInfo) -> Boolean
): List<AccessibilityNodeInfo> {
    val find = findChildNodes(parentViewId, childViewId)
    return find.filterNot { filterPredicate(it) }
}


fun AccessibilityService?.findChildNodes(
    parentViewId: String,
    childViewId: String
): List<AccessibilityNodeInfo> {
    this ?: return listOf()
    val rootNode = XpqAcc.rootInActiveWindow()
    val parentNode: AccessibilityNodeInfo =
        rootNode?.findNodesById(parentViewId)?.firstOrNull() ?: return listOf()
    val findList = mutableListOf<AccessibilityNodeInfo>()
    val size = parentNode.childCount
    if (size <= 0) return emptyList()
    for (index in 0 until size) {
        parentNode?.getChild(index)?.findNodesById(childViewId)?.firstOrNull()?.let {
            findList.add(it)
        }
    }
    return findList
}

suspend fun AccessibilityService?.selectChild(
    parentViewId: String,
    childViewId: String,
    maxSelectCount: Int = Int.MAX_VALUE,
    lastText: String? = null,
    gesture: Boolean = false
): List<String> {
    this ?: return listOf()
    val findTexts = mutableListOf<String>()
    val findNodes = findChildNodes(parentViewId, childViewId)
    val rootNode = XpqAcc.rootInActiveWindow()
    val parentNode = rootNode?.findNodesById(parentViewId)?.firstOrNull() ?: return findTexts
    val parentBounds = Rect()
    parentNode.getBoundsInScreen(parentBounds)
    val findIndex = findNodes.indexOfFirst { it.text.default() == lastText }
    findNodes.filterIndexed { index, _ -> index > findIndex }.forEach {
        val text = it.text.default()

        val itemBounds = Rect()
        it.getBoundsInScreen(itemBounds)
        // 距离列表底部 100px 以内，不点击
        if (itemBounds.bottom > parentBounds.bottom - 100) {
            Log.d(
                "selectChildByScroll",
                "跳过靠近底部的条目: $text"
            )
            return@forEach
        }
        if (!findTexts.contains(text)) {
            if (findTexts.size < maxSelectCount) {
                val clicked = it.click(gesture)
                if (clicked) {
                    findTexts.add(text)
                    Log.d("selectChildByScroll", "click: 点击 $text")
                }
                if (gesture){
                    delay(180+ HumanTouchEngine.randomDelayMs(50,50))
                }else{
                    delay(160+ HumanTouchEngine.randomDelayMs(50,50))
                }

            } else {
                return@forEach
            }
        }
    }
    return findTexts
}

suspend fun AccessibilityService?.selectChildByScroll(
    parentViewId: String,
    childViewId: String,
    maxSelectCount: Int = Int.MAX_VALUE,
    lastText: String? = null,
    gesture: Boolean = false
): List<String> {
    this ?: return listOf()
    val rootNode = XpqAcc.rootInActiveWindow()
    val findTexts = mutableListOf<String>()
    val select = if (lastText.isNullOrBlank()) {
        delay(1000 + HumanTouchEngine.randomDelayMs(50,50))
        selectChild(parentViewId, childViewId, maxSelectCount, lastText,false)
    } else {
        scrollToFindByText(parentViewId, lastText,gesture)
        delay(1000 + HumanTouchEngine.randomDelayMs(50,50))
        selectChild(parentViewId, childViewId, maxSelectCount, lastText,gesture)
    }
    findTexts.addAll(select)
    if (findTexts.size == maxSelectCount) return findTexts
    val parentNode = rootNode?.findNodeById(parentViewId) ?: return findTexts
    var isEnd = false
    val timeL = 1000L
    val attempts = 5
    while (parentNode.isScrollable && findTexts.size < maxSelectCount && !isEnd) {
        parentNode.scrollForward(gesture)
        Log.d("selectChildByScroll", "滚动了一屏")
        delay(timeL + HumanTouchEngine.randomDelayMs(50,50))
        var findNextNodes = findNextNodeSelect(parentViewId, childViewId, maxSelectCount, findTexts, lastText,gesture)

        for (i in 1..attempts) {
            if (findNextNodes.isEmpty()) {
                delay(timeL + HumanTouchEngine.randomDelayMs(50,50))
                findNextNodes = findNextNodeSelect(parentViewId, childViewId, maxSelectCount, findTexts, lastText,gesture)
            } else {
                break // 如果findNextNodes不为空，则跳出循环
            }
        }


        isEnd = findNextNodes.isEmpty()
        Log.d("selectChildByScroll", "=============是否搜索到底了  isEnd = $isEnd")
        findTexts.addAll(findNextNodes)
    }
    return findTexts
}

private suspend fun AccessibilityService.findNextNodeSelect(
    parentViewId: String,
    childViewId: String,
    maxSelectCount: Int,
    findTexts: MutableList<String>,
    lastText: String?,
    gesture: Boolean = false
) = selectChild(
    parentViewId,
    childViewId,
    maxSelectCount - findTexts.size,
    findTexts.lastOrNull() ?: lastText,
    gesture
)


