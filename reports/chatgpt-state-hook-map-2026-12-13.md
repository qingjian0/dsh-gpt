# ChatGPT 1.2026.335 状态与菜单逆向映射（2026-12-13）

## 目标与实现基线

- 目标包：`com.openai.chatgpt`
- 静态样本：`ChatGPT_1.2026.335.apks` 对应的 DEX / Valdi QuickJS 资产
- 安装模块：本仓库 `app/` 的 libxposed / LSPosed 模块
- 本轮 UI 基线：`main` 的 DSH-GPT Material 3 控制台；聊天内浮动入口深链到 Hook 页的“ChatGPT 状态”分区
- 本报告区分已确认调用链、仅有字符串/序列化证据的线索，以及仍待真机观察的环节

## 1. 文本发送按钮：已确认的业务门槛

静态字节码确认文本 Composer 的主状态来自 `composer.submitEnabled`，不是 `pk51`。

```text
ConversationView.viewModel.composer
  ├─ ConversationView:78
  │    └─ composer != null && composer.submitEnabled
  │         └─ prepareForResponse()
  │         └─ composer.onSubmit(value)
  └─ ConversationView:181
       └─ setViewModelProperties(composer)
            └─ MessageComposerView.viewModel
                 ├─ resolvePrimaryAction() [MessageComposerView:387]
                 │    └─ disabled = !viewModel.submitEnabled
                 ├─ renderAction() [MessageComposerView:413]
                 │    └─ acceptsInput(generation)
                 │    └─ current action id / menu / onPress identity
                 │    └─ disabled 与 value 一致性检查
                 └─ submit(generation) [MessageComposerView:453]
                      └─ acceptsInput && submitEnabled
                           └─ isCurrent(generation)
                           └─ viewModel.onSubmit(value)
```

结论：按钮灰态与点击后的提交是同一状态链，但并非单一布尔值。仅修改 Android View 的 enabled/clickable 不会重建已经被 QuickJS 移除的回调，也不会自动满足 `inputSession`、`replacement`、generation 和动作身份检查。

当前模块在 Valdi 根 ViewModel / NativeBridge 交接处只读观察 Composer，并记录 `primaryAction.loading`、`disabled`、`touchEnabled`、`replacement`、`onSubmit` / `onPress` 是否存在。发送按钮的 Compose 构造参数、clickable enabled 参数和 Android View 状态也只观察、不改写。原因：`submitEnabled` 同时参与空输入、输入会话、动作身份与最终提交校验；无条件设为 true 会破坏业务门槛，不能作为通用修复。

## 2. “＋”附件菜单：已确认的能力条件和 dispatch 边界

`ComposerAttachmentPlugin:20` 构造附件菜单 section，传入：
- `identity`
- `sources`
- `enabled = state.canPick && !state.busy`
- `onSelect`
- `hold`（仅当 `canPick`、非 busy 且 `pickRecentPhotos` 回调存在时创建）

`ComposerAttachmentPlugin:41` 同时把附件托盘状态送入 `ComposerAttachmentTrayView`，包括 `identity`、`leadingAttachment`、`items`、`busy`、`message`、`onRemove`、`presentation` 和图片相关属性。

`ComposerMenuView` 的菜单会话还带独立身份/宿主校验：
- :33 在组件未销毁、session、viewModel identity、host 均匹配后，先关闭菜单，再转发选择回调；
- :40 创建 `ComposerMenuContentView`，传入 identity、resolve、anchor、onDismiss；
- :42 只有 session 与 identity 匹配时才返回当前 resolve 结果；
- :108 将 plus 按钮的 `onPress` 绑定到 open，并绑定触摸开始/结束回调。

因此菜单项不可用至少有 `canPick`、`busy`、来源列表及回调存在性几类独立状态；不能把所有项目强制设为 enabled，也不能只根据 callback 非空认定可用。

本分支的 Valdi 探针现观察 `enabled / disabled / canPick / busy / sources / entries / items / identity / session / host`，并单独观察 `onSelect / onHold / onLongPress / onPress` 回调存在性与调用栈位置。菜单节点的 `text / label / title / accessibilityLabel` 仅用于归类 camera/photo/file/voice/location/library 等项目，事件只写类别，不保存原始文案；集合值只记录数量，不保留来源名称、附件内容或用户数据。尚待真机捕获每个具体菜单项的实际 node identity 与 leaf callback 目标。

## 3. 用量提示：已确认和未确认内容

已确认：
- `pt3` 是序列化 descriptor，包含 `hasSeenSoftLimitModal`、`userMessageCount`、`hasUserLoggedInBefore`、`hasAcceptedNoAuthDisclosure` 等字段名；这本身不是额度计算器或额度恢复入口。
- `os3` 注册 `no_auth_rate_limit_count`，默认值 10；这是一个配置项，不能直接解释为当前账号剩余消息额度。
- `pk51` 枚举字符串为 `VoiceIntegratedUxOff`、`VoiceIntegratedUxLoading`、`SendEnabled`、`SendDisabled`、`Stop`。当前交叉引用证据不足以把它连接到文本 Composer；不作为文本发送 Hook 入口。
- QuickJS 的 `FirstRateLimitContent` 对 `upgrade`、`dismiss`、`close` 分发动作，属于 first-rate-limit NUX 展示路径。

DEX 字符串池还出现 `RateLimitBottomSheetRenderer`、`ComposerRateLimitBottomSheetImpl`、`UsageLimitsContent`、`UsageLimitsScreen`。字符串存在不等于已确定其类/方法签名；本轮没有把这些字符串直接当作通用 quota 状态写入点。

当前模块对识别到的 Android Dialog 和 Compose rate-limit sheet 只记录观察事件，保留原始提示展示；不再 dismiss Dialog，也不跳过 Compose renderer。这样能保留真实额度反馈，避免把客户端隐藏提示误报为额度恢复。模块不修改账号额度、服务端响应或 HTTP 429 判定。

## 4. DSH-GPT 最新 UI 与控制台接入

- 保留当前 Material 3 底部导航：概览 / API / 工具 / Hook。
- 聊天内 DSH 浮动入口打开现有 MainActivity，并深链到 Hook 页的“ChatGPT 状态”分区。
- Hook 控制台新增 ChatGPT 状态分区，将发送/Composer、＋菜单、用量提示事件分组展示。
- 精确 DEX 检查支持 `com.openai.*`、`defpackage.*` 和单个混淆短类名；同一命名策略已贯通 UI、API、Provider、DEX 引擎和 Hook 规则解析器，避免发现结果无法保存为观察规则。
- 原始动态 Hook 总开关仍只控制动态规则，不会被误写成关闭/开启全部内置 Hook。

## 5. 本轮代码改动

- 将浮动入口、发送/Composer 探针、附件菜单探针、额度 UI 观察器和 Valdi 探针接入最新主线 `MainModule`。
- 增加“ChatGPT 状态”控制台分区和浮动入口深链。
- 扩充 Valdi 菜单属性观察，包含 `onSelect` / `onHold` 回调和来源/条目集合数量。
- 精确类检查已从 UI 贯通到 HookConfigParser；测试覆盖混淆类名允许与无关命名空间拒绝。
- 不修改真实服务端配额状态；菜单项仍遵循原始 capability 和 callback。

## 6. 剩余验收

1. 在目标设备上打开 ChatGPT，分别触发可输入、空输入、发送中、提交失败、账号达到真实额度等状态，读取原始状态观察事件；当前分支不再覆盖 `submitEnabled`。
2. 点击 plus，逐个触发 camera/photo/file/library/voice/location 等实际项目；核对 node identity、enabled、callback 与 ComposerMenuView session/identity/host dispatch。
3. 对比用量提示实际渲染类和当前 DEX hook 命中；确认 Dialog / Compose 原始提示仍正常显示，且只记录真实 rate-limit 事件。
4. Release CI 全绿后再进行 Redmi 22081212C / LSPosed 真机验收。CI 通过不等于真机运行已验证。

