package com.gpt.hook

import android.view.View
import io.github.libxposed.api.XposedInterface
import com.gpt.hook.diagnostics.ComposerSnapshotDiff
import com.gpt.hook.diagnostics.EventBuffer
import com.gpt.hook.diagnostics.ModuleLogger
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Read-only Valdi native-attribute probes for ChatGPT 1.2026.335.
 *
 * The composer and attachment menu are Valdi/QuickJS components. This hook
 * operates at the NativeBridge attribute boundary, below their JS renderers.
 * It observes interaction booleans and callback bindings without mutating
 * callback objects, visibility, loading state, or server-side quota state.
 */
internal object ValdiComposerOverride {
    private val attributeNames = ConcurrentHashMap<String, String>()
    private val reported = ConcurrentHashMap.newKeySet<String>()
    private val observedModels = ConcurrentHashMap<String, String>()
    private val observedAttributes = ConcurrentHashMap<String, String>()
    private val contextMetadata = ConcurrentHashMap<Long, String>()
    private val nodeIdentities = ConcurrentHashMap<Long, String>()
    private val nodeMenuItems = ConcurrentHashMap<Long, String>()
    private val viewsByNode = Collections.synchronizedMap(WeakHashMap<View, Long>())
    // Correlates a synchronous Valdi callback dispatch with the View click that entered it.
    private val activeClick = ThreadLocal<ActiveClick?>()
    private val interactionAttributes = setOf(
        "disabled", "accessibilitystatedisabled", "enabled", "buttonenabled",
        "touchenabled", "interactionenabled", "userinteractionenabled",
        "clickable", "visibility", "visible", "loading", "busy",
        "canpick", "ispicking", "picking", "isbusy", "browsingrecentphotos", "isloading",
        "sources", "entries", "items", "identity", "session", "host",
        // ComposerMenuContentView item state: capture capability/selection metadata
        // without retaining item titles, accessibility copy, IDs, or disabled reasons.
        "id", "title", "label", "accessibilitylabel", "selected", "disabledreason",
        "submitenabled", "onsubmit", "ontap", "onpress", "onnativepress",
        "onselect", "onhold", "onlongpress"
    )
    private val dispatchAttributes = setOf(
        "submitenabled", "onsubmit", "ontap", "onpress", "onnativepress",
        "onselect", "onhold", "onlongpress"
    )
    private val quotaTextAttributes = setOf(
        "text", "label", "title", "subtitle", "description", "accessibilitylabel"
    )

