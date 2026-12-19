package com.gpt.hook

import android.view.View
import android.widget.TextView
import io.github.libxposed.api.XposedInterface
import java.util.Locale
import java.util.Collections
import java.util.WeakHashMap
import com.gpt.hook.diagnostics.EventBuffer
import com.gpt.hook.diagnostics.ModuleLogger
import kotlin.jvm.functions.Function0

/** Read-only probes for ChatGPT's send control; business state is never overridden. */
object SendControlOverride {
    private const val TARGET_PACKAGE = "com.openai.chatgpt"
    private val reportedViews = Collections.synchronizedMap(WeakHashMap<View, String>())
    private val reportedComposeStates = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val reportedConversationStates = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val sendMarkers = listOf("send_button", "composer_send", "sendbutton", "send_message", "发送", "发送消息")

    fun install(framework: XposedInterface, classLoader: ClassLoader, events: EventBuffer) {
        hookBooleanSetter(framework, events, "setEnabled")
        hookBooleanSetter(framework, events, "setClickable")
        hookComposeSendButton(framework, classLoader, events)
        hookComposeSendClickable(framework, classLoader, events)
        hookConversationComposerLayout(framework, classLoader, events)
        hookConversationComposerGuard(framework, classLoader, events)
        hookConversationComposerModelPredicate(framework, classLoader, events)
        hookConversationComposerFunctionGate(framework, classLoader, events)
        hookConversationComposerValidationGate(framework, classLoader, events)
        hookConversationComposerStateCopy(framework, classLoader, events)
        hookConversationAttachmentLimits(framework, classLoader, events)
    }

    private fun hookComposeSendButton(framework: XposedInterface, classLoader: ClassLoader, events: EventBuffer) {
        runCatching {
            val target = classLoader.loadClass("lk51")
            val constructor = target.declaredConstructors.firstOrNull { candidate ->
                val types = candidate.parameterTypes
                types.size == 16 && types[0].name == "ra0" &&
                    types[1] == Boolean::class.javaPrimitiveType && types[2].name == "tep0" &&
                    types[5].name == "wtp0" && types[6] == String::class.java &&
                    types[9] == Boolean::class.javaPrimitiveType
            } ?: error("ChatGPT send lambda constructor signature not found")
            val parameterTypes = constructor.parameterTypes
            framework.hook(constructor).setId("dsh.hook.compose-send-button.observe").intercept { chain ->
                val args = chain.getArgs()
                val booleanArgs = booleanArgumentSignature(parameterTypes, args.toTypedArray())
                recordCompose(
                    events,
                    target.name,
                    "constructor.boolean-args",
                    null,
                    "booleanArgs=$booleanArgs;semantic=unverified;parameterCount=${parameterTypes.size}"
                )
                chain.proceed()
            }
        }.onFailure { ModuleLogger.w("Compose send-button observer unavailable: ${it.javaClass.simpleName}") }
    }

    /** Records every primitive-boolean constructor argument without assigning semantics. */
    internal fun booleanArgumentSignature(
        parameterTypes: Array<Class<*>>,
        arguments: Array<out Any?>
    ): String = parameterTypes.indices
        .filter { parameterTypes[it] == Boolean::class.javaPrimitiveType }
        .joinToString(",") { index ->
            val value = arguments.getOrNull(index) as? Boolean
            "$index=${value?.toString() ?: "unknown"}"
        }

