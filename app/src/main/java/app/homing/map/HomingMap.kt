package app.homing.map

import android.animation.ValueAnimator
import android.content.Context
import android.view.animation.DecelerateInterpolator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.homing.data.LocationPointEntity
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import androidx.compose.runtime.rememberUpdatedState
import app.homing.data.PlaceEntity
import java.io.File
import kotlin.math.cos
import kotlin.math.pow

private const val PINK = "#F0388F"
private const val BLUSH = "#FF8CC6"
private const val STALE = "#6E6778"
private const val STALE_AFTER_MS = 20 * 60_000L

/**
 * The offline map. Tiles come from the map file on the phone and labels from the app's own fonts,
 * so drawing it never uses the network. Shows this phone's position as a pink dot.
 */
@Composable
fun HomingMap(
    mapFile: File,
    info: MapFile.Info,
    me: LocationPointEntity?,
    partner: LocationPointEntity?,
    partnerName: String,
    recenterKey: Int,
    modifier: Modifier = Modifier,
    places: List<PlaceEntity> = emptyList(),
    occupied: Set<String> = emptySet(),
    focus: MapFocus? = null,
    onLongPress: (latitude: Double, longitude: Double) -> Unit = { _, _ -> },
) {
    val longPress by rememberUpdatedState(onLongPress)
    val placeLayers = remember { PlaceLayers() }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mapView = remember {
        MapLibre.getInstance(context)
        MapView(context).apply { onCreate(null) }
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    val marker = remember { MarkerAnimator("me", PINK, dotRadius = 8f, label = null) }
    val partnerMarker = remember(partnerName) {
        MarkerAnimator("partner", BLUSH, dotRadius = 13f, label = partnerName.trim().take(1).uppercase().ifEmpty { "♥" })
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> { mapView.onResume(); marker.resumePulse(); partnerMarker.resumePulse() }
                Lifecycle.Event.ON_PAUSE -> { mapView.onPause(); marker.pausePulse(); partnerMarker.pausePulse() }
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            placeLayers.release()
            marker.release()
            partnerMarker.release()
            mapView.onDestroy()
        }
    }

    DisposableEffect(mapFile.absolutePath) {
        mapView.getMapAsync { m ->
            map = m
            m.uiSettings.isLogoEnabled = false
            // The map data credit is shown in Settings instead of a button on the map.
            m.uiSettings.isAttributionEnabled = false
            m.uiSettings.isCompassEnabled = true
            // Top right, below the status bar: it only appears when the map is rotated, and tapping it points north again.
            val density = context.resources.displayMetrics.density
            m.uiSettings.compassGravity = android.view.Gravity.TOP or android.view.Gravity.END
            m.uiSettings.setCompassMargins(0, (76 * density).toInt(), (20 * density).toInt(), 0)
            m.uiSettings.isRotateGesturesEnabled = true
            m.setMinZoomPreference(4.0)
            m.setMaxZoomPreference(18.5)
            m.cameraPosition = CameraPosition.Builder().target(LatLng(info.centerLat, info.centerLon)).zoom(5.2).build()
            m.addOnMapLongClickListener { point ->
                longPress(point.latitude, point.longitude)
                true
            }
            m.setStyle(Style.Builder().fromJson(styleJson(context, mapFile))) { loaded ->
                placeLayers.attach(loaded)
                marker.attach(loaded)
                partnerMarker.attach(loaded)
                style = loaded
            }
        }
        onDispose { }
    }

    // Move the dots when new fixes arrive, and frame them the first time.
    var centred by remember { mutableStateOf(false) }
    LaunchedEffect(me, partner, style) {
        val m = map ?: return@LaunchedEffect
        if (style == null) return@LaunchedEffect
        val now = System.currentTimeMillis()
        me?.let { marker.moveTo(it.latitude, it.longitude, it.accuracyM, now - it.time > STALE_AFTER_MS) }
        partner?.let { partnerMarker.moveTo(it.latitude, it.longitude, it.accuracyM, now - it.time > STALE_AFTER_MS) }
        if (!centred && (me != null || partner != null)) {
            centred = true
            frame(m, me, partner, info, 1200)
        }
    }

    LaunchedEffect(places, occupied, style) {
        if (style != null) placeLayers.show(places, occupied)
    }

    LaunchedEffect(focus) {
        val m = map ?: return@LaunchedEffect
        val f = focus ?: return@LaunchedEffect
        m.animateCamera(
            CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(LatLng(f.latitude, f.longitude)).zoom(f.zoom).build()),
            900,
        )
    }

    LaunchedEffect(recenterKey) {
        if (recenterKey == 0) return@LaunchedEffect
        val m = map ?: return@LaunchedEffect
        frame(m, me, partner, info, 900)
    }

    AndroidView(factory = { mapView }, modifier = modifier)
}

