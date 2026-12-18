package com.gpt.hook

import android.app.Activity
import android.app.Dialog
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import io.github.libxposed.api.XposedInterface
import com.gpt.hook.diagnostics.EventBuffer
import com.gpt.hook.diagnostics.ModuleLogger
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
    private val lastQuotaModelSignatures = ConcurrentHashMap<String, String>()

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
        hookUsageLimitsModel(framework, classLoader, events)
    }

    /**
     * DEX-confirmed UsageLimits model update point:
     * t2f1.c(t2f1,int,boolean,List,String,b1f1,eu8,int): t2f1.
     * This is the generated model-copy path used by the screen state holder.
     * Record scalar/shape metadata only; never retain raw labels or row contents.
     */
    private fun hookUsageLimitsModel(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        runCatching {
            val modelClass = classLoader.loadClass("t2f1")
            val creditsClass = classLoader.loadClass("b1f1")
            val usageClass = classLoader.loadClass("eu8")
            val expectedTypes = arrayOf<Class<*>>(
                modelClass,
                Int::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!,
                List::class.java,
                String::class.java,
                creditsClass,
                usageClass,
                Int::class.javaPrimitiveType!!
            )
            val method = modelClass.declaredMethods.firstOrNull {
                it.name == "c" && it.returnType == modelClass &&
                    it.parameterTypes.contentEquals(expectedTypes)
            } ?: error("UsageLimits model copy method t2f1.c exact descriptor not found")
            framework.hook(method).setId("dsh.hook.usage-limits.model-copy").intercept { chain ->
                val result = chain.proceed()
                if (result != null) observeUsageLimitsModel(result, events)
                result
            }
            ModuleLogger.i("UsageLimits model-copy observer installed")
        }.onFailure {
            ModuleLogger.w("UsageLimits model-copy observer unavailable: ${it.javaClass.simpleName}")
        }
    }

    private fun observeUsageLimitsModel(model: Any, events: EventBuffer) {
        fun field(receiver: Any?, name: String): Any? {
            if (receiver == null) return null
            var type: Class<*>? = receiver.javaClass
            while (type != null && type != Any::class.java) {
                val current = type
                val candidate = runCatching { current.getDeclaredField(name) }.getOrNull()
                if (candidate != null) {
                    return runCatching {
                        candidate.isAccessible = true
                        candidate.get(receiver)
                    }.getOrNull()
                }
                type = current.superclass
            }
            return null
        }
        fun size(value: Any?): Int = when (value) {
            is Collection<*> -> value.size
            is Map<*, *> -> value.size
            else -> -1
        }
        fun label(value: Any?): String = when ((value as? String)?.trim()?.lowercase(Locale.ROOT)) {
            "credits" -> "credits"
            "active" -> "active"
            null, "" -> "empty"
            else -> "other"
        }
        val credits = field(model, "n")
        val usage = field(model, "o")
        val title = field(model, "m")
        val signature = "model.i=${field(model, "i")};model.j=${field(model, "j")};" +
            "model.k=${field(model, "k")};model.rows=${size(field(model, "l"))};title=${label(title)};" +
            "credits.i=${field(credits, "i")};credits.rows=${size(field(credits, "j"))};" +
            "credits.m=${field(credits, "m")};usage.i=${field(usage, "i")};" +
            "usage.label=${label(field(usage, "j"))};usage.k=${field(usage, "k")};" +
            "usage.m=${field(usage, "m")}"
        val caller = Thread.currentThread().stackTrace.asSequence()
            .filterNot {
                val name = it.className
                name.startsWith("java.") || name.startsWith("javax.") ||
                    name.startsWith("android.") || name.startsWith("androidx.") ||
                    name.startsWith("kotlin.") || name.startsWith("kotlinx.") ||
                    name.startsWith("com.gpt.hook.") || name.startsWith("io.github.libxposed.")
            }
            .take(5)
            .joinToString(">") { it.className + "." + it.methodName }
            .take(180)
        // Deduplicate per producer callsite, not globally: two independent
        // UsageLimits presenters can legitimately expose identical snapshots.
        val key = model.javaClass.name + "|" + caller
        if (lastQuotaModelSignatures.put(key, signature) != signature) {
            events.recordSystemEvent(
                "builtin.usage-limits-model-state-observed",
                model.javaClass.name,
                "copy",
                signature + ";caller=" + caller
            )
        }
        if (lastQuotaModelSignatures.size > 128) {
            lastQuotaModelSignatures.keys.take(32).forEach { lastQuotaModelSignatures.remove(it) }
        }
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