    private fun hookComposeSendClickable(framework: XposedInterface, classLoader: ClassLoader, events: EventBuffer) {
        runCatching {
            val type = classLoader.loadClass("androidx.compose.foundation.ClickableKt")
            val methods = type.declaredMethods.filter { method ->
                method.name == "clickable" &&
                    method.parameterTypes.any { it == Boolean::class.javaPrimitiveType } &&
                    method.parameterTypes.any { Function0::class.java.isAssignableFrom(it) }
            }
            check(methods.isNotEmpty()) { "Compose clickable overloads not found" }
            methods.forEachIndexed { index, method ->
                framework.hook(method).setId("dsh.hook.compose-send-clickable-observe.$index").intercept { chain ->
                    val args = chain.getArgs()
                    val callbackIndex = method.parameterTypes.indices.firstOrNull {
                        Function0::class.java.isAssignableFrom(method.parameterTypes[it])
                    }
                    val enabledIndex = method.parameterTypes.indices.firstOrNull {
                        method.parameterTypes[it] == Boolean::class.javaPrimitiveType
                    }
                    val callback = callbackIndex?.let { args.getOrNull(it) }
                    val callbackName = callback?.javaClass?.name.orEmpty()
                    val hasSendCallsite = Thread.currentThread().stackTrace.any {
                        it.className == "lk51" || it.className.endsWith(".lk51")
                    }
                    if (callbackName == "lk51" || callbackName.endsWith(".lk51") || hasSendCallsite) {
                        recordCompose(events, type.name, method.name,
                            enabledIndex?.let { args.getOrNull(it) as? Boolean },
                            "callback=${callback != null};class=${callbackName.take(72)}")
                    }
                    chain.proceed()
                }
            }
        }.onFailure { ModuleLogger.w("Compose send clickable observer unavailable: ${it.javaClass.simpleName}") }
    }


    /**
     * ChatGPT 1.2026.335 DEX: Lcjh0.f is the ComposerLayout renderer.
     * It receives the conversation Composer model (Lnws) and input state
     * (Lsq3). Record primitive Boolean positions and object identities only;
     * the Boolean meanings are intentionally left unmapped.
     */
    private fun hookConversationComposerLayout(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        runCatching {
            val target = classLoader.loadClass("Lcjh0")
            val method = target.declaredMethods.firstOrNull { candidate ->
                val types = candidate.parameterTypes
                candidate.name == "f" && candidate.returnType == Void.TYPE &&
                    types.size == 37 && types[0] == Boolean::class.javaPrimitiveType &&
                    types[1].name == "Lnws" && types[2] == String::class.java &&
                    types[3].name == "Lsq3"
            } ?: error("Conversation ComposerLayout signature not found")
            val types = method.parameterTypes
            framework.hook(method)
                .setId("dsh.hook.conversation-composer-layout-observe")
                .intercept { chain ->
                    val args = chain.getArgs()
                    val model = args.getOrNull(1)
                    val inputState = args.getOrNull(3)
                    val detail = "booleanArgs=" + booleanArgumentSignature(types, args.toTypedArray()) +
                        ";modelType=" + (model?.javaClass?.name ?: "none") +
                        ";modelId=" + (model?.let { System.identityHashCode(it) } ?: 0) +
                        ";inputStateType=" + (inputState?.javaClass?.name ?: "none") +
                        ";inputStateId=" + (inputState?.let { System.identityHashCode(it) } ?: 0) +
                        ";semantic=unmapped"
                    recordConversationState(events, target.name, "ComposerLayout.boolean-args", detail)
                    chain.proceed()
                }
            ModuleLogger.i("Conversation ComposerLayout observer installed")
        }.onFailure {
            ModuleLogger.w("Conversation ComposerLayout observer unavailable: ${it.javaClass.simpleName}")
        }
    }

    /**
     * DEX cross-reference: Lxps.invoke branches on Lcrs.w(Ljvp0,Ljvp0).
     * False selects the Lcrs.x/direct_send callback route; true selects the
     * Ld4f/Lvzn0.b route. Observe the branch selector, not button enabled state.
     */
    private fun hookConversationComposerGuard(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        runCatching {
            val target = classLoader.loadClass("Lcrs")
            val method = target.declaredMethods.firstOrNull { candidate ->
                candidate.name == "w" &&
                    candidate.parameterTypes.size == 2 &&
                    candidate.parameterTypes.all { it.name == "Ljvp0" } &&
                    candidate.returnType == Boolean::class.javaPrimitiveType
            } ?: error("Conversation Composer guard signature not found")
            framework.hook(method)
                .setId("dsh.hook.conversation-composer-guard-observe")
                .intercept { chain ->
                    val original = chain.proceed()
                    val result = original as? Boolean
                    val detail = "result=${result ?: "unknown"};parameterTypes=Ljvp0,Ljvp0" +
                        ";caller=" + appCallSite() +
                        ";semantic=composer_dispatch_branch_selector"
                    recordConversationState(events, target.name, "w.guard-result", detail)
                    original
                }
            ModuleLogger.i("Conversation Composer candidate guard observer installed")
        }.onFailure {
            ModuleLogger.w("Conversation Composer guard observer unavailable: ${it.javaClass.simpleName}")
        }
    }

