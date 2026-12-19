package com.gpt.hook

import io.github.libxposed.api.XposedInterface
import com.gpt.hook.diagnostics.EventBuffer
import com.gpt.hook.diagnostics.ModuleLogger
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Read-only observers for ChatGPT's PendingAttachmentPreparationHandler
 * (DEX class Ljvu0; runtime binary name jvu0).
 *
 * Captures only object identities, collection sizes, primitive flags,
 * coroutine step labels, enum names and exception classes. Never serializes
 * URI, filename, attachment values, prompt text or arbitrary String args.
 */
internal object PendingAttachmentOverride {
    private const val MAX_TRACKED = 128

    private val operationSequence = AtomicLong()
    private val activeOperation = ThreadLocal<Long?>()
    private val coroutineOperations =
        Collections.synchronizedMap(IdentityHashMap<Any, Long>())

    fun install(framework: XposedInterface, classLoader: ClassLoader, events: EventBuffer) {
        hookConversationAttachmentFlow(framework, classLoader, events)
        hookPreparationMethods(framework, classLoader, events)
        hookCoroutineBoundaries(framework, classLoader, events)
        hookConversationCoordinatorContinuation(framework, classLoader, events)
    }

    /**
     * High-level Conversation attachment coordinator.
     * DEX: Ly0v.j1(K1o0, cn90, Continuation) calls Ljvu0.d at PC 0x1c0.
     */
    private fun hookConversationAttachmentFlow(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        runCatching {
            val owner = classLoader.loadClass("y0v")
            val modelType = classLoader.loadClass("k1o0")
            val sourceType = classLoader.loadClass("cn90")
            val continuationType = classLoader.loadClass("qiu")
            val method = owner.declaredMethods.firstOrNull {
                it.name == "j1" &&
                    it.parameterTypes.contentEquals(arrayOf(modelType, sourceType, continuationType)) &&
                    it.returnType == Any::class.java
            } ?: error("y0v.j1(k1o0,cn90,qiu) not found")
            framework.hook(method)
                .setId("dsh.hook.pending-attachment.conversation-coordinator")
                .intercept { chain ->
                    val previousOperation = activeOperation.get()
                    val operationId = previousOperation ?: operationSequence.incrementAndGet()
                    activeOperation.set(operationId)
                    val model = chain.getArg(0)
                    val source = chain.getArg(1) as? Enum<*>
                    val detail = "operationId=$operationId" +
                        ";modelId=${identity(model)}" +
                        ";modelListK0=${collectionSize(readField(model, "K0"))}" +
                        ";modelSetL0=${collectionSize(readField(model, "L0"))}" +
                        ";source=${source?.name ?: "unknown"}"
                    events.recordSystemEvent(
                        "builtin.pending-attachment-conversation-flow",
                        owner.name,
                        method.name,
                        "$detail;phase=enter"
                    )
                    try {
                        val result = chain.proceed()
                        events.recordSystemEvent(
                            "builtin.pending-attachment-conversation-flow",
                            owner.name,
                            method.name,
                            "$detail;phase=returned;resultType=${result?.javaClass?.name ?: "void"}"
                        )
                        result
                    } catch (failure: Throwable) {
                        events.recordSystemEvent(
                            "builtin.pending-attachment-conversation-flow",
                            owner.name,
                            method.name,
                            "$detail;phase=threw;errorClass=${failure.javaClass.name.take(120)}"
                        )
                        throw failure
                    } finally {
                        if (previousOperation == null) activeOperation.remove()
                        else activeOperation.set(previousOperation)
                    }
                }
            ModuleLogger.i("Pending attachment Conversation coordinator observer installed")
        }.onFailure {
            ModuleLogger.w("Pending attachment Conversation coordinator unavailable: ${it.javaClass.simpleName}")
        }
    }