## 7. 当前证据等级

- **已确认静态业务链：** Composer submitEnabled / parent+child submit validation；AttachmentPlugin canPick/busy 条件；ComposerMenuView session/identity/host 校验；first-rate-limit NUX 动作。
- **已确认 DEX/序列化线索：** pt3、os3、pk51、RateLimit/UsageLimits 字符串。
- **待运行时确认：** 每个 plus 菜单 leaf callback、真实动态 quota renderer 入口、目标设备实际发送/菜单/用量事件。


## 8. Valdi callback dispatch boundary (new DEX cross-check)

Target APK `classes2.dex` declares the following native bridge methods in `com.snapchat.client.valdi.NativeBridge`:

- `callJSFunction(long runtimeHandle, long contextHandle, String functionName, Object[] parameters)`
- `performCallback(long callbackHandle)`
- `discardCallback(long callbackHandle)`

The public Valdi source at snapshot `100c2a5c65c5a1cd95e934e7b5b0bbb49a07e439` clarifies the method roles:

- `callJSFunction` resolves both runtime and context, then calls `runtime->getJavaScriptRuntime()->callComponentFunction(context->getContextId(), functionName, parameters)`. This is a named component-function call, not a generic proof that a particular item-level `onSelect` callback has fired.
- `performCallback` treats the long argument as a native `DispatchFunction*`, takes ownership with `unique_ptr`, and invokes it. The public Android `MainThreadDispatcher` forwards main-thread callback handles to this method. It is a generic dispatch boundary; a callback handle alone does not identify the originating menu item or JS closure.
- `ValdiFunctionNative.perform` is a separate callback-object implementation in the public source. The current target DEX source report does not establish that this exact implementation class exists under the same name in ChatGPT's packaged runtime.

The branch now adds two narrower observation points:
1. `NativeBridge.callJSFunction`: records only calls whose function name contains menu/composer/select/press/tap/submit markers; it never reads or stores the argument array.
2. Android `View.performClick` and `View.callOnClick`: maps a Valdi view node to its backing Android `View` when an eligible Valdi attribute is observed, then records the handled result plus callback-binding metadata for that same node.

Event meanings are deliberately separate:
- `builtin.valdi-component-function-dispatch`: named component function was entered through the Valdi bridge.
- `builtin.valdi-menu-view-click` / `builtin.valdi-send-view-click`: Android view click method returned its handled Boolean.
- `builtin.attachment-menu-state-observed`: callback/property was observed during binding/update.

None of these alone proves that a menu item's business action completed. The final acceptance path remains a real device capture correlating node identity, current menu session/host, click event, any named component-function call and the resulting composer/attachment state transition.

**Version boundary:** public Valdi implementation is used to interpret the target APK's matching JNI declarations. It is not proof that the packaged runtime is identical to that public commit.


## 9. 2026-12-13 修正：状态探针改为只读

静态复核发现旧实现存在两个过度改写点：Valdi ViewModel 注入时无条件把 `composer.submitEnabled` 设为 true；`lk51` / Compose clickable 与 Android View 层也强制启用发送控件。由于 `submitEnabled` 参与输入有效性及提交校验，这种改写可能使空输入或失效 input-session 进入不一致状态。现已移除这些写入，保留原始状态采集。

同时，旧额度观察器会 dismiss Dialog 并跳过两个 Compose rate-limit renderer。现改为只观察、继续原始渲染，避免 UI 隐藏被误认为额度恢复。变更已推送到 `feat/chatgpt-state-hooks-latest-ui`，等待 CI 验证；真机运行行为仍待验收。


最新补充：Valdi quota 文本属性已从“用量充足”改写逻辑改为只读分类事件；发送 View 的事件缓冲按状态快照变化记录，而不是每个 View 只记录首次状态。

## Generic Valdi callback boundary

The branch observes both dispatch mechanisms separately:
- `NativeBridge.callJSFunction(long,long,String,Object[])`: named component-function dispatch, filtered to composer/menu-related names.
- `NativeBridge.performCallback(long)`: generic Valdi `DispatchFunction` handle execution, recording normal completion or exception plus the app-side callsite. The opaque handle and callback arguments are not recorded.

A successful `performCallback` observation proves that the generic dispatch boundary returned normally; it does not by itself identify which menu item was selected. Correlation to a specific leaf item still requires matching the captured app-side callsite and preceding node/callback binding observations on-device.


## Menu callback correlation refinement

Visible menu labels are reduced immediately to a fixed category (`camera`, `photo`, `file`, `voice`, `location`, `library`, `attachment`). Only that category is retained by node ID and reused when later `onSelect` / `onHold` / `onLongPress` bindings or dispatch boundaries are observed. Original label text is not retained in the event or category map. This improves correlation for nodes whose native backing View has only a generic class name.

## 10. 2026-12-13 点击关联与状态采样精度修正

- `ValdiComposerOverride` 的 `nodeMenuItems` 类别缓存现在会在 `performClick/callOnClick` 观察点重新关联到节点身份；只有缓存的 identity hash 与当前 `nodeIdentities[nodeId]` 匹配时才复用类别，降低 Valdi node ID 回收后的跨菜单项串联。
- 关联后的类别参与 `Target.MENU` 分类和点击事件输出；此前只读取通用 backing View 类名时，缺少类别的节点可能被归入 `Target.NONE`，丢失点击事件。
- `View.setEnabled/setClickable` 的发送与附件菜单观察器现在先执行原始 setter，再采集实际 View 状态；`requested` 参数仍作为对照字段保留。
- 这些改动只提高状态采样和点击关联准确度，不改变 ChatGPT 原始 capability、callback 或发送行为。
- 最新代码 head：`edae4302f404067504b867f5857fb6dc9beae4b1`。Release CI 已触发，最终结果待 Actions 完成；真机仍待验收。


## 11. 同步 callback 来源关联与 Composer 对象身份采样

本轮在 `ValdiComposerOverride` 增加两项只读诊断：

1. `View.performClick/callOnClick` 执行原始点击回调期间，在线程局部上下文中暂存当前 node ID、目标类型、菜单类别和触发方法。
2. 该调用范围内若进入 `NativeBridge.performCallback(long)` 或 `callJSFunction(...)`，事件附带 `originNode/originTarget/originItem/originVia`，关联标记为 `same_thread_click_scope`。上下文在点击方法退出或抛出异常时恢复/清理，嵌套点击保留外层上下文。

判读边界：
- 同一线程点击作用域内观察到 callback dispatch，才记为同步来源关联。
- `origin=none` 表示本次 dispatch 不在被观察到的同步点击作用域内；不能据此判定 callback 没有来源。
- 异步派发、队列切换或线程切换不会被强行归因，仍需通过运行时调用栈与状态转移进一步确认。
- 不读取 callback handle 数值、JS 参数数组、消息文本或附件内容。

Composer 快照现在额外记录 composer 与 primaryAction 的运行时类型及 identity hash，并记录 submitEnabled 所在对象/字段声明类线索。这样可以比较连续 `setViewModel` 更新中对象是被替换还是复用；该采样仍是模型交接边界，不是 QuickJS 内部的写入点，也不等于已定位最终 producer。

本轮变更尚待最新 CI 和目标设备运行时事件验证。


## 12. Composer 状态快照跨对象关联

此前 Composer 快照使用 `root identity + source` 作为 Map key。由于 Valdi 在重渲染中可能替换 root ViewModel，这种 key 会把同一组件前后的模型拆成独立记录，难以观察替换前后的状态差异。

现改为优先使用 `ctx + component + module + bundle` 作为稳定上下文 key；上下文元数据不可用时才回退到 root class / identity / source。新增 `ComposerSnapshotDiff` 纯逻辑组件，比较前后快照并给出：

- `transition`：`initial / changed / unchanged`。
- `changedFields`：变化字段名，不包含用户输入内容。
- `rootReplaced / composerReplaced / primaryReplaced`：对应对象 identity 是否变化。

