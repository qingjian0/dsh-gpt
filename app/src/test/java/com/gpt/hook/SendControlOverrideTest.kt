package com.gpt.hook

import org.junit.Assert.assertEquals
import org.junit.Test

class SendControlOverrideTest {
    @Test
    fun capturesEveryPrimitiveBooleanArgumentWithoutAssigningMeaning() {
        val types = arrayOf<Class<*>>(
            String::class.java,
            Boolean::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!,
            Boolean::class.javaPrimitiveType!!
        )
        val args = arrayOf<Any?>("ignored", false, 7, true)
        assertEquals("1=false,3=true", SendControlOverride.booleanArgumentSignature(types, args))
    }

    @Test
    fun reportsMissingBooleanArgumentAsUnknown() {
        val types = arrayOf<Class<*>>(Boolean::class.javaPrimitiveType!!, String::class.java)
        val args = arrayOf<Any?>()
        assertEquals("0=unknown", SendControlOverride.booleanArgumentSignature(types, args))
    }

    @Test
    fun returnsEmptySignatureWhenConstructorHasNoBooleanArguments() {
        assertEquals(
            "",
            SendControlOverride.booleanArgumentSignature(arrayOf<Class<*>>(String::class.java), arrayOf<Any?>("ignored"))
        )
    }
}
