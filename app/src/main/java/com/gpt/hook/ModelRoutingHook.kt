package com.gpt.hook

import android.content.Context
import android.os.Bundle
import com.gpt.hook.diagnostics.EventBuffer
import com.gpt.hook.diagnostics.ModuleLogger
import io.github.libxposed.api.XposedInterface
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** ChatGPT 1.2026.335 model picker observer and request model override. */
internal object ModelRoutingHook {
    private val installed = AtomicBoolean(false)
    private val polling = AtomicBoolean(false)
    private val route = AtomicReference(JSONObject().put("enabled", false))
    private val allowedSlugs = AtomicReference<Set<String>>(emptySet())
    private val poller = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "dsh-model-route-poll").apply { isDaemon = true }
    }

    @Volatile private var targetContext: Context? = null
    @Volatile private var pendingCatalog: JSONObject? = null
    @Volatile private var lastPublishedCatalog: String? = null

    fun install(framework: XposedInterface, classLoader: ClassLoader, events: EventBuffer) {
        if (!installed.compareAndSet(false, true)) return
        installPickerObserver(framework, classLoader, events)
        installRequestOverride(framework, classLoader, events)
    }

    fun startPolling(context: Context) {
        targetContext = context.applicationContext
        pendingCatalog?.let(::publishCatalog)
        if (polling.compareAndSet(false, true)) {
            poller.scheduleWithFixedDelay({ runCatching { refreshRoute() } }, 0L, 2L, TimeUnit.SECONDS)
        }
    }

    private fun installPickerObserver(framework: XposedInterface, classLoader: ClassLoader, events: EventBuffer) {
        runCatching<Unit> {
            val pickerState = classLoader.loadClass("Luzn0")
            val constructors = pickerState.declaredConstructors
            require(constructors.isNotEmpty()) { "model_picker_state_constructor_missing" }
            constructors.forEachIndexed { index, constructor ->
                constructor.isAccessible = true
                framework.hook(constructor).setId("dsh.hook.model-catalog.observe.$index").intercept { chain: XposedInterface.Chain ->
                    val result = chain.proceed()
                    runCatching {
                        val state = chain.getThisObject() ?: return@runCatching
                        captureCatalog(state, events)
                    }.onFailure {
                        ModuleLogger.w("model catalog observation failed: ${it.javaClass.simpleName}")
                    }
                    result
                }
            }
            ModuleLogger.i("native model picker state observer installed")
        }.onFailure { error: Throwable ->
            ModuleLogger.w("native model picker state hook unavailable: ${error.javaClass.simpleName}")
        }
    }

    private fun captureCatalog(state: Any, events: EventBuffer) {
        val selected = readField(state, "b")
        val rawOptions = readField(state, "c") as? Iterable<*>
        val options = JSONArray()
        val seen = LinkedHashSet<String>()
        rawOptions?.forEach { item ->
            val option = item?.let(::modelOption) ?: return@forEach
            val slug = option.optString("modelSlug")
            if (slug.isNotBlank() && seen.add(slug) && options.length() < 100) options.put(option)
        }
        val selectedSlug = selected?.let(::modelOption)?.optString("modelSlug").orEmpty()
        if (options.length() == 0) return

        val catalog = JSONObject()
            .put("schemaVersion", 1)
            .put("context", "Chat")
            .put("selectedModelSlug", selectedSlug)
            .put("options", options)
        pendingCatalog = catalog
        publishCatalog(catalog)
        events.recordSystemEvent(
            "builtin.model-catalog",
            state.javaClass.name,
            "<init>",
            "context=Chat; options=${options.length()}; selectedModel=${selectedSlug.take(100)}"
        )
    }

    private fun modelOption(value: Any): JSONObject? {
        val slug = invokeNoArg(value, "c") as? String ?: return null
        if (slug.isBlank() || slug.length > 160) return null
        val mode = invokeNoArg(value, "b")?.toString().orEmpty()
        val effort = invokeNoArg(value, "e")?.toString().orEmpty()
        val serviceTier = invokeNoArg(value, "d")?.toString().orEmpty()
        val version = invokeNoArg(value, "f")?.toString().orEmpty()
        return JSONObject()
            .put("modelSlug", slug)
            .put("mode", mode)
            .put("thinkingEffortSlug", effort)
            .put("serviceTierSlug", serviceTier)
            .put("versionId", version)
    }

    private fun publishCatalog(catalog: JSONObject) {
        val context = targetContext ?: return
        val raw = catalog.toString()
        if (raw == lastPublishedCatalog) return
        val extras = Bundle().apply { putString(ObservationProvider.KEY_MODEL_CATALOG, raw) }
        val accepted = runCatching {
            context.contentResolver.call(
                PROVIDER_URI,
                ObservationProvider.METHOD_TARGET_PUBLISH_MODEL_CATALOG,
                null,
                extras
            )?.getBoolean(ObservationProvider.KEY_ACCEPTED) == true
        }.getOrDefault(false)
        if (accepted) {
            lastPublishedCatalog = raw
            ModuleLogger.i("native model catalog published; options=${catalog.optJSONArray("options")?.length() ?: 0}")
        }
    }

    private fun installRequestOverride(framework: XposedInterface, classLoader: ClassLoader, events: EventBuffer) {
        runCatching<Unit> {
            val requestDto = classLoader.loadClass("Lfta1")
            val constructor = requestDto.declaredConstructors.firstOrNull { candidate ->
                val p = candidate.parameterTypes
                p.size == 6 &&
                    p[0] == String::class.java &&
                    p[1] == String::class.java &&
                    p[2].name == "Lw7h" &&
                    p[3] == String::class.java &&
                    p[4] == String::class.java &&
                    p[5] == String::class.java
            } ?: error("chat_model_override_constructor_missing")
            constructor.isAccessible = true

            framework.hook(constructor).setId("dsh.hook.model-route.request-override").intercept { chain: XposedInterface.Chain ->
                val args = Array(constructor.parameterCount) { index -> chain.getArg(index) }
                val contextName = args[2]?.toString().orEmpty()
                val selectedRoute = route.get()
                val slug = selectedRoute.optString("modelSlug")
                if (contextName == "Chat" &&
                    selectedRoute.optBoolean("enabled", false) &&
                    slug.isNotBlank() &&
                    slug in allowedSlugs.get()
                ) {
                    args[0] = slug
                    val effort = selectedRoute.optString("thinkingEffortSlug")
                    if (effort.isNotBlank()) args[3] = effort
                    events.recordSystemEvent(
                        "builtin.model-route.applied",
                        requestDto.name,
                        "<init>",
                        "context=Chat; modelSlug=${slug.take(100)}; thinkingEffort=${if (effort.isBlank()) "native" else effort.take(60)}"
                    )
                }
                chain.proceed(args)
            }
            ModuleLogger.i("native Chat request model override hook installed")
        }.onFailure { error: Throwable ->
            ModuleLogger.w("native Chat request model override hook unavailable: ${error.javaClass.simpleName}")
        }
    }

    private fun refreshRoute() {
        val context = targetContext ?: return
        val state = context.contentResolver.call(PROVIDER_URI, ObservationProvider.METHOD_TARGET_MODEL_ROUTE, null, null)
            ?: return
        val catalog = runCatching {
            JSONObject(state.getString(ObservationProvider.KEY_MODEL_CATALOG).orEmpty())
        }.getOrDefault(JSONObject())
        val options = catalog.optJSONArray("options") ?: JSONArray()
        val allowed = buildSet {
            for (index in 0 until options.length()) {
                val slug = options.optJSONObject(index)?.optString("modelSlug").orEmpty()
                if (slug.isNotBlank()) add(slug)
            }
        }
        allowedSlugs.set(allowed)

        val nextRoute = runCatching {
            JSONObject(state.getString(ObservationProvider.KEY_MODEL_ROUTE).orEmpty())
        }.getOrDefault(JSONObject().put("enabled", false))
        if (nextRoute.optBoolean("enabled", false) && nextRoute.optString("modelSlug") in allowed) {
            route.set(nextRoute)
        } else {
            route.set(JSONObject().put("enabled", false))
        }
    }

    private fun readField(instance: Any, name: String): Any? = runCatching {
        instance.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(instance)
    }.getOrNull()

    private fun invokeNoArg(instance: Any, name: String): Any? = runCatching {
        instance.javaClass.getDeclaredMethod(name).apply { isAccessible = true }.invoke(instance)
    }.getOrNull()

    private val PROVIDER_URI = android.net.Uri.parse("content://${ObservationProvider.AUTHORITY}")
}