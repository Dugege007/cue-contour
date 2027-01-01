package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 扫描试用的局部坐标，不是已核准的 TrackedFrame。桌子两端在新一段开始时仍然对称。 */
internal data class TableObservation(
    val camera: PoseCamera, val patch: LiveRails, val measurements: List<LiveRails.Edge?>,
    val pockets: Int, val errorPx: Double,
) {
    val edges get() = measurements.count { it != null }
    val tone get() = patch.tone
}

internal class LiveTableLocator(private val table: TableSpec, private val band: RailBand) {
    private val d = band.setbackMm
    private val z = band.heightMm
    private val w = table.widthMm + 2*d
    private val h = table.heightMm + 2*d
    private val rim = listOf(TablePoint(-d,-d), TablePoint(w-d,-d), TablePoint(w-d,h-d), TablePoint(-d,h-d))
    private val expanded = TableSpec(w,h,table.ballDiameterMm,table.pockets.mapValues { (id,pocket) ->
        pocket.copy(entry = id.anchor(w,h))
    })

    class Result(val observation: TableObservation?, val multiple: Boolean = false, val extraCloth: Boolean = false)

    fun hint(camera: PoseCamera, tone: Int): LiveRails.Hint? {
        val points = rim.map {
            val p = camera.project(it.atHeight(z)) ?: return null
            Vec(p.xPx,p.yPx)
        }
        return LiveRails.Hint(tone,points.indices.map { i ->
            val along = points[(i+1)%4]-points[i]
            if (along.length < 25) return null
            val normal = along.unit.right
            LiveRails.Edge(normal,normal.dot(points[i]),emptyList())
        })
    }

    @JvmOverloads
    fun locate(
        photo: TablePhoto, lens: CameraIntrinsics?, nominal: CameraIntrinsics? = null,
        recent: CameraIntrinsics? = null, hint: LiveRails.Hint? = null,
        provisional: Boolean = false, alternative: CameraIntrinsics? = null,
    ): Result {
        if (lens != null && lens.info != photo.info || recent != null && recent.info != photo.info) return Result(null)
        val patches = LiveRails.find(photo,hint)
        val primary = solve(photo,lens,nominal,recent,provisional,patches)
        if (primary.observation != null || primary.multiple || lens == null || hint == null ||
            provisional || max(photo.info.widthPx,photo.info.heightPx) < 600) return primary
        // 只在连续跟踪中复核同一批测线。备用焦距来自近期完整四边，实测内参没有备用值。
        if (patches.count { abs(it.tone-hint.tone) <= 5 && it.edges.size >= 2 } > 1) return primary
        fun retry(input: List<LiveRails>, original: Result): Result {
            if (original.multiple || original.observation != null || alternative?.info != photo.info) return original
            return solve(photo,alternative,null,null,false,input)
        }
        val checked = retry(patches,primary)
        if (checked.observation != null || checked.multiple) return checked
        // 薄库边可能刚好落在粗网格之间。加密重测不沿用预测边线，仍须通过几何与袋口检查。
        val dense = LiveRails.find(photo,dense=true)
        return retry(dense,solve(photo,lens,null,null,false,dense))
    }

