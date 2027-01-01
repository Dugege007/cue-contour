package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 已按相机或图片方向转正的 ARGB 像素。同步只读借用，不带平台 Bitmap。 */
class TablePhoto private constructor(
    val info: FrameInfo, private val argb: IntArray, private val mask: TableMask?,
    val stripes: StripeCalibration,
) {
    constructor(info: FrameInfo, argb: IntArray) : this(info, argb, null, StripeCalibration.DEFAULT)
    constructor(info: FrameInfo, argb: IntArray, stripes: StripeCalibration) : this(info, argb, null, stripes)
    init {
        require(info.widthPx.toLong() * info.heightPx == argb.size.toLong())
    }

    fun visible(x: Int, y: Int) = mask?.contains(x, y) ?: (x in 0 until info.widthPx && y in 0 until info.heightPx)
    fun pixel(x: Int, y: Int) = if (visible(x, y)) argb[y * info.widthPx + x] else 0

    /** 台布采样点位于每格中心。外圈保持 0，便于连通搜索，不向调用方暴露像素数组。 */
    internal fun clothGrid(step: Int): IntArray {
        val count = info.widthPx / step
        val rows = info.heightPx / step
        val pitch = count+2
        val grid = IntArray(pitch*(rows+2))
        val width = info.widthPx
        for (j in 0 until rows) {
            val y = j*step+step/2
            var x = step/2
            var offset = (j+1)*pitch+1
            repeat(count) {
                grid[offset++] = if (mask == null || mask.contains(x,y))
                    ClothAssist.clothTone(argb[y*width+x]) else -1
                x += step
            }
        }
        return grid
    }

    /** 复制时直接清空无权读取的像素。二次裁剪不能恢复已排除区域。 */
    fun masked(region: TableMask): TablePhoto {
        require(region.info == info)
        val allowed = mask?.intersect(region) ?: region
        val copy = IntArray(argb.size)
        for (y in 0 until info.heightPx) for (x in 0 until info.widthPx) {
            val i = y * info.widthPx + x
            if (allowed.contains(x, y)) copy[i] = argb[i]
        }
        return TablePhoto(info, copy, allowed, stripes)
    }
}

data class LocatedBall(val center: TablePoint, val observation: BallObservation)

/** 连通台布的粗轮廓，不表示距离、身份或已核准的四角。 */
data class ClothPatch(val outline: List<ImagePoint>, val clipped: Boolean, val support: Double)

data class TableSurvey(val regions: List<ClothPatch>, val suggestion: List<ImagePoint>) {
    val ambiguous get() = regions.size > 1
}

class AmbiguousCrop : IllegalArgumentException("框内无法分出一张球桌，请只拍最近桌，或重新标出它的四角。")

/**
 * 单张静态照片的颜色辅助。需要用户确认内沿和球类，不能估计视频跟踪质量。
 * 不认识的台呢不猜位置，返回空结果以便手动校正或补拍。
 */
object ClothAssist {
    fun corners(photo: TablePhoto, table: TableSpec) = survey(photo, table).suggestion

    fun survey(photo: TablePhoto, table: TableSpec): TableSurvey {
        val regions = regions(photo)
        val suggestion = if (regions.size == 1) suggest(photo, table) else emptyList()
        return TableSurvey(regions, suggestion)
    }

    /** 全帧只做粗分。不能让靠近边缘的另一种台呢颜色被中心色或大面积压掉。 */
    fun regions(photo: TablePhoto): List<ClothPatch> = parts(Grid(photo,384)).map { it.patch }

    private class Part(val patch: ClothPatch, val samples: IntArray) {
        fun enters(image: Grid, region: TableMask) = samples.any { region.contains(image.point(it)) }
    }

    private fun parts(image: Grid): List<Part> {
        val mask = BooleanArray(image.size) { isClothColor(image[it]) }
        return image.components(mask, separateTones = true).mapNotNull { samples ->
            patch(image,samples)?.let { Part(it,samples) }
        }
    }

