# XpqUtils 长期记忆（压缩版；完整过程见 .workbuddy/memory/YYYY-MM-DD.md）

## 加固与 Shizuku
- UserService **不能放关键路径**：app_process 会加载宿主 dex + 建宿主 Application，加固后壳 Application 崩 / dex 加密 → 绑定必超时。方案 = 走 shell 通道（不碰宿主 dex）。
- `execViaNewProcess`：AIDL `IShizukuService.newProcess`（反射 `ShizukuProvider.getBinder()`）→ 兜底反射 private static `Shizuku.newProcess`。流是 **ParcelFileDescriptor**，须 `AutoCloseInputStream` 包。
- `UiAutomation.executeShellCommand` 走不通（自研 connection 只有 connect/disconnect）；UIA 注册在 **App 进程内**，与 UserService 无关。
- **bind 必须异步**：`timeoutMs` 只约束后台绑定；回调经 MAIN_HANDLER = 主线程。linkToDeath 仅连上后建立 → 「起来前就崩」只能等超时。
- 加固检测以**行为判定**（UserService 能否绑定）为主，壳特征扫描只做日志。
- shell 批量：**每次 exec fork 一个 sh**；大头是 `input`（每条一个 ART 进程 50~150ms）。禁止循环逐条 exec。

## 双通道（无障碍 / UiAutomation）
- 只有**取根**与**手势**与通道相关，统一走 `XpqAcc.rootInActiveWindow()` / `dispatchGesture`；节点级 API 天然跨通道。
- UIA 事件靠**桥接**：反射宿主里声明 BIND_ACCESSIBILITY_SERVICE 的子类手动 new → `setOnAccessibilityEventListener` → `dealEvent`。listener **单槽覆盖式**（宿主再 set 会顶掉）。两模式 packageNames 过滤都没生效。
- `currentService()` = `instance ?: proxyService`，只决定返回哪个实例、**不改点击通道**。纪律：取根/点击一律走 `XpqAcc.*` 门面。
- UIA 模式**没有**真实无障碍实例（`UiAutomationService` 在 system_server）；`proxyService` 空壳，`context`/`resources` 会 NPE → 用 `LibCtxProvider.appContext`。
- **单槽互斥**：`driver` 单个 `@Volatile`，last-write-wins，`use()` 双向互踢。「双活」= Shizuku + 宿主无障碍在系统侧开着（MMKV `KEY_UIA_ENABLE_HOST_ACC`），代价 = 事件双跑。
- **Service 生命周期回调在 UIA 模式静默**。补偿：桥接后把 `uiAutomationComponentCallbacks`（**ComponentCallbacks**）注册到 Application，注销点 `teardownUiAutomationBridge`（成对）；只订阅 config、**刻意不订阅 onTrimMemory**。转发服务方法本身 ⇒ 宿主已有 override 零改动生效。
- `Application` 本来就收 config/trim，`collectComponentCallbacks` 含 `mAllApplications + mServices`（⚠ config 那条 `includeUiContexts=false` ⇒ **不含 Activity**）；库这条链路唯一价值 = 送到**宿主服务实例**。宿主 override 不调 super → 别人注册的收不到。

## 弹窗（XpqAcc 内 AlertDialog）
- 一律 `Theme_DeviceDefault_Light_Dialog_Alert` + `decorView.isForceDarkAllowed = false`（29+）。
- 按钮文字色**必须显式设** `0xFF212121`（MIUI/EMUI 会改浅）；`getButton` 在 `show()` 前为 null。
- `setView` 与 `setSingleChoiceItems` 可共存；`setMessage` 与列表互斥。⚠ **`setView` 内容排在列表下方** → 想显示在选项上方就做成列表第 0 行。
- 「开启随选朗读」（Shizuku 模式始终显示，`KEY_SELECTTOSPEAK_ENABLE`）：传了 `enableServiceString` 则本行**只读**。它开着时「同时开启无障碍服务」行隐藏、值**不写回 MMKV**（独占 vs 增量，互斥是有意的）。
- 无障碍模式「确定」按 `WRITE_SECURE_SETTINGS` 分流：有权限 → 后台开启 + 轮询等 `instance`（**超时也算失败**）；否则跳系统设置。
- `showEngineModeDialog`：`onUIASuccess`/`onUIAFail` 对称、**两种模式**都触发；`onConfirm(mode)` 只在「无障碍（含失败）」与「Shizuku 模式**失败**」触发；`onCancel` 只认「取消」。失败统一 `notifyFail`。
- **异步回调里弹窗必须先查 Activity 存活**：宿主可能已 `finish`/重建 → `BadTokenException` 在无 try/catch 主线程回调里 **崩应用**（趣安卓 8.0.47 实测）。`isFinishing || isDestroyed` → toast + return；`show()` 包 `runCatching`。**凡"捕获 Activity 后延迟使用"照此办理**；`LibCtxProvider` 的 ActivityLifecycleCallbacks 是空实现。

