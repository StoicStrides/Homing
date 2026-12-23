package app.homing.safety

import android.content.Context
import app.homing.location.LocationService
import app.homing.transport.LinkStatus

/**
 * While either of you has the map open, both phones send positions every few seconds when moving, so the
 * markers glide instead of jumping. The open map renews a short lease; if renewals stop (map closed, phone
 * off, no signal), the other phone drops back to its normal pace within [LEASE_MS] by itself.
 */
object Watch {
    private const val KIND = "watch:"
    const val LEASE_MS = 90_000L
    const val RENEW_MS = 40_000L

    /** Seconds between positions while watched: quicker when travelling fast, as the marker covers more ground. */
    const val FAST_MS = 4_000L
    const val WALK_MS = 8_000L
    const val FAST_MPS = 3f

    fun isWatch(kind: String) = kind.startsWith(KIND)

    fun gapMs(speedMps: Float?) = if ((speedMps ?: 0f) >= FAST_MPS) FAST_MS else WALK_MS

    /** This phone's map is open (call every [RENEW_MS]): speed up here, and ask the partner's phone to. */
    suspend fun renew(context: Context) {
        val until = System.currentTimeMillis() + LEASE_MS
        LocationService.setWatched(context, partner = false, until = until)
        tell(context, until)
    }

    /** The map closed. */
    suspend fun end(context: Context) {
        LocationService.setWatched(context, partner = false, until = 0)
        tell(context, 0)
    }

    private suspend fun tell(context: Context, until: Long) {
        // Only worth sending while connected: a lease that turns up late is no use.
        if (LocationService.link.value.state != LinkStatus.State.CONNECTED) return
        SosController.queue(context, KIND + until, System.currentTimeMillis())
        LocationService.kickLink()
    }

    fun onPartner(context: Context, kind: String) {
        val until = untilFrom(kind, System.currentTimeMillis()) ?: return
        LocationService.setWatched(context, partner = true, until = until)
    }

    /** The lease's end, capped so a wrong clock can't keep this phone busy; 0 if over. Null if unreadable. */
    fun untilFrom(kind: String, now: Long): Long? {
        val until = kind.removePrefix(KIND).toLongOrNull() ?: return null
        return if (until <= now) 0L else until.coerceAtMost(now + 2 * LEASE_MS)
    }
}
