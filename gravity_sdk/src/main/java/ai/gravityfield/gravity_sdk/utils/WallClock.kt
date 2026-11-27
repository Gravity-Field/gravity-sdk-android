package ai.gravityfield.gravity_sdk.utils

/** Wall-clock plausibility shared by the event queue and visible-impression storage. */
internal object WallClock {
    /** 2026-01-01T00:00:00Z. A device without a set clock may start near 1970 until it syncs. */
    const val MIN_PLAUSIBLE_WALL_CLOCK = 1_767_225_600_000L
}
