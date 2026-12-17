package de.drivechronik.dash

import androidx.compose.foundation.layout.fillMaxHeight

import androidx.compose.foundation.layout.fillMaxWidth

import android.location.Location
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

import androidx.compose.runtime.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.maplibre.android.MapLibre
import kotlinx.coroutines.delay
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.expressions.Expression
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.LineString
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.CircleLayer
import de.drivechronik.dash.routing.RoutePoint
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

@Composable
internal fun NavigationMap(
    nightMode: Boolean = false,
    touringCamera: Boolean = false,
    modifier: Modifier = Modifier,
    routePoints: List<RoutePoint> = emptyList(),
    planRoutePoints: List<RoutePoint> = emptyList(),
    planStopPoints: List<RoutePoint> = emptyList(),
    routeGeneration: Int = 0,
    phoneState: State<Location?>,
    onChargingStationClick: (ChargingStationSelection) -> Unit = {},
    onTrafficEventClick: (TrafficEvent) -> Unit = {}
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current

    val activeCountry =
        OfflineMapRepository.activeCountry(context)
    val compassHeading = rememberCompassHeading()
    val currentCompass by rememberUpdatedState(compassHeading)
    val currentRoutePoints by rememberUpdatedState(routePoints)
    val currentChargingStationClick by rememberUpdatedState(
        onChargingStationClick
    )

    val currentTrafficEventClick by rememberUpdatedState(
        onTrafficEventClick
    )

    val currentTrafficEvents by rememberUpdatedState(
        TrafficEventState.events
    )
    // Gemeinsames Navigations-GPS
    val mapState = remember {
        mutableStateOf<MapLibreMap?>(null)
    }
    var lastBearing by remember {
        mutableFloatStateOf(0f)
    }
    var lastDriveBearing by remember {
        mutableFloatStateOf(0f)
    }

    var centered by remember {
        mutableStateOf(false)
    }

    // Bildschirmgebundener Fahrzeugpfeil bei Fahrzeugverfolgung.
    var followArrow by remember(
        context, activeCountry, nightMode
    ) {
        mutableStateOf<Triple<Float, Float, Float>?>(null)
    }

    val followArrowImage = remember {
        navigationArrowBitmap().asImageBitmap()
    }

    var lastOverviewGeneration by remember {
        mutableStateOf<Int?>(null)
    }

    val mapView = remember(
        context,
        activeCountry,
        nightMode
    ) {
        MapLibre.getInstance(context.applicationContext)
        MapView(
            context,
            MapLibreMapOptions().textureMode(true)
        ).apply {
            onCreate(null)
            getMapAsync { map ->
                val offlineDir =
                    context.getExternalFilesDir(null)

                val activeOfflinePackage =
                    OfflineMapRepository.packageFor(
                        context,
                        activeCountry
                    )

                val offlineFile =
                    activeOfflinePackage.mapFile

                val chargingFile =
                    activeOfflinePackage.chargingFile

                val offlineEnabled =
                    context.packageName.endsWith(".routingtest") &&
                    offlineFile?.isFile == true &&
                    offlineDir
                        ?.resolve("offline-map.enabled")
                        ?.isFile == true

                val chargingUri =
                    if (chargingFile?.isFile == true) {
                        "pmtiles://file://" +
                            chargingFile.absolutePath
                    } else {
                        null
                    }

                val styleBuilder = if (offlineEnabled) {
                    val template = context.assets.open(
                        "maps/offline-test.json"
                    ).bufferedReader().use { it.readText() }

                    val uri = "pmtiles://file://" +
                        offlineFile!!.absolutePath

                    android.util.Log.i(
                        "DriveChronikOfflineMap",
                        "Offline ${activeOfflinePackage.name}: $uri"
                    )

                    if (chargingUri != null) {
                        android.util.Log.i(
                            "DriveChronikOfflineMap",
                            "Charging-Overlay: $chargingUri"
                        )
                    }

                    val chargingSourceBlock =
                        if (chargingUri != null) {
                            """,
    "charging": {
      "type": "vector",
      "url": "$chargingUri",
      "attribution": "Ladeinfrastruktur: Bundesnetzagentur.de"
    }"""
                        } else {
                            ""
                        }

                    val styleJson = template
                        .replace(
                            "PMTILES_FILE_URL",
                            uri
                        )
                        .replace(
                            "CHARGING_SOURCE_BLOCK",
                            chargingSourceBlock
                        )

                    Style.Builder().fromJson(styleJson)
                } else {
                    Style.Builder().fromUri(
                        if (nightMode) {
                            "https://tiles.openfreemap.org/styles/dark"
                        } else {
                            "https://tiles.openfreemap.org/styles/liberty"
                        }
                    )
                }

                map.setStyle(styleBuilder) {
                    /*
                     * Ladeinfrastruktur ist unabhängig von der
                     * verwendeten Basiskarte.
                     *
                     * Beim Offline-Style ist die Source bereits
                     * im Style-JSON enthalten. Beim Online-Style
                     * wird sie hier nachträglich ergänzt.
                     */
                    if (
                        chargingUri != null &&
                        it.getSource("charging") == null
                    ) {
                        it.addSource(
                            VectorSource(
                                "charging",
                                chargingUri
                            )
                        )
                    }

                    /*
                     * Gesamtplan aus DriveChronik.
                     * Dünner und dezenter als der aktuell
                     * navigierte blaue Streckenabschnitt.
                     */
                    it.addSource(
                        GeoJsonSource(
                            "dash-plan-route",
                            FeatureCollection.fromFeatures(
                                emptyArray<Feature>()
                            )
                        )
                    )

                    it.addLayer(
                        LineLayer(
                            "dash-plan-route-layer",
                            "dash-plan-route"
                        ).withProperties(
                            lineColor("#E53935"),
                            lineWidth(3f),
                            lineOpacity(0.70f),
                            lineDasharray(
                                arrayOf(
                                    2f,
                                    1.5f
                                )
                            )
                        )
                    )

                    /*
                     * Zwischenziele und Endziel des
                     * importierten DriveChronik-Plans.
                     */
                    it.addSource(
                        GeoJsonSource(
                            "dash-plan-stops",
                            FeatureCollection.fromFeatures(
                                emptyArray<Feature>()
                            )
                        )
                    )

                    it.addLayer(
                        CircleLayer(
                            "dash-plan-stops-layer",
                            "dash-plan-stops"
                        ).withProperties(
                            circleColor("#E53935"),
                            circleRadius(7f),
                            circleStrokeColor("#FFFFFF"),
                            circleStrokeWidth(2f),
                            circleOpacity(0.95f)
                        )
                    )

                    it.addSource(
                        GeoJsonSource(
                            "dash-route",
                            FeatureCollection.fromFeatures(
                                emptyArray<Feature>()
                            )
                        )
                    )

                    it.addLayer(
                        LineLayer(
                            "dash-route-layer", "dash-route"
                        ).withProperties(
                            lineColor("#168BFF"),
                            lineWidth(5f),
                            lineOpacity(0.95f)
                        )
                    )

                    /*
                     * Verkehrsereignisse auf der Navigationskarte.
                     *
                     * Es wird ausschließlich der bereits von der
                     * Autobahn-API gefilterte TrafficEventState verwendet.
                     */
                    it.addSource(
                        GeoJsonSource(
                            "dash-traffic",
                            FeatureCollection.fromFeatures(
                                emptyArray<Feature>()
                            )
                        )
                    )

                    it.addImage(
                        "dash-traffic-roadwork",
                        trafficRoadworkBitmap()
                    )
                    it.addImage(
                        "dash-traffic-warning",
                        trafficWarningBitmap()
                    )
                    it.addImage(
                        "dash-traffic-closure",
                        trafficClosureBitmap()
                    )

                    val roadworkTrafficLayer =
                        SymbolLayer(
                            "dash-traffic-roadwork-layer",
                            "dash-traffic"
                        ).withFilter(
                            Expression.eq(
                                Expression.get("eventType"),
                                Expression.literal("roadwork")
                            )
                        ).withProperties(
                            iconImage("dash-traffic-roadwork"),
                            iconSize(0.68f),
                            iconAllowOverlap(true),
                            iconIgnorePlacement(true)
                        )

                    val warningTrafficLayer =
                        SymbolLayer(
                            "dash-traffic-warning-layer",
                            "dash-traffic"
                        ).withFilter(
                            Expression.eq(
                                Expression.get("eventType"),
                                Expression.literal("warning")
                            )
                        ).withProperties(
                            iconImage("dash-traffic-warning"),
                            iconSize(0.68f),
                            iconAllowOverlap(true),
                            iconIgnorePlacement(true)
                        )

                    val closureTrafficLayer =
                        SymbolLayer(
                            "dash-traffic-closure-layer",
                            "dash-traffic"
                        ).withFilter(
                            Expression.eq(
                                Expression.get("eventType"),
                                Expression.literal("closure")
                            )
                        ).withProperties(
                            iconImage("dash-traffic-closure"),
                            iconSize(0.68f),
                            iconAllowOverlap(true),
                            iconIgnorePlacement(true)
                        )

                    roadworkTrafficLayer.minZoom = 7f
                    warningTrafficLayer.minZoom = 7f
                    closureTrafficLayer.minZoom = 7f

                    it.addLayer(roadworkTrafficLayer)
                    it.addLayer(warningTrafficLayer)
                    it.addLayer(closureTrafficLayer)

                    /*
                     * Traffic-Symbole antippbar machen.
                     *
                     * Große Trefferfläche, damit die Symbole während
                     * der Fahrt zuverlässig getroffen werden können.
                     */
                    map.addOnMapClickListener { latLng ->
                        val screenPoint =
                            map.projection.toScreenLocation(latLng)

                        val density =
                            context.resources.displayMetrics.density

                        val radiusPx = 30f * density

                        val touchArea =
                            android.graphics.RectF(
                                screenPoint.x - radiusPx,
                                screenPoint.y - radiusPx,
                                screenPoint.x + radiusPx,
                                screenPoint.y + radiusPx
                            )

                        val features =
                            map.queryRenderedFeatures(
                                touchArea,
                                "dash-traffic-closure-layer",
                                "dash-traffic-roadwork-layer",
                                "dash-traffic-warning-layer"
                            )

                        val feature =
                            features
                                .mapNotNull { candidate ->
                                    val point =
                                        candidate.geometry() as? Point
                                            ?: return@mapNotNull null

                                    val candidateScreen =
                                        map.projection.toScreenLocation(
                                            LatLng(
                                                point.latitude(),
                                                point.longitude()
                                            )
                                        )

                                    val dx =
                                        candidateScreen.x - screenPoint.x
                                    val dy =
                                        candidateScreen.y - screenPoint.y

                                    candidate to
                                        (dx * dx + dy * dy)
                                }
                                .minByOrNull { it.second }
                                ?.first
                                ?: return@addOnMapClickListener false

                        val eventId =
                            if (feature.hasProperty("id")) {
                                feature.getStringProperty("id")
                            } else {
                                null
                            }

                        val event =
                            currentTrafficEvents.firstOrNull {
                                it.id == eventId
                            }
                                ?: return@addOnMapClickListener false

                        currentTrafficEventClick(event)

                        true
                    }

                    listOf(
                        Triple("dash-start", "#20B66A", 8f),
                        Triple("dash-end", "#EA4D50", 9f)
                    ).forEach { (id, color, radius) ->
                        it.addSource(
                            GeoJsonSource(
                                id,
                                FeatureCollection.fromFeatures(
                                    emptyArray<Feature>()
                                )
                            )
                        )
                        it.addLayer(
                            CircleLayer("$id-layer", id)
                                .withProperties(
                                    circleColor(color),
                                    circleRadius(radius),
                                    circleStrokeColor("#FFFFFF"),
                                    circleStrokeWidth(2.5f)
                                )
                        )
                    }

                    if (chargingUri != null) {
                        it.addImage(
                            "dash-charging-normal",
                            chargingStationBitmap()
                        )
                        it.addImage(
                            "dash-charging-fast",
                            fastChargingBitmap()
                        )

                        // Normale Ladepunkte – erst bei näherem Zoom.
                        val normalChargingLayer = SymbolLayer(
                            "charging-normal-layer",
                            "charging"
                        ).withSourceLayer(
                            "charging_station"
                        ).withFilter(
                            Expression.all(
                                Expression.eq(
                                    Expression.get("is_fast"),
                                    Expression.literal(false)
                                ),
                                Expression.eq(
                                    Expression.get("is_supercharger"),
                                    Expression.literal(false)
                                )
                            )
                        ).withProperties(
                            iconImage("dash-charging-normal"),
                            iconSize(0.72f),
                            iconAllowOverlap(false),
                            iconIgnorePlacement(false)
                        )
                        normalChargingLayer.minZoom = 12f
                        it.addLayer(normalChargingLayer)

                        // Andere Schnelllader.
                        val fastChargingLayer = SymbolLayer(
                            "charging-fast-layer",
                            "charging"
                        ).withSourceLayer(
                            "charging_station"
                        ).withFilter(
                            Expression.all(
                                Expression.eq(
                                    Expression.get("is_fast"),
                                    Expression.literal(true)
                                ),
                                Expression.eq(
                                    Expression.get("is_supercharger"),
                                    Expression.literal(false)
                                )
                            )
                        ).withProperties(
                            iconImage("dash-charging-fast"),
                            iconSize(0.78f),
                            iconAllowOverlap(false),
                            iconIgnorePlacement(false)
                        )
                        fastChargingLayer.minZoom = 10f
                        it.addLayer(fastChargingLayer)

                        // Tesla Supercharger.
                        it.addImage(
                            "dash-tesla-supercharger",
                            teslaSuperchargerBitmap()
                        )

                        val teslaChargingLayer = SymbolLayer(
                            "charging-tesla-layer",
                            "charging"
                        ).withSourceLayer(
                            "charging_station"
                        ).withFilter(
                            Expression.eq(
                                Expression.get("is_supercharger"),
                                Expression.literal(true)
                            )
                        ).withProperties(
                            iconImage("dash-tesla-supercharger"),
                            iconSize(0.78f),
                            iconAllowOverlap(true),
                            iconIgnorePlacement(true)
                        )
                        teslaChargingLayer.minZoom = 8f
                        it.addLayer(teslaChargingLayer)

                        map.addOnMapClickListener { latLng ->
                            val screenPoint =
                                map.projection.toScreenLocation(latLng)

                            /*
                             * Nicht nur exakt den berührten Pixel prüfen.
                             * Gerade die kleineren Ladepunkt-Symbole sind
                             * sonst auf dem Display schwer zuverlässig
                             * zu treffen.
                             *
                             * 28 dp Radius = ca. 56 x 56 dp Trefferfläche.
                             */
                            val density =
                                context.resources.displayMetrics.density
                            val radiusPx = 28f * density

                            val touchArea = android.graphics.RectF(
                                screenPoint.x - radiusPx,
                                screenPoint.y - radiusPx,
                                screenPoint.x + radiusPx,
                                screenPoint.y + radiusPx
                            )

                            val features = map.queryRenderedFeatures(
                                touchArea,
                                "charging-tesla-layer",
                                "charging-fast-layer",
                                "charging-normal-layer"
                            )

                            /*
                             * Liegen mehrere Stationen im Trefferbereich,
                             * nehmen wir diejenige, deren Kartenposition
                             * dem tatsächlichen Finger-Tipp am nächsten ist.
                             */
                            val feature = features
                                .mapNotNull { candidate ->
                                    val point =
                                        candidate.geometry() as? Point
                                            ?: return@mapNotNull null

                                    val candidateScreen =
                                        map.projection.toScreenLocation(
                                            LatLng(
                                                point.latitude(),
                                                point.longitude()
                                            )
                                        )

                                    val dx =
                                        candidateScreen.x - screenPoint.x
                                    val dy =
                                        candidateScreen.y - screenPoint.y

                                    candidate to
                                        (dx * dx + dy * dy)
                                }
                                .minByOrNull { it.second }
                                ?.first
                                ?: return@addOnMapClickListener false

                            val geometry = feature.geometry() as? Point
                                ?: return@addOnMapClickListener false

                            fun stringProperty(name: String): String? =
                                if (feature.hasProperty(name)) {
                                    feature.getStringProperty(name)
                                        ?.takeIf { value ->
                                            value.isNotBlank() &&
                                                value != "null"
                                        }
                                } else {
                                    null
                                }

                            fun boolProperty(name: String): Boolean =
                                if (feature.hasProperty(name)) {
                                    runCatching {
                                        feature.getBooleanProperty(name)
                                    }.getOrDefault(false)
                                } else {
                                    false
                                }

                            fun intProperty(name: String): Int? =
                                if (feature.hasProperty(name)) {
                                    runCatching {
                                        feature.getNumberProperty(name)
                                            ?.toInt()
                                    }.getOrNull()
                                } else {
                                    null
                                }

                            fun doubleProperty(name: String): Double? =
                                if (feature.hasProperty(name)) {
                                    runCatching {
                                        feature.getNumberProperty(name)
                                            ?.toDouble()
                                    }.getOrNull()
                                } else {
                                    null
                                }

                            val supercharger =
                                boolProperty("is_supercharger")
                            val fast =
                                boolProperty("is_fast")

                            val stationName =
                                stringProperty("name")
                                    ?: if (supercharger) {
                                        "Tesla Supercharger"
                                    } else if (fast) {
                                        "Schnellladestation"
                                    } else {
                                        "Ladestation"
                                    }

                            currentChargingStationClick(
                                ChargingStationSelection(
                                    lat = geometry.latitude(),
                                    lon = geometry.longitude(),
                                    name = stationName,
                                    operators =
                                        stringProperty("operators"),
                                    chargingPoints =
                                        intProperty("charging_points"),
                                    maxPowerKw =
                                        doubleProperty("max_power_kw"),
                                    connectors =
                                        stringProperty("connectors"),
                                    street =
                                        stringProperty("street"),
                                    houseNumber =
                                        stringProperty("house_number"),
                                    postcode =
                                        stringProperty("postcode"),
                                    city =
                                        stringProperty("city"),
                                    supercharger = supercharger,
                                    fast = fast
                                )
                            )

                            true
                        }
                    }

                    it.addImage(
                        "dash-arrow", navigationArrowBitmap()
                    )
                    it.addSource(
                        GeoJsonSource(
                            "dash-position",
                            FeatureCollection.fromFeatures(
                                emptyArray<Feature>()
                            )
                        )
                    )
                    it.addLayer(
                        SymbolLayer(
                            "dash-arrow-layer", "dash-position"
                        ).withProperties(
                            iconImage("dash-arrow"),
                            iconSize(0.72f),
                            iconRotate(Expression.get("bearing")),
                            iconRotationAlignment("map"),
                            iconAllowOverlap(true),
                            iconIgnorePlacement(true)
                        )
                    )
                    mapState.value = map
                    map.cameraPosition = CameraPosition.Builder()
                        .target(
                            if (offlineEnabled)
                                LatLng(52.27, 8.67)
                            else LatLng(51.16, 10.45)
                        )
                        .zoom(if (offlineEnabled) 6.0 else 5.0)
                        .build()
                }
            }
        }
    }


    LaunchedEffect(nightMode, mapState.value) {
        val style = mapState.value?.style
            ?: return@LaunchedEffect

        if (style.getSource("offline") == null) {
            return@LaunchedEffect
        }

        fun line(id: String, day: String, night: String) {
            style.getLayer(id)?.setProperties(
                org.maplibre.android.style.layers.PropertyFactory
                    .lineColor(if (nightMode) night else day)
            )
        }

        fun fill(id: String, day: String, night: String) {
            style.getLayer(id)?.setProperties(
                org.maplibre.android.style.layers.PropertyFactory
                    .fillColor(if (nightMode) night else day)
            )
        }

        style.getLayer("offline-background")?.setProperties(
            org.maplibre.android.style.layers.PropertyFactory
                .backgroundColor(
                    if (nightMode) "#182530" else "#F4F3EF"
                )
        )

        fill("offline-landcover", "#DCE8D7", "#243D35")
        fill("offline-water", "#B5D8E8", "#183F56")
        fill("offline-buildings", "#D8D6D1", "#34404B")

        val roads = listOf(
            Triple("minor", "#FFFFFF", "#344554"),
            Triple("tertiary", "#FFFFFF", "#405263"),
            Triple("secondary", "#F8E1AA", "#85734E"),
            Triple("primary", "#F5D18B", "#94784E"),
            Triple("trunk", "#EBB677", "#A17B50"),
            Triple("motorway", "#E8A66B", "#A77A4F")
        )

        roads.forEach { (name, day, night) ->
            line("dc-road-$name", day, night)
            line("dc-road-$name-outline", "#C0BEBA", "#253442")
        }

        for ((id, day, night) in listOf(
            Triple("offline-street-names", "#344451", "#D7DFE6"),
            Triple("offline-place-names", "#263D50", "#E4EAF0")
        )) {
            style.getLayer(id)?.setProperties(
                org.maplibre.android.style.layers.PropertyFactory
                    .textColor(if (nightMode) night else day),
                org.maplibre.android.style.layers.PropertyFactory
                    .textHaloColor(
                        if (nightMode) "#182530" else "#FFFFFF"
                    )
            )
        }
    }

    TrafficDisplaySettings.ensureLoaded(context)

    val trafficEvents =
        if (TrafficDisplaySettings.showMarkers) {
            TrafficEventState.events
        } else {
            emptyList()
        }

    LaunchedEffect(
        trafficEvents,
        TrafficDisplaySettings.showMarkers,
        mapState.value
    ) {
        val source =
            mapState.value
                ?.style
                ?.getSourceAs<GeoJsonSource>("dash-traffic")
                ?: return@LaunchedEffect

        val features = trafficEvents.map { event ->
            Feature.fromGeometry(
                Point.fromLngLat(event.lon, event.lat)
            ).apply {
                addStringProperty("id", event.id)
                addStringProperty("road", event.road)
                addStringProperty("title", event.title)
                addStringProperty("subtitle", event.subtitle)

                val eventType =
                    if (event.blocked) {
                        "closure"
                    } else {
                        when (event.type) {
                            TrafficEventType.ROADWORK ->
                                "roadwork"

                            TrafficEventType.WARNING ->
                                "warning"

                            TrafficEventType.CLOSURE ->
                                "closure"
                        }
                    }

                addStringProperty(
                    "eventType",
                    eventType
                )
            }
        }

        source.setGeoJson(
            FeatureCollection.fromFeatures(
                features.toTypedArray()
            )
        )
    }

    LaunchedEffect(
        planStopPoints,
        mapState.value
    ) {
        val features =
            planStopPoints.map { point ->
                Feature.fromGeometry(
                    Point.fromLngLat(
                        point.lon,
                        point.lat
                    )
                )
            }

        mapState.value?.style
            ?.getSourceAs<GeoJsonSource>(
                "dash-plan-stops"
            )
            ?.setGeoJson(
                FeatureCollection.fromFeatures(
                    features.toTypedArray()
                )
            )
    }

    LaunchedEffect(
        planRoutePoints,
        mapState.value
    ) {
        mapState.value?.style
            ?.getSourceAs<GeoJsonSource>(
                "dash-plan-route"
            )
            ?.setGeoJson(
                if (planRoutePoints.size >= 2) {
                    FeatureCollection.fromFeature(
                        Feature.fromGeometry(
                            LineString.fromLngLats(
                                planRoutePoints.map {
                                    Point.fromLngLat(
                                        it.lon,
                                        it.lat
                                    )
                                }
                            )
                        )
                    )
                } else {
                    FeatureCollection.fromFeatures(
                        emptyArray<Feature>()
                    )
                }
            )
    }

    LaunchedEffect(routePoints, mapState.value) {
        mapState.value?.style
            ?.getSourceAs<GeoJsonSource>("dash-route")
            ?.setGeoJson(
                if (routePoints.size >= 2) {
                    FeatureCollection.fromFeature(
                        Feature.fromGeometry(
                            LineString.fromLngLats(
                                routePoints.map {
                                    Point.fromLngLat(it.lon, it.lat)
                                }
                            )
                        )
                    )
                } else {
                    FeatureCollection.fromFeatures(
                        emptyArray<Feature>()
                    )
                }
            )
    }

    LaunchedEffect(
        routePoints,
        routeGeneration,
        mapState.value
    ) {
        val map = mapState.value

        if (routePoints.size < 2) {
            centered = true
            val fix = currentNavigationFix(phoneState.value)
            if (map != null && fix != null) {
                map.moveCamera(
                    CameraUpdateFactory.newLatLngZoom(
                        LatLng(fix.point.lat, fix.point.lon),
                        15.5
                    )
                )
            }
            return@LaunchedEffect
        }

        if (map == null) {
            return@LaunchedEffect
        }

        // Gesamtstrecke nur einmal pro bewusst gestarteter
        // Routengeneration anzeigen. Automatisches Rerouting
        // verändert routePoints, aber nicht routeGeneration.
        if (lastOverviewGeneration == routeGeneration) {
            return@LaunchedEffect
        }

        lastOverviewGeneration = routeGeneration
        centered = false

        val bounds = LatLngBounds.Builder().apply {
            routePoints.forEach {
                include(LatLng(it.lat, it.lon))
            }
        }.build()

        map.animateCamera(
            CameraUpdateFactory.newLatLngBounds(bounds, 110)
        )

        delay(4_000L)
        centered = true
    }

    LaunchedEffect(routePoints, mapState.value) {
        val style = mapState.value?.style
        listOf(
            "dash-start" to routePoints.firstOrNull(),
            "dash-end" to routePoints.lastOrNull()
        ).forEach { (id, point) ->
            val source = style?.getSourceAs<GeoJsonSource>(id)
            if (point == null) {
                source?.setGeoJson(
                    FeatureCollection.fromFeatures(
                        emptyArray<Feature>()
                    )
                )
            } else {
                source?.setGeoJson(
                    Feature.fromGeometry(
                        Point.fromLngLat(point.lon, point.lat)
                    )
                )
            }
        }
    }

    val navigationPerf = remember(mapView) {
        NavigationFrameDiagnostics(context.applicationContext)
    }

    DisposableEffect(mapView, navigationPerf) {

        val listener =
            MapView.OnDidFinishRenderingFrameListener {
                _, _, _ ->
                navigationPerf.renderFrame()
            }

        mapView.addOnDidFinishRenderingFrameListener(listener)

        onDispose {
            mapView.removeOnDidFinishRenderingFrameListener(
                listener
            )
        }
    }

    LaunchedEffect(mapView) {
        val positionPredictor = NavigationPositionPredictor()

        var nearTurn = false
        var lastFrameNanos = 0L

        // Karten-Padding nur bei Änderungen aktualisieren.
        var lastPaddingTop = -1
        var lastPaddingLeft = -1
        var lastPaddingRight = -1

        // Letzten Fahrzeugstand für GeoJSON merken.
        var lastVehicleSource: GeoJsonSource? = null
        var lastRenderedLat: Double? = null
        var lastRenderedLon: Double? = null
        var lastRenderedBearing: Float? = null
        var lastRenderedVisible = false

        while (true) {
            // Gemeinsamer Display-Zeitstempel pro Frame.
            val frameNanos = withFrameNanos { it }

            val frameDtMs =
                if (lastFrameNanos == 0L) {
                    0.0
                } else {
                    ((frameNanos - lastFrameNanos) / 1_000_000.0)
                        .coerceIn(0.0, 100.0)
                }

            lastFrameNanos = frameNanos

            if (NavigationSimulation.active) {
                if (!NavigationSimulation.paused &&
                    !NavigationSimulation.gpsOutage) {
                    NavigationSimulation.advance(frameDtMs / 1000.0)
                }

                // Beim Simulator immer automatisch dem Fahrzeug folgen.
                centered = true
            }
            // Gemeinsamer Simulationsstand für Fahrzeug und Kamera.
            val frameSimulationFix =
                if (NavigationSimulation.active) {
                    NavigationSimulation.fix
                } else {
                    null
                }

            val liveFix =
                if (NavigationSimulation.active) {
                    frameSimulationFix
                        ?.takeUnless {
                            NavigationSimulation.gpsOutage
                        }
                } else {
                    currentNavigationFix(phoneState.value)
                }

            val gps = if (NavigationSimulation.active) {
                        frameSimulationFix
                            ?.takeUnless {
                                NavigationSimulation.gpsOutage
                            }?.let {
                            it.point.lat to it.point.lon
                        }
                    } else {
                        weatherCoordinates(phoneState.value)
                    }
            val map = mapState.value

            navigationPerf.tick(
                true,
                frameNanos,
                liveFix,
                NavigationSimulation.active,
                centered,
                map != null
            )

            // Gemeinsames Fahrzeug-Overlay fuer LIVE und Simulation.
            val useFollowOverlay =
                centered &&
                liveFix != null &&
                map != null &&
                mapView.width > 0 &&
                mapView.height > 0

            val enteringFollowOverlay =
                useFollowOverlay && followArrow == null

            if (!useFollowOverlay) {
                followArrow = null
            }

            if (map != null) {
                map.style?.getSourceAs<GeoJsonSource>(
                    "dash-position"
                )?.let { source ->
                    if (source !== lastVehicleSource) {
                        lastVehicleSource = source
                        lastRenderedLat = null
                        lastRenderedLon = null
                        lastRenderedBearing = null
                        lastRenderedVisible = false
                    }

                    if (gps == null || useFollowOverlay) {
                        if (lastRenderedVisible) {
                            source.setGeoJson(
                                FeatureCollection.fromFeatures(
                                    emptyArray<Feature>()
                                )
                            )
                            lastRenderedVisible = false
                            lastRenderedLat = null
                            lastRenderedLon = null
                            lastRenderedBearing = null
                        }
                    } else {
                        val bearing = (
                            if (NavigationSimulation.active)
                                frameSimulationFix?.heading
                            else navigationBearing(
                                phoneState.value, gps
                            )
                        ) ?: currentCompass
                        if (bearing != null) {
                            lastBearing = bearing
                        }
                        (if (NavigationSimulation.active)
                            frameSimulationFix?.heading
                        else navigationBearing(
                            phoneState.value, gps
                        ))?.let {
                            lastDriveBearing = it
                        }
                        val feature = Feature.fromGeometry(
                            Point.fromLngLat(
                                gps.second, gps.first
                            )
                        )
                        feature.addNumberProperty(
                            "bearing", lastBearing
                        )
                        if (!lastRenderedVisible ||
                            lastRenderedLat != gps.first ||
                            lastRenderedLon != gps.second ||
                            lastRenderedBearing != lastBearing
                        ) {
                            source.setGeoJson(feature)
                            lastRenderedLat = gps.first
                            lastRenderedLon = gps.second
                            lastRenderedBearing = lastBearing
                            lastRenderedVisible = true
                        }
                    }
                }
            }

            val rawCameraGps = liveFix?.let {
                it.point.lat to it.point.lon
            } ?: if (NavigationSimulation.active) {
                null
            } else {
                weatherCoordinates(phoneState.value)
            }

            val cameraGps =
                if (
                    useFollowOverlay &&
                    !NavigationSimulation.active &&
                    liveFix != null
                ) {

                    val phoneNow =
                        android.os.SystemClock.elapsedRealtimeNanos()

                    val teslaNow = System.nanoTime()

                    val phoneSpeedMps =
                        phoneState.value?.takeIf {
                            it.hasSpeed() &&
                            (phoneNow - it.elapsedRealtimeNanos) in
                                0L..2_500_000_000L
                        }?.speed?.toDouble()

                    val snapshot =
                        de.drivechronik.dash.data
                            .TeslaDashboardRepository.snapshot.value

                    val teslaSpeedFresh =
                        snapshot.driveUpdatedAtNanos?.let {
                            teslaNow - it in 0L..2_500_000_000L
                        } == true

                    val teslaSpeedMps =
                        if (teslaSpeedFresh) {
                            snapshot.drive?.speed
                                ?.takeIf { it >= 0L }
                                ?.toDouble()
                                ?.times(0.44704)
                        } else {
                            null
                        }

                    val predictionSpeed =
                        if (liveFix.source == "tesla") {
                            teslaSpeedMps ?: phoneSpeedMps
                        } else {
                            phoneSpeedMps
                        }

                    val predictionNow =
                        if (liveFix.source == "tesla") {
                            teslaNow
                        } else {
                            phoneNow
                        }

                    val predicted =
                        positionPredictor.predict(
                            liveFix,
                            predictionNow,
                            predictionSpeed
                        )

                    predicted?.let {
                        it.lat to it.lon
                    } ?: rawCameraGps

                } else {

                    positionPredictor.reset()
                    rawCameraGps
                }

            if (centered && cameraGps != null && map != null) {

                val hint = NavigationHintState.hint
                val distance = hint
                    ?.takeUnless { it.stale }
                    ?.distance

                if (hint == null) {
                    nearTurn = false
                } else if (distance != null) {
                    if (distance <= 500.0) nearTurn = true
                    if (distance >= 550.0) nearTurn = false
                }

                val phone = phoneState.value
                val phoneSpeed = phone
                    ?.takeIf {
                        it.hasSpeed() &&
                        it.speed >= 0f &&
                        navigationGpsIsFresh(
                            it.elapsedRealtimeNanos,
                            android.os.SystemClock.elapsedRealtimeNanos()
                        )
                    }
                    ?.speed
                    ?.toDouble()
                    ?.times(3.6)

                val speedKmh = if (NavigationSimulation.active) {
                    NavigationSimulation.speedKmh.toDouble()
                } else {
                    phoneSpeed ?: 0.0
                }

                if (centered || NavigationSimulation.active) {
                    // Stufenlose Geschwindigkeitskurve.
                    val cruisingZoom =
                        if (
                            !NavigationSimulation.active &&
                            speedKmh >= 120.0
                        ) {
                            /*
                             * Live-Fahrt:
                             * ab 120 km/h denselben weiten
                             * Autobahn-Zoom wie im 240-km/h-Test.
                             */
                            10.0
                        } else {
                            when {
                                speedKmh <= 30.0 -> 16.0

                                speedKmh <= 50.0 ->
                                    16.0 -
                                        (speedKmh - 30.0) / 20.0

                                speedKmh <= 70.0 ->
                                    15.0 -
                                        (speedKmh - 50.0) *
                                            1.5 / 20.0

                                speedKmh <= 90.0 ->
                                    13.5 -
                                        (speedKmh - 70.0) *
                                            1.5 / 20.0

                                speedKmh <= 180.0 ->
                                    12.0 -
                                        (speedKmh - 90.0) *
                                            1.2 / 90.0

                                speedKmh <= 240.0 ->
                                    10.8 -
                                        (speedKmh - 180.0) *
                                            0.8 / 60.0

                                else -> 10.0
                            }
                        }

                val targetZoom = when {
                    currentRoutePoints.size < 2 -> 15.5

                    /*
                     * Bei normaler Fahrt weiterhin nah an
                     * Abbiegevorgängen heranzoomen.
                     *
                     * Die hohen Simulationsgeschwindigkeiten
                     * 180/240 km/h sind Testmodi und sollen
                     * nicht durch nearTurn wieder auf Zoom 16
                     * gezwungen werden.
                     */
                    nearTurn &&
                        (
                            !NavigationSimulation.active ||
                            speedKmh <= 90.0
                        ) ->
                        16.0

                    else -> cruisingZoom
                }


                /*
                 * Die Karte läuft optisch unter den rechten KPI-Bereich.
                 * Für die Navigationskamera zählt aber nur der freie
                 * Kartenbereich links davon.
                 *
                 * Dadurch bleibt die Fahrzeugposition unabhängig von
                 * Zoom und Fahrtrichtung stabil im sichtbaren Bereich.
                 */
                if (mapView.width > 0) {
                    val paddingLeft = (
                        mapView.width *
                            if (touringCamera) 0.26f else 0.14f
                    ).toInt()
                    val paddingRight = (
                        mapView.width *
                            if (touringCamera) 0.22f else 0.506f
                    ).toInt()

                    val paddingTop =
                        if (
                            useFollowOverlay &&
                            currentRoutePoints.size >= 2
                        ) {
                            (mapView.height * 0.06f).toInt()
                        } else {
                            0
                        }

                    if (paddingLeft != lastPaddingLeft ||
                        paddingRight != lastPaddingRight ||
                        paddingTop != lastPaddingTop
                    ) {
                        lastPaddingLeft = paddingLeft
                        lastPaddingRight = paddingRight
                        lastPaddingTop = paddingTop
                    }
                }

                val camera = map.cameraPosition

                val desiredPadding = doubleArrayOf(
                    lastPaddingLeft.coerceAtLeast(0).toDouble(),
                    lastPaddingTop.coerceAtLeast(0).toDouble(),
                    lastPaddingRight.coerceAtLeast(0).toDouble(),
                    0.0
                )

                val actualPadding = camera.padding

                val paddingChanged =
                    actualPadding == null ||
                    actualPadding.size != 4 ||
                    desiredPadding.indices.any { index ->
                        kotlin.math.abs(
                            desiredPadding[index] -
                                actualPadding[index]
                        ) > 0.5
                    }
                // Identischer Frame-Abstand wie die Simulation.
                val dt = frameDtMs

                fun blend(ms: Double): Double =
                    1.0 - kotlin.math.exp(-dt / ms)

                // Kontinuierlicher Zoom, ca. 1,7 Sekunden.
                val zoom = camera.zoom +
                    (targetZoom - camera.zoom) * blend(550.0)

                // Position ebenfalls weich nachführen.
                val target = camera.target
                    ?: LatLng(cameraGps.first, cameraGps.second)
                // Blickpunkt vor das Fahrzeug verschieben.
                // Bei STOPP (ohne Route) normal zentrieren.
                val previewPixels =
                    if (useFollowOverlay)
                        0.0
                    else if (currentRoutePoints.size >= 2)
                        mapView.height * 0.03
                    else 0.0

                val metersPerPixel =
                    156543.03392 *
                    kotlin.math.cos(
                        Math.toRadians(cameraGps.first)
                    ) / Math.pow(2.0, zoom)

                val ahead = previewPixels * metersPerPixel

                val directionRad =
                    Math.toRadians(camera.bearing)

                val followLat = cameraGps.first +
                    ahead * kotlin.math.cos(directionRad) /
                    111320.0

                val followLon = cameraGps.second +
                    ahead * kotlin.math.sin(directionRad) /
                    (
                        111320.0 * kotlin.math.cos(
                            Math.toRadians(cameraGps.first)
                        ).coerceAtLeast(0.01)
                    )

                // Simulation: Kamera folgt der interpolierten
                // Fahrzeugposition ohne zusätzliche Verzögerung.
                // Live-GPS behält die bisherige Glättung.
                val simulatorFollow =
                    liveFix?.source == "simulator"

                val directFollow =
                    simulatorFollow || enteringFollowOverlay

                val lat = if (directFollow) {
                    followLat
                } else {
                    target.latitude +
                        (followLat - target.latitude) *
                        blend(220.0)
                }

                val lon = if (directFollow) {
                    followLon
                } else {
                    target.longitude +
                        (followLon - target.longitude) *
                        blend(220.0)
                }

                val direction =
                    if (liveFix?.source == "simulator")
                        liveFix.heading
                    else if (liveFix != null)
                        liveFix.heading ?: navigationBearing(
                            phoneState.value,
                            liveFix.point.lat to liveFix.point.lon
                        )
                    else null

                val desired = direction?.toDouble()
                    ?: camera.bearing
                var delta = (desired - camera.bearing +
                    540.0) % 360.0 - 180.0

                // Kleine Richtungsschwankungen ignorieren.
                // Kleine Kurven und GPS-Schwankungen ignorieren.
                if (liveFix?.source != "simulator" &&
                    kotlin.math.abs(delta) < 15.0
                ) {
                    delta = 0.0
                }

                val bearing = camera.bearing +
                    delta * blend(
                        if (liveFix?.source == "simulator")
                            450.0
                        else
                            1200.0
                    )

                if (
                    enteringFollowOverlay ||
                    paddingChanged ||
                    kotlin.math.abs(
                        zoom - camera.zoom
                    ) > 0.001 ||
                    kotlin.math.abs(
                        lat - target.latitude
                    ) > (if (simulatorFollow) 0.00000001
                        else 0.000001) ||
                    kotlin.math.abs(
                        lon - target.longitude
                    ) > (if (simulatorFollow) 0.00000001
                        else 0.000001) ||
                    kotlin.math.abs(
                        bearing - camera.bearing
                    ) > 0.05) {

                    val cameraStartNanos = System.nanoTime()

                    map.moveCamera(
                        CameraUpdateFactory.newCameraPosition(
                            CameraPosition.Builder()
                                .target(LatLng(lat, lon))
                                .zoom(zoom)
                                .bearing(bearing)
                                .padding(desiredPadding)
                                .build()
                        )
                    )

                    navigationPerf.cameraMove(
                        System.nanoTime() - cameraStartNanos
                    )
                }

                if (useFollowOverlay) {

                    direction?.let {
                        lastBearing = it
                        lastDriveBearing = it
                    }

                    if (
                        direction == null &&
                        !NavigationSimulation.active
                    ) {
                        currentCompass?.let {
                            lastBearing = it
                        }
                    }

                    val actualCamera = map.cameraPosition
                    val actualTarget = actualCamera.target

                    if (actualTarget != null) {

                        val screenPosition =
                            map.projection.toScreenLocation(
                                actualTarget
                            )

                        val relativeBearing =
                            ((lastBearing.toDouble() -
                                actualCamera.bearing +
                                540.0) % 360.0 -
                                180.0).toFloat()

                        if (
                            screenPosition.x.isFinite() &&
                            screenPosition.y.isFinite()
                        ) {
                            followArrow = Triple(
                                screenPosition.x,
                                screenPosition.y,
                                relativeBearing
                            )
                        } else {
                            followArrow = null
                        }

                    } else {
                        followArrow = null
                    }
                }
                }

            }


        }
    }

    DisposableEffect(mapView, owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            if (owner.lifecycle.currentState.isAtLeast(
                    Lifecycle.State.RESUMED
                )) mapView.onPause()
            if (owner.lifecycle.currentState.isAtLeast(
                    Lifecycle.State.STARTED
                )) mapView.onStop()
            mapView.onDestroy()
        }
    }

    Box(modifier = modifier) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier.matchParentSize()
        )

        Canvas(
            modifier = Modifier.matchParentSize()
        ) {
            followArrow?.let { arrow ->

                val anchor = Offset(
                    arrow.first,
                    arrow.second
                )

                val arrowSize = (
                    followArrowImage.width * 0.72f
                ).toInt().coerceAtLeast(1)

                rotate(
                    degrees = arrow.third,
                    pivot = anchor
                ) {
                    drawImage(
                        image = followArrowImage,
                        dstOffset = IntOffset(
                            (anchor.x - arrowSize / 2f).toInt(),
                            (anchor.y - arrowSize / 2f).toInt()
                        ),
                        dstSize = IntSize(
                            arrowSize,
                            arrowSize
                        )
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(0.56f)
                .fillMaxHeight()
        ) {
            /*
             * Verkehrsmeldung erneut anzeigen.
             * Der Button bleibt sichtbar, ist aber ohne Meldungen gedimmt.
             */
            val hasTrafficEvents =
                TrafficEventState.events.isNotEmpty()

            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(
                        end = 8.dp,
                        bottom = 12.dp
                    )
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(
                        if (hasTrafficEvents) {
                            Color(0xFF172B40)
                        } else {
                            Color(0xFF172B40)
                                .copy(alpha = 0.45f)
                        }
                    )
                    .clickable(
                        enabled = hasTrafficEvents
                    ) {
                        TrafficEventState.requestReplay()
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "⚠",
                    color =
                        if (hasTrafficEvents) {
                            Color(0xFFFFC66D)
                        } else {
                            Color(0xFF6F7C87)
                        },
                    fontSize = 23.sp
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(
                        end = 60.dp,
                        bottom = 12.dp
                    )
                    .size(44.dp)
                .clip(CircleShape)
                .background(Color(0xFF172B40))
                .clickable {
                    val gps = if (NavigationSimulation.active) {
                        NavigationSimulation.fix
                            ?.takeUnless {
                                NavigationSimulation.gpsOutage
                            }?.let {
                            it.point.lat to it.point.lon
                        }
                    } else {
                        weatherCoordinates(phoneState.value)
                    }
                    val map = mapState.value
                    if (map != null) {
                        if (centered) {
                            centered = false
                            if (routePoints.size >= 2) {
                                val bounds = LatLngBounds.Builder()
                                    .apply {
                                        routePoints.forEach {
                                            include(LatLng(it.lat, it.lon))
                                        }
                                    }.build()
                                map.animateCamera(
                                    CameraUpdateFactory.newLatLngBounds(
                                        bounds, 110
                                    )
                                )
                            }
                        } else {
                            centered = true
                        }
                    }
                },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "◎",
                color = Color(0xFF70C8FF),
                    fontSize = 27.sp
                )
            }
        }
    }
}


