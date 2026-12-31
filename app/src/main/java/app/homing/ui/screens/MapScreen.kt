package app.homing.ui.screens

import app.homing.places.Fix as PlaceFix
import app.homing.places.Steady
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import app.homing.ui.glass.Depth
import app.homing.ui.glass.GlassOver
import app.homing.ui.glass.LocalBehind
import app.homing.ui.glass.lightsUp
import app.homing.ui.glass.pane
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.Brush
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import app.homing.ui.PulseRings
import app.homing.ui.tactile
import app.homing.safety.Reliability
import app.homing.safety.Find
import app.homing.location.LocationPolicy
import app.homing.safety.SosController
import app.homing.safety.WalkController
import app.homing.data.SafetyStore
import app.homing.data.HomingDatabase
import android.graphics.Bitmap
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.animation.core.tween
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import app.homing.data.ItemEntity
import app.homing.data.PresenceEntity
import app.homing.items.ItemStore
import app.homing.items.Pictures
import app.homing.map.MapItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import app.homing.places.PlaceStore
import app.homing.map.MapFocus
import app.homing.map.DayRoute
import app.homing.places.TimelineEntry
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.Canvas
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.homing.data.LocationPointEntity
import app.homing.data.PartnerEntity
import app.homing.data.SharingStateEntity
import app.homing.location.LocationService
import app.homing.location.MotionMode
import app.homing.location.SharingStatus
import app.homing.transport.LinkStatus
import app.homing.transport.OnionKeys
import app.homing.transport.TorLink
import app.homing.map.HomingMap
import app.homing.map.MapFile
import app.homing.ui.GradientButton
import app.homing.ui.HomingCard
import app.homing.ui.QuietButton
import app.homing.ui.theme.HomingColors
import kotlinx.coroutines.delay
import app.homing.map.Roads
import app.homing.places.ClosedRoadStore
import app.homing.places.ClosedRoads
import app.homing.places.Glide
import app.homing.places.OpenRoads
import app.homing.places.RoadMatch
import app.homing.safety.Watch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.lifecycle.repeatOnLifecycle
import java.io.File

/** A place or item being edited, kept in memory only while Homing is locked. */
private var keptDraft: PlacePanel? = null