    /** 仅按用户点到的台布找四角。点错、截断或另一片进入选区时不改选其他台布。 */
    fun cornersAt(photo: TablePhoto, table: TableSpec, point: ImagePoint): List<ImagePoint> {
        if (point.xPx < 0 || point.yPx < 0) return emptyList()
        val color = photo.pixel(point.xPx.toInt(),point.yPx.toInt())
        if (!isClothColor(color)) return emptyList()
        val image = Grid(photo,384)
        val x = (point.xPx / image.step).toInt()
        val y = (point.yPx / image.step).toInt()
        if (x !in 0 until image.w || y !in 0 until image.h) return emptyList()
        val index = y * image.w + x
        if (abs(hue(image[index]) - hue(color)) > 6) return emptyList()
        val parts = parts(image)
        val picked = parts.singleOrNull { index in it.samples } ?: return emptyList()
        if (picked.patch.clipped || picked.patch.support < 1.0 / 16) return emptyList()
        val region = TableMask.polygon(photo.info,picked.patch.outline)
        if (parts.any { it !== picked && it.enters(image,region) }) return emptyList()
        val points = suggest(photo.masked(region),table)
        return points.takeIf { it.size == 4 && inside(it,point) } ?: emptyList()
    }

    internal fun isClothColor(rgb: Int) = clothTone(rgb) >= 0

    /** 供实时粗分辨别同一色系。单张照片的多桌与人工确认规则不变。 */
    internal fun clothTone(rgb: Int): Int {
        val r = rgb.red
        val g = rgb.green
        val b = rgb.blue
        val high = max(g,b)
        if (high < 47 || high < r) return -1
        val range = high-minOf(r,g,b)
        if (range < 27) return -1
        val tone = if (g >= b) 24+12*(b-r)/range else 48+12*(r-g)/range
        return if (tone in 15..49) tone else -1
    }

    /** 限已隔离的目标。多处颜色都落在粗分色域时，直边搜索只认本帧目标台呢。 */
    internal fun clothMatcher(photo: TablePhoto): ((Int) -> Boolean)? {
        val reference = Grid(photo,144).felt(null) ?: return null
        return { color -> isClothColor(color) && abs(hue(color) - reference.tone) <= 5 }
    }

    /** 在当前台面内稀疏取色，供已知球位的小窗口逐帧复核。 */
    internal fun localFelt(photo: TablePhoto, camera: CameraCalibration, tone: Int): Cloth? {
        val table = camera.table
        val corners = listOf(PocketId.TOP_LEFT,PocketId.TOP_RIGHT,PocketId.BOTTOM_RIGHT,PocketId.BOTTOM_LEFT)
            .map { camera.project(table.pockets.getValue(it).entry) }
        val felt = Grid(photo,104).felt(corners) ?: return null
        if (abs(felt.tone-tone) > 5) return null
        return felt
    }

    private fun patch(image: Grid, area: IntArray): ClothPatch? {
        // 每行取两个极端点再计算凸包，降低大面积台布的计算开销。
        val left = IntArray(image.h) { image.w }
        val right = IntArray(image.h) { -1 }
        for (i in area) {
            val y = i / image.w
            val x = i % image.w
            left[y] = min(left[y], x)
            right[y] = max(right[y], x)
        }
        val contour = buildList {
            for (y in left.indices) {
                if (right[y] <= left[y]) continue
                add(image.point(y * image.w + left[y]))
                add(image.point(y * image.w + right[y]))
            }
        }
        if (contour.size < 4) return null
        val hull = hull(contour)
        if (hull.size < 3) return null
        val clipped = area.any {
            it % image.w == 0 || it % image.w == image.w - 1 || it < image.w || it >= image.size - image.w
        }
        return ClothPatch(hull, clipped, area.size.toDouble() / image.size)
    }

