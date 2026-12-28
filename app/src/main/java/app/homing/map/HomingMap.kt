package app.homing.map

import org.maplibre.android.maps.MapLibreMapOptions
import app.homing.ui.glass.Look
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.animation.DecelerateInterpolator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.homing.data.ClosedRoadEntity
import app.homing.data.LocationPointEntity
import app.homing.data.PlaceEntity
import app.homing.places.Circle
import app.homing.places.PlaceStore
import app.homing.ui.fps
import app.homing.ui.topRefreshRate
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.LinearRing
import org.locationtech.jts.operation.union.CascadedPolygonUnion
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiPolygon
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import java.io.File
import kotlin.math.cos
import kotlin.math.pow
import org.locationtech.jts.geom.Polygon as JtsPolygon

private const val PINK = "#F0388F"
private const val BLUSH = "#FF8CC6"
private const val STALE = "#6E6778"
private const val STALE_AFTER_MS = 20 * 60_000L

/** An item left somewhere, drawn as a small badge once zoomed in. */
data class MapItem(val id: String, val latitude: Double, val longitude: Double, val badge: Bitmap)

/**
 * The offline map. Tiles come from the map file on the phone and labels from the app's own fonts,
 * so drawing it never uses the network. Shows both people, marked places and items left somewhere.
 */