新增 JVM 单元测试覆盖不同 Valdi setter 对同一上下文的关联、缺失上下文回退、状态变化与对象替换分离、初始/相同快照判定。

系统探针事件的签名保留上限提高到 768 字符，确保完整 Composer 状态差异可进入 EventBuffer；动态规则事件仍保持 256 字符上限，避免扩大其他 Hook 事件体。

这些信息能把状态变化定位到 Valdi model handoff 的组件上下文和对象更新层级，但仍不能单凭快照证明 `submitEnabled` 是在哪个 QuickJS 函数中计算或写入。下阶段继续向上追踪该字段的生产者，并用真机连续状态序列确认。


## 13. APK QuickJS / DEX 交叉验证与附件菜单选择链

目标样本 `ChatGPT_1.2026.335.apks` 中共有 10 个 DEX 和 114 个 `.valdimodule`。Valdi 归档解压后，目标 JS 文件为 QuickJS 预编译字节码，而不是明文 JavaScript。

已按 APK 所使用的 Snapchat/Valdi vendored QuickJS 版本解析关键模块；不能直接套用未修改的上游 opcode 表。尤其 `get_field` / `put_field` 指令包含 TSN 属性缓存字段，`JS_PropCache_tsn` 为 28 字节结构。

对全部 Valdi `.js` Atom 表的精确扫描仅在以下两个文件发现 `submitEnabled`：
- `oai_conversation/src/composer/MessageComposerView.js`：在组件更新/渲染模型中读取 `viewModel.submitEnabled`，并复制为新的 render-model 字段；同时根据输入文本 trim 后长度计算 `hasInput`。这证明该处是状态消费/传播点，不是生产点。
- `oai_conversation/src/components/ConversationView.js`：提交处理器从 `viewModel.composer.submitEnabled` 读取门槛；满足后才执行 `prepareForResponse()` 并调用 `composer.onSubmit(...)`。

对 APK 10 个 DEX 的 `const-string` 交叉检索未发现 `submitEnabled` 明文字段常量。因此原始生产逻辑不在这两个 Valdi 文件里，也没有以该明文常量形式出现在 DEX；下一步沿 NativeBridge / TSN ViewModel 对象创建与注入继续定位。该结果不排除 R8 混淆字段、生成桥接表或非字符串常量映射。

附件菜单字节码确认的业务链：
1. `ComposerAttachmentPlugin` 构造附件菜单 section：`enabled = state.canPick && !state.busy`；`hold` 仅在 `canPick && !busy && pickRecentPhotos != null` 时创建。
2. `ComposerAttachmentMenuView` 从 `sources` 生成条目；选择回调先按条目 ID 查找来源，要求匹配存在、条目 enabled 且来源在 sources 集合中，之后调用 `onSelect(source)`。
3. `ComposerMenuContentView` 的分发处理还检查根 phase、当前 entries、dispatching 状态及具体条目 `enabled`；通过后置 `dispatching`，调用 `section.select(item)`，并按 `closeDisposition` 决定返回 Composer 或关闭菜单。
4. `NativeMenu` / `NativeContextMenu` 另有 `disabled`、menu session、generation 和 callback 检查；系统原生菜单分发与 Web/Valdi 菜单不是同一条状态链。

本轮 DSH-GPT Valdi 探针新增记录菜单项 `id/title/label/accessibilityLabel/selected/disabledReason` 的存在及状态类型。文本值只记为 `text`，不会把真实标题、无障碍文案或禁用原因写入事件；条目仍按原始 capability 与 callback 执行。

当前结论：菜单的状态门槛与选择分发已达到可定点观察粒度；`submitEnabled` 的底层 producer 尚未定位。不能把观察点成功、点击边界返回或 generic callback 返回等同于某个业务动作完成。

## 13. ChatGPT 1.2026.335 Valdi 模块容器与 Composer 字节码静态映射

已按公开 Valdi Runtime 的容器格式解析目标 APK 中的 `.valdimodule`：Zstandard 单帧压缩；解压后为 Valdi packet（magic `0x0100C633` + payload length）；packet 内是逐项归档记录，文件名长度/内容长度使用 32-bit 字段，高位表示 4-byte padding。每个 JS 文件以 `0x0100C634` 标识 QuickJS 预编译模块，后续为 QuickJS bytecode。

目标 `oai_conversation.valdimodule` 中直接包含：

- `src/composer/MessageComposerView.js`
- `src/components/ConversationView.js`
- `src/composer/menu/ComposerMenuView.js`
- `src/composer/menu/ComposerMenuContentView.js`
- `src/composer/attachment/ComposerAttachmentPlugin.js`
- `src/composer/attachment/ComposerAttachmentMenuView.js`
- `src/composer/attachment/ComposerAttachmentAcquisitionView.js`
- `src/composer/attachment/ComposerAttachmentTrayView.js`

静态字节码字符串与模块表映射结果：

1. `submitEnabled` 在 `MessageComposerView.js` 与 `ConversationView.js` 两个模块中出现。`ConversationView` 同时引用 `primaryAction`、`onSubmit`、`submit`；`MessageComposerView` 同时引用 `hasInput`、`submitEnabled`、`primaryAction`、`pendingSubmission`、`inputSession`、`inputMountGeneration`、`acceptsInput`、`isCurrent`、`resolvePrimaryAction`、`submitAction`、`submitInsertion`、`validatePlugins`。
2. `MessageComposerView` 不只是一个 Android View 状态：它有独立的输入会话/挂载代次/当前性校验、插件 host 和 pending submission 状态。强制打开按钮而不满足这些 gate，可能只改变外观而不能完成有效提交。
3. 在本次扫描到的 APK 所有 `.valdimodule` 文件中，`submitEnabled` 只出现在上述两个消费模块；未在其他已扫描 Valdi JS 模块发现同名生产点。状态很可能由宿主侧 ViewModel/Presenter 或桥接层注入，下一步应转向 DEX/Native Bridge 查找 `MessageComposerView` 的 `setViewModel` 参数生产者，而不是继续在 JS 模块里搜索同名 setter。
4. `ComposerAttachmentPlugin.js` 消费 `sources`、`canPick`、`busy`、`enabled`、`onSelect`、`pickRecentPhotos`。附件菜单视图枚举 `Camera / Photos / Files`，根据 `sources` 筛选项目，并携带 `enabled`、`disabledReason`、`selected`、`onSelect`；因此可见项目和最终选择回调是两层状态，修改 enabled 不能替代 callback/host 能力。
5. `AttachmentDraftController.js` 提供 `pickRecentPhotos`、`pick`、`paste`、`beginSelection`、`cancelAcquisition`、`remove`、`capture`、`consume`、`adopt` 等动作，并通过 RecentPhotoPicker / EmbeddedMediaPicker / FilePickerPolicy 实现相机、照片、文件选择。此处是菜单类别到 acquisition 行为的下一层映射入口。
6. `ComposerMenuView.js` 负责点击/长按打开菜单、hold session、presentation host、owner 校验与内容挂载；`ComposerMenuContentView.js` 负责条目 `enabled/disabledReason/selected/onPress` 及关闭 disposition。菜单打开状态与条目业务能力需分别处理。

本次解析只恢复了模块目录、符号字符串和 QuickJS bytecode 容器边界；尚未反汇编 QuickJS bytecode 为控制流/源码，也没有声称已得到 `submitEnabled` 的最终赋值函数。后续按 `MessageComposerView.setViewModel` 调用参数反查 DEX/Native bridge，并对附件 `onSelect -> AttachmentDraftController` 做逐项 callback 对照。


## 13. ChatGPT 1.2026.335 APK 字节码符号表静态取证

样本：`ChatGPT_1.2026.335.apks`，从 `base.apk/assets/*.valdimodule` 提取模块。模块经 Zstandard 解压后，按公开 Valdi Archive/Packet 格式解析目录；每个 JS 文件内容以 `0x0100C634` 预编译模块标记开头，后续为 QuickJS bytecode。当前证据来自 bytecode 中可见的模块路径、导入路径、函数名和字符串常量，不把字符串表等同于完整反编译源码。

