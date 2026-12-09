# ChatGPT 1.2026.335 Composer 状态桥接追踪

## 范围

分析目标：`com.openai.chatgpt`，APK bundle `ChatGPT_1.2026.335.apks`。

证据来自 Valdi QuickJS 预编译字节码反汇编。下文中的 `文件:函数位置` 是字节码模块的源位置标记，不是 Java/Kotlin 方法签名。

## 已确认的调用链

```text
ConversationView 输入对象
  └─ composer
      └─ ConversationView:181
          └─ setViewModelProperties(composer)
              └─ MessageComposerView.viewModel
                  ├─ submitEnabled -> renderAction.disabled
                  ├─ submit(generation)
                  │    └─ acceptsInput(generation) && submitEnabled
                  │         └─ onSubmit(value)
                  └─ onViewModelUpdate
                       └─ 只读取并记录 submitEnabled
```

### 1. ConversationView 接收 composer 对象

`oai_conversation/src/components/ConversationView:147`

- 将传入的 view model 拆分为 `content`、`composer`、`composerPlacement`。
- 未提供参数时，取 `this.viewModel`。
- `composer` 被保存为局部对象，并由后续 render closure 捕获。

`oai_conversation/src/components/ConversationView:181`

- 创建 `MessageComposerView`，组件标识为 `composer`。
- 将上游捕获的整个 composer 对象交给 `setViewModelProperties(composer))。
- 然后单独写入 `menuSession`、`logger`、`primaryAction)、`onSubmit)。

`oai_conversation/src/components/ConversationView:78`

宿主提交入口读取 `this.viewModel.composer`，要求该对象存在且 `submitEnabled` 为真，再调用它的 `onSubmit`。因此父级和子组件均对提交状态进行校验。

### 2. MessageComposerView 的直接控制点

| 字节码源位置 | 已确认行为 |
|---|---|
| `MessageComposerView:413` | `renderAction` 将 `viewModel.submitEnabled` 映射为按钮 `disabled` |
| `MessageComposerView:453` | `submit` 同时检查 `acceptsInput` 与 `submitEnabled` |
| `MessageComposerView:77` | `onViewModelUpdate` 读取状态并写入 `Composer.updated` 调试日志 |
| `MessageComposerView:27 / 33` | 输入会话接受/替换相关的前置检查 |
| `ConversationView:78` | 父级再次检查 composer 的 `submitEnabled` |

`acceptsInput` 的独立条件：
- 当前 view / generation / binding / identity 有效；
- `inputSession` 未占用；
- `replacement` 未占用。

因此按钮灰化优先追踪 `submitEnabled`，点击无效还需检查输入会话门槛；两条路径不能混为一谈。

### 3. 附件入口状态

`oai_conversation/src/composer/attachment/ComposerAttachmentPlugin:20)

附件菜单使用 `canPick && !busy` 作为启用条件。状态来自附件插件 state：
- `canPick)：可选来源非空、当前不处于 picking，且有可选项目；
- `busy)：正在 picking 或浏览最近照片。

这是附件菜单状态，不等同于消息发送按钮状态。

### 4. 用量提示与文件上传是独立链路

`chatgpt_subscription_pricing/src/first_rate_limit/FirstRateLimitPresentation:17)

- Android 端读取实验 `chatgpt_android_first_rate_limit_nux)；
- 变体 `plan_intro` 映射到 `first-rate-limit-plan-intro`；
- 变体 `limit_reached` 映射到 `first-rate-limit-reached`。

`FirstRateLimitContent:11 / 13 / 15) 分别触发升级、关闭/忽略操作。这是用量提示展示路径，不是 `submitEnabled` 的已确认赋值点。

`chatgpt_services/src/files/ChatGPTFileUploadService:34) 附近的上传初始化请求：
- `entry_surface = chat_composer`；
- `reset_rate_limits = false`；
- 图片 `use_case = multimodal`，其他文件 `use_case = ace_upload`。

`oai_file_picker/src/FilePickerPolicy`：
- 最多 10 个文件；
- 单文件最多 20 MiB；
- 总计最多 25 MiB。

这些是文件上传/选择约束，不是对话消息账户额度。

## 当前最重要的未知项

尚未定位上游 `ConversationView.viewModel.composer` 的原生创建者和更新者。QuickJS 证据证明：
1. `ConversationView` 接收 composer 对象；
2. 整个对象通过 Valdi 的 `setViewModelProperties` 送入 `MessageComposerView`；
3. `MessageComposerView` 不负责计算或赋值 `submitEnabled`，只消费它。

下一步应在 DEX 中寻找提供 `ConversationView` view model 的宿主层、Valdi ViewModel/Component 属性更新桥接，以及相关使用限额状态所有者。不能将 `pk51.SendEnabled/SendDisabled` 直接认作文本 composer 状态；该枚举目前更像语音集成 UX 状态。

## DEX 分析状态

#38 的 JADX 在保存阶段发生 `java.lang.OutOfMemoryError: Java heap space`，退出码为 1；因此旧的 `dex-composer-quota-map.txt` 只是部分输出。