@Composable
fun MapScreen(
    partner: PartnerEntity,
    mapFile: File,
    mapInfo: MapFile.Info?,
    me: LocationPointEntity?,
    partnerPoint: LocationPointEntity?,
    partnerPaused: Boolean,
    link: LinkStatus,
    torState: TorLink.State,
    myCode: String?,
    onScanPartner: () -> Unit,
    sharing: SharingStateEntity?,
    status: SharingStatus,
    importProgress: Float?,
    importError: String?,
    onImportMap: (Uri) -> Unit,
    onEnableSharing: () -> Unit,
    onPauseChange: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    unlockedWithDuress: Boolean = false,
) {
    var recenter by remember { mutableIntStateOf(0) }
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val places by remember { PlaceStore.placesFlow(app) }.collectAsState(initial = emptyList())
    val presence by remember { PlaceStore.presenceFlow(app) }.collectAsState(initial = emptyList())
    val items by remember { ItemStore.itemsFlow(app) }.collectAsState(initial = emptyList())
    // While this map is open, both phones send positions every few seconds when moving (see Watch).
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            try {
                // Renew straight away whenever the link comes up, so the other phone hears promptly.
                LocationService.link.map { it.state == LinkStatus.State.CONNECTED }.distinctUntilChanged().collectLatest {
                    while (true) {
                        Watch.renew(app)
                        delay(Watch.RENEW_MS)
                    }
                }
            } finally {
                withContext(NonCancellable) { Watch.end(app) }
            }
        }
    }
    // Markers glide between readings that come every few seconds, along the roads in the offline map.
    val closedRoads by remember { ClosedRoadStore.flow(app) }.collectAsState(initial = emptyList())
    val roads by produceState<OpenRoads?>(null, mapFile, closedRoads) {
        value = withContext(Dispatchers.IO) { Roads.of(mapFile)?.let { r -> OpenRoads(r, closedRoads.map { it.latitude to it.longitude }) } }
    }
    val shownMe by produceState<Pair<LocationPointEntity?, Glide?>>(me to null, me, roads) { value = me to planGlide(app, me, roads) }
    val shownPartner by produceState<Pair<LocationPointEntity?, Glide?>>(partnerPoint to null, partnerPoint, roads) {
        value = partnerPoint to planGlide(app, partnerPoint, roads)
    }
    // Pictures start from the last ones decoded, so reopening the map never flashes the letters first.
    val pictureRows by remember { ItemStore.picturesFlow(app) }.collectAsState(initial = null)
    val pictures by produceState(Pictures.lastDecoded, pictureRows) {
        val rows = pictureRows ?: return@produceState
        value = withContext(Dispatchers.Default) { Pictures.decodeAll(rows) }
    }
    val safety by remember { SafetyStore.flow(app) }.collectAsState(initial = null)
    // The routes of walks in progress, drawn as a line.
    val trails by produceState(emptyList<List<Pair<Double, Double>>>(), safety?.walkActive, safety?.partnerWalkActive, me?.time, partnerPoint?.time) {
        val s = safety
        value = if (s == null) emptyList() else withContext(Dispatchers.IO) {
            val dao = HomingDatabase.get(app).dao()
            val now = System.currentTimeMillis() + 60_000
            listOfNotNull(
                if (s.walkActive) dao.pointsBetween(LocationPointEntity.OWNER_ME, s.walkStartedAt - 60_000, now) else null,
                if (s.partnerWalkActive) dao.pointsBetween(LocationPointEntity.OWNER_PARTNER, s.partnerWalkStartedAt - 60_000, now) else null,
            ).map { points ->
                // Without the stray readings, like the timeline.
                Steady.keep(
                    points.map {
                        PlaceFix(it.time, it.latitude, it.longitude, it.accuracyM, solid = LocationPointEntity.isSolid(it.source, it.accuracyM), speedMps = it.speedMps)
                    },
                ).map { it.latitude to it.longitude }
            }.filter { it.size >= 2 }
        }
    }
    // Homing locks when you switch apps; a place or item half made is still there when you're back.
    var panel by remember { mutableStateOf(keptDraft ?: PlacePanel.None) }
    LaunchedEffect(Unit) { snapshotFlow { panel }.collect { p -> keptDraft = p.takeIf { it is PlacePanel.Edit || it is PlacePanel.EditItem } } }
    // Whose timeline opens: your partner's from the menu, or whoever's card it was opened from.
    var timelineOwner by remember { mutableStateOf(LocationPointEntity.OWNER_PARTNER) }
    val liveUntil by LocationService.live.collectAsState()
    var focus by remember { mutableStateOf<MapFocus?>(null) }
    // A small pin for the timeline stop being looked at; gone once the timeline closes.
    var pin by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    // The timeline's day drawn on the map, a journey picked from it, and the last day framed.
    var route by remember { mutableStateOf<DayRoute?>(null) }
    var picked by remember { mutableStateOf<TimelineEntry.Journey?>(null) }
    var framedRoute by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(panel) {
        if (panel != PlacePanel.Timeline) {
            pin = null
            route = null
            picked = null
        }
        if (panel == PlacePanel.None) framedRoute = null
    }
    var dragging by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    BackHandler(panel != PlacePanel.None) {
        panel = when (val p = panel) {
            is PlacePanel.Edit -> p.returnTo
            is PlacePanel.Combine -> p.returnTo
            is PlacePanel.EditItem -> PlacePanel.Items
            else -> PlacePanel.None
        }
    }
    val draft = (panel as? PlacePanel.Edit)?.draft
    val shownPlaces = if (draft != null) places.filter { it.id != draft.id } + draft.preview() else places
    fun placeOf(owner: String) = presence.firstOrNull { it.owner == owner }
    fun placeName(id: String?) = id?.let { pid -> places.firstOrNull { it.id == pid }?.name }
    val partnerInitial = partner.displayName.trim().take(1).uppercase().ifEmpty { "♥" }
    val myBadge = remember(pictures[ItemStore.AVATAR_ME]) {
        pictures[ItemStore.AVATAR_ME]?.let { Pictures.badge(context, it, null, null, 0, 30f) }
    }
    // Until the pictures have loaded once, show nothing new rather than the letter in place of a picture.
    val partnerBadge = remember(pictures[ItemStore.AVATAR_PARTNER], partnerInitial, pictureRows == null) {
        if (pictureRows == null && pictures.isEmpty()) null
        else Pictures.badge(context, pictures[ItemStore.AVATAR_PARTNER], null, partnerInitial, 0xFFFF8CC6.toInt(), 34f)
    }
    val mapItems = remember(items, pictures) {
        items.filter { it.holder == ItemEntity.HOLDER_NONE && it.leftLatitude != null && it.leftLongitude != null }.map {
            MapItem(
                it.id, it.leftLatitude!!, it.leftLongitude!!,
                Pictures.badge(context, pictures[ItemStore.itemKey(it.id)], it.emoji, null, 0xFF201E27.toInt(), 26f, ring = 0xFFFF8CC6.toInt()),
            )
        }
    }
    // Controls step back while you move the map, and return when it settles.
    val controlsAlpha by animateFloatAsState(if (dragging) 0.15f else 1f, tween(if (dragging) 150 else 400), label = "controls")

    val map: (@Composable () -> Unit)? = if (mapInfo == null) null else {
        {
            HomingMap(
                mapFile, mapInfo, shownMe.first, shownPartner.first, recenter, Modifier.fillMaxSize(),
                myGlide = shownMe.second,
                partnerGlide = shownPartner.second,
                places = shownPlaces,
                occupied = presence.mapNotNull { it.placeId }.toSet(),
                focus = focus,
                highlight = draft?.takeIf { it.circles.size > 1 }?.selectedCircle,
                myBadge = myBadge,
                partnerBadge = partnerBadge,
                items = mapItems,
                closedRoads = closedRoads,
                trails = trails,
                pin = pin,
                // By start time: the journey's own line changes as it's fitted to the roads, or still going on.
                route = route?.let { r -> r.copy(selected = picked?.let { p -> r.journeys.getOrNull(r.starts.indexOf(p.start)) }) },
                onLongPress = { lat, lon ->
                    val current = panel
                    panel = when {
                        current is PlacePanel.Edit -> current.copy(draft = current.draft.addCircle(lat, lon))
                        current == PlacePanel.None || current == PlacePanel.Places -> PlacePanel.Edit(PlaceDraft.new(lat, lon), returnTo = current)
                        else -> current
                    }
                },
                onTap = { lat, lon ->
                    val current = panel
                    when {
                        current is PlacePanel.Edit -> panel = current.copy(draft = current.draft.selectAt(lat, lon))
                        // Tapping the map closes a card or list (but not the timeline or an editor, which you look at the map with).
                        current is PlacePanel.Person || current == PlacePanel.Places || current == PlacePanel.Items ||
                            current == PlacePanel.Walk -> panel = PlacePanel.None
                        current == PlacePanel.None || current is PlacePanel.Spot -> {
                            // A tap on a marked place, or anywhere else: what can be done there.
                            val hit = places
                                .map { it to PlaceStore.zoneOf(it).edgeDistance(lat, lon) }
                                .filter { (_, d) -> d <= 0 }
                                .minByOrNull { it.second }?.first
                            panel = PlacePanel.Spot(lat, lon, hit?.id)
                        }
                    }
                },
                onPersonTap = { owner -> if (draft == null) panel = PlacePanel.Person(owner) },
                onGesture = { dragging = it },
            )
        }
    }
    GlassOver(Modifier.fillMaxSize(), map) {
        if (mapInfo == null) AddMapPrompt(importProgress, importError, onImportMap, Modifier.align(Alignment.Center))

        val myWalkEta = rememberWalkEta(safety?.walkActive == true, safety?.walkDestinationId.orEmpty(), places, me, roads)
        SafetyBanners(
            partner, unlockedWithDuress,
            Modifier.align(Alignment.TopCenter).widthIn(max = 640.dp).statusBarsPadding().padding(start = 16.dp, end = 16.dp, top = 16.dp),
            placeName = ::placeName,
            onOpenWalk = { panel = PlacePanel.Walk },
            partnerEta = rememberWalkEta(safety?.partnerWalkActive == true, safety?.partnerWalkDestinationId.orEmpty(), places, partnerPoint, roads),
            myEta = myWalkEta,
        )

        AnimatedContent(
            targetState = panel,
            contentKey = { it::class },
            transitionSpec = {
                (slideInVertically(spring(stiffness = Spring.StiffnessMediumLow)) { it / 3 } + fadeIn()) togetherWith
                    (slideOutVertically { it / 3 } + fadeOut())
            },
            modifier = Modifier.align(Alignment.BottomCenter),
            label = "bottom",
        ) { current ->
            when (current) {
                PlacePanel.None -> Column(Modifier.widthIn(max = 640.dp).navigationBarsPadding().padding(16.dp).graphicsLayer { alpha = controlsAlpha }) {
                    val needsSetup = sharing?.enabled != true ||
                        !(LocationService.hasLocationPermission(context) || LocationService.hasApproximatePermission(context))
                    when {
                        needsSetup -> SharingSetupCard(onEnableSharing).also { Spacer(Modifier.height(12.dp)) }
                        OnionKeys.parse(partner.onionAddress) == null ->
                            ConnectPhonesCard(partner, myCode, onScanPartner).also { Spacer(Modifier.height(12.dp)) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SosMapButton()
                        Spacer(Modifier.width(10.dp))
                        PartnerBar(
                            partner, partnerPoint, partnerPaused, link, placeName(placeOf(LocationPointEntity.OWNER_PARTNER)?.placeId),
                            pictures[ItemStore.AVATAR_PARTNER], status, Modifier.weight(1f),
                            live = liveUntil > System.currentTimeMillis(),
                        ) { panel = PlacePanel.Person(LocationPointEntity.OWNER_PARTNER) }
                        Spacer(Modifier.width(10.dp))
                        RoundButton("Menu", { menuOpen = true }) { MenuIcon() }
                    }
                }
                is PlacePanel.Person -> PersonSheet(
                    journeyEta = rememberJourneyEta(places, if (current.owner == LocationPointEntity.OWNER_ME) me else partnerPoint, roads),
                    owner = current.owner, partner = partner, me = me, partnerPoint = partnerPoint, partnerPaused = partnerPaused,
                    link = link, torState = torState, status = status,
                    presence = placeOf(current.owner), placeName = placeName(placeOf(current.owner)?.placeId),
                    picture = pictures[if (current.owner == LocationPointEntity.OWNER_ME) ItemStore.AVATAR_ME else ItemStore.AVATAR_PARTNER],
                    items = items.filter { it.holder == if (current.owner == LocationPointEntity.OWNER_ME) ItemEntity.HOLDER_ME else ItemEntity.HOLDER_PARTNER },
                    pictures = pictures,
                    onPauseChange = onPauseChange,
                    onItem = { panel = PlacePanel.EditItem(ItemDraft.of(it)) },
                    onAllItems = { panel = PlacePanel.Items },
                    onShowOnMap = { point -> focus = MapFocus(point.latitude, point.longitude) },
                    onTimeline = {
                        timelineOwner = current.owner
                        panel = PlacePanel.Timeline
                    },
                    onClose = { panel = PlacePanel.None },
                )
                PlacePanel.Places -> PlacesSheet(
                    places, presence, partner.displayName,
                    onEdit = { place ->
                        focus = MapFocus(place.latitude, place.longitude)
                        panel = PlacePanel.Edit(PlaceDraft.of(place), returnTo = PlacePanel.Places)
                    },
                    onClose = { panel = PlacePanel.None },
                )
                PlacePanel.Timeline -> TimelineSheet(
                    partner.displayName, places,
                    onFocus = { lat, lon ->
                        focus = MapFocus(lat, lon)
                        pin = lat to lon
                        picked = null
                    },
                    onRoute = { r ->
                        if (r.key != route?.key) picked = null
                        route = r
                        // Show the whole day once each time a person or day is chosen.
                        if (r.key != framedRoute) {
                            framedRoute = r.key
                            MapFocus.around(r.allPoints(), TIMELINE_SHEET)?.let { focus = it }
                        }
                    },
                    onJourney = { j ->
                        picked = j
                        pin = null
                        MapFocus.around(j.path, TIMELINE_SHEET)?.let { focus = it }
                    },
                    picked = picked,
                    onMarkPlace = { lat, lon ->
                        focus = MapFocus(lat, lon)
                        panel = PlacePanel.Edit(PlaceDraft.new(lat, lon), returnTo = PlacePanel.Timeline)
                    },
                    onClose = { panel = PlacePanel.None },
                    initialOwner = timelineOwner,
                )
                is PlacePanel.Edit -> {
                    val editing = (panel as? PlacePanel.Edit) ?: current
                    PlaceEditorSheet(
                        editing.draft, partner.displayName,
                        onChange = { panel = editing.copy(draft = it) },
                        onSave = {
                            val d = editing.draft
                            SosController.scope.launch { PlaceStore.save(app, d.id, d.name, d.circles, d.notifyArrive, d.notifyLeave) }
                            panel = editing.returnTo
                        },
                        onDelete = {
                            editing.draft.id?.let { id -> SosController.scope.launch { PlaceStore.delete(app, id) } }
                            panel = editing.returnTo
                        },
                        onCancel = { panel = editing.returnTo },
                        onCombine = editing.draft.id?.takeIf { places.size > 1 }?.let { id ->
                            { panel = PlacePanel.Combine(id, null, editing.returnTo) }
                        },
                    )
                }
                is PlacePanel.Combine -> {
                    val combining = (panel as? PlacePanel.Combine) ?: current
                    val place = places.firstOrNull { it.id == combining.placeId }
                    if (place == null) {
                        LaunchedEffect(Unit) { panel = combining.returnTo }
                    } else {
                        CombineSheet(
                            place, places.firstOrNull { it.id == combining.otherId }, places,
                            onPick = { panel = combining.copy(otherId = it.id) },
                            onCombine = { detailsFrom ->
                                val other = places.firstOrNull { it.id == combining.otherId }
                                if (other != null) SosController.scope.launch { PlaceStore.combine(app, place, other, detailsFrom) }
                                panel = combining.returnTo
                            },
                            onCancel = { panel = combining.returnTo },
                        )
                    }
                }
                is PlacePanel.Spot -> {
                    val place = places.firstOrNull { it.id == current.placeId }
                    val here = if (place == null) emptyList() else buildList {
                        if (placeOf(LocationPointEntity.OWNER_ME)?.placeId == place.id) add("You're here")
                        if (placeOf(LocationPointEntity.OWNER_PARTNER)?.placeId == place.id) add("${partner.displayName} is here")
                    }
                    val closure = closedRoads.map { it to LocationPolicy.distanceM(it.latitude, it.longitude, current.latitude, current.longitude) }
                        .filter { (_, d) -> d <= ClosedRoads.REOPEN_M }.minByOrNull { it.second }?.first
                    val street by produceState<Pair<Double, Double>?>(null, current.latitude, current.longitude, roads) {
                        value = withContext(Dispatchers.IO) {
                            runCatching {
                                roads?.near(listOf(current.latitude to current.longitude), 40.0)?.let { ClosedRoads.streetAt(it, current.latitude, current.longitude) }
                            }.getOrNull()
                        }
                    }
                    SpotSheet(
                        current.latitude, current.longitude, place, here,
                        distanceFromMeM = me?.let { LocationPolicy.distanceM(it.latitude, it.longitude, current.latitude, current.longitude) },
                        walkActive = safety?.walkActive == true,
                        onWalk = {
                            val destination = place?.id ?: WalkController.spotDestination(current.latitude, current.longitude)
                            scope.launch { SosController.run { WalkController.start(app, destination) } }
                            panel = PlacePanel.Walk
                        },
                        onOpenWalk = { panel = PlacePanel.Walk },
                        onEditPlace = { panel = PlacePanel.Edit(PlaceDraft.of(it), returnTo = PlacePanel.None) },
                        onMarkPlace = { panel = PlacePanel.Edit(PlaceDraft.new(current.latitude, current.longitude), returnTo = PlacePanel.None) },
                        onClose = { panel = PlacePanel.None },
                        onCloseRoad = street?.let { (lat, lon) ->
                            {
                                SosController.scope.launch { ClosedRoadStore.close(app, lat, lon) }
                                panel = PlacePanel.None
                            }
                        },
                        onReopenRoad = closure?.let {
                            {
                                SosController.scope.launch { ClosedRoadStore.reopen(app, it.id) }
                                panel = PlacePanel.None
                            }
                        },
                    )
                }
                PlacePanel.Walk -> safety?.let { WalkSheet(it, places, partner.displayName, myWalkEta) { panel = PlacePanel.None } }
                PlacePanel.Items -> ItemsSheet(
                    items, pictures, partner.displayName, places,
                    onEdit = { panel = PlacePanel.EditItem(ItemDraft.of(it)) },
                    onAdd = { panel = PlacePanel.EditItem(ItemDraft(null)) },
                    onClose = { panel = PlacePanel.None },
                )
                is PlacePanel.EditItem -> {
                    val editing = (panel as? PlacePanel.EditItem) ?: current
                    ItemEditorSheet(
                        editing.draft,
                        existingPicture = editing.draft.id?.let { pictures[ItemStore.itemKey(it)] },
                        partnerName = partner.displayName,
                        herePlace = placeName(placeOf(LocationPointEntity.OWNER_ME)?.placeId),
                        onChange = { panel = PlacePanel.EditItem(it) },
                        onSave = {
                            val d = editing.draft
                            SosController.scope.launch { saveItemDraft(app, d) }
                            panel = PlacePanel.Items
                        },
                        onDelete = {
                            editing.draft.id?.let { id -> SosController.scope.launch { ItemStore.delete(app, id) } }
                            panel = PlacePanel.Items
                        },
                        onCancel = { panel = PlacePanel.Items },
                    )
                }
            }
        }
        MapMenu(
            menuOpen, { menuOpen = false },
            listOf(
                "Me" to { panel = PlacePanel.Person(LocationPointEntity.OWNER_ME) },
                "Walk me" to { panel = PlacePanel.Walk },
                "Update my location" to {
                    LocationService.updateNow(context)
                    panel = PlacePanel.Person(LocationPointEntity.OWNER_ME)
                },
                "Timeline" to {
                    timelineOwner = LocationPointEntity.OWNER_PARTNER
                    panel = PlacePanel.Timeline
                },
                "Places" to { panel = PlacePanel.Places },
                "Items" to { panel = PlacePanel.Items },
                "Show us both" to { recenter++ },
                "Settings" to onOpenSettings,
            ),
        )
    }
}