### 发送按钮与 Composer

- `oai_conversation/src/components/ConversationView.js`：存在 `submitEnabled`、`onSubmit`、`submit`、`prepareForResponse`、`primaryAction`、`submitMenu`、`preparedSubmitMenu`、`onSelect` 等符号。
- `oai_conversation/src/composer/MessageComposerView.js`：存在 `resolvePrimaryAction`、`renderAction`、`renderActionButton`、`submit`、`inputMountGeneration`、`pendingSubmission`、`inputSession`、`submitEnabled`、`primaryAction`、`submitAction`、`menuBinding` 等符号。
- 两者共同构成当前最强的静态追踪路径：`ConversationView.submitEnabled/onSubmit` → Composer viewModel 交接 → `MessageComposerView.resolvePrimaryAction/renderActionButton/submit`。仍需结合字节码控制流或运行时事件确定哪个函数写入状态，以及点击时哪些 gate 返回。

### ＋菜单与附件

- `oai_conversation/src/composer/menu/ComposerMenuView.js`：存在 `renderButton`、`open`、`openHold`、`close`、`isCurrent`、`session`、`holdSession`、`supportsComposerMenuHold`、`onHold`、`onPress`、`onTouchStart`、`onTouchEnd` 等符号。
- `oai_conversation/src/composer/attachment/ComposerAttachmentPlugin.js`：存在 `createAttachmentMenuSection`、`isVisible`、`imagePaste`、`sources`、`canPick`、`busy`、`enabled`、`onSelect`、`pickRecentPhotos`、`hold` 等符号。
- `oai_conversation/src/composer/attachment/ComposerAttachmentMenuView.js`：菜单项明确包含 Camera / Photos / Files，且包含 `enabled`、`disabledReason`、`selected`、`onSelect`。
- `oai_attachments/src/AttachmentDraftController.js`：存在 `pickRecentPhotos`、`pick`、`paste`、`beginSelection`、`cancelAcquisition`、`capture`、`consume`、`accept`、`getCapabilities`、`select`、`complete` 等动作符号，可作为菜单 callback 的业务动作终点候选。
- `native_menu/src/NativeContextMenu.js` 与 `AndroidNativeContextMenu.js`：存在 `actions`、`enabled`、`onSelect`、`handleSelection`、`onLongPress`、`generation` 等符号，说明 Native Menu session/action 也是独立分发层，不能把 Valdi Composer 菜单和 Android 原生上下文菜单混为一谈。

### 对 Hook 设计的直接影响

1. 发送按钮优先记录 `ConversationView` 的 `submitEnabled/onSubmit` 与 `MessageComposerView` 的 `resolvePrimaryAction/renderActionButton/submit` 状态交接，重点关联 `inputMountGeneration`、`inputSession`、`pendingSubmission` 和 `primaryAction` identity。
2. ＋菜单优先记录 `ComposerMenuView` 的 `session/holdSession/isCurrent` 与 `ComposerAttachmentPlugin` 的 `canPick/busy/sources/onSelect`，并把选中动作与 `AttachmentDraftController` 的业务入口对应。
3. Camera / Photos / Files 三个菜单项已在静态符号表中确认；下一步应验证各自 callback 是否落到 `capture`、`pickRecentPhotos`、`pickFiles` 等实际业务方法，不对所有菜单项统一强制设为 enabled。
4. `0x0100C633` 是 Valdi archive packet magic；`0x0100C634` 是预编译 JS 模块包装标记。二者都不是 QuickJS 版本号。字节码读取仍需与 APK 所带 QuickJS runtime 的具体构建匹配。

限制：本次解析证明了模块文件和符号存在，但尚未恢复 QuickJS bytecode 的完整控制流；不能据此断言某个字段由哪条表达式写入，也没有替代真机动态状态序列。


## 14. 命名 callback 观察范围扩展

`NativeBridge.callJSFunction(long,long,String,Object[])` 原本已记录与 Composer 相关的命名分发；结合 APK 字节码符号表，本轮把观察关键词扩展到 `hold/pick/camera/photo/file/capture/paste`，覆盖 `onHold`、`pickRecentPhotos`、`pickFiles`、相机采集和粘贴附件等候选业务分发名称。

事件仍只记录函数名、参数数量和同步点击上下文，不序列化参数值；`performCallback(long)` 仍单独记录调用位置和同步点击来源。这样既能观察具名 JS 分发，也保留通用 callback 句柄路径，两者不混为一谈。

## 15. 2026-12-19 原生 Conversation Composer guard 的 DEX 调用链

本节基于 ChatGPT_1.2026.335.apks 的 classes.dex / classes2.dex 方法 ID、class_data 和指令级调用交叉引用；只把实际 invoke 引用与分支作为证据，不按混淆类名推断产品语义。

### 主会话布局入口

- Lcjh0.f(Boolean, Lnws, String, Lsq3, ...): void 位于 classes2.dex，参数数为 37；前四个参数描述符依次为 Z, Lnws, String, Lsq3。
- 该方法的静态调用点构造 Lgrs，把 37 个参数按原顺序交给其构造器。ComposerLayout 字符串常量也出现在该方法体内。
- 当前 SendControlOverride 的精确 Hook 签名与该 DEX 描述符一致；Hook 记录 Boolean 参数位置及 Lnws / Lsq3 对象身份，未给这些 Boolean 擅自命名。

### Guard 构造链

静态调用交叉引用确认：

    Lcrs.f(...)
      └─ Lcrs.v(Lnws, Lvzn0, Boolean, Lt810, String, Function0,
                Boolean, Function0, Function0, Function1, Function0,
                Lim2, p6s, int)
           └─ new Lxps(...)
                └─ Lxps.invoke(...)
                     └─ Lcrs.w(Ljvp0, Ljvp0)
                          ├─ Function0.invoke() -> Boolean
                          └─ Lcrs.s(Lnws)

Lxps 构造器在本样本中只有一个调用点：Lcrs.v；Lcrs.v 的已确认调用点为 Lcrs.f。这把 guard 从共享 Compose 按钮组件缩小到会话 Composer 的调用路径。

### 两段 guard 的实际指令语义

Lcrs.w(Ljvp0, Ljvp0): boolean 的字节码顺序：

1. 读取第一个 Ljvp0 的 getValue()。
2. 将结果转成 kotlin.jvm.functions.Function0 并调用。
3. 将回值转成 Boolean；为 false 时立即返回 false。
4. 读取第二个 Ljvp0 的 getValue()，转成 Lnws。
5. 调用 Lcrs.s(Lnws) 并返回其结果。

Lcrs.s(Lnws): boolean 不是单一 submitEnabled 字段读取：

- 先调用 Lnws.Q()；该方法读取 Lnws.k 下 Lrpg0.g 的附件 Map 大小，并与 Lnws 中的多个整数/可空整数字段进行约束判断。
- 条件成立后遍历附件 Map 的 values；对每项读取 Ljkg0.i(): Lokg0，并检查 Lnkg0、Lkkg0、Lmkg0、Llkg0 四种 Lokg0 实现类型。
- 将分类得到的 Boolean 汇总到 Lxw7，最终返回 Lxw7.a。

因此 Lcrs.s 可确定归入附件集合/类型约束门槛；它不能被解释成账号剩余额度，也不能单独代表文本 Composer 的最终 enabled。

### 与发送回调路径的关系

Lxps.invoke() 调用 Lcrs.w 后对返回值执行 if-eqz 分支。指令级控制流确认两条路径并不汇合到同一个 Lcrs.x 调用点：

- 为 false：跳到 Lcrs.x(...)，由该方法记录 direct_send 事件，再调用传入的 Function1。
- 为 true：跳过 Lcrs.x(...)，继续读取 Lnws.k.a -> Lnvs.b -> Lsq3，构造 Ld4f 等对象并进入 Lvzn0.b(...) 路径。