@Composable
fun HomingMap(
    mapFile: File,
    info: MapFile.Info,
    me: LocationPointEntity?,
    partner: LocationPointEntity?,
    recenterKey: Int,
    modifier: Modifier = Modifier,
    places: List<PlaceEntity> = emptyList(),
    occupied: Set<String> = emptySet(),
    focus: MapFocus? = null,
    /** A circle being edited, drawn brighter. */
    highlight: Circle? = null,
    myBadge: Bitmap? = null,
    partnerBadge: Bitmap? = null,
    items: List<MapItem> = emptyList(),
    closedRoads: List<ClosedRoadEntity> = emptyList(),
    /** Routes of walks in progress, as (latitude, longitude) lists. */
    trails: List<List<Pair<Double, Double>>> = emptyList(),
    /** A small marker for a spot being looked at, such as a timeline stop. */
    pin: Pair<Double, Double>? = null,
    /** The day's route while the timeline is open. */
    route: DayRoute? = null,
    /** How each marker moves between readings, while they're coming every few seconds. */
    myGlide: app.homing.places.Glide? = null,
    partnerGlide: app.homing.places.Glide? = null,
    onLongPress: (latitude: Double, longitude: Double) -> Unit = { _, _ -> },
    onTap: (latitude: Double, longitude: Double) -> Unit = { _, _ -> },
    onPersonTap: (owner: String) -> Unit = {},
    onGesture: (moving: Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val longPress by rememberUpdatedState(onLongPress)
    val tap by rememberUpdatedState(onTap)
    val personTap by rememberUpdatedState(onPersonTap)
    val gesture by rememberUpdatedState(onGesture)
    val mapView = remember {
        MapLibre.getInstance(context)
        // Glass can only bend what's drawn along with the rest of the screen, and not a map in a window of its own.
        (if (Look.glass) MapView(context, MapLibreMapOptions.createFromAttributes(context).textureMode(true)) else MapView(context)).apply {
            onCreate(null)
            // Let the map draw as fast as the screen refreshes (120 fps on a 120 Hz screen) while it moves.
            setMaximumFps(context.topRefreshRate().fps())
        }
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    val placeLayers = remember { PlaceLayers() }
    val itemLayer = remember { ItemLayer() }
    val closedLayer = remember { ClosedRoadLayer() }
    val trailLayer = remember { TrailLayer() }
    val pinLayer = remember { PinLayer() }
    val routeLayer = remember { RouteLayer() }
    val marker = remember { MarkerAnimator(LocationPointEntity.OWNER_ME, PINK, dotRadius = 8f, badgeSizeDp = 30f) }
    val partnerMarker = remember { MarkerAnimator(LocationPointEntity.OWNER_PARTNER, BLUSH, dotRadius = 13f, badgeSizeDp = 34f) }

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
            m.addOnMapClickListener { point ->
                val screen = m.projection.toScreenLocation(point)
                val slop = 22 * density
                val hit = m.queryRenderedFeatures(
                    RectF(screen.x - slop, screen.y - slop, screen.x + slop, screen.y + slop),
                    *MarkerAnimator.tappableLayers(LocationPointEntity.OWNER_PARTNER), *MarkerAnimator.tappableLayers(LocationPointEntity.OWNER_ME),
                ).firstNotNullOfOrNull { it.getStringProperty("owner") }
                if (hit != null) personTap(hit) else tap(point.latitude, point.longitude)
                true
            }
            m.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) gesture(true)
            }
            m.addOnCameraIdleListener { gesture(false) }
            m.setStyle(Style.Builder().fromJson(styleJson(context, mapFile))) { loaded ->
                placeLayers.attach(loaded)
                closedLayer.attach(loaded)
                trailLayer.attach(loaded)
                routeLayer.attach(loaded)
                itemLayer.attach(loaded)
                pinLayer.attach(loaded)
                marker.attach(loaded)
                partnerMarker.attach(loaded)
                style = loaded
            }
        }
        onDispose { }
    }

    // Move the people when new fixes arrive, and frame them the first time.
    var centred by remember { mutableStateOf(false) }
    LaunchedEffect(me, partner, myGlide, partnerGlide, style) {
        val m = map ?: return@LaunchedEffect
        if (style == null) return@LaunchedEffect
        val now = System.currentTimeMillis()
        me?.let { marker.moveTo(it.latitude, it.longitude, it.accuracyM, now - it.time > STALE_AFTER_MS, myGlide?.takeIf { g -> g.fixTime == it.time }) }
        partner?.let {
            partnerMarker.moveTo(it.latitude, it.longitude, it.accuracyM, now - it.time > STALE_AFTER_MS, partnerGlide?.takeIf { g -> g.fixTime == it.time })
        }
        if (!centred && (me != null || partner != null)) {
            centred = true
            frame(m, me, partner, info, 1200)
        }
    }

    LaunchedEffect(myBadge, partnerBadge, style) {
        val s = style ?: return@LaunchedEffect
        marker.setBadge(s, myBadge)
        partnerMarker.setBadge(s, partnerBadge)
    }

    LaunchedEffect(places, occupied, highlight, style) {
        if (style != null) placeLayers.show(places, occupied, highlight)
    }

    LaunchedEffect(closedRoads, style) {
        if (style != null) closedLayer.show(closedRoads)
    }

    LaunchedEffect(trails, style) {
        if (style != null) trailLayer.show(trails)
    }

    LaunchedEffect(route, style) {
        if (style != null) routeLayer.show(route)
    }

    LaunchedEffect(pin, style) {
        if (style != null) pinLayer.show(pin)
    }

    LaunchedEffect(items, style) {
        style?.let { itemLayer.show(it, items) }
    }

    LaunchedEffect(focus) {
        val m = map ?: return@LaunchedEffect
        val f = focus ?: return@LaunchedEffect
        if (f.spread() > 150) {
            // Fit the whole set of points into the part of the map above the sheet.
            val d = context.resources.displayMetrics.density
            val h = mapView.height
            val side = (40 * d).toInt()
            val top = (72 * d).toInt()
            var bottom = (h * f.bottomFraction + 24 * d).toInt()
            if (h - top - bottom < 140 * d) bottom = (h * 0.25f).toInt()
            val bounds = LatLngBounds.Builder().includes(f.bounds.map { LatLng(it.first, it.second) }).build()
            m.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, side, top, side, bottom), 900)
        } else {
            m.animateCamera(
                CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(LatLng(f.latitude, f.longitude)).zoom(f.zoom).build()),
                900,
            )
        }
    }

    LaunchedEffect(recenterKey) {
        if (recenterKey == 0) return@LaunchedEffect
        val m = map ?: return@LaunchedEffect
        frame(m, me, partner, info, 900)
    }

    AndroidView(factory = { mapView }, modifier = modifier)
}

