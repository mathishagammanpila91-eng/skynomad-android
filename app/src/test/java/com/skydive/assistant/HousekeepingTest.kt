package com.skydive.assistant

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HousekeepingTest {
    @Test fun `only old leftovers are removed`() {
        val folder = File.createTempFile("skynomad", "").apply { delete(); mkdirs() }
        val old = File(folder, "old.tmp").apply { writeText("x"); setLastModified(1_000L) }
        val new = File(folder, "new.tmp").apply { writeText("x") }
        val model = File(folder, "model.onnx").apply { writeText("x"); setLastModified(1_000L) }
        Housekeeping.removeOld(folder, System.currentTimeMillis() - 60_000L) { it.name.endsWith(".tmp") }
        assertFalse(old.exists())
        assertTrue(new.exists() && model.exists())
        folder.deleteRecursively()
    }

    @Test fun `low battery means unplugged and fifteen percent or less`() {
        assertTrue(isLowBattery(15, pluggedIn = false))
        assertFalse(isLowBattery(15, pluggedIn = true))
        assertFalse(isLowBattery(16, pluggedIn = false))
    }
}
