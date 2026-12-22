package app.homing.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.homing.data.HomingDatabase
import app.homing.data.LocationPointEntity
import app.homing.data.PlaceEntity
import app.homing.data.PresenceEntity
import app.homing.places.Fix
import app.homing.places.PlaceStore
import app.homing.places.Timeline
import app.homing.places.TimelineEntry
import app.homing.ui.GradientButton
import app.homing.ui.QuietButton
import app.homing.ui.theme.HomingColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** What the bottom of the map is showing instead of the status panel. */
sealed class PlacePanel {
    data object None : PlacePanel()
    data object Places : PlacePanel()
    data object Timeline : PlacePanel()
    data class Edit(val draft: PlaceDraft, val returnTo: PlacePanel) : PlacePanel()
}

/** A place being added or edited; shown live on the map. */
data class PlaceDraft(
    val id: String?,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val radiusM: Int = PlaceStore.DEFAULT_RADIUS_M,
    val notifyArrive: Boolean = true,
    val notifyLeave: Boolean = false,
) {
    fun preview() = PlaceEntity(id ?: "draft", name.ifBlank { "New place" }, latitude, longitude, radiusM, updatedAt = 0)

    companion object {
        fun of(place: PlaceEntity) =
            PlaceDraft(place.id, place.name, place.latitude, place.longitude, place.radiusM, place.notifyArrive, place.notifyLeave)
    }
}

/** A frosted sheet rising from the bottom of the map. */
@Composable
fun MapSheet(title: String, onClose: () -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)
    Column(
        modifier
            .fillMaxWidth()
            .shadow(24.dp, shape)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(HomingColors.SurfaceRaised.copy(alpha = 0.97f), HomingColors.Surface.copy(alpha = 0.98f))))
            .border(1.dp, HomingColors.Outline, shape)
            .navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, top = 10.dp),
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(Modifier.size(width = 36.dp, height = 4.dp).clip(CircleShape).background(HomingColors.TextMuted.copy(alpha = 0.4f)))
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            QuietButton("Done", onClose, color = HomingColors.Blush)
        }
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
fun PlacesSheet(
    places: List<PlaceEntity>,
    presence: List<PresenceEntity>,
    partnerName: String,
    onEdit: (PlaceEntity) -> Unit,
    onClose: () -> Unit,
) {
    MapSheet("Places", onClose, Modifier.fillMaxHeight(0.62f)) {
        Text(
            "Long-press anywhere on the map to add a place. Places are shared with $partnerName; the alerts are just for you.",
            style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
        )
        Spacer(Modifier.height(12.dp))
        if (places.isEmpty()) {
            Text("No places yet. Try your home first.", style = MaterialTheme.typography.bodyMedium, color = HomingColors.Text)
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
            itemsIndexed(places, key = { _, p -> p.id }) { index, place ->
                Appear(index) {
                    val here = buildList {
                        if (presence.any { it.owner == LocationPointEntity.OWNER_ME && it.placeId == place.id }) add("you're here")
                        if (presence.any { it.owner == LocationPointEntity.OWNER_PARTNER && it.placeId == place.id }) add("$partnerName is here")
                    }
                    val alerts = when {
                        place.notifyArrive && place.notifyLeave -> "alerts for arriving and leaving"
                        place.notifyArrive -> "alert when $partnerName arrives"
                        place.notifyLeave -> "alert when $partnerName leaves"
                        else -> "no alerts"
                    }
                    PlaceRow(
                        title = place.name,
                        detail = (listOf("${place.radiusM} m") + here + alerts).joinToString(" · "),
                        highlighted = here.isNotEmpty(),
                        onClick = { onEdit(place) },
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaceRow(title: String, detail: String, highlighted: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(HomingColors.Surface)
            .border(1.dp, if (highlighted) HomingColors.Pink.copy(alpha = 0.5f) else HomingColors.Outline, shape)
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(12.dp).clip(CircleShape)
                .background(if (highlighted) HomingColors.Pink else HomingColors.Blush.copy(alpha = 0.35f)),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = HomingColors.TextMuted)
        }
    }
}

@Composable
fun PlaceEditorSheet(
    draft: PlaceDraft,
    partnerName: String,
    onChange: (PlaceDraft) -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
) {
    MapSheet(if (draft.id == null) "New place" else "Edit place", onCancel, Modifier.imePadding()) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 20.dp)) {
            OutlinedTextField(
                value = draft.name,
                onValueChange = { onChange(draft.copy(name = it.take(40))) },
                label = { Text("Name") },
                placeholder = { Text("Home, Work, Gym…") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                shape = MaterialTheme.shapes.large,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = HomingColors.Pink, unfocusedBorderColor = HomingColors.Outline,
                    focusedLabelColor = HomingColors.Blush, cursorColor = HomingColors.Pink,
                    focusedContainerColor = HomingColors.Surface, unfocusedContainerColor = HomingColors.Surface,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            Text("Size: ${draft.radiusM} m radius", style = MaterialTheme.typography.titleSmall)
            Slider(
                value = draft.radiusM.toFloat(),
                onValueChange = { onChange(draft.copy(radiusM = ((it / 25).roundToInt() * 25))) },
                valueRange = PlaceStore.MIN_RADIUS_M.toFloat()..PlaceStore.MAX_RADIUS_M.toFloat(),
                colors = SliderDefaults.colors(thumbColor = HomingColors.Pink, activeTrackColor = HomingColors.Pink),
            )
            Text(
                "Make it big enough to cover the whole building and its entrance. GPS can be 20–50 m out indoors.",
                style = MaterialTheme.typography.bodySmall, color = HomingColors.TextMuted,
            )
            Spacer(Modifier.height(12.dp))
            ToggleRow("Tell me when $partnerName arrives", draft.notifyArrive) { onChange(draft.copy(notifyArrive = it)) }
            ToggleRow("Tell me when $partnerName leaves", draft.notifyLeave) { onChange(draft.copy(notifyLeave = it)) }
            Spacer(Modifier.height(16.dp))
            GradientButton("Save", onSave, Modifier.fillMaxWidth(), enabled = draft.name.isNotBlank())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                QuietButton("Cancel", onCancel)
                if (draft.id != null) QuietButton("Delete place", onDelete, color = HomingColors.Alert)
            }
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = HomingColors.Pink, checkedThumbColor = Color.White),
        )
    }
}