/** Asks the map to fly to a spot; a new [key] repeats it. */
data class MapFocus(
    val latitude: Double,
    val longitude: Double,
    val zoom: Double = 16.0,
    val key: Long = System.nanoTime(),
    /** Points to fit on screen together, kept clear of a sheet covering [bottomFraction] of the map. */
    val bounds: List<Pair<Double, Double>> = emptyList(),
    val bottomFraction: Float = 0f,
) {
    /** Distance across [bounds] in metres. */
    fun spread(): Double {
        if (bounds.size < 2) return 0.0
        return app.homing.location.LocationPolicy.distanceM(
            bounds.minOf { it.first }, bounds.minOf { it.second }, bounds.maxOf { it.first }, bounds.maxOf { it.second },
        )
    }

    companion object {
        /** Frames [points]; a tight cluster just centres on them. */
        fun around(points: List<Pair<Double, Double>>, bottomFraction: Float): MapFocus? {
            if (points.isEmpty()) return null
            return MapFocus(points.sumOf { it.first } / points.size, points.sumOf { it.second } / points.size, bounds = points, bottomFraction = bottomFraction)
        }
    }
}

/**
 * A day's route from the timeline: each journey as a line, the stops between them, and optionally one
 * journey picked out. [key] names the person and day.
 */
data class DayRoute(
    val key: String,
    val journeys: List<List<Pair<Double, Double>>>,
    val stops: List<Pair<Double, Double>>,
    val selected: List<Pair<Double, Double>>? = null,
    /** When each of [journeys] began. */
    val starts: List<Long> = emptyList(),
) {
    fun allPoints() = journeys.flatten() + stops
}

/**
 * Marked places: a soft pink shape with the name. A place made of several circles is drawn as one
 * merged outline. A place someone is at fills a little more, easing in over a second.
 */
private class PlaceLayers {
    private var shapes: GeoJsonSource? = null
    private var labels: GeoJsonSource? = null
    private var selected: GeoJsonSource? = null
    private var fill: FillLayer? = null
    private var occupiedNow: Set<String>? = null
    private var animator: ValueAnimator? = null

    fun attach(style: Style) {
        val shapeSource = GeoJsonSource("places")
        val labelSource = GeoJsonSource("place-labels")
        val selectedSource = GeoJsonSource("place-selected")
        style.addSource(shapeSource)
        style.addSource(labelSource)
        style.addSource(selectedSource)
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
            LineLayer("place-selected-outline", "place-selected").withProperties(
                PropertyFactory.lineColor("#FFFFFF"),
                PropertyFactory.lineOpacity(0.9f),
                PropertyFactory.lineWidth(2f),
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
        shapes = shapeSource
        labels = labelSource
        selected = selectedSource
        fill = f
    }

    fun show(places: List<PlaceEntity>, occupied: Set<String>, highlight: Circle?) {
        shapes?.setGeoJson(
            FeatureCollection.fromFeatures(
                places.mapNotNull { place ->
                    val geometry = PlaceShapes.outline(PlaceStore.circlesOf(place)) ?: return@mapNotNull null
                    Feature.fromGeometry(geometry).apply { addStringProperty("id", place.id) }
                },
            ),
        )
        labels?.setGeoJson(
            FeatureCollection.fromFeatures(
                places.map {
                    val label = PlaceStore.circlesOf(it).maxBy { c -> c.radiusM }
                    Feature.fromGeometry(Point.fromLngLat(label.longitude, label.latitude)).apply { addStringProperty("name", it.name) }
                },
            ),
        )
        selected?.setGeoJson(
            FeatureCollection.fromFeatures(listOfNotNull(highlight?.let { c -> PlaceShapes.outline(listOf(c))?.let { Feature.fromGeometry(it) } })),
        )
        if (occupied == occupiedNow) return
        val entering = occupied - (occupiedNow ?: emptySet())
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
}

/** Turns a place's circles into one outline, merging any overlaps. */
internal object PlaceShapes {
    private val factory = GeometryFactory()

    fun outline(circles: List<Circle>): org.maplibre.geojson.Geometry? {
        val polygons = outlineRings(circles)
        return when (polygons.size) {
            0 -> null
            1 -> Polygon.fromLngLats(polygons[0].map { ring -> ring.map { Point.fromLngLat(it.second, it.first) } })
            else -> MultiPolygon.fromLngLats(polygons.map { p -> p.map { ring -> ring.map { Point.fromLngLat(it.second, it.first) } } })
        }
    }

    /** The merged outline as polygons, each a list of rings of (latitude, longitude); the first ring is the outside. */
    fun outlineRings(circles: List<Circle>): List<List<List<Pair<Double, Double>>>> {
        if (circles.isEmpty()) return emptyList()
        // Work in metres on a flat projection around the first circle; fine for a place a few km across.
        val lat0 = circles[0].latitude
        val lon0 = circles[0].longitude
        val mPerLat = 111_320.0
        val mPerLon = 111_320.0 * cos(Math.toRadians(lat0))
        val discs = circles.map { c ->
            factory.createPoint(Coordinate((c.longitude - lon0) * mPerLon, (c.latitude - lat0) * mPerLat)).buffer(c.radiusM.toDouble(), 16)
        }
        val union: Geometry = if (discs.size == 1) discs[0] else CascadedPolygonUnion.union(discs)
        fun ring(r: LinearRing) = r.coordinates.map { (lat0 + it.y / mPerLat) to (lon0 + it.x / mPerLon) }
        return (0 until union.numGeometries).map { union.getGeometryN(it) }.filterIsInstance<JtsPolygon>().map { p ->
            listOf(ring(p.exteriorRing)) + (0 until p.numInteriorRing).map { ring(p.getInteriorRingN(it)) }
        }
    }
}

/** A small grey cross on each closed road, only when zoomed in. */
private class ClosedRoadLayer {
    private var source: GeoJsonSource? = null

    fun attach(style: Style) {
        val src = GeoJsonSource("closed-roads")
        style.addSource(src)
        style.addImage("closed-road", cross())
        style.addLayer(
            SymbolLayer("closed-roads-layer", "closed-roads").withProperties(
                PropertyFactory.iconImage("closed-road"),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            ).apply { minZoom = 14.5f },
        )
        source = src
    }

    fun show(closed: List<ClosedRoadEntity>) {
        source?.setGeoJson(FeatureCollection.fromFeatures(closed.map { Feature.fromGeometry(Point.fromLngLat(it.longitude, it.latitude)) }))
    }

    private fun cross(): Bitmap {
        val density = android.content.res.Resources.getSystem().displayMetrics.density
        val size = (12 * density).toInt().coerceAtLeast(8)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        bitmap.density = android.content.res.Resources.getSystem().displayMetrics.densityDpi
        val canvas = Canvas(bitmap)
        val inset = 3 * density
        for ((width, colour) in listOf(4f to "#0D0C11", 1.8f to "#A9A3B0")) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeWidth = width * density
                color = android.graphics.Color.parseColor(colour)
            }
            canvas.drawLine(inset, inset, size - inset, size - inset, paint)
            canvas.drawLine(size - inset, inset, inset, size - inset, paint)
        }
        return bitmap
    }
}