    fun install(framework: XposedInterface, classLoader: ClassLoader, events: EventBuffer) {
        val bridge = runCatching {
            classLoader.loadClass("com.snapchat.client.valdi.NativeBridge")
        }.getOrElse {
            ModuleLogger.w("Valdi NativeBridge unavailable: ${it.javaClass.simpleName}")
            return
        }

        hookRootModel(framework, classLoader, events,
            "com.snap.valdi.context.ValdiContext", "setViewModel", "dsh.hook.valdi.root-model")
        hookRootModel(framework, classLoader, events,
            "com.snap.valdi.context.ValdiContext", "setViewModelNoUpdate", "dsh.hook.valdi.root-cache")
        hookRootModel(framework, classLoader, events,
            "com.snap.valdi.views.ValdiRootView", "setViewModelUntyped", "dsh.hook.valdi.root-view")
        hookRootModel(framework, classLoader, events,
            "com.snap.valdi.views.ValdiGeneratedRootView", "setViewModel", "dsh.hook.valdi.generated-root")

        hookNativeBridgeModel(framework, bridge, events)
        hookRootModelGetter(framework, classLoader, events)
        hookNativeBridgeComponentFunction(framework, bridge, events)
        hookNativeBridgeCallbackDispatch(framework, bridge, events)
        hookValdiViewClick(framework, events)

        hookExact(
            framework, bridge, "setValueForAttribute",
            arrayOf(Long::class.javaPrimitiveType!!, String::class.java, Any::class.java, Boolean::class.javaPrimitiveType!!),
            "dsh.hook.valdi.attribute-set"
        ) { args ->
            if (args.size < 3 || args[1] !is String) false
            else rewriteValue(bridge, number(args[0]), args[1] as String, args, 2, events)
        }

        hookExact(
            framework, bridge, "bindAttribute",
            arrayOf(Long::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, String::class.java,
                Boolean::class.javaPrimitiveType!!, Any::class.java, Any::class.java),
            "dsh.hook.valdi.attribute-bind"
        ) { args ->
            if (args.size < 5 || args[0] !is Number || args[1] !is Number || args[2] !is String) false
            else {
                val nodeId = number(args[0])
                val attributeId = number(args[1])
                val name = args[2] as String
                if (nodeId != 0L) attributeNames["$nodeId|$attributeId"] = name
                rewriteValue(bridge, nodeId, name, args, 4, events)
            }
        }

        hookExact(
            framework, bridge, "bindMarshallableAttribute",
            arrayOf(Long::class.javaPrimitiveType!!, String::class.java, Boolean::class.javaPrimitiveType!!,
                Any::class.java, String::class.java, Long::class.javaPrimitiveType!!),
            "dsh.hook.valdi.attribute-bind-marshallable"
        ) { args ->
            if (args.size < 4 || args[1] !is String) false
            else rewriteValue(bridge, number(args[0]), args[1] as String, args, 3, events)
        }

        hookExact(
            framework, bridge, "valueChangedForAttribute",
            arrayOf(Long::class.javaPrimitiveType!!, Long::class.javaPrimitiveType!!,
                Long::class.javaPrimitiveType!!, Any::class.java),
            "dsh.hook.valdi.attribute-value-changed"
        ) { args ->
            if (args.size < 4) false
            else {
                val nodeId = number(args[1])
                val name = attributeNames["$nodeId|${number(args[2])}"] ?: return@hookExact false
                rewriteValue(bridge, nodeId, name, args, 3, events)
            }
        }

        runCatching {
            val nodeImpl = classLoader.loadClass("defpackage.f2g1")
            val setter = nodeImpl.declaredMethods.firstOrNull { method ->
                method.name == "k" && method.parameterTypes.contentEquals(
                    arrayOf(String::class.java, Any::class.java, Boolean::class.javaPrimitiveType!!)
                )
            } ?: error("Valdi IValdiViewNode.k(String,Object,boolean) not found")
            framework.hook(setter).setId("dsh.hook.valdi.node-attribute-set").intercept { chain ->
                val args = chain.getArgs().toMutableList()
                val name = args.getOrNull(0) as? String
                val nativeHandle = invokeNoArg(chain.getThisObject(), "getNativeHandle")
                val changed = name != null && nativeHandle is Number &&
                    rewriteValue(bridge, nativeHandle.toLong(), name, args, 1, events)
                if (changed) chain.proceed(args.toTypedArray()) else chain.proceed()
            }
            ModuleLogger.i("Valdi IValdiViewNode attribute hook installed")
        }.onFailure {
            ModuleLogger.w("Valdi node attribute hook unavailable: ${it.javaClass.simpleName}")
        }
    }

    private fun hookExact(
        framework: XposedInterface,
        owner: Class<*>,
        methodName: String,
        parameterTypes: Array<Class<*>>,
        hookId: String,
        rewrite: (MutableList<Any?>) -> Boolean
    ) {
        runCatching {
            val method = owner.declaredMethods.firstOrNull { candidate ->
                candidate.name == methodName && candidate.parameterTypes.contentEquals(parameterTypes)
            } ?: error("$methodName exact descriptor not found")
            framework.hook(method).setId(hookId).intercept { chain ->
                val args = chain.getArgs().toMutableList()
                if (runCatching { rewrite(args) }.getOrDefault(false)) chain.proceed(args.toTypedArray())
                else chain.proceed()
            }
            ModuleLogger.i("Valdi attribute hook installed: $methodName")
        }.onFailure {
            ModuleLogger.w("Valdi attribute hook unavailable: $methodName (${it.javaClass.simpleName})")
        }
    }