/** Asks the map to fly to a spot; a new [key] repeats it. */
data class MapFocus(val latitude: Double, val longitude: Double, val zoom: Double = 16.0, val key: Long = System.nanoTime())

/**
 * Marked places: a soft pink circle with the name. A place someone is at fills a little more,
 * easing in over a second.
 */
private class PlaceLayers {
    private var circles: GeoJsonSource? = null
    private var labels: GeoJsonSource? = null
    private var fill: FillLayer? = null
    private var occupiedNow: Set<String> = emptySet()
    private var animator: ValueAnimator? = null

    fun attach(style: Style) {
        val c = GeoJsonSource("places")
        val l = GeoJsonSource("place-labels")
        style.addSource(c)
        style.addSource(l)
        val f = FillLayer("places-fill", "places").withProperties(
            PropertyFactory.fillColor(PINK),
            PropertyFactory.fillOpacity(0.10f),
        )
        style.addLayer(f)
        style.addLayer(
            LineLayer("places-outline", "places").withProperties(
                PropertyFactory.lineColor(BLUSH),
                PropertyFactory.lineOpacity(0.55f),
                PropertyFactory.lineWidth(1.2f),
                PropertyFactory.lineDasharray(arrayOf(2f, 2f)),
            ),
        )
        style.addLayer(
            SymbolLayer("places-label", "place-labels").withProperties(
                PropertyFactory.textField(Expression.get("name")),
                PropertyFactory.textFont(arrayOf("Inter-Medium")),
                PropertyFactory.textSize(12f),
                PropertyFactory.textColor(BLUSH),
                PropertyFactory.textHaloColor("#07070A"),
                PropertyFactory.textHaloWidth(1.4f),
                PropertyFactory.textAllowOverlap(false),
            ),
        )
        circles = c
        labels = l
        fill = f
    }

    fun show(places: List<PlaceEntity>, occupied: Set<String>) {
        circles?.setGeoJson(
            FeatureCollection.fromFeatures(
                places.map { place ->
                    Feature.fromGeometry(circle(place.latitude, place.longitude, place.radiusM.toDouble())).apply {
                        addStringProperty("id", place.id)
                    }
                },
            ),
        )
        labels?.setGeoJson(
            FeatureCollection.fromFeatures(
                places.map { Feature.fromGeometry(Point.fromLngLat(it.longitude, it.latitude)).apply { addStringProperty("name", it.name) } },
            ),
        )
        if (occupied == occupiedNow) return
        val entering = occupied - occupiedNow
        occupiedNow = occupied
        animator?.cancel()
        animator = ValueAnimator.ofFloat(if (entering.isEmpty()) 1f else 0f, 1f).apply {
            duration = 1000
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                fill?.setProperties(
                    PropertyFactory.fillOpacity(
                        Expression.switchCase(
                            Expression.`in`(Expression.get("id"), Expression.literal(occupied.toTypedArray())),
                            Expression.literal(0.10f + 0.14f * t),
                            Expression.literal(0.10f),
                        ),
                    ),
                )
            }
            start()
        }
    }

    fun release() {
        animator?.cancel()
    }

    /** A circle of [radiusM] metres as a 64-sided polygon. */
    private fun circle(lat: Double, lon: Double, radiusM: Double): Polygon {
        val dLat = radiusM / 111_320.0
        val dLon = radiusM / (111_320.0 * cos(Math.toRadians(lat)))
        val ring = (0..64).map { i ->
            val a = 2 * Math.PI * i / 64
            Point.fromLngLat(lon + dLon * kotlin.math.sin(a), lat + dLat * cos(a))
        }
        return Polygon.fromLngLats(listOf(ring))
    }
}

/** Shows both of you if both positions are known, otherwise whoever is known, otherwise the whole map. */
private fun frame(m: MapLibreMap, me: LocationPointEntity?, partner: LocationPointEntity?, info: MapFile.Info, durationMs: Int) {
    val points = listOfNotNull(me, partner).map { LatLng(it.latitude, it.longitude) }
    val update = when {
        points.size == 2 && LocationPolicyDistance.between(points[0], points[1]) > 150 ->
            CameraUpdateFactory.newLatLngBounds(LatLngBounds.Builder().includes(points).build(), 160, 260, 160, 520)
        points.isNotEmpty() -> CameraUpdateFactory.newCameraPosition(
            CameraPosition.Builder().target(points.first()).zoom(15.5).bearing(0.0).tilt(0.0).build(),
        )
        else -> CameraUpdateFactory.newLatLngZoom(LatLng(info.centerLat, info.centerLon), 5.2)
    }
    m.animateCamera(update, durationMs)
}

