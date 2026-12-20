package com.gpt.hook

import io.github.libxposed.api.XposedInterface
import com.gpt.hook.diagnostics.EventBuffer
import com.gpt.hook.diagnostics.ModuleLogger
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Read-only observers for ChatGPT 1.2026.335's Valdi file-picker bridge.
 * Static DEX evidence: Lne90 implements FilePickerService, Lle90 implements
 * FilePickerCompletion, Lda70 implements EmbeddedMediaPickerSession, and
 * Lrd01 implements RecentPhotoPickerSession. Values and attachment objects
 * are never serialized; only bounded identities, counts and enum/Boolean
 * capability metadata are retained.
 */
internal object FilePickerOverride {
    private const val MAX_TRACKED = 128
    private val requestSequence = AtomicLong()
    private val completionRequests = Collections.synchronizedMap(IdentityHashMap<Any, Long>())
    private val sessionRequests = Collections.synchronizedMap(IdentityHashMap<Any, Long>())
    private val observedSessionStates = ConcurrentHashMap<Int, Int>()

    fun install(framework: XposedInterface, classLoader: ClassLoader, events: EventBuffer) {
        hookProviderFactory(framework, classLoader, events)
        hookServiceAdapters(framework, classLoader, events)
        hookCompletionAdapter(framework, classLoader, events)
        hookEmbeddedSession(framework, classLoader, events)
        hookRecentSession(framework, classLoader, events)
    }

    /** Observes the generated Native Module factory's concrete FilePickerService result. */
    private fun hookProviderFactory(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        val serviceType = runCatching {
            classLoader.loadClass("com.openai.valdi.filepicker.FilePickerService")
        }.getOrElse {
            ModuleLogger.w("File picker service interface unavailable: ${it.javaClass.simpleName}")
            return
        }
        // DEX contains three independent Native Module provider factories:
        // me90 (concrete Lp33), a2q0 (Function0-backed provider), and y1q0 (native).
        // Observe each exact factory so runtime selection is measured, not assumed.
        listOf("me90", "a2q0", "y1q0").forEach { className ->
            runCatching {
                val owner = classLoader.loadClass(className)
                val method = owner.declaredMethods.firstOrNull {
                    it.name == "createFilePickerService" &&
                        it.parameterTypes.isEmpty() &&
                        it.returnType == serviceType
                } ?: error("$className.createFilePickerService() not found")
                framework.hook(method)
                    .setId("dsh.hook.file-picker.provider-factory.$className")
                    .intercept { chain ->
                        val result = chain.proceed()
                        events.recordSystemEvent(
                            "builtin.file-picker-provider-factory",
                            owner.name,
                            method.name,
                            "providerFactory=$className" +
                                ";resultType=${result?.javaClass?.name ?: "none"}" +
                                ";resultId=${result?.let { System.identityHashCode(it) } ?: 0}"
                        )
                        result
                    }
                ModuleLogger.i("File picker provider-factory observer installed: $className")
            }.onFailure {
                ModuleLogger.w("File picker provider-factory observer unavailable: $className (${it.javaClass.simpleName})")
            }
        }
    }