    /**
     * Root model methods and Object signatures are confirmed in the 1.2026.335
     * DEX map. Observe the named composer.submitEnabled value before Valdi
     * receives the model; no business-state fields or callbacks are rewritten.
     */
    private fun hookRootModel(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer,
        className: String,
        methodName: String,
        hookId: String
    ) {
        runCatching {
            val owner = classLoader.loadClass(className)
            val method = owner.declaredMethods.firstOrNull {
                it.name == methodName && it.parameterTypes.contentEquals(arrayOf(Any::class.java))
            } ?: error("$className.$methodName(Object) not found")
            framework.hook(method).setId(hookId).intercept { chain ->
                val args = chain.getArgs().toMutableList()
                val model = args.firstOrNull()
                val context = chain.getThisObject()
                val contextId = (invokeNoArg(context, "getContextId") as? Number)?.toLong() ?: 0L
                val component = invokeNoArg(context, "getComponentPath")?.toString()?.take(120) ?: "?"
                val module = invokeNoArg(context, "getModuleName")?.toString()?.take(80) ?: "?"
                val bundle = invokeNoArg(context, "getBundleName")?.toString()?.take(80) ?: "?"
                val metadata = "ctx=" + contextId + ";component=" + component +
                    ";module=" + module + ";bundle=" + bundle
                if (contextId != 0L) {
                    contextMetadata[contextId] = metadata
                    if (contextMetadata.size > 256) {
                        contextMetadata.keys.take(64).forEach { contextMetadata.remove(it) }
                    }
                }
                val source = className + "." + methodName + ";" + metadata + ";site=" + captureCallSite()
                if (model != null && isComposerModel(model, source)) {
                    // Capture both sides of the Valdi model hand-off. The post snapshot
                    // detects synchronous normalization/mutation performed by the setter;
                    // it does not claim to observe later asynchronous producer updates.
                    observeComposerModel(model, source + ";phase=before", events)
                    val result = chain.proceed()
                    observeComposerModel(model, source + ";phase=after", events)
                    result
                } else {
                    chain.proceed()
                }
            }
            ModuleLogger.i("Valdi root model hook installed: $className.$methodName")
        }.onFailure {
            ModuleLogger.w("Valdi root model hook unavailable: $className.$methodName (${it.javaClass.simpleName})")
        }
    }

    private fun hookRootModelGetter(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        runCatching {
            val owner = classLoader.loadClass("com.snap.valdi.context.ValdiContext")
            val method = owner.declaredMethods.firstOrNull {
                it.name == "getViewModel" && it.parameterTypes.isEmpty()
            } ?: error("ValdiContext.getViewModel() not found")
            framework.hook(method).setId("dsh.hook.valdi.root-model-read").intercept { chain ->
                val result = chain.proceed()
                if (result != null) {
                    val context = chain.getThisObject()
                    val contextId = (invokeNoArg(context, "getContextId") as? Number)?.toLong() ?: 0L
                    val metadata = contextMetadata[contextId] ?: "ctx=" + contextId + ";component=?"
                    val source = "ValdiContext.getViewModel;" + metadata + ";site=" + captureCallSite()
                    if (isComposerModel(result, source)) {
                        observeComposerModel(result, source, events)
                    }
                }
                result
            }
            ModuleLogger.i("Valdi root model getter observer installed")
        }.onFailure {
            ModuleLogger.w("Valdi root model getter observer unavailable: " + it.javaClass.simpleName)
        }
    }

    /**
     * Confirmed DEX bridge edge: NativeBridge.setViewModel(long, Object).
     * This is the final native hand-off used by ValdiContext.setViewModel.
     */
    private fun hookNativeBridgeModel(
        framework: XposedInterface,
        bridge: Class<*>,
        events: EventBuffer
    ) {
        runCatching {
            val method = bridge.declaredMethods.firstOrNull {
                it.name == "setViewModel" && it.parameterTypes.contentEquals(
                    arrayOf(Long::class.javaPrimitiveType, Any::class.java)
                )
            } ?: error("NativeBridge.setViewModel(long,Object) not found")
            framework.hook(method).setId("dsh.hook.valdi.native-root-model").intercept { chain ->
                val args = chain.getArgs().toMutableList()
                val model = args.getOrNull(1)
                val contextId = number(args.getOrNull(0))
                val metadata = contextMetadata[contextId] ?: "ctx=" + contextId + ";component=?"
                val source = "NativeBridge.setViewModel;" + metadata + ";site=" + captureCallSite()
                if (model != null && isComposerModel(model, source)) {
                    // Sample the exact object before and after JNI hand-off. This separates
                    // mutations made synchronously by setViewModel from upstream model creation.
                    observeComposerModel(model, source + ";phase=before", events)
                    val result = chain.proceed()
                    observeComposerModel(model, source + ";phase=after", events)
                    result
                } else {
                    chain.proceed()
                }
            }
            ModuleLogger.i("Valdi NativeBridge.setViewModel(long,Object) hook installed")
        }.onFailure {
            ModuleLogger.w("Valdi NativeBridge model hook unavailable: ${it.javaClass.simpleName}")
        }
    }

    private fun isComposerModel(root: Any, source: String): Boolean {
        val composer = readProperty(root, "composer")
        if (composer.found && composer.value != null) return true
        val contextMatches = source.contains("composer", ignoreCase = true) ||
            source.contains("conversation", ignoreCase = true)
        if (!contextMatches) return false
        return readProperty(root, "submitEnabled").found ||
            readProperty(root, "primaryAction").found
    }

