package app.homing.location

import app.homing.data.HomingDao

/** Deletes what's older than the history you keep. */
object Cleanup {
    private const val DAY_MS = 24 * 60 * 60_000L

    /** Before Homing could tell the time wrongly: earlier than this, it's the clock that's wrong. */
    private const val WRITTEN = 1_797_000_000_000L

    fun believable(time: Long) = time > WRITTEN

    /**
     * [trueTime] is the time from the satellites. The phone's own clock ([now]) can be wrong, and one a year
     * ahead would make everything look old enough to delete.
     */
    suspend fun run(dao: HomingDao, trueTime: Long, now: Long) {
        val today = minOf(trueTime, now)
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