/*
 * -------------------------------------------------------------------------
 * Verkehrs-Symbole
 * -------------------------------------------------------------------------
 */

private fun trafficWarningBitmap(): android.graphics.Bitmap {
    val size = 64
    val bitmap = android.graphics.Bitmap.createBitmap(
        size,
        size,
        android.graphics.Bitmap.Config.ARGB_8888
    )
    val canvas = android.graphics.Canvas(bitmap)

    val triangle = android.graphics.Path().apply {
        moveTo(32f, 5f)
        lineTo(60f, 56f)
        lineTo(4f, 56f)
        close()
    }

    val fill = android.graphics.Paint(
        android.graphics.Paint.ANTI_ALIAS_FLAG
    ).apply {
        color = android.graphics.Color.rgb(255, 193, 7)
        style = android.graphics.Paint.Style.FILL
    }

    val stroke = android.graphics.Paint(
        android.graphics.Paint.ANTI_ALIAS_FLAG
    ).apply {
        color = android.graphics.Color.rgb(30, 30, 30)
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = 5f
        strokeJoin = android.graphics.Paint.Join.ROUND
    }

    canvas.drawPath(triangle, fill)
    canvas.drawPath(triangle, stroke)

    val symbol = android.graphics.Paint(
        android.graphics.Paint.ANTI_ALIAS_FLAG
    ).apply {
        color = android.graphics.Color.BLACK
        style = android.graphics.Paint.Style.FILL
        strokeCap = android.graphics.Paint.Cap.ROUND
    }

    canvas.drawRoundRect(
        29f, 20f, 35f, 40f,
        3f, 3f,
        symbol
    )
    canvas.drawCircle(32f, 47f, 3.5f, symbol)

    return bitmap
}