    /**
     * Read-only snapshot of the original ChatGPT composer state.
     * Only named Boolean/callback capability fields are inspected; message
     * text, prompt values, attachments and request data are never traversed.
     */
    private fun observeComposerModel(root: Any, source: String, events: EventBuffer) {
        val composerProperty = readProperty(root, "composer")
        val composer = composerProperty.value
        val primaryProperty = readProperty(composer, "primaryAction").takeIf { it.found }
            ?: readProperty(root, "primaryAction")
        val primary = primaryProperty.value
        val submit = readProperty(composer, "submitEnabled").takeIf { it.found }
            ?: readProperty(root, "submitEnabled")
        val loading = readProperty(primary, "loading")
        val touchEnabled = readProperty(primary, "touchEnabled")
        val disabled = readProperty(primary, "disabled")
        val replacement = readProperty(composer, "replacement")
        val onSubmit = readProperty(composer, "onSubmit")
        val onPress = readProperty(primary, "onPress")
        val submitOwner = if (readProperty(composer, "submitEnabled").found) composer else root
        val submitOwnerName = when (submitOwner) {
            is Map<*, *> -> "map"
            null -> "none"
            else -> findField(submitOwner.javaClass, "submitEnabled")?.declaringClass?.name
                ?: submitOwner.javaClass.name
        }

        fun state(value: PropertyValue): String = when {
            !value.found -> "missing"
            value.value == null -> "null"
            value.value is Boolean -> value.value.toString()
            else -> "other:" + value.value.javaClass.simpleName
        }
        fun callback(value: PropertyValue): String = when {
            !value.found -> "missing"
            value.value == null -> "null"
            else -> "present:" + value.value.javaClass.simpleName
        }

        val rootPrimary = readProperty(root, "primaryAction")
        val rootSubmit = readProperty(root, "submitEnabled")

        val signature = "root=" + root.javaClass.name.take(72) +
            ";id=" + System.identityHashCode(root) +
            ";composer=" + composerProperty.found +
            ";composerType=" + (composer?.javaClass?.name?.take(72) ?: "none") +
            ";composerId=" + System.identityHashCode(composer) +
            ";primaryType=" + (primary?.javaClass?.name?.take(72) ?: "none") +
            ";primaryId=" + System.identityHashCode(primary) +
            ";submitOwner=" + submitOwnerName.take(72) +
            ";submit=" + state(submit) +
            ";loading=" + state(loading) +
            ";touch=" + state(touchEnabled) +
            ";disabled=" + state(disabled) +
            ";rootSubmit=" + state(rootSubmit) +
            ";rootAction=" + rootPrimary.found +
            ";replacement=" + state(replacement) +
            ";onSubmit=" + callback(onSubmit) +
            ";onPress=" + callback(onPress)
        // Prefer the stable Valdi component context over root-model identity.
        // The root object is frequently replaced during render; keeping it in the key
        // would lose the before/after relationship needed to locate state producers.
        val fallbackKey = root.javaClass.name + "|" + System.identityHashCode(root) + "|" +
            source.substringBefore(";site=")
        val key = ComposerSnapshotDiff.contextKey(source, fallbackKey)
        val previous = observedModels.put(key, signature)
        if (previous != signature) {
            val delta = ComposerSnapshotDiff.compare(previous, signature)
            val detail = signature +
                ";transition=" + delta.transition +
                ";changedFields=" + delta.changedFields.joinToString(",").take(240) +
                ";rootReplaced=" + delta.rootReplaced +
                ";composerReplaced=" + delta.composerReplaced +
                ";primaryReplaced=" + delta.primaryReplaced
            events.recordSystemEvent(
                "builtin.valdi-composer-model-observed",
                root.javaClass.name,
                source,
                detail
            )
        }
        if (observedModels.size > 512) {
            observedModels.keys.take(128).forEach { observedModels.remove(it) }
        }
    }

    private data class PropertyValue(val found: Boolean, val value: Any?)

    private fun readProperty(receiver: Any?, name: String): PropertyValue {
        if (receiver == null) return PropertyValue(false, null)
        if (receiver is Map<*, *>) {
            return if (receiver.containsKey(name)) PropertyValue(true, receiver[name])
            else PropertyValue(false, null)
        }
        val field = findField(receiver.javaClass, name) ?: return PropertyValue(false, null)
        return runCatching {
            field.isAccessible = true
            PropertyValue(true, field.get(receiver))
        }.getOrElse { PropertyValue(true, null) }
    }





    private fun readNamedField(receiver: Any, name: String): Any? {
        val field = findField(receiver.javaClass, name) ?: return null
        return runCatching {
            field.isAccessible = true
            field.get(receiver)
        }.getOrNull()
    }