/** Three short lines: the menu button's icon. */
@Composable
private fun MenuIcon() {
    Canvas(Modifier.size(20.dp)) {
        val stroke = size.minDimension * 0.1f
        listOf(0.3f, 0.5f, 0.7f).forEachIndexed { i, y ->
            val inset = if (i == 1) size.width * 0.18f else size.width * 0.1f
            drawLine(HomingColors.Text, Offset(inset, size.height * y), Offset(size.width - inset, size.height * y), stroke, cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun MapMenu(open: Boolean, onDismiss: () -> Unit, entries: List<Pair<String, () -> Unit>>) {
    // Springs open from the menu button's corner, with its entries following one after another.
    val visible = remember { MutableTransitionState(false) }
    visible.targetState = open
    if (!visible.currentState && !visible.targetState) return
    BackHandler(open, onDismiss)
    // Not a popup: that's a window of its own, where glass can't see the map.
    Box(Modifier.fillMaxSize().then(if (!open) Modifier else Modifier.pointerInput(Unit) { detectTapGestures { onDismiss() } }), Alignment.BottomCenter) {
        Box(
            // Just above the menu button, wherever that is.
            Modifier.widthIn(max = 640.dp).fillMaxWidth().statusBarsPadding().navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 76.dp),
            Alignment.BottomEnd,
        ) {
            AnimatedVisibility(
                visibleState = visible,
                enter = scaleIn(spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow), initialScale = 0.6f, transformOrigin = TransformOrigin(1f, 1f)) +
                    fadeIn(tween(120)),
                exit = scaleOut(tween(140), targetScale = 0.85f, transformOrigin = TransformOrigin(1f, 1f)) + fadeOut(tween(140)),
            ) {
                val shape = RoundedCornerShape(24.dp)
                Column(
                    Modifier
                        .width(220.dp)
                        .pane(
                            24.dp,
                            Modifier.shadow(24.dp, shape, ambientColor = HomingColors.Pink, spotColor = HomingColors.Pink)
                                .clip(shape)
                                .background(Brush.verticalGradient(listOf(HomingColors.SurfaceRaised, HomingColors.Surface)))
                                .border(1.dp, HomingColors.Outline, shape),
                            Depth.CARD,
                            halo = HomingColors.Pink.copy(alpha = 0.13f),
                        )
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 8.dp),
                ) {
                    entries.forEachIndexed { index, (label, action) ->
                        val appear = remember { Animatable(0f) }
                        LaunchedEffect(Unit) {
                            delay(25L * index)
                            appear.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow))
                        }
                        Text(
                            label,
                            style = MaterialTheme.typography.bodyLarge,
                            color = HomingColors.Text,
                            modifier = Modifier
                                .tactile { onDismiss(); action() }
                                .graphicsLayer {
                                    alpha = appear.value
                                    translationX = (1f - appear.value) * 24.dp.toPx()
                                }
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 13.dp),
                        )
                    }
                }
            }
        }
    }
}

