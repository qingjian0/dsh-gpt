package com.gpt.hook

import android.view.View
import android.widget.TextView
import io.github.libxposed.api.XposedInterface
import java.util.Locale

/**
 * Restores interaction on ChatGPT's identifiable send control when the client
 * incorrectly disables the view. This is a client-side UI override only:
 * server-side quotas, model entitlements and request validation remain intact.
 */
object SendControlOverride {
    private const val TARGET_PACKAGE = "com.openai.chatgpt"
    private val sendMarkers = listOf(
        "send", "submit", "send_button", "composer_send",
        "发送", "发送消息", "提交"
    )

    fun install(framework: XposedInterface) {
        hookBooleanSetter(framework, "setEnabled", "dsh.hook.send-control.enabled")
        hookBooleanSetter(framework, "setClickable", "dsh.hook.send-control.clickable")
    }

    private fun hookBooleanSetter(
        framework: XposedInterface,
        methodName: String,
        hookId: String
    ) {
        runCatching {
            val method = View::class.java.getDeclaredMethod(methodName, Boolean::class.javaPrimitiveType)
            framework.hook(method).setId(hookId).intercept { chain ->
                val view = chain.getThisObject() as? View
                val requested = chain.getArg(0) as? Boolean ?: false
                if (!requested && view != null && isSendControl(view)) {
                    // Preserve the original call path and change only this
                    // recognized control's local interaction flag.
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
            val value = raw.lowercase(Locale.ROOT)
            sendMarkers.any { marker -> value.contains(marker) }
        }
    }
}