private fun trafficClosureBitmap(): android.graphics.Bitmap {
    val size = 64
    val bitmap = android.graphics.Bitmap.createBitmap(
        size,
        size,
        android.graphics.Bitmap.Config.ARGB_8888
    )
    val canvas = android.graphics.Canvas(bitmap)

    val red = android.graphics.Paint(
        android.graphics.Paint.ANTI_ALIAS_FLAG
    ).apply {
        color = android.graphics.Color.rgb(220, 45, 45)
        style = android.graphics.Paint.Style.FILL
    }

    val white = android.graphics.Paint(
        android.graphics.Paint.ANTI_ALIAS_FLAG
    ).apply {
        color = android.graphics.Color.WHITE
        style = android.graphics.Paint.Style.FILL
    }

    val border = android.graphics.Paint(
        android.graphics.Paint.ANTI_ALIAS_FLAG
    ).apply {
        color = android.graphics.Color.rgb(120, 0, 0)
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = 3f
    }

    canvas.drawCircle(32f, 32f, 27f, red)
    canvas.drawCircle(32f, 32f, 27f, border)

    canvas.drawRoundRect(
        13f, 26f, 51f, 38f,
        4f, 4f,
        white
    )

    return bitmap
}


private fun trafficRoadworkBitmap(): android.graphics.Bitmap {
    val size = 64
    val bitmap = android.graphics.Bitmap.createBitmap(
        size,
        size,
        android.graphics.Bitmap.Config.ARGB_8888
    )
    val canvas = android.graphics.Canvas(bitmap)

    val triangle = android.graphics.Path().apply {
        moveTo(32f, 5f)
        lineTo(60f, 56f)
        lineTo(4f, 56f)
        close()
    }

    val orange = android.graphics.Paint(
        android.graphics.Paint.ANTI_ALIAS_FLAG
    ).apply {
        color = android.graphics.Color.rgb(255, 145, 0)
        style = android.graphics.Paint.Style.FILL
    }

    val outline = android.graphics.Paint(
        android.graphics.Paint.ANTI_ALIAS_FLAG
    ).apply {
        color = android.graphics.Color.rgb(30, 30, 30)
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = 5f
        strokeJoin = android.graphics.Paint.Join.ROUND
    }

    canvas.drawPath(triangle, orange)
    canvas.drawPath(triangle, outline)

    val black = android.graphics.Paint(
        android.graphics.Paint.ANTI_ALIAS_FLAG
    ).apply {
        color = android.graphics.Color.BLACK
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = 4.5f
        strokeCap = android.graphics.Paint.Cap.ROUND
        strokeJoin = android.graphics.Paint.Join.ROUND
    }

    /*
     * Stark vereinfachtes Baustellen-Piktogramm:
     * Kopf, Körper/Arm, Schaufel und Erdhaufen.
     */
    canvas.drawCircle(
        27f,
        25f,
        4f,
        android.graphics.Paint(
            android.graphics.Paint.ANTI_ALIAS_FLAG
        ).apply {
            color = android.graphics.Color.BLACK
            style = android.graphics.Paint.Style.FILL
        }
    )

    canvas.drawLine(28f, 30f, 35f, 41f, black)
    canvas.drawLine(31f, 33f, 42f, 29f, black)
    canvas.drawLine(34f, 40f, 27f, 48f, black)
    canvas.drawLine(35f, 40f, 44f, 47f, black)

    // Schaufelstiel
    canvas.drawLine(41f, 28f, 47f, 45f, black)

    // Schaufelblatt
    val shovel = android.graphics.Path().apply {
        moveTo(43f, 44f)
        lineTo(50f, 43f)
        lineTo(48f, 50f)
        close()
    }
    canvas.drawPath(
        shovel,
        android.graphics.Paint(
            android.graphics.Paint.ANTI_ALIAS_FLAG
        ).apply {
            color = android.graphics.Color.BLACK
            style = android.graphics.Paint.Style.FILL
        }
    )

    // Erdhaufen
    canvas.drawLine(16f, 49f, 29f, 49f, black)

    return bitmap
}


