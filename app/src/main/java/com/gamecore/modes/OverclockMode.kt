package com.gamecore.modes

/**
 * Highest requested performance profile.
 *
 * This is not a hardware overclock: on supported rooted devices GameCore temporarily raises the
 * reported CPU/GPU minimum-frequency floors to their stock maximums for the active game session.
 * It never raises a hardware ceiling or bypasses vendor thermal controls. The original floors are
 * restored when the session ends, the overlay service stops, or stale session recovery runs.
 */
object OverclockMode
