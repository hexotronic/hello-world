package app.flowpilot.engine

import app.flowpilot.model.ParamValue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class StartingPointsTest {
    @Test
    fun `lists flow beginnings by number without hidden ones`() {
        val flow = testFlow(
            block(7, "flow.flow_beginning", params = mapOf("title" to ParamValue.Fixed.text("Evening"))),
            begin(1, 3),
            block(4, "flow.flow_beginning", params = mapOf("hideFromStartList" to ParamValue.Fixed.bool(true))),
            logLine(3, "x"),
            block(5, "flow.flow_beginning", params = mapOf("hideFromStartList" to ParamValue.Expr("1"))),
        )
        assertEquals(
            listOf(StartingPoint(1, null), StartingPoint(5, null), StartingPoint(7, "Evening")),
            StartingPoints.of(flow),
        )
    }

    @Test
    fun `no beginnings gives an empty list`() {
        assertEquals(emptyList<StartingPoint>(), StartingPoints.of(testFlow(logLine(1, "x"))))
    }
}
