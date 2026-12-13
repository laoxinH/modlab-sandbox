package com.modlab.sandbox.engine.sandbox.stub

/**
 * Landscape stub activities (`P0`..`P15`) declared with `android:screenOrientation="sensorLandscape"`
 * so landscape-oriented guest activities (such as games and landscape media players) start directly
 * in landscape at frame 0 without portrait starting-window flicker or surface recreation.
 */
open class StubLandscapeActivity : StubActivity() {
    class P0 : StubLandscapeActivity() {
        override val slotIndex: Int = 0
    }

    class P1 : StubLandscapeActivity() {
        override val slotIndex: Int = 1
    }

    class P2 : StubLandscapeActivity() {
        override val slotIndex: Int = 2
    }

    class P3 : StubLandscapeActivity() {
        override val slotIndex: Int = 3
    }

    class P4 : StubLandscapeActivity() {
        override val slotIndex: Int = 4
    }

    class P5 : StubLandscapeActivity() {
        override val slotIndex: Int = 5
    }

    class P6 : StubLandscapeActivity() {
        override val slotIndex: Int = 6
    }

    class P7 : StubLandscapeActivity() {
        override val slotIndex: Int = 7
    }

    class P8 : StubLandscapeActivity() {
        override val slotIndex: Int = 8
    }

    class P9 : StubLandscapeActivity() {
        override val slotIndex: Int = 9
    }

    class P10 : StubLandscapeActivity() {
        override val slotIndex: Int = 10
    }

    class P11 : StubLandscapeActivity() {
        override val slotIndex: Int = 11
    }

    class P12 : StubLandscapeActivity() {
        override val slotIndex: Int = 12
    }

    class P13 : StubLandscapeActivity() {
        override val slotIndex: Int = 13
    }

    class P14 : StubLandscapeActivity() {
        override val slotIndex: Int = 14
    }

    class P15 : StubLandscapeActivity() {
        override val slotIndex: Int = 15
    }
}