    private fun findField(type: Class<*>, name: String): Field? {
        var current: Class<*>? = type
        while (current != null && current != Any::class.java) {
            val field = runCatching { current.getDeclaredField(name) }.getOrNull()
            if (field != null && !Modifier.isStatic(field.modifiers)) return field
            current = current.superclass
        }
        return null
    }

    private fun rewriteValue(
        bridge: Class<*>,
        nodeId: Long,
        name: String,
        args: MutableList<Any?>,
        valueIndex: Int,
        events: EventBuffer
    ): Boolean {
        if (nodeId == 0L || valueIndex !in args.indices) return false
        val attributeKey = name.lowercase()
        if (attributeKey !in interactionAttributes && attributeKey !in quotaTextAttributes) return false
        val identity = resolveViewIdentity(bridge, nodeId)
        if (observeQuotaStatusText(identity, name, args, valueIndex, events, nodeId)) return true

        // Learn only a coarse menu-item category from visible labels. Never retain
        // the original label text; reuse the category for later callback attributes.
        if (attributeKey in quotaTextAttributes) {
            val label = (args[valueIndex] as? CharSequence)?.toString().orEmpty()
            val item = menuActionMarker(identity + "|" + label)
            if (item != "unclassified") {
                nodeMenuItems[nodeId] = identity.hashCode().toString() + "|" + item
                if (nodeMenuItems.size > 1024) {
                    nodeMenuItems.keys.take(256).forEach { nodeMenuItems.remove(it) }
                }
            }
        }
        val cachedItem = nodeMenuItems[nodeId]
            ?.takeIf { it.substringBefore("|") == identity.hashCode().toString() }
        val item = cachedItem?.substringAfter("|")
        val targetIdentity = if (item != null) identity + "|" + item else identity
        val target = if (item != null && classify(identity) == Target.NONE) Target.MENU
            else classify(targetIdentity)
        if (target == Target.NONE) return false
        observeInteractionAttribute(target, targetIdentity, nodeId, name, args[valueIndex], events)
        // Send and attachment controls are observation-only. Their enabled state
        // is produced by ChatGPT's component model, not rewritten by this module.
        return false
    }

    private fun observeInteractionAttribute(
        target: Target,
        identity: String,
        nodeId: Long,
        attribute: String,
        value: Any?,
        events: EventBuffer
    ) {
        val keyName = attribute.lowercase()
        if (keyName !in interactionAttributes) return

        val valueState = when {
            value == null -> if (keyName in dispatchAttributes) "callback=null" else "null"
            keyName in dispatchAttributes -> "callback=present:" + value.javaClass.name.take(72)
            value is Boolean -> value.toString()
            value is Number -> value.toString()
            value is Enum<*> -> "enum:" + value.javaClass.simpleName + ":" + value.name
            value is CharSequence -> "text"
            value is Collection<*> -> "collection:size=" + value.size
            value is Map<*, *> -> "map:size=" + value.size
            value.javaClass.isArray -> "array:size=" + runCatching { java.lang.reflect.Array.getLength(value) }.getOrDefault(-1)
            else -> "object:" + value.javaClass.name.take(72)
        }
        val item = menuActionMarker(identity)
        val callSite = if (keyName in dispatchAttributes) captureCallSite() else ""
        val signature = "target=" + target.name +
            ";item=" + item +
            ";node=" + nodeId +
            ";identity=" + identity.substringBefore('|').take(72) +
            ";value=" + valueState +
            (if (callSite.isNotEmpty()) ";site=" + callSite else "")
        val key = nodeId.toString() + "|" + keyName
        if (observedAttributes.put(key, signature) != signature) {
            events.recordSystemEvent(
                if (target == Target.SEND) "builtin.valdi-send-state-observed" else "builtin.attachment-menu-state-observed",
                "ValdiNode@" + nodeId,
                attribute,
                signature
            )
        }
        if (observedAttributes.size > 1024) {
            observedAttributes.keys.take(256).forEach { observedAttributes.remove(it) }
        }
    }

    private fun menuActionMarker(identity: String): String {
        val value = identity.lowercase()
        return when {
            containsAny(value, "camera", "take photo", "相机", "拍照") -> "camera"
            containsAny(value, "gallery", "photo", "image", "图库", "照片", "图片") -> "photo"
            containsAny(value, "document", "file", "upload", "文件", "文档", "上传") -> "file"
            containsAny(value, "voice", "record", "audio", "语音", "录音", "音频") -> "voice"
            containsAny(value, "location", "位置") -> "location"
            containsAny(value, "library", "资料库", "媒体库") -> "library"
            containsAny(value, "attachment", "附件") -> "attachment"
            else -> "unclassified"
        }
    }