    private fun suggest(photo: TablePhoto, table: TableSpec): List<ImagePoint> {
        // 粗分的色域包含库边。只有排除多桌后才按单桌的台呢色调细化边线。
        val image = Grid(photo, 384)
        val felt = image.felt(null) ?: return emptyList()
        val area = image.components(BooleanArray(image.size) { felt.matches(image[it]) })
            .singleOrNull { it.size >= image.size / 16 } ?: return emptyList()
        val hull = patch(image, area)?.outline ?: return emptyList()
        if (hull.size < 4) return emptyList()
        val candidates = quad(hull)
        // 一角贴住图像边界时最大四边形可能只是裁剪框，改请用户补拍或手选。
        if (candidates.isEmpty() || candidates.any {
            min(it.xPx, photo.info.widthPx - it.xPx) < photo.info.widthPx * .005 ||
                min(it.yPx, photo.info.heightPx - it.yPx) < photo.info.heightPx * .005
        }) return emptyList()
        val first = candidates.indices.minBy { candidates[it].xPx + candidates[it].yPx }
        for (shift in 0..1) {
            val order = List(4) { candidates[(first + shift + it) % 4] }
            val fit = runCatching { CameraCalibration.fit(table, photo.info, order) }.getOrNull() ?: continue
            val refined = try {
                refineEdges(photo, fit, felt)
            } catch (_: IllegalArgumentException) {
                return order
            }
            return if (runCatching { CameraCalibration.fit(table, photo.info, refined) }.isSuccess) refined else order
        }
        return emptyList()
    }

    /** 在四条长直段上分别找靠台布侧的颜色变化，避开角袋与中袋。 */
    private fun refineEdges(photo: TablePhoto, fit: CameraCalibration, cloth: Cloth): List<ImagePoint> {
        val w = fit.table.widthMm
        val h = fit.table.heightMm
        val bounds = listOf(TablePoint(.0,.0), TablePoint(w,.0), TablePoint(w,h), TablePoint(.0,h))
        fun rgb(p: TablePoint): Int? {
            val px = fit.project(p)
            if (px.xPx !in 0.0..(photo.info.widthPx - 1.0) || px.yPx !in 0.0..(photo.info.heightPx - 1.0)) return null
            return photo.pixel(px.xPx.toInt(), px.yPx.toInt())
        }
        fun List<Double>.mid() = sorted()[size / 2]
        data class Line(val from: TablePoint, val direction: Vec)
        val lines = bounds.indices.map { i ->
            val a = bounds[i]
            val along = bounds[(i + 1) % 4] - a
            val normal = along.unit.right
            val hits = mutableListOf<Vec>()
            for (j in 4..36) {
                if (j in 17..23) continue
                val t = j / 40.0
                val onEdge = a + along * t
                val samples = (110..180 step 10).mapNotNull { rgb(onEdge + normal * it.toDouble()) }
                    .filter { cloth.matches(it) }
                if (samples.size < 5) continue
                val light = samples.map { it.bright.toDouble() }.mid()
                for (mm in 90 downTo -67 step 3) {
                    val col = rgb(onEdge + normal * mm.toDouble()) ?: break
                    if (!cloth.matches(col) || col.bright < light * .83 || col.bright > light * 1.24) {
                        if (mm < 86) hits += Vec(t, mm + 1.5)
                        break
                    }
                }
            }
            if (hits.size < 9) return@map Line(a, along)
            val slopes = buildList {
                for (u in hits) for (v in hits) if (v.x - u.x > .15) add((v.y - u.y) / (v.x - u.x))
            }
            if (slopes.isEmpty()) return@map Line(a, along)
            val k = slopes.mid()
            val b = hits.map { it.y - k * it.x }.mid()
            if (abs(b) > 75 || abs(b + k) > 75) Line(a, along)
            else Line(a + normal * b, along + normal * k)
        }
        return lines.indices.map { i ->
            val before = lines[(i + 3) % 4]
            val after = lines[i]
            val t = (before.from - after.from).cross(before.direction) / after.direction.cross(before.direction)
            fit.project(after.from + after.direction * t)
        }
    }

    private enum class Contour { BASIC, ALIGNED, MEASURED_RAILS }

    fun locate(photo: TablePhoto, camera: CameraCalibration) = candidates(photo,camera,Contour.BASIC)