#39 已调整为较低线程数与显式 JVM heap，并新增 `dex-detailed-owner-map.txt`，用于输出 Java 源文件命中位置、类候选与字段上下文。完成前不把候选类当作已证实 Hook 入口。


## Valdi Renderer 的属性传播语义（公开框架源码交叉验证）

另对照 Snapchat/Valdi 的公开框架实现（代码快照 `d40f94849d35afdbc15aa07b65423fba8b29ab16`）：

- `JSXBootstrap.ts:228-235)：`setViewModelProperties` 只是把属性传播到当前 Renderer。
- `Renderer.ts:2875-2884)：遍历属性并逐个调用 `setViewModelProperty`，忽略 `children`。
- `Renderer.ts:2558-2596)：属性值变化时创建新的 ViewModel 对象、标记 `viewModelChanged` 和 `needRendering`；回调值还会经过 callback reuse。
- `Renderer.ts:2454-2470)：`endComponent()` 检测 ViewModel 改变，将新对象赋给组件实例，并调用 `onViewModelUpdate(oldViewModel)`。
- `Renderer.ts:2351-2392)：新组件创建时，构造器接收初始 ViewModel；随后调用 `onCreate()`，再调用 `onViewModelUpdate(undefined)`。
- `Component.ts:42-58)：公开接口明确说明 `onViewModelUpdate` 在 ViewModel 提供或更新时触发。