/** A small white-ringed pink dot marking a spot, which pops in. */
private class PinLayer {
    private var source: GeoJsonSource? = null
    private var layer: CircleLayer? = null
    private var animator: ValueAnimator? = null

    fun attach(style: Style) {
        val src = GeoJsonSource("pin")
        style.addSource(src)
        val circle = CircleLayer("pin-dot", "pin").withProperties(
            PropertyFactory.circleColor(PINK),
            PropertyFactory.circleRadius(0f),
            PropertyFactory.circleStrokeColor("#FFFFFF"),
            PropertyFactory.circleStrokeWidth(2f),
        )
        style.addLayer(circle)
        source = src
        layer = circle
    }

    fun show(pin: Pair<Double, Double>?) {
        animator?.cancel()
        source?.setGeoJson(FeatureCollection.fromFeatures(listOfNotNull(pin?.let { Feature.fromGeometry(Point.fromLngLat(it.second, it.first)) })))
        if (pin == null) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 450
            interpolator = android.view.animation.OvershootInterpolator(2.5f)
            addUpdateListener { a -> layer?.setProperties(PropertyFactory.circleRadius(6f * (a.animatedValue as Float))) }
            start()
        }
    }
}

/** The route of a walk in progress: a soft pink line under the people. */
private class TrailLayer {
    private var source: GeoJsonSource? = null