    private fun hookServiceAdapters(framework: XposedInterface, classLoader: ClassLoader, events: EventBuffer) {
        val optionsType = runCatching {
            classLoader.loadClass("com.openai.valdi.filepicker.FilePickerOptions")
        }.getOrElse {
            ModuleLogger.w("File picker options unavailable: ${it.javaClass.simpleName}")
            return
        }
        val completionType = runCatching {
            classLoader.loadClass("com.openai.valdi.filepicker.FilePickerCompletion")
        }.getOrElse {
            ModuleLogger.w("File picker completion interface unavailable: ${it.javaClass.simpleName}")
            return
        }

        listOf("ne90", "p33").forEach { className ->
            runCatching {
                val owner = classLoader.loadClass(className)
                listOf("pickFiles", "createEmbeddedPicker", "createRecentPhotoPicker").forEach methodLoop@{ methodName ->
                    val method = owner.declaredMethods.firstOrNull {
                        it.name == methodName &&
                            it.parameterTypes.contentEquals(arrayOf(optionsType, completionType))
                    } ?: return@methodLoop
                    framework.hook(method)
                        .setId("dsh.hook.file-picker.service.${className}.${methodName}")
                        .intercept { chain ->
                            val options = chain.getArg(0)
                            val completion = chain.getArg(1)
                            val requestId = requestSequence.incrementAndGet()
                            if (completion != null) remember(completionRequests, completion, requestId)
                            val base = "requestId=$requestId;provider=$className" +
                                ";options=${optionsSignature(options)}" +
                                ";completionType=${completion?.javaClass?.name ?: "none"}" +
                                ";completionId=${completion?.let { System.identityHashCode(it) } ?: 0}"
                            events.recordSystemEvent("builtin.file-picker-service", owner.name, methodName, "$base;phase=enter")
                            try {
                                val result = chain.proceed()
                                if (result != null && (methodName == "createEmbeddedPicker" || methodName == "createRecentPhotoPicker")) {
                                    remember(sessionRequests, result, requestId)
                                }
                                events.recordSystemEvent(
                                    "builtin.file-picker-service",
                                    owner.name,
                                    methodName,
                                    "$base;phase=returned;resultType=${result?.javaClass?.name ?: "void"}" +
                                        ";resultId=${result?.let { System.identityHashCode(it) } ?: 0}"
                                )
                                result
                            } catch (failure: Throwable) {
                                if (completion != null) forget(completionRequests, completion)
                                events.recordSystemEvent(
                                    "builtin.file-picker-service",
                                    owner.name,
                                    methodName,
                                    "$base;phase=threw;errorClass=${failure.javaClass.name.take(120)}"
                                )
                                throw failure
                            }
                        }
                    ModuleLogger.i("File picker service observer installed: $className.$methodName")
                }
                hookCapabilityMethod(framework, owner, "getCapabilities", events)
                hookCapabilityMethod(framework, owner, "getEmbeddedCapabilities", events)
            }.onFailure {
                ModuleLogger.w("File picker service adapter unavailable: $className (${it.javaClass.simpleName})")
            }
        }
    }

    private fun hookCapabilityMethod(framework: XposedInterface, owner: Class<*>, methodName: String, events: EventBuffer) {
        runCatching {
            val method = owner.declaredMethods.firstOrNull { it.name == methodName && it.parameterTypes.isEmpty() } ?: return
            framework.hook(method)
                .setId("dsh.hook.file-picker.capabilities.${owner.name}.$methodName")
                .intercept { chain ->
                    val result = chain.proceed()
                    val fields = if (methodName == "getCapabilities") listOf("_camera", "_files", "_photos")
                    else listOf("_camera", "_photos")
                    val signature = fields.joinToString(";") { field ->
                        "$field=${readField(result, field) as? Boolean ?: "unknown"}"
                    }
                    events.recordSystemEvent(
                        "builtin.file-picker-capabilities",
                        owner.name,
                        methodName,
                        "resultType=${result?.javaClass?.name ?: "none"};$signature"
                    )
                    result
                }
            ModuleLogger.i("File picker capability observer installed: ${owner.name}.$methodName")
        }.onFailure {
            ModuleLogger.w("File picker capability observer unavailable: ${owner.name}.$methodName")
        }
    }