    /** Separates the Lnws model-side predicate from the combined guard above. */
    private fun hookConversationComposerModelPredicate(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        runCatching {
            val target = classLoader.loadClass("Lcrs")
            val method = target.declaredMethods.firstOrNull { candidate ->
                candidate.name == "s" &&
                    candidate.parameterTypes.size == 1 &&
                    candidate.parameterTypes[0].name == "Lnws" &&
                    candidate.returnType == Boolean::class.javaPrimitiveType
            } ?: error("Conversation Composer model predicate signature not found")
            framework.hook(method)
                .setId("dsh.hook.conversation-composer-model-predicate-observe")
                .intercept { chain ->
                    val model = chain.getArg(0)
                    val original = chain.proceed()
                    val result = original as? Boolean
                    val detail = "result=${result ?: "unknown"};modelType=${model?.javaClass?.name ?: "none"}" +
                        ";modelId=${model?.let { System.identityHashCode(it) } ?: 0}" +
                        ";caller=" + appCallSite() +
                        ";semantic=attachment_composition_branch_condition"
                    recordConversationState(events, target.name, "s.model-predicate", detail)
                    original
                }
            ModuleLogger.i("Conversation Composer model-predicate observer installed")
        }.onFailure {
            ModuleLogger.w("Conversation Composer model-predicate observer unavailable: ${it.javaClass.simpleName}")
        }
    }


    /**
     * DEX-confirmed first half of Lcrs.w: the Function0<Boolean> gate calls
     * Lljy.B(Lz0x). Record its result and the exact scalar/shape predicates
     * read by that method; never retain the validation string or model content.
     */
    private fun hookConversationComposerFunctionGate(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        runCatching {
            val owner = classLoader.loadClass("Lljy")
            val modelClass = classLoader.loadClass("Lz0x")
            val specialModeClass = classLoader.loadClass("Lznw")
            val stateClass = classLoader.loadClass("Lps7")
            val defaultState = stateClass.getDeclaredField("e").apply { isAccessible = true }.get(null)
            val method = owner.declaredMethods.firstOrNull { candidate ->
                candidate.name == "B" &&
                    java.lang.reflect.Modifier.isStatic(candidate.modifiers) &&
                    candidate.parameterTypes.contentEquals(arrayOf(modelClass)) &&
                    candidate.returnType == Boolean::class.javaPrimitiveType
            } ?: error("Conversation Function0 gate Lljy.B(Lz0x) not found")

            framework.hook(method)
                .setId("dsh.hook.conversation-composer-function-gate-observe")
                .intercept { chain ->
                    val model = chain.getArg(0)
                    val original = chain.proceed()
                    val result = original as? Boolean
                    val composer = readFieldValue(model, "t")
                    val metadata = readFieldValue(composer, "Y")
                    val metadataValue = readFieldValue(metadata, "v")
                    val mode = readFieldValue(model, "Z")
                    val state = readFieldValue(model, "e0")
                    val detail = "result=${result ?: "unknown"}" +
                        ";modelId=${model?.let { System.identityHashCode(it) } ?: 0}" +
                        ";composerId=${composer?.let { System.identityHashCode(it) } ?: 0}" +
                        ";n0=${readFieldValue(model, "n0") ?: "unknown"}" +
                        ";metadataType=${metadata?.javaClass?.name ?: "none"}" +
                        ";metadataValuePresent=${metadataValue != null}" +
                        ";composerK0=${readFieldValue(composer, "k0") ?: "unknown"}" +
                        ";modeType=${mode?.javaClass?.name ?: "none"}" +
                        ";modeIsLznw=${mode != null && specialModeClass.isInstance(mode)}" +
                        ";stateType=${state?.javaClass?.name ?: "none"}" +
                        ";stateMatchesLps7e=${state != null && state === defaultState}" +
                        ";caller=" + appCallSite() +
                        ";semantic=first_function0_gate"
                    recordConversationState(events, owner.name, "B.function-gate-result", detail)
                    original
                }
            ModuleLogger.i("Conversation Composer Function0 gate observer installed")
        }.onFailure {
            ModuleLogger.w("Conversation Composer Function0 gate observer unavailable: ${it.javaClass.simpleName}")
        }
    }

