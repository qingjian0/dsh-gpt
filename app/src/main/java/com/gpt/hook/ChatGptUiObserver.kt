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

/** Observes quota dialogs without retaining their text. */
internal object ChatGptUiObserver {
    private const val TARGET_PACKAGE = "com.openai.chatgpt"
    private val reportedDialogs = Collections.synchronizedMap(WeakHashMap<Dialog, Boolean>())

    fun scanActivity(activity: Activity, events: EventBuffer) {
        if (activity.packageName != TARGET_PACKAGE || activity.isFinishing || activity.isDestroyed) return
        val decor = activity.window?.decorView ?: return
        SendControlOverride.scanAndRestore(decor, events)
    }

    fun installDialogHook(framework: XposedInterface, events: EventBuffer) {
        runCatching {
            val method = Dialog::class.java.getDeclaredMethod("show")
            framework.hook(method).setId("dsh.hook.quota-dialog.observe").intercept { chain ->
                val result = chain.proceed()
                val dialog = chain.getThisObject() as? Dialog
                if (dialog != null && runCatching { dialog.context.packageName == TARGET_PACKAGE }.getOrDefault(false)) {
                    dialog.window?.decorView?.post { detectQuotaDialog(dialog, events) }
                }
                result
            }
        }.onFailure {
            // Dialog observation is optional; send-control handling remains active.
        }
    }

    private fun detectQuotaDialog(dialog: Dialog, events: EventBuffer) {
        if (reportedDialogs.put(dialog, true) != null) return
        val root = dialog.window?.decorView ?: return
        val text = StringBuilder()
        collectText(root, text)
        val value = text.toString().lowercase(Locale.ROOT)
        val category = when {
            listOf("usage limit", "message limit", "rate limit", "too many requests", "limit reached", "you've reached").any { value.contains(it) } -> "message_limit"
            listOf("try again", "resets", "reset at", "稍后再试", "重置", "达到上限", "使用限制").any { value.contains(it) } -> "quota_reset_or_retry"
            else -> null
        } ?: return
        events.recordSystemEvent("builtin.quota-dialog", dialog.javaClass.name, "show", "category=" + category)
    }

    private fun collectText(view: View, output: StringBuilder) {
        if (view is TextView) view.text?.toString()?.take(300)?.let { output.append(it).append(' ') }
        view.contentDescription?.toString()?.take(120)?.let { output.append(it).append(' ') }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) collectText(view.getChildAt(index), output)
        }
    }
}