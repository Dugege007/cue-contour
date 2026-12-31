package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 台呢色库边与外扶手的接缝。须有独立的外退量、高度依据，不能拿袋口尺寸或球心高度替代。 */
data class RailBand(val setbackMm: Double, val heightMm: Double) {
    init { require(setbackMm in 10.0..110.0 && heightMm in 15.0..65.0) }

    private class Line(val p: TablePoint, val direction: Vec) {
        fun intersection(next: Line): TablePoint {
            val det = direction.cross(next.direction)
            require(abs(det) > .2 * direction.length * next.direction.length)
            return p + direction * ((next.p - p).cross(next.direction) / det)
        }
    }

    /** 仅接收已粗分为单桌的画面。四边均需独立的长直段支持，回到台布面后重新验证。 */
    internal fun refine(photo: TablePhoto, initial: CameraCalibration): CameraCalibration? {
        require(initial.info == photo.info)
        val table = initial.table
        val w = table.widthMm
        val h = table.heightMm
        val d = setbackMm
        val corners = listOf(TablePoint(-d,-d), TablePoint(w+d,-d), TablePoint(w+d,h+d), TablePoint(-d,h+d))
        val rimPockets = table.pockets.mapValues { (id, pocket) -> pocket.copy(entry = id.anchor(w + 2*d, h + 2*d)) }
        val expanded = TableSpec(w + 2*d, h + 2*d, table.ballDiameterMm, rimPockets, "rim-${table.revision}")
        var camera = initial
        return try {
            repeat(2) {
                val edges = corners.indices.map { i ->
                    fitLine(photo, camera, corners[i], corners[(i+1)%4]) ?: return null
                }
                val rim = edges.indices.map { i ->
                    val meeting = edges[(i+3)%4].intersection(edges[i])
                    if (meeting.distanceTo(corners[i]) > 205) return null
                    camera.project(meeting, heightMm)
                }
                val top = CameraCalibration.fit(expanded, photo.info, rim)
                val bed = listOf(TablePoint(d,d), TablePoint(w+d,d), TablePoint(w+d,h+d), TablePoint(d,h+d))
                    .map { top.project(it, -heightMm) }
                camera = CameraCalibration.fit(table, photo.info, bed)
            }
            camera.takeIf { it.metricResidual < .09 }
        } catch (_: IllegalArgumentException) { null }
    }

    private fun fitLine(photo: TablePhoto, camera: CameraCalibration, a: TablePoint, b: TablePoint): Line? {
        val along = b - a
        val inward = along.unit.right
        val hits = mutableListOf<Vec>()
        for (i in 5..35) {
            if (i in 18..22) continue
            val t = i / 40.0
            val pivot = a + along * t
            val inside = camera.project(pivot + inward * 190.0, heightMm)
            val outside = camera.project(pivot - inward * 160.0, heightMm)
            val ray = Vec(outside.xPx - inside.xPx, outside.yPx - inside.yPx)
            val steps = ceil(ray.length).toInt()
            if (steps !in 8..2000) continue
            var run = 0
            // 外扶手向内遇到的第一段连续台呢。库鼻阴影夹在两段绿色之间时不能取内侧阴影。
            var blank = 0
            for (k in steps downTo 0) {
                val x = inside.xPx + k * ray.x / steps
                val y = inside.yPx + k * ray.y / steps
                if (x < 0 || y < 0 || x >= photo.info.widthPx || y >= photo.info.heightPx) continue
                if (!photo.visible(x.toInt(), y.toInt())) break
                if (!ClothAssist.isClothColor(photo.pixel(x.toInt(), y.toInt()))) {
                    run = 0
                    blank++
                } else if (++run >= 3 && blank >= 2) {
                    val boundary = k + run - .5
                    val pt = ImagePoint(inside.xPx + boundary * ray.x / steps,
                        inside.yPx + boundary * ray.y / steps)
                    val hit = camera.unproject(pt, heightMm) ?: break
                    val delta = (hit - pivot).dot(inward)
                    if (abs(delta) < 155) hits += Vec(t, delta)
                    break
                }
            }
        }
        if (hits.size < 12) return null
        val slopes = buildList {
            for (u in hits) for (v in hits) if (v.x - u.x > .22) add((v.y - u.y) / (v.x - u.x))
        }
        if (slopes.isEmpty()) return null
        var slope = slopes.median()
        var intercept = hits.map { it.y - slope * it.x }.median()
        val error = hits.map { abs(it.y - intercept - it.x * slope) }.median()
        if (error > 14) return null
        val clean = hits.filter { abs(it.y - intercept - it.x * slope) <= max(3.0, 3.5 * error) }
        if (clean.size < 10 || clean.last().x - clean.first().x < .45) return null
        val x = clean.map { it.x }.average()
        val y = clean.map { it.y }.average()
        slope = clean.sumOf { (it.x - x) * (it.y - y) } / clean.sumOf { (it.x - x).pow(2) }
        intercept = y - slope * x
        return Line(a + inward * intercept, along + inward * slope)
    }
}