    /**
     * Lz0x.I0() delegates to La9t.G(Lh2v), whose DEX checks list entries for
     * the misalignment_policy_violation marker. Record only list size and the
     * Boolean result, not item strings or payloads.
     */
    private fun hookConversationComposerValidationGate(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        runCatching {
            val owner = classLoader.loadClass("Lz0x")
            val method = owner.declaredMethods.firstOrNull {
                it.name == "I0" && it.parameterTypes.isEmpty() &&
                    it.returnType == Boolean::class.javaPrimitiveType
            } ?: error("Conversation validation gate Lz0x.I0() not found")
            framework.hook(method)
                .setId("dsh.hook.conversation-composer-validation-gate-observe")
                .intercept { chain ->
                    val model = chain.getThisObject()
                    val original = chain.proceed()
                    val result = original as? Boolean
                    val composer = readFieldValue(model, "t")
                    val validation = readFieldValue(composer, "l")
                    val items = readFieldValue(validation, "c")
                    val itemCount = when (items) {
                        is Collection<*> -> items.size
                        else -> -1
                    }
                    val detail = "result=${result ?: "unknown"}" +
                        ";modelId=${System.identityHashCode(model)}" +
                        ";composerId=${composer?.let { System.identityHashCode(it) } ?: 0}" +
                        ";validationType=${validation?.javaClass?.name ?: "none"}" +
                        ";validationItems=$itemCount" +
                        ";caller=" + appCallSite() +
                        ";semantic=misalignment_policy_validation_candidate"
                    recordConversationState(events, owner.name, "I0.validation-result", detail)
                    original
                }
            ModuleLogger.i("Conversation Composer validation gate observer installed")
        }.onFailure {
            ModuleLogger.w("Conversation Composer validation gate observer unavailable: ${it.javaClass.simpleName}")
        }
    }


    /**
     * DEX-confirmed upstream Conversation state reducer:
     * Lgjv.c(Lgjv,Lnws,Lykh1,Ldb10,Lw7z0,Lgb7,Lqtw,Lzob,int):Lgjv.
     * Track the previous/current Lnws identities across immutable state copies.
     * This lets runtime events correlate Lljy.B(Lz0x).t with the upstream
     * conversation state producer without reading message or attachment data.
     */
    private fun hookConversationComposerStateCopy(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        runCatching {
            val owner = classLoader.loadClass("Lgjv")
            val expectedTypes = arrayOf<Class<*>>(
                owner,
                classLoader.loadClass("Lnws"),
                classLoader.loadClass("Lykh1"),
                classLoader.loadClass("Ldb10"),
                classLoader.loadClass("Lw7z0"),
                classLoader.loadClass("Lgb7"),
                classLoader.loadClass("Lqtw"),
                classLoader.loadClass("Lzob"),
                Int::class.javaPrimitiveType!!
            )
            val method = owner.declaredMethods.firstOrNull { candidate ->
                candidate.name == "c" &&
                    java.lang.reflect.Modifier.isStatic(candidate.modifiers) &&
                    candidate.returnType == owner &&
                    candidate.parameterTypes.contentEquals(expectedTypes)
            } ?: error("Conversation state copy Lgjv.c exact descriptor not found")

            framework.hook(method)
                .setId("dsh.hook.conversation-composer-state-copy-observe")
                .intercept { chain ->
                    val args = chain.getArgs()
                    val previousState = args.getOrNull(0)
                    val incomingComposer = args.getOrNull(1)
                    val mask = args.getOrNull(8) as? Number
                    val original = chain.proceed()
                    val previousComposer = readFieldValue(previousState, "i")
                    val resultingComposer = readFieldValue(original, "i")
                    val detail = "previousStateId=${previousState?.let { System.identityHashCode(it) } ?: 0}" +
                        ";previousComposerId=${previousComposer?.let { System.identityHashCode(it) } ?: 0}" +
                        ";incomingComposerId=${incomingComposer?.let { System.identityHashCode(it) } ?: 0}" +
                        ";resultStateId=${original?.let { System.identityHashCode(it) } ?: 0}" +
                        ";resultComposerId=${resultingComposer?.let { System.identityHashCode(it) } ?: 0}" +
                        ";mask=${mask?.toInt() ?: -1}" +
                        ";caller=" + appCallSite() +
                        ";semantic=immutable_conversation_state_copy"
                    recordConversationState(events, owner.name, "c.composer-state-update", detail)
                    original
                }
            ModuleLogger.i("Conversation Composer state-copy observer installed")
        }.onFailure {
            ModuleLogger.w("Conversation Composer state-copy observer unavailable: ${it.javaClass.simpleName}")
        }
    }