    /** 对齐快门在原图上重找球缘。没有实测库边规格，不能仅凭被裁切的残弧补球。 */
    fun locateAligned(photo: TablePhoto, camera: CameraCalibration): List<LocatedBall> =
        candidates(photo,camera,Contour.ALIGNED)

    internal fun locate(photo: TablePhoto, camera: CameraCalibration, refineContour: Boolean): List<LocatedBall> =
        candidates(photo,camera,if (refineContour) Contour.MEASURED_RAILS else Contour.BASIC)

    private fun candidates(photo: TablePhoto, camera: CameraCalibration, mode: Contour): List<LocatedBall> {
        require(photo.info == camera.info) { "标定与定格图不匹配" }
        val table = camera.table
        val d = table.ballDiameterMm
        val bounds = listOf(
            TablePoint(0.0, 0.0), TablePoint(table.widthMm, 0.0),
            TablePoint(table.widthMm, table.heightMm), TablePoint(0.0, table.heightMm),
        )
        val poly = bounds.map { camera.ballPixel(it) }
        val region = TableMask.polygon(photo.info, bounds.map { camera.project(it) })
        // 场地在台面周围时凸包会包住整桌。按实际取样点判断是否进入四角，框外片数不限。
        val coarse = Grid(photo,384)
        val parts = parts(coarse)
        if (parts.size > 1 && parts.singleOrNull { it.enters(coarse,region) } == null) throw AmbiguousCrop()
        val selected = photo.masked(region)
        val image = Grid(selected, 1440)
        val felt = image.felt(poly) ?: return emptyList()
        val dist = image.distance(poly, felt)
        val candidates = mutableListOf<LocatedBall>()
        for (i in image.w + 1 until dist.size - image.w - 1) {
            if (dist[i] < 6 || dist[i] < dist[i - 1] || dist[i] <= dist[i + 1] ||
                dist[i] < dist[i - image.w] || dist[i] <= dist[i + image.w]) continue
            val p = image.point(i)
            val center = camera.ballAt(p) ?: continue
            if (center.xMm !in 0.0..table.widthMm || center.yMm !in 0.0..table.heightMm) continue
            val radius = camera.radiusPx(center) / image.step
            if (radius < 2.4 || radius > 100.0) continue
            val fit = dist[i] / (3 * radius)
            if (fit !in .52..1.38) continue
            val first = image.appearance(i, radius, felt) ?: continue
            val refined = if (mode == Contour.BASIC) p else SphereEdge.refine(selected,camera.focalPx,p,radius*image.step,felt)
            val adjusted = camera.ballAt(refined) ?: continue
            if (adjusted.xMm !in 0.0..table.widthMm || adjusted.yMm !in 0.0..table.heightMm) continue
            val col = (refined.xPx / image.step).toInt()
            val row = (refined.yPx / image.step).toInt()
            val (ratio, kind) = if (refined == p) first else image.appearance(row * image.w + col, radius, felt) ?: first
            val confidence = (.35 * (1 - abs(fit - 1)) + .65 * ratio).coerceIn(0.0, 1.0)
            if (confidence >= .65) candidates += LocatedBall(adjusted, BallObservation(refined, kind, confidence))
        }
        val kept = keepCandidates(candidates,d,camera.takeIf { mode == Contour.ALIGNED })
        if (mode == Contour.MEASURED_RAILS && kept.size < 16) {
            SphereEdge.addPartial(selected, region, camera, felt, bounds, kept)
        }
        return kept
    }

    internal fun keepCandidates(
        candidates: List<LocatedBall>, d: Double, camera: CameraCalibration? = null,
    ): MutableList<LocatedBall> {
        val kept = mutableListOf<LocatedBall>()
        for (candidate in candidates.sortedByDescending { it.observation.confidence }) {
            if (kept.size == 16) break
            if (kept.any { it.center.distanceTo(candidate.center) < d * .80 }) continue
            // 低角度时纵深误差被放大。两个候选连较小的投影半径都没分开，不能算两颗独立可见的球。
            if (camera != null && kept.any { other ->
                val a = candidate.observation.center
                val b = other.observation.center
                hypot(a.xPx-b.xPx,a.yPx-b.yPx) < min(camera.radiusPx(candidate.center),camera.radiusPx(other.center))
            }) continue
            kept += candidate
        }
        // 圆度和台布占比不能裁决两颗同样像母球或黑八的球。保留位置，等其他视角或人工确认。
        for (kind in listOf(BallKind.CUE, BallKind.EIGHT)) {
            if (kept.count { it.observation.kind == kind } < 2) continue
            for ((i, ball) in kept.withIndex()) if (ball.observation.kind == kind) {
                kept[i] = ball.copy(observation = ball.observation.copy(kind = BallKind.UNKNOWN))
            }
        }
        return kept
    }

    private fun hull(points: List<ImagePoint>): List<ImagePoint> {
        val sorted = points.sortedWith(compareBy<ImagePoint> { it.xPx }.thenBy { it.yPx })
        fun chain(input: List<ImagePoint>): List<ImagePoint> {
            val acc = mutableListOf<ImagePoint>()
            for (p in input) {
                while (acc.size > 1 && cross(acc[acc.size - 2], acc.last(), p) <= 0) acc.removeAt(acc.lastIndex)
                acc.add(p)
            }
            return acc.dropLast(1)
        }
        return chain(sorted) + chain(sorted.asReversed())
    }

    /** 枚举对角线，分别选两侧最大三角形。 */
    internal fun quad(hull: List<ImagePoint>): List<ImagePoint> {
        var largest = 0.0
        var points = emptyList<ImagePoint>()
        for (i in hull.indices) for (j in i + 2 until hull.size) {
            val a = hull[i]
            val c = hull[j]
            var low = 0.0
            var high = 0.0
            var b = a
            var d = c
            for (p in hull) {
                val area = cross(a, c, p)
                if (area < low) { low = area; b = p }
                if (area > high) { high = area; d = p }
            }
            if (low < 0 && high > 0 && high - low > largest) {
                points = listOf(a, b, c, d)
                largest = high - low
            }
        }
        return points
    }
}

private fun cross(a: ImagePoint, b: ImagePoint, p: ImagePoint) =
    (b.xPx - a.xPx) * (p.yPx - a.yPx) - (b.yPx - a.yPx) * (p.xPx - a.xPx)

private fun inside(poly: List<ImagePoint>, p: ImagePoint): Boolean {
    for (i in 0..3) if (cross(poly[i], poly[(i + 1) % 4], p) < 0) return false
    return true
}

private val Int.red get() = this shr 16 and 255
private val Int.green get() = this shr 8 and 255
private val Int.blue get() = this and 255
private val Int.bright get() = maxOf(red, green, blue)
private val Int.chroma get() = bright - minOf(red, green, blue)

// 六扇区色相，单位为 5 度。保留绿色、青色及蓝色为候选台呢。
private fun hue(color: Int): Int {
    val range = color.chroma
    if (range < 12) return -1
    val r = color.red
    val g = color.green
    val b = color.blue
    return when (color.bright) {
        g -> 24 + 12 * (b - r) / range
        b -> 48 + 12 * (r - g) / range
        else -> (72 + 12 * (g - b) / range) % 72
    }
}

internal class Cloth(val tone: Int, val level: Double, val saturation: Double) {
    fun matches(color: Int): Boolean =
        color.bright > level * .43 && color.chroma > max(14.0, saturation * .35) &&
            abs(hue(color) - tone) <= 5

    // 台布与球可以同为绿色。阴影多沿用台布色相，不能只按饱和度把阴影并入球心。
    fun background(color: Int): Boolean = matches(color) && when (abs(hue(color) - tone)) {
        0, 1 -> true
        2 -> color.chroma * level <= 1.4 * saturation * color.bright
        else -> false
    }
}

/** 距离峰容易落在阴影一侧。按已知球径搜索周向边缘，离轴的球会沿偏心方向变宽。 */
private object SphereEdge {
    private val directions = List(24) { i -> Vec(cos(i * PI / 12), sin(i * PI / 12)) }

