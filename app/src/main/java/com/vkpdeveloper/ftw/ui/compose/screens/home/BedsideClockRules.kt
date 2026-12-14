package com.vkpdeveloper.ftw.ui.compose.screens.home

import kotlin.math.abs

/**
 * When home's bedside clock (dock mode) may show. It needs a charger and a
 * phone standing on its side; both are decided here so they can be tested
 * without a phone.
 */
object BedsideClockRules {

    /**
     * How the phone is held, from gravity on its axes (m/s², as the
     * accelerometer reports it).
     */
    enum class Pose {
        /** On its side, right edge up: the clock turns +90° to read upright. */
        SIDE_CLOCKWISE,

        /** On its side, left edge up: the clock turns -90°. */
        SIDE_COUNTER_CLOCKWISE,

        /** Standing up the usual way, or upside down. */
        UPRIGHT,

        /** Lying on its back or face, as on a table. */
        FLAT,

        /** Near a diagonal or moving; keep whatever was decided last. */
        UNSURE,
    }

    /** Gravity on the screen's own axis past this means the phone is lying flat. */
    const val FLAT_THRESHOLD = 9.0f

    /** Minimum gravity on an axis before it counts as that orientation. */
    const val SIDE_THRESHOLD = 4.0f

    /**
     * One axis must beat the other by this before the pose flips. Inside the
     * band the last pose holds, so a phone resting near the diagonal can't
     * flicker between the clock and home.
     */
    const val AXIS_MARGIN = 2.0f

    /**
     * The phone is on a charger: plugged into any source. A full battery, or
     * charging paused by battery protection, still counts, since the phone is
     * still sitting on its charger. The battery status alone doesn't: some
     * phones report "full" for a moment after the cable comes out.
     */
    fun onCharger(plugged: Int): Boolean = plugged != 0

    /** Where the phone is, from one accelerometer reading. */
    fun pose(ax: Float, ay: Float, az: Float): Pose {
        val x = abs(ax)
        val y = abs(ay)
        return when {
            // Checked first: on a table gravity sits on the screen's axis, and
            // what little is left on the others says nothing about a stand.
            abs(az) > FLAT_THRESHOLD -> Pose.FLAT
            x > y + AXIS_MARGIN && x > SIDE_THRESHOLD ->
                if (ax > 0f) Pose.SIDE_CLOCKWISE else Pose.SIDE_COUNTER_CLOCKWISE
            y > x + AXIS_MARGIN && y > SIDE_THRESHOLD -> Pose.UPRIGHT
            else -> Pose.UNSURE
        }
    }

    /** Whether the phone stands on its side after [pose], given what was decided before. */
    fun onSide(pose: Pose, before: Boolean): Boolean = when (pose) {
        Pose.SIDE_CLOCKWISE, Pose.SIDE_COUNTER_CLOCKWISE -> true
        Pose.UPRIGHT, Pose.FLAT -> false
        Pose.UNSURE -> before
    }

    /** The clock shows only with the setting on, on a charger, on its side, and not hidden for this charge. */
    fun shows(enabled: Boolean, onCharger: Boolean, onSide: Boolean, hiddenThisCharge: Boolean): Boolean =
        enabled && onCharger && onSide && !hiddenThisCharge
}
