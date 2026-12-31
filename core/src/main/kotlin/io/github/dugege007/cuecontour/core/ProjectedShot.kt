package io.github.dugege007.cuecontour.core

import kotlin.math.*

enum class HudMode { TARGET, ROUTE, CONTACT, AIM }
data class HudStyle(
    val mode: HudMode, val contact: Boolean, val ribbon: Boolean, val strokePx: Double,
    val motion: CueMotion? = CueMotion.STUN,
) {
    init { require(strokePx in .5..32.0) }
}

enum class ShotMark { CUE, SELECTED, BLOCKED, ARROW, CENTER, BOUNDARY, POCKET, GHOST, DASH, END, CONTACT, TRAVEL, SCRATCH }
data class ShotStroke(
    val mark: ShotMark, val line: InkSegment,
    val startAlpha: Double = 1.0, val endAlpha: Double = 1.0,
)
data class ShotDot(val mark: ShotMark, val at: ImagePoint, val radiusPx: Double)

/** 只接所选直进方案。当前几何未核准实桌反弹，不将擦肩碰撞点画成击球点。 */
class ProjectedShot internal constructor(
    val observed: RegisteredBalls, val result: ShotAnalysis, val plan: ShotPlan?,
    val style: HudStyle, val aim: CueAim?, val target: Ball?,
    val strokes: List<ShotStroke>, val dots: List<ShotDot>, val ribbon: ClothRibbon?,
    val travel: CueTravel?, val travelRibbons: List<ClothRibbon>,
) {
    fun valid(nowNs: Long) = observed.valid(nowNs)
    fun stance(nowNs: Long) = if (style.mode != HudMode.AIM || aim == null || !valid(nowNs)) null
        else observed.frame.stance(aim,nowNs)
}

/** 球体的透视外轮廓是过光心的切锥与球面的交圆。其像不一定是屏幕圆。 */
internal fun PoseCamera.silhouette(center: ModelPoint, radius: Double, steps: Int): List<ModelPoint> {
    val v = eye-center
    val distance = v.length
    if (distance <= radius || cameraPoint(center).z <= radius) return emptyList()
    val axis = v.unit
    val x = axis.cross(down).unit
    val y = x.cross(axis)
    val base = center+axis*(radius*radius/distance)
    val extent = radius*sqrt(1-radius*radius/(distance*distance))
    return List(steps) { i ->
        val a = i*2*PI/steps
        base+x*(extent*cos(a))+y*(extent*sin(a))
    }
}

