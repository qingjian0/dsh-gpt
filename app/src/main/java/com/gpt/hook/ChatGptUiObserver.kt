package com.gpt.hook

import android.app.Activity
import android.app.Dialog
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.libxposed.api.XposedInterface
import com.gpt.hook.diagnostics.EventBuffer
import java.util.Collections
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Observes Android dialogs and Compose quota sheets without retaining their text. */
internal object ChatGptUiObserver {
    private const val TARGET_PACKAGE = "com.openai.chatgpt"
    private val reportedDialogs = Collections.synchronizedMap(WeakHashMap<Dialog, Boolean>())
    private val lastComposeQuotaEventAt = ConcurrentHashMap<String, AtomicLong>()

    fun scanActivity(activity: Activity, events: EventBuffer) {
        if (activity.packageName != TARGET_PACKAGE || activity.isFinishing || activity.isDestroyed) return
        val decor = activity.window?.decorView ?: return
        SendControlOverride.scanAndObserve(decor, events)
        AttachmentMenuOverride.scanAndObserve(decor, events)
    }

    fun installDialogHook(framework: XposedInterface, events: EventBuffer) {
        runCatching {
            val method = Dialog::class.java.getDeclaredMethod("show")
            framework.hook(method).setId("dsh.hook.quota-dialog.observe").intercept { chain ->
                val dialog = chain.getThisObject() as? Dialog
                val isTarget = dialog != null &&
                    runCatching { dialog.context.packageName == TARGET_PACKAGE }.getOrDefault(false)
                val result = chain.proceed()
                if (dialog != null && isTarget) detectQuotaDialog(dialog, events)
                result
            }
        }.onFailure {
            // Dialog observation is optional; Compose observation is installed separately.
        }
    }

    /**
     * ChatGPT 1.2026.335 renders its rate-limit bottom sheet through Compose,
     * not necessarily android.app.Dialog. These minified DEX entry points were
     * identified from RateLimitBottomSheetRenderer/RateLimitBottomSheetImpl.
     */
    fun installComposeRateLimitHooks(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        hookComposeMethod(
            framework, classLoader, events,
            className = "ne", methodName = "g", parameterCount = 9,
            category = "rate_limit_renderer",
            hookId = "dsh.hook.compose.rate-limit.renderer"
        )
        hookComposeMethod(
            framework, classLoader, events,
            className = "sun", methodName = "b", parameterCount = 7,
            category = "composer_rate_limit_bottom_sheet",
            hookId = "dsh.hook.compose.rate-limit.impl"
        )
        hookComposeMethod(
            framework, classLoader, events,
            className = "o2f1", methodName = "i", parameterCount = 3,
            category = "usage_limits_screen",
            hookId = "dsh.hook.compose.usage-limits.screen"
        )
        hookComposeMethod(
            framework, classLoader, events,
            className = "o2f1", methodName = "h", parameterCount = 6,
            category = "usage_limits_content",
            hookId = "dsh.hook.compose.usage-limits.content",
            parameterTypeNames = listOf("t2f1", "kotlin.jvm.functions.Function1", "tep0", "p6s", "int", "int")
        )
    }

    private fun hookComposeMethod(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer,
        className: String,
        methodName: String,
        parameterCount: Int,
        category: String,
        hookId: String,
        parameterTypeNames: List<String>? = null
    ) {
        runCatching {
            val type = classLoader.loadClass(className)
            val method = type.declaredMethods.firstOrNull { candidate ->
                val parameters = candidate.parameterTypes
                candidate.name == methodName &&
                    parameters.size == parameterCount &&
                    if (parameterTypeNames != null) {
                        parameters.map { it.name } == parameterTypeNames
                    } else {
                        parameters.lastOrNull() == Int::class.javaPrimitiveType &&
                            parameters.getOrNull(parameterCount - 2)?.name == "p6s"
                    }
            } ?: error("Compose quota entry point not found: $className.$methodName")

            framework.hook(method).setId(hookId).intercept { chain ->
                val now = System.currentTimeMillis()
                val throttle = lastComposeQuotaEventAt.computeIfAbsent(category) { AtomicLong(0L) }
                val previous = throttle.get()
                if (now - previous > 2500L && throttle.compareAndSet(previous, now)) {
                    events.recordSystemEvent(
                        "builtin.quota-compose-sheet-observed",
                        type.name,
                        methodName,
                        "category=$category;presentation=compose"
                    )
                }
                // Observe the renderer entry and preserve its original UI behavior.
                chain.proceed()
            }
        }.onFailure {
            // Version-specific Compose entry points are optional; keep the Dialog fallback.
        }
    }

    private fun detectQuotaDialog(dialog: Dialog, events: EventBuffer): Boolean {
        val root = dialog.window?.decorView ?: return false
        val text = StringBuilder()
        collectText(root, text)
        val value = text.toString().lowercase(Locale.ROOT)
        val category = when {
            listOf("usage limit", "message limit", "rate limit", "too many requests", "limit reached", "you've reached").any { value.contains(it) } -> "message_limit"
            listOf("try again", "resets", "reset at", "稍后再试", "重置", "达到上限", "使用限制").any { value.contains(it) } -> "quota_reset_or_retry"
            else -> null
        } ?: return false
        if (reportedDialogs.put(dialog, true) == null) {
            events.recordSystemEvent("builtin.quota-dialog-observed", dialog.javaClass.name, "show", "category=" + category)
        }
        return true
    }

    private fun collectText(view: View, output: StringBuilder) {
        if (view is TextView) view.text?.toString()?.take(300)?.let { output.append(it).append(' ') }
        view.contentDescription?.toString()?.take(120)?.let { output.append(it).append(' ') }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) collectText(view.getChildAt(index), output)
        }
    }
}