    /**
     * The high-level j1 coroutine owns Ly0v (runtime y0v) rather than Ljvu0.
     * Its continuation carries the same operation ID across dispatcher resumes.
     */
    private fun hookConversationCoordinatorContinuation(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        runCatching {
            val owner = classLoader.loadClass("e0v")
            val parentType = classLoader.loadClass("y0v")
            val continuationType = classLoader.loadClass("qiu")
            val constructor = owner.declaredConstructors.firstOrNull {
                it.parameterTypes.contentEquals(arrayOf(parentType, continuationType))
            } ?: error("e0v.<init>(y0v,qiu) not found")
            framework.hook(constructor)
                .setId("dsh.hook.pending-attachment.coordinator-coroutine-create")
                .intercept { chain ->
                    val result = chain.proceed()
                    val continuation = chain.getThisObject()
                    val operationId = activeOperation.get()
                    if (continuation != null && operationId != null) {
                        remember(coroutineOperations, continuation, operationId)
                    }
                    events.recordSystemEvent(
                        "builtin.pending-attachment-conversation-coroutine",
                        owner.name,
                        "<init>",
                        "operationId=${operationId ?: "untracked"}" +
                            ";continuationId=${identity(continuation)}" +
                            ";parentId=${identity(readField(continuation, "u"))}"
                    )
                    result
                }

            val invokeSuspend = owner.declaredMethods.firstOrNull {
                it.name == "invokeSuspend" &&
                    it.parameterTypes.contentEquals(arrayOf(Any::class.java))
            } ?: error("e0v.invokeSuspend(Object) not found")
            framework.hook(invokeSuspend)
                .setId("dsh.hook.pending-attachment.coordinator-coroutine-resume")
                .intercept { chain ->
                    val continuation = chain.getThisObject()
                    val operationId = lookup(coroutineOperations, continuation)
                    val previousOperation = activeOperation.get()
                    if (operationId != null) activeOperation.set(operationId)
                    val label = readField(continuation, "v") as? Int ?: -1
                    val modelId = identity(readField(continuation, "n"))
                    val source = readField(continuation, "o") as? Enum<*>
                    val prefix = "operationId=${operationId ?: "untracked"}" +
                        ";continuationId=${identity(continuation)}" +
                        ";parentId=${identity(readField(continuation, "u"))}" +
                        ";label=$label;modelId=$modelId;source=${source?.name ?: "unknown"}"
                    events.recordSystemEvent(
                        "builtin.pending-attachment-conversation-coroutine",
                        owner.name,
                        "invokeSuspend",
                        "$prefix;phase=enter"
                    )
                    try {
                        val result = chain.proceed()
                        events.recordSystemEvent(
                            "builtin.pending-attachment-conversation-coroutine",
                            owner.name,
                            "invokeSuspend",
                            "$prefix;phase=returned;resultType=${result?.javaClass?.name ?: "void"}"
                        )
                        result
                    } catch (failure: Throwable) {
                        events.recordSystemEvent(
                            "builtin.pending-attachment-conversation-coroutine",
                            owner.name,
                            "invokeSuspend",
                            "$prefix;phase=threw;errorClass=${failure.javaClass.name.take(120)}"
                        )
                        throw failure
                    } finally {
                        if (previousOperation == null) activeOperation.remove()
                        else activeOperation.set(previousOperation)
                    }
                }
            ModuleLogger.i("Pending attachment Conversation coordinator coroutine observer installed")
        }.onFailure {
            ModuleLogger.w("Pending attachment Conversation coordinator coroutine unavailable: ${it.javaClass.simpleName}")
        }
    }