## 内存回调在 API 34+
- `onLowMemory()` 注释明写 "Since API level 34 this is never called" → 死代码。
- `onTrimMemory` 只剩 `UI_HIDDEN`(20)、`BACKGROUND`(40) 未废弃；前台型进程 `level >= 40` **直接 return**。本项目可见面是悬浮窗 → `UI_HIDDEN` 来得早。

## 无障碍「已启用名单」（已收口）
- **写入唯一实现 = `AccessibilityEnableHelper`**（门面只委托）。批量走「目标集合 + 名单只写一次」`enableAccessibilityServices(ctx, Collection, exclusive)` / `disableAccessibilityServices(ctx, Collection)`，别循环调单元素版。
- secure 名单 = 输入（可能含脏数据），解析唯一入口 `parseEnabledServices`；**AMS 列表 = 名单 ∩ 已安装**。
- 名单 `flattenToString()` 是**长式**，`AccessibilityServiceInfo.getId()` 是**短式** → 不能字符串相等。归一化唯一入口 `canonicalComponent()`，输出统一长式，内部比较走 `containsComponent`/`withoutComponent` —— 否则重复追加、关不掉、独占回读误报残留。
- `getEnabledAccessibilityServiceList` 含通配 `FEEDBACK_ALL_MASK` → 连 `feedbackType = 0` 也返回。⚠ **Android 14 才加**（13 及更早静默漏）。
- 三道静默清空 AM 列表的闸：`suppressingAccessibilityServicesLocked()`（UIA 注册且 flags 不含 `FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES`(0x1)，本库传了不受影响）/ `getServiceLocked()` 为 null / proxy device 另一条实现。
- 严格版 `onlyWhiteAccessibilityIsEnabled` 用 **AMS 列表**判 size==1（secure 名单含卸载残留会失真）。
- 排查：AOSP **服务端**源码不在 SDK 里，查 `aosp-mirror/platform_frameworks_base` 的 `services/accessibility/...`（`android-<ver>.0.0_r1`、`android14-release`、`main`），逐版本比对定位引入代。

## Android 14+ `@Readable(maxTargetSdk)`
- targetSdk=37 下凡 `maxTargetSdk` 有限的 Secure 键**一律必炸**（检查在客户端进程内）。踩中 `ENABLED_INPUT_METHODS`(33) → 改 `InputMethodManager.getEnabledInputMethodList()`。同族：`DISABLED_SYSTEM_INPUT_METHODS`、`QS_TILES`(33)、`DATA_ROAMING`(32)。**不受限**：`DEFAULT_INPUT_METHOD`、`ACCESSIBILITY_ENABLED`、`ENABLED_ACCESSIBILITY_SERVICES`、`ENABLED_NOTIFICATION_LISTENERS`。查注解用 `sources/android-36/…/Settings.java`（`android-14` 那份缺注解）。

## `<queries>` 清单
- 内嵌 `<provider>` **按 authority 匹配**且 `android:authorities` **必填**；写类名 AAPT 报 `missing required attribute`，补上也无用。跨包用 `<package>`/`<intent>`。本库**不需要** Shizuku provider 声明（同包不过滤）。
- **改清单必须跑 `processDebugManifest`/`assembleDebug`**：`compileDebugKotlin` 不碰清单。

## 定位 Shizuku 管理器
- manager 的 `MainActivity` exported 但**无 intent-filter** → `queryIntentActivities` 扫不到，跳转**只能**显式 `ComponentName`。
- 包名可零配置反查：manager 恒声明字面量 action `rikka.shizuku.intent.action.REQUEST_BINDER` → `<queries>` 加该 `<intent>`（+ CATEGORY_DEFAULT）即可见。`IShizukuService`(13.1.5) **没有**返回管理器包名的方法。
- `openShizuku` 顺序：本包 `Class.forName` → 探针反查 + 显式跳转 → 注册候选 + 官方包名 → 兜底扫可见应用 → 退候选启动页。

## 点击扩展函数的陷阱
- `gestureClick(node)`（GestureExt.kt:17）**恒 true** ⇒ `gestureClick(node) || node.click()` 里 `node.click()` 是**死代码**，`.takeIf { it }` 同理。
- ⇒ `clickMultipleByIdAndText` 返回值 ≈「是否走过一轮」；`var result` 每轮覆盖 = 只反映**最后一轮**。形参 `gestureClick: Boolean` 与扩展函数**同名遮蔽**。
- `rawList` 只取一次：点击后重排 → 节点过期 → `copyNodeCompat` 失败被 `continue` **静默跳过**；连点多个应**每轮重新取根**。
- `clickByIdAndTextFilter` 两侧都 `default(filter = true) + removeTrailingNumber()`；`clickMultipleByIdAndText` 是**原样精确**比较。

