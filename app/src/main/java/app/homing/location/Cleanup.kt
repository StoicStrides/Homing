package app.homing.location

import app.homing.data.HomingDao

/** Deletes what's older than the history you keep. */
object Cleanup {
    private const val DAY_MS = 24 * 60 * 60_000L

    /** Before Homing could tell the time wrongly: earlier than this, it's the clock that's wrong. */
    private const val WRITTEN = 1_797_000_000_000L

    fun believable(time: Long) = time > WRITTEN

    /**
     * A time to go by, or null if there's none to trust. The phone's clock can be wrong, and one set a year
     * ahead would make everything look old enough to delete. So it's the time from the satellites
     * ([gpsTime]), or the clock while the network is setting it ([autoClock]); the earlier, if both.
     */
    fun trueTime(gpsTime: Long?, clock: Long, autoClock: Boolean): Long? = when {
        gpsTime != null -> minOf(gpsTime, clock)
        autoClock -> clock
        else -> null
    }?.takeIf(::believable)

    suspend fun run(dao: HomingDao, today: Long) {
        val before = today - (dao.sharingState()?.historyDays ?: 30) * DAY_MS
        dao.deletePointsBefore(before)
        dao.deleteDiagnosticsBefore(today - 7 * DAY_MS)
        dao.deleteOldLocationsFromOutbox(before)
        dao.deleteReceivedBefore(before)
        dao.deleteEventsBefore(before)
        dao.deleteCorrectionsBefore(before, today - 365 * DAY_MS)
        dao.deletePastPartnersBefore(today - 30 * DAY_MS)
    }
}