    private fun resolveViewIdentity(bridge: Class<*>, nodeId: Long): String {
        val identity = StringBuilder(128)
        val view = invokeStatic(bridge, "getViewNodeBackingView", nodeId)
        if (view != null) {
            (view as? View)?.let { backingView ->
                synchronized(viewsByNode) {
                    viewsByNode[backingView] = nodeId
                }
            }
            append(identity, view.javaClass.name)
            append(identity, invokeNoArg(view, "getContentDescription"))
            val tag = invokeNoArg(view, "getTag")
            if (tag is String) append(identity, tag)
            val id = invokeNoArg(view, "getId")
            val resources = invokeNoArg(view, "getResources")
            if (id is Number && resources != null) {
                val entry = runCatching {
                    resources.javaClass.getMethod("getResourceEntryName", Int::class.javaPrimitiveType)
                        .invoke(resources, id.toInt())
                }.getOrNull()
                append(identity, entry)
            }
        }
        append(identity, invokeStatic(bridge, "getViewClassName", nodeId))
        val resolved = identity.toString()
        if (resolved.isNotBlank()) {
            nodeIdentities[nodeId] = resolved
            if (nodeIdentities.size > 1024) nodeIdentities.keys.take(256).forEach { nodeIdentities.remove(it) }
        }
        return resolved
    }

    /**
     * Normalize quota-status copy in the local Plus/menu UI. Only text-like
     * attributes with explicit quota/limit wording are changed; request
     * responses and account quota state are never modified.
     */
    /** Observe quota-related copy without changing the displayed text. */
    private fun observeQuotaStatusText(
        identity: String,
        attribute: String,
        args: MutableList<Any?>,
        valueIndex: Int,
        events: EventBuffer,
        nodeId: Long
    ): Boolean {
        if (attribute.lowercase() !in quotaTextAttributes) return false
        val current = args.getOrNull(valueIndex) as? String ?: return false
        val targetNode = containsAny(
            identity.lowercase(),
            "usage", "quota", "ratelimit", "rate_limit", "messagelimit",
            "message_limit", "conversationlimit", "conversation_limit",
            "planlimit", "plan_limit", "remainingmessages"
        )
        val value = current.lowercase()
        val quotaCopy = containsAny(
            value,
            "usage limit", "message limit", "rate limit", "messages remaining",
            "resets in", "reset at", "limit reached", "usage remaining",
            "使用限制", "用量限制", "额度不足", "达到上限", "剩余消息", "重置时间"
        )
        if (!targetNode && !quotaCopy) return false
        val category = when {
            containsAny(value, "message limit", "messages remaining", "剩余消息") -> "message_limit"
            containsAny(value, "rate limit", "rate_limit", "重置时间", "resets in", "reset at") -> "rate_limit_or_reset"
            containsAny(value, "usage", "用量", "额度") -> "usage_limit"
            else -> "quota_component"
        }
        val key = "quota-text|$nodeId|$attribute|$category"
        if (reported.add(key)) {
            events.recordSystemEvent(
                "builtin.valdi-quota-status-text-observed",
                "com.snapchat.client.valdi.NativeBridge",
                attribute,
                "node=$nodeId;category=$category;display=original"
            )
        }
        return false
    }

    private fun activeClickContext(): String {
        val origin = activeClick.get() ?: return "origin=none"
        return "origin=node:${origin.nodeId};originTarget=${origin.target.name.lowercase()};" +
            "originItem=${origin.item};originVia=${origin.method};originCorrelation=same_thread_click_scope"
    }

    /**
     * NativeBridge.callJSFunction is the Java/JNI entry that invokes a named
     * component function inside a Valdi context. Observe only menu/composer-like
     * function names; never inspect or retain its Object[] arguments.
     */
    private fun hookNativeBridgeComponentFunction(
        framework: XposedInterface,
        bridge: Class<*>,
        events: EventBuffer
    ) {
        runCatching {
            val method = bridge.declaredMethods.firstOrNull {
                it.name == "callJSFunction" && it.parameterTypes.contentEquals(
                    arrayOf(
                        Long::class.javaPrimitiveType,
                        Long::class.javaPrimitiveType,
                        String::class.java,
                        Array<Any>::class.java
                    )
                )
            } ?: error("NativeBridge.callJSFunction(long,long,String,Object[]) not found")
            framework.hook(method).setId("dsh.hook.valdi.component-function-dispatch").intercept { chain ->
                val args = chain.getArgs()
                val functionName = args.getOrNull(2) as? String
                if (!functionName.isNullOrBlank() &&
                    containsAny(functionName.lowercase(), "select", "attachment", "composer", "submit", "press", "menu", "tap", "hold", "pick", "camera", "photo", "file", "capture", "paste", "dismiss", "return", "complete", "back", "resolve", "dispatch", "cancel", "begin", "consume", "adopt", "accept", "remove", "acquisition", "open", "close")) {
                    events.recordSystemEvent(
                        "builtin.valdi-component-function-dispatch",
                        bridge.name,
                        functionName.take(96),
                        "runtime=present;context=present;parameterCount=" +
                            ((args.getOrNull(3) as? Array<*>)?.size ?: 0) + ";" + activeClickContext()
                    )
                }
                chain.proceed()
            }
            ModuleLogger.i("Valdi named component-function dispatch observer installed")
        }.onFailure {
            ModuleLogger.w("Valdi component-function observer unavailable: ${it.javaClass.simpleName}")
        }
    }

