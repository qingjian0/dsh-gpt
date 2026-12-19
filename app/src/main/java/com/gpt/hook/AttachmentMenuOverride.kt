package com.gpt.hook

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.MediaStore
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
import kotlin.jvm.functions.Function0

/**
 * Direct interaction hook for ChatGPT's plus/attachment menu.
 *
 * Hooks Compose clickable/combinedClickable entry points and Android View
 * enabled/clickable setters. Each identified menu item is observed separately;
 * its native capability flag and callback are passed through unchanged.
 * A callback object alone does not mean that an item is currently available.
 */
internal object AttachmentMenuOverride {
    private const val TARGET_PACKAGE = "com.openai.chatgpt"

    private val markers = linkedMapOf(
        "camera" to listOf("camera", "take photo", "相机", "拍照"),
        "photo" to listOf("photo", "gallery", "image", "照片", "图库", "图片"),
        "file" to listOf("file", "document", "upload", "文件", "文档", "上传"),
        "voice" to listOf("voice", "record", "audio", "语音", "录音", "音频"),
        "location" to listOf("location", "位置"),
        "library" to listOf("library", "资料库", "媒体库"),
        "attachment" to listOf("attachment", "附件")
    )

    private val reported = ConcurrentHashMap.newKeySet<String>()
    private val pickerRequests = ConcurrentHashMap.newKeySet<Int>()
    private val reportedViews = Collections.synchronizedMap(WeakHashMap<View, String>())

    fun install(framework: XposedInterface, classLoader: ClassLoader, events: EventBuffer) {
        hookComposeClickables(framework, classLoader, events, "androidx.compose.foundation.ClickableKt", "clickable")
        hookComposeClickables(framework, classLoader, events, "androidx.compose.foundation.CombinedClickableKt", "combinedClickable")
        hookViewSetter(framework, events, "setEnabled", "dsh.hook.attachment-menu.view-enabled")
        hookViewSetter(framework, events, "setClickable", "dsh.hook.attachment-menu.view-clickable")
        hookPickerActivityBoundary(framework, classLoader, events)
    }

    /**
     * Observe Android picker launches and Activity Result delivery in the
     * ChatGPT process. Record intent metadata only; never retain URI/data/extras.
     */
    private fun hookPickerActivityBoundary(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        val launchMethods = Activity::class.java.declaredMethods.filter { method ->
            method.name == "startActivityForResult" &&
                method.parameterTypes.firstOrNull() == Intent::class.java &&
                method.parameterTypes.getOrNull(1) == Int::class.javaPrimitiveType &&
                (method.parameterTypes.size == 2 ||
                    (method.parameterTypes.size == 3 && method.parameterTypes[2] == Bundle::class.java))
        }
        launchMethods.forEachIndexed { index, method ->
            runCatching {
                framework.hook(method)
                    .setId("dsh.hook.attachment-picker.launch.$index")
                    .intercept { chain ->
                        val intent = chain.getArg(0) as? Intent
                        val requestCode = chain.getArg(1) as? Int ?: -1
                        val firstLaunchForRequest = intent != null && isPickerIntent(intent) &&
                            pickerRequests.add(requestCode)
                        if (firstLaunchForRequest) {
                            if (pickerRequests.size > 128) {
                                pickerRequests.firstOrNull { it != requestCode }?.let(pickerRequests::remove)
                            }
                            events.recordSystemEvent(
                                "builtin.attachment-picker-launch",
                                Activity::class.java.name,
                                "startActivityForResult",
                                "requestCode=$requestCode;action=${intent?.action ?: "none"}" +
                                    ";type=${intent?.type ?: "none"}" +
                                    ";component=${intent?.component?.className ?: "implicit"}" +
                                    ";package=${intent?.`package` ?: "none"}"
                            )
                        }
                        try {
                            chain.proceed()
                        } catch (failure: Throwable) {
                            if (firstLaunchForRequest) pickerRequests.remove(requestCode)
                            throw failure
                        }
                    }
            }.onFailure {
                ModuleLogger.w("Attachment picker launch observer unavailable: ${it.javaClass.simpleName}")
            }
        }

        val registryInstalled = runCatching {
            val registry = classLoader.loadClass("androidx.activity.result.ActivityResultRegistry")
            val dispatch = registry.declaredMethods.firstOrNull { method ->
                method.name == "dispatchResult" &&
                    method.parameterTypes.contentEquals(
                        arrayOf(Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Intent::class.java)
                    ) && method.returnType == Boolean::class.javaPrimitiveType
            } ?: error("ActivityResultRegistry.dispatchResult(int,int,Intent) not found")
            framework.hook(dispatch)
                .setId("dsh.hook.attachment-picker.result")
                .intercept { chain ->
                    val requestCode = chain.getArg(0) as? Int ?: -1
                    val resultCode = chain.getArg(1) as? Int ?: Int.MIN_VALUE
                    val intent = chain.getArg(2) as? Intent
                    val tracked = pickerRequests.remove(requestCode)
                    val result = try {
                        chain.proceed()
                    } catch (failure: Throwable) {
                        if (tracked) {
                            events.recordSystemEvent(
                                "builtin.attachment-picker-result",
                                registry.name,
                                "dispatchResult",
                                "requestCode=$requestCode;resultCode=$resultCode;delivery=threw" +
                                    ";errorClass=${failure.javaClass.name.take(120)}"
                            )
                        }
                        throw failure
                    }
                    if (tracked) {
                        events.recordSystemEvent(
                            "builtin.attachment-picker-result",
                            registry.name,
                            "dispatchResult",
                            "requestCode=$requestCode;resultCode=$resultCode" +
                                ";action=${intent?.action ?: "none"}" +
                                ";type=${intent?.type ?: "none"}" +
                                ";dataPresent=${intent?.data != null}" +
                                ";delivered=${result as? Boolean ?: "unknown"}"
                        )
                    }
                    result
                }
            ModuleLogger.i("Attachment picker Activity Result observer installed")
            true
        }.onFailure {
            ModuleLogger.w("Attachment picker registry observer unavailable: ${it.javaClass.simpleName}")
        }.getOrDefault(false)

        if (!registryInstalled) {
            hookLegacyActivityResult(framework, classLoader, events)
        }
    }