因此 Lcrs.w 是 Composer 的分发分支选择器：false 选择 direct-send 回调路径，true 选择 Ld4f/Lvzn0.b 路径；它不是发送按钮 enabled 的最终状态。此处的 direct_send 仅为事件/回调边界，不能当作消息已成功送达服务器的证明。

### 对剩余缺口的收窄

- Lcrs.w 的第二项是附件约束；第一项是从会话 Compose 状态读取的 Function0<Boolean>。
- Lcrs.f 构造了该函数对象；当前静态证据追到一个 Lk70 实例，其构造参数包含 Lyms 对象及状态标签 8。Lk70.invoke() 对应状态分支会读取 Ljx91 / Lz0x，并调用 Lljy.B(Lz0x) 得到 Boolean。
- Lljy.B 所读状态的产品语义尚未验证；不能直接把它命名为 submitEnabled 或 hasInput。
- 下一步沿 Lljy.B(Lz0x) 的实现和 Lcrs.f 对 Lyms 的来源追踪，确认第一项 guard 究竟是文本输入有效性、插件校验还是其他 Composer 能力状态。
- 本节是静态 DEX 调用链证据；真机仍需用新 Hook 捕获 Lcjh0.f 参数、Lcrs.w 结果、Lcrs.s 结果与实际点击/提交结果的同一状态序列。

## 16. 2026-12-19 Conversation Composer 上游模型更新链

继续从 Lz0x.t 向上追踪，得到以下字段来源链：

    Lw0x.<init>
      └─ 读取 Lgjv.i
          └─ 作为 Lz0x.<init> 的 Lnws 参数
              └─ 保存到 Lz0x.t
                  └─ Lljy.B(Lz0x) 读取并评估 Composer 条件

这只证明 Lz0x 构造时接收的 Lnws 来源于 Lgjv.i；还不能证明该对象与每次 Lcjh0.f(ComposerLayout) 接收的 Lnws 都是同一实例。新增的两个 identity 观察点用于在真机事件中验证这一点。

上游状态更新路径的 DEX 调用点：

    Lniv.G(event)
      ├─ 从 Lsx91.getValue() 读取旧 Lgjv
      ├─ 从 Lrwk.v() 读取新的 Lnws / 其他状态值
      ├─ Lgjv.c(oldState, newLnws, ..., mask)
      └─ Lsx91.l(oldState, newState) 发布不可变状态更新

DEX 精确描述符：
Lgjv.c(Lgjv,Lnws,Lykh1,Ldb10,Lw7z0,Lgb7,Lqtw,Lzob,int):Lgjv

Lgjv 的七个实例字段中，i 类型为 Lnws。copy 方法按 bit mask 决定保留旧字段或采用传入值；在 Lniv.G 的已确认调用点，new Lnws 来自一个 Lrwk.v() 结果，随后生成新 Lgjv 并通过 Lsx91.l(...) 发布。

本轮新增只读 Hook：
- Lgjv.c：记录旧 state identity、旧 Lnws identity、传入 Lnws identity、返回 state identity、返回 Lnws identity、copy mask 和过滤后的调用栈。
- Lljy.B：额外记录内部 Lz0x.t 的 composerId，使其可以和 Lgjv.c 的 incoming/result composer identity 对照。

事件只保存对象身份和状态形状，不读取消息文本、附件内容、校验标记原文或用户数据。Hook 原样返回宿主 Lgjv 对象，不替换状态。

### 当前证据边界

- Lniv.G -> Lgjv.c -> Lsx91.l 是已确认的状态 reducer/copy/publish 链。
- Lz0x.t <- Lgjv.i 是已确认的构造参数来源链。
- Lgjv.i 与 Lcjh0.f 的 Lnws 是否同一对象，以及哪些 reducer event 会令第一道 Function0 gate 改变，仍需真机连续事件身份对照。
- Lcrs.w 继续按分支选择器解释，不等同于按钮 enabled；Lcrs.s 是附件集合/类型约束。
## 17. 2026-12-19 附件菜单异步动作分发观察范围

Valdi 的命名组件函数入口仍为 NativeBridge.callJSFunction(long,long,String,Object[])。在原有 select / hold / pick / camera / photo / file / capture / paste 关键词之外，新增以下动作词过滤：
dismiss / return / complete / back / resolve / dispatch / cancel / begin / consume / adopt / accept / remove / acquisition / open / close。

此扩展用于覆盖菜单选择之后的回到 Composer、菜单关闭、附件 acquisition 开始/取消、附件消费/接收/移除等后续函数边界。事件仍只记录函数名、参数数量和可同步关联的点击上下文；不序列化 Object[] 参数，不记录 callback handle 数值，也不改动菜单状态或 Picker 行为。

关联边界保持不变：
- same_thread_click_scope 只说明命名分发发生在被观察到的同步 Android click 调用范围内。
- origin=none 不证明 callback 无来源；异步排队、主线程切换或 native dispatcher 路径仍需通过调用栈与后续 Composer/attachment 状态变化进行关联。
- 观察到函数入口不代表 Camera / Photos / Files 系统 Picker 已打开或附件已被接纳；业务闭环仍以实际 acquisition 结果和模型状态变化为判据。

## 18. 2026-12-19 附件容量谓词与派生计数只读探针

新增两个精确实例方法观察点，来自目标 APK DEX 的 Lnws 方法定义与调用关系：

- `Lnws.Q(): boolean`：在原方法执行后记录原始 Boolean 结果、`Lnws.k.g` 附件 Map 的元素数量，以及 `Lnws.w`、`Lnws.F`、可空字段 `Lnws.G` 的标量值。
- `Lnws.D(): int`：在原方法执行后记录原始整数结果及同一附件 Map 的元素数量。当前只将返回值标记为 attachment-derived count，不把它解释为剩余容量或特定附件类别计数。

两处均要求非 static、零参数和精确返回类型；事件不保存 Map key/value、附件对象、文件名、URI 或内容。Hook 原样返回宿主方法的结果，不改写集合、限制字段或分支。

这两个采样点与既有 `Lcrs.s(Lnws)`、`Lcrs.w(Ljvp0,Ljvp0)`、`Lgjv.c(...)` 事件可按 model identity 与调用栈关联，用于区分附件集合容量谓词、类型约束和上层 Composer 分支。静态 DEX 只能确定这些方法参与附件约束计算；`D()` 的具体业务单位及各整数边界仍需真机事件序列验证。CI 通过也不代表设备运行时 Hook 已验证。

## 19. 2026-12-19 Android Picker 启动与 Activity Result 边界

新增 Android 系统 Picker 生命周期观察点，补齐 Valdi 菜单回调之后的系统 Activity 边界：

- 对 ChatGPT 进程内的 `Activity.startActivityForResult(Intent,int)` 与带 `Bundle` 重载进行观察；仅筛选 `ACTION_GET_CONTENT`、`ACTION_OPEN_DOCUMENT`、`ACTION_PICK`、相机/视频采集、创建文档、Picker 组件或明确媒体 MIME 类型。
- 对 `androidx.activity.result.ActivityResultRegistry.dispatchResult(int,int,Intent)` 进行观察；仅记录之前由 Picker 启动边界登记的 requestCode。
- 启动事件只记录 requestCode、Intent action、MIME type、组件类名和 package；结果事件只记录 requestCode、resultCode、action、MIME type、data 是否存在以及 registry 是否派发成功。不会读取或保存 URI、ClipData、Intent extras 或文件内容。
- requestCode 集合有 128 项上限；超限时只移除一个旧请求，不清空所有在途请求。原始 Activity 启动与 registry 派发均保持原参数和原返回值。

该观察点将“菜单 callback/NativeBridge 分发”与“系统 Picker Activity 启动/结果派发”分层。它仍不能单独证明附件草稿已接纳：需要继续关联 Picker result 与 AttachmentDraftController / Composer 的后续状态变化。若目标版本使用非 ActivityResultRegistry 路径、内部 Activity 或自定义 Picker，需以真机事件确认实际命中情况。