    private fun hookPreparationMethods(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        runCatching {
            val owner = classLoader.loadClass("jvu0")
            val modelType = classLoader.loadClass("k1o0")
            val continuationType = classLoader.loadClass("qiu")
            val firstUploadArgType = classLoader.loadClass("jku")
            val secondUploadArgType = classLoader.loadClass("cn90")
            val resultContainerType = classLoader.loadClass("o2e1")

            val methods = listOf(
                owner.declaredMethods.firstOrNull {
                    it.name == "e" && it.parameterTypes.contentEquals(
                        arrayOf(
                            modelType, List::class.java, List::class.java,
                            String::class.java, Int::class.javaPrimitiveType!!,
                            Boolean::class.javaPrimitiveType!!, continuationType
                        )
                    )
                } to "e",
                owner.declaredMethods.firstOrNull {
                    it.name == "f" && it.parameterTypes.contentEquals(
                        arrayOf(
                            modelType, List::class.java,
                            Boolean::class.javaPrimitiveType!!, continuationType
                        )
                    )
                } to "f",
                owner.declaredMethods.firstOrNull {
                    it.name == "h" && it.parameterTypes.contentEquals(
                        arrayOf(modelType, continuationType)
                    )
                } to "h",
                owner.declaredMethods.firstOrNull {
                    it.name == "d" && it.parameterTypes.contentEquals(
                        arrayOf(firstUploadArgType, secondUploadArgType, continuationType)
                    )
                } to "d",
                owner.declaredMethods.firstOrNull {
                    it.name == "b" && it.parameterTypes.contentEquals(
                        arrayOf(String::class.java, resultContainerType, continuationType)
                    )
                } to "b"
            )

            methods.forEach { (method, methodName) ->
                if (method == null) {
                    ModuleLogger.w("Pending attachment method unavailable: jvu0.$methodName")
                    return@forEach
                }
                framework.hook(method)
                    .setId("dsh.hook.pending-attachment.$methodName")
                    .intercept { chain ->
                        val args = chain.getArgs()
                        val previousOperation = activeOperation.get()
                        val operationId = previousOperation ?: operationSequence.incrementAndGet()
                        activeOperation.set(operationId)
                        val detail = buildString {
                            append("operationId=").append(operationId)
                            when (methodName) {
                                "e", "f", "h" -> {
                                    val model = args.getOrNull(0)
                                    append(";modelId=").append(identity(model))
                                    append(";modelListK0=").append(collectionSize(readField(model, "K0")))
                                    append(";modelSetL0=").append(collectionSize(readField(model, "L0")))
                                    if (methodName == "e") {
                                        append(";inputList1=").append(collectionSize(args.getOrNull(1)))
                                        append(";inputList2=").append(collectionSize(args.getOrNull(2)))
                                        append(";modeInt=").append(args.getOrNull(4) as? Int ?: -1)
                                        append(";flag=").append(args.getOrNull(5) as? Boolean ?: false)
                                    } else if (methodName == "f") {
                                        append(";inputList=").append(collectionSize(args.getOrNull(1)))
                                        append(";flag=").append(args.getOrNull(2) as? Boolean ?: false)
                                    }
                                }
                                "d" -> {
                                    append(";fileRequestId=").append(identity(args.getOrNull(0)))
                                    append(";fileRequestType=").append(args.getOrNull(0)?.javaClass?.name ?: "none")
                                    append(";flowId=").append(identity(args.getOrNull(1)))
                                    append(";flowType=").append(args.getOrNull(1)?.javaClass?.name ?: "none")
                                }
                                "b" -> {
                                    val resultContainer = args.getOrNull(1)
                                    val failure = readField(resultContainer, "b") as? Throwable
                                    append(";resultContainerId=").append(identity(resultContainer))
                                    append(";failureClass=").append(failure?.javaClass?.name ?: "none")
                                    append(";stringArgument=omitted")
                                }
                            }
                        }
                        events.recordSystemEvent(
                            "builtin.pending-attachment-preparation",
                            owner.name,
                            methodName,
                            "$detail;phase=enter"
                        )
                        try {
                            val result = chain.proceed()
                            events.recordSystemEvent(
                                "builtin.pending-attachment-preparation",
                                owner.name,
                                methodName,
                                "$detail;phase=returned" +
                                    ";resultType=${result?.javaClass?.name ?: "void"}"
                            )
                            result
                        } catch (failure: Throwable) {
                            events.recordSystemEvent(
                                "builtin.pending-attachment-preparation",
                                owner.name,
                                methodName,
                                "$detail;phase=threw;errorClass=${failure.javaClass.name.take(120)}"
                            )
                            throw failure
                        } finally {
                            if (previousOperation == null) activeOperation.remove()
                            else activeOperation.set(previousOperation)
                        }
                    }
                ModuleLogger.i("Pending attachment preparation observer installed: jvu0.$methodName")
            }

            hookRestorePermissionSet(framework, owner, events)
            hookUploadStepStatus(framework, owner, classLoader, events)
        }.onFailure {
            ModuleLogger.w("Pending attachment preparation observers unavailable: ${it.javaClass.simpleName}")
        }
    }