    private fun hookCompletionAdapter(framework: XposedInterface, classLoader: ClassLoader, events: EventBuffer) {
        runCatching {
            val owner = classLoader.loadClass("le90")
            val failureType = classLoader.loadClass("com.openai.valdi.filepicker.FilePickerFailure")
            val methods = listOf(
                owner.declaredMethods.firstOrNull {
                    it.name == "onFiles" && it.parameterTypes.contentEquals(arrayOf(List::class.java))
                } to "onFiles",
                owner.declaredMethods.firstOrNull {
                    it.name == "onFailure" && it.parameterTypes.contentEquals(arrayOf(failureType))
                } to "onFailure"
            )
            methods.forEach { (method, methodName) ->
                if (method == null) return@forEach
                framework.hook(method)
                    .setId("dsh.hook.file-picker.completion.$methodName")
                    .intercept { chain ->
                        val receiver = chain.getThisObject()
                        val requestId = lookup(completionRequests, receiver, remove = false)
                        val arg = chain.getArg(0)
                        val summary = if (methodName == "onFiles") {
                            "itemCount=${(arg as? List<*>)?.size ?: "unknown"}"
                        } else {
                            "failureType=${arg?.javaClass?.name ?: "none"}"
                        }
                        val prefix = "requestId=${requestId ?: "untracked"};$summary"
                        events.recordSystemEvent(
                            "builtin.file-picker-completion", owner.name, methodName, "$prefix;phase=enter"
                        )
                        try {
                            val result = chain.proceed()
                            events.recordSystemEvent(
                                "builtin.file-picker-completion", owner.name, methodName, "$prefix;phase=returned"
                            )
                            lookup(completionRequests, receiver, remove = true)
                            result
                        } catch (failure: Throwable) {
                            events.recordSystemEvent(
                                "builtin.file-picker-completion",
                                owner.name,
                                methodName,
                                "$prefix;phase=threw;errorClass=${failure.javaClass.name.take(120)}"
                            )
                            lookup(completionRequests, receiver, remove = true)
                            throw failure
                        }
                    }
                ModuleLogger.i("File picker completion observer installed: $methodName")
            }
        }.onFailure {
            ModuleLogger.w("File picker completion observer unavailable: ${it.javaClass.simpleName}")
        }
    }

    private fun hookEmbeddedSession(framework: XposedInterface, classLoader: ClassLoader, events: EventBuffer) {
        hookSessionActions(
            framework, classLoader, events, "da70", "builtin.embedded-media-picker",
            listOf("cancel", "capture", "confirm", "showAllPhotos", "switchCamera", "toggleFlash")
        )
        hookSessionState(framework, classLoader, events, "da70", "builtin.embedded-media-picker")
    }

    private fun hookRecentSession(framework: XposedInterface, classLoader: ClassLoader, events: EventBuffer) {
        hookSessionActions(
            framework, classLoader, events, "rd01", "builtin.recent-photo-picker",
            listOf("cancel", "select")
        )
        hookSessionState(framework, classLoader, events, "rd01", "builtin.recent-photo-picker")
    }

    private fun hookSessionActions(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer,
        className: String,
        eventName: String,
        actions: List<String>
    ) {
        runCatching {
            val owner = classLoader.loadClass(className)
            actions.forEach actionLoop@{ action ->
                val method = owner.declaredMethods.firstOrNull {
                    it.name == action &&
                        if (action == "select") it.parameterTypes.contentEquals(arrayOf(String::class.java))
                        else it.parameterTypes.isEmpty()
                } ?: return@actionLoop
                framework.hook(method)
                    .setId("dsh.hook.file-picker.session.$className.$action")
                    .intercept { chain ->
                        val receiver = chain.getThisObject()
                        val requestId = lookup(sessionRequests, receiver, remove = false)
                        val detail = "requestId=${requestId ?: "untracked"};sessionId=${System.identityHashCode(receiver)}" +
                            if (action == "select") {
                                ";selectionKeyPresent=${(chain.getArg(0) as? String)?.isNotEmpty() == true}"
                            } else ""
                        events.recordSystemEvent(eventName, owner.name, action, "$detail;phase=enter")
                        try {
                            val result = chain.proceed()
                            events.recordSystemEvent(
                                eventName,
                                owner.name,
                                action,
                                "$detail;phase=returned" +
                                    if (action == "showAllPhotos") ";result=${result as? Boolean ?: "unknown"}" else ""
                            )
                            result
                        } catch (failure: Throwable) {
                            events.recordSystemEvent(
                                eventName,
                                owner.name,
                                action,
                                "$detail;phase=threw;errorClass=${failure.javaClass.name.take(120)}"
                            )
                            throw failure
                        }
                    }
                ModuleLogger.i("File picker session observer installed: $className.$action")
            }
        }.onFailure {
            ModuleLogger.w("File picker session observer unavailable: $className (${it.javaClass.simpleName})")
        }
    }

