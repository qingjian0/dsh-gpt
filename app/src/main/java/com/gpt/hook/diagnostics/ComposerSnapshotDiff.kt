package com.gpt.hook.diagnostics

/** A metadata-only comparison of consecutive ChatGPT Composer model snapshots. */
internal data class ComposerSnapshotDelta(
    val transition: String,
    val changedFields: List<String>,
    val rootReplaced: Boolean,
    val composerReplaced: Boolean,
    val primaryReplaced: Boolean
)

/**
 * Correlates model snapshots by Valdi component context rather than transient
 * ViewModel object identity. No model values outside the supplied metadata
 * signature are inspected or retained.
 */
internal object ComposerSnapshotDiff {
    private val contextPattern =
        Regex("ctx=[^;]+;component=[^;]+;module=[^;]+;bundle=[^;]+")

    fun contextKey(source: String, fallback: String): String {
        val context = contextPattern.find(source)?.value
            ?.takeUnless { it.startsWith("ctx=0;component=?") }
        return context ?: fallback
    }

    fun compare(previous: String?, current: String): ComposerSnapshotDelta {
        val before = fields(previous)
        val after = fields(current)
        val changed = (before.keys + after.keys)
            .filter { before[it] != after[it] }
            .sorted()
        return ComposerSnapshotDelta(
            transition = when {
                previous == null -> "initial"
                changed.isEmpty() -> "unchanged"
                else -> "changed"
            },
            changedFields = changed,
            rootReplaced = previous != null && before["id"] != after["id"],
            composerReplaced = previous != null && before["composerId"] != after["composerId"],
            primaryReplaced = previous != null && before["primaryId"] != after["primaryId"]
        )
    }

    private fun fields(snapshot: String?): Map<String, String> =
        snapshot.orEmpty().split(';').mapNotNull { part ->
            val separator = part.indexOf('=')
            if (separator <= 0) null
            else part.substring(0, separator) to part.substring(separator + 1)
        }.toMap()
}