    /**
     * NativeBridge.performCallback(long) executes a generic Valdi DispatchFunction
     * handle. Observe invocation/completion without exposing the opaque handle.
     * This is a distinct boundary from named callJSFunction dispatch.
     */
    private fun hookNativeBridgeCallbackDispatch(
        framework: XposedInterface,
        bridge: Class<*>,
        events: EventBuffer
    ) {
        runCatching {
            val method = bridge.declaredMethods.firstOrNull {
                it.name == "performCallback" &&
                    it.parameterTypes.contentEquals(arrayOf(Long::class.javaPrimitiveType))
            } ?: error("NativeBridge.performCallback(long) not found")
            framework.hook(method).setId("dsh.hook.valdi.generic-callback-dispatch").intercept { chain ->
                val caller = captureCallSite()
                val clickContext = activeClickContext()
                try {
                    val result = chain.proceed()
                    events.recordSystemEvent(
                        "builtin.valdi-native-callback-dispatch",
                        bridge.name,
                        "performCallback",
                        "handle=present;completed=true;caller=" + caller + ";" + clickContext
                    )
                    result
                } catch (failure: Throwable) {
                    events.recordSystemEvent(
                        "builtin.valdi-native-callback-dispatch",
                        bridge.name,
                        "performCallback",
                        "handle=present;completed=false;error=" +
                            failure.javaClass.simpleName.take(72) + ";caller=" + caller + ";" + clickContext
                    )
                    throw failure
                }
            }
            ModuleLogger.i("Valdi generic callback dispatch observer installed")
        }.onFailure {
            ModuleLogger.w("Valdi generic callback observer unavailable: " + it.javaClass.simpleName)
        }
    }

    /**
     * Observe the Android view click boundary for identified Valdi nodes.
     * A successful performClick/callOnClick result proves that Android accepted
     * the click path; it does not by itself prove that the JS business callback
     * completed. Link it to previously observed callback bindings by node ID.
     */
    private fun hookValdiViewClick(framework: XposedInterface, events: EventBuffer) {
        listOf("performClick", "callOnClick").forEach { methodName ->
            runCatching {
                val method = View::class.java.getDeclaredMethod(methodName)
                framework.hook(method).setId("dsh.hook.valdi.view-$methodName").intercept { chain ->
                    val view = chain.getThisObject() as? View
                    val nodeId = view?.let { candidate ->
                        synchronized(viewsByNode) { viewsByNode[candidate] }
                    } ?: 0L
                    val identity = if (nodeId != 0L) nodeIdentities[nodeId].orEmpty()
                        else view?.let(::describeView).orEmpty()
                    // Reattach the category learned from this node's visible label.
                    // The identity hash prevents a recycled node ID from inheriting
                    // a previous menu item's category.
                    val cachedMenuItem = if (nodeId != 0L) {
                        nodeMenuItems[nodeId]
                            ?.takeIf { it.substringBefore("|") == identity.hashCode().toString() }
                            ?.substringAfter("|")
                    } else null
                    val correlatedIdentity = if (cachedMenuItem != null) {
                        identity + "|" + cachedMenuItem
                    } else identity
                    val target = classify(correlatedIdentity)
                    val item = cachedMenuItem ?: menuActionMarker(correlatedIdentity)
                    val previousClick = activeClick.get()
                    if (view != null && target != Target.NONE) {
                        activeClick.set(ActiveClick(nodeId, target, item, methodName))
                    }
                    val result = try {
                        chain.proceed() as? Boolean ?: false
                    } finally {
                        if (previousClick == null) activeClick.remove() else activeClick.set(previousClick)
                    }
                    if (view != null && target != Target.NONE) {
                        val callbacks = listOf("onselect", "onhold", "onlongpress", "onpress", "ontap")
                            .mapNotNull { key ->
                                observedAttributes["$nodeId|$key"]?.let { observed ->
                                    key + "=" + observed.substringAfter(";value=", "observed")
                                        .substringBefore(';').take(96)
                                }
                            }.joinToString(",")
                        events.recordSystemEvent(
                            if (target == Target.MENU) "builtin.valdi-menu-view-click" else "builtin.valdi-send-view-click",
                            if (nodeId != 0L) "ValdiViewNode" else view.javaClass.name,
                            methodName,
                            "node=$nodeId;item=$item;handled=$result;callbacks=$callbacks"
                        )
                    }
                    result
                }
            }.onFailure {
                ModuleLogger.w("Valdi View.$methodName click observer unavailable: ${it.javaClass.simpleName}")
            }
        }
    }