    /**
     * Fallback for AndroidX ComponentActivity / legacy Activity result callbacks.
     * Installed only when ActivityResultRegistry.dispatchResult could not be hooked.
     */
    private fun hookLegacyActivityResult(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        runCatching {
            val owner = runCatching {
                classLoader.loadClass("androidx.activity.ComponentActivity")
            }.getOrElse { Activity::class.java }
            val resultMethod = owner.declaredMethods.firstOrNull { method ->
                method.name == "onActivityResult" &&
                    method.parameterTypes.contentEquals(
                        arrayOf(Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Intent::class.java)
                    )
            } ?: error("${owner.name}.onActivityResult(int,int,Intent) not found")
            framework.hook(resultMethod)
                .setId("dsh.hook.attachment-picker.legacy-result")
                .intercept { chain ->
                    val requestCode = chain.getArg(0) as? Int ?: -1
                    val resultCode = chain.getArg(1) as? Int ?: Int.MIN_VALUE
                    val intent = chain.getArg(2) as? Intent
                    val tracked = pickerRequests.remove(requestCode)
                    val result = try {
                        chain.proceed()
                    } catch (failure: Throwable) {
                        if (tracked) {
                            events.recordSystemEvent(
                                "builtin.attachment-picker-result",
                                owner.name,
                                "onActivityResult",
                                "requestCode=$requestCode;resultCode=$resultCode;delivery=threw" +
                                    ";errorClass=${failure.javaClass.name.take(120)}"
                            )
                        }
                        throw failure
                    }
                    if (tracked) {
                        events.recordSystemEvent(
                            "builtin.attachment-picker-result",
                            owner.name,
                            "onActivityResult",
                            "requestCode=$requestCode;resultCode=$resultCode" +
                                ";action=${intent?.action ?: "none"}" +
                                ";type=${intent?.type ?: "none"}" +
                                ";dataPresent=${intent?.data != null};delivery=returned"
                        )
                    }
                    result
                }
            ModuleLogger.i("Legacy Activity result observer installed: ${owner.name}")
        }.onFailure {
            ModuleLogger.w("Legacy Activity result observer unavailable: ${it.javaClass.simpleName}")
        }
    }
    private fun isPickerIntent(intent: Intent): Boolean {
        val action = intent.action.orEmpty()
        val type = intent.type.orEmpty()
        val component = intent.component?.className.orEmpty()
        return action in setOf(
            Intent.ACTION_GET_CONTENT,
            Intent.ACTION_OPEN_DOCUMENT,
            Intent.ACTION_PICK,
            MediaStore.ACTION_IMAGE_CAPTURE,
            MediaStore.ACTION_VIDEO_CAPTURE,
            Intent.ACTION_CREATE_DOCUMENT
        ) || component.contains("picker", ignoreCase = true) ||
            type.startsWith("image/") || type.startsWith("video/") ||
            type == "application/pdf"
    }
    private fun hookComposeClickables(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer,
        className: String,
        functionName: String
    ) {
        runCatching {
            val type = classLoader.loadClass(className)
            val methods = type.declaredMethods.filter { method ->
                method.name == functionName &&
                    method.parameterTypes.any { it == Boolean::class.javaPrimitiveType } &&
                    method.parameterTypes.any { Function0::class.java.isAssignableFrom(it) }
            }
            check(methods.isNotEmpty()) { "No $functionName(Boolean, Function0) overloads" }
            methods.forEachIndexed { index, method ->
                framework.hook(method)
                    .setId("dsh.hook.attachment-menu.${functionName}.$index")
                    .intercept { chain ->
                        val args = chain.getArgs().toMutableList()
                        val parameterTypes = method.parameterTypes
                        val enabledIndex = parameterTypes.indices.firstOrNull {
                            parameterTypes[it] == Boolean::class.javaPrimitiveType
                        }
                        val callbackIndex = parameterTypes.indices.firstOrNull {
                            Function0::class.java.isAssignableFrom(parameterTypes[it])
                        }
                        val callback = callbackIndex?.let { args.getOrNull(it) }
                        val marker = identifyMenuAction(
                            args.filterIsInstance<String>(),
                            callback?.javaClass?.name,
                            appCallSite()
                        )
                        if (enabledIndex != null && marker != null) {
                            val enabled = args.getOrNull(enabledIndex) as? Boolean
                            reportComposeState(events, marker, className, functionName, enabled, callback)
                        }
                        // Preserve the exact per-item capability flag and callback.
                        chain.proceed()
                    }
            }
            ModuleLogger.i("Attachment menu Compose hooks installed: $className.$functionName count=${methods.size}")
        }.onFailure {
            ModuleLogger.w("Attachment menu Compose hook unavailable: $className.$functionName (${it.javaClass.simpleName})")
        }
    }