    private fun solve(
        photo: TablePhoto, lens: CameraIntrinsics?, nominal: CameraIntrinsics?,
        recent: CameraIntrinsics?, provisional: Boolean, patches: List<LiveRails>,
    ): Result {
        val candidates = patches.mapNotNull { patch ->
            if (patch.coverage < .045 || patch.edges.size < 3) return@mapNotNull null
            val edges = patch.edges.sortedByDescending { it.hits.size }.fold(mutableListOf<LiveRails.Edge>()) { kept,e ->
                if (kept.none { it.normal.dot(e.normal) > .98 }) kept.add(e)
                kept
            }.sortedBy { atan2(it.normal.y,it.normal.x) }
            val fits = mutableListOf<TableObservation>()
            fun attempt(ordered: List<LiveRails.Edge?>, k: CameraIntrinsics? = lens) {
                val observation = try {
                    val initial = when {
                        !ordered.contains(null) -> full(photo.info,k,ordered.filterNotNull())
                        k != null -> partial(k,ordered)
                        ordered[2] == null -> infer(photo,patch,ordered)
                        else -> null
                    }
                    if (initial == null || !plausible(initial)) return
                    val refined = if (ordered[2] == null) {
                        refineDepth(photo,initial,patch.tone,ordered,k === recent)
                    } else initial
                    validate(photo,patch,refined,ordered)
                        ?: if (refined !== initial) validate(photo,patch,initial,ordered) else null
                } catch (_: IllegalArgumentException) {
                    // 平行、退化、数值溢出或错误的长短边对应均不可解。
                    null
                }
                if (observation != null && (ordered.none { it == null } || k != null || observation.pockets >= 3)) {
                    fits += observation
                }
            }
            if (edges.size >= 4) {
                fun tryFull(k: CameraIntrinsics?) {
                    for (i in 0..if (edges.size == 4) 0 else edges.lastIndex) {
                        val four = edges.filterIndexed { j,_ -> edges.size == 4 || j != i }
                        for (start in 0..1) attempt(List(4) { four[(it+start)%4] },k)
                    }
                }
                tryFull(lens.takeUnless { provisional })
                // 标称值不反映所有裁剪和镜头切换。只有完整四边求不出尺度时才尝试，复用同组边线。
                if (fits.isEmpty() && lens == null && nominal?.info == photo.info) tryFull(nominal)
            } else if (edges.size == 3) {
                for (i in edges.indices) {
                    val a = edges[i]
                    val b = edges[(i+1)%3]
                    val c = edges[(i+2)%3]
                    attempt(listOf(b,c,null,a),lens ?: recent)
                    if ((lens ?: recent) != null) attempt(listOf(a,b,c,null),lens ?: recent)
                }
            }
            // 三边有两个自洽比例时没有定向依据。
            if (edges.size == 3) fits.singleOrNull()
            else fits.minByOrNull { it.errorPx }
        }
        if (candidates.size > 1) return Result(null,true)
        val found = candidates.singleOrNull() ?: return Result(null)
        // 未解出的同色台面也可能是近桌的窄边，不擅自选择可解的远桌。
        if (patches.count { abs(it.tone-found.tone) <= 5 && it.edges.size >= 2 } > 1)
            return Result(null,multiple=true,extraCloth=true)
        return Result(found)
    }

    /** 只用通过验证的四条实测库边估算备用焦距。投影角点来自既有相机，不能反过来参与。 */
    fun estimateFocal(input: TableObservation): Double? {
        if (input.edges != 4) return null
        val info = input.camera.info
        val points = intersections(info,input.measurements.filterNotNull()) ?: return null
        return try {
            CameraCalibration.rimFocalPx(expanded,info,points)
        } catch (_: IllegalArgumentException) { null }
    }

    private fun intersections(info: FrameInfo, edges: List<LiveRails.Edge>): List<ImagePoint>? =
        edges.indices.map { i ->
            val p = edges[(i+3)%4].intersection(edges[i]) ?: return null
            if (p.x !in -info.widthPx*.8..info.widthPx*1.8 || p.y !in -info.heightPx*.8..info.heightPx*1.8) return null
            ImagePoint(p.x,p.y)
        }

    private fun full(
        info: FrameInfo, lens: CameraIntrinsics?, edges: List<LiveRails.Edge>,
    ): PoseCamera? {
        val points = intersections(info,edges) ?: return null
        val k = lens ?: run {
            val f = CameraCalibration.rimFocalPx(expanded,info,points) ?: return null
            CameraIntrinsics(info,f,f,info.widthPx*.5,info.heightPx*.5)
        }
        val anchors = points.mapIndexed { i,p -> PoseAnchor(info,rim[i].atHeight(z),p) }
        var camera = PoseFitter(3.0).initial(table,k,anchors) ?: return null
        // 原始交点仅供初始化。斜视短边的交点不稳，优化时只使用各边的法向约束。
        repeat(4) {
            val update = PoseFitter.Update(camera)
            for (i in edges.indices) {
                val edge = edges[i]
                for (t in listOf(.12,.36,.64,.88)) {
                    val at = point(i,t)
                    val hit = camera.project(at) ?: return null
                    update.add(at,edge.normal,-edge.distance(Vec(hit.xPx,hit.yPx)))
                }
            }
            camera = update.solve() ?: return null
        }
        return camera
    }