    private fun rays(photo: TablePhoto, focal: Double, p: ImagePoint, radius: Double): List<Vec> {
        val u = (p.xPx - photo.info.widthPx * .5) / focal
        val v = (p.yPx - photo.info.heightPx * .5) / focal
        return directions.map { unit ->
            val slope = unit.x * u + unit.y * v
            unit * (radius / sqrt(1 - slope * slope / (1 + u * u + v * v)))
        }
    }

    private fun contrast(a: Int, b: Int) = min(180, abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue))

    fun refine(photo: TablePhoto, focal: Double, p: ImagePoint, radius: Double, felt: Cloth): ImagePoint {
        if (radius < 4) return p
        val rays = rays(photo, focal, p, radius)
        fun score(x: Double, y: Double): Double {
            var sum = .0
            for (ray in rays) {
                fun sample(t: Double) = photo.pixel((x + ray.x * t).toInt(), (y + ray.y * t).toInt())
                val near = sample(.88)
                val far = sample(1.13)
                val inside = sample(.73)
                val outside = sample(1.29)
                if (near == 0 || far == 0 || inside == 0 || outside == 0) continue
                sum += contrast(near, far) + .4 * contrast(inside, outside)
                if (!felt.background(inside) && felt.background(outside)) sum += 65
            }
            return sum
        }
        // 同色球在背光一侧与台布相连，最强的亮暗边缘可能落在球体内部。
        val similar = rays.count {
            felt.matches(photo.pixel((p.xPx + it.x * .55).toInt(), (p.yPx + it.y * .55).toInt()))
        }
        if (similar * 3 >= rays.size) return p
        var best = p
        var bestScore = score(p.xPx, p.yPx)
        val initial = bestScore
        for (step in listOf(.18, .07, .03)) {
            val start = best
            for (i in -2..2) for (j in -2..2) {
                if (i == 0 && j == 0) continue
                val x = start.xPx + step * radius * i
                val y = start.yPx + step * radius * j
                val shift = hypot(x - p.xPx, y - p.yPx) / radius
                if (shift > .52 || x < 0 || y < 0 || !photo.visible(x.toInt(), y.toInt())) continue
                val value = score(x, y) - 220 * shift
                if (value > bestScore) {
                    best = ImagePoint(x, y)
                    bestScore = value
                }
            }
        }
        return if (bestScore > initial + 95) best else p
    }

    /**
     * 台布面内沿会截去贴库球的球面。仅有独立接缝尺度时，在四条库边按实体半径找残弧。
     * 只允许已知内沿裁切。手、邻桌或图像边界造成的缺口不能为拟合提供支持。
     */
    fun addPartial(
        photo: TablePhoto, region: TableMask, camera: CameraCalibration, felt: Cloth,
        corners: List<TablePoint>, kept: MutableList<LocatedBall>,
    ) {
        val r = camera.table.ballDiameterMm * .5
        val proposals = mutableListOf<LocatedBall>()
        fun occupied(p: TablePoint) = kept.any { it.center.distanceTo(p) < 1.7 * r }
        for (i in corners.indices) {
            val side = corners[(i + 1) % 4] - corners[i]
            val steps = (side.length / (.24 * r)).roundToInt()
            if (steps !in 21..1200) continue
            val inward = side.unit.right * r
            for (j in 10..steps - 10) {
                val rail = corners[i] + side * (j.toDouble() / steps)
                for (depth in 0..4) {
                    val center = rail + inward * (1.0 + depth * .2)
                    val p = camera.ballPixel(center)
                    if (p.xPx !in .0..photo.info.widthPx.toDouble() || p.yPx !in .0..photo.info.heightPx.toDouble()) continue
                    val rgb = photo.pixel(p.xPx.toInt(), p.yPx.toInt())
                    if (rgb.bright < 85 || rgb.chroma < 45 || felt.matches(rgb) || occupied(center)) continue
                    val radius = camera.radiusPx(center)
                    if (radius !in 5.0..100.0) continue
                    val hit = arc(photo, region, p, rays(photo, camera.focalPx, p, radius), felt) ?: continue
                    proposals += LocatedBall(center, hit)
                }
            }
        }
        for (candidate in proposals.sortedByDescending { it.observation.confidence }) {
            if (kept.size >= 16) break
            if (!occupied(candidate.center)) kept += candidate
        }
    }

    private fun arc(photo: TablePhoto, region: TableMask, p: ImagePoint, rays: List<Vec>, felt: Cloth): BallObservation? {
        var clipped = 0
        var visible = 0
        var colored = 0
        var white = 0
        var support = 0
        var edge = 0
        var sum = 0
        val boundary = mutableListOf<Vec>()
        for ((index, ray) in rays.withIndex()) {
            fun sample(t: Double) = photo.pixel(floor(p.xPx + ray.x * t).toInt(), floor(p.yPx + ray.y * t).toInt())
            for (step in 1..3) {
                val c = sample(step * .25)
                if (c == 0) continue
                visible++
                if (c.bright >= 83 && c.chroma >= 38 && !felt.matches(c)) colored++
                if (c.bright > 130 && c.chroma < c.bright * .22) white++
            }
            if (!region.contains(floor(p.xPx + .83 * ray.x).toInt(), floor(p.yPx + .83 * ray.y).toInt())) clipped++
            val inside = sample(.80)
            val outside = sample(1.42)
            if (inside == 0 || outside == 0) continue
            support++
            if (!felt.background(outside)) continue
            val near = sample(.88)
            val far = sample(1.13)
            if (near == 0 || far == 0) continue
            val difference = contrast(near, far)
            if (difference < 50 || contrast(inside, outside) < 70) continue
            edge++
            sum += difference
            boundary += directions[index]
        }
        if (clipped < 2 || support < 10 || edge < 8 || edge < support * .54 ||
            visible < 30 || colored < visible * .6 || white >= visible * .20) return null
        // 仅一小段直线或高光不足以说明轮廓。两段支持边缘夹角至少 120°。
        if (boundary.none { a -> boundary.any { b -> a.dot(b) <= -.49 } }) return null
        val extent = ceil(rays.maxOf { it.length }).toInt()
        val x = p.xPx.toInt()
        val y = p.yPx.toInt()
        if (extent >= minOf(x + 1, y + 1, photo.info.widthPx - x, photo.info.heightPx - y)) return null
        for (j in y - extent..y + extent) for (i in x - extent..x + extent) {
            if (region.contains(i, j) && !photo.visible(i, j)) return null
        }
        val quality = .45 * edge / support + .35 * sum / (180 * support) + .2 * colored / visible
        return BallObservation(p, BallKind.SOLID, .55 + .30 * quality)
    }
}

