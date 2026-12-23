package app.homing.location

/**
 * Keeps rough position readings (Wi-Fi and mobile-mast estimates, poor GPS) from moving someone who
 * hasn't moved. While the phone's motion sensor says it's been still, a rough reading far from the last
 * accepted one is ignored. If ignored readings keep agreeing with each other for half an hour, the last
 * accepted one was probably the wrong one, so they win. Solid GPS readings always count.
 */
class DriftGuard {
    enum class Verdict { ACCEPT, IGNORE }

    private var anchor: Fix? = null
    private val ignored = mutableListOf<Fix>()

    /**
     * [rough]: not a solid satellite reading. [stillSince]: when the motion sensor last confirmed the
     * phone was still (null if it may be moving, or there's no sensor). [atFalseSpot]: the reading lands
     * on a spot learned to be wrong.
     */
    fun check(fix: Fix, rough: Boolean, stillSince: Long?, atFalseSpot: Boolean): Verdict {
        if (!rough) return accept(fix)
        if (atFalseSpot) return Verdict.IGNORE
        val last = anchor ?: return accept(fix)
        val stillThroughout = stillSince != null && last.time >= stillSince - ANCHOR_GRACE_MS
        val far = LocationPolicy.distanceM(last.latitude, last.longitude, fix.latitude, fix.longitude) > maxOf(FAR_M, last.accuracyM.toDouble())
        if (!stillThroughout || !far) return accept(fix)
        ignored += fix
        val first = ignored.first()
        val agree = ignored.all { LocationPolicy.distanceM(first.latitude, first.longitude, it.latitude, it.longitude) <= FAR_M }
        if (!agree) {
            ignored.clear()
            ignored += fix
            return Verdict.IGNORE
        }
        return if (ignored.size >= 3 && fix.time - first.time >= OVERRULE_MS) accept(fix) else Verdict.IGNORE
    }

    private fun accept(fix: Fix): Verdict {
        anchor = fix
        ignored.clear()
        return Verdict.ACCEPT
    }

    companion object {
        const val FAR_M = 100.0
        const val OVERRULE_MS = 30 * 60_000L

        /** The last accepted reading may be a little older than the moment the sensor was armed. */
        const val ANCHOR_GRACE_MS = 5 * 60_000L
    }
}