    private fun hookRestorePermissionSet(
        framework: XposedInterface,
        owner: Class<*>,
        events: EventBuffer
    ) {
        runCatching {
            val method = owner.declaredMethods.firstOrNull {
                it.name == "g" &&
                    it.parameterTypes.contentEquals(arrayOf(String::class.java, Set::class.java)) &&
                    it.returnType == Void.TYPE
            } ?: error("jvu0.g(String,Set) not found")
            framework.hook(method)
                .setId("dsh.hook.pending-attachment.restore-permissions")
                .intercept { chain ->
                    val permissionCount = collectionSize(chain.getArg(1))
                    val operationId = activeOperation.get()
                    val detail = "operationId=${operationId ?: "untracked"};permissionSetCount=$permissionCount;stringArgument=omitted"
                    events.recordSystemEvent(
                        "builtin.pending-attachment-restore",
                        owner.name,
                        method.name,
                        "$detail;phase=enter"
                    )
                    try {
                        val result = chain.proceed()
                        events.recordSystemEvent(
                            "builtin.pending-attachment-restore",
                            owner.name,
                            method.name,
                            "$detail;phase=returned"
                        )
                        result
                    } catch (failure: Throwable) {
                        events.recordSystemEvent(
                            "builtin.pending-attachment-restore",
                            owner.name,
                            method.name,
                            "$detail;phase=threw;errorClass=${failure.javaClass.name.take(120)}"
                        )
                        throw failure
                    }
                }
            ModuleLogger.i("Pending attachment permission-restore observer installed")
        }.onFailure {
            ModuleLogger.w("Pending attachment permission-restore observer unavailable: ${it.javaClass.simpleName}")
        }
    }

    private fun hookUploadStepStatus(
        framework: XposedInterface,
        owner: Class<*>,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        runCatching {
            val statusType = classLoader.loadClass(
                "com.openai.protobuf_analytics_events.v1.ChatgptFileUploadStepStatus"
            )
            val method = owner.declaredMethods.firstOrNull {
                it.name == "i" &&
                    it.parameterTypes.contentEquals(
                        arrayOf(
                            String::class.java,
                            Int::class.javaPrimitiveType!!,
                            statusType,
                            Throwable::class.java
                        )
                    ) && it.returnType == Void.TYPE
            } ?: error("jvu0.i(String,int,ChatgptFileUploadStepStatus,Throwable) not found")
            framework.hook(method)
                .setId("dsh.hook.pending-attachment.upload-step-status")
                .intercept { chain ->
                    val step = chain.getArg(1) as? Int ?: -1
                    val status = chain.getArg(2) as? Enum<*>
                    val error = chain.getArg(3) as? Throwable
                    events.recordSystemEvent(
                        "builtin.pending-attachment-upload-step",
                        owner.name,
                        method.name,
                        "operationId=${activeOperation.get() ?: "untracked"};step=$step;status=${status?.name ?: "unknown"}" +
                            ";errorClass=${error?.javaClass?.name ?: "none"};stringArgument=omitted"
                    )
                    chain.proceed()
                }
            ModuleLogger.i("Pending attachment upload-step observer installed")
        }.onFailure {
            ModuleLogger.w("Pending attachment upload-step observer unavailable: ${it.javaClass.simpleName}")
        }
    }

