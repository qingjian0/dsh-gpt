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
import java.util.concurrent.atomic.AtomicLong

/** Observes Android dialogs and Compose quota sheets without retaining their text. */
internal object ChatGptUiObserver {
    private const val TARGET_PACKAGE = "com.openai.chatgpt"
    private val reportedDialogs = Collections.synchronizedMap(WeakHashMap<Dialog, Boolean>())
    private val lastComposeQuotaEventAt = AtomicLong(0L)

    fun scanActivity(activity: Activity, events: EventBuffer) {
        if (activity.packageName != TARGET_PACKAGE || activity.isFinishing || activity.isDestroyed) return
        val decor = activity.window?.decorView ?: return
        SendControlOverride.scanAndRestore(decor, events)
        AttachmentMenuOverride.scanAndRestore(decor, events)
    }

    fun installDialogHook(framework: XposedInterface, events: EventBuffer) {
        runCatching {
            val method = Dialog::class.java.getDeclaredMethod("show")
            framework.hook(method).setId("dsh.hook.quota-dialog.non-modal").intercept { chain ->
                val dialog = chain.getThisObject() as? Dialog
                val isTarget = dialog != null &&
                    runCatching { dialog.context.packageName == TARGET_PACKAGE }.getOrDefault(false)
                if (dialog != null && isTarget && detectQuotaDialog(dialog, events)) {
                    // Do not present a blocking usage dialog. Only the local UI is changed;
                    // the upstream response and account quota remain authoritative.
                    dialog.dismiss()
                    null
                } else {
                    val result = chain.proceed()
                    // Inspect and dismiss synchronously after Window attachment but before
                    // the next frame is rendered; posting this work can flash the sheet.
                    if (dialog != null && isTarget && detectQuotaDialog(dialog, events)) {
                        dialog.dismiss()
                    }
                    result
                }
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
            hookId = "dsh.hook.compose.rate-limit.renderer"
        )
        hookComposeMethod(
            framework, classLoader, events,
            className = "bxn1", methodName = "A", parameterCount = 9,
            hookId = "dsh.hook.compose.rate-limit.impl"
        )
    }

    private fun hookComposeMethod(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer,
        className: String,
        methodName: String,
        parameterCount: Int,
        hookId: String
    ) {
        runCatching {
            val type = classLoader.loadClass(className)
            val method = type.declaredMethods.firstOrNull { candidate ->
                val parameters = candidate.parameterTypes
                candidate.name == methodName &&
                    parameters.size == parameterCount &&
                    parameters.lastOrNull() == Int::class.javaPrimitiveType &&
                    parameters.getOrNull(parameterCount - 2)?.name == "p6s"
            } ?: error("Compose quota entry point not found: $className.$methodName")

            framework.hook(method).setId(hookId).intercept { chain ->
                val now = System.currentTimeMillis()
                val previous = lastComposeQuotaEventAt.get()
                if (now - previous > 2500L && lastComposeQuotaEventAt.compareAndSet(previous, now)) {
                    events.recordSystemEvent(
                        "builtin.quota-compose-sheet-suppressed",
                        type.name,
                        methodName,
                        "category=rate_limit_bottom_sheet;presentation=non_modal"
                    )
                }
                // Both DEX anchors are the rate-limit sheet renderer/implementation.
                // Skip only their modal content; backend quota enforcement is unchanged.
                null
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
            events.recordSystemEvent("builtin.quota-dialog-suppressed", dialog.javaClass.name, "show", "category=" + category)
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