internal class Grid(private val photo: TablePhoto, maxEdge: Int) {
    val step = max(1.0, max(photo.info.widthPx, photo.info.heightPx).toDouble() / maxEdge)
    val w = (photo.info.widthPx / step).toInt()
    val h = (photo.info.heightPx / step).toInt()
    val size = w * h

    fun point(i: Int) = ImagePoint((i % w + .5) * step, (i / w + .5) * step)
    operator fun get(i: Int) = photo.pixel(((i % w + .5) * step).toInt(), ((i / w + .5) * step).toInt())

    private fun visible(i: Int) =
        photo.visible(((i % w + .5) * step).toInt(), ((i / w + .5) * step).toInt())

    fun felt(poly: List<ImagePoint>?): Cloth? {
        val bins = IntArray(72)
        val levels = DoubleArray(72)
        val chromas = DoubleArray(72)
        var samples = 0
        for (y in h / 8 until h * 7 / 8 step 2) for (x in w / 8 until w * 7 / 8 step 2) {
            val i = y * w + x
            if (!visible(i) || (poly != null && !inside(poly, point(i)))) continue
            samples++
            val color = get(i)
            val tone = hue(color)
            if (tone !in 15..49 || color.bright < 47 || color.chroma < 27) continue
            val weight = if (poly == null && x in w * 3 / 8..w * 5 / 8 && y in h * 3 / 8..h * 6 / 8) 6 else 1
            bins[tone] += weight
            levels[tone] += color.bright * weight
            chromas[tone] += color.chroma * weight
        }
        val best = (15..49).maxBy { bins[it] * 2 + bins[it - 1] + bins[it + 1] }
        val count = bins[best]
        if (count < 12 || count < samples * .047) return null
        return Cloth(best, levels[best] / count, chromas[best] / count)
    }