    private fun hookViewSetter(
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
                val marker = view?.let(::identifyView)
                // Read the resulting state after the original setter has run.
                val result = chain.proceed()
                if (view != null && marker != null) {
                    reportViewState(view, marker, events, methodName, requested)
                }
                // A click listener does not prove that this item is currently available.
                result
            }
        }.onFailure {
            ModuleLogger.w("Attachment menu View.$methodName hook unavailable")
        }
    }

    fun scanAndObserve(root: View, events: EventBuffer) {
        identifyView(root)?.let { marker ->
            reportViewState(root, marker, events, "hierarchy_scan", null)
        }
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) scanAndObserve(root.getChildAt(index), events)
        }
    }

    private fun identifyView(view: View): String? {
        if (runCatching { view.context.packageName }.getOrNull() != TARGET_PACKAGE) return null
        val candidates = ArrayList<String>(5)
        runCatching {
            if (view.id != View.NO_ID) candidates += view.resources.getResourceEntryName(view.id)
        }
        runCatching { view.contentDescription?.toString()?.let(candidates::add) }
        runCatching { view.tooltipText?.toString()?.let(candidates::add) }
        runCatching { view.tag?.toString()?.let(candidates::add) }
        if (view is TextView) runCatching { view.text?.toString()?.let(candidates::add) }
        return identifyMenuAction(candidates, view.javaClass.name, "")
    }

    private fun identifyMenuAction(
        labels: List<String>,
        callbackClass: String?,
        callSite: String
    ): String? {
        val haystack = (labels + listOfNotNull(callbackClass, callSite))
            .joinToString(" ").lowercase(Locale.ROOT)
        if (haystack.isBlank()) return null
        return markers.entries.firstOrNull { (_, terms) ->
            terms.any { term -> haystack.contains(term.lowercase(Locale.ROOT)) }
        }?.key
    }

    private fun appCallSite(): String = Thread.currentThread().stackTrace
        .asSequence()
        .filter { it.className.startsWith("com.openai.") }
        .take(4)
        .joinToString("|") { it.className + "." + it.methodName }

    private fun reportViewState(
        view: View,
        marker: String,
        events: EventBuffer,
        method: String,
        requestedValue: Boolean?
    ) {
        val detail = "item=" + marker +
            ";enabled=" + view.isEnabled +
            ";clickable=" + view.isClickable +
            ";listener=" + view.hasOnClickListeners() +
            ";requested=" + (requestedValue?.toString() ?: "scan")
        if (reportedViews.put(view, detail) != detail) {
            events.recordSystemEvent(
                "builtin.attachment-menu-state",
                view.javaClass.name,
                method,
                detail
            )
        }
    }

    private fun reportComposeState(
        events: EventBuffer,
        marker: String,
        className: String,
        method: String,
        enabled: Boolean?,
        callback: Any?
    ) {
        val callSite = appCallSite()
        val callbackName = callback?.javaClass?.name?.take(72) ?: "none"
        val detail = "item=" + marker +
            ";enabled=" + (enabled?.toString() ?: "unknown") +
            ";callback=" + (callback != null) +
            ";callbackClass=" + callbackName +
            ";site=" + callSite
        val key = marker + "|" + className + "|" + method + "|" + detail
        if (reported.add(key)) {
            events.recordSystemEvent(
                "builtin.attachment-menu-compose-state",
                className,
                method,
                detail
            )
        }
    }
}