/*
 * Temporäre Navigations-Performance-Diagnose.
 * Keine Protokollierung geografischer Koordinaten.
 */
private class NavigationFrameDiagnostics(
    private val context: android.content.Context
) {

    private var active = false

    private var reportAt = 0L
    private var lastUiFrame = 0L
    private var lastRenderFrame = 0L

    private var lastFixAt = 0L
    private var lastFixStamp = Long.MIN_VALUE

    private var lastPositionAt = 0L
    private var lastLat: Double? = null
    private var lastLon: Double? = null

    private var source = "none"

    private var uiFrames = 0
    private var renderFrames = 0
    private var gpsUpdates = 0
    private var positionUpdates = 0
    private var cameraMoves = 0

    private var uiMax = 0L
    private var renderMax = 0L
    private var gpsMax = 0L
    private var cameraMax = 0L

    private fun ms(nanos: Long): Long =
        nanos.coerceAtLeast(0L) / 1_000_000L

    private fun clearWindow() {
        uiFrames = 0
        renderFrames = 0
        gpsUpdates = 0
        positionUpdates = 0
        cameraMoves = 0

        uiMax = 0L
        renderMax = 0L
        gpsMax = 0L
        cameraMax = 0L
    }

    @Synchronized
    fun renderFrame() {

        if (!active) return

        val now = System.nanoTime()

        if (lastRenderFrame != 0L) {
            renderMax = maxOf(
                renderMax,
                now - lastRenderFrame
            )
        }

        lastRenderFrame = now
        renderFrames++
    }

    @Synchronized
    fun cameraMove(durationNanos: Long) {

        if (!active) return

        cameraMoves++

        cameraMax = maxOf(
            cameraMax,
            durationNanos
        )
    }

    @Synchronized
    fun tick(
        enabled: Boolean,
        frameNanos: Long,
        fix: NavigationGpsFix?,
        simulation: Boolean,
        centered: Boolean,
        mapReady: Boolean
    ) {

        if (!enabled) {
            active = false
            return
        }

        val now = System.nanoTime()

        if (!active) {
            active = true
            reportAt = now

            lastUiFrame = 0L
            lastRenderFrame = now

            lastFixAt = 0L
            lastFixStamp = Long.MIN_VALUE

            lastPositionAt = 0L
            lastLat = null
            lastLon = null

            source = "none"

            clearWindow()
        }

        if (lastUiFrame != 0L) {
            uiMax = maxOf(
                uiMax,
                frameNanos - lastUiFrame
            )
        }

        lastUiFrame = frameNanos
        uiFrames++

        val newSource = fix?.source ?: "none"

        if (source != newSource) {
            source = newSource
            lastFixStamp = Long.MIN_VALUE
            lastFixAt = 0L
            lastPositionAt = 0L
            lastLat = null
            lastLon = null
        }

        if (fix != null) {

            if (fix.timestampNanos != lastFixStamp) {

                if (lastFixAt != 0L) {
                    gpsMax = maxOf(
                        gpsMax,
                        now - lastFixAt
                    )
                }

                lastFixAt = now
                lastFixStamp = fix.timestampNanos
                gpsUpdates++
            }

            if (
                lastLat != fix.point.lat ||
                lastLon != fix.point.lon
            ) {
                lastLat = fix.point.lat
                lastLon = fix.point.lon
                lastPositionAt = now
                positionUpdates++
            }
        }

        if (now - reportAt >= 1_000_000_000L) {

            val renderGap = maxOf(
                renderMax,
                now - lastRenderFrame
            )

            val gpsGap = if (lastFixAt != 0L) {
                maxOf(gpsMax, now - lastFixAt)
            } else {
                gpsMax
            }

            val positionAge =
                if (lastPositionAt != 0L) {
                    ms(now - lastPositionAt)
                } else {
                    -1L
                }

            NavigationPerformanceStore.record(
                context,
                listOf(
                    System.currentTimeMillis(),
                    source,
                    simulation,
                    centered,
                    mapReady,
                    ms(now - reportAt),
                    uiFrames,
                    ms(uiMax),
                    renderFrames,
                    ms(renderGap),
                    gpsUpdates,
                    ms(gpsGap),
                    positionUpdates,
                    positionAge,
                    cameraMoves,
                    ms(cameraMax)
                ).joinToString(",")
            )

            android.util.Log.i(
                "DashNavPerf",
                "source=$source " +
                    "windowMs=${ms(now - reportAt)} " +
                    "uiFrames=$uiFrames " +
                    "uiMaxMs=${ms(uiMax)} " +
                    "renderFrames=$renderFrames " +
                    "renderMaxMs=${ms(renderGap)} " +
                    "gpsUpdates=$gpsUpdates " +
                    "gpsMaxMs=${ms(gpsGap)} " +
                    "positionUpdates=$positionUpdates " +
                    "positionAgeMs=$positionAge " +
                    "cameraMoves=$cameraMoves " +
                    "cameraMaxMs=${ms(cameraMax)}"
            )

            clearWindow()
            reportAt = now
        }
    }
}
