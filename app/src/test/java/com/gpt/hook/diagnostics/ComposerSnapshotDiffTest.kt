package com.gpt.hook.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerSnapshotDiffTest {
    @Test
    fun correlatesDifferentSettersWithinTheSameValdiContext() {
        val first = "ValdiContext.setViewModel;ctx=41;component=Composer;module=chat;bundle=main;site=A"
        val second = "NativeBridge.setViewModel;ctx=41;component=Composer;module=chat;bundle=main;site=B"
        assertEquals(ComposerSnapshotDiff.contextKey(first, "fallback"), ComposerSnapshotDiff.contextKey(second, "fallback"))
    }

    @Test
    fun fallsBackWhenContextMetadataIsNotUsable() {
        val source = "ValdiContext.setViewModel;ctx=0;component=?;module=?;bundle=?;site=A"
        assertEquals("root|123", ComposerSnapshotDiff.contextKey(source, "root|123"))
    }

    @Test
    fun distinguishesStateChangesFromObjectReplacement() {
        val before = "root=Model;id=10;composerId=20;primaryId=30;submit=false;loading=false"
        val after = "root=Model;id=10;composerId=20;primaryId=31;submit=true;loading=false"
        val delta = ComposerSnapshotDiff.compare(before, after)
        assertEquals("changed", delta.transition)
        assertTrue(delta.changedFields.contains("submit"))
        assertTrue(delta.primaryReplaced)
        assertFalse(delta.composerReplaced)
        assertFalse(delta.rootReplaced)
    }

    @Test
    fun reportsInitialAndUnchangedSnapshots() {
        val first = "root=Model;id=10;composerId=20;primaryId=30;submit=false"
        assertEquals("initial", ComposerSnapshotDiff.compare(null, first).transition)
        assertEquals("unchanged", ComposerSnapshotDiff.compare(first, first).transition)
    }
}