    /** 已有镜头尺度时，从两条平行库的消失方向和连接库的两个端点解位姿。 */
    private fun partial(k: CameraIntrinsics, edges: List<LiveRails.Edge?>): PoseCamera? {
        val i = if (edges[2] == null) 0 else 1
        val left = requireNotNull(edges[(i+3)%4])
        val cross = requireNotNull(edges[i])
        val right = requireNotNull(edges[i+1])
        fun plane(e: LiveRails.Edge): Vec3 {
            val n = e.normal
            return Vec3(n.x*k.fxPx,n.y*k.fyPx,n.x*k.cxPx+n.y*k.cyPx-e.offset).unit
        }
        fun ray(p: Vec) = Vec3((p.x-k.cxPx)/k.fxPx,(p.y-k.cyPx)/k.fyPx,1.0)
        val a = ray(left.intersection(cross) ?: return null)
        val b = ray(cross.intersection(right) ?: return null)
        var v = plane(left).cross(plane(right)).unit
        if (abs(b.dot(v)) < .08) return null
        val ratio = a.dot(v)/b.dot(v)
        if (ratio !in .2..5.0) return null
        val axis = b*ratio - a
        val u = axis.unit
        if (u.cross(v).z < 0) v = v * -1.0
        val x = if (i == 0) u else v * -1.0
        val y = if (i == 0) v else u
        val origin = a * ((if (i == 0) w else h) / axis.length)
        return PoseCamera.fromColumns(k,x,y,origin - x*rim[i].xMm - y*rim[i].yMm + x.cross(y)*z)
    }

    private fun point(i: Int, t: Double): ModelPoint =
        (rim[i] + (rim[(i+1)%4] - rim[i])*t).atHeight(z)

    /** 用多帧的共同尺度独立重算当前三边，保留原测线和袋口验证。 */
    fun recheck(photo: TablePhoto, input: TableObservation, f: Double): TableObservation? {
        val edges = input.measurements
        val k = input.camera.optics.copy(fxPx=f,fyPx=f)
        val pose = partial(k,edges) ?: return null
        val refined = refineDepth(photo,pose,input.tone,edges,false)
        return validate(photo,input.patch,refined,edges)?.takeIf { it.pockets >= 3 }
    }

    /**
     * 第一次只见两长库和一短库时，焦距是三边解中剩下的一维未知量。
     * 以能独立量出的中袋中心补约束，每个入画中袋都要通过。单解还须通过角袋检查和跨帧复核。
     */
    private fun infer(photo: TablePhoto, patch: LiveRails, edges: List<LiveRails.Edge?>): PoseCamera? {
        val info = photo.info
        val size = max(info.widthPx,info.heightPx).toDouble()
        val end = requireNotNull(edges[0])
        for (i in listOf(1,3)) {
            val corner = end.intersection(requireNotNull(edges[i])) ?: return null
            if (corner.x !in 6.0..info.widthPx-6.0 || corner.y !in 6.0..info.heightPx-6.0) return null
        }
        fun solve(f: Double): Pair<PoseCamera,Double>? {
            val k = CameraIntrinsics(info,f,f,info.widthPx*.5,info.heightPx*.5)
            val camera = partial(k,edges) ?: return null
            if (!plausible(camera) || camera.project(point(2,.5))?.let(info::includes) != false) return null
            val error = PocketGaps(photo,camera,patch.tone).scaleError(table,band) ?: return null
            return camera to error
        }
        val coarse = (0..44).mapNotNull { solve(size*.35*1.04.pow(it)) }
        val best = coarse.minByOrNull { it.second } ?: return null
        val f = best.first.optics.fxPx
        if (coarse.any { abs(it.first.optics.fxPx/f-1) > .10 && it.second < 22 }) return null
        val refined = ((-4..4).mapNotNull { solve(f*(1+it*.005)) }+best).minBy { it.second }
        return refined.first.takeIf { refined.second <= 12 }
    }

