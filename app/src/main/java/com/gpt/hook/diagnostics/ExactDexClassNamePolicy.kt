package com.gpt.hook.diagnostics

/**
 * Narrow allowlist for one-class DEX inspection.
 *
 * Bulk enumeration remains limited to com.openai.*. Exact lookup additionally
 * accepts a single R8 short name (for example, lk51) and the known defpackage
 * namespace used by generated Valdi bridge classes.
 */
internal object ExactDexClassNamePolicy {
    private val binaryName = Regex("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*")

    fun allows(name: String): Boolean {
        if (name.isBlank() || name.length > 240 || name != name.trim()) return false
        if (!binaryName.matches(name)) return false
        if (!name.contains('.')) return true
        return name.startsWith("com.openai.") || name.startsWith("defpackage.")
    }
}
