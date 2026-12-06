package com.joongwon.strum.dsp

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

data class Point(val x: Double, val y: Double) {
    fun distance(other: Point) = hypot(x - other.x, y - other.y)
    val norm get() = hypot(x, y)
}

/** Speaker is (0,0), metres; the interaction region is the x > 0 half-plane. */
data class Geometry(val mic0: Point, val mic1: Point) {
    init {
        require(listOf(mic0.x, mic0.y, mic1.x, mic1.y).all { it.isFinite() })
        require(mic0.norm > 0.001 && mic1.norm > 0.001)
        require(mic0.distance(mic1) > 0.02) { "Microphones must be spatially separated" }
    }

    fun path(point: Point, channel: Int) = point.norm + point.distance(if (channel == 0) mic0 else mic1)

    /** Solves the two bistatic ellipses. Unlike range/2, this also handles off-axis motion. */
    fun locate(d0: Double, d1: Double, previous: Point? = null): Point? {
        if (!d0.isFinite() || !d1.isFinite() || d0 <= mic0.norm || d1 <= mic1.norm) return null
        if (abs(d0 - d1) > mic0.distance(mic1)) return null
        if (abs(mic0.x) < 1e-9 && abs(mic1.x) < 1e-9 && mic0.y > 0 && mic1.y < 0) {
            return paperPosition(d0, d1)?.takeIf { valid(it, d0, d1) }
        }
        val candidates = mutableListOf<Point>()
        val seeds = buildList {
            previous?.let { add(it) }
            for (x in listOf(0.04, 0.15, 0.3)) for (y in listOf(-0.15, 0.0, 0.15, 0.3)) add(Point(x, y))
        }
        for (seed in seeds) {
            var p = seed
            repeat(45) {
                val r = p.norm.coerceAtLeast(1e-6)
                val r0 = p.distance(mic0).coerceAtLeast(1e-6)
                val r1 = p.distance(mic1).coerceAtLeast(1e-6)
                val a = p.x / r + (p.x - mic0.x) / r0
                val b = p.y / r + (p.y - mic0.y) / r0
                val c = p.x / r + (p.x - mic1.x) / r1
                val d = p.y / r + (p.y - mic1.y) / r1
                val det = a * d - b * c
                if (abs(det) > 1e-5) {
                    val e0 = r + r0 - d0
                    val e1 = r + r1 - d1
                    val dx = ((d * e0 - b * e1) / det).coerceIn(-0.05, 0.05)
                    val dy = ((a * e1 - c * e0) / det).coerceIn(-0.05, 0.05)
                    p = Point((p.x - dx * 0.8).coerceAtLeast(0.001), p.y - dy * 0.8)
                }
            }
            if (valid(p, d0, d1) && candidates.none { it.distance(p) < 1e-4 }) candidates.add(p)
        }
        // A general layout can have two intersections in x>0. Do not pick a seed arbitrarily.
        return if (previous == null) candidates.singleOrNull()
        else candidates.minByOrNull { it.distance(previous) }
    }

    /** LLAP paper Eq. (6): S=(0,0), M0=(0,L1), M1=(0,-L2), x>0. */
    private fun paperPosition(d0: Double, d1: Double): Point? {
        val l1 = mic0.y
        val l2 = -mic1.y
        val denominator = 2 * (d0 * l2 + d1 * l1)
        if (denominator <= 1e-12) return null
        val radicand = (d0 * d0 - l1 * l1) * (d1 * d1 - l2 * l2) *
            ((l1 + l2) * (l1 + l2) - (d0 - d1) * (d0 - d1))
        if (radicand < 0) return null
        val x = sqrt(radicand) / denominator
        val y = (d1 * l1 * l1 - d0 * l2 * l2 - d0 * d0 * d1 + d1 * d1 * d0) / denominator
        return Point(x, y).takeIf { it.x.isFinite() && it.y.isFinite() }
    }

    private fun valid(p: Point, d0: Double, d1: Double) =
        p.x in 0.005..0.5 && p.y in -0.4..0.5 &&
            abs(path(p, 0) - d0) < 0.002 && abs(path(p, 1) - d1) < 0.002
}
