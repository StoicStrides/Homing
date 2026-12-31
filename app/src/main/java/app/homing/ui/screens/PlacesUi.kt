package app.homing.ui.screens

import androidx.compose.runtime.CompositionLocalProvider
import app.homing.ui.glass.Depth
import app.homing.ui.glass.LocalBehind
import app.homing.ui.glass.inset
import app.homing.ui.glass.pane
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import app.homing.ui.Buzz
import app.homing.ui.sliderTick
import app.homing.ui.TickOnScroll
import app.homing.ui.buzzed
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.layout.onSizeChanged
import app.homing.ui.tactile
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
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
import app.homing.places.Circle
import app.homing.places.CorrectionStore
import app.homing.places.Fix
import app.homing.places.PlaceStore
import app.homing.location.LocationPolicy
import app.homing.places.RoadMatch
import app.homing.places.Trace
import app.homing.places.Timeline
import app.homing.places.TimelineEntry
import app.homing.ui.GradientButton
import app.homing.ui.QuietButton
import app.homing.ui.theme.HomingColors
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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
    data class Combine(val placeId: String, val otherId: String?, val returnTo: PlacePanel) : PlacePanel()
    data class Person(val owner: String) : PlacePanel()
    data object Items : PlacePanel()
    data object Walk : PlacePanel()
    data class Spot(val latitude: Double, val longitude: Double, val placeId: String?) : PlacePanel()
    data class EditItem(val draft: ItemDraft) : PlacePanel()
}

/** A place being added or edited; shown live on the map. [selected] is the circle the slider changes. */
data class PlaceDraft(
    val id: String?,
    val name: String,
    val circles: List<Circle>,
    val selected: Int = 0,
    val notifyArrive: Boolean = true,
    val notifyLeave: Boolean = false,
) {
    val selectedCircle get() = circles.getOrNull(selected)

    fun preview() = PlaceStore.entity(id ?: "draft", name.ifBlank { "New place" }, circles, 0, notifyArrive, notifyLeave)

    /** Adds a circle (if there's room) and selects it. */
    fun addCircle(latitude: Double, longitude: Double) =
        if (circles.size >= Circle.MAX_PER_PLACE) this
        else copy(circles = circles + Circle(latitude, longitude, SECOND_RADIUS_M), selected = circles.size)

    /** Selects the circle containing a tapped spot, if any. */
    fun selectAt(latitude: Double, longitude: Double): PlaceDraft {
        val hit = circles.withIndex()
            .map { (i, c) -> i to app.homing.location.LocationPolicy.distanceM(latitude, longitude, c.latitude, c.longitude) - c.radiusM }
            .filter { it.second <= 0 }
            .minByOrNull { it.second }?.first
        return if (hit != null) copy(selected = hit) else this
    }

    companion object {
        const val SECOND_RADIUS_M = 60

        fun new(latitude: Double, longitude: Double) = PlaceDraft(null, "", listOf(Circle(latitude, longitude, PlaceStore.DEFAULT_RADIUS_M)))

        fun of(place: PlaceEntity) =
            PlaceDraft(place.id, place.name, PlaceStore.circlesOf(place), 0, place.notifyArrive, place.notifyLeave)
    }
}

