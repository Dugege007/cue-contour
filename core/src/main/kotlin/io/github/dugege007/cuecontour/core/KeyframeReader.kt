package io.github.dugege007.cuecontour.core

/** 受控多视角输入。多片台布一律退回。人工四角只在单桌照片中作为显式输入。 */
class KeyframeReader(private val table: TableSpec, private val band: RailBand? = null) {
    enum class Failure { MULTIPLE, INCOMPLETE, EDGE, INVALID }

    sealed interface Result {
        data class Read(val view: ScanView) : Result
        data class Skip(val reason: Failure) : Result
    }

    fun read(key: ScanKey, photo: TablePhoto): Result {
        val survey = ClothAssist.survey(photo, table)
        if (survey.ambiguous) return Result.Skip(Failure.MULTIPLE)
        if (survey.suggestion.size != 4) return Result.Skip(Failure.INCOMPLETE)
        return extract(key,photo,survey.suggestion)
    }

    /** 手标的是台面内沿，不能再按顶面接缝二次偏移。也不能把多桌裁成一桌后冒充单桌。 */
    fun readMarked(key: ScanKey, photo: TablePhoto, points: List<ImagePoint>): Result {
        if (band != null) return Result.Skip(Failure.EDGE)
        val regions = ClothAssist.regions(photo)
        if (regions.size > 1) return Result.Skip(Failure.MULTIPLE)
        if (regions.isEmpty() || points.size != 4) return Result.Skip(Failure.INCOMPLETE)
        return extract(key,photo,points)
    }

    private fun extract(key: ScanKey, photo: TablePhoto, points: List<ImagePoint>): Result {
        return try {
            val initial = CameraCalibration.fit(table, photo.info, points)
            val camera = if (band == null) initial else band.refine(photo, initial) ?: return Result.Skip(Failure.EDGE)
            val balls = ClothAssist.locate(photo, camera, refineContour = band != null)
            Result.Read(ScanView.fromCamera(key, camera, balls.map { it.observation },
                visibleZones = visibleZones(photo, camera)))
        } catch (_: IllegalArgumentException) { Result.Skip(Failure.INVALID) }
    }

    /** 屏蔽或无法辨出大部分台布的分区不能累计覆盖。仍需另验球数和局部遮挡。 */
    fun visibleZones(photo: TablePhoto, camera: CameraCalibration): Set<TableZone> {
        require(photo.info == camera.info && camera.table.sameGeometry(table))
        return TableZone.entries.filterTo(mutableSetOf()) { zone ->
            var visible = 0
            for (i in 0..4) for (j in 0..4) {
                val x = table.widthMm * (zone.ordinal % 2 + (i + .5) / 5) / 2
                val y = table.heightMm * (zone.ordinal / 2 + (j + .5) / 5) / 3
                val p = camera.project(TablePoint(x, y))
                if (p.xPx >= 0 && p.yPx >= 0 && ClothAssist.isClothColor(photo.pixel(p.xPx.toInt(), p.yPx.toInt()))) {
                    visible++
                }
            }
            visible >= 18
        }
    }
}
