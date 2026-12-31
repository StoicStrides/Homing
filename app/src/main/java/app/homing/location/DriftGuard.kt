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
    private var lastSolid: Fix? = null
    private val ignored = mutableListOf<Fix>()

    /**
     * A rough estimate that a solid GPS reading moments ago rules out: further off than anyone could have
     * got since. Taking both would send the marker back and forth between them. [within]: how recent the
     * GPS reading has to be. Call for every reading, as it also remembers the solid ones.
     */
    fun contradicts(fix: Fix, rough: Boolean, within: Long): Boolean {
        if (!rough) {
            lastSolid = fix
            return false
        }
        val solid = lastSolid ?: return false
        val elapsed = fix.time - solid.time
        if (elapsed !in 0..within) return false
        val speed = maxOf(WALK_MPS, 1.5 * (solid.speedMps ?: 0f))
        val reach = solid.accuracyM + minOf(fix.accuracyM, 100f) + 30 + speed * elapsed / 1000
        return LocationPolicy.distanceM(solid.latitude, solid.longitude, fix.latitude, fix.longitude) > reach
    }

    private var lastTaken: Fix? = null
    private var lastTakenRough = false
    private var heldSince: Long? = null
    private var heldSolid: Fix? = null

    /** The reading was used. */
    fun taken(fix: Fix, rough: Boolean) {
        lastTaken = fix
        lastTakenRough = rough
        heldSince = null
        heldSolid = null
    }

    /**
     * A jump nobody could have made since the last reading used, even in an SOS or a walk. Indoors, Wi-Fi
     * estimates leap to the same few wrong spots and back. A rough one has to go on for [holdMs] without a
     * reading back where they were; a solid one that says it's hardly moving needs the next one to agree.
     */
    fun leaps(fix: Fix, rough: Boolean, holdMs: Long): Boolean {
        val last = lastTaken ?: return false
        if (reachable(last, fix)) {
            heldSince = null
            heldSolid = null
            return false
        }
        if (rough) {
            val since = heldSince ?: fix.time.also { heldSince = it }
            return fix.time - since < holdMs
        }
        // Satellites are believed over an estimate straight away, and when they can't say how fast it's going.
        if (lastTakenRough || fix.speedMps == null) return false
        val before = heldSolid
        heldSolid = fix
        return before == null || !reachable(before, fix)
    }

    private fun reachable(a: Fix, b: Fix): Boolean {
        val speed = maxOf(WALK_MPS, 1.5 * maxOf(a.speedMps ?: 0f, b.speedMps ?: 0f))
        val reach = minOf(a.accuracyM, 100f) + minOf(b.accuracyM, 100f) + 30 + speed * (b.time - a.time).coerceAtLeast(0) / 1000
        return LocationPolicy.distanceM(a.latitude, a.longitude, b.latitude, b.longitude) <= reach
    }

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
        const val WALK_MPS = 2.2

        /** How long a GPS reading outweighs rough ones; shorter in an SOS, a walk or live sharing. */
        const val GPS_WINS_MS = 3 * 60_000L
        const val GPS_WINS_URGENT_MS = 30_000L
        const val HOLD_MS = 3 * 60_000L
        const val HOLD_SOS_MS = 60_000L
        const val OVERRULE_MS = 30 * 60_000L

        /** The last accepted reading may be a little older than the moment the sensor was armed. */
        const val ANCHOR_GRACE_MS = 5 * 60_000L
    }
}