/** The one line of status on the map: your partner, where they are and how recently. Tap for more. */
@Composable
private fun PartnerBar(
    partner: PartnerEntity,
    point: LocationPointEntity?,
    paused: Boolean,
    link: LinkStatus,
    place: String?,
    picture: Bitmap?,
    status: SharingStatus,
    modifier: Modifier,
    live: Boolean = false,
    onClick: () -> Unit,
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
    val lastHeard = listOfNotNull(link.lastContact, point?.time).maxOrNull()
    val connected = link.state == LinkStatus.State.CONNECTED
    val lost = !connected && !paused && lastHeard != null && now - lastHeard >= LOST_CONTACT_MIN * 60_000
    val text = when {
        paused -> "${partner.displayName} paused sharing"
        point != null -> (place?.let { "At $it" } ?: "Updated") + " · " + ago(point.time, now)
        else -> "Waiting for ${partner.displayName}"
    }
    val shape = RoundedCornerShape(50)
    val touch = remember { MutableInteractionSource() }
    val glassy = LocalBehind.current != null
    Row(
        modifier.tactile(pressedScale = if (glassy) 1.025f else 0.95f, touch = touch, onClick = onClick)
            .height(48.dp)
            .pane(
                24.dp,
                Modifier.shadow(12.dp, shape)
                    .clip(shape)
                    .background(HomingColors.Surface.copy(alpha = 0.92f))
                    .border(1.dp, if (lost) HomingColors.Alert.copy(alpha = 0.6f) else HomingColors.Outline, shape),
                edge = HomingColors.Alert.copy(alpha = 0.6f).takeIf { lost },
            )
            .then(if (glassy) Modifier.lightsUp(touch) else Modifier)
            
            .padding(start = 6.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PulseRings(active = live, size = 40.dp) { Avatar(picture, partner.displayName.take(1).uppercase(), 36.dp) }
        Spacer(Modifier.width(10.dp))
        // New status rolls up into place rather than snapping.
        AnimatedContent(
            targetState = text,
            transitionSpec = {
                (slideInVertically(spring(stiffness = Spring.StiffnessMediumLow)) { it / 2 } + fadeIn(tween(220))) togetherWith
                    (slideOutVertically(tween(180)) { -it / 2 } + fadeOut(tween(160)))
            },
            modifier = Modifier.weight(1f),
            label = "barText",
        ) { shown -> Text(shown, style = MaterialTheme.typography.bodyLarge, maxLines = 1) }
        // Your own sharing, as a single dot: pink and lit while sharing, dim when paused.
        LiveDot(active = !status.paused && status.running && !status.locationOff)
    }
}

/** A person's card: where they are, battery, connection, what they have with them. */
@Composable
private fun PersonSheet(
    owner: String,
    partner: PartnerEntity,
    me: LocationPointEntity?,
    partnerPoint: LocationPointEntity?,
    partnerPaused: Boolean,
    link: LinkStatus,
    torState: TorLink.State,
    status: SharingStatus,
    presence: PresenceEntity?,
    placeName: String?,
    picture: Bitmap?,
    items: List<ItemEntity>,
    pictures: Map<String, Bitmap>,
    onPauseChange: (Boolean) -> Unit,
    onItem: (ItemEntity) -> Unit,
    onAllItems: () -> Unit,
    onShowOnMap: (LocationPointEntity) -> Unit,
    onTimeline: () -> Unit,
    onClose: () -> Unit,
    journeyEta: String? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isMe = owner == LocationPointEntity.OWNER_ME
    val point = if (isMe) me else partnerPoint
    val name = if (isMe) "You" else partner.displayName
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val bytes = withContext(Dispatchers.IO) { Pictures.fromUri(context, uri) }
                if (bytes != null) ItemStore.setPicture(context.applicationContext, ItemStore.AVATAR_ME, bytes)
            }
        }
    }
    val live by LocationService.live.collectAsState()
    val requestedAt by Find.requestedAt.collectAsState()
    LaunchedEffect(live, requestedAt) { while (true) { delay(5_000); now = System.currentTimeMillis() } }
    MapSheet(name, onClose) {
        Column(Modifier.padding(bottom = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PulseRings(active = live > now, size = 84.dp) {
                    Avatar(
                        picture, if (isMe) "★" else partner.displayName.take(1).uppercase(), 64.dp,
                        if (isMe) HomingColors.Pink else HomingColors.Blush,
                        Modifier.tactile(enabled = isMe) { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    )
                }
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            placeName != null && presence != null -> "At $placeName since ${clockTime(presence.since)}"
                            journeyEta != null -> journeyEta
                            point != null -> "Not at a marked place"
                            else -> "No location yet"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        if (isMe) lastUpdate(me, now, status) else partnerDetail(partner, partnerPoint, partnerPaused, link, torState, now),
                        style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
                    )
                }
            }
            if (isMe) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    QuietButton(if (picture != null) "Change picture" else "Add a picture", {
                        pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }, color = HomingColors.Blush)
                    if (picture != null) QuietButton("Remove", { scope.launch { ItemStore.setPicture(context.applicationContext, ItemStore.AVATAR_ME, null) } })
                    Spacer(Modifier.weight(1f))
                    QuietButton(if (status.paused) "Resume sharing" else "Pause sharing", { onPauseChange(!status.paused) }, color = HomingColors.Blush)
                }
            }
            Row {
                point?.let { QuietButton("Show on map", { onShowOnMap(it) }, color = HomingColors.Blush) }
                QuietButton("Timeline", onTimeline, color = HomingColors.Blush)
            }
            if (!isMe) {
                val finding = live > now
                GradientButton(
                    if (finding) "Finding ${partner.displayName}…" else "Find ${partner.displayName} now",
                    { scope.launch { Find.request(context.applicationContext) } },
                    Modifier.fillMaxWidth(),
                )
                val line = when {
                    requestedAt == 0L || now - requestedAt > LocationService.LIVE_MS -> null
                    partnerPoint != null && partnerPoint.time >= requestedAt - 5_000 ->
                        "Live · ${ago(partnerPoint.time, now)} · until ${clockTime(live.coerceAtLeast(requestedAt + LocationService.LIVE_MS))}"
                    link.state != LinkStatus.State.CONNECTED -> "Asked ${clockTime(requestedAt)} · ${partner.displayName} offline"
                    else -> "Asked ${clockTime(requestedAt)} · waiting…"
                }
                line?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = HomingColors.TextMuted, modifier = Modifier.padding(top = 6.dp)) }
            }
            if (isMe && live > now) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Text("Live until ${clockTime(live)}", style = MaterialTheme.typography.bodyMedium, color = HomingColors.Blush, modifier = Modifier.weight(1f))
                    QuietButton("Stop", { LocationService.setLive(context, 0) })
                }
            }
            if (isMe) {
                val problems = remember(now) { Reliability.issues(context) }
                if (problems.isNotEmpty()) {
                    Text(
                        "${problems.first().title} · see Settings",
                        style = MaterialTheme.typography.bodySmall, color = HomingColors.Alert, modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
            if (isMe) {
                val manual by LocationService.manual.collectAsState()
                GradientButton(
                    if (manual is LocationService.ManualUpdate.Locating) "Finding you…" else "Update my location now",
                    { LocationService.updateNow(context) },
                    Modifier.fillMaxWidth(),
                    enabled = manual !is LocationService.ManualUpdate.Locating,
                )
                val line = when (val m = manual) {
                    is LocationService.ManualUpdate.Locating -> null
                    is LocationService.ManualUpdate.Done -> "Sent ${clockTime(m.at)} · ±${m.accuracyM.toInt()} m"
                    is LocationService.ManualUpdate.Failed -> m.reason
                    LocationService.ManualUpdate.Paused -> "Sharing paused"
                    LocationService.ManualUpdate.Idle -> null
                }
                line?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = HomingColors.TextMuted, modifier = Modifier.padding(top = 6.dp)) }
            }
            Spacer(Modifier.height(10.dp))
            Text(if (isMe) "With you" else "With ${partner.displayName}", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            if (items.isEmpty()) {
                Text("Nothing marked.", style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted)
            } else {
                ItemChips(items, pictures, onItem)
            }
            QuietButton("All items", onAllItems, color = HomingColors.Blush)
        }
    }
}

