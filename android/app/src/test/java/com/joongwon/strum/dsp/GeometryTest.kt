package com.joongwon.strum.dsp

import org.junit.Assert.*
import org.junit.Test

class GeometryTest {
    @Test fun recoversOffAxisPositionsFromTwoEllipticPaths() {
        for (geometry in listOf(Geometry(Point(0.0, 0.14), Point(0.0, -0.015)),
            Geometry(Point(0.008, 0.145), Point(-0.012, 0.005)))) {
            for (truth in listOf(Point(0.12, -0.05), Point(0.2, 0.07), Point(0.28, 0.2))) {
                val estimate = geometry.locate(geometry.path(truth, 0), geometry.path(truth, 1))
                assertNotNull(estimate)
                assertTrue("Truth=$truth, estimate=$estimate", estimate!!.distance(truth) < 0.001)
            }
        }
    }

    @Test fun rejectsImpossiblePaths() {
        val geometry = Geometry(Point(0.0, 0.14), Point(0.0, -0.015))
        assertNull(geometry.locate(0.10, 0.40))
        assertNull(geometry.locate(Double.NaN, 0.4))
        assertNull(geometry.locate(0.8, 0.1))
    }

    @Test(expected = IllegalArgumentException::class) fun duplicateMicrophonesCannotDefine2D() {
        Geometry(Point(0.0, 0.14), Point(0.0, 0.14))
    }

    @Test fun paperEquationRecoversAWholeWorkspaceGrid() {
        val g = Geometry(Point(0.0, 0.14), Point(0.0, -0.015))
        for (x in listOf(0.02, 0.08, 0.18, 0.35, 0.48)) {
            for (y in listOf(-0.25, -0.03, 0.0, 0.12, 0.4)) {
                val truth = Point(x, y)
                val estimate = g.locate(g.path(truth, 0), g.path(truth, 1))
                assertNotNull("Missing intersection for $truth", estimate)
                assertEquals(truth.x, estimate!!.x, 1e-9)
                assertEquals(truth.y, estimate.y, 1e-9)
            }
        }
    }
}