    fun attach(style: Style) {
        val src = GeoJsonSource("trails")
        style.addSource(src)
        style.addLayer(
            LineLayer("trails-line", "trails").withProperties(
                PropertyFactory.lineColor(PINK),
                PropertyFactory.lineOpacity(0.75f),
                PropertyFactory.lineWidth(4f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ),
        )
        source = src
    }

    fun show(trails: List<List<Pair<Double, Double>>>) {
        source?.setGeoJson(
            FeatureCollection.fromFeatures(
                trails.map { trail -> Feature.fromGeometry(LineString.fromLngLats(trail.map { Point.fromLngLat(it.second, it.first) })) },
            ),
        )
    }
}

/**
 * The timeline's route: journeys as a pink line like a walk's, stops as small white dots. A picked journey
 * is drawn bold with a white edge while the rest dims. A new day fades in; closing fades out.
 */
private class RouteLayer {
    private var lines: GeoJsonSource? = null
    private var stops: GeoJsonSource? = null
    private var picked: GeoJsonSource? = null
    private var base: LineLayer? = null
    private var dots: CircleLayer? = null
    private var edge: LineLayer? = null
    private var bold: LineLayer? = null
    private var shown: DayRoute? = null
    private var baseNow = 0f
    private var pickNow = 0f
    private var animator: ValueAnimator? = null

    fun attach(style: Style) {
        lines = GeoJsonSource("route").also { style.addSource(it) }
        stops = GeoJsonSource("route-stops").also { style.addSource(it) }
        picked = GeoJsonSource("route-picked").also { style.addSource(it) }
        fun line(id: String, source: String, colour: String, width: Float) = LineLayer(id, source).withProperties(
            PropertyFactory.lineColor(colour),
            PropertyFactory.lineOpacity(0f),
            PropertyFactory.lineWidth(width),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ).also { style.addLayer(it) }
        base = line("route-line", "route", PINK, 4f)
        dots = CircleLayer("route-stops-dot", "route-stops").withProperties(
            PropertyFactory.circleColor("#FFFFFF"),
            PropertyFactory.circleRadius(3.5f),
            PropertyFactory.circleStrokeColor(PINK),
            PropertyFactory.circleStrokeWidth(1.5f),
            PropertyFactory.circleOpacity(0f),
            PropertyFactory.circleStrokeOpacity(0f),
        ).also { style.addLayer(it) }
        edge = line("route-picked-edge", "route-picked", "#FFFFFF", 8.5f)
        bold = line("route-picked-line", "route-picked", PINK, 5.5f)
    }

    fun show(route: DayRoute?) {
        val old = shown
        shown = route
        if (route != null && (old == null || old.journeys != route.journeys || old.stops != route.stops)) {
            lines?.setGeoJson(lineFeatures(route.journeys))
            stops?.setGeoJson(FeatureCollection.fromFeatures(route.stops.map { Feature.fromGeometry(Point.fromLngLat(it.second, it.first)) }))
            // A new day fades in; the same day redrawn (fitted to roads, or corrected) just updates.
            if (old == null || old.key != route.key) baseNow = 0f
        }
        route?.selected?.let {
            if (it != old?.selected) picked?.setGeoJson(lineFeatures(listOf(it)))
            // The same journey a bit longer just grows; another one fades in.
            if (it.firstOrNull() != old?.selected?.firstOrNull()) pickNow = 0f
        }
        val baseTo = when {
            route == null -> 0f
            route.selected != null -> 0.35f
            else -> 0.8f
        }
        val pickTo = if (route?.selected != null) 1f else 0f
        val b0 = baseNow
        val p0 = pickNow
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 500
            interpolator = android.view.animation.DecelerateInterpolator(1.6f)
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                baseNow = b0 + (baseTo - b0) * t
                pickNow = p0 + (pickTo - p0) * t
                val dot = (baseNow / 0.8f).coerceIn(0f, 1f)
                base?.setProperties(PropertyFactory.lineOpacity(baseNow))
                dots?.setProperties(PropertyFactory.circleOpacity(dot), PropertyFactory.circleStrokeOpacity(dot))
                edge?.setProperties(PropertyFactory.lineOpacity(0.9f * pickNow))
                bold?.setProperties(PropertyFactory.lineOpacity(pickNow), PropertyFactory.lineWidth(3.5f + 2f * pickNow))
            }
            start()
        }
    }

    private fun lineFeatures(paths: List<List<Pair<Double, Double>>>) = FeatureCollection.fromFeatures(
        paths.filter { it.size >= 2 }.map { path -> Feature.fromGeometry(LineString.fromLngLats(path.map { Point.fromLngLat(it.second, it.first) })) },
    )
}

/** Items left somewhere: small badges, only once zoomed in to street level so the map stays clear. */
private class ItemLayer {
    private var source: GeoJsonSource? = null

