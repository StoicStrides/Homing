package app.homing.widget

import android.content.Intent
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import app.homing.data.HomingDatabase
import app.homing.data.LocationPointEntity
import app.homing.data.SafetyStore
import app.homing.items.ItemStore
import app.homing.items.Pictures
import app.homing.ui.MainActivity

/**
 * The home-screen widget: "Liv · At Home · 64% · 2 min ago". It shows only that one line, and opening
 * it goes through the app lock as usual. Homing refreshes it when news arrives, so it costs no extra
 * battery.
 */
class PartnerWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val status = load(context)
        provideContent { Content(context, status) }
    }

    private data class Status(val name: String, val line: String, val alert: Boolean, val badge: android.graphics.Bitmap?)

    private suspend fun load(context: Context): Status {
        val dao = HomingDatabase.get(context).dao()
        val partner = dao.partner() ?: return Status("Homing", "Not paired yet", false, null)
        val point = dao.latestPoint(LocationPointEntity.OWNER_PARTNER)
        val placeId = dao.presence(LocationPointEntity.OWNER_PARTNER)?.placeId
        val place = placeId?.let { dao.place(it) }?.takeIf { !it.deleted }?.name
        val paused = dao.latestEventOfTypes(listOf("partner_paused", "partner_resumed"))?.type == "partner_paused"
        val safety = SafetyStore.get(context)
        val now = System.currentTimeMillis()
        val line = when {
            safety.partnerSosActive -> "SOS · open Homing"
            safety.partnerWalkActive -> app.homing.safety.WalkController.walking(
                dao.place(safety.partnerWalkDestinationId)?.takeIf { !it.deleted }?.name, safety.partnerWalkDestinationId,
            ).replaceFirstChar { it.uppercase() }
            paused -> "Sharing paused"
            point == null -> "Waiting for their phone"
            else -> listOfNotNull(place?.let { "At $it" }, "${point.batteryPercent}%", ago(point.time, now)).joinToString(" · ")
        }
        val picture = Pictures.decode(dao.picture(ItemStore.AVATAR_PARTNER)?.image)
        val badge = Pictures.badge(context, picture, null, partner.displayName.take(1).uppercase(), 0xFFFF8CC6.toInt(), 40f)
        return Status(partner.displayName, line, safety.partnerSosActive, badge)
    }

    @Composable
    private fun Content(context: Context, status: Status) {
        Row(
            GlanceModifier.fillMaxSize().cornerRadius(24.dp).background(Color(0xFF17161C))
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .clickable(actionStartActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            status.badge?.let { Image(ImageProvider(it), contentDescription = null, modifier = GlanceModifier.size(40.dp)) }
            Spacer(GlanceModifier.width(12.dp))
            Column {
                Text(status.name, style = TextStyle(color = ColorProvider(Color(0xFFF4F1F6)), fontSize = 15.sp, fontWeight = FontWeight.Medium))
                Text(
                    status.line,
                    style = TextStyle(color = ColorProvider(if (status.alert) Color(0xFFFF4D4F) else Color(0xFFFF8CC6)), fontSize = 13.sp),
                    maxLines = 1,
                )
            }
        }
    }

    private fun ago(time: Long, now: Long): String {
        val mins = ((now - time) / 60_000).coerceAtLeast(0)
        return when {
            mins < 1 -> "just now"
            mins < 60 -> "$mins min ago"
            mins < 24 * 60 -> "${mins / 60} h ago"
            else -> "${mins / (24 * 60)} d ago"
        }
    }

    companion object {
        @Volatile private var lastRefresh = 0L

        /** Redraws any widgets, at most once a minute unless [force]. Does nothing if none are on the home screen. */
        suspend fun refresh(context: Context, force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (!force && now - lastRefresh < 60_000) return
            lastRefresh = now
            runCatching {
                if (GlanceAppWidgetManager(context).getGlanceIds(PartnerWidget::class.java).isNotEmpty()) PartnerWidget().updateAll(context)
            }
        }
    }
}

class PartnerWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PartnerWidget()
}
