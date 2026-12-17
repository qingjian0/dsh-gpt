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
    private val sendMarkers = listOf("send_button", "composer_send", "sendbutton", "send_message", "发送", "发送消息")

    fun install(framework: XposedInterface, classLoader: ClassLoader, events: EventBuffer) {
        hookBooleanSetter(framework, events, "setEnabled")
        hookBooleanSetter(framework, events, "setClickable")
        hookComposeSendButton(framework, classLoader, events)
        hookComposeSendClickable(framework, classLoader, events)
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
