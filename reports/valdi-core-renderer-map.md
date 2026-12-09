# ChatGPT Valdi Core Renderer 状态传播报告

## 来源

- APK：ChatGPT 1.2026.335
- 模块：`assets/valdi_core.valdimodule`
- 反汇编文件：`valdi-core-renderer-disassembly.txt`
- GitHub Actions artifact：`chatgpt-1.2026.335-valdi-core-renderer`
- Artifact ID：`16329738192`
- SHA-256（原始解压模块）：由 renderer audit workflow 输出
- QuickJS：使用 Snapchat/Valdi 仓库配套 QuickJS reader/dumper 构建，反汇编成功。
- 反汇编文本：97,913 行，2,304,297 字节。

## 确认到的关键函数

下列 source line 是 Valdi 编译模块中的 JS 源位置映射，不是 APK Java/Kotlin 方法行号，也不是 Xposed Hook 签名。

### 1. Renderer:1562 — 单属性 ViewModel 更新

该函数有两个参数，并执行以下操作：

1. 通过 `getCurrentComponent()` 取得正在构建/更新的组件节点。
2. 读取当前组件的 `viewModel`；空值时创建对象。
3. 取得当前 ViewModel 的 `children` 子树/slot 元数据。
4. 根据当前属性 key 和 slot/child 状态处理特殊 child 更新。
5. 对普通属性，将新 key/value 合入 ViewModel。
6. 根据已有值和组件状态更新 `viewModelChanged`、`needRendering`。

同一模块中 `Renderer:1639` 的回调体明确跳过 `children` 属性，其他属性调用 `this.setViewModelProperty(key, value)`。这一点与批量 ViewModel 属性迭代逻辑相对应。

### 2. Renderer:1638 — 批量 ViewModel 属性更新

函数使用 `enumeratePropertyList` 遍历属性列表，并通过回调对每个属性执行单项更新。回调将普通属性传给 `setViewModelProperty(key, value)`，跳过保留的 `children` 字段。

因此，组件收到 `setViewModelProperties(composer)` 后，不是只保存一个 opaque 对象引用；Renderer 会将 composer 的属性逐个合入当前组件 ViewModel。

### 3. Renderer:1643 — 整体替换 ViewModel

函数先读取当前组件 ViewModel，并与传入对象比较。不同则：
- 设置 `needRendering` 与 `viewModelChanged`；
- 将 property list 转换为对象；
- 写回当前组件的 `viewModel`。

这与增量 `setViewModelProperty` 是两种不同更新路径。

### 4. Renderer:1388 — 新组件创建生命周期

创建路径：
1. 根据 component constructor 和 context 创建组件实例；
2. 调用实例 `onCreate()`；
3. 触发可选 onCreate observer；
4. 如初始 ViewModel 存在，立即调用实例 `onViewModelUpdate(undefined)`；
5. 清除初始 `viewModelChanged` 标志；
6. 调用组件创建完成的 observer。

因此首次创建和后续更新传给 onViewModelUpdate 的 previous 参数不同：首次为 undefined。

### 5. Renderer:1433 — 组件 ViewModel 更新生命周期

当组件实例已存在且节点 `viewModelChanged` 为 true：
1. 保存实例当前 `viewModel` 作为 previous；
2. 将节点的新 `viewModel` 写入实例；
3. 调用实例 `onViewModelUpdate(previous)`；
4. 随后执行渲染流程，调用实例 `onRender()`。

这直接验证了 APK 内 Valdi JS child component 的状态传播和回调时机。

## 与 ChatGPT 主 Composer 链的合并

结合 `oai_conversation` 字节码：

```text
ConversationView receives parent viewModel
  └─ extracts viewModel.composer
      └─ creates MessageComposerView
          └─ setViewModelProperties(composer)
              └─ Renderer.setViewModelProperties [Renderer:1638]
                  └─ Renderer.setViewModelProperty(key, value) [Renderer:1562]
                      └─ component.viewModelChanged = true
                          └─ Renderer.renderComponent [Renderer:1433]
                              └─ MessageComposerView.onViewModelUpdate(previous)
                                  └─ reads viewModel.submitEnabled
                                      └─ resolvePrimaryAction -> disabled = !submitEnabled
```

此链路已把两个此前独立的事实连起来：
- `ConversationView` 确实把整个 composer 对象传入 `MessageComposerView`；
- Valdi Core 确实逐属性传播 ViewModel，并在更新后调用组件实例 `onViewModelUpdate(previous)`。

因此，主聊天的 `submitEnabled` 至少存在两种可能来源：
1. 父级 `composer` 对象整体或增量更新，Renderer 将其传播到 child ViewModel；
2. `MessageComposerView` 的内部逻辑或上游订阅在组件树内再次更新状态。

第二项仍需继续反汇编 `MessageComposerView.onViewModelUpdate` 的完整函数，并结合运行时事件确认；当前静态链不能单独证明账户用量限制是唯一原因。

## 对 AIHook 当前探针的影响

现有 `ValdiStateProbe` 的四个 Java Hook 点观察 Android 根 ViewModel：
- `ValdiRootView.setViewModelUntyped(Object)`
- `ValdiContext.setViewModel(Object)`
- `ValdiContext.setViewModelNoUpdate(Object)`
- `ValdiContext.getViewModel()`

本报告确认 child component 的 ViewModel 更新发生在 Valdi JS Renderer 内部。根 Context 更新 Hook 不保证每次 child composer 更新都会触发。因此：
- 探针没有 `composerFound` 事件，不能据此判定 Composer 没有状态；
- 根对象没有变化时，child ViewModel 仍可能独立更新；
- 要完整捕获主 Composer，需要在 Valdi JS Renderer 生命周期上观察 `MessageComposerView.onViewModelUpdate(previous)`，或在 Renderer 维护的 component instance/virtual node 层记录定向状态字段。

## 下一阶段

1. 从 QuickJS 报告中提取 `MessageComposerView.onViewModelUpdate` 完整字节码函数体，列出字段读取、分支和所有可写状态字段。
2. 查找 Valdi JS Renderer 与 Android Native Runtime 之间可用于运行时注入/回调的桥接 API。
3. 设计 child component 专用只读探针：按 component constructor 名称筛选 `MessageComposerView`，只记录 `submitEnabled`、`primaryAction.kind/visibility`、previous/current 状态差异，不记录输入正文。
4. 将探针事件与 `ValdiStateProbe` 根 ViewModel 事件关联，判定状态变化发生于根模型更新、child 属性传播，还是组件内部状态转换。

## 证据边界

- 上述 Renderer 行为来自目标 APK 的 `valdi_core.valdimodule` QuickJS 字节码反汇编，不是仅从公开 Valdi 源码类推。
- `Renderer:1562/1638/1643/1388/1433` 是 JS source line 映射。
- 这些方法不是 Java/Kotlin/Xposed 方法签名。
- 当前未执行 APK 的 runtime JS hook；静态调用链已确认，运行时因果仍待探针验证。