private fun clockTime(time: Long): String = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(time))

@Composable
private fun CrosshairIcon() {
    Canvas(Modifier.size(22.dp)) {
        val c = center
        val r = size.minDimension * 0.30f
        val stroke = size.minDimension * 0.09f
        drawCircle(HomingColors.Text, radius = r, center = c, style = Stroke(stroke))
        drawCircle(HomingColors.Pink, radius = r * 0.38f, center = c)
        val tick = size.minDimension * 0.5f
        drawLine(HomingColors.Text, Offset(c.x, c.y - tick), Offset(c.x, c.y - r), stroke)
        drawLine(HomingColors.Text, Offset(c.x, c.y + r), Offset(c.x, c.y + tick), stroke)
        drawLine(HomingColors.Text, Offset(c.x - tick, c.y), Offset(c.x - r, c.y), stroke)
        drawLine(HomingColors.Text, Offset(c.x + r, c.y), Offset(c.x + tick, c.y), stroke)
    }
}

@Composable
private fun RoundButton(label: String, onClick: () -> Unit, icon: @Composable () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val glassy = LocalBehind.current != null
    Box(
        Modifier.tactile(pressedScale = if (glassy) 1.08f else 0.95f, touch = touch, onClick = onClick)
            .size(48.dp)
            .pane(
                24.dp,
                Modifier.shadow(12.dp, CircleShape)
                    .clip(CircleShape)
                    .background(HomingColors.Surface.copy(alpha = 0.92f))
                    .border(1.dp, HomingColors.Outline, CircleShape),
            )
            .then(if (glassy) Modifier.lightsUp(touch) else Modifier)
            
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { icon() }
}

/** One more scan after updating, so each phone learns the other's private onion address. */
@Composable
private fun ConnectPhonesCard(partner: PartnerEntity, myCode: String?, onScan: () -> Unit) {
    HomingCard(modifier = Modifier.fillMaxWidth(), glow = true) {
        Text("Connect your phones", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            "Homing can now send your locations to each other. Hold your phones together once more: each of you scans the other's code.",
            style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
        )
        Spacer(Modifier.height(16.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { MyQrCode(myCode, 180) }
        Spacer(Modifier.height(16.dp))
        GradientButton("Scan ${partner.displayName}'s code", onScan, Modifier.fillMaxWidth())
    }
}

/** The second line of the partner's card: connection, battery or what's wrong. */
private fun partnerDetail(
    partner: PartnerEntity,
    point: LocationPointEntity?,
    paused: Boolean,
    link: LinkStatus,
    torState: TorLink.State,
    now: Long,
): String {
    val connected = link.state == LinkStatus.State.CONNECTED
    val lastHeard = listOfNotNull(link.lastContact, point?.time).maxOrNull()
    val silentMin = lastHeard?.let { (now - it) / 60_000 }
    val lostContact = !connected && silentMin != null && silentMin >= LOST_CONTACT_MIN && !paused
    val updated = point?.let { "${ago(it.time, now).replaceFirstChar { c -> c.uppercase() }} · ${it.batteryPercent}%" }
    return when {
        paused -> "Paused sharing"
        lostContact -> "No contact for ${duration(silentMin!!)}"
        connected -> updated ?: "Connected"
        torState == TorLink.State.STARTING -> "Connecting…"
        torState == TorLink.State.FAILED -> "Can't reach Tor · retrying"
        point == null -> "Waiting for ${partner.displayName}'s phone"
        else -> (updated?.let { "$it · " } ?: "") + "reconnecting"
    }
}

private const val LOST_CONTACT_MIN = 30L

/** How [point]'s marker should move until the next reading, if readings are coming every few seconds. */
private suspend fun planGlide(context: android.content.Context, point: LocationPointEntity?, roads: OpenRoads?): Glide? {
    point ?: return null
    if (System.currentTimeMillis() - point.time > RoadMatch.MAX_AGE_MS) return null
    return withContext(Dispatchers.Default) {
        runCatching {
            val recent = HomingDatabase.get(context).dao().pointsBetween(point.owner, point.time - 60_000, point.time + 1)
                .filter { it.time <= point.time }.takeLast(6)
                .map { RoadMatch.Reading(it.latitude, it.longitude, it.accuracyM, it.time, it.speedMps) }
            if (recent.size < 2 || recent.last().time != point.time || point.time - recent[recent.size - 2].time > RoadMatch.MAX_GAP_MS) {
                null
            } else {
                RoadMatch.glide(recent, roads?.near(listOf(point.latitude to point.longitude), 250.0), System.currentTimeMillis())
            }
        }.getOrNull()
    }
}

/** How much of the map the timeline sheet covers, so routes are framed above it. */
private const val TIMELINE_SHEET = 0.62f

private fun ago(time: Long, now: Long): String {
    val mins = ((now - time) / 60_000).coerceAtLeast(0)
    return if (mins < 1) "just now" else "${duration(mins)} ago"
}

private fun duration(mins: Long): String = when {
    mins < 60 -> "$mins min"
    mins < 24 * 60 -> "${mins / 60} h ${mins % 60} min"
    else -> "${mins / (24 * 60)} days"
}

private fun lastUpdate(me: LocationPointEntity?, now: Long, status: SharingStatus): String {
    if (me == null) {
        return when {
            status.locationOff || !status.gpsEnabled -> "Location is off"
            !status.preciseLocation -> "Approximate location only"
            status.satellitesInView == 0 -> "Searching for GPS…"
            else -> "GPS ${status.satellitesUsed}/${status.satellitesInView} satellites"
        }
    }
    val mins = ((now - me.time) / 60_000).coerceAtLeast(0)
    val ago = when {
        mins < 1 -> "just now"
        mins < 60 -> "$mins min ago"
        else -> "${mins / 60} h ${mins % 60} min ago"
    }
    val mode = when (status.mode) {
        MotionMode.MOVING -> "moving"
        MotionMode.STILL -> "still"
        MotionMode.LOW_BATTERY -> "battery saver"
    }
    val gps = if (status.locationOff || !status.gpsEnabled) " · location off" else ""
    return "${ago.replaceFirstChar { it.uppercase() }} · ${me.batteryPercent}% · $mode$gps"
}

@Composable
private fun LiveDot(active: Boolean) {
    val alpha by animateFloatAsState(if (active) 1f else 0.35f, label = "live")
    Box(
        Modifier.size(12.dp).shadow(if (active) 8.dp else 0.dp, CircleShape, ambientColor = HomingColors.Pink, spotColor = HomingColors.Pink)
            .clip(CircleShape).background(HomingColors.Pink.copy(alpha = alpha)),
    )
}

@Composable
private fun AddMapPrompt(progress: Float?, error: String?, onImport: (Uri) -> Unit, modifier: Modifier) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(onImport) }
    HomingCard(modifier = modifier.padding(24.dp).fillMaxWidth(), glow = true) {
        Text("Add the UK map", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text(
            "Homing's map works fully offline. Copy the map file (map.pmtiles, about 1 GB) onto this phone, then choose it here. It's copied into Homing, so you can delete the original afterwards.",
            style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
        )
        Spacer(Modifier.height(20.dp))
        if (progress != null) {
            Text("Copying map… ${(progress * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                color = HomingColors.Pink,
                trackColor = HomingColors.SurfaceRaised,
            )
        } else {
            error?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = HomingColors.Alert)
                Spacer(Modifier.height(12.dp))
            }
            GradientButton("Choose map file", { picker.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth())
        }
    }
}

private enum class SetupStep { LOCATION, BACKGROUND, NOTIFICATIONS, BATTERY, DONE }

private fun currentStep(context: Context): SetupStep {
    fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
    val power = context.getSystemService(PowerManager::class.java)
    return when {
        !granted(Manifest.permission.ACCESS_FINE_LOCATION) -> SetupStep.LOCATION
        !granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION) -> SetupStep.BACKGROUND
        Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS) -> SetupStep.NOTIFICATIONS
        !power.isIgnoringBatteryOptimizations(context.packageName) -> SetupStep.BATTERY
        else -> SetupStep.DONE
    }
}