    fun components(mask: BooleanArray, separateTones: Boolean = false): List<IntArray> {
        val regions = mutableListOf<IntArray>()
        val queue = IntArray(size)
        for (i in mask.indices) {
            if (!mask[i]) continue
            var head = 0
            var tail = 1
            queue[0] = i
            mask[i] = false
            fun visit(n: Int, from: Int) {
                if (n in mask.indices && mask[n] && (!separateTones || abs(hue(get(n)) - hue(get(from))) <= 6)) {
                    queue[tail++] = n
                    mask[n] = false
                }
            }
            while (tail > head) {
                val j = queue[head++]
                if (j % w != 0) visit(j - 1, j)
                if (j % w < w - 1) visit(j + 1, j)
                visit(j + w, j)
                visit(j - w, j)
            }
            if (tail >= max(16, size / 600)) regions += queue.copyOf(tail)
        }
        return regions
    }

    /** 3-4 倒角距离，两遍得到非台呢区域到边界的距离，紧邻的球也可能保留不同峰值。 */
    fun distance(poly: List<ImagePoint>, felt: Cloth): IntArray {
        val d = IntArray(size)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            if (!visible(i) || !inside(poly, point(i)) || felt.background(get(i))) continue
            d[i] = min(3 + min(d[i - 1], d[i - w]), 4 + min(d[i - w - 1], d[i - w + 1]))
        }
        for (y in h - 2 downTo 1) for (x in w - 2 downTo 1) {
            val i = y * w + x
            d[i] = minOf(d[i], 3 + min(d[i + 1], d[i + w]), 4 + min(d[i + w - 1], d[i + w + 1]))
        }
        return d
    }

    fun appearance(i: Int, radius: Double, felt: Cloth, requiredSurround: Double = .50): Pair<Double, BallKind>? {
        val x = i % w
        val y = i / w
        val reach = ceil(radius * 1.55).toInt()
        var white = 0
        var dark = 0
        var color = 0
        var saturated = 0
        var count = 0
        var outer = 0
        var cloth = 0
        for (dy in -reach..reach) for (dx in -reach..reach) {
            if (y + dy !in 0 until h || x + dx !in 0 until w) continue
            val dist = (dx * dx + dy * dy) / (radius * radius)
            if (dist > 2.35 || (dist > .76 && dist < 1.57)) continue
            val sample = i + dy * w + dx
            if (!visible(sample)) {
                if (dist <= .76) return null
                continue
            }
            val rgb = get(sample)
            if (dist > 1.5) {
                outer++
                if (felt.background(rgb)) cloth++
            } else {
                count++
                when {
                    felt.background(rgb) -> Unit
                    rgb.bright < 83 -> dark++
                    rgb.chroma < rgb.bright * .22 && rgb.bright > 130 -> white++
                    rgb.chroma >= 38 -> {
                        color++
                        if (rgb.chroma >= rgb.bright * .30) saturated++
                    }
                }
            }
        }
        if (count < 9 || outer < 5 || cloth < outer * requiredSurround) return null
        val coverage = (color + white + dark).toDouble() / count
        if (coverage < .62) return null
        val kind = when {
            // 斜看花色球，白面可超过三分之二。区分仍可见的彩带和母球上的小圆点。
            white > count * .68 && saturated > count * .09 && color > count * .12 -> BallKind.STRIPE
            white > count * .68 -> BallKind.CUE
            dark > count * .60 && color < count * .18 -> BallKind.EIGHT
            color > count * .48 -> photo.stripes.classify(white, count)
            color > count * .17 && white > count * .23 -> BallKind.STRIPE
            else -> BallKind.UNKNOWN
        }
        return (.62 * coverage + .38 * cloth / outer) to kind
    }
}