    /**
     * DEX-confirmed Lnws attachment capacity/count probes.
     * Q() evaluates attachment collection constraints; D() returns an
     * attachment-derived count. Preserve both original return values.
     */
    private fun hookConversationAttachmentLimits(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        runCatching {
            val owner = classLoader.loadClass("Lnws")
            val capacity = owner.declaredMethods.firstOrNull { candidate ->
                candidate.name == "Q" && candidate.parameterTypes.isEmpty() &&
                    candidate.returnType == Boolean::class.javaPrimitiveType &&
                    !java.lang.reflect.Modifier.isStatic(candidate.modifiers)
            } ?: error("Lnws.Q()Z not found")
            val count = owner.declaredMethods.firstOrNull { candidate ->
                candidate.name == "D" && candidate.parameterTypes.isEmpty() &&
                    candidate.returnType == Int::class.javaPrimitiveType &&
                    !java.lang.reflect.Modifier.isStatic(candidate.modifiers)
            } ?: error("Lnws.D()I not found")

            framework.hook(capacity)
                .setId("dsh.hook.conversation-attachment-capacity-observe")
                .intercept { chain ->
                    val model = chain.getThisObject()
                    val original = chain.proceed()
                    val store = readFieldValue(model, "k")
                    val attachments = readFieldValue(store, "g") as? Map<*, *>
                    val detail = "result=${original as? Boolean ?: "unknown"}" +
                        ";modelId=${model?.let { System.identityHashCode(it) } ?: 0}" +
                        ";attachmentCount=${attachments?.size ?: -1}" +
                        ";w=${readFieldValue(model, "w") ?: "unknown"}" +
                        ";F=${readFieldValue(model, "F") ?: "unknown"}" +
                        ";G=${readFieldValue(model, "G") ?: "unknown"}" +
                        ";caller=" + appCallSite() +
                        ";semantic=attachment_capacity_predicate"
                    recordConversationState(events, owner.name, "Q.attachment-capacity", detail)
                    original
                }

            framework.hook(count)
                .setId("dsh.hook.conversation-attachment-count-observe")
                .intercept { chain ->
                    val model = chain.getThisObject()
                    val original = chain.proceed()
                    val store = readFieldValue(model, "k")
                    val attachments = readFieldValue(store, "g") as? Map<*, *>
                    val detail = "result=${original as? Number ?: "unknown"}" +
                        ";modelId=${model?.let { System.identityHashCode(it) } ?: 0}" +
                        ";attachmentMapSize=${attachments?.size ?: -1}" +
                        ";caller=" + appCallSite() +
                        ";semantic=attachment_derived_count"
                    recordConversationState(events, owner.name, "D.attachment-count", detail)
                    original
                }
            ModuleLogger.i("Conversation attachment capacity/count observers installed")
        }.onFailure {
            ModuleLogger.w("Conversation attachment limit observers unavailable: ${it.javaClass.simpleName}")
        }
    }
    private fun readFieldValue(receiver: Any?, fieldName: String): Any? {
        var current = receiver?.javaClass
        while (current != null && current != Any::class.java) {
            val owner = current
            val field = runCatching { owner.getDeclaredField(fieldName) }.getOrNull()
            if (field != null) {
                return runCatching {
                    field.isAccessible = true
                    field.get(receiver)
                }.getOrNull()
            }
            current = owner.superclass
        }
        return null
    }

