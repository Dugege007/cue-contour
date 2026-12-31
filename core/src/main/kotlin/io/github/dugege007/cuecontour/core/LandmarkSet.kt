package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 已测量的固定扶手顶面采样带。只在上游确认属于硬质桌体并剔除临时物后使用。 */
data class RailStrip(val centerSetbackMm: Double, val heightMm: Double) {
    init { require(centerSetbackMm in 45.0..180.0 && heightMm in 15.0..100.0) }
}

/** 每条库按顺时针四等分。每处保留 8 × 4 个局部明暗关系，列沿库，行由内向外。 */
data class RailSite(val rail: RailId, val quarter: Int) {
    init { require(quarter in 1..3) }

    internal fun at(axis: RailAxis, surface: RailStrip, i: Int): ModelPoint {
        val u = axis.length * quarter / 4 + (i % 8 - 3.5) * 20
        val setback = surface.centerSetbackMm + (i / 8 - 1.5) * 14
        return axis.at(u, setback).atHeight(surface.heightMm)
    }

    companion object {
        val all = RailId.entries.flatMap { rail -> (1..3).map { RailSite(rail,it) } }.toSet()
    }
}

/** 只记局部相对亮度及可靠位。无纹理、单侧饱和、低对比都不足以认桌。 */
data class RailTexture(val bits: Int, val valid: Int) {
    init {
        require(bits and valid == bits && valid.countOneBits() >= 20)
        require(bits.countOneBits() >= 6 && (valid xor bits).countOneBits() >= 6)
    }

    internal fun reverse(): RailTexture {
        fun columns(value: Int): Int {
            var result = 0
            for (i in 0..31) if (value and (1 shl i) != 0) result = result or (1 shl (i xor 7))
            return result
        }
        return RailTexture(columns(bits),columns(valid))
    }

    internal fun compare(other: RailTexture): Double? {
        val common = valid and other.valid
        val count = common.countOneBits()
        if (count < 20) return null
        return 1.0 - ((bits xor other.bits) and common).countOneBits().toDouble() / count
    }

    internal fun stable(other: RailTexture): RailTexture? {
        if ((compare(other) ?: .0) < .875) return null
        val agree = valid and other.valid and (bits xor other.bits).inv()
        return create(bits and agree,agree)
    }

    companion object {
        private fun create(bits: Int, valid: Int): RailTexture? {
            if (valid.countOneBits() < 20 || bits.countOneBits() < 6 || (valid xor bits).countOneBits() < 6) return null
            return RailTexture(bits,valid)
        }

        internal fun fromLevels(levels: IntArray): RailTexture? {
            require(levels.size == 32)
            val mean = levels.average()
            var bits = 0
            var valid = 0
            for ((i,level) in levels.withIndex()) {
                if (abs(level - mean) < 10) continue
                valid = valid or (1 shl i)
                if (level > mean) bits = bits or (1 shl i)
            }
            return create(bits,valid)
        }
    }
}

/** 档案只持久化已复测的局部依据。方向用 16 个扇区的位集，不保存相机位置或时间。 */
class LandmarkSet(val surface: RailStrip, val sectors: Int, cells: Map<RailSite, RailTexture>) {
    val cells = cells.toMap()

    init {
        require(sectors in 1..0xffff && sectors.countOneBits() >= 2)
        require(dispersed(this.cells.keys))
    }

    companion object {
        internal fun dispersed(sites: Set<RailSite>): Boolean {
            if (sites.size < 6 || sites.map { it.rail }.distinct().size < 3) return false
            val centers = sites.map { site ->
                val axis = RailAxis(site.rail,1.0,1.0)
                axis.at(axis.length*site.quarter/4,.0)
            }
            return centers.maxOf { it.xMm } - centers.minOf { it.xMm } >= .5 &&
                centers.maxOf { it.yMm } - centers.minOf { it.yMm } >= .5
        }
    }
}

