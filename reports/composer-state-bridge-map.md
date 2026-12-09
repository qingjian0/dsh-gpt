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
