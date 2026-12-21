package com.modlab.sandbox.engine.sandbox.process

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class StubComponentNamesLaneTest {
    @Test
    fun `lane zero keeps legacy names and lane classes round-trip`() {
        assertEquals(
            "com.modlab.sandbox.engine.sandbox.stub.StubActivity\$P2",
            StubComponentNames.stubActivityClassName(2, 0),
        )
        assertEquals(
            "com.modlab.sandbox.engine.sandbox.stub.StubLaneActivityP2L1",
            StubComponentNames.stubActivityClassName(2, 1),
        )
        assertEquals(
            "com.modlab.sandbox.engine.sandbox.stub.StubLaneLandscapeActivityP15L3",
            StubComponentNames.stubLandscapeActivityClassName(15, 3),
        )
        assertEquals(
            "com.modlab.sandbox.engine.sandbox.stub.StubLaneTranslucentActivityP0L2",
            StubComponentNames.stubTranslucentActivityClassName(0, 2),
        )

        val laneClass = StubComponentNames.stubLandscapeActivityClassName(7, 2)
        assertEquals(7, StubComponentNames.parseSlotIndexFromClassName(laneClass))
        assertEquals(7, StubComponentNames.parseActivitySlotIndexFromClassName(laneClass))
        assertEquals(2, StubComponentNames.parseActivityLaneFromClassName(laneClass))
        assertEquals(
            0,
            StubComponentNames.parseActivityLaneFromClassName(
                StubComponentNames.stubActivityClassName(7, 0),
            ),
        )
    }

    @Test
    fun `lane assignment is stable and bounded`() {
        val className = "com.example.notes.EditorActivity"
        assertEquals(
            StubComponentNames.activityLaneForTarget(className),
            StubComponentNames.activityLaneForTarget(className),
        )
        assert(
            StubComponentNames.activityLaneForTarget(className) in 0 until StubComponentNames.LANE_COUNT,
        )
    }

    @Test
    fun `malformed lane names are rejected`() {
        val prefix = "com.modlab.sandbox.engine.sandbox.stub.StubLaneActivityP"
        assertNull(StubComponentNames.parseSlotIndexFromClassName("${prefix}16L1"))
        assertNull(StubComponentNames.parseSlotIndexFromClassName("${prefix}0L0"))
        assertNull(StubComponentNames.parseSlotIndexFromClassName("${prefix}0L4"))
        assertNull(StubComponentNames.parseSlotIndexFromClassName("${prefix}0L01"))
        assertNull(StubComponentNames.parseSlotIndexFromClassName("${prefix}L1"))
    }
}