    /**
     * 低视角时远端一行像素的量化会沿长库放大。两只中袋都能量到开口、修正同向且
     * 幅度相近时，用更近的中袋缓解纵向漂移。不能用单个暗斑改动距离。
     */
    private fun refineDepth(
        photo: TablePhoto, camera: PoseCamera, tone: Int, edges: List<LiveRails.Edge?>, checkScale: Boolean,
    ): PoseCamera {
        val gaps = PocketGaps(photo,camera,tone)
        val offsets = gaps.offsets(table,band) ?: return camera
        val (left,right) = offsets
        // 刚重新取得三边时，利用两条远角到中袋的已知距离核对上次自标的焦距。
        // 每次重新定位只修一次。实测镜头和连续跟踪中的镜头不参加，防止焦距逐帧漂移。
        if (checkScale && abs(left-right) <= 6 && max(abs(left),abs(right)) <= 16) {
            val scale = (h/(h+left+right)).coerceIn(.99,1.01)
            val k = camera.optics
            val updated = partial(k.copy(fxPx=k.fxPx*scale,fyPx=k.fyPx*scale),edges)
            if (updated != null) {
                val check = PocketGaps(photo,updated,tone)
                val refined = check.offsets(table,band)
                if (refined != null && abs(refined.first)+abs(refined.second) < abs(left)+abs(right)) {
                    return refine(updated,edges,null,null,refined) ?: updated
                }
            }
        }
        return refine(camera,edges,null,null,offsets) ?: camera
    }

    /** 角速度的短时间预测和重力方向是软约束。修正后仍逐边、逐袋验本帧像素。 */
    fun fuse(
        photo: TablePhoto, input: TableObservation, predicted: PoseCamera?, up: Vec3?,
    ): TableObservation? {
        if (predicted == null && up == null) return input
        val camera = input.camera
        val offsets = if (input.measurements[2] == null) {
            PocketGaps(photo,camera,input.tone).offsets(table,band)
        } else null
        val fused = refine(camera,input.measurements,predicted,up,offsets) ?: return null
        return validate(photo,input.patch,fused,input.measurements)
    }

    private fun refine(
        camera: PoseCamera, edges: List<LiveRails.Edge?>, predicted: PoseCamera?,
        up: Vec3?, offsets: Pair<Double,Double>?,
    ): PoseCamera? {
        val update = PoseFitter.Update(camera)
        val scale = camera.optics.fxPx
        if (predicted != null) update.rotation(camera.toward(predicted),scale*.48)
        if (up != null) update.rotation(camera.tilt().cross(up),scale*.12)
        for ((i,edge) in edges.withIndex()) {
            if (edge == null) continue
            val axis = rim[(i+1)%4]-rim[i]
            for (index in edge.hits.indices step max(1,edge.hits.size/10)) {
                val p = edge.hits[index]
                val plane = camera.ray(ImagePoint(p.x,p.y)).plane(z) ?: continue
                val t = (plane-rim[i]).dot(axis)/axis.dot(axis)
                if (t !in .03..0.97) continue
                val at = point(i,t)
                val pixel = camera.project(at) ?: continue
                update.add(at,edge.normal,-edge.distance(Vec(pixel.xPx,pixel.yPx)))
            }
        }
        // 库边的法向只约束高低，沿库方向另用中袋中心。两者在同一位姿上拟合。
        if (offsets != null) {
            for ((x,shift) in listOf(-d+12 to offsets.first,w-d-12 to offsets.second)) {
                val at = ModelPoint(x,table.heightMm/2,z)
                val a = camera.project(at) ?: return null
                val b = camera.project(at+Vec3(.0,1.0,.0)) ?: return null
                val delta = Vec(b.xPx-a.xPx,b.yPx-a.yPx)
                if (delta.length > 1e-6) update.add(at,delta.unit,delta.length*shift)
            }
        }
        return update.solve()
    }