/**
 * 仅处理同一近桌的新鲜测点。先验位，再从掩膜内取静态细节。
 * 每局、每次改尺度、切目标和暂停后重建读取器。不同读取器的观测不能合并。
 */
class LandmarkReader(
    val key: ScanKey, private val nearest: NearestTable, val shape: TableShape,
    val surface: RailStrip,
) {
    val table = requireNotNull(shape.calibrationSpec("survey"))
    private val fitter = PoseFitter(3.0)

    class View internal constructor(
        internal val reader: LandmarkReader, internal val ticket: TableDecision.Selected,
        val fit: PoseFit, internal val direction: Double, internal val cells: Map<RailSite,RailTexture>,
        internal val samples: List<PoseAnchor>, internal val checks: List<PoseAnchor>,
    ) {
        val dispersed get() = LandmarkSet.dispersed(cells.keys)
    }

    fun read(
        ticket: TableDecision.Selected, nowNs: Long, photo: TablePhoto, k: CameraIntrinsics,
        anchors: List<PoseAnchor>, checks: List<PoseAnchor>, fixed: Set<RailSite>,
    ): View? {
        if (ticket.epoch != key.targetEpoch || !nearest.accepts(ticket,nowNs) ||
            k.info != ticket.mask.info || photo.info != k.info) return null
        if ((anchors + checks).any { !ticket.mask.contains(it.pixel) }) return null
        val fit = fitter.fit(table,k,anchors,checks) ?: return null
        val p = fit.camera.eye
        val dx = p.x - table.widthMm/2
        val dy = p.y - table.heightMm/2
        if (hypot(dx,dy) < table.widthMm/4) return null
        val isolated = nearest.isolate(ticket,nowNs,photo) ?: return null
        val cells = mutableMapOf<RailSite,RailTexture>()
        for (site in fixed) {
            texture(site,isolated,fit.camera)?.let { cells[site] = it }
        }
        return View(this,ticket,fit,atan2(dy,dx),cells,anchors.toList(),checks.toList())
    }

    private fun texture(site: RailSite, photo: TablePhoto, camera: PoseCamera): RailTexture? {
        val axis = RailAxis(site.rail,table.widthMm,table.heightMm)
        val samples = IntArray(32)
        val visited = mutableSetOf<Pair<Int,Int>>()
        for (i in samples.indices) {
            val pixel = camera.project(site.at(axis,surface,i)) ?: return null
            val x = floor(pixel.xPx).toInt()
            val y = floor(pixel.yPx).toInt()
            if (!photo.visible(x,y) || !visited.add(x to y)) return null
            val argb = photo.pixel(x,y)
            if (argb ushr 24 != 255) return null
            val level = (77*(argb shr 16 and 255) + 150*(argb shr 8 and 255) + 29*(argb and 255)) shr 8
            if (level !in 10..243) return null
            samples[i] = level
        }
        return RailTexture.fromLevels(samples)
    }

    fun accepts(ticket: TableDecision.Selected, nowNs: Long) =
        ticket.epoch == key.targetEpoch && nearest.accepts(ticket,nowNs)

    fun current(view: View, nowNs: Long) = view.reader === this && accepts(view.ticket,nowNs)

    fun combine(first: View, second: View, nowNs: Long): LandmarkSet? {
        if (first.reader !== this || !current(second,nowNs) ||
            second.fit.camera.info.timestampNs <= first.fit.camera.info.timestampNs) return null
        if (cos(first.direction - second.direction) > cos(25*PI/180)) return null
        val cells = mutableMapOf<RailSite,RailTexture>()
        for ((site,a) in first.cells) {
            val b = second.cells[site] ?: continue
            a.stable(b)?.let { cells[site] = it }
        }
        if (!LandmarkSet.dispersed(cells.keys)) return null
        fun sector(radians: Double) = 1 shl floor((radians+PI)*8/PI).toInt().mod(16)
        return LandmarkSet(surface,sector(first.direction) or sector(second.direction),cells)
    }
}