静态构建通过只证明探针可编译打包；系统 Picker 的真实启动、取消、选取和草稿接纳仍属于设备运行时验证项。
## 20. 2026-12-20 Picker 结果回调兜底与请求清理

在现有 `ActivityResultRegistry.dispatchResult(int,int,Intent)` 探针之外，增加条件式旧回调兜底：

- 优先尝试精确 Hook `androidx.activity.result.ActivityResultRegistry.dispatchResult(int,int,Intent):boolean`。
- 只有 Registry 类或精确方法无法 Hook 时，才尝试 Hook `androidx.activity.ComponentActivity.onActivityResult(int,int,Intent)`；若 AndroidX ComponentActivity 不存在，则回退尝试 `Activity.onActivityResult(int,int,Intent)`。
- 该兜底只在对应回调方法被调用且 requestCode 命中本模块登记的 Picker 请求时记录；不读取 URI、ClipData、Intent extras 或文件内容。
- Picker 启动若抛出异常，会撤销本次新登记的 requestCode，防止失败启动留下陈旧关联。
- Registry 或旧式结果分发若抛出异常，记录 `delivery=threw` 和异常类型后原样重新抛出；正常路径仍记录结果码、action、MIME 与 data 是否存在。

AndroidX 官方 `ComponentActivity` 源码显示，其 `onActivityResult(int,int,Intent)` 将结果转交 `ActivityResultRegistry.dispatchResult(...)`，未处理时再调用父类实现（参考：[ComponentActivity source](https://android.googlesource.com/platform/frameworks/support/+/1c3375e99cf0752e388304eb2f06e46eaa85fa00/activity/activity/src/main/java/androidx/activity/ComponentActivity.java)；[ActivityResultRegistry source](https://android.googlesource.com/platform/frameworks/support/+/bae1981c2192814557eb5d614b1cb71dcc1821d6/activity/activity/src/main/java/androidx/activity/result/ActivityResultRegistry.java)）。因此兜底采用条件安装，避免 Registry 正常可 Hook 时重复记录同一结果。

证据边界：

- Registry Hook 正常安装时，结果仍以 Registry 分发事件为主。
- 只有 Registry Hook 不可用时才启用旧式回调兜底；若目标 Activity 覆盖 `onActivityResult` 且不调用被 Hook 的父类实现，父类兜底可能观察不到该结果。
- 当前仍未获得目标设备的 Picker 启动/返回/取消/接纳事件；CI 只验证构建、单元测试和模块打包，不代表运行时闭环已成立。

本轮变更保持只读，不修改系统返回值或 ChatGPT 附件状态。
## 21. 2026-12-20 FilePickerService 与完成回调链

对目标 APK 的 DEX 交叉检索确认：附件 Picker 有一组具名 Valdi bridge interface，并且均找到实际 Java 实现类：

| Bridge contract | DEX 实现 | 已确认职责 |
|---|---|---|
| `FilePickerService` | `Lne90`、`Lp33` | 文件 Picker 服务；前者将服务方法转发到 Function0/Function2，后者实现 Android 端文件选择服务 |
| `FilePickerCompletion` | `Lle90` | `onFiles(List)` 与 `onFailure(FilePickerFailure)` 分别转发到 Function1 回调 |
| `EmbeddedMediaPickerSession` | `Lda70` | `confirm`、`cancel`、`capture`、`showAllPhotos`、相机切换和闪光灯操作；`getState` 返回 BridgeObservable |
| `RecentPhotoPickerSession` | `Lrd01` | `select(String)`、`cancel`；`getState` 返回 BridgeObservable |

进一步核对到的实现细节：

- `Lne90.pickFiles(options, completion)` 通过其 Function2 字段调用服务回调；`createEmbeddedPicker` 与 `createRecentPhotoPicker` 分别返回对应 Session 类型。
- `Lle90.onFiles(list)` 只把 List 交给 Function1；`Lle90.onFailure(failure)` 只把 failure 交给 Function1。这是比 Android Activity 返回更靠近附件结果消费端的完成回调边界。
- `Lda70` 的会话操作分别转发到自身 Function0 字段；`Lrd01.select` 转发 String 参数到 Function1。选择标识本身不是必要诊断字段，不应写入事件。
- `Lme90.createFilePickerService()` 创建 `Lp33`。`Lp33.getCapabilities()` 在 DEX 中构造 camera/files/photos 均为 false 的能力对象；`getEmbeddedCapabilities()` 构造 camera/photos 均为 false 的对象。`Lp33.pickFiles` 创建 `Lo33`，其构造函数将分发字段固定为 0；`Lo33.invoke()` 的 packed-switch case 0 直接构造 `FilePickerFailure("No active Android Activity is available to select files.")` 并调用 `FilePickerCompletion.onFailure`。主线程判断只决定立即执行或 Handler 投递，不改变该分支；此实现没有启动系统 Picker 的调用。该结论只针对默认 `Lp33` Provider，不代表另一个回调适配器 `Lne90` 或其他运行时服务也走该失败分支。

本轮增加 `FilePickerOverride` 只读探针，覆盖：

1. `Lne90` 与 `Lp33` 的 `pickFiles`、`createEmbeddedPicker`、`createRecentPhotoPicker` 和能力查询；选项只记录来源枚举、接受类型数量与数值限制，不记录接受类型值或附件内容。
2. `Lle90.onFiles/onFailure`：记录完成结果类型、文件条目数量和回调是否正常返回；不遍历 List，不读取文件对象、URI、文件名或失败 message。
3. `Lda70` / `Lrd01` 会话动作及 `getState` 返回对象身份；最近照片选择只记录选择键是否存在，不记录键值。
4. 使用有界 identity map 关联服务 requestId、completion 对象和返回的 session 对象；最大保留 128 项，回调后清理 completion 关联。

证据边界：

- `onFiles` 的命中表示 Java completion adapter 已将文件列表交给其 Function1；这比 Picker Activity 返回更接近接纳端，但仍不证明 Composer 已更新或消息已发送。
- `getState` 只记录 BridgeObservable 对象身份，不读取其内部 phase/state 值；需继续追踪 observable 订阅和状态生产者，或用运行时状态快照关联 Loading/Ready/Importing/Completed/Cancelled/Failed。
- 当前 APK 发现 `Lp33` 的默认能力查询均为 false，但是否运行时实际选用该 service，仍需服务方法事件证明；不能据此断言所有 ChatGPT Android Picker 都不可用。
- 探针按 1.2026.335 的 DEX 混淆类名安装。目标版本类名变化会导致对应单项探针跳过并记录安装告警；CI 通过不等于真机事件已出现。

本节证据来自 `ChatGPT_1.2026.335.apks` 的 classes2.dex / classes8.dex 方法定义、字段类型、接口实现关系和指令级调用；运行时服务选择、onFiles 命中与 Composer 状态更新仍待目标设备验证。
## 22. 2026-12-20 默认 Provider 工厂与失败分支确认

进一步确认 Native Module 工厂链：

    FilePickerNativeModuleFactoryImpl.onLoadModule()
      └─ new Lme90
          └─ Lme90.createFilePickerService()
              └─ new Lp33

指令级检查 `Lp33.pickFiles(options, completion)`：

- 每次创建 `Lo33(Lp33, FilePickerCompletion, FilePickerOptions)`；该构造函数将 Lo33 的 byte 分发字段写为常量 0，并保存 completion 对象。
- `Lp33.pickFiles` 检查当前 Looper；主线程立即调用 Lo33，非主线程通过 Handler 投递同一 Lo33。
- `Lo33.invoke()` 的 packed-switch case 0 读取 completion，构造 `FilePickerFailure`，传入固定文本 `No active Android Activity is available to select files.`，然后调用 `FilePickerCompletion.onFailure`。此 case 没有调用系统 Activity Picker 的指令。
- 因此，默认工厂构造的 Lp33 Provider 具有全 false 能力值，且 pickFiles 路径落入固定失败回调。不能将它解释成“系统 Picker 启动成功但没有结果”。

运行时补强：`FilePickerOverride` 新增 `me90.createFilePickerService()` 工厂返回对象观察点，以记录实际返回的 Provider 类名和 identity；`getState()` 事件按 session identity 与 BridgeObservable identity 去重，避免 UI 重渲染造成事件重复。

仍需区分两种路径：默认工厂返回 Lp33 是静态已证实的创建链；Lne90 是另一个回调适配器，静态方法体显示其转发 Function2/Function1，但当前 DEX 未发现普通 new-instance 构造点。实际进程是否使用 Lp33、Lne90 或其他服务，以 provider factory / service-call 运行时事件为准。

证据边界：当前只证实 DEX 静态实现与探针可构建；尚无设备事件证明这些 Provider 方法在用户操作时被命中，也未证明 onFiles 与 Composer 草稿更新的最终状态关系。
## 23. 2026-12-20 Provider 构造交叉引用与 Picker phase 枚举

对 APK 的 DEX method-id / code-item 逐方法扫描后，默认 Provider 创建链收敛为两个唯一的构造调用点：

1. `FilePickerNativeModuleFactoryImpl.onLoadModule():Ly1q0;` 的实现调用 `new-instance Lme90` 并执行 `Lme90.<init>()`。
2. `Lme90.createFilePickerService():FilePickerService` 的实现调用 `new-instance Lp33` 并执行 `Lp33.<init>()`。

扫描 10 个 DEX 中对 `Lne90.<init>` 的方法引用及实际 invoke 指令，未发现普通 DEX 构造调用点。`Lne90` 确实实现同一个 `FilePickerService` interface，且其方法把调用转交给 Function0/Function2。当前更合适的解释是：`Lne90` 属于由 Valdi/Native bridge 动态提供的回调适配器候选，而不是默认 Native Module factory 的静态实例。该结论仅排除普通 DEX invoke 构造点，不排除反射、JNI、生成代码或运行时动态实例化。

DEX 还直接定义以下 Picker phase / source 枚举常量：

| 类型 | 枚举值 |
|---|---|
| `RecentPhotoPickerPhase` | `Loading`、`AwaitingPermission`、`Ready`、`Importing`、`Completed`、`Cancelled`、`Failed` |
| `EmbeddedMediaPickerPhase` | `Inline`、`Importing`、`SystemPicker`、`Completed`、`Cancelled`、`Failed` |
| `FilePickerSource` | `Camera`、`Files`、`Photos` |
| `CameraFacing` | `Back`、`Front` |
| `CameraFlashMode` | `Auto`、`Off`、`On` |

`BridgeObservable` 的 DEX 实现只暴露 `_subscribe: Function1`，`b()` 返回此订阅函数；本轮探针只记录 BridgeObservable 对象与状态引用 identity，不执行订阅、不包装回调、不读取用户选择。后续可从真实订阅端确认 phase 变化，并把 `Ready -> Importing -> Completed/Failed/Cancelled` 或 `Inline -> SystemPicker -> Completed/Failed/Cancelled` 与 `onFiles/onFailure`、Composer attachment state 对齐。

静态边界：枚举存在不代表每条状态都会在目标设备出现；`Lne90` 未找到普通 DEX 构造点也不等于运行时必然创建它。当前最有判别力的运行时序列为：provider factory result class/id -> service entry -> session identity/phase emission -> completion callback -> Composer attachment model update。
## 24. 2026-12-20 PendingAttachmentPreparationHandler 业务层

通过 `Ljvu0.<init>` 内的固定日志 tag `PendingAttachmentPreparationHandler` 定位到附件准备处理器（运行时类名 `jvu0`）。其主要字段和方法包含：

- `d:Lkn90;`，`Lkn90` 构造器的日志 tag 为 `FileUploadManager`，是注入的上传管理器依赖。
- `h(K1o0,Continuation)`：处理恢复的 pending attachment；代码中存在 `Unable to read restored pending attachment` 错误分支，并访问模型字段 `K1o0.K0`（List）与 `K1o0.L0`（Set）。
- `g(String,Set)`：对 URI / 恢复文件执行分组与权限处理；代码调用 `Context.checkUriPermission`，并读取内容 URI 的权限状态。String 参数可能是标识，探针不记录其值。
- `f(K1o0,List,boolean,Continuation)`：协程式附件处理路径，调用 `h` 并构造 `hvu0` / `dvu0` 等异步工作对象。
- `e(K1o0,List,List,String,int,boolean,Continuation)`：更高层协程路径，委托 `f` 并处理完成/失败结果；String 参数不纳入探针。
- `i(String,int,ChatgptFileUploadStepStatus,Throwable)`：上传步骤状态事件入口；探针只记录整数 step、枚举 name 和异常类名，不记录 String 参数或异常 message。

本轮新增 `PendingAttachmentOverride`：

1. 在 `jvu0.e/f/h` 方法进入与返回时记录 operationId、模型 identity、`K0` 列表数量、`L0` 集合数量、显式 List 数量、整数与 Boolean 参数；不序列化列表/集合元素。
2. 在 `jvu0.g` 记录恢复权限集合数量，省略 String 参数。
3. 在 `jvu0.i` 记录上传 step、状态枚举及异常类型，省略 String 参数和异常 message。
4. 针对 `Lyuu0`、`Levu0`、`Livu0` 协程 Continuation 记录创建与 `invokeSuspend` 恢复边界，使用有界 identity map 关联 operationId、Continuation、父处理器身份、协程 label 和模型身份。

链路解释：

- `onFiles(List)` 是 Picker 完成回调边界；`jvu0.e/f/h` 是 pending attachment 恢复/准备处理边界；`ChatgptFileUploadStepStatus` 是上传过程状态观测入口。三者可通过 operationId、模型 identity 和事件顺序交叉定位，但当前没有证据证明某个单独 `jvu0` 方法等价于 Composer 的 `submitEnabled`。
- 此探针不拦截或替换上传请求，不读取 `Uri`、文件名、文件内容、提示词或异常 message，也不改写协程结果。
- CI 编译通过后仍需真机日志验证是否在附件选择后命中这些方法；之后再把 `jvu0` 处理结果与 `composerAttachmentState`、Composer tray 更新、发送按钮可用状态关联。

### 24.1 补齐 Pending Attachment 的执行与失败回调

继续沿 `Ljvu0` 内部调用图确认两条高价值边界：

- `d(Ljku,Lcn90,Continuation)`：通过 `Ljku.h()` 取得 Flow，按 `K1o0.K0` 处理候选附件；读取 `K1o0.L0` 与文件状态映射，检查文件项状态，并在部分失败路径构造 `Attachment upload was stopped before sending`。这是比单纯 `f/h` 更接近实际附件处理/发送前准备的协程入口。
- `b(String,Lo2e1,Continuation)`：失败结果收口方法；从 `Lo2e1` 读取 Throwable，日志标签为 `Pending attachment preparation failed`，随后调用处理器持有的上层回调。String 参数不记录。
- 对应状态机分别是 `Lxuu0.invokeSuspend`（`d`）与 `Lwuu0.invokeSuspend`（`b`），父处理器分别位于字段 `q` 与 `o`，协程 label 分别位于 `r` 与 `p`。

探针覆盖范围随之扩展为 `jvu0.d/e/f/h/b`；协程状态机扩展为 `xuu0/wuu0/yuu0/evu0/ivu0`。嵌套方法继承当前 ThreadLocal operationId，恢复协程时通过有界 identity map 恢复同一 operationId，减少一次准备流程被拆成多个无关事件的问题。

新增事件仅记录请求对象 identity / class、模型 K0/L0 集合大小、输入 List 大小、Boolean / 整数参数、协程 label、结果容器 identity、异常类型和上传 step 枚举；不记录任何 URI、String 参数值、文件名或异常 message。
## 25. 2026-12-20 Conversation 级附件协调器

继续从 `Ljvu0.d` 反向定位到其上游调用者，确认 `Ly0v.j1(Lk1o0,Lcn90,Continuation):Object` 是一条 Conversation 级附件协调路径：

    Ly0v.j1(K1o0, cn90, Continuation)
      ├─ 读取 Ly0v.s2:Ljvu0（PendingAttachmentPreparationHandler）
      ├─ 创建 Le0v(Ly0v, Continuation)
      ├─ 在 coroutine 分支中检查会话/附件状态
      └─ PC 0x1c0: Ljvu0.d(Ljku, cn90, Continuation)

该方法的直接调用点包括 `Ly0v.n(Lk1o0,Lcn90,Continuation)` 和其自身 `Le0v.invokeSuspend` 状态机；因此将 `j1` 与 `jvu0.d` 关联，可以把 Conversation 操作、附件批量处理与异步恢复串为同一条事件链。

`Lcn90` 是 Enum，`<clinit>` 中定义三个值：`UserRemove`、`UserStop`、`Superseded`。这些是操作来源/取消原因枚举标签，不是文件类型或上传状态；探针仅记录枚举 name。

高层协程 `Le0v` 的字段为：`n:K1o0` 模型、`o:Lcn90` 来源、`p:Ljvu0` handler、`q/r:Boolean`、`s:int`、`t:Object`、`u:Ly0v` 父协调器、`v:int` label。运行时 binary names 为 `y0v` 与 `e0v`。

本轮新增 `y0v.j1` 只读 Hook，并观察 `e0v.<init>(y0v,qiu)` 与 `e0v.invokeSuspend(Object)`：

- `j1` 入口记录 operationId、K1o0 identity、K0/L0 容器数量和 cn90 enum name；记录原方法正常返回/异常类。
- `e0v` continuation 构造时继承当前 operationId；恢复时重新设置 ThreadLocal，使后续进入 `jvu0.d` 的事件继承相同 operationId。
- 不记录 K1o0 的任何 String 字段、URI、文件名、附件对象、消息内容或异常 message；不改变枚举、参数、协程返回值或取消行为。

证据边界：`j1` 调用 `jvu0.d` 是 DEX 指令级已确认关系；具体哪些 UserRemove/UserStop/Superseded 操作对应用户界面中的移除、停止或被替代，需要真机事件及调用栈验证。

## 26. 2026-12-20 上传步骤状态枚举校验

进一步读取 `ChatgptFileUploadStepStatus.<clinit>`，确认实际 binary class 为 `protobuf_analytics_events.v1.ChatgptFileUploadStepStatus`（DEX descriptor `Lprotobuf_analytics_events/v1/ChatgptFileUploadStepStatus;`，不是 `com.openai.protobuf_analytics_events.v1...`）。

枚举值完整集合：

- `CHATGPT_FILE_UPLOAD_STEP_STATUS_UNSPECIFIED`
- `CHATGPT_FILE_UPLOAD_STEP_STATUS_STARTED`
- `CHATGPT_FILE_UPLOAD_STEP_STATUS_SUCCEEDED`
- `CHATGPT_FILE_UPLOAD_STEP_STATUS_FAILED`
- `CHATGPT_FILE_UPLOAD_STEP_STATUS_CANCELLED`

修正 `PendingAttachmentOverride` 的 ClassLoader binary name，避免 `jvu0.i` 上传状态 Hook 因包名多出 `com.openai` 而在运行时安装失败。状态事件仍只读取 enum.name、step 整数和 Throwable 类名，不记录 String 参数或异常文本。
## 27. 2026-12-20 FilePicker Provider factory 多实现覆盖

对 `ChatGPT_1.2026.335.apks` 的 `classes8.dex` 重新枚举 `createFilePickerService(): FilePickerService` 精确方法引用，发现三个独立工厂类，而不是单一 `Lme90`：

| DEX 类 | 方法形态 | 静态实现证据 |
|---|---|---|
| `La2q0` | 普通实例方法 | 读取构造注入的 `Function0` 并调用 `invoke()`，将返回对象作为 `FilePickerService` 返回；属于动态委托 Provider。 |
| `Lme90` | 普通实例方法 | `new-instance Lp33`、调用 `Lp33.<init>()`、返回 `Lp33`；这是此前确认的默认失败实现工厂。 |
| `Ly1q0` | native 方法 | DEX access flags 标记 native，方法体 code offset 为 0；实际实现位于 Native 层，静态 DEX 无法确定其返回 Provider。 |

旧探针只 Hook `Lme90.createFilePickerService()`，因此无法回答 `La2q0` 动态委托和 `Ly1q0` Native 工厂是否被选中。现将工厂观察扩展到 `me90`、`a2q0`、`y1q0` 三个精确类名，分别使用独立 Hook ID，并在方法原样返回后记录实际返回类名和对象 identity。

本轮只增加工厂选择观测，不推断三个工厂的调用优先级，也不把静态存在等同于运行时执行。若 Native 工厂无法被当前 Hook 框架拦截，会单独记录安装失败；其余工厂仍独立安装，不互相阻断。

下一项验证：在真机上观察三个工厂的命中次数及实际返回类，随后以实际返回 Provider 的类名反向选择对应 `pickFiles` / Session 方法探针。


## 28. 2026-12-20 动态追踪闭环：单调时钟与静态路径引导

本轮对照近期 Android 动态分析研究，确定现有探针的关键缺口不是缺少更多 Hook 点，而是异步事件缺少统一、可比较的采集时间，导致 Picker、Completion、PendingAttachment、Coroutine 和 Composer 状态难以按真实先后关系重建。

研究依据：

- **XTrace（2025-12）**提出基于 ART instrumentation 的低侵入动态追踪，强调运行时稳定性和方法级开销；本项目继续以只读观察和有界事件缓冲为原则，不把高密度全量 Hook 当作默认方案。论文：https://arxiv.org/abs/2512.21555
- **GAPS（2025-11）**将静态调用图反向路径合成与动态交互结合，核心价值是从目标方法反向求可达路径，再用实际交互验证；这为下一步 Picker Provider 到 Completion 的触发序列提供了研究方法。论文：https://arxiv.org/abs/2511.23213
- **Scaling Android Hooking（ICISSP 2026）**比较 Frida 与 Xposed/LSPosed 的大规模拦截成本，指出事件采集、过滤、序列化和传输是规模化追踪的重要开销来源。论文：https://www.scitepress.org/publishedPapers/2026/143195/pdf/index.html

### 本轮实现

EventBuffer.Event 新增 capturedAtElapsedNanos，默认由 System.nanoTime() 采集，并在报告 JSON 中输出同名字段：

1. 保留既有 sequence 作为缓冲区严格递增序号。
2. 新增单调时钟，跨协程恢复、异步回调和线程切换时可比较事件采集先后；不受系统墙上时钟校时影响。
3. 原有 elapsedNanos 继续表示动态 Hook 执行耗时，不改变语义。
4. JSON schemaVersion 保持 1，仅增加可选字段，旧消费者可忽略新字段。
5. 新增 JVM 单测覆盖单调时间、JSON 输出兼容和容量上限保留最新事件。

### 下一阶段：GAPS-inspired 路径驱动验证

- 从目标事件（例如 FilePickerCompletion.onFiles）反向遍历 DEX 调用者、构造器注入点和 Provider 工厂。
- 每条候选路径生成可执行的 UI 操作序列及精确 Hook 命中判据。
- 运行时以 capturedAtElapsedNanos + 对象 identity + operation/model/session identity 关联事件。
- 只有观察到完整的 factory → service → completion → attachment preparation → Composer state 序列，才将该路径标记为动态确认。
- 失败路径保留缺失边界与触发条件，反向更新静态候选队列；不以单点 Hook 命中代替端到端验收。

证据状态：本轮代码增加了可排序的单调采集时间字段；JVM/Release CI 结果待新提交运行。真机端到端链路仍待设备事件日志验证。