/** A frosted sheet rising from the bottom of the map. */
@Composable
fun MapSheet(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** The sheet's usual height as a share of the screen; null to fit its content. */
    normalFraction: Float? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val glassy = LocalBehind.current != null
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // Three resting places: tucked away (just the title showing, everything kept as it was),
        // normal, and filling the screen. y is how far the sheet sits above normal (negative: tucked).
        val maxH = constraints.maxHeight.toFloat()
        val fullH = maxH - WindowInsets.statusBars.getTop(density) - with(density) { 12.dp.toPx() }
        val peek = with(density) { 80.dp.toPx() } + WindowInsets.navigationBars.getBottom(density)
        val fixedNormal = normalFraction?.let { maxH * it }
        var normalH by remember { mutableFloatStateOf(0f) }
        var y by remember { mutableFloatStateOf(0f) }
        val up = (fullH - normalH).coerceAtLeast(0f)
        val down = (normalH - peek).coerceAtLeast(0f)

        /** Moves the sheet with a finger moving [delta] (down positive); returns how much it used. */
        fun dragBy(delta: Float): Float {
            val before = y
            y = (y - delta).coerceIn(-down, up)
            return before - y
        }

        fun settleTo(target: Float) {
            if (target != y) Buzz.land()
            scope.launch { animate(y, target, animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow)) { v, _ -> y = v } }
        }

        fun settle(velocity: Float) {
            val projected = y - velocity * 0.12f
            settleTo(listOf(-down, 0f, up).minBy { kotlin.math.abs(it - projected) })
        }
        androidx.activity.compose.BackHandler(enabled = y != 0f) { settleTo(0f) }
        val nested = remember(up, down) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    // Pushing up: the sheet grows (or comes back) before the list inside scrolls.
                    if (available.y < 0 && y < up && source == NestedScrollSource.UserInput) return Offset(0f, dragBy(available.y))
                    return Offset.Zero
                }

                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    // Pulling down past the top of the list: the sheet shrinks, then tucks away.
                    if (available.y > 0 && source == NestedScrollSource.UserInput) return Offset(0f, dragBy(available.y))
                    return Offset.Zero
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (y != 0f && y != up && y != -down) {
                        settle(available.y)
                        return available
                    }
                    return Velocity.Zero
                }
            }
        }
        val height = when {
            y > 0f && normalH > 0f -> Modifier.height(with(density) { (normalH + y).toDp() })
            fixedNormal != null -> Modifier.height(with(density) { fixedNormal.toDp() })
            else -> Modifier
        }
        val tucked = y <= -down + 1f && down > 0f
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = 640.dp)
                .graphicsLayer { translationY = if (y < 0f) -y else 0f }
                .draggable(
                    orientation = Orientation.Vertical,
                    state = rememberDraggableState { delta -> dragBy(delta) },
                    onDragStopped = { velocity -> settle(velocity) },
                )
                .nestedScroll(nested)
                .then(height)
                .onSizeChanged { if (y == 0f) normalH = it.height.toFloat() }
                .fillMaxWidth()
                // Glass floats free of the edges, so its own edge can be seen all round.
                .then(if (glassy) Modifier.navigationBarsPadding().padding(start = 8.dp, end = 8.dp, bottom = 8.dp) else Modifier)
                .pane(
                    34.dp,
                    Modifier.shadow(24.dp, shape)
                        .clip(shape)
                        .background(Brush.verticalGradient(listOf(HomingColors.SurfaceRaised.copy(alpha = 0.97f), HomingColors.Surface.copy(alpha = 0.98f))))
                        .border(1.dp, HomingColors.Outline, shape),
                    Depth.SHEET,
                    follow = { y },
                )
                .then(if (glassy) Modifier else Modifier.navigationBarsPadding())
                .padding(start = 20.dp, end = 20.dp, top = 10.dp),
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(Modifier.size(width = 36.dp, height = 4.dp).clip(CircleShape).background(HomingColors.TextMuted.copy(alpha = 0.4f)))
            }
            Spacer(Modifier.height(10.dp))
            Row(
                // Tucked away, tapping the title brings it back.
                Modifier.then(if (tucked) Modifier.tactile { settleTo(0f) } else Modifier),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                QuietButton("Done", onClose, color = HomingColors.Blush)
            }
            Spacer(Modifier.height(8.dp))
            CompositionLocalProvider(LocalBehind provides null) { content() }
        }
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
    MapSheet("Places", onClose, normalFraction = 0.62f) {
        Text(
            "Long-press the map to add a place",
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
        Modifier.tactile(onClick = onClick)
            .fillMaxWidth()
            .clip(shape)
            .background(HomingColors.inset)
            .border(1.dp, if (highlighted) HomingColors.Pink.copy(alpha = 0.5f) else HomingColors.Outline, shape)
            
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
    onCombine: (() -> Unit)? = null,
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
                    focusedContainerColor = HomingColors.inset, unfocusedContainerColor = HomingColors.inset,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            val circle = draft.selectedCircle ?: draft.circles.first()
            val many = draft.circles.size > 1
            Text(
                (if (many) "Circle ${draft.selected + 1} of ${draft.circles.size}: " else "Size: ") + "${circle.radiusM} m radius",
                style = MaterialTheme.typography.titleSmall,
            )
            Slider(
                value = circle.radiusM.toFloat(),
                onValueChange = { v ->
                    val radius = (v / 10).roundToInt() * 10
                    // A faint tick every 10 m, firmer every 100 m, and a click at either end.
                    sliderTick(radius, circle.radiusM, PlaceStore.MIN_RADIUS_M, PlaceStore.MAX_RADIUS_M, bigEvery = 100)
                    onChange(draft.copy(circles = draft.circles.mapIndexed { i, c -> if (i == draft.selected) c.copy(radiusM = radius) else c }))
                },
                valueRange = PlaceStore.MIN_RADIUS_M.toFloat()..PlaceStore.MAX_RADIUS_M.toFloat(),
                colors = SliderDefaults.colors(thumbColor = HomingColors.Pink, activeTrackColor = HomingColors.Pink),
            )
            Text(
                when {
                    draft.circles.size >= Circle.MAX_PER_PLACE -> "Max ${Circle.MAX_PER_PLACE} circles · tap one to resize"
                    many -> "Long-press to add a circle · tap one to resize"
                    else -> "Long-press the map to add a circle"
                },
                style = MaterialTheme.typography.bodySmall, color = HomingColors.TextMuted,
            )
            if (many) {
                QuietButton("Remove this circle", {
                    val remaining = draft.circles.filterIndexed { i, _ -> i != draft.selected }
                    onChange(draft.copy(circles = remaining, selected = 0))
                }, color = HomingColors.Blush)
            }
            Spacer(Modifier.height(12.dp))
            ToggleRow("Tell me when $partnerName arrives", draft.notifyArrive) { onChange(draft.copy(notifyArrive = it)) }
            ToggleRow("Tell me when $partnerName leaves", draft.notifyLeave) { onChange(draft.copy(notifyLeave = it)) }
            Spacer(Modifier.height(16.dp))
            GradientButton("Save", onSave, Modifier.fillMaxWidth(), enabled = draft.name.isNotBlank())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                QuietButton("Cancel", onCancel)
                if (draft.id != null) QuietButton("Delete place", onDelete, color = HomingColors.Alert)
            }
            if (onCombine != null) QuietButton("Combine with another place", onCombine, color = HomingColors.Blush)
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(
            checked = checked, onCheckedChange = buzzed(onChange),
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
    initialOwner: String = LocationPointEntity.OWNER_PARTNER,
    /** The day's route for the map, each time the day's entries are worked out. */
    onRoute: (app.homing.map.DayRoute) -> Unit = {},
    /** A journey tapped in the list. */
    onJourney: (TimelineEntry.Journey) -> Unit = {},
    picked: TimelineEntry.Journey? = null,
) {
    val context = LocalContext.current
    var owner by rememberSaveable(initialOwner) { mutableStateOf(initialOwner) }
    var daysAgo by rememberSaveable { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    var fixing by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val entries by produceState<List<TimelineEntry>?>(null, owner, daysAgo, places, refresh) {
        suspend fun load() = withContext(Dispatchers.IO) {
            val zone = ZoneId.systemDefault()
            val day = LocalDate.now(zone).minusDays(daysAgo.toLong())
            val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
            val to = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val fixes = HomingDatabase.get(context).dao().pointsBetween(owner, from, to)
                .map { Fix(it.time, it.latitude, it.longitude, it.accuracyM, solid = LocationPointEntity.isSolid(it.source, it.accuracyM), speedMps = it.speedMps) }
            val zones = places.map(PlaceStore::zoneOf)
            Timeline.build(
                fixes, zones,
                CorrectionStore.forDay(context, owner, from, to, zones),
                CorrectionStore.falseSpots(context, owner, zones),
            )
        }
        value = null
        val built = load()
        value = built
        // Then redraw the journeys along the roads they followed (reading the map's roads can take a moment).
        value = withContext(Dispatchers.Default) { alongRoads(context, built) }
        if (daysAgo > 0) return@produceState
        // Today carries on while it's open, but holds still while an entry is being corrected.
        HomingDatabase.get(context).dao().latestPointFlow(owner).map { it?.time }.distinctUntilChanged().drop(1).conflate().collect {
            snapshotFlow { fixing }.first { it == null }
            val fresh = withContext(Dispatchers.Default) { alongRoads(context, load()) }
            if (fixing == null && fresh != value) value = fresh
            delay(LIVE_TIMELINE_MS)
        }
    }
    val routeFor by rememberUpdatedState(onRoute)
    LaunchedEffect(entries) {
        val list = entries ?: return@LaunchedEffect
        routeFor(
            app.homing.map.DayRoute(
                "$owner-$daysAgo",
                list.filterIsInstance<TimelineEntry.Journey>().map { it.path },
                list.filterIsInstance<TimelineEntry.Visit>().map { it.latitude to it.longitude },
                starts = list.filterIsInstance<TimelineEntry.Journey>().map { it.start },
            ),
        )
    }
    val app = context.applicationContext
    fun correct(list: List<TimelineEntry>, index: Int, place: PlaceEntity?) {
        // "Didn't happen" between two visits to the same place means being there all along.
        val zone = place?.let(PlaceStore::zoneOf) ?: Timeline.placeForRemoval(list, index)
        val (start, end) = Timeline.correctionSpan(list, index, zone)
        // A wrong stop at no marked place is worth learning: rough readings there won't be trusted again.
        val visit = list[index] as? TimelineEntry.Visit
        val spot = visit?.takeIf { it.zone == null }?.let { it.latitude to it.longitude }
        fixing = null
        val whose = owner
        scope.launch {
            CorrectionStore.add(app, whose, start, end, zone?.id, spot)
            refresh++
        }
    }
    MapSheet("Timeline", onClose, normalFraction = 0.62f) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip(partnerName, owner == LocationPointEntity.OWNER_PARTNER) { owner = LocationPointEntity.OWNER_PARTNER }
            Chip("You", owner == LocationPointEntity.OWNER_ME) { owner = LocationPointEntity.OWNER_ME }
        }
        Spacer(Modifier.height(10.dp))
        val days = rememberLazyListState()
        TickOnScroll(days)
        LazyRow(state = days, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                            is TimelineEntry.Visit -> Column {
                                VisitRow(
                                    entry, live = daysAgo == 0, onFocus, onMarkPlace,
                                    canFix = true,
                                    onFix = { fixing = if (fixing == index) null else index },
                                    onUndo = { scope.launch { CorrectionStore.undo(app, owner, entry.start, entry.end); refresh++ } },
                                )
                                if (fixing == index) {
                                    FixChooser(
                                        places,
                                        onPlace = { correct(list, index, it) },
                                        onNotThere = { correct(list, index, null) },
                                        onNewPlace = (entry.zone == null).takeIf { it }?.let {
                                            { fixing = null; onMarkPlace(entry.latitude, entry.longitude) }
                                        },
                                    )
                                }
                            }
                            is TimelineEntry.Journey -> JourneyRow(entry, picked?.start == entry.start) { onJourney(entry) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VisitRow(
    visit: TimelineEntry.Visit,
    live: Boolean,
    onFocus: (Double, Double) -> Unit,
    onMarkPlace: (Double, Double) -> Unit,
    canFix: Boolean,
    onFix: () -> Unit,
    onUndo: () -> Unit,
) {
    val ongoing = visit.ongoing && live
    val minutes = ((if (ongoing) System.currentTimeMillis() else visit.end) - visit.start) / 60_000
    Row(
        Modifier.tactile { onFocus(visit.latitude, visit.longitude) }.fillMaxWidth().clip(RoundedCornerShape(18.dp)).padding(vertical = 8.dp),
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
                (if (ongoing) "Since ${clock(visit.start)}" else "${clock(visit.start)} – ${clock(visit.end)}") + " · " + length(minutes) +
                    if (visit.corrected) " · corrected" else "",
                style = MaterialTheme.typography.bodySmall, color = HomingColors.TextMuted,
            )
        }
        when {
            canFix && visit.corrected -> QuietButton("Undo", onUndo, color = HomingColors.Blush)
            canFix -> QuietButton("Fix", onFix, color = HomingColors.Blush)
            visit.zone == null -> QuietButton("Mark", { onMarkPlace(visit.latitude, visit.longitude) }, color = HomingColors.Blush)
        }
    }
}

/** The way walked since [from], drawn just as the timeline draws it, so both phones show the same line. */
internal suspend fun walkedWay(context: android.content.Context, owner: String, from: Long): List<List<Pair<Double, Double>>> {
    val dao = HomingDatabase.get(context).dao()
    val to = System.currentTimeMillis() + 60_000
    val fixes = dao.pointsBetween(owner, from, to)
        .map { Fix(it.time, it.latitude, it.longitude, it.accuracyM, solid = LocationPointEntity.isSolid(it.source, it.accuracyM), speedMps = it.speedMps) }
    val zones = dao.places().map(PlaceStore::zoneOf)
    val entries = Timeline.build(fixes, zones, CorrectionStore.forDay(context, owner, from, to, zones), CorrectionStore.falseSpots(context, owner, zones))
    return alongRoads(context, entries).filterIsInstance<TimelineEntry.Journey>().map { it.path }.filter { it.size >= 2 }
}

/** Today's timeline refreshes at most this often while it's open. */
private const val LIVE_TIMELINE_MS = 10_000L

/** Everything a journey's line depends on besides the map. */
private data class Drawing(val journey: TimelineEntry.Journey, val from: app.homing.places.Zone?, val to: app.homing.places.Zone?, val closed: List<Pair<Double, Double>>)

/** Journeys already drawn, so a timeline that refreshes only works out the one still going on. */
private val drawn = object : LinkedHashMap<Drawing, TimelineEntry.Journey>(32, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Drawing, TimelineEntry.Journey>?) = size > 60
}

/** Journeys redrawn along the roads they followed, from the offline map; as they were if there's no map. */
private suspend fun alongRoads(context: android.content.Context, entries: List<TimelineEntry>): List<TimelineEntry> {
    val map = app.homing.map.Roads.of(app.homing.map.MapFile.location(context.filesDir)) ?: return entries
    val roads = app.homing.places.OpenRoads(map, app.homing.places.ClosedRoadStore.flow(context).first().map { it.latitude to it.longitude })
    return entries.mapIndexed { i, e ->
        if (e !is TimelineEntry.Journey || e.path.size < 2) return@mapIndexed e
        val from = (entries.getOrNull(i - 1) as? TimelineEntry.Visit)?.zone
        val to = (entries.getOrNull(i + 1) as? TimelineEntry.Visit)?.zone
        val key = Drawing(e, from, to, roads.closed)
        synchronized(drawn) { drawn[key] } ?: runCatching {
            // The streets around the readings, and in between where they're far apart.
            val along = e.path.zipWithNext().flatMap { (a, b) ->
                val steps = (LocationPolicy.distanceM(a.first, a.second, b.first, b.second) / 300).toInt().coerceIn(0, 200)
                (0..steps).map { i -> (a.first + (b.first - a.first) * i / (steps + 1)) to (a.second + (b.second - a.second) * i / (steps + 1)) }
            } + e.path.last()
            val near = roads.near(along, 200.0) ?: return@runCatching e
            val seconds = ((e.end - e.start) / 1000.0).coerceAtLeast(1.0)
            val path = Trace.draw(
                e.readings, e.path.first().takeIf { e.fromStop }, e.path.last().takeIf { e.toStop },
                near, RoadMatch.modeFor(e.distanceM / seconds), from, to, roads::inBuilding,
            )
            val metres = path.zipWithNext().sumOf { (a, b) -> LocationPolicy.distanceM(a.first, a.second, b.first, b.second) }
            e.copy(path = path, distanceM = metres).also { synchronized(drawn) { drawn[key] = it } }
        }.getOrDefault(e)
    }
}

/** "Where were you really?": one of your places, or "Didn't happen" (GPS error). */
@Composable
private fun FixChooser(places: List<PlaceEntity>, onPlace: (PlaceEntity) -> Unit, onNotThere: () -> Unit, onNewPlace: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(start = 28.dp, bottom = 10.dp)) {
        Text("Where were you really?", style = MaterialTheme.typography.bodySmall, color = HomingColors.TextMuted)
        Spacer(Modifier.height(6.dp))
        val choices = rememberLazyListState()
        TickOnScroll(choices)
        LazyRow(state = choices, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(places, key = { _, p -> p.id }) { _, place -> Chip("At ${place.name}", false) { onPlace(place) } }
            item { Chip("Didn't happen", false, onNotThere) }
            if (onNewPlace != null) item { Chip("Real: mark as a new place", false, onNewPlace) }
        }
    }
}