private object LocationPolicyDistance {
    fun between(a: LatLng, b: LatLng) = app.homing.location.LocationPolicy.distanceM(a.latitude, a.longitude, b.latitude, b.longitude)
}

private fun styleJson(context: Context, mapFile: File): String =
    context.assets.open("map/style.json").bufferedReader().use { it.readText() }
        .replace("{{MAP_URL}}", "pmtiles://file://${mapFile.absolutePath}")

/** Draws and animates a person's dot: an accuracy halo, a pulsing ring, a solid centre and an optional initial. */
private class MarkerAnimator(private val id: String, private val colour: String, private val dotRadius: Float, private val label: String?) {
    private var source: GeoJsonSource? = null
    private var pulse: CircleLayer? = null
    private var accuracy: CircleLayer? = null
    private var dot: CircleLayer? = null
    private var current: Pair<Double, Double>? = null
    private var glide: ValueAnimator? = null
    private var stale = false

    private val pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1800
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener { a ->
            val t = a.animatedValue as Float
            pulse?.setProperties(
                PropertyFactory.circleRadius(dotRadius + 1f + 18f * t),
                PropertyFactory.circleOpacity(if (stale) 0f else 0.45f * (1f - t)),
            )
        }
    }

    fun attach(style: Style) {
        val src = GeoJsonSource(id)
        style.addSource(src)
        val acc = CircleLayer("$id-accuracy", id).withProperties(
            PropertyFactory.circleColor(colour),
            PropertyFactory.circleOpacity(0.10f),
            PropertyFactory.circleStrokeColor(colour),
            PropertyFactory.circleStrokeOpacity(0.25f),
            PropertyFactory.circleStrokeWidth(1f),
            PropertyFactory.circlePitchAlignment("map"),
        )
        val ring = CircleLayer("$id-pulse", id).withProperties(
            PropertyFactory.circleColor(colour),
            PropertyFactory.circleOpacity(0f),
            PropertyFactory.circleRadius(dotRadius + 1f),
        )
        val centre = CircleLayer("$id-dot", id).withProperties(
            PropertyFactory.circleColor(colour),
            PropertyFactory.circleRadius(dotRadius),
            PropertyFactory.circleStrokeColor("#FFFFFF"),
            PropertyFactory.circleStrokeWidth(2.5f),
        )
        style.addLayer(acc)
        style.addLayer(ring)
        style.addLayer(centre)
        label?.let {
            style.addLayer(
                SymbolLayer("$id-label", id).withProperties(
                    PropertyFactory.textField(it),
                    PropertyFactory.textFont(arrayOf("Inter-Medium")),
                    PropertyFactory.textSize(13f),
                    PropertyFactory.textColor("#07070A"),
                    PropertyFactory.textAllowOverlap(true),
                    PropertyFactory.textIgnorePlacement(true),
                ),
            )
        }
        source = src
        accuracy = acc
        pulse = ring
        dot = centre
        if (!pulseAnimator.isStarted) pulseAnimator.start()
    }

    fun moveTo(lat: Double, lon: Double, accuracyM: Float, isStale: Boolean) {
        stale = isStale
        dot?.setProperties(PropertyFactory.circleColor(if (isStale) STALE else colour))
        accuracy?.setProperties(PropertyFactory.circleRadius(accuracyRadius(lat, accuracyM)))
        val from = current
        glide?.cancel()
        if (from == null) {
            set(lat, lon)
            return
        }
        glide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1200
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                val t = (a.animatedValue as Float).toDouble()
                set(from.first + (lat - from.first) * t, from.second + (lon - from.second) * t)
            }
            start()
        }
    }

    private fun set(lat: Double, lon: Double) {
        current = lat to lon
        source?.setGeoJson(Point.fromLngLat(lon, lat))
    }

    /** Converts an accuracy in metres to an on-screen radius that scales correctly with zoom. */
    private fun accuracyRadius(lat: Double, metres: Float): Expression {
        val metresPerPixelAtZoom0 = 156_543.03 * cos(Math.toRadians(lat))
        val r0 = metres / metresPerPixelAtZoom0
        return Expression.interpolate(
            Expression.exponential(2), Expression.zoom(),
            Expression.stop(0, r0),
            Expression.stop(22, r0 * 2.0.pow(22)),
        )
    }

    fun pausePulse() = pulseAnimator.pause()
    fun resumePulse() = pulseAnimator.resume()

    fun release() {
        glide?.cancel()
        pulseAnimator.cancel()
    }
}