## 新增同族函数
- **先照抄已有那一个的骨架**：suspend 与否、参数形状（`startIndex`/`count`/`gestureClick`）、`copyNodeCompat → 点击 → recycleCompat`、每轮 `delay(500)`、返回最后一轮结果。⚠ 教训：`clickMultipleByDesc` 第一版自创非 suspend 单点 + `MatchMode`，被否。
- 只换数据源：desc 版 = `contentDescription.default() == desc`，**不看 text**；无系统 byDesc API，配套 private `findNodesByDesc`（前序遍历，未命中子树回收 child）。

## 悬浮窗权限（SYSTEM_ALERT_WINDOW，appops）
- `canDrawOverlays()` = 查 `OP_SYSTEM_ALERT_WINDOW` 的 appops 模式 ⇒ `pm grant` 无效、Secure 表无此键、无障碍/UIA 无 `MANAGE_APP_OPS_MODES`。**唯一自动通道 = shell**：`appops set <pkg> SYSTEM_ALERT_WINDOW allow`。
- `OverlayPermissionHelper`：已授权短路不 fork；回读用 `canDrawOverlays`。⚠ `OP_SYSTEM_ALERT_WINDOW`(int) `@hide`、`checkOpNoThrow(String,…)` `@FlaggedApi`，都别用。
- `finishConnect` 中**必须排在 `DynamicIslandFloatWindow.autoInit()` 之前**（autoInit 是异步 post）；失败只记日志。
- **验证**：`appops get` → `allow` 已授权；`default; rejectTime=…` = 未授权（rejectTime 是历史）。别在 logcat 找证据；别用 `dumpsys window` 有无浮窗当判据（`autoInit()` 第二行 `if (!DynamicIslandStore.isEnabled()) return`）。
- **重装 APK 会清掉该 appops 授权**（实测 rejectTime = firstInstallTime），别假设「上次授过还在」。

## 阻塞型能力的对外形态
- 含 shell / sleep / binder 连接的**阻塞**能力由库自己切后台：**保留同步版**（KDoc 标阻塞）+ `xxxAsync(time, onResult)`（`@JvmStatic @JvmOverloads`，`onResult` 经 `Handler(mainLooper).post`）。
- 线程池**不借 `AppExecutors`**（共享单线程，长 sleep 会堵）：独立单线程 executor + daemon。`AliveUtils.toast` 自带切主线程。
- `enableAccessibilityServiceOnly(..).success == false` **立即返回**，不白等。

## 内置 ADB 冷启动竞态（已修）
- 顺序：`LibCtxProvider.onCreate` → `XpqAdbShell.autoConnect()`（先占节流窗口）→ `Application.onCreate` → `applyEngineMode(UIAUTOMATION)` → `connectUiAutomation` → `XpqSidecar.ensureStarted`。
- 旧 `ensureConnected()` 拿 15s 节流当判据，**把「另一线程正在连」当「连不上」直接 false** → UIA 判 `内置 ADB 未连接` 并**放弃（无重试）** → UIA 永不注册。症状：shell 正常、图标一直 ×、`辅助服务:×`、节点操作全废。
- 修法：**单飞 + 等结果**（`ReentrantLock`+`Condition`，连中最多等 12s 再回读）；节流只对**失败**计时（`lastFailAt`）。
- 宿主侧：连接是异步的 → 可见时 500ms 轮询（≤10s）连上再翻 √，别只查一次。
- 排查：`logcat | grep "启动恢复引擎模式|XpqAdbShell|XpqSidecar"`；`success=true` 后应有 `Registering UiTestAutomationService`。

## 内置 ADB 配对通知（AdbPairingService）
- **通知里放不了常驻输入框**：`RemoteViews` 禁 `EditText`，`RemoteInput` 必须先点 action 才展开。
- **最终形态（勿再改）**：「找到配对服务，请输入配对码 / 端口 xxx（在通知栏输入，别离开设置页）」+ 右侧「输入配对码」按钮（`RemoteInput`）。⚠ 试过「整条通知可点 → 弹 `AdbPairInputActivity`」，用户明确要求**回退**（Activity 与 `XPQTheme.PairInputDialog` 已删）。
- 保留的非样式改动（别当回归）：`RESULT_ID = NOTIFICATION_ID + 1`（`stopSelf()` 会连结果一起撤）、等待态「取消」action、统一走 `XpqAdbShell.pair/connectAfterPair`、`canNotify()`/`stop()`、`Action.icon` 不用 `null`。
- 配对方式选择框：**无论权限状态都先弹**，缺权限的选项选中后才申请（通知 = `requestPermissions` + 轮询 `canNotify()` 自动续跑；悬浮窗 = 有 shell 静默 `appops set`，否则跳系统页）。条目用「主标题 + 灰色副标题」两行式（`setAdapter` + 自建 LinearLayout）。

## 编辑工具纪律
- Edit 的 `old_string` **不要跨越到下一个成员声明**（带 `fun xxx(..) {` 当锚点却忘写回 → **静默删掉整个函数签名**）；定位用「目标块末尾几行」。同一文件多处修改**串行**，不同文件可并行。