fun RegisteredBalls.projectShot(
    result: ShotAnalysis, planIndex: Int, style: HudStyle, nowNs: Long,
): ProjectedShot? {
    if (!valid(nowNs) || result.layout !== layout ||
        (result.plans.isEmpty() && planIndex != 0) || planIndex < 0) return null
    val plan = result.plans.getOrNull(planIndex)
    if (plan == null && result.plans.isNotEmpty()) return null
    val target = plan?.let { p -> layout.balls.singleOrNull { it.id == p.targetBallId } ?: return null }
    // 同一球局可以同时存在两组结果。进入绘制前核对允许的目标、所选角区间与同一组接触点。
    val solution = if (plan == null || target == null) null else {
        val permitted = if (result.clearConfirmed) target.kind == BallKind.EIGHT &&
            layout.balls.none { it.kind.playingGroup() == result.group }
        else target.kind.playingGroup() == result.group
        if (!permitted || result.reports.singleOrNull { it.id == target.id }?.status != BallStatus.DIRECT) return null
        val pocket = TableProfiles.forTable(layout.table)?.geometry?.pockets?.get(plan.pocketId) ?: return null
        val range = pocket.directWindow(target.center) ?: return null
        if (plan.window.from < range.from-EPS || plan.window.to > range.to+EPS ||
            plan.firstEdge.distanceTo(pocket.dropPoint(target.center,plan.window.from)) > EPS ||
            plan.lastEdge.distanceTo(pocket.dropPoint(target.center,plan.window.to)) > EPS ||
            plan.dropPoint.distanceTo(pocket.dropPoint(target.center,plan.window.middle)) > EPS) return null
        val solved = CueAim.solve(cue.center,target.center,plan.dropPoint,2*radius) ?: return null
        if (solved.ghost.distanceTo(plan.ghostCenter) > EPS || solved.contact.distanceTo(plan.contactPoint) > EPS ||
            solved.direction != plan.direction || abs(solved.thickness-plan.thickness) > EPS ||
            abs(solved.cutAngleDeg-plan.cutAngleDeg) > EPS) return null
        solved
    }
    val draw = ShotDrawing(this,style.strokePx,nowNs)
    if (visible(cue,nowNs)) draw.cueRing(cue)
    for (report in result.reports) {
        if (report.status != BallStatus.UNREACHABLE) continue
        val ball = layout.balls.singleOrNull { it.id == report.id } ?: continue
        if (visible(ball,nowNs)) draw.mark(ball,blocked=true)
    }
    val selected = target?.takeIf { visible(it,nowNs) }
    if (selected != null) draw.mark(selected,blocked=false)
    val aim = solution?.takeIf { selected != null && visible(cue,nowNs) }
    var strip: ClothRibbon? = null
    var travel: CueTravel? = null
    val strips = mutableListOf<ClothRibbon>()
    if (plan != null && aim != null && selected != null) {
        if (style.mode == HudMode.TARGET) draw.arrow(aim,plan)
        if (style.mode == HudMode.ROUTE) draw.route(aim,plan)
        if (style.mode != HudMode.TARGET && style.contact) {
            draw.contact(aim,selected)
            if (style.ribbon) strip = ClothRibbon.project(frame,aim,draw.cloth,nowNs) else draw.dashes(aim)
            travel = style.motion?.let { aim.travel(layout, it) }
            if (travel != null) for (leg in travel.legs) {
                if (style.ribbon) {
                    ClothRibbon.project(frame,aim,draw.cloth,nowNs,leg,travel.budgetMm)?.let(strips::add)
                } else draw.travelDashes(leg, travel)
            }
        }
    }
    if (!valid(nowNs)) return null
    ClothRibbon.disjoin(strips)
    return ProjectedShot(this,result,plan,style,aim,selected,draw.lines.toList(),draw.dots.toList(),strip,travel,strips)
}

