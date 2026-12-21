package app.homing.ui.screens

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
import java.io.File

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
    val scope = rememberCoroutineScope()
    val places by remember { PlaceStore.placesFlow(context.applicationContext) }.collectAsState(initial = emptyList())
    val presence by remember { PlaceStore.presenceFlow(context.applicationContext) }.collectAsState(initial = emptyList())
    var panel by remember { mutableStateOf<PlacePanel>(PlacePanel.None) }
    var focus by remember { mutableStateOf<MapFocus?>(null) }
    BackHandler(panel != PlacePanel.None) {
        panel = (panel as? PlacePanel.Edit)?.returnTo ?: PlacePanel.None
    }
    val draft = (panel as? PlacePanel.Edit)?.draft
    val shownPlaces = if (draft != null) places.filter { it.id != draft.id } + draft.preview() else places
    fun placeName(owner: String) = presence.firstOrNull { it.owner == owner }?.placeId?.let { id -> places.firstOrNull { it.id == id }?.name }
    Box(Modifier.fillMaxSize()) {
        if (mapInfo != null) {
            HomingMap(
                mapFile, mapInfo, me, partnerPoint, partner.displayName, recenter, Modifier.fillMaxSize(),
                places = shownPlaces,
                occupied = presence.mapNotNull { it.placeId }.toSet(),
                focus = focus,
                onLongPress = { lat, lon ->
                    if (draft == null) panel = PlacePanel.Edit(PlaceDraft(null, "", lat, lon), returnTo = PlacePanel.None)
                },
            )
        } else {
            AddMapPrompt(importProgress, importError, onImportMap, Modifier.align(Alignment.Center))
        }

        // Settings, top left. The map's compass (shown only when the map is rotated) sits top right.
        Box(Modifier.statusBarsPadding().padding(16.dp)) {
            RoundButton("Settings", onOpenSettings) {
                Icon(Icons.Outlined.Settings, contentDescription = null, tint = HomingColors.Text, modifier = Modifier.size(22.dp))
            }
        }

        SafetyBanners(
            partner, unlockedWithDuress,
            Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(start = 16.dp, end = 16.dp, top = 76.dp),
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
                PlacePanel.None -> Column(Modifier.navigationBarsPadding().padding(16.dp)) {
                    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        SosMapButton()
                        Spacer(Modifier.width(10.dp))
                        MapPill("Timeline") { panel = PlacePanel.Timeline }
                        Spacer(Modifier.width(8.dp))
                        MapPill("Places") { panel = PlacePanel.Places }
                        Spacer(Modifier.weight(1f))
                        if (mapInfo != null) RoundButton("Centre the map", { recenter++ }) { CrosshairIcon() }
                    }
                    when {
                        sharing?.enabled != true || !(LocationService.hasLocationPermission(context) || LocationService.hasApproximatePermission(context)) ->
                            SharingSetupCard(onEnableSharing)
                        OnionKeys.parse(partner.onionAddress) == null -> ConnectPhonesCard(partner, myCode, onScanPartner)
                        else -> StatusPanel(
                            partner, me, partnerPoint, partnerPaused, link, torState, status, onPauseChange,
                            myPlace = placeName(LocationPointEntity.OWNER_ME),
                            partnerPlace = placeName(LocationPointEntity.OWNER_PARTNER),
                        )
                    }
                }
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
                    onFocus = { lat, lon -> focus = MapFocus(lat, lon) },
                    onMarkPlace = { lat, lon ->
                        focus = MapFocus(lat, lon)
                        panel = PlacePanel.Edit(PlaceDraft(null, "", lat, lon), returnTo = PlacePanel.Timeline)
                    },
                    onClose = { panel = PlacePanel.None },
                )
                is PlacePanel.Edit -> {
                    val editing = (panel as? PlacePanel.Edit) ?: current
                    PlaceEditorSheet(
                        editing.draft, partner.displayName,
                        onChange = { panel = editing.copy(draft = it) },
                        onSave = {
                            val d = editing.draft
                            scope.launch {
                                PlaceStore.save(context.applicationContext, d.id, d.name, d.latitude, d.longitude, d.radiusM, d.notifyArrive, d.notifyLeave)
                            }
                            panel = editing.returnTo
                        },
                        onDelete = {
                            editing.draft.id?.let { id -> scope.launch { PlaceStore.delete(context.applicationContext, id) } }
                            panel = editing.returnTo
                        },
                        onCancel = { panel = editing.returnTo },
                    )
                }
            }
        }
    }
}