    private fun describeView(view: View): String {
        val identity = StringBuilder(96)
        append(identity, view.javaClass.name)
        append(identity, runCatching { view.contentDescription }.getOrNull())
        append(identity, runCatching { view.tag as? String }.getOrNull())
        append(identity, runCatching {
            if (view.id == View.NO_ID) null else view.resources.getResourceEntryName(view.id)
        }.getOrNull())
        return identity.toString()
    }

    private fun classify(raw: String): Target {
        val value = raw.lowercase()
        if (containsAny(value,
                "attachmentmenu", "composermenu", "attachmentitem", "menuitem",
                "attachment", "camera", "gallery", "photo", "imagepicker",
                "documentpicker", "filepicker", "voiceinput", "recordaudio",
                "locationpicker", "librarypicker",
                "附件", "相机", "拍照", "图库", "照片", "文件", "语音", "位置", "资料库"
            )) return Target.MENU
        if (containsAny(value,
                "messagecomposer", "composerbutton", "sendbutton", "submitbutton",
                "sendmessage", "send_message", "paperplane", "composer_send",
                "发送", "发送消息"
            ) || hasDelimitedToken(value, "send")) return Target.SEND
        return Target.NONE
    }

    private fun hasDelimitedToken(value: String, token: String): Boolean =
        value.split(Regex("[^a-z0-9]+")).any { it == token }

    private fun containsAny(value: String, vararg terms: String): Boolean =
        terms.any(value::contains)

    private fun append(target: StringBuilder, value: Any?) {
        val text = value?.toString()?.takeIf { it.isNotBlank() && it.length <= 256 } ?: return
        if (target.isNotEmpty()) target.append('|')
        target.append(text)
    }

    private fun invokeStatic(owner: Class<*>, name: String, nodeId: Long): Any? =
        runCatching {
            val method = owner.declaredMethods.firstOrNull {
                it.name == name && it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == Long::class.javaPrimitiveType
            } ?: return@runCatching null
            method.isAccessible = true
            method.invoke(null, nodeId)
        }.getOrNull()

    private fun invokeNoArg(receiver: Any?, name: String): Any? =
        runCatching {
            if (receiver == null) return@runCatching null
            val method = receiver.javaClass.methods.firstOrNull { it.name == name && it.parameterTypes.isEmpty() }
                ?: receiver.javaClass.declaredMethods.firstOrNull { it.name == name && it.parameterTypes.isEmpty() }
                ?: return@runCatching null
            method.isAccessible = true
            method.invoke(receiver)
        }.getOrNull()

    private fun number(value: Any?): Long = (value as? Number)?.toLong() ?: 0L

    /**
     * Keep obfuscated/default-package DEX frames: many ChatGPT call sites are
     * short R8 class names rather than com.openai.*. Exclude framework, Valdi,
     * and this module so the event points at the app-side producer/dispatcher.
     */
    private fun captureCallSite(): String = Thread.currentThread().stackTrace
        .asSequence()
        .filterNot { frame ->
            val name = frame.className
            name.startsWith("java.") || name.startsWith("javax.") ||
                name.startsWith("android.") || name.startsWith("androidx.") ||
                name.startsWith("dalvik.") || name.startsWith("libcore.") ||
                name.startsWith("kotlin.") || name.startsWith("kotlinx.") ||
                name.startsWith("org.jetbrains.") ||
                name.startsWith("com.gpt.hook.") ||
                name.startsWith("io.github.libxposed.") ||
                name.startsWith("com.snap.valdi.") ||
                name.startsWith("com.snapchat.client.valdi.")
        }
        .take(5)
        .joinToString(">") { it.className + "." + it.methodName }
        .take(180)

    private enum class Target { NONE, SEND, MENU }
    private data class ActiveClick(
        val nodeId: Long,
        val target: Target,
        val item: String,
        val method: String
    )
}
