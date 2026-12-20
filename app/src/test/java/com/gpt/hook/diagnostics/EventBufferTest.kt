package com.gpt.hook.diagnostics

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EventBufferTest {
    @Test
    fun capturesMonotonicTimeForAsyncEventCorrelation() {
        val buffer = EventBuffer()
        buffer.recordSystemEvent("picker", "Provider", "create", "phase=enter")
        buffer.recordSystemEvent("attachment", "Handler", "prepare", "phase=enter")

        val events = buffer.snapshot()
        assertEquals(2, events.size)
        assertTrue(events[0].capturedAtElapsedNanos > 0L)
        assertTrue(events[1].capturedAtElapsedNanos >= events[0].capturedAtElapsedNanos)
        assertTrue(events[1].sequence > events[0].sequence)
    }

    @Test
    fun exportsCaptureClockWithoutChangingSchemaVersion() {
        val buffer = EventBuffer()
        buffer.recordSystemEvent("picker", "Provider", "create", "phase=returned")

        val root = JSONObject(buffer.toJson())
        assertEquals(1, root.getInt("schemaVersion"))
        val event = root.getJSONArray("events").getJSONObject(0)
        assertTrue(event.getLong("capturedAtElapsedNanos") > 0L)
    }

    @Test
    fun boundedBufferRetainsNewestEvents() {
        val buffer = EventBuffer(capacity = 10)
        repeat(12) { index ->
            buffer.recordSystemEvent("test", "Owner", "method", "index=$index")
        }

        val events = buffer.snapshot()
        assertEquals(10, events.size)
        assertEquals(3L, events.first().sequence)
        assertEquals(12L, events.last().sequence)
    }
}
