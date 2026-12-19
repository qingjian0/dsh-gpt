package com.gpt.hook.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class DexDiscoveryLimitsTest {
    @Test
    fun defaultsStayWithinResourceBudgets() {
        val limits = DexDiscoveryEngine.Limits()
        assertEquals(16, limits.maxDexCount)
        assertEquals(2_500, limits.maxClassesScanned)
        assertEquals(500, limits.maxMemberRecords)
        assertEquals(1_500L, limits.maxDurationMs)
        assertEquals(64 * 1024, limits.maxResponseBytes)
    }

    @Test
    fun rejectsUnboundedDexAndClassBudgets() {
        assertThrows(IllegalArgumentException::class.java) {
            DexDiscoveryEngine.Limits(maxDexCount = 33)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DexDiscoveryEngine.Limits(maxClassesScanned = 10_001)
        }
    }

    @Test
    fun rejectsInvalidTimeAndPayloadBudgets() {
        assertThrows(IllegalArgumentException::class.java) {
            DexDiscoveryEngine.Limits(maxDurationMs = 5_001)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DexDiscoveryEngine.Limits(maxResponseBytes = 128 * 1024 + 1)
        }
    }
    @Test
    fun exactLookupAcceptsObfuscatedAndKnownBridgeClassNames() {
        assertTrue(ExactDexClassNamePolicy.allows("lk51"))
        assertTrue(ExactDexClassNamePolicy.allows("pk51"))
        assertTrue(ExactDexClassNamePolicy.allows("b8k1"))
        assertTrue(ExactDexClassNamePolicy.allows("defpackage.f2g1"))
        assertTrue(ExactDexClassNamePolicy.allows("com.openai.feature.chat.ChatView"))
    }

    @Test
    fun exactLookupRejectsMalformedOrUnscopedNames() {
        assertFalse(ExactDexClassNamePolicy.allows(""))
        assertFalse(ExactDexClassNamePolicy.allows(" lk51"))
        assertFalse(ExactDexClassNamePolicy.allows("lk51/../../Other"))
        assertFalse(ExactDexClassNamePolicy.allows("unrelated.package.Target"))
        assertFalse(ExactDexClassNamePolicy.allows("com.openai./Target"))
        assertFalse(ExactDexClassNamePolicy.allows("a".repeat(241)))
    }

    @Test
    fun parserAcceptsDiscoveredObfuscatedClassNames() {
        val parsed = HookConfigParser.parse(
            """{"schemaVersion":1,"targetPackage":"com.openai.chatgpt","rules":[{"id":"observe-pk51","className":"pk51","methodName":"values","parameterTypes":[],"enabled":true,"sampleEvery":1,"mode":"observe"}]}"""
        )
        assertEquals("pk51", parsed.rules.single().className)
        assertEquals("values", parsed.rules.single().methodName)
    }

    @Test
    fun parserRejectsUnscopedDottedClassNames() {
        assertThrows(IllegalArgumentException::class.java) {
            HookConfigParser.parse(
                """{"schemaVersion":1,"targetPackage":"com.openai.chatgpt","rules":[{"id":"bad","className":"unrelated.package.Target","methodName":"run","mode":"observe"}]}"""
            )
        }
    }

}
