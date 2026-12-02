# XpqUtils 长期记忆（索引 + 硬规则）

> 细节（原因、实测证据、AOSP 行为）见同目录 **TECH_NOTES.md**；按日过程见 `YYYY-MM-DD.md`。

## 必须遵守的硬规则
- **加固项目里 UserService 不能进关键路径**（会加载宿主 dex + 建宿主 Application → 绑定必超时）；走 shell 通道。
- `XpqAdbShell` 的 binder 绑定**必须异步**（回调在主线程，linkToDeath 只连上后建立）；shell 批量**禁止循环逐条 exec**（每次 fork 一个 sh，`input` 每条一个 ART 进程）。
- 取根 / 点击**一律走 `XpqAcc.*` 门面**（只有取根与手势和通道相关；`currentService()` 不改点击通道）。
- UIA 模式下 `proxyService` 是空壳 → `context`/`resources` 会 NPE，用 `LibCtxProvider.appContext`。
- **异步回调里用 Activity 必须先查 `isFinishing || isDestroyed`**，`dialog.show()` 包 `runCatching`（否则 `BadTokenException` 直接崩应用）。
- 弹窗按钮文字色**显式设** `0xFF212121`；`setView` 的内容排在列表**下方**（要放上方就做列表第 0 行）。
- 无障碍名单：`flattenToString()` 长式 vs `getId()` 短式，**必须过 `canonicalComponent()`**；批量改写走 `Collection` 版，别循环。
- `@Readable(maxTargetSdk)` 的 Secure 键在 targetSdk=37 下**必炸**（`ENABLED_INPUT_METHODS` 改 `InputMethodManager`）；改清单要跑 `assembleDebug`。
- 悬浮窗只能靠 **shell `appops set … SYSTEM_ALERT_WINDOW allow`**；**重装 APK 会清掉该授权**。
- 阻塞能力由库自己切后台：保留同步版 + `xxxAsync`（`Handler(mainLooper).post` 回主线程）；线程池不借 `AppExecutors`（单线程会堵）。
- 内置 ADB 冷启动：`ensureConnected` 必须**单飞 + 等结果**（不能把「别人正在连」当「连不上」）；宿主 UI 要**轮询**（500ms ≤10s）而非只查一次。
- 配对通知的**最终形态是提交版**（RemoteInput 按钮）；「整条通知可点弹 Activity」已被用户否决，**别再改回**。
- 新增点击同族函数**先照抄已有骨架**（suspend/参数/每轮重新取根/返回最后一轮）；`gestureClick` 恒 true，后面的 `node.click()` 是死代码。
- Edit 工具：同一文件多处修改**串行**；`old_string` 不跨越到下一个成员声明（会静默删掉函数签名）。

## 关键落点
- 引擎/通道：`XpqAcc.applyEngineMode` / `connectUiAutomation` / `XpqSidecar.ensureStarted` / `XpqAdbShell.ensureConnected`。
- 无障碍名单：`AccessibilityEnableHelper`（唯一写入实现）。
- 悬浮窗：`ext/utils/safecheck/OverlayPermissionHelper`；`finishConnect` 中排在 `DynamicIslandFloatWindow.autoInit()` **之前**。
- 配对：`shell/AdbPairingService`（通知 + `RemoteInput`）、`AdbPairOverlay`（浮窗）、`XpqAcc.startPairingFlow`（选择框 + 缺权限时申请）。
- 排障入口：`logcat | grep "启动恢复引擎模式|XpqAdbShell|XpqSidecar"`；`success=true` 后应有 `Registering UiTestAutomationService`。
