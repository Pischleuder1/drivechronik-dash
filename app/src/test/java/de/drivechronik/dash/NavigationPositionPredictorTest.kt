package de.drivechronik.dash

import de.drivechronik.dash.routing.RoutePoint
import org.junit.Assert.*
import org.junit.Test

class NavigationPositionPredictorTest {

    private val start = 1_000_000_000L

    private fun fix(
        timestamp: Long = start,
        source: String = "tesla",
        heading: Float? = 90f
    ) = NavigationGpsFix(
        RoutePoint(52.0, 8.0),
        timestamp,
        source,
        heading
    )

    @Test
    fun firstFixIsNotMoved() {
        val p = NavigationPositionPredictor()

        assertEquals(
            fix().point,
            p.predict(fix(), start, 20.0)
        )
    }

    @Test
    fun positionAdvancesBetweenGpsUpdates() {
        val p = NavigationPositionPredictor()

        p.predict(fix(), start, 10.0)

        val a = p.predict(
            fix(), start + 500_000_000L, 10.0
        )!!

        val b = p.predict(
            fix(), start + 1_000_000_000L, 10.0
        )!!

        assertTrue(a.lon > fix().point.lon)
        assertTrue(b.lon > a.lon)
    }

    @Test
    fun predictionStopsAfterTimeLimit() {
        val p = NavigationPositionPredictor()

        p.predict(fix(), start, 10.0)

        val a = p.predict(
            fix(), start + 2_500_000_000L, 10.0
        )

        val b = p.predict(
            fix(), start + 5_000_000_000L, 10.0
        )

        assertEquals(a, b)
    }

    @Test
    fun standstillDoesNotMovePosition() {
        val p = NavigationPositionPredictor()

        p.predict(fix(), start, 0.0)

        assertEquals(
            fix().point,
            p.predict(
                fix(), start + 1_000_000_000L, 0.0
            )
        )
    }

    @Test
    fun missingHeadingDoesNotMovePosition() {
        val p = NavigationPositionPredictor()
        val g = fix(heading = null)

        p.predict(g, start, 20.0)

        assertEquals(
            g.point,
            p.predict(g, start + 1_000_000_000L, 20.0)
        )
    }

    @Test
    fun sourceChangeResetsPrediction() {
        val p = NavigationPositionPredictor()

        p.predict(fix(), start, 10.0)

        p.predict(
            fix(), start + 500_000_000L, 10.0
        )

        val phone = fix(
            timestamp = start + 1_000_000_000L,
            source = "phone"
        )

        assertEquals(
            phone.point,
            p.predict(
                phone, start + 1_000_000_000L, 10.0
            )
        )
    }

    @Test
    fun gpsOutageClearsPrediction() {
        val p = NavigationPositionPredictor()

        p.predict(fix(), start, 10.0)

        assertNull(
            p.predict(null, start + 1_000_000_000L, 10.0)
        )
    }
}
