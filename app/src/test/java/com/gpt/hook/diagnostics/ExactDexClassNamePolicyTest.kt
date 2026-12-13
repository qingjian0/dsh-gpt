package com.gpt.hook.diagnostics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExactDexClassNamePolicyTest {
    @Test
    fun acceptsTargetAndObfuscatedClassNames() {
        assertTrue(ExactDexClassNamePolicy.allows("com.openai.feature.chat.ChatView"))
        assertTrue(ExactDexClassNamePolicy.allows("lk51"))
        assertTrue(ExactDexClassNamePolicy.allows("pk51"))
        assertTrue(ExactDexClassNamePolicy.allows("b8k1"))
        assertTrue(ExactDexClassNamePolicy.allows("defpackage.f2g1"))
    }

    @Test
    fun rejectsMalformedAndUnscopedNames() {
        assertFalse(ExactDexClassNamePolicy.allows(""))
        assertFalse(ExactDexClassNamePolicy.allows(" lk51"))
        assertFalse(ExactDexClassNamePolicy.allows("lk51/../../Bad"))
        assertFalse(ExactDexClassNamePolicy.allows("other.package.Target"))
        assertFalse(ExactDexClassNamePolicy.allows("com.openai.Target;"))
    }
}