/** Walks through the permissions location sharing needs, one at a time, explaining each. */
@SuppressLint("BatteryLife")
@Composable
private fun SharingSetupCard(onEnableSharing: () -> Unit) {
    val context = LocalContext.current
    var step by remember { mutableStateOf(currentStep(context)) }
    var batteryAsked by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        step = currentStep(context)
        onPauseOrDispose { }
    }
    val refresh: (Any) -> Unit = { step = currentStep(context) }
    val locationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions(), refresh)
    val singleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), refresh)

    val (title, body, button) = when (step) {
        SetupStep.LOCATION -> Triple(
            "Turn on location sharing",
            "Homing uses your phone's own GPS. Your location is stored encrypted on this phone and will only ever go to your partner.",
            "Allow location",
        )
        SetupStep.BACKGROUND -> Triple(
            "Allow all the time",
            "So Homing can keep sharing while your phone is in your pocket. On the next screen, choose \"Allow all the time\".",
            "Continue",
        )
        SetupStep.NOTIFICATIONS -> Triple(
            "Show the sharing notification",
            "A quiet notification shows whenever sharing is on, with a Pause button.",
            "Allow notifications",
        )
        SetupStep.BATTERY -> Triple(
            "Keep Homing running",
            "Some phones stop background apps to save battery. Allow Homing to run unrestricted so updates don't stop. On Samsung phones, also check Homing isn't in \"Sleeping apps\".",
            if (batteryAsked) "Check again" else "Allow",
        )
        SetupStep.DONE -> Triple("All set", "Everything Homing needs is allowed.", "Start sharing")
    }

    HomingCard(modifier = Modifier.fillMaxWidth(), glow = true) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted)
        Spacer(Modifier.height(16.dp))
        GradientButton(button, {
            when (step) {
                SetupStep.LOCATION -> locationLauncher.launch(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                )
                SetupStep.BACKGROUND -> singleLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                SetupStep.NOTIFICATIONS -> singleLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                SetupStep.BATTERY -> {
                    if (batteryAsked) {
                        step = currentStep(context)
                    } else {
                        batteryAsked = true
                        context.startActivity(
                            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")),
                        )
                    }
                }
                SetupStep.DONE -> onEnableSharing()
            }
        }, Modifier.fillMaxWidth())
        if (step == SetupStep.BATTERY) {
            Spacer(Modifier.height(4.dp))
            Text(
                "Skip for now",
                style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted, textAlign = TextAlign.Center,
                modifier = Modifier.tactile { onEnableSharing() }.fillMaxWidth().padding(12.dp),
            )
        }
    }
}
