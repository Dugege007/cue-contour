package io.github.dugege007.cuecontour.core

/** 离线成对重放。所有输入端只拿到原图、同步测距、独立量具和可选档案。另行计分。 */
object HallStudy {
    private val path = listOf(
        -780 to -200, -780 to -200, -780 to -200, -520 to 210, -310 to 270, -100 to 230,
        110 to 160, 320 to 150, 550 to 190, 760 to 100, 670 to -230, 500 to -235,
    )
    private val rim = RailStrip(85.0,42.0)

    private class Trial(val catalog: List<TableMemory>, val recheck: Boolean) {
        val gate = NearestTable(3,150_000_000,50.0)
        private val coarse = DepthSurvey(gate,rim)
        private val shape = surveyedShape()
        private var reader: LandmarkReader? = null
        private var first: LandmarkReader.View? = null
        private var table: TableSpec? = null
        private var survey: ScanSurvey? = null
        private var tracker: SpatialTracker? = null
        private var last: SurveyFrame? = null

        fun step(raw: HallFrame): Row {
            val time = raw.stamp
            val row = Row()
            val decision = coarse.observe(raw.photo,raw.depth,time)
            check(last?.valid(time) != true) { "旧帧未撤销" }
            if (decision is TableDecision.Paused) {
                row.state = decision.reason.name
                return row
            }
            val target = decision as TableDecision.Selected
            row.ticket = target
            val key = ScanKey("joint",target.epoch,1)
            var opening: RevisitResult? = null
            if (reader?.key != key) {
                tracker?.close()
                survey?.stop()
                reader = LandmarkReader(key,gate,shape,rim)
                first = null
                table = null
            }
            if (table == null) {
                val probe = requireNotNull(reader)
                val current = raw.read(probe,target) ?: return row.apply { state = "NO_FEATURES" }
                val match = TableRecognizer(probe).compare(catalog,first,current,time)
                if (first == null && current.dispersed) first = current
                row.state = match.status.name
                row.matched = match.distinct?.id
                row.orientation = match.direction
                if (match.status == RevisitStatus.NEW) {
                    table = probe.table
                    survey = ScanSurvey.first(key,probe.table)
                } else if (match.status == RevisitStatus.DISTINCT && match.direction == TableDirection.SAME) {
                    val stored = requireNotNull(match.distinct)
                    val currentSpec = requireNotNull(stored.shape.calibrationSpec(stored.revision))
                    table = currentSpec
                    survey = ScanSurvey.returnVisit(key,currentSpec,match)
                    if (recheck) opening = match
                } else return row
                tracker = SpatialTracker(key,requireNotNull(table),gate,150_000_000)
                check(requireNotNull(survey).report().estimate.balls.isEmpty())
            }
            val spec = requireNotNull(table)
            val pose = raw.fit(spec,target)
            row.residual = pose?.validationMaxPx
            val active = requireNotNull(tracker)
            val frame = (if (opening != null) active.beginReturn(opening,target,pose,raw.preview,time,PoseFitter(3.0))
                else active.observe(key,target,pose,raw.preview,time,oriented = true)) ?: return row
            row.registered = true
            val outline = listOf(PocketId.TOP_LEFT,PocketId.TOP_RIGHT,PocketId.BOTTOM_RIGHT,PocketId.BOTTOM_LEFT)
                .map { id -> requireNotNull(frame.camera.project(spec.pockets.getValue(id).entry.atHeight(.0))) }
            val optical = CameraCalibration.fit(spec,raw.photo.info,outline,raw.optics.fxPx)
            val selected = requireNotNull(gate.isolate(target,time,raw.photo))
            val balls = ClothAssist.locate(selected,optical).map { it.observation }
            val zones = KeyframeReader(spec).visibleZones(selected,optical)
            // 同一量具、同一时刻检查全桌。不给首扫安排额外等待，回访仍逐帧验位。
            val checks = ScanChecks(key,raw.photo.info,true,true,RailId.entries.toSet(),PocketId.entries.toSet())
            val scan = requireNotNull(survey)
            row.read = scan.observe(frame,time,raw.photo.info,balls,zones,1.0,checks = checks)
            val progress = requireNotNull(scan.current(frame,time))
            last = progress
            row.ready = progress.ready
            row.event = progress.completedNs == time
            row.missing = progress.missing.size
            row.balls = progress.fusion.estimate.balls
            return row
        }

        fun close(stamp: Long) {
            gate.pause()
            val view = last ?: return
            check(!view.valid(stamp))
            val old = FrameInk(view.frame)
            check(old.projected(ModelPoint(100.0,100.0,.0),ModelPoint(800.0,100.0,.0),2.0,stamp).isEmpty())
        }
    }

    private class Row {
        var ticket: TableDecision.Selected? = null
        var state = "TRACK"
        var matched: String? = null
        var orientation: TableDirection? = null
        var registered = false
        var residual: Double? = null
        var read: ViewDecision? = null
        var ready = false
        var event = false
        var missing: Int? = null
        var balls = emptyList<Ball>()
    }

    @JvmStatic
    fun main(args: Array<String>) {
        require(args.isEmpty() || args.contentEquals(arrayOf("--recheck")))
        val memory = (101..112).associateWith { VisitFixture().save("saved-$it",it) }
        println("sample\tpath\tframe\tstamp\tticket\tselection\tidentity\tarchived\tdirection\tresidual\tpose\tview\tready\tevent\tmissing\tballs\tforeign\tprocessingNs")
        for (index in 0..11) {
            val target = 101 + index
            val adjacent = 101 + (index+5)%12
            val registered = listOf(memory.getValue(target),memory.getValue(adjacent))
            val collection = if (index % 2 == 0) registered else registered.reversed()
            val modes = if (index % 2 == 0) listOf("new","return") else listOf("return","new")
            for (mode in modes + "unknown") {
                val sample = if (mode == "unknown") 201 + index else target
                val trial = Trial(if (mode == "new") emptyList() else collection,args.isNotEmpty())
                val side = if (index % 3 == 0) -1 else 1
                val ballX = 62.0 + 3 * index
                for ((i, at) in path.withIndex()) {
                    val time = i * 33_333_333L
                    val image = HallFrame(time, at.first * side.toDouble(), sample, adjacent, ballX=ballX,
                        across=at.second.toDouble(),trio=true)
                    val start = System.nanoTime()
                    val row = trial.step(image)
                    val elapsed = System.nanoTime() - start
                    val mask = row.ticket?.mask
                    val foreign = mask?.let(image::foreign) ?: 0
                    val location = when {
                        mask == null -> "NONE"
                        mask.contains(image.a) && !mask.contains(image.b) -> "NEAR"
                        else -> "WRONG"
                    }
                    val balls = row.balls.joinToString(";") { "${it.kind},${it.center.xMm},${it.center.yMm}" }
                    println(listOf(sample,mode,i,time,row.ticket?.epoch,location,row.state,row.matched,
                        row.orientation,row.residual,row.registered,row.read,row.ready,row.event,row.missing,
                        balls,foreign,elapsed).joinToString("\t") { it?.toString() ?: "-" })
                }
                trial.close(path.lastIndex * 33_333_333L)
            }
        }
    }
}