    /** 接缝只作可见性证据。台面坐标的零点已经在库鼻正下方，不能再减一次外退量。 */
    fun strokes(photo: TablePhoto, observation: TableObservation): List<InkSegment> = buildList {
        val camera = observation.camera
        val noseZ = table.ballDiameterMm * .635
        val width = table.widthMm
        val length = table.heightMm
        fun felt(x: Double, y: Double): Boolean {
            val rgb = photo.pixel(floor(x).toInt(),floor(y).toInt())
            return abs(ClothAssist.clothTone(rgb)-observation.tone) <= 5
        }
        for ((i,edge) in observation.measurements.withIndex()) {
            if (edge == null) continue
            val size = if (i%2 == 0) width else length
            val dx = edge.normal.x*2.5
            val dy = edge.normal.y*2.5
            fun sample(t: Double): ImagePoint? {
                // 直边止于袋肩之前。接缝与库鼻在同一沿边坐标取样，不能分别等分两条线。
                if (i%2 == 1 && abs(t-.5)*size < 90) return null
                val seam = camera.project(point(i,(d+size*t)/(size+2*d))) ?: return null
                if (!photo.info.includes(seam) || !felt(seam.xPx+dx,seam.yPx+dy) ||
                    felt(seam.xPx-dx,seam.yPx-dy)) return null
                val at = when (i) {
                    0 -> ModelPoint(width*t,.0,noseZ)
                    1 -> ModelPoint(width,length*t,noseZ)
                    2 -> ModelPoint(width*(1-t),length,noseZ)
                    else -> ModelPoint(.0,length*(1-t),noseZ)
                }
                val p = camera.project(at) ?: return null
                return p.takeIf { photo.info.includes(it) && felt(it.xPx,it.yPx) }
            }
            var last: ImagePoint? = null
            for (j in 1..99) {
                val t = j*.01
                if (min(t,1-t)*size < 100) continue
                val p = sample(t)
                val a = last
                if (a != null && p != null) {
                    val distance = hypot(a.xPx-p.xPx,a.yPx-p.yPx)
                    // 不跨过球、球杆或短遮挡补画。按像素间距复核，近边会比远边多采点。
                    if (distance < 32 && (1 until ceil(distance/2).toInt()).all { step ->
                            val f = step*2.0/distance
                            felt(a.xPx+(p.xPx-a.xPx)*f,a.yPx+(p.yPx-a.yPx)*f)
                        }) add(InkSegment(a,p))
                }
                last = p
            }
        }
    }

    private fun plausible(camera: PoseCamera) = camera.eye.z in 230.0..4200.0 && camera.forward.z < -.04

    private fun validate(
        photo: TablePhoto, patch: LiveRails, camera: PoseCamera, edges: List<LiveRails.Edge?>,
    ): TableObservation? {
        if (!plausible(camera)) return null
        val tableAtCenter = camera.ray(ImagePoint(patch.center.x,patch.center.y)).plane(z) ?: return null
        if (tableAtCenter.xMm !in -d..w-d || tableAtCenter.yMm !in -d..h-d) return null
        var sum = .0
        var count = 0
        for (i in edges.indices) {
            val edge = edges[i]
            if (edge == null) {
                // 第四边应当确实在画外。不能拿截掉一条室内直线的假设凑出桌型。
                if ((1..9).any { camera.project(point(i,it*.1))?.let(photo.info::includes) == true }) return null
                continue
            }
            val axis = rim[(i+1)%4] - rim[i]
            var good = 0
            for (hit in edge.hits) {
                val onPlane = camera.ray(ImagePoint(hit.x,hit.y)).plane(z) ?: continue
                val t = (onPlane-rim[i]).dot(axis) / axis.dot(axis)
                if (t !in -.04..1.04) continue
                val pixel = camera.project(point(i,t)) ?: continue
                val error = abs(edge.normal.dot(hit-Vec(pixel.xPx,pixel.yPx)))
                if (error > 3.5) continue
                good++
                sum += error*error
            }
            if (good < edge.hits.size * .76) return null
            count += good
        }
        val rms = sqrt(sum/count)
        if (rms > 2.2) return null
        val gaps = PocketGaps(photo,camera,patch.tone)
        val middle = listOf(1,3).count { i ->
            edges[i] != null && gaps.middle(point(i,.5),point(i,.45),point(i,.55),edges[i]!!.normal)
        }
        if (middle == 0) return null
        val corners = edges.indices.count { i ->
            val before = edges[(i+3)%4]
            val after = edges[i]
            before != null && after != null && gaps.corner(
                point(i,.0),point((i+3)%4,.91),point(i,.09),before.normal,after.normal,
            )
        }
        val visible = edges.count { it != null }
        if (middle + corners < (if (visible == 4) 3 else 2)) return null
        return TableObservation(camera,patch,edges,middle+corners,rms)
    }
}