    private fun hookCoroutineBoundaries(
        framework: XposedInterface,
        classLoader: ClassLoader,
        events: EventBuffer
    ) {
        val continuationType = runCatching { classLoader.loadClass("qiu") }.getOrNull()
            ?: return
        listOf(
            Triple("yuu0", "u", "v"),
            Triple("evu0", "s", "t"),
            Triple("ivu0", "s", "t"),
            Triple("xuu0", "q", "r"),
            Triple("wuu0", "o", "p")
        ).forEach { (className, parentField, labelField) ->
            runCatching {
                val owner = classLoader.loadClass(className)
                val constructor = owner.declaredConstructors.firstOrNull {
                    it.parameterTypes.contentEquals(
                        arrayOf(classLoader.loadClass("jvu0"), continuationType)
                    )
                } ?: error("$className.<init>(jvu0,qiu) not found")
                framework.hook(constructor)
                    .setId("dsh.hook.pending-attachment.coroutine-create.$className")
                    .intercept { chain ->
                        val result = chain.proceed()
                        val continuation = chain.getThisObject()
                        val operationId = activeOperation.get()
                        if (continuation != null && operationId != null) {
                            remember(coroutineOperations, continuation, operationId)
                        }
                        events.recordSystemEvent(
                            "builtin.pending-attachment-coroutine",
                            owner.name,
                            "<init>",
                            "operationId=${operationId ?: "untracked"}" +
                                ";continuationId=${identity(continuation)}" +
                                ";parentId=${identity(readField(continuation, parentField))}"
                        )
                        result
                    }

                val invokeSuspend = owner.declaredMethods.firstOrNull {
                    it.name == "invokeSuspend" &&
                        it.parameterTypes.contentEquals(arrayOf(Any::class.java))
                } ?: error("$className.invokeSuspend(Object) not found")
                framework.hook(invokeSuspend)
                    .setId("dsh.hook.pending-attachment.coroutine-resume.$className")
                    .intercept { chain ->
                        val continuation = chain.getThisObject()
                        val operationId = lookup(coroutineOperations, continuation)
                        val previousOperation = activeOperation.get()
                        if (operationId != null) activeOperation.set(operationId)
                        val label = readField(continuation, labelField) as? Int ?: -1
                        val modelId = identity(readField(continuation, "n"))
                        val input = chain.getArg(0)
                        val prefix = "operationId=${operationId ?: "untracked"}" +
                            ";continuationId=${identity(continuation)}" +
                            ";parentId=${identity(readField(continuation, parentField))}" +
                            ";label=$label;modelId=$modelId" +
                            ";resumeValueType=${input?.javaClass?.name ?: "none"}"
                        events.recordSystemEvent(
                            "builtin.pending-attachment-coroutine",
                            owner.name,
                            "invokeSuspend",
                            "$prefix;phase=enter"
                        )
                        try {
                            val result = chain.proceed()
                            events.recordSystemEvent(
                                "builtin.pending-attachment-coroutine",
                                owner.name,
                                "invokeSuspend",
                                "$prefix;phase=returned;resultType=${result?.javaClass?.name ?: "void"}"
                            )
                            result
                        } catch (failure: Throwable) {
                            events.recordSystemEvent(
                                "builtin.pending-attachment-coroutine",
                                owner.name,
                                "invokeSuspend",
                                "$prefix;phase=threw;errorClass=${failure.javaClass.name.take(120)}"
                            )
                            throw failure
                        } finally {
                            if (previousOperation == null) activeOperation.remove()
                            else activeOperation.set(previousOperation)
                        }
                    }
                ModuleLogger.i("Pending attachment coroutine observer installed: $className")
            }.onFailure {
                ModuleLogger.w("Pending attachment coroutine observer unavailable: $className (${it.javaClass.simpleName})")
            }
        }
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

    private fun lookup(map: MutableMap<Any, Long>, key: Any?): Long? {
        if (key == null) return null
        synchronized(map) { return map[key] }
    }

    private fun readField(instance: Any?, name: String): Any? {
        if (instance == null) return null
        val field = runCatching { instance.javaClass.getDeclaredField(name) }.getOrNull() ?: return null
        return runCatching {
            field.isAccessible = true
            field.get(instance)
        }.getOrNull()
    }

    private fun collectionSize(value: Any?): Int = when (value) {
        is Collection<*> -> value.size
        is Map<*, *> -> value.size
        else -> -1
    }

    private fun identity(value: Any?): Int = value?.let { System.identityHashCode(it) } ?: 0
}