    fun attach(style: Style) {
        val src = GeoJsonSource("items")
        style.addSource(src)
        style.addLayer(
            SymbolLayer("items-layer", "items").withProperties(
                PropertyFactory.iconImage(Expression.get("icon")),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconOffset(arrayOf(14f, -14f)),
            ).apply { minZoom = 15f },
        )
        source = src
    }

    fun show(style: Style, items: List<MapItem>) {
        items.forEach { style.addImage("item-${it.id}", it.badge) }
        source?.setGeoJson(
            FeatureCollection.fromFeatures(
                items.map { Feature.fromGeometry(Point.fromLngLat(it.longitude, it.latitude)).apply { addStringProperty("icon", "item-${it.id}") } },
            ),
        )
    }
}

/** Shows both of you if both positions are known, otherwise whoever is known, otherwise the whole map. */
private fun frame(m: MapLibreMap, me: LocationPointEntity?, partner: LocationPointEntity?, info: MapFile.Info, durationMs: Int) {
    val points = listOfNotNull(me, partner).map { LatLng(it.latitude, it.longitude) }
    val update = when {
        points.size == 2 && app.homing.location.LocationPolicy.distanceM(points[0].latitude, points[0].longitude, points[1].latitude, points[1].longitude) > 150 ->
            CameraUpdateFactory.newLatLngBounds(LatLngBounds.Builder().includes(points).build(), 160, 260, 160, 360)
        points.isNotEmpty() -> CameraUpdateFactory.newCameraPosition(
            CameraPosition.Builder().target(points.first()).zoom(15.5).bearing(0.0).tilt(0.0).build(),
        )
        else -> CameraUpdateFactory.newLatLngZoom(LatLng(info.centerLat, info.centerLon), 5.2)
    }
    m.animateCamera(update, durationMs)
}

private fun styleJson(context: Context, mapFile: File): String =
    context.assets.open("map/style.json").bufferedReader().use { it.readText() }
        .replace("{{MAP_URL}}", "pmtiles://file://${mapFile.absolutePath}")

/**
 * Draws and animates a person: an accuracy halo, a pulsing ring, and either a solid dot or a round
 * badge (their picture, or their initial).
 */
private class MarkerAnimator(private val id: String, private val colour: String, private val dotRadius: Float, private val badgeSizeDp: Float) {
    private var source: GeoJsonSource? = null
    private var pulse: CircleLayer? = null
    private var accuracy: CircleLayer? = null
    private var dot: CircleLayer? = null
    private var badge: SymbolLayer? = null
    private var ripple: CircleLayer? = null
    private var rippleAnimator: ValueAnimator? = null
    private var target: Pair<Double, Double>? = null
    private var current: Pair<Double, Double>? = null
    private var glide: ValueAnimator? = null
    private var plan: app.homing.places.Glide? = null
    private var stale = false
    private var ringBase = dotRadius