@Composable
private fun JourneyRow(journey: TimelineEntry.Journey, picked: Boolean, onPick: () -> Unit) {
    val bar by androidx.compose.animation.animateColorAsState(
        if (picked) HomingColors.Pink else HomingColors.Blush.copy(alpha = 0.35f), label = "journey",
    )
    val barWidth by androidx.compose.animation.core.animateDpAsState(if (picked) 4.dp else 2.dp, label = "journeyWidth")
    Row(
        Modifier.tactile(onClick = onPick).fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .padding(start = 6.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(barWidth).height(28.dp).clip(RoundedCornerShape(50)).background(bar))
        Spacer(Modifier.width(22.dp - barWidth))
        val km = journey.distanceM / 1000
        Text(
            "${if (km < 1) "${journey.distanceM.roundToInt()} m" else String.format(Locale.UK, "%.1f km", km)} · " +
                length((journey.end - journey.start) / 60_000) + " · ${clock(journey.start)}–${clock(journey.end)}",
            style = MaterialTheme.typography.bodySmall, color = if (picked) HomingColors.Blush else HomingColors.TextMuted,
        )
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier.tactile(onClick = onClick)
            .clip(shape)
            .background(if (selected) Brush.horizontalGradient(listOf(HomingColors.Pink, HomingColors.Magenta)) else Brush.linearGradient(listOf(HomingColors.inset, HomingColors.inset)))
            .border(1.dp, HomingColors.Outline, shape)
            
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

/**
 * Combining two places into one: first pick the other place, then which name and alerts to keep.
 * The circles of both are kept (up to 8 in all).
 */
@Composable
fun CombineSheet(
    place: PlaceEntity,
    other: PlaceEntity?,
    places: List<PlaceEntity>,
    onPick: (PlaceEntity) -> Unit,
    onCombine: (detailsFrom: PlaceEntity) -> Unit,
    onCancel: () -> Unit,
) {
    MapSheet("Combine ${place.name}", onCancel, normalFraction = 0.62f) {
        val mine = PlaceStore.circlesOf(place).size
        if (other == null) {
            Text(
                "Combine with:",
                style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
            )
            Spacer(Modifier.height(12.dp))
            val others = places.filter { it.id != place.id }
            if (others.isEmpty()) Text("There are no other places yet.", style = MaterialTheme.typography.bodyMedium)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
                itemsIndexed(others, key = { _, p -> p.id }) { index, candidate ->
                    val total = mine + PlaceStore.circlesOf(candidate).size
                    Appear(index) {
                        PlaceRow(
                            title = candidate.name,
                            detail = if (total <= Circle.MAX_PER_PLACE) "$total circles together" else "Too many circles together ($total of ${Circle.MAX_PER_PLACE})",
                            highlighted = false,
                            onClick = { if (total <= Circle.MAX_PER_PLACE) onPick(candidate) },
                        )
                    }
                }
            }
        } else {
            Text(
                "Which name and alerts should the combined place keep?",
                style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
            )
            Spacer(Modifier.height(12.dp))
            listOf(place, other).forEach { choice ->
                PlaceRow(
                    title = "Keep \"${choice.name}\"",
                    detail = when {
                        choice.notifyArrive && choice.notifyLeave -> "Alerts for arriving and leaving"
                        choice.notifyArrive -> "Alert on arriving"
                        choice.notifyLeave -> "Alert on leaving"
                        else -> "No alerts"
                    },
                    highlighted = false,
                    onClick = { onCombine(choice) },
                )
                Spacer(Modifier.height(10.dp))
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}
