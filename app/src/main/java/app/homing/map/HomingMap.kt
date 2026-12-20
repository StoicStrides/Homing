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
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Point
import java.io.File
import kotlin.math.cos
import kotlin.math.pow

private const val PINK = "#F0388F"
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
    recenterKey: Int,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mapView = remember {
        MapLibre.getInstance(context)
        MapView(context).apply { onCreate(null) }
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    val marker = remember { MarkerAnimator() }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> { mapView.onResume(); marker.resumePulse() }
                Lifecycle.Event.ON_PAUSE -> { mapView.onPause(); marker.pausePulse() }
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            marker.release()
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
            m.uiSettings.isRotateGesturesEnabled = true
            m.setMinZoomPreference(4.0)
            m.setMaxZoomPreference(18.5)
            m.cameraPosition = CameraPosition.Builder().target(LatLng(info.centerLat, info.centerLon)).zoom(5.2).build()
            m.setStyle(Style.Builder().fromJson(styleJson(context, mapFile))) { loaded ->
                marker.attach(loaded)
                style = loaded
            }
        }
        onDispose { }
    }

    // Move the dot when a new fix arrives, and centre on it the first time.
    var centred by remember { mutableStateOf(false) }
    LaunchedEffect(me, style) {
        val m = map ?: return@LaunchedEffect
        if (style == null || me == null) return@LaunchedEffect
        val stale = System.currentTimeMillis() - me.time > STALE_AFTER_MS
        marker.moveTo(me.latitude, me.longitude, me.accuracyM, stale)
        if (!centred) {
            centred = true
            m.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(me.latitude, me.longitude), 15.0), 1200)
        }
    }

    LaunchedEffect(recenterKey) {
        if (recenterKey == 0) return@LaunchedEffect
        val m = map ?: return@LaunchedEffect
        val target = me?.let { LatLng(it.latitude, it.longitude) } ?: LatLng(info.centerLat, info.centerLon)
        m.animateCamera(CameraUpdateFactory.newCameraPosition(
            CameraPosition.Builder().target(target).zoom(if (me != null) 15.5 else 5.2).bearing(0.0).tilt(0.0).build(),
        ), 900)
    }

    AndroidView(factory = { mapView }, modifier = modifier)
}

private fun styleJson(context: Context, mapFile: File): String =
    context.assets.open("map/style.json").bufferedReader().use { it.readText() }
        .replace("{{MAP_URL}}", "pmtiles://file://${mapFile.absolutePath}")

/** Draws and animates this phone's dot: an accuracy halo, a pulsing ring and a solid centre. */
private class MarkerAnimator {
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
                PropertyFactory.circleRadius(9f + 18f * t),
                PropertyFactory.circleOpacity(if (stale) 0f else 0.45f * (1f - t)),
            )
        }
    }

    fun attach(style: Style) {
        val src = GeoJsonSource("me")
        style.addSource(src)
        val acc = CircleLayer("me-accuracy", "me").withProperties(
            PropertyFactory.circleColor(PINK),
            PropertyFactory.circleOpacity(0.10f),
            PropertyFactory.circleStrokeColor(PINK),
            PropertyFactory.circleStrokeOpacity(0.25f),
            PropertyFactory.circleStrokeWidth(1f),
            PropertyFactory.circlePitchAlignment("map"),
        )
        val ring = CircleLayer("me-pulse", "me").withProperties(
            PropertyFactory.circleColor(PINK),
            PropertyFactory.circleOpacity(0f),
            PropertyFactory.circleRadius(9f),
        )
        val centre = CircleLayer("me-dot", "me").withProperties(
            PropertyFactory.circleColor(PINK),
            PropertyFactory.circleRadius(8f),
            PropertyFactory.circleStrokeColor("#FFFFFF"),
            PropertyFactory.circleStrokeWidth(2.5f),
        )
        style.addLayer(acc)
        style.addLayer(ring)
        style.addLayer(centre)
        source = src
        accuracy = acc
        pulse = ring
        dot = centre
        if (!pulseAnimator.isStarted) pulseAnimator.start()
    }

    fun moveTo(lat: Double, lon: Double, accuracyM: Float, isStale: Boolean) {
        stale = isStale
        dot?.setProperties(PropertyFactory.circleColor(if (isStale) STALE else PINK))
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