private class ShotDrawing(
    val balls: RegisteredBalls, val px: Double, val time: Long,
) {
    val lines = mutableListOf<ShotStroke>()
    val dots = mutableListOf<ShotDot>()
    private val frame = balls.frame
    private val r = balls.radius
    private fun avoidExcept(except: Ball?) = FrameInk(frame,balls.layout.balls.filter { it != except }.map { it.center })
    val cloth = avoidExcept(null)

    private fun add(role: ShotMark, strokes: List<InkSegment>) {
        for (part in strokes) lines += ShotStroke(role,part)
    }

    private fun dot(role: ShotMark, at: ImagePoint?, radius: Double, ink: FrameInk) {
        if (at != null && ink.clearAt(at,radius+1)) dots += ShotDot(role,at,radius)
    }

    private fun segment(role: ShotMark, a: TablePoint, b: TablePoint, z: Double = r, ink: FrameInk = cloth) {
        add(role,ink.projected(a.atHeight(z),b.atHeight(z),px,time))
    }

    private fun circle(position: TablePoint, radius: Double, kind: ShotMark) {
        fun point(i: Int) = position+Vec(cos(i*PI/24),sin(i*PI/24))*radius
        for (i in 0 until 48) segment(kind,point(i),point(i+1),.0)
    }

    fun cueRing(cue: Ball) = circle(cue.center,r*1.35,ShotMark.CUE)

    private fun outline(
        point: TablePoint, role: ShotMark, ink: FrameInk, extra: Double, include: (Int) -> Boolean,
    ) {
        val center = point.atHeight(r)
        val camera = frame.camera
        val p = frame.screen(center) ?: return
        val shape = camera.silhouette(center,r,72).map { vertex ->
            val screen = frame.preview.unbounded(camera.project(vertex) ?: return)
            val dx = screen.xPx-p.xPx
            val dy = screen.yPx-p.yPx
            val extent = hypot(dx,dy)
            if (extent < .1) return
            ImagePoint(screen.xPx+extra*dx/extent,screen.yPx+extra*dy/extent)
        }
        for (i in shape.indices) if (include(i)) {
            add(role,ink.cut(shape[i],shape[(i+1)%shape.size],px,time))
        }
    }

    fun mark(ball: Ball, blocked: Boolean) {
        val role = if (blocked) ShotMark.BLOCKED else ShotMark.SELECTED
        val ink = avoidExcept(ball)
        outline(ball.center,role,ink,px*1.3) { if (blocked) it%12 < 7 else it%36 in 5..30 }
        if (blocked) {
            // 短横杠留在轮廓外侧，避免盖住真实球面。
            val c = ball.center.atHeight(r)
            val bottom = frame.camera.silhouette(c,r,24).mapNotNull {
                frame.camera.project(it)?.let(frame.preview::unbounded)
            }.maxByOrNull { it.yPx } ?: return
            val y = bottom.yPx+px*3
            add(role,ink.cut(ImagePoint(bottom.xPx-2*px,y),ImagePoint(bottom.xPx+2*px,y),px,time))
        }
    }

    /** 初始方向在桌面定义。过短、被挡或出画时依赖文字，不绘制猜测的方向。 */
    fun arrow(aim: CueAim, plan: ShotPlan) {
        val u = (plan.dropPoint-aim.target).unit
        val tip = aim.target+u*min(5.5*r,plan.objectDistanceMm)
        val begin = aim.target+u*(1.55*r)
        if ((tip-begin).dot(u) <= r) return
        val p = frame.screen(begin.atHeight(r)) ?: return
        val q = frame.screen(tip.atHeight(r)) ?: return
        if (hypot(q.xPx-p.xPx,q.yPx-p.yPx) < px*3) return
        val shaft = cloth.cut(p,q,px,time)
        if (shaft.size != 1 || shaft.single().to.distancePx(q) > .1) return
        add(ShotMark.ARROW,shaft)
        for (sign in listOf(-1,1)) segment(ShotMark.ARROW,tip,tip-u*r+u.right*(sign*r*.6))
    }

    fun route(aim: CueAim, plan: ShotPlan) {
        // 中线来自所选连续直进段的角中点，不能对图像两条边直接求中点。
        segment(ShotMark.CENTER,aim.target,plan.dropPoint)
        segment(ShotMark.BOUNDARY,aim.target,plan.firstEdge)
        segment(ShotMark.BOUNDARY,aim.target,plan.lastEdge)
        circle(frame.table.pockets.getValue(plan.pocketId).entry,r*1.6,ShotMark.POCKET)
    }

    fun contact(aim: CueAim, target: Ball) {
        outline(aim.ghost,ShotMark.GHOST,cloth,.0) { it%6 < 4 }
        val p = balls.surface(target,aim.contact.atHeight(r),time)
        dot(ShotMark.CONTACT,p,px*1.3,avoidExcept(target))
    }

    fun dashes(aim: CueAim) {
        val ink = avoidExcept(balls.cue)
        dashed(aim.cue,aim.ghost,ShotMark.DASH,ink)
        dot(ShotMark.END,frame.screen(aim.cue.atHeight(r)),px,ink)
        dot(ShotMark.END,frame.screen(aim.ghost.atHeight(r)),px,ink)
    }

    fun travelDashes(leg: CueLeg, travel: CueTravel) {
        val mark = if (travel.scratch == null) ShotMark.TRAVEL else ShotMark.SCRATCH
        // 按裁线后的真实端点反投影，遮挡、出画和反射都不重置渐变。
        val axis = (leg.end - leg.start).unit
        dashed(leg.start, leg.end, mark, cloth) { point ->
            val at = frame.camera.ray(frame.preview.inverse(point)).plane(r) ?: return@dashed 0.0
            val along = (at - leg.start).dot(axis).coerceIn(0.0, leg.lengthMm)
            travelOpacity((leg.beforeMm + along) / travel.budgetMm, ribbon = false)
        }
    }

    private fun dashed(
        start: TablePoint, end: TablePoint, mark: ShotMark, ink: FrameInk,
        opacity: (ImagePoint) -> Double = { 1.0 },
    ) {
        val path = end-start
        val count = max(1,(path.length/(2*r)).roundToInt())
        for (i in 0..count) {
            val a = start+path*max(.0,(i-.30)/count)
            val b = start+path*min(1.0,(i+.30)/count)
            for (part in ink.projected(a.atHeight(r), b.atHeight(r), px, time)) {
                lines += ShotStroke(mark, part, opacity(part.from), opacity(part.to))
            }
        }
    }

    private fun ImagePoint.distancePx(other: ImagePoint) = hypot(xPx-other.xPx,yPx-other.yPx)
}