/** A small frosted button on the map, beside the SOS button. */
@Composable
private fun MapPill(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .height(40.dp)
            .shadow(10.dp, RoundedCornerShape(50))
            .clip(RoundedCornerShape(50))
            .background(HomingColors.Surface.copy(alpha = 0.92f))
            .border(1.dp, HomingColors.Outline, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = HomingColors.Text)
    }
}

/** A location crosshair: a ring with four ticks and a centre dot. */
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
    Box(
        Modifier
            .size(48.dp)
            .shadow(12.dp, CircleShape)
            .clip(CircleShape)
            .background(HomingColors.Surface.copy(alpha = 0.92f))
            .border(1.dp, HomingColors.Outline, CircleShape)
            .clickable(onClick = onClick)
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

@Composable
private fun StatusPanel(
    partner: PartnerEntity,
    me: LocationPointEntity?,
    partnerPoint: LocationPointEntity?,
    partnerPaused: Boolean,
    link: LinkStatus,
    torState: TorLink.State,
    status: SharingStatus,
    onPauseChange: (Boolean) -> Unit,
    myPlace: String? = null,
    partnerPlace: String? = null,
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }

    AnimatedVisibility(shown, enter = slideInVertically { it / 2 } + fadeIn()) {
        HomingCard(modifier = Modifier.fillMaxWidth()) {
            PartnerRow(partner, partnerPoint, partnerPaused, link, torState, now, partnerPlace)
            Spacer(Modifier.height(14.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(HomingColors.Outline))
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                LiveDot(active = !status.paused && status.running)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            status.paused -> "Sharing paused"
                            !status.running -> "Starting…"
                            else -> "Sharing your location"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        (myPlace?.let { "At $it · " } ?: "") + lastUpdate(me, now, status),
                        style = MaterialTheme.typography.bodyMedium, color = HomingColors.TextMuted,
                    )
                }
                QuietButton(if (status.paused) "Resume" else "Pause", { onPauseChange(!status.paused) }, color = HomingColors.Blush)
            }
        }
    }
}

@Composable
private fun PartnerRow(
    partner: PartnerEntity,
    point: LocationPointEntity?,
    paused: Boolean,
    link: LinkStatus,
    torState: TorLink.State,
    now: Long,
    place: String? = null,
) {
    val connected = link.state == LinkStatus.State.CONNECTED
    val lastHeard = listOfNotNull(link.lastContact, point?.time).maxOrNull()
    val silentMin = lastHeard?.let { (now - it) / 60_000 }
    val lostContact = !connected && silentMin != null && silentMin >= LOST_CONTACT_MIN && !paused

    val headline = when {
        paused -> "${partner.displayName} paused sharing"
        point != null -> "${partner.displayName} · " + (place?.let { "at $it · " } ?: "") + ago(point.time, now)
        else -> partner.displayName
    }
    val detail = when {
        lostContact -> "No contact for ${duration(silentMin!!)}. Their phone may be off or out of signal."
        connected -> "Connected privately" + (point?.let { " · ${it.batteryPercent}% battery" } ?: "")
        torState == TorLink.State.STARTING -> "Connecting to the Tor network…"
        torState == TorLink.State.FAILED -> "Couldn't reach the Tor network. Retrying every minute."
        point == null -> "Waiting for ${partner.displayName}'s phone to connect"
        else -> "Last contact ${ago(lastHeard!!, now)} · reconnecting"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(28.dp).clip(CircleShape).background(if (lostContact) HomingColors.Alert else HomingColors.Blush),
            contentAlignment = Alignment.Center,
        ) {
            Text(partner.displayName.take(1).uppercase(), color = HomingColors.Midnight, style = MaterialTheme.typography.labelLarge)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(headline, style = MaterialTheme.typography.titleMedium)
            Text(
                detail, style = MaterialTheme.typography.bodyMedium,
                color = if (lostContact) HomingColors.Alert else HomingColors.TextMuted,
            )
        }
    }
}

private const val LOST_CONTACT_MIN = 30L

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
            !status.gpsEnabled -> "Location is turned off in your phone's settings."
            !status.preciseLocation -> "Homing only has approximate location. Allow precise location in its app settings."
            status.satellitesInView == 0 -> "Searching for GPS satellites. Being outdoors or by a window helps."
            else -> "Searching for GPS: ${status.satellitesUsed} of ${status.satellitesInView} satellites locked. Being outdoors helps."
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
    val gps = if (!status.gpsEnabled) " · location off" else ""
    return "Updated $ago · ${me.batteryPercent}% · $mode$gps"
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
                modifier = Modifier.fillMaxWidth().clickable { onEnableSharing() }.padding(12.dp),
            )
        }
    }
}