    private var pulsedAt = 0L
    private val pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1800
        repeatCount = ValueAnimator.INFINITE
        addUpdateListener { a ->
            // Each step draws the whole map again. 60 a second is as smooth for something this slow, and half the work of 120.
            val now = android.os.SystemClock.uptimeMillis()
            if (now - pulsedAt < 15) return@addUpdateListener
            pulsedAt = now
            val t = a.animatedValue as Float
            pulse?.setProperties(
                PropertyFactory.circleRadius(ringBase + 1f + 18f * t),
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
        val picture = SymbolLayer("$id-badge", id).withProperties(
            PropertyFactory.iconImage("$id-badge-image"),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.visibility(Property.NONE),
        )
        // A single ring that ripples out when a fresh position arrives: a small sign the update came in.
        val arrive = CircleLayer("$id-ripple", id).withProperties(
            PropertyFactory.circleColor("#00000000"),
            PropertyFactory.circleRadius(0f),
            PropertyFactory.circleStrokeColor(colour),
            PropertyFactory.circleStrokeWidth(2f),
            PropertyFactory.circleStrokeOpacity(0f),
        )
        style.addLayer(acc)
        style.addLayer(arrive)
        style.addLayer(ring)
        ripple = arrive
        style.addLayer(centre)
        style.addLayer(picture)
        source = src
        accuracy = acc
        // Otherwise the map eases into each step by itself, drawing every frame in between.
        ring.circleRadiusTransition = org.maplibre.android.style.layers.TransitionOptions(0, 0)
        ring.circleOpacityTransition = org.maplibre.android.style.layers.TransitionOptions(0, 0)
        pulse = ring
        dot = centre
        badge = picture
        if (!pulseAnimator.isStarted) pulseAnimator.start()
    }

    private var badgeVersion = 0
    private var badgeImage: String? = null
    private var badgeBitmap: Bitmap? = null

    /**
     * Shows [bitmap] in place of the dot, or the plain dot if null. Each picture gets a new image name:
     * replacing an image under the same name doesn't always redraw, which could leave the old one showing.
     */
    fun setBadge(style: Style, bitmap: Bitmap?) {
        if (bitmap != null && bitmap === badgeBitmap) return
        badgeBitmap = bitmap
        if (bitmap != null) {
            val name = "$id-badge-${++badgeVersion}"
            style.addImage(name, bitmap)
            badge?.setProperties(PropertyFactory.iconImage(name), PropertyFactory.visibility(Property.VISIBLE))
            badgeImage?.let { old -> runCatching { style.removeImage(old) } }
            badgeImage = name
            dot?.setProperties(PropertyFactory.visibility(Property.NONE))
            ringBase = badgeSizeDp / 2
        } else {
            badge?.setProperties(PropertyFactory.visibility(Property.NONE))
            dot?.setProperties(PropertyFactory.visibility(Property.VISIBLE))
            ringBase = dotRadius
        }
    }

    /**
     * Moves to a new reading. With [ahead], the marker eases onto the path from the reading and keeps going
     * along it at the reading's speed until the next one, so it glides instead of hopping.
     */
    fun moveTo(lat: Double, lon: Double, accuracyM: Float, isStale: Boolean, ahead: app.homing.places.Glide? = null) {
        val next = ahead?.takeIf { !isStale && it.path.size >= 2 }
        val fresh = target != (lat to lon) || next != plan
        target = lat to lon
        plan = next
        // The ripple marks a new reading arriving; while gliding they come every few seconds, so it rests.
        if (fresh && current != null && !isStale && next == null) rippleOnce()
        stale = isStale
        dot?.setProperties(PropertyFactory.circleColor(if (isStale) STALE else colour))
        badge?.setProperties(PropertyFactory.iconOpacity(if (isStale) 0.55f else 1f))
        accuracy?.setProperties(PropertyFactory.circleRadius(accuracyRadius(lat, accuracyM)))
        val from = current
        if (!fresh && from != null) return
        glide?.cancel()
        if (from == null) {
            val start = next?.path?.first() ?: (lat to lon)
            set(start.first, start.second)
            if (next == null) return
        }
        if (next != null) {
            val origin = current ?: return
            val began = System.currentTimeMillis()
            val runFor = (next.fixTime + next.maxMs - began).coerceAtLeast(0) + BLEND_MS
            glide = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = runFor
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener {
                    val now = System.currentTimeMillis()
                    val p = next.at(now)
                    val u = ((now - began).toDouble() / BLEND_MS).coerceIn(0.0, 1.0)
                    val e = 1 - (1 - u) * (1 - u) * (1 - u)
                    set(origin.first + (p.first - origin.first) * e, origin.second + (p.second - origin.second) * e)
                }
                start()
            }
            return
        }
        val start = from ?: return
        glide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1200
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                val t = (a.animatedValue as Float).toDouble()
                set(start.first + (lat - start.first) * t, start.second + (lon - start.second) * t)
            }
            start()
        }
    }

    private fun set(lat: Double, lon: Double) {
        current = lat to lon
        source?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(lon, lat)).apply { addStringProperty("owner", id) })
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

    private fun rippleOnce() {
        rippleAnimator?.cancel()
        rippleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1100
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                ripple?.setProperties(
                    PropertyFactory.circleRadius(ringBase + 4f + 34f * t),
                    PropertyFactory.circleStrokeOpacity(0.8f * (1f - t)),
                    PropertyFactory.circleStrokeWidth(2.5f * (1f - t) + 0.5f),
                )
            }
            start()
        }
    }

    fun pausePulse() = pulseAnimator.pause()
    fun resumePulse() = pulseAnimator.resume()

    fun release() {
        glide?.cancel()
        rippleAnimator?.cancel()
        pulseAnimator.cancel()
    }

    companion object {
        /** How long a marker takes to ease onto a new reading's path. */
        private const val BLEND_MS = 900L
        fun tappableLayers(id: String) = arrayOf("$id-dot", "$id-badge")
    }
}