/** A day's visits and journeys, for either of you, over the last 30 days. */
@Composable
fun TimelineSheet(
    partnerName: String,
    places: List<PlaceEntity>,
    onFocus: (Double, Double) -> Unit,
    onMarkPlace: (Double, Double) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    var owner by rememberSaveable { mutableStateOf(LocationPointEntity.OWNER_PARTNER) }
    var daysAgo by rememberSaveable { mutableIntStateOf(0) }
    val entries by produceState<List<TimelineEntry>?>(null, owner, daysAgo, places) {
        value = null
        value = withContext(Dispatchers.IO) {
            val zone = ZoneId.systemDefault()
            val day = LocalDate.now(zone).minusDays(daysAgo.toLong())
            val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
            val to = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val fixes = HomingDatabase.get(context).dao().pointsBetween(owner, from, to)
                .map { Fix(it.time, it.latitude, it.longitude, it.accuracyM) }
            Timeline.build(fixes, places.map(PlaceStore::zoneOf))
        }
    }
    MapSheet("Timeline", onClose, Modifier.fillMaxHeight(0.62f)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip(partnerName, owner == LocationPointEntity.OWNER_PARTNER) { owner = LocationPointEntity.OWNER_PARTNER }
            Chip("You", owner == LocationPointEntity.OWNER_ME) { owner = LocationPointEntity.OWNER_ME }
        }
        Spacer(Modifier.height(10.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(30) { ago -> Chip(dayLabel(ago), daysAgo == ago) { daysAgo = ago } }
        }
        Spacer(Modifier.height(12.dp))
        val list = entries
        when {
            list == null -> Text("Loading…", style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted)
            list.isEmpty() -> Text("Nothing recorded on this day.", style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted)
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                itemsIndexed(list, key = { i, e -> "$owner-$daysAgo-$i-${e.start}" }) { index, entry ->
                    Appear(index) {
                        when (entry) {
                            is TimelineEntry.Visit -> VisitRow(entry, live = daysAgo == 0, onFocus, onMarkPlace)
                            is TimelineEntry.Journey -> JourneyRow(entry)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VisitRow(visit: TimelineEntry.Visit, live: Boolean, onFocus: (Double, Double) -> Unit, onMarkPlace: (Double, Double) -> Unit) {
    val ongoing = visit.ongoing && live
    val minutes = ((if (ongoing) System.currentTimeMillis() else visit.end) - visit.start) / 60_000
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable { onFocus(visit.latitude, visit.longitude) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(14.dp).clip(CircleShape)
                .background(if (visit.zone != null) Brush.linearGradient(listOf(HomingColors.Pink, HomingColors.Magenta)) else Brush.linearGradient(listOf(HomingColors.TextMuted, HomingColors.TextMuted))),
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(visit.zone?.name ?: "Unmarked spot", style = MaterialTheme.typography.titleMedium)
            Text(
                (if (ongoing) "Since ${clock(visit.start)}" else "${clock(visit.start)} – ${clock(visit.end)}") + " · " + length(minutes),
                style = MaterialTheme.typography.bodySmall, color = HomingColors.TextMuted,
            )
        }
        if (visit.zone == null) QuietButton("Mark", { onMarkPlace(visit.latitude, visit.longitude) }, color = HomingColors.Blush)
    }
}

@Composable
private fun JourneyRow(journey: TimelineEntry.Journey) {
    Row(Modifier.fillMaxWidth().padding(start = 6.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(2.dp).height(28.dp).background(HomingColors.Blush.copy(alpha = 0.35f)))
        Spacer(Modifier.width(20.dp))
        val km = journey.distanceM / 1000
        Text(
            "Travelled ${if (km < 1) "${journey.distanceM.roundToInt()} m" else String.format(Locale.UK, "%.1f km", km)} · " +
                length((journey.end - journey.start) / 60_000),
            style = MaterialTheme.typography.bodySmall, color = HomingColors.TextMuted,
        )
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier
            .clip(shape)
            .background(if (selected) Brush.horizontalGradient(listOf(HomingColors.Pink, HomingColors.Magenta)) else Brush.linearGradient(listOf(HomingColors.Surface, HomingColors.Surface)))
            .border(1.dp, HomingColors.Outline, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = HomingColors.Text)
    }
}

/** Slides each list entry in shortly after the one above it. */
@Composable
private fun Appear(index: Int, content: @Composable () -> Unit) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay((index * 45L).coerceAtMost(450))
        visible = true
    }
    AnimatedVisibility(
        visible,
        enter = fadeIn() + slideInHorizontally(spring(stiffness = Spring.StiffnessMediumLow)) { it / 6 },
    ) { content() }
}

private fun dayLabel(daysAgo: Int): String = when (daysAgo) {
    0 -> "Today"
    1 -> "Yesterday"
    else -> LocalDate.now().minusDays(daysAgo.toLong()).format(DateTimeFormatter.ofPattern("EEE d", Locale.UK))
}

private fun clock(time: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(time))

private fun length(minutes: Long): String = when {
    minutes < 1 -> "under a minute"
    minutes < 60 -> "$minutes min"
    else -> "${minutes / 60} h ${minutes % 60} min"
}