    private fun recordConversationState(
        events: EventBuffer,
        className: String,
        method: String,
        detail: String
    ) {
        val key = "$className|$method|$detail"
        if (reportedConversationStates.add(key)) {
            if (reportedConversationStates.size > 512) {
                reportedConversationStates.iterator().asSequence().take(64)
                    .forEach { reportedConversationStates.remove(it) }
            }
            events.recordSystemEvent(
                "builtin.conversation-composer-native-state-observed",
                className,
                method,
                detail
            )
        }
    }

    private fun appCallSite(): String = Thread.currentThread().stackTrace
        .asSequence()
        .filterNot { frame ->
            val name = frame.className
            name.startsWith("java.") || name.startsWith("javax.") ||
                name.startsWith("android.") || name.startsWith("androidx.") ||
                name.startsWith("dalvik.") || name.startsWith("kotlin.") ||
                name.startsWith("kotlinx.") || name.startsWith("com.gpt.hook.") ||
                name.startsWith("io.github.libxposed.")
        }
        .take(5)
        .joinToString(">") { it.className + "." + it.methodName }
        .take(180)

    private fun hookBooleanSetter(framework: XposedInterface, events: EventBuffer, methodName: String) {
        runCatching {
            val method = View::class.java.getDeclaredMethod(methodName, Boolean::class.javaPrimitiveType)
            framework.hook(method).setId("dsh.hook.send-control.observe.$methodName").intercept { chain ->
                val view = chain.getThisObject() as? View
                val requested = chain.getArg(0) as? Boolean
                val result = chain.proceed()
                if (view != null && isSendControl(view)) {
                    recordView(view, events, methodName, requested)
                }
                result
            }
        }.onFailure { ModuleLogger.w("Send View.$methodName observer unavailable") }
    }

    fun scanAndObserve(root: View, events: EventBuffer) {
        if (isSendControl(root)) recordView(root, events, "hierarchy_scan", null)
        if (root is android.view.ViewGroup) {
            for (index in 0 until root.childCount) scanAndObserve(root.getChildAt(index), events)
        }
    }

    private fun recordView(view: View, events: EventBuffer, method: String, requested: Boolean?) {
        val signature = "enabled=${view.isEnabled};clickable=${view.isClickable};requested=${requested ?: "scan"}"
        if (reportedViews.put(view, signature) != signature) {
            events.recordSystemEvent("builtin.send-control-state-observed", view.javaClass.name, method, signature)
        }
    }

    private fun recordCompose(events: EventBuffer, className: String, method: String, enabled: Boolean?, extra: String) {
        val signature = "enabled=${enabled ?: "unknown"};$extra"
        val key = "$className|$method|$signature"
        if (reportedComposeStates.add(key)) {
            events.recordSystemEvent("builtin.send-control-compose-state-observed", className, method, signature)
        }
    }

    private fun isSendControl(view: View): Boolean {
        if (runCatching { view.context.packageName }.getOrNull() != TARGET_PACKAGE) return false
        val candidates = ArrayList<String>(5)
        runCatching { if (view.id != View.NO_ID) candidates += view.resources.getResourceEntryName(view.id) }
        runCatching { view.contentDescription?.toString()?.let(candidates::add) }
        runCatching { view.tooltipText?.toString()?.let(candidates::add) }
        runCatching { view.tag?.toString()?.let(candidates::add) }
        if (view is TextView) runCatching { view.text?.toString()?.let(candidates::add) }
        return candidates.any { raw ->
            val value = raw.trim().lowercase(Locale.ROOT)
            value == "send" || sendMarkers.any(value::contains)
        }
    }
}
