package com.this_way_up.rabbit.ui.charts

import kotlin.math.abs

/**
 * Largest-Triangle-Three-Buckets: reduces [data] (sorted by x) to at most [threshold] points while keeping its
 * shape: each bucket keeps the point forming the largest triangle with its neighbours, so peaks and dips survive.
 * The first and last points are always kept.
 */
fun <T> lttb(data: List<T>, threshold: Int, x: (T) -> Double, y: (T) -> Double): List<T> {
    if (threshold >= data.size || threshold < 3) return data
    val sampled = ArrayList<T>(threshold)
    val every = (data.size - 2).toDouble() / (threshold - 2)
    var a = 0
    sampled += data[0]
    for (i in 0 until threshold - 2) {
        // The average of the next bucket is the triangle's third corner.
        val nextStart = (((i + 1) * every).toInt() + 1).coerceAtMost(data.size - 1)
        val nextEnd = (((i + 2) * every).toInt() + 1).coerceAtMost(data.size)
        var avgX = 0.0
        var avgY = 0.0
        val nextCount = (nextEnd - nextStart).coerceAtLeast(1)
        for (j in nextStart until nextEnd) { avgX += x(data[j]); avgY += y(data[j]) }
        avgX /= nextCount
        avgY /= nextCount

        val start = ((i * every).toInt() + 1)
        val end = (((i + 1) * every).toInt() + 1).coerceAtMost(data.size - 1)
        val ax = x(data[a])
        val ay = y(data[a])
        var best = start
        var bestArea = -1.0
        for (j in start until end) {
            val area = abs((ax - avgX) * (y(data[j]) - ay) - (ax - x(data[j])) * (avgY - ay))
            if (area > bestArea) { bestArea = area; best = j }
        }
        sampled += data[best]
        a = best
    }
    sampled += data[data.size - 1]
    return sampled
}