    private fun hookSessionState(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer,
        className: String,
        eventName: String
    ) {
        runCatching {
            val owner = classLoader.loadClass(className)
            val method = owner.declaredMethods.firstOrNull { it.name == "getState" && it.parameterTypes.isEmpty() }
                ?: error("$className.getState() not found")
            framework.hook(method)
                .setId("dsh.hook.file-picker.session.$className.getState")
                .intercept { chain ->
                    val result = chain.proceed()
                    val receiver = chain.getThisObject()
                    val requestId = lookup(sessionRequests, receiver, remove = false)
                    val sessionId = System.identityHashCode(receiver)
                    val stateId = result?.let { System.identityHashCode(it) } ?: 0
                    if (shouldRecordState(sessionId, stateId)) {
                        events.recordSystemEvent(
                            eventName,
                            owner.name,
                            "getState",
                            "requestId=${requestId ?: "untracked"}" +
                                ";sessionId=$sessionId" +
                                ";stateType=${result?.javaClass?.name ?: "none"}" +
                                ";stateId=$stateId"
                        )
                    }
                    result
                }
            ModuleLogger.i("File picker session-state observer installed: $className")
        }.onFailure {
            ModuleLogger.w("File picker session-state observer unavailable: $className (${it.javaClass.simpleName})")
        }
    }

    private fun optionsSignature(options: Any?): String {
        if (options == null) return "none"
        val acceptedCount = (readField(options, "_acceptedTypes") as? Collection<*>)?.size ?: "unknown"
        val source = (readField(options, "_source") as? Enum<*>)?.name ?: "unknown"
        val maxFile = (readField(options, "_maximumFileBytes") as? Number)?.toDouble()
        val maxFiles = (readField(options, "_maximumFiles") as? Number)?.toDouble()
        val maxTotal = (readField(options, "_maximumTotalBytes") as? Number)?.toDouble()
        return "source=$source;acceptedTypeCount=$acceptedCount" +
            ";maxFileBytes=${maxFile ?: "unknown"}" +
            ";maxFiles=${maxFiles ?: "unknown"}" +
            ";maxTotalBytes=${maxTotal ?: "unknown"}"
    }

    /** Deduplicates repeated render-time getState() calls by session/observable identity. */
    private fun shouldRecordState(sessionId: Int, stateId: Int): Boolean {
        val previous = observedSessionStates.put(sessionId, stateId)
        if (observedSessionStates.size > MAX_TRACKED) {
            observedSessionStates.keys.firstOrNull { it != sessionId }?.let(observedSessionStates::remove)
        }
        return previous != stateId
    }

    private fun readField(instance: Any?, name: String): Any? {
        if (instance == null) return null
        val field = runCatching { instance.javaClass.getDeclaredField(name) }.getOrNull() ?: return null
        return runCatching {
            field.isAccessible = true
            field.get(instance)
        }.getOrNull()
    }

    private fun remember(map: MutableMap<Any, Long>, key: Any, value: Long) {
        synchronized(map) {
            if (map.size >= MAX_TRACKED && !map.containsKey(key)) {
                val iterator = map.keys.iterator()
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
            map[key] = value
        }
    }

    private fun lookup(map: MutableMap<Any, Long>, key: Any, remove: Boolean): Long? {
        synchronized(map) {
            return if (remove) map.remove(key) else map[key]
        }
    }

    private fun forget(map: MutableMap<Any, Long>, key: Any) {
        synchronized(map) { map.remove(key) }
    }
}
