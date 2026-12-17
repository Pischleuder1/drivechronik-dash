package de.drivechronik.dash

import de.drivechronik.dash.routing.RoutePoint
import kotlin.math.*

internal class NavigationPositionPredictor {

    private companion object {
        const val MAX_AGE_NANOS = 2_500_000_000L
        const val MAX_DISTANCE_METERS = 100.0
        const val EARTH_RADIUS = 6_371_000.0
    }

    private var lastFix: NavigationGpsFix? = null
    private var anchorTime = 0L
    private var lastTick = 0L
    private var distance = 0.0
    private var rendered: RoutePoint? = null

    fun reset() {
        lastFix = null
        anchorTime = 0L
        lastTick = 0L
        distance = 0.0
        rendered = null
    }

    fun predict(
        fix: NavigationGpsFix?,
        nowNanos: Long,
        speedMps: Double?
    ): RoutePoint? {

        if (fix == null) {
            reset()
            return null
        }

        if (nowNanos < fix.timestampNanos) {
            reset()
            return fix.point
        }

        val previous = lastFix

        // Nur echte Koordinatenaenderungen oder ein
        // Quellenwechsel setzen den Ausgangspunkt neu.
        if (
            previous == null ||
            previous.source != fix.source ||
            previous.point.lat != fix.point.lat ||
            previous.point.lon != fix.point.lon ||
            fix.timestampNanos < previous.timestampNanos ||
            nowNanos < lastTick
        ) {
            lastFix = fix
            anchorTime = fix.timestampNanos
            lastTick = nowNanos
            distance = 0.0
            rendered = fix.point
            return fix.point
        }

        lastFix = fix

        val endTime = anchorTime + MAX_AGE_NANOS

        val dt = (
            minOf(nowNanos, endTime) -
                maxOf(lastTick, anchorTime)
        ).coerceAtLeast(0L) / 1_000_000_000.0

        lastTick = nowNanos

        val position = rendered ?: fix.point

        val speed = speedMps?.takeIf {
            it.isFinite() && it in 1.5..70.0
        } ?: return position

        val heading = fix.heading?.takeIf {
            it.isFinite() && it in 0f..360f
        } ?: return position

        val step = minOf(
            speed * dt,
            (MAX_DISTANCE_METERS - distance)
                .coerceAtLeast(0.0)
        )

        if (step <= 0.0) return position

        distance += step

        // Geodaetische Fortschreibung auf der Erdoberflaeche.
        val latitude = Math.toRadians(position.lat)
        val longitude = Math.toRadians(position.lon)
        val direction = Math.toRadians(heading.toDouble())
        val angularDistance = step / EARTH_RADIUS

        val newLatitude = asin(
            (
                sin(latitude) * cos(angularDistance) +
                    cos(latitude) * sin(angularDistance) *
                    cos(direction)
            ).coerceIn(-1.0, 1.0)
        )

        val newLongitude = longitude + atan2(
            sin(direction) * sin(angularDistance) *
                cos(latitude),
            cos(angularDistance) -
                sin(latitude) * sin(newLatitude)
        )

        val point = RoutePoint(
            Math.toDegrees(newLatitude),
            (
                Math.toDegrees(newLongitude) +
                    540.0
            ) % 360.0 - 180.0
        )

        rendered = point

        return point
    }
}