公开源码链接：
- [Renderer.ts](https://github.com/Snapchat/Valdi/blob/d40f94849d35afdbc15aa07b65423fba8b29ab16/src/valdi_modules/src/valdi/valdi_core/src/Renderer.ts)
- [JSXBootstrap.ts](https://github.com/Snapchat/Valdi/blob/d40f94849d35afdbc15aa07b65423fba8b29ab16/src/valdi_modules/src/valdi/valdi_core/src/JSXBootstrap.ts)
- [Component.ts](https://github.com/Snapchat/Valdi/blob/d40f94849d35afdbc15aa07b65423fba8b29ab16/src/valdi_modules/src/valdi/valdi_core/src/Component.ts)

这与 APK 字节码观察到的 `setViewModelProperties(composer)`、`MessageComposerView` 的 `onViewModelUpdate` 行为一致，进一步确认这条指令是组件属性传播机制，不是业务层额度判断。

**边界：**公开 Valdi 仓库代码用于解释属性传播语义；尚未证明 APK 内嵌 Native/Valdi Runtime 与公开仓库该提交完全同版本。因此它不能代替 APK 自身的 Java/Kotlin Hook 签名，也不能据此假定可直接 Hook 到 TypeScript 方法名。

## 更新后的观测优先级

1. 上游 `ConversationView` 根 ViewModel 的 Native 创建/更新者（决定 `composer` 对象整体）。
2. Valdi Renderer 的 `setViewModelProperty("composer", ...)` 更新入口或其 Native bridge。
3. `MessageComposerView.onViewModelUpdate(previous)` 中 `submitEnabled` 的新旧值、`primaryAction`、`value`、`inputSession`、`replacement`。
4. `ConversationView.submit` 的父级校验结果。

在 Hook 设计上，优先做只读状态变化记录：时间、组件身份/generation、`submitEnabled` 新旧值、`primaryAction.kind`、输入会话/替换状态、触发的 ViewModel 更新路径。不要仅凭按钮颜色变化认定账户额度已耗尽。


## Android Native → Valdi 根 ViewModel 桥接（公开框架 API 追踪）

进一步追到 Snapchat/Valdi 公共仓库的 Android Kotlin 层。该实现提供了一个更靠近原生宿主的入口，能把应用传入的根 ViewModel 送进 Valdi Native Runtime：

```text
应用 Android 宿主
  └─ ValdiRootView.setViewModelUntyped(viewModel)
       └─ getValdiContext { it.viewModel = viewModel }
            └─ ValdiContext.viewModel setter
                 └─ native.setViewModel(ValdiMarshallable.from(value))
                      └─ Native Valdi Context
                           └─ 根组件 ViewModel 更新 / render
                                └─ ConversationView.viewModel
                                     └─ composer
                                          └─ MessageComposerView.viewModel
```

**公开 Android 源码入口与签名：**

| 类 / 文件 | 方法或属性 | 公开签名 / 行为 |
|---|---|---|
| `com.snap.valdi.views.ValdiRootView` | `setViewModelUntyped` | `(Any?) -> Unit`；将值传给当前 ValdiContext |
| `com.snap.valdi.context.ValdiContext` | `viewModel` setter | `set(Any?)`；更新 `innerViewModel`，调用 `native.setViewModel(ValdiMarshallable.from(value))` |
| `com.snap.valdi.IValdiRuntime` 扩展 | `loadUntypedView` | `(String, Any?, Any?, ValdiViewOwner?, InflationCompletion?) -> ValdiRootView` |
| `com.snap.valdi.ValdiRuntime` | `inflateViewAsync` | `(ValdiRootView, String, Any?, Any?, ValdiViewOwner?, InflationCompletion?, ValdiContextConfiguration?) -> Unit` |
| `com.snap.valdi.ValdiRuntime` | `doCreateValdiContext` | `(String, Any?, Any?, ValdiViewOwner?, ValdiContextConfiguration?) -> ValdiContext`，private |
| `com.snap.valdi.RuntimeNative` | `createContext` | `(String, Any?, Any?, Boolean) -> ValdiContext`；调用 NativeBridge |
| `com.snapchat.client.valdi.NativeBridge` | `createContext` | JNI bridge 入参为 runtime handle、componentPath、viewModel、componentContext、useSkia |

创建流程还存在一个细节：`doCreateValdiContext` 调用 `native.createContext(...)` 后，会调用 `context.setViewModelNoUpdate(viewModel)` 保存根模型镜像；根模型实际进入 native context 的动作发生在 `NativeBridge.createContext`。

公开源码：
- [ValdiRootView.kt](https://github.com/Snapchat/Valdi/blob/d40f94849d35afdbc15aa07b65423fba8b29ab16/valdi/src/java/com/snap/valdi/views/ValdiRootView.kt)
- [ValdiContext.kt](https://github.com/Snapchat/Valdi/blob/d40f94849d35afdbc15aa07b65423fba8b29ab16/valdi/src/java/com/snap/valdi/context/ValdiContext.kt)
- [IValdiRuntime.kt](https://github.com/Snapchat/Valdi/blob/d40f94849d35afdbc15aa07b65423fba8b29ab16/valdi/src/java/com/snap/valdi/IValdiRuntime.kt)
- [ValdiRuntime.kt](https://github.com/Snapchat/Valdi/blob/d40f94849d35afdbc15aa07b65423fba8b29ab16/valdi/src/java/com/snap/valdi/ValdiRuntime.kt)
- [RuntimeNative.kt](https://github.com/Snapchat/Valdi/blob/d40f94849d35afdbc15aa07b65423fba8b29ab16/valdi/src/java/com/snap/valdi/nativebridge/RuntimeNative.kt)

**用于 APK 定向核对的 DEX 符号：**
`ValdiRootView`、`setViewModelUntyped`、`ValdiContext`、`setViewModel`、`loadUntypedView`、`inflateViewAsync`、`doCreateValdiContext`、`RuntimeNative`、`createContext`、`NativeBridge`、`ValdiMarshallable`。

**版本边界：**以上是 Valdi 公开源码中可逐行确认的 Android API 与签名。APK 使用的 Valdi 版本/混淆映射尚未与该公开提交完成比对，因此这组签名是高价值定向核对目标，不记为 APK 中已验证的 Hook 签名。#39 的 DEX 定向报告需确认 APK 是否含有同名类/方法，以及是否存在 R8 混淆。


## DEX 验证状态

- #38：JADX 在约 45% 保存阶段因 `OutOfMemoryError: Java heap space` 退出，原生映射不完整。
- #39：已将 JADX 调为单线程、显式 `-Xmx4g`，并加入 Java 源码上下文扫描；当前 DEX 步骤仍在执行。
- #40：已排队，额外加入 `ValdiRootView`、`ValdiContext`、`setViewModelUntyped`、`loadUntypedView`、`inflateViewAsync`、`RuntimeNative`、`NativeBridge` 等符号，定向核对 APK 自身是否保留公开 Valdi API 或 R8 混淆后的等价实现。

在 #39/#40 的 APK 源码命中结果出来前，上表公开 API 仅作为可核验的追踪目标，未升级为 APK 内已验证方法。


### 根 ViewModel 更新的 NativeBridge 终点（进一步确认）

公开源码进一步明确了 Kotlin wrapper 到 JNI 的直连：

```text
ValdiRootView.setViewModelUntyped(viewModel)
  └─ ValdiContext.viewModel = viewModel
       └─ ContextNative.setViewModel(ValdiMarshallable.from(viewModel))
            └─ NativeBridge.setViewModel(contextHandle, viewModel)
```

`ContextNative.kt` 中的方法为：

```kotlin
fun setViewModel(viewModel: Any?) {
    withHandle { NativeBridge.setViewModel(it, viewModel) }
}
```

这将根模型更新链进一步收窄到：
- Kotlin 包装方法：`com.snap.valdi.nativebridge.ContextNative.setViewModel(Object)`
- JNI 入口：`com.snapchat.client.valdi.NativeBridge.setViewModel(long, Object)`

按 JVM 描述符推导的候选形式分别为：
- `(Ljava/lang/Object;)V`
- `(JLjava/lang/Object;)V`

该 JNI 调用的第一个参数是 Context native handle，而不是 Runtime native handle。这个区别用于筛选 DEX 方法调用与动态 Hook 参数。

公开源码：[ContextNative.kt](https://github.com/Snapchat/Valdi/blob/d40f94849d35afdbc15aa07b65423fba8b29ab16/valdi/src/java/com/snap/valdi/nativebridge/ContextNative.kt)。

**Hook 观察优先级：**
1. `ContextNative.setViewModel(Object)`：根模型更新的 Java/Kotlin 包装层；
2. `ValdiContext.setViewModel(Object)`：根模型 setter；
3. `ValdiRootView.setViewModelUntyped(Object)`：上层 View API；
4. `NativeBridge.setViewModel(long,Object)`：JNI 边界。
5. 在 Valdi JS 生命周期层对照 `ConversationView.onViewModelUpdate(previous)` 与 `MessageComposerView.onViewModelUpdate(previous)` 的前后值。

命中这些方法仍只证明根 ViewModel 更新路径；需要在运行时确认对象中包含 `composer.submitEnabled`，才能将它认定为目标状态的直接更新源。


## APK DEX #39：已确认的上传额度异常路径

#39 JADX 实际状态：
- `JADX_EXIT=3`，`ERROR - finished with errors, count: 322`；
- 处理进度到 `28118 / 61273`（约 45%），没有再出现 #38 的 `OutOfMemoryError`；
- 已导出约 44,954 个 Java 源文件供定向扫描；因此是部分反编译，不是全量完整成功。

报告中的确定命中：

1. **`com.openai.files.api.FileServiceException`**（`classes2.dex`）
   - 已恢复类定义；
   - 字段：`String a`、`defpackage.yh90 b`；
   - 构造器片段：`FileServiceException(String, String, Throwable, yh90, int)`。
   - DEX 中 `over_user_quota` / `library_storage_limit_exceeded` 等错误枚举与文件服务相关。

2. **`defpackage.pj90`**
   - 显式对 `FileServiceException` 作类型分支；
   - 读取异常字段 `a`，调用 `f(context, str)` 取得展示文本，再构造 `defpackage.t2e1`；
   - 这是文件服务异常到本地错误呈现模型的路径，不是已证明的消息发送按钮状态源。

3. **`defpackage.on90`**
   - 实现 `pn90`；
   - 保存 `FileServiceException` 与附加字符串。
   - 归入文件上传/异常处理候选链。

4. **`defpackage.wpj0`**
   - 错误枚举包含 `LibraryStorageLimitExceeded("library_storage_limit_exceeded")`；
   - 这是文件库存储额度项，不等同于消息发送额度。

5. **对话/限额相关配置**
   - `defpackage.os3`：注册 `no_auth_rate_limit_count`，默认值 10；
   - `defpackage.pt3`：序列化 `hasSeenSoftLimitModal`、`userMessageCount`、`hasUserLoggedInBefore` 等用户状态；
   - DEX 字符串包含 `UsageLimitsScreen`、`UsageLimitsContent`，但 #39 的已反编译 Java 命中报告尚未找到其归属源文件。

6. **发送状态误判排除**
   - `defpackage.pk51` 枚举包括 `VoiceIntegratedUxOff`、`VoiceIntegratedUxLoading`、`SendEnabled`、`SendDisabled`、`Stop`；
   - 该枚举与语音集成 UX 项目绑定，不能直接当作 Valdi 文本 Composer 的 `submitEnabled`。
   - #39 仍没有找到 Java/Kotlin 的 `submitEnabled` 赋值源或具体 Valdi Context 更新方法。

下一步继续利用 #40/#41 定向扫描 `ValdiRootView`、`ValdiContext`、`ContextNative` 与 `NativeBridge.setViewModel`，并扩大对 `FileUploadRateLimitException` 和 `PendingAttachmentPreparationHandler` 的方法上下文导出。


## JNI 声明级确认（公开 Valdi 生成代码）

新增核对到公开仓库的生成 Java 声明 `valdi/src/java/com/snapchat/client/valdi/NativeBridge.java:84)：

```java
public static native void setViewModel(long contextHandle, Object viewModel);
```

相邻根上下文创建声明：

```java
public static native Object createContext(
    long runtimeHandle,
    String componentPath,
    Object viewModel,
    Object componentContext,
    boolean useSnapDrawing
);
```

因此两条 JNI 路径参数含义不同：
- `createContext(J, String, Object, Object, Z) -> Object)：首参为 Runtime handle。
- `setViewModel(J, Object) -> void)：首参为 Context handle。

公开 JNI 源码：[NativeBridge.java](https://github.com/Snapchat/Valdi/blob/d40f94849d35afdbc15aa07b65423fba8b29ab16/valdi/src/java/com/snapchat/client/valdi/NativeBridge.java)。

APK 本体是否保留这一生成类/方法，继续由 #41/#42 的 DEX 类上下文和原始字符串报告确认。


## QuickJS 字节码更细化：disabled 的具体生成点

逐段复核 #38 原始反汇编后，确定 `disabled` 是在 `MessageComposerView:387` 的主操作解析函数中生成：

```javascript
if (primaryAction &&
    (primaryAction.visibility === Expanded || expanded) &&
    primaryAction.kind === Submit) {
    return {
      ...primaryAction,
      kind: Command,
      id: "submit",
      disabled: !viewModel.submitEnabled,
      onPress: submitAction,
      symbol: primaryAction.symbol ?? "↑",
      systemImageName: primaryAction.systemImageName ?? "arrow.up"
    };
}
```

之后 `MessageComposerView:413` 的动作渲染/点击路径还会检查：
- `acceptsInput(generation)`；
- 当前动作的 `id`、`menu`、`onPress` 是否仍与当前解析结果一致；
- `disabled` 是否仍为 false；
- 当前 `viewModel.value` 是否与闭包捕获值一致；
- 条件满足才调用 `onPress()`。

因此更准确的按钮链是：

```text
viewModel.submitEnabled
   └─ resolvePrimaryAction() [MessageComposerView:387]
        └─ disabled = !submitEnabled
             └─ renderAction(...) [MessageComposerView:413]
                  └─ 输入有效性 + 动作身份 + disabled + value 一致性
                       └─ submit(generation) [MessageComposerView:453]
                            └─ acceptsInput && submitEnabled
                                 └─ viewModel.onSubmit(value)
```

这进一步排除了“只改按钮视觉状态就能保证提交成功”的判断；界面状态、动作闭包一致性、输入会话有效性、父级 composer 状态都各有独立检查。真正的状态更新仍需从根 ViewModel 的 Native/Valdi 桥接点向上追踪。


## #41 原始 DEX 字符串池：目标 APK 已确认包含 Valdi 根 ViewModel API

#41 的 DEX 原始字符串扫描（不是 JADX 源码匹配）命中以下内容：

| DEX | 偏移 | 命中内容 | 证据等级 |
|---|---:|---|---|
| `classes2.dex` | `0x845b15` / `0x845b39` | `setViewModel`、`setViewModelNoUpdate`、`setViewModelUntyped` | DEX 字符串池直接命中 |
| `classes2.dex` | `0x739863` / `0x781f9b` | `com/snap/valdi/views/ValdiRootView` | DEX 类型/描述符字符串命中 |
| `classes2.dex` | `0x739775` / `0x7811eb` | `com/snap/valdi/context/ValdiContext` | DEX 类型/描述符字符串命中 |
| `classes2.dex` | `0x73ab65` / `0x73eb31` | 包含 `ValdiContext` 的方法描述符 | DEX 原始描述符命中 |
| `classes5.dex` | `0x7f29ad` / `0x7f29d8` | `com/snapchat/client/valdi/NativeBridge` | DEX 类型引用命中 |
| `classes8.dex` | `0x6e04c9` / `0x6e04d7` | `setViewModel`、`setViewModelUntyped` | DEX 字符串池直接命中 |
| `classes7.dex` | `0x958e82` | `UsageLimitsContent`、`UsageLimitsScreen` | DEX 字符串命中 |
| `classes4.dex` | `0xcc616a` | `UsageLimitsContent` | DEX 字符串命中 |

另有 `classes2.dex` 的类型表包含 `com/snapchat/client/valdi/NativeBridge`（与 Orbit 自己的 `com/openai/orbit/characters/NativeBridge` 是两个不同类，不能混淆）。

**重要修正：**#41 没有命中 `ContextNative` 这个确切类名；这说明目标 APK 与目前用来对照的公开 Valdi 源码在 Android bridge 的包装类布局上存在差异，或者该类未进入当前 JADX 导出。不得把公开源码里的 `ContextNative` 直接当成目标 APK 已存在类。

**当前目标 APK 侧已证实：**Valdi `ValdiRootView` / `ValdiContext` 类型、`setViewModelUntyped` / `setViewModel` 方法名及 `com.snapchat.client.valdi.NativeBridge` 类型引用均存在于 DEX 字符串/类型索引。尚未证实：这些符号所属的具体定义类、方法访问标志、精确参数 descriptor 与调用路径。#42 的定向类源码导出继续确认。


## #42 针对性 DEX 类导出：上传准备限流异常已恢复

#42 的 `reports/dex-targeted-class-context.txt` 恢复了两个位于 `classes6.dex` 的实际类：

### `com.openai.feature.conversations.upload.FileUploadRateLimitException`

```java
public final class FileUploadRateLimitException extends IllegalStateException {
    public final defpackage.h2v a;

    public FileUploadRateLimitException(defpackage.h2v value) {
        super("File upload rate limited");
        this.a = value;
    }
}
```

该类不是泛化的文件服务异常；它具有专门的上传限流异常类型和 `h2v` 状态载荷。

### `com.openai.feature.conversations.impl.coordinator.PendingAttachmentPreparationHandler$PendingAttachmentRateLimitedException`

- 已恢复为独立异常类，继承 `java.lang.Exception`；
- 当前 JADX 源输出没有恢复其外层 `PendingAttachmentPreparationHandler`；
- 该嵌套异常的存在说明附件准备阶段有专门的限流分支。

### 当前分流判断

- `FileUploadRateLimitException` / `PendingAttachmentRateLimitedException`：附件上传或准备限流；
- `FileServiceException`：文件服务错误到错误提示模型的转换；
- `LibraryStorageLimitExceeded`：文件库存储空间额度；
- `submitEnabled`：Valdi 消息 Composer 的发送状态。

这四条路径暂时不能合并为“发送消息额度”。后续追踪要看 PendingAttachment 的失败是否会改变根 `composer` 对象；目前尚无该因果证据。

**DEX 类上下文状态：**#42 对 `ValdiRootView`、`ValdiContext`、`ContextNative`、`RuntimeNative` 的指定 Java 源路径仍输出 `NOT_DECOMPILED_OR_CLASS_NAME_OBFUSCATED`。这只是 JADX 源输出缺失，不推翻 #41 的 DEX 类型/字符串池命中。#43 新增导出 `NativeBridge`、`ContextManager`、`ComposeValdiRootView`，而新的轻量 DEX 表解析器会直接从 `class_defs / method_ids / proto_ids / class_data` 确认这些方法是否真正定义在 APK 中。


## 直接 DEX 表解析 #1：目标 APK 内的完整类定义与 JVM 描述符

轻量工作流 `apk-dex-symbol-map.yml` 已成功解析目标 APK 的 DEX 表，不依赖 JADX 的 Java 源码恢复。证据来自 `base.apk!classes2.dex` 的 `class_defs`、`class_data_items`、`method_ids`、`proto_ids` 与 `field_ids`。

### 1. `com.snap.valdi.context.ValdiContext`

DEX 确认类定义和方法实现：

| 成员 | JVM 描述符 | access | code_off |
|---|---|---:|---:|
| `setViewModel` | `(Ljava/lang/Object;)V` | `0x1` public | `0x69b714` |
| `setViewModelNoUpdate` | `(Ljava/lang/Object;)V` | `0x11` public final | `0x69b754` |
| `getViewModel` | `()Ljava/lang/Object;` | `0x1` public | `0x69ad8c` |
| `getNative` | `()Lyhu;` | `0x11` public final | `0x69a8dc` |

关键字段：
- `innerViewModel:Ljava/lang/Object;`
- `native:Lyhu;`
- `rootViewHandler:Lw8e0;`
- `owner:Lh2g1;`

其中 `setViewModel` 与 `setViewModelNoUpdate` 是两个不同入口，后续需分别读取方法体，区分 JNI 更新与仅修改 Java 侧缓存的路径。

### 2. `com.snap.valdi.views.ValdiRootView`

目标 APK 的真实定义：
- `setViewModelUntyped(Ljava/lang/Object;)V`
- access `0x11`（public final）
- `code_off=0x6a8254`

继承关系：`ValdiRootView extends ValdiView`。应用级 `com.openai.valdi.compose.ComposeValdiRootView` 则继承 `ValdiRootView`，其自身未覆盖 `setViewModelUntyped`。

### 3. `com.snapchat.client.valdi.NativeBridge`

目标 APK 的 JNI 声明：
- `setViewModel(JLjava/lang/Object;)V`
- access `0x109` = public + static + native
- `code_off=0`（JNI native，无 DEX Java 方法体）

因此 APK 内精确入口是：

```java
public static native void setViewModel(long contextHandle, Object viewModel);
```

与之并列的 `createContext` 签名是：

```text
(JLjava/lang/String;Ljava/lang/Object;Ljava/lang/Object;JZ)Ljava/lang/Object;
```

注意目标 APK 的 `createContext` 带有额外的 long 参数，和所参考公开 Valdi 版本的 Java API 不完全相同。

### 4. `com.snap.valdi.context.ContextManager`

目标 APK 定义：
- `createContext(JILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/Object;Lcom/snap/valdi/context/ValdiContext;)Lcom/snap/valdi/context/ValdiContext;`
- access `0x11`（public final）
- `code_off=0x69a7bc`

### 5. `com.openai.valdi.compose.ComposeValdiRootView`

目标 APK 的类定义存在于 `classes8.dex`：
- extends `com.snap.valdi.views.ValdiRootView`
- 未定义 `setViewModelUntyped` 覆盖方法
- 提供触摸、绘制、宿主可见性和 attachment token 相关方法

这意味着实际根 View 更新会沿继承的 `ValdiRootView.setViewModelUntyped` 进入 ValdiContext，而不是由 Compose 子类重新实现一套 ViewModel 更新。

### 当前 Hook 候选分级

| 优先级 | 类 / 方法 | 作用 | 状态 |
|---|---|---|---|
| P0 | `com.snap.valdi.context.ValdiContext.setViewModel(Object)` | 根 ViewModel 更新入口 | APK 类定义、方法签名和 code_off 已确认 |
| P0 | `com.snapchat.client.valdi.NativeBridge.setViewModel(long,Object)` | JNI 更新终点 | APK 内 public static native 声明已确认 |
| P1 | `com.snap.valdi.views.ValdiRootView.setViewModelUntyped(Object)` | Android 根 View API | APK 类定义和方法签名已确认 |
| P1 | `com.snap.valdi.context.ValdiContext.setViewModelNoUpdate(Object)` | Java 侧缓存/无更新路径 | APK 类定义和方法签名已确认 |
| P2 | `com.snap.valdi.context.ContextManager.createContext(...)` | 创建根上下文 | APK 类定义和方法签名已确认 |
| P2 | `com.openai.valdi.compose.ComposeValdiRootView` | ChatGPT Compose 根容器 | APK 类定义已确认 |

**关键边界：**这些签名确认的是 Valdi 根 ViewModel 更新机制，尚未单凭签名证明每一次传入的对象都含有 `composer.submitEnabled`。下一步应反汇编 `ValdiContext.setViewModel`（code offset `0x69b714`）和 `ValdiRootView.setViewModelUntyped`（`0x6a8254`）的 DEX 指令，验证 `setViewModel` 是否调用 `NativeBridge.setViewModel`，再追溯哪个 ChatGPT 业务类构造/更新根 ViewModel。

解析报告 artifact：`chatgpt-1.2026.335-dex-valdi-method-index`，Actions run #1；后续 #2 已将 `Lyhu` 和相关混淆包装类加入类定义索引，专门解决 `ValdiContext.native` 的实际包装类型。


## 混淆 Native 包装层的第二轮 DEX 发现

扩展 DEX 索引后，已确认：

- `ValdiContext.native` 字段类型为 `Lyhu`；
- `Lyhu` 是 APK 中真实类定义，构造器为 `Lyhu.<init>(J,Lbj31;)V)；
- `ValdiContext.getNative()Lyhu;` 返回这一包装对象；
- APK 另有抽象接口 `Lg9e0`，其中包含 `getViewModel()Object`、`setViewModel(Object)V)、`setRootView(ValdiRootView)V)、`getRootView()ValdiRootView`、`destroy()V) 等根上下文行为；
- `ValdiContext` 的真实字段 `rootViewHandler:Lw8e0`，而 `Lw8e0) 接口声明 `d(Lyhu;)Lw8e0;`，说明 RootView 管理器显式接收该 native 包装对象。

这组结构表明 APK 内的 Valdi 分层至少包括：
1. 公开的 `ValdiContext` Java 层 ViewModel；
2. `Lyhu` native handle 包装层；
3. `Lg9e0` 根上下文/RootView 接口；
4. `NativeBridge.setViewModel(long,Object)` JNI 终点。

目前没有把 `Lyhu` 误记为公开版本中的 `ContextNative`；它是目标 APK 的具体混淆包装类。#3 直接 DEX 指令解析正在进一步还原 `ValdiContext.setViewModel`、`ValdiRootView.setViewModelUntyped)、`ContextManager.createContext) 的 invoke 目标和调用者。


## 直接 DEX 指令解析 #3：ValdiContext → JNI 调用链闭环

新增 `reports/dex-valdi-callgraph.txt`，对目标 APK 的 DEX `code_item` 逐指令解析 invoke（不是单纯字符串扫描）。在 `base.apk!classes2.dex` 中得到以下真实指令：

### 1. `ValdiContext.setViewModel(Object)` 方法体

方法：
`Lcom/snap/valdi/context/ValdiContext;->setViewModel(Ljava/lang/Object;)V`

指令调用序列：

| 偏移 | invoke 目标 |
|---:|---|
| `+0x000c` | `java.lang.Object.getClass()Ljava/lang/Class;` |
| `+0x0012` | `prf1.a(Object) : ValdiMarshallable` |
| `+0x001e` | `NativeHandleWrapper.getNativeHandle()J` |
| `+0x0026` | `NativeBridge.setViewModel(J,Object)V` |

因此，根 ViewModel 的 Java → JNI 更新链已在 APK 本体内直接闭合：

```text
ValdiContext.setViewModel(Object)
   ├─ prf1.a(Object) -> ValdiMarshallable
   ├─ NativeHandleWrapper.getNativeHandle() -> long contextHandle
   └─ NativeBridge.setViewModel(contextHandle, marshallable)
```

这里的第二参数已先转换为 ValdiMarshallable，而不是将原始 ViewModel 对象原封不动直传 JNI。

### 2. `ValdiRootView.setViewModelUntyped(Object)`

DEX 方法体内：
- `+0x0006` 创建 `Lvux(Object, byte)`；
- `+0x000c` 调用 `ValdiRootView.getValdiContext(Function1)`。

反向调用索引确认：
`Lvux.invoke(Object)` 是实际调用 `ValdiContext.setViewModel(Object)` 的回调点。

### 3. 其他真实调用者

DEX 逆向调用索引发现以下方法调用 `ValdiContext.setViewModel(Object)`：

| 调用者 | 调用目标 |
|---|---|
| `Lhki0.invoke(Object,Object)` | `ValdiContext.setViewModel(Object)` |
| `Liki0.setViewModel(Object)` | `ValdiContext.setViewModel(Object)` |
| `Lvux.invoke(Object)` | `ValdiContext.setViewModel(Object)` |

另有：
- `ValdiGeneratedRootView.setViewModel(Object)` 直接委托 `ValdiRootView.setViewModelUntyped(Object)`；
- `Lh351.invoke()` 通过 `Lg9e0.setViewModel(Object)` 接口调用根上下文；
- 这些类是下一轮两跳调用图的重点，因为它们可能连接 Android 宿主、Compose 根视图与业务 ViewModel。

### 4. Context 创建链

`ContextManager.createContext(...)` 的真实指令包括：
1. 创建 `Lyhu(long, bj31)` native handle 包装；
2. 创建 `ValdiContext(Lyhu, ...)`；
3. 取出 `rootViewHandler:Lw8e0`；
4. 调用 `Lw8e0.d(Lyhu)` 创建/绑定 RootView handler；
5. 写回 `ValdiContext.rootViewHandler`。

另一个运行时工厂 `mwf1.d(String,Object,Object,...)`：
- 调用 `NativeBridge.createContext(...)`；
- 随后调用 `ValdiContext.setViewModelNoUpdate(Object)` 初始化 Java 侧模型缓存。

因此 `setViewModelNoUpdate` 与真正跨 JNI 的 `setViewModel` 分工明确：前者用于创建时的本地模型同步路径；后者执行 NativeBridge ViewModel 更新。

## Hook 观测点更新

当前可验证的最小观察链：

1. `ValdiRootView.setViewModelUntyped(Object)`：根 View 输入更新事件；
2. `ValdiContext.setViewModel(Object)`：模型转换和 JNI 提交；
3. `NativeBridge.setViewModel(long,Object)`：JNI 终点；
4. `Lvux.invoke(Object)`、`Liki0.setViewModel(Object)`、`Lhki0.invoke(Object,Object)`：上游不同调用路径。

用于确认 ChatGPT 文本 Composer 的判据仍是：传入根 ViewModel 或组件 ViewModel 中的 `composer.submitEnabled` 新旧值是否对应改变。当前已证明通用根 ViewModel 的更新机制，尚未把具体 ChatGPT composer 字段的更新者归到某一个业务调用者。


## #7：Composer 字段命中去重与业务归属核对

#7 将三个容易误判为主聊天 Composer 的 DEX 结果拆开确认：

| 混淆类 | 字段 | 构造器/调用方 | 实际归属 |
|---|---|---|---|
| `Lcmm0` | `_composerSidePadding`、`_isComposerFocused` | 构造器参数含 `MalteseState`；由 `Lb6w0.a(...)` 创建；被 `MaltesePlayer.create(...)` 接收 | Maltese 播放器组件 |
| `Lidd0` | `_composerBottomInset` | 构造器含 HealthAppearance、HealthTab、HealthLaunchRequest；由 `HealthHybridRoot.create(...)` 接收 | Health 混合根组件 |
| `Lkhd0` | `_composerInset` | 构造器含字符串、Boolean、Double；由 `HealthShellPreviewApp.create(...)` 接收 | Health 预览壳 |
| `Lsu90` | `_onPrimaryAction`、`_onPrimaryActionVisibilityChanged`、`_onPrimaryActionWithVariant` | 构造器含 `OAIPlatformServices`；`FinanceBlankSlateComponent.create(...)` 参数含 `Lsu90` | Finance Blank Slate 的主操作回调模型 |

这些类属于专用业务组件的 Valdi ViewModel 字段，不是 `oai_conversation.MessageComposerView` 的 `composer.submitEnabled`。因此不再把这些字段作为主聊天发送按钮的直接 Hook 目标。

### #7 当前结论

- Valdi 根 ViewModel → JNI：已由真实 APK DEX invoke 闭环。
- 主聊天 JS 子组件 `MessageComposerView` 的消费状态：已通过 QuickJS 确认。
- Java 侧相似命名字段：已经筛出并剔除 Maltese / Health / Finance 等误命中。
- 主聊天 `composer.submitEnabled` 的实际业务提供者：仍未在 Java DEX 中找到直接定义。更可能经过根屏幕 ViewModel/Valdi Native marshalling 后，由 JS 组件树内部进一步计算/传播；此推断尚需运行时探针或更深的 JS renderer 证据确认。

下一轮优先追踪 `ConversationView` 所在的 Valdi JS module component 入口和主屏幕根 ViewModel，而不是继续扩大搜索所有名为 composer 的业务字段。


## #6/#7 DEX 两跳调用图：通用 Compose 根工厂未发现主聊天 ConversationRoot

直接 DEX invoke-callsite 报告还解析了通用接口：

`Li9e0.x(ValdiGeneratedRootView, String, Object, Object, Function1)V`

它通过 Valdi 运行时把生成式 Android View、组件路径、ViewModel、componentContext 与回调绑定到 Valdi Context。全量 DEX 逆向调用索引共记录 139 个不同的调用点（约 139 个 feature component factory）。

在这 139 个调用者中可见：
- Ads、Commerce Reporting、Explore Feed、Family、Finance、Health、Learning、Library、Maps、Global Search、Shopping、Subscription Pricing、Wallet 等 Valdi feature roots；
- 没有 `ConversationView`、`MessageComposerView` 或 `oai_conversation` 对应的 Android 生成根类。

这个阴性结果不是“聊天不用 Valdi”的证明；`oai_conversation` 的消息界面已经在 APK 的 Valdi JS module 中确认存在。更合理的下一步是定位主聊天宿主的上层 Java/Kotlin Activity/Fragment/屏幕容器如何挂载 JS 页面，而非继续把 139 个业务子页面的 Compose 根工厂逐个加入 Hook 列表。

### 业务路径优先级调整

1. `ConversationView` / `MessageComposerView` 的 JS 生命周期与组件属性传播（当前主线）；
2. 外层聊天页面宿主向 Valdi 根 View / JS bundle 注入 `oai_conversation` 所需组件树的路径；
3. 只有发现根 ViewModel 中真实出现 `composer` 字段时，才将 Java 根模型 Hook 作为主发送按钮的直接观察源。

本节的 139 调用点数量来自 #6/#7 的 DEX 调用图文件，不是用字符串搜索估算。
