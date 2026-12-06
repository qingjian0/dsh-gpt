package com.gpt.hook

import android.view.View
import android.widget.TextView
import io.github.libxposed.api.XposedInterface
import java.util.Locale
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import com.gpt.hook.diagnostics.EventBuffer
import com.gpt.hook.diagnostics.ModuleLogger

/**
 * Restores interaction on ChatGPT's identifiable send control when the client
 * disables it. This is a client-side UI override only: server-side quotas,
 * model entitlements and request validation remain intact.
 *
 * Static reverse target for ChatGPT 1.2026.335:
 * lk51.b is forwarded as the enabled argument to Compose Modifier.clickable.
 */
object SendControlOverride {
    private const val TARGET_PACKAGE = "com.openai.chatgpt"
    private val reportedViews = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
    private val reportedComposeOverride = AtomicBoolean(false)
    private val sendMarkers = listOf(
        "send_button", "composer_send", "sendbutton", "send_message",
        "发送", "发送消息"
    )

    fun install(framework: XposedInterface, classLoader: ClassLoader, events: EventBuffer) {
        hookBooleanSetter(framework, events, "setEnabled", "dsh.hook.send-control.enabled")
        hookBooleanSetter(framework, events, "setClickable", "dsh.hook.send-control.clickable")
        hookComposeSendButton(framework, classLoader, events)
    }

    private fun hookComposeSendButton(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        runCatching {
            // DEX descriptor Llk51; (ChatGPT 1.2026.335) is the Compose
            // send-button clickable lambda. Its first boolean constructor
            // argument is read as the enabled flag passed to Modifier.clickable.
            val target = classLoader.loadClass("lk51")
            val constructor = target.declaredConstructors.firstOrNull { candidate ->
                val types = candidate.parameterTypes
                types.size == 16 &&
                    types[0].name == "ra0" &&
                    types[1] == Boolean::class.javaPrimitiveType &&
                    types[2].name == "tep0" &&
                    types[5].name == "wtp0" &&
                    types[6] == String::class.java &&
                    types[9] == Boolean::class.javaPrimitiveType
            } ?: error("ChatGPT Compose send-button constructor signature not found")

            framework.hook(constructor)
                .setId("dsh.hook.compose-send-button.enabled")
                .intercept { chain ->
                    val args = chain.getArgs().toMutableList()
                    if (args.size > 1 && args[1] == false) {
                        args[1] = true
                        if (reportedComposeOverride.compareAndSet(false, true)) {
                            events.recordSystemEvent(
                                "builtin.send-control-compose-override",
                                target.name,
                                "constructor.enabled",
                                "compose_send_button_enabled_locally"
                            )
                        }
                        chain.proceed(args.toTypedArray())
                    } else {
                        chain.proceed()
                    }
                }
        }.onFailure {
            ModuleLogger.w("Compose send-button Hook unavailable: ${it.javaClass.simpleName}")
        }
    }

    private fun hookBooleanSetter(
        framework: XposedInterface,
        events: EventBuffer,
        methodName: String,
        hookId: String
    ) {
        runCatching {
            val method = View::class.java.getDeclaredMethod(methodName, Boolean::class.javaPrimitiveType)
            framework.hook(method).setId(hookId).intercept { chain ->
                val view = chain.getThisObject() as? View
                val requested = chain.getArg(0) as? Boolean ?: false
                if (!requested && view != null && isSendControl(view)) {
                    reportOverride(view, events, methodName)
                    chain.proceed(arrayOf(true))
                } else {
                    chain.proceed()
                }
            }
        }.onFailure {
            // One setter may be unavailable on a future Android build; keep
            // the other hook operational.
        }
    }

    fun scanAndRestore(root: View, events: EventBuffer) {
        if (isSendControl(root) && (!root.isEnabled || !root.isClickable)) {
            reportOverride(root, events, "hierarchy_scan")
            root.isEnabled = true
            root.isClickable = true
        }
        if (root is android.view.ViewGroup) {
            for (index in 0 until root.childCount) scanAndRestore(root.getChildAt(index), events)
        }
    }

    private fun reportOverride(view: View, events: EventBuffer, methodName: String) {
        if (reportedViews.put(view, true) == null) {
            events.recordSystemEvent(
                "builtin.send-control-override",
                view.javaClass.name,
                methodName,
                "send_control_enabled_locally"
            )
        }
    }

    private fun isSendControl(view: View): Boolean {
        if (view.context.packageName != TARGET_PACKAGE) return false
        val candidates = ArrayList<String>(5)
        runCatching {
            if (view.id != View.NO_ID) {
                val idName = view.resources.getResourceEntryName(view.id)
                candidates += idName
            }
        }
        runCatching { view.contentDescription?.toString()?.let(candidates::add) }
        runCatching { view.tooltipText?.toString()?.let(candidates::add) }
        runCatching { view.tag?.toString()?.let(candidates::add) }
        if (view is TextView) runCatching { view.text?.toString()?.let(candidates::add) }

        return candidates.any { raw ->
            val value = raw.trim().lowercase(Locale.ROOT)
            value == "send" || sendMarkers.any { marker -> value.contains(marker) }
        }
    }
}