/** 独立查找库边中断。与两旁正常库段比较，不能只因四点成矩形就认作台球桌。 */
private class PocketGaps(private val photo: TablePhoto, private val camera: PoseCamera, private val tone: Int) {
    private fun brightness(p: Vec): Int? {
        val x = floor(p.x).toInt()
        val y = floor(p.y).toInt()
        if (!photo.visible(x,y)) return null
        val rgb = photo.pixel(x,y)
        if (abs(ClothAssist.clothTone(rgb)-tone) > 5) return 0
        return maxOf(rgb and 255,rgb shr 8 and 255,rgb shr 16 and 255)
    }

    private fun offset(p: ModelPoint, n: Vec): Vec? =
        camera.project(p)?.let { Vec(it.xPx,it.yPx) + n*1.8 }

    private fun level(p: Vec): Double {
        val values = (-1..1).flatMap { x -> (-1..1).mapNotNull { y -> brightness(p+Vec(x.toDouble(),y.toDouble())) } }
        return if (values.size < 6) .0 else values.sorted()[values.size/2].toDouble()
    }

    private fun side(table: TableSpec, band: RailBand, right: Boolean, required: Int): Double? {
        val offsets = (4..20 step 4).mapNotNull { depth ->
            val x = if (right) table.widthMm+band.setbackMm-depth else -band.setbackMm+depth
            centerOffset(x,table.heightMm/2,band.heightMm)
        }
        if (offsets.size < required) return null
        val median = offsets.median()
        return median.takeIf { abs(it) <= 42 && offsets.count { d -> abs(d-median) <= 7 } >= required }
    }

    /** 两个中袋中至少一个可见。另一个只要在图内就必须独立通过，不能将缺口假定在画外。 */
    fun scaleError(table: TableSpec, band: RailBand): Double? {
        var worst: Double? = null
        for (right in listOf(false,true)) {
            val edge = if (right) table.widthMm+band.setbackMm else -band.setbackMm
            val at = camera.project(ModelPoint(edge,table.heightMm/2,band.heightMm)) ?: return null
            if (!photo.info.includes(at)) continue
            val x = edge+if (right) -12 else 12
            if (centerOffset(x,table.heightMm/2,band.heightMm) == null) return null
            val shift = side(table,band,right,3) ?: return null
            worst = max(worst ?: .0,abs(shift))
        }
        return worst
    }

    fun offsets(table: TableSpec, band: RailBand): Pair<Double,Double>? {
        val left = side(table,band,false,2) ?: return null
        val right = side(table,band,true,2) ?: return null
        if (left*right < 0 && abs(left-right) > 8 || abs(left-right) > 18) return null
        return left to right
    }

    private fun centerOffset(x: Double, y: Double, z: Double): Double? {
        fun at(mm: Int) = camera.project(ModelPoint(x,y+mm,z))?.let { brightness(Vec(it.xPx,it.yPx)) }
        val reference = min(at(-110) ?: return null,at(110) ?: return null)
        if (reference < 75) return null
        fun extent(sign: Int): Int? {
            for (distance in 0..100 step 2) {
                if ((at(sign*distance) ?: return null) >= reference*.75) return distance
            }
            return null
        }
        val a = extent(-1) ?: return null
        val b = extent(1) ?: return null
        if (a+b !in 54..136) return null
        return (b-a)*.5
    }

    fun middle(at: ModelPoint, a: ModelPoint, b: ModelPoint, n: Vec): Boolean {
        val center = offset(at,n) ?: return false
        val left = offset(a,n) ?: return false
        val right = offset(b,n) ?: return false
        val reference = min(level(left),level(right))
        if (reference < 75) return false
        val along = (right-left) * .04
        val values = (-2..2).mapNotNull { brightness(center + along*it.toDouble()) }
        return values.size == 5 && values.count { it < reference*.82 } >= 3
    }

    fun corner(at: ModelPoint, a: ModelPoint, b: ModelPoint, na: Vec, nb: Vec): Boolean {
        val center = offset(at,(na+nb).unit) ?: return false
        if (!photo.info.includes(ImagePoint(center.x,center.y))) return false
        val reference = max(level(offset(a,na) ?: return false),level(offset(b,nb) ?: return false))
        return reference >= 75 && level(center) < reference*.78
    }
}
