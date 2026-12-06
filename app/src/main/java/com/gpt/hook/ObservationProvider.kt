package com.gpt.hook

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import com.gpt.hook.diagnostics.DiscoveryTask
import com.gpt.hook.diagnostics.DiscoveryTaskStatus
import com.gpt.hook.diagnostics.HookConfigParser
import org.json.JSONObject

/**
 * Narrow Binder IPC boundary.
 *
 * ChatGPT may publish bounded metadata observations, fetch its own declarative runtime
 * config, and claim/complete leased discovery jobs. The paired DSH host may manage rules
 * and jobs. The DSH bridge token is never accepted here or forwarded into the target app.
 */
class ObservationProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    @Synchronized
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = requireNotNull(context)
        val uid = Binder.getCallingUid()
        val prefs = ctx.getSharedPreferences(PREFS, 0)
        return when (method) {
            METHOD_PUBLISH -> {
                enforceTargetCaller(uid)
                val json = extras?.getString(KEY_REPORT).orEmpty()
                require(json.toByteArray(Charsets.UTF_8).size <= MAX_REPORT_BYTES) { "Report exceeds size limit" }
                val root = JSONObject(json)
                require(root.optInt("schemaVersion") == 1 &&
                    root.optString("kind") == "dsh-hook-observations" &&
                    root.optJSONArray("events") != null) { "Invalid observation report" }
                val now = System.currentTimeMillis()
                val saved = prefs.edit().putString(KEY_REPORT, json).putLong(KEY_UPDATED, now).commit()
                Bundle().apply { putBoolean(KEY_ACCEPTED, saved); putLong(KEY_UPDATED, now) }
            }
            METHOD_READ -> {
                enforceModuleCaller(uid)
                Bundle().apply {
                    putString(KEY_REPORT, prefs.getString(KEY_REPORT, EMPTY_REPORT))
                    putLong(KEY_UPDATED, prefs.getLong(KEY_UPDATED, 0L))
                }
            }
            METHOD_CLEAR -> {
                enforceModuleCaller(uid)
                prefs.edit().remove(KEY_REPORT).remove(KEY_UPDATED).commit()
                Bundle().apply { putBoolean(KEY_ACCEPTED, true) }
            }
            METHOD_API_SNAPSHOT -> {
                enforceModuleCaller(uid)
                Bundle().apply {
                    putString(KEY_REPORT, prefs.getString(KEY_REPORT, EMPTY_REPORT))
                    putString(KEY_CONFIG, prefs.getString(KEY_CONFIG, EMPTY_CONFIG))
                    putBoolean(KEY_ENABLED, prefs.getBoolean(KEY_ENABLED, true))
                    putLong(KEY_CONFIG_UPDATED, prefs.getLong(KEY_CONFIG_UPDATED, 0L))
                    putLong(KEY_UPDATED, prefs.getLong(KEY_UPDATED, 0L))
                    putString(KEY_DISCOVERY_TASK, prefs.getString(KEY_DISCOVERY_TASK, null))
                    putString(KEY_DISCOVERY_RESULT, prefs.getString(KEY_DISCOVERY_RESULT, null))
                    putString(KEY_STARTUP_DISCOVERY, prefs.getString(KEY_STARTUP_DISCOVERY, null))
                    putLong(KEY_STARTUP_DISCOVERY_UPDATED, prefs.getLong(KEY_STARTUP_DISCOVERY_UPDATED, 0L))
                    putString(KEY_MODEL_CATALOG, prefs.getString(KEY_MODEL_CATALOG, EMPTY_MODEL_CATALOG))
                    putLong(KEY_MODEL_CATALOG_UPDATED, prefs.getLong(KEY_MODEL_CATALOG_UPDATED, 0L))
                    putString(KEY_MODEL_ROUTE, prefs.getString(KEY_MODEL_ROUTE, EMPTY_MODEL_ROUTE))
                }
            }
            METHOD_API_SET_CONFIG -> {
                enforceModuleCaller(uid)
                val json = extras?.getString(KEY_CONFIG).orEmpty()
                require(json.toByteArray(Charsets.UTF_8).size <= MAX_REPORT_BYTES) { "Configuration exceeds size limit" }
                HookConfigParser.parse(json)
                val now = System.currentTimeMillis()
                val saved = prefs.edit().putString(KEY_CONFIG, json).putLong(KEY_CONFIG_UPDATED, now).commit()
                Bundle().apply { putBoolean(KEY_ACCEPTED, saved); putLong(KEY_CONFIG_UPDATED, now) }
            }
            METHOD_API_SET_ENABLED -> {
                enforceModuleCaller(uid)
                val enabled = extras?.getBoolean(KEY_ENABLED)
                    ?: throw IllegalArgumentException("enabled is required")
                val saved = prefs.edit()
                    .putBoolean(KEY_ENABLED, enabled)
                    .putLong(KEY_CONFIG_UPDATED, System.currentTimeMillis())
                    .commit()
                Bundle().apply { putBoolean(KEY_ACCEPTED, saved) }
            }
            METHOD_HOST_SNAPSHOT -> {
                enforceDshHostCaller(uid)
                Bundle().apply {
                    putString(KEY_REPORT, prefs.getString(KEY_REPORT, EMPTY_REPORT))
                    putString(KEY_CONFIG, prefs.getString(KEY_CONFIG, EMPTY_CONFIG))
                    putBoolean(KEY_ENABLED, prefs.getBoolean(KEY_ENABLED, true))
                    putLong(KEY_UPDATED, prefs.getLong(KEY_UPDATED, 0L))
                    putLong(KEY_CONFIG_UPDATED, prefs.getLong(KEY_CONFIG_UPDATED, 0L))
                    putString(KEY_DISCOVERY_TASK, prefs.getString(KEY_DISCOVERY_TASK, null))
                    putString(KEY_DISCOVERY_RESULT, prefs.getString(KEY_DISCOVERY_RESULT, null))
                    putString(KEY_STARTUP_DISCOVERY, prefs.getString(KEY_STARTUP_DISCOVERY, null))
                    putLong(KEY_STARTUP_DISCOVERY_UPDATED, prefs.getLong(KEY_STARTUP_DISCOVERY_UPDATED, 0L))
                    putString(KEY_MODEL_CATALOG, prefs.getString(KEY_MODEL_CATALOG, EMPTY_MODEL_CATALOG))
                    putLong(KEY_MODEL_CATALOG_UPDATED, prefs.getLong(KEY_MODEL_CATALOG_UPDATED, 0L))
                    putString(KEY_MODEL_ROUTE, prefs.getString(KEY_MODEL_ROUTE, EMPTY_MODEL_ROUTE))
                }
            }
            METHOD_HOST_SET_CONFIG -> {
                enforceDshHostCaller(uid)
                val json = extras?.getString(KEY_CONFIG).orEmpty()
                require(json.toByteArray(Charsets.UTF_8).size <= MAX_REPORT_BYTES) { "Configuration exceeds size limit" }
                HookConfigParser.parse(json)
                val now = System.currentTimeMillis()
                val saved = prefs.edit().putString(KEY_CONFIG, json).putLong(KEY_CONFIG_UPDATED, now).commit()
                Bundle().apply { putBoolean(KEY_ACCEPTED, saved); putLong(KEY_CONFIG_UPDATED, now) }
            }
            METHOD_HOST_SET_ENABLED -> {
                enforceDshHostCaller(uid)
                val enabled = extras?.getBoolean(KEY_ENABLED)
                    ?: throw IllegalArgumentException("enabled is required")
                val saved = prefs.edit()
                    .putBoolean(KEY_ENABLED, enabled)
                    .putLong(KEY_CONFIG_UPDATED, System.currentTimeMillis())
                    .commit()
                Bundle().apply { putBoolean(KEY_ACCEPTED, saved) }
            }
            METHOD_TARGET_CONFIG -> {
                enforceTargetCaller(uid)
                Bundle().apply {
                    putString(KEY_CONFIG, prefs.getString(KEY_CONFIG, EMPTY_CONFIG))
                    putBoolean(KEY_ENABLED, prefs.getBoolean(KEY_ENABLED, true))
                    putLong(KEY_CONFIG_UPDATED, prefs.getLong(KEY_CONFIG_UPDATED, 0L))
                }
            }
            METHOD_TARGET_PUBLISH_MODEL_CATALOG -> {
                enforceTargetCaller(uid)
                val raw = extras?.getString(KEY_MODEL_CATALOG).orEmpty()
                require(raw.toByteArray(Charsets.UTF_8).size <= MAX_MODEL_CATALOG_BYTES) { "Model catalog exceeds size limit" }
                val incoming = JSONObject(raw)
                require(incoming.optInt("schemaVersion") == 1 && incoming.optString("context") == "Chat") {
                    "Invalid model catalog context or schema"
                }
                val sourceOptions = incoming.optJSONArray("options") ?: throw IllegalArgumentException("Model catalog options are required")
                require(sourceOptions.length() in 1..MAX_MODEL_OPTIONS) { "Invalid model catalog option count" }
                val cleanOptions = org.json.JSONArray()
                val seenSlugs = HashSet<String>()
                for (index in 0 until sourceOptions.length()) {
                    val option = sourceOptions.optJSONObject(index) ?: continue
                    val slug = option.optString("modelSlug").trim()
                    if (slug.isBlank() || slug.length > 160 || !seenSlugs.add(slug)) continue
                    cleanOptions.put(JSONObject()
                        .put("modelSlug", slug)
                        .put("mode", option.optString("mode").take(32))
                        .put("thinkingEffortSlug", option.optString("thinkingEffortSlug").take(64))
                        .put("serviceTierSlug", option.optString("serviceTierSlug").take(64))
                        .put("versionId", option.optString("versionId").take(100)))
                }
                require(cleanOptions.length() > 0) { "No valid model slugs were found" }
                val catalog = JSONObject()
                    .put("schemaVersion", 1)
                    .put("context", "Chat")
                    .put("selectedModelSlug", incoming.optString("selectedModelSlug").take(160))
                    .put("options", cleanOptions)
                val now = System.currentTimeMillis()
                val currentRoute = JSONObject(prefs.getString(KEY_MODEL_ROUTE, EMPTY_MODEL_ROUTE).orEmpty())
                val routeStillAvailable = (0 until cleanOptions.length()).any {
                    cleanOptions.optJSONObject(it)?.optString("modelSlug") == currentRoute.optString("modelSlug")
                }
                val editor = prefs.edit()
                    .putString(KEY_MODEL_CATALOG, catalog.toString())
                    .putLong(KEY_MODEL_CATALOG_UPDATED, now)
                if (currentRoute.optBoolean("enabled", false) && !routeStillAvailable) {
                    editor.putString(KEY_MODEL_ROUTE, JSONObject().put("enabled", false).put("updatedAtMs", now).toString())
                }
                val saved = editor.commit()
                Bundle().apply { putBoolean(KEY_ACCEPTED, saved); putLong(KEY_MODEL_CATALOG_UPDATED, now) }
            }
            METHOD_TARGET_MODEL_ROUTE -> {
                enforceTargetCaller(uid)
                Bundle().apply {
                    putString(KEY_MODEL_CATALOG, prefs.getString(KEY_MODEL_CATALOG, EMPTY_MODEL_CATALOG))
                    putString(KEY_MODEL_ROUTE, prefs.getString(KEY_MODEL_ROUTE, EMPTY_MODEL_ROUTE))
                }
            }
            METHOD_API_SET_MODEL_ROUTE -> {
                enforceModuleCaller(uid)
                val raw = extras?.getString(KEY_MODEL_ROUTE).orEmpty()
                require(raw.toByteArray(Charsets.UTF_8).size <= MAX_MODEL_ROUTE_BYTES) { "Model route exceeds size limit" }
                val incoming = JSONObject(raw)
                val enabled = incoming.optBoolean("enabled", false)
                val slug = incoming.optString("modelSlug").trim()
                val catalog = JSONObject(prefs.getString(KEY_MODEL_CATALOG, EMPTY_MODEL_CATALOG).orEmpty())
                val options = catalog.optJSONArray("options") ?: org.json.JSONArray()
                if (enabled) {
                    require(incoming.optString("context", "Chat") == "Chat") { "Only Chat context routing is supported" }
                    require(slug.isNotBlank() && slug.length <= 160) { "A valid modelSlug is required" }
                    val matching = (0 until options.length()).mapNotNull { options.optJSONObject(it) }
                        .firstOrNull { it.optString("modelSlug") == slug }
                    require(matching != null) { "Model is not present in the account's observed ChatGPT model catalog" }
                    val effort = incoming.optString("thinkingEffortSlug").trim()
                    if (effort.isNotBlank()) {
                        require(matching.optString("thinkingEffortSlug") == effort) { "Thinking effort is not available for this model selection" }
                    }
                }
                val route = JSONObject()
                    .put("enabled", enabled)
                    .put("context", "Chat")
                    .put("modelSlug", if (enabled) slug else "")
                    .put("thinkingEffortSlug", if (enabled) incoming.optString("thinkingEffortSlug").take(64) else "")
                    .put("updatedAtMs", System.currentTimeMillis())
                val saved = prefs.edit().putString(KEY_MODEL_ROUTE, route.toString()).commit()
                Bundle().apply { putBoolean(KEY_ACCEPTED, saved); putString(KEY_MODEL_ROUTE, route.toString()) }
            }
            METHOD_TARGET_PUBLISH_STARTUP_DISCOVERY -> {
                enforceTargetCaller(uid)
                val raw = extras?.getString(KEY_STARTUP_DISCOVERY).orEmpty()
                require(raw.toByteArray(Charsets.UTF_8).size <= MAX_STARTUP_DISCOVERY_BYTES) {
                    "Startup discovery result exceeds size limit"
                }
                val result = JSONObject(raw)
                require(result.optBoolean("ok", false) && result.optJSONArray("classes") != null) {
                    "Invalid startup discovery result"
                }
                val now = System.currentTimeMillis()
                val saved = prefs.edit()
                    .putString(KEY_STARTUP_DISCOVERY, raw)
                    .putLong(KEY_STARTUP_DISCOVERY_UPDATED, now)
                    .commit()
                Bundle().apply {
                    putBoolean(KEY_ACCEPTED, saved)
                    putLong(KEY_STARTUP_DISCOVERY_UPDATED, now)
                }
            }
            METHOD_HOST_DISCOVER -> {
                enforceModuleOrDshHostCaller(uid)
                val raw = extras?.getString(KEY_DISCOVERY_REQUEST).orEmpty()
                require(raw.toByteArray(Charsets.UTF_8).size <= MAX_DISCOVERY_REQUEST_BYTES) {
                    "Discovery request exceeds size limit"
                }
                val request = JSONObject(raw)
                val requestId = request.optString("requestId")
                require(requestId.matches(REQUEST_ID_PATTERN)) { "Invalid discovery request ID" }
                val prefix = request.optString("prefix", DEFAULT_PREFIX)
                require(prefix.startsWith(DEFAULT_PREFIX) && prefix.length <= 180) { "Invalid discovery prefix" }
                val className = request.optString("className", "")
                require(className.isEmpty() || (className.startsWith(DEFAULT_PREFIX) && className.length <= 240)) {
                    "Invalid discovery class name"
                }
                val limit = request.optInt("limit", 100)
                val cursor = request.optInt("cursor", 0)
                require(limit in 1..MAX_DISCOVERY_RECORDS && cursor >= 0) { "Invalid discovery page bounds" }

                val now = System.currentTimeMillis()
                val existingTask = prefs.getString(KEY_DISCOVERY_TASK, null)?.let(::decodeTask)
                require(existingTask == null || existingTask.status.terminal) {
                    "A discovery request is already queued or running"
                }
                val lastSubmittedAt = prefs.getLong(KEY_DISCOVERY_SUBMITTED_AT, 0L)
                require(now - lastSubmittedAt >= DISCOVERY_SUBMIT_INTERVAL_MS) {
                    "Discovery request rate limit exceeded"
                }
                val task = DiscoveryTask.queued(requestId, now)
                val payload = JSONObject()
                    .put("requestId", requestId)
                    .put("prefix", prefix)
                    .put("className", if (className.isEmpty()) JSONObject.NULL else className)
                    .put("limit", limit)
                    .put("cursor", cursor)
                    .toString()
                val saved = prefs.edit()
                    .putString(KEY_DISCOVERY_REQUEST, payload)
                    .putString(KEY_DISCOVERY_TASK, encodeTask(task))
                    .putLong(KEY_DISCOVERY_SUBMITTED_AT, now)
                    .remove(KEY_DISCOVERY_RESULT)
                    .commit()
                Bundle().apply {
                    putBoolean(KEY_ACCEPTED, saved)
                    putString(KEY_DISCOVERY_TASK, encodeTask(task))
                }
            }
            METHOD_TARGET_DISCOVERY_POLL -> {
                enforceTargetCaller(uid)
                val current = prefs.getString(KEY_DISCOVERY_TASK, null)?.let(::decodeTask)
                    ?: return Bundle()
                val claimed = current.claim(System.currentTimeMillis(), DISCOVERY_LEASE_MS)
                if (claimed == current) return Bundle()
                val claimSaved = prefs.edit().putString(KEY_DISCOVERY_TASK, encodeTask(claimed)).commit()
                if (!claimSaved) return Bundle()
                if (claimed.status != DiscoveryTaskStatus.RUNNING) return Bundle().apply {
                    putString(KEY_DISCOVERY_TASK, encodeTask(claimed))
                }
                Bundle().apply {
                    putString(KEY_DISCOVERY_REQUEST, prefs.getString(KEY_DISCOVERY_REQUEST, null))
                    putString(KEY_DISCOVERY_TASK, encodeTask(claimed))
                    putLong(KEY_DISCOVERY_REVISION, claimed.revision)
                }
            }
            METHOD_TARGET_DISCOVERY_RESULT -> {
                enforceTargetCaller(uid)
                val requestId = extras?.getString(KEY_DISCOVERY_ID).orEmpty()
                val revision = extras?.getLong(KEY_DISCOVERY_REVISION, -1L) ?: -1L
                val resultRaw = extras?.getString(KEY_DISCOVERY_RESULT).orEmpty()
                require(resultRaw.toByteArray(Charsets.UTF_8).size <= MAX_REPORT_BYTES) {
                    "Discovery result exceeds size limit"
                }
                val result = JSONObject(resultRaw)
                val current = prefs.getString(KEY_DISCOVERY_TASK, null)?.let(::decodeTask)
                    ?: throw IllegalStateException("Discovery task is unavailable")
                require(current.requestId == requestId && current.revision == revision &&
                    current.status == DiscoveryTaskStatus.RUNNING) { "Stale discovery worker result" }
                val succeeded = result.optBoolean("ok", false)
                val error = result.optString("error", "discovery_failed")
                val retryable = !succeeded && error in RETRYABLE_DISCOVERY_ERRORS
                val finished = current.finish(
                    System.currentTimeMillis(),
                    succeeded,
                    if (succeeded) null else error,
                    retryable
                ) ?: throw IllegalStateException("Discovery lease expired before completion")
                val now = System.currentTimeMillis()
                val resultEnvelope = JSONObject()
                    .put("requestId", requestId)
                    .put("result", result)
                    .put("completedAt", now)
                    .toString()
                val saved = prefs.edit()
                    .putString(KEY_DISCOVERY_TASK, encodeTask(finished))
                    .putString(KEY_DISCOVERY_RESULT, resultEnvelope)
                    .commit()
                Bundle().apply {
                    putBoolean(KEY_ACCEPTED, saved)
                    putString(KEY_DISCOVERY_TASK, encodeTask(finished))
                }
            }
            METHOD_HOST_DISCOVERY_RESULT -> {
                enforceModuleOrDshHostCaller(uid)
                val requestId = extras?.getString(KEY_DISCOVERY_ID).orEmpty()
                val task = prefs.getString(KEY_DISCOVERY_TASK, null)?.let(::decodeTask) ?: return Bundle()
                if (task.requestId != requestId) return Bundle()
                Bundle().apply {
                    putString(KEY_DISCOVERY_TASK, encodeTask(task))
                    putString(KEY_DISCOVERY_RESULT, prefs.getString(KEY_DISCOVERY_RESULT, null))
                }
            }
            METHOD_HOST_DISCOVERY_CANCEL -> {
                enforceModuleOrDshHostCaller(uid)
                val requestId = extras?.getString(KEY_DISCOVERY_ID).orEmpty()
                val task = prefs.getString(KEY_DISCOVERY_TASK, null)?.let(::decodeTask)
                    ?: throw IllegalStateException("Discovery task is unavailable")
                if (task.requestId != requestId) throw IllegalStateException("Discovery task is no longer current")
                val cancelled = task.cancel(System.currentTimeMillis())
                val saved = prefs.edit().putString(KEY_DISCOVERY_TASK, encodeTask(cancelled)).commit()
                Bundle().apply { putBoolean(KEY_ACCEPTED, saved); putString(KEY_DISCOVERY_TASK, encodeTask(cancelled)) }
            }
            else -> throw IllegalArgumentException("Unknown provider method")
        }
    }

    private fun encodeTask(task: DiscoveryTask): String = JSONObject()
        .put("requestId", task.requestId)
        .put("status", task.status.name)
        .put("attempt", task.attempt)
        .put("revision", task.revision)
        .put("createdAtMs", task.createdAtMs)
        .put("updatedAtMs", task.updatedAtMs)
        .put("leaseUntilMs", task.leaseUntilMs)
        .put("expiresAtMs", task.expiresAtMs)
        .put("errorCode", task.errorCode ?: JSONObject.NULL)
        .toString()

    private fun decodeTask(raw: String): DiscoveryTask {
        val json = JSONObject(raw)
        return DiscoveryTask(
            requestId = json.getString("requestId"),
            status = DiscoveryTaskStatus.valueOf(json.getString("status")),
            attempt = json.getInt("attempt"),
            revision = json.getLong("revision"),
            createdAtMs = json.getLong("createdAtMs"),
            updatedAtMs = json.getLong("updatedAtMs"),
            leaseUntilMs = json.getLong("leaseUntilMs"),
            expiresAtMs = json.getLong("expiresAtMs"),
            errorCode = json.optString("errorCode").takeIf { it.isNotBlank() && it != "null" }
        )
    }

    private fun enforceTargetCaller(uid: Int) {
        val packages = requireNotNull(context).packageManager.getPackagesForUid(uid)?.toSet().orEmpty()
        if (TARGET_PACKAGE !in packages) throw SecurityException("Only the configured target app may call this method")
    }

    private fun enforceModuleCaller(uid: Int) {
        if (uid != requireNotNull(context).applicationInfo.uid) {
            throw SecurityException("Only the module app may read or clear observations")
        }
    }

    private fun enforceDshHostCaller(uid: Int) {
        val packages = requireNotNull(context).packageManager.getPackagesForUid(uid)?.toSet().orEmpty()
        if (DSH_HOST_PACKAGE !in packages) {
            throw SecurityException("Only the configured DSH host package may manage Hook controls")
        }
    }

    /** The module control UI and the configured DSH host may submit/read/cancel discovery jobs. */
    private fun enforceModuleOrDshHostCaller(uid: Int) {
        if (uid == requireNotNull(context).applicationInfo.uid) return
        enforceDshHostCaller(uid)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? =
        throw UnsupportedOperationException("Use call()")

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("Use call()")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Use call()")
    override fun update(uri: Uri, values: ContentValues?, selection: String?,
                        selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("Use call()")

    companion object {
        const val AUTHORITY = "com.gpt.hook.observations"
        const val METHOD_PUBLISH = "publish"
        const val METHOD_READ = "read"
        const val METHOD_CLEAR = "clear"
        const val METHOD_API_SNAPSHOT = "api_snapshot"
        const val METHOD_API_SET_CONFIG = "api_set_config"
        const val METHOD_API_SET_ENABLED = "api_set_enabled"
        const val METHOD_HOST_SNAPSHOT = "host_snapshot"
        const val METHOD_HOST_SET_CONFIG = "host_set_config"
        const val METHOD_HOST_SET_ENABLED = "host_set_enabled"
        const val METHOD_TARGET_CONFIG = "target_config"
        const val METHOD_TARGET_PUBLISH_STARTUP_DISCOVERY = "target_publish_startup_discovery"
        const val METHOD_HOST_DISCOVER = "host_discover"
        const val METHOD_TARGET_DISCOVERY_POLL = "target_discovery_poll"
        const val METHOD_TARGET_DISCOVERY_RESULT = "target_discovery_result"
        const val METHOD_HOST_DISCOVERY_RESULT = "host_discovery_result"
        const val METHOD_HOST_DISCOVERY_CANCEL = "host_discovery_cancel"
        const val METHOD_TARGET_PUBLISH_MODEL_CATALOG = "target_publish_model_catalog"
        const val METHOD_TARGET_MODEL_ROUTE = "target_model_route"
        const val METHOD_API_SET_MODEL_ROUTE = "api_set_model_route"

        const val KEY_REPORT = "report"
        const val KEY_ACCEPTED = "accepted"
        const val KEY_UPDATED = "updatedAt"
        const val KEY_CONFIG = "config"
        const val KEY_ENABLED = "enabled"
        const val KEY_CONFIG_UPDATED = "configUpdatedAt"
        const val KEY_DISCOVERY_REQUEST = "discoveryRequest"
        const val KEY_DISCOVERY_TASK = "discoveryTask"
        const val KEY_DISCOVERY_RESULT = "discoveryResult"
        const val KEY_DISCOVERY_ID = "discoveryId"
        const val KEY_DISCOVERY_REVISION = "discoveryRevision"
        const val KEY_STARTUP_DISCOVERY = "startupDiscovery"
        const val KEY_STARTUP_DISCOVERY_UPDATED = "startupDiscoveryUpdatedAt"
        const val KEY_MODEL_CATALOG = "modelCatalog"
        const val KEY_MODEL_CATALOG_UPDATED = "modelCatalogUpdatedAt"
        const val KEY_MODEL_ROUTE = "modelRoute"
        private const val KEY_DISCOVERY_SUBMITTED_AT = "discoverySubmittedAt"

        private const val PREFS = "dsh-observations"
        private const val MAX_REPORT_BYTES = 128 * 1024
        private const val MAX_DISCOVERY_REQUEST_BYTES = 16 * 1024
        private const val MAX_STARTUP_DISCOVERY_BYTES = 64 * 1024
        private const val MAX_MODEL_CATALOG_BYTES = 64 * 1024
        private const val MAX_MODEL_ROUTE_BYTES = 4 * 1024
        private const val MAX_MODEL_OPTIONS = 100
        private const val MAX_DISCOVERY_RECORDS = 500
        private const val DISCOVERY_LEASE_MS = 30_000L
        private const val DISCOVERY_SUBMIT_INTERVAL_MS = 500L
        private const val TARGET_PACKAGE = "com.openai.chatgpt"
        private const val DSH_HOST_PACKAGE = "app.dsh.mobile"
        private const val DEFAULT_PREFIX = "com.openai."
        private val REQUEST_ID_PATTERN = Regex("[A-Fa-f0-9-]{16,64}")
        private val RETRYABLE_DISCOVERY_ERRORS = setOf("class_index_unavailable", "discovery_failed")
        private const val EMPTY_REPORT =
            """{"schemaVersion":1,"kind":"dsh-hook-observations","events":[]}"""
        private const val EMPTY_CONFIG =
            """{"schemaVersion":1,"targetPackage":"com.openai.chatgpt","rules":[]}"""
        private const val EMPTY_MODEL_CATALOG = """{"schemaVersion":1,"context":"Chat","selectedModelSlug":"","options":[]}"""
        private const val EMPTY_MODEL_ROUTE = """{"enabled":false,"context":"Chat","modelSlug":"","thinkingEffortSlug":""}"""
    }
}
