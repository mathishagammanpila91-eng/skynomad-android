package com.skydive.assistant

import org.junit.Assert.assertEquals
import org.junit.Test

class UsageTest {
    @Test fun `days add up into months`() {
        val state = Usage.State(days = mapOf(
            "2026-11-30" to Usage.Totals(requests = 1, cost = 0.5),
            "2026-12-01" to Usage.Totals(requests = 2, spoken = 1),
            "2026-12-02" to Usage.Totals(requests = 3, spoken = 4)
        ))
        val months = state.months()
        assertEquals(listOf("2026-12", "2026-11"), months.map { it.first })
        assertEquals(Usage.Totals(requests = 5, spoken = 5), months.first().second)
    }
}
