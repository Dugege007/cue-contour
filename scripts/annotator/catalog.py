"""Source catalog, scene partitions and non-destructive cuts on the annotation library."""
import hashlib

from capture_format import require

from . import detect, media, scenes
from .movie import PixelCache
from .store import Library, initial, pack, uid, valid_id


def fingerprint(*values):
    return hashlib.sha256(pack(values).encode()).hexdigest()[:32]


def describe(entries, issues, existing):
    found = {s["id"]: s for s in existing}
    preview = []
    for src, hints in entries:
        sid = src["id"]
        old = found.get(sid)
        state = "已有" if old else "新增"
        if not old and any(s["name"] == src["name"] for s in found.values()):
            state = "同名异件"
        if old and (src["mode"] != old["mode"] or bool(src.get("blind")) != bool(old.get("blind"))):
            state = "用途冲突"
        count = sum(map(len, hints.values()))
        prior = sum(p["origin"] in ("旧手标", "清单映射") for row in hints.values() for p in row)
        preview.append(dict(id=sid, name=src["name"], size=src["size"], count=src["count"], state=state,
                            time=src.get("taken"), hint=src.get("timeHint"), inferred=src.get("inferred"),
                            timeFrom=src["timeFrom"], warning=src.get("warning"), proposals=count, prior=prior,
                            mode=src["mode"]))
        found[sid] = src
    return dict(files=preview, issues=issues)


class Catalog(Library):
    def __init__(self, directory):
        super().__init__(directory)
        self.cache = PixelCache()
        if not self.get("plan"):
            with self.write():
                self.setting("plan", scenes.organize(self.source_map()))

    def source_map(self):
        return {s["id"]: s for s in self.entries("sources")}

    def snapshot(self):
        with self.lock:
            result = super().snapshot()
            result.update(plan=self.get("plan"), canUndoPlan=bool(self.get("lastPlan")))
            return result

    def register(self, source, proposals=()):
        hints = [{"origin": "手工给定的候选", **p} for p in proposals]
        result = self.import_batch([(source, {0: hints} if hints else {})])
        return bool(result["new"])

    def insert_frame(self, frame):
        self.db.execute("INSERT OR IGNORE INTO frames VALUES (?,?)", (frame["id"], pack(frame)))

    def insert_hint(self, frame, hint):
        if hint.get("circle"):
            media.geometry(hint["circle"], frame["size"])
        else:
            require(hint.get("center"), "候选缺少圆或坐标")
        pid = fingerprint(frame["id"], hint)
        row = dict(hint, id=pid, frame=frame["id"])
        inserted = self.db.execute("INSERT OR IGNORE INTO proposals VALUES (?,?,?)",
                                   (pid, frame["id"], pack(row))).rowcount
        return row, inserted

    def seed(self, frame, proposal, source):
        oid = fingerprint("initial", frame["id"], proposal and proposal["id"])
        if self.item(oid)[1]:
            return 0
        if proposal:
            if any((s.get("proposal") or {}).get("id") == proposal["id"] for s in self.samples(frame["id"])):
                return 0
            item = initial(frame, oid, proposal["circle"], proposal)
            item["crop"] = proposal.get("crop", item["crop"])
            item["window"] = media.crop_window(item["circle"], item["crop"], frame["size"])
            item["suggested"] = proposal.get("n")
            if proposal.get("entity"):
                item.update(game=proposal["game"], set=source.get("set", ""))
                item["ball"] = fingerprint("prior", source.get("series"), source.get("set"),
                                           proposal["game"], proposal["entity"])
        else:
            item = initial(frame, oid, [0, 0, .5])
            item.update(circle=None, window=[0, 0, *frame["size"]], optOut=True, local=source["mode"])
        siblings = self.samples(frame["id"])
        if siblings:
            item["parent"] = siblings[0].get("parent")
        # Imported input is the starting state. It is not a human edit or confirmation.
        self.db.execute("INSERT INTO items VALUES (?,?,?,?,?)", (oid, 1, pack(item), "[]", "[]"))
        return 1

    def import_batch(self, entries, seed=False, allow_changed=False):
        rows = describe(entries, [], self.entries("sources"))["files"]
        require(allow_changed or all(r["state"] != "同名异件" for r in rows), "同名文件内容不同，请核对后分开导入")
        require(not any(r["state"] == "用途冲突" for r in rows), "同一原件的模式不同，请保留原模式")
        result = dict(new=0, hints=0, cuts=0)
        with self.write():
            sources = self.source_map()
            for src, groups in entries:
                sid = src["id"]
                media.verify_source(src)
                prior = sources.get(sid)
                if prior:
                    require(prior["digest"] == src["digest"] and prior["size"] == src["size"]
                            and prior["info"] == src["info"] and prior.get("timeline") == src.get("timeline"),
                            "同源画幅、时轴或颜色版本变化，不能覆盖原库")
                    require(not prior.get("blind") or not groups, "盲标原件禁止加入预测")
                    data = {**src, **prior}
                    try:
                        media.verify_source(prior)
                    except (ValueError, OSError):
                        data.update(path=src["path"], stat=src["stat"])
                    src = data
                else:
                    result["new"] += 1
                if groups:
                    src["exposed"] = True
                sources[sid] = src
                self.db.execute("INSERT OR REPLACE INTO sources VALUES (?,?)", (sid, pack(src)))
                first = media.frame_info(src)
                self.insert_frame(first)
                if src["mode"] in ("cropLocal", "reference"):
                    result["cuts"] += self.seed(first, None, src)
                for index, hints in groups.items():
                    frame = media.frame_info(src, index)
                    self.insert_frame(frame)
                    for hint in hints:
                        row, inserted = self.insert_hint(frame, hint)
                        result["hints"] += inserted
                        if seed and hint["origin"] in ("旧手标", "清单映射"):
                            if not frame["pixels"]:
                                _, frame["pixels"] = self.cache.read(src, frame)
                                self.db.execute("UPDATE frames SET data=? WHERE id=?", (pack(frame), frame["id"]))
                            result["cuts"] += self.seed(frame, row, src)
            if entries:
                self.setting("epoch", self.epoch()+1)
                self.setting("plan", scenes.organize(sources, self.get("plan")))
                self.setting("lastPlan", None)
        return result

    def arrange(self, action, preview, expected):
        with self.write():
            require(expected == self.epoch(), "标注库已改变，请刷新后再整理")
            existing = self.get("plan")
            sources = self.source_map()
            backup = {"plan": existing, "times": {sid: {k: src.get(k) for k in ("manualTime", "zone")}
                                                 for sid, src in sources.items()}}
            reverse = action["kind"] == "revert"
            if reverse:
                previous = self.get("lastPlan")
                require(previous, "没有可撤回的时段调整")
                plan = previous["plan"]
                for sid, values in previous["times"].items():
                    for k, v in values.items():
                        if v is None:
                            sources[sid].pop(k, None)
                        else:
                            sources[sid][k] = v
            else:
                plan = scenes.change(sources, existing, action)
            if preview:
                return plan
            if reverse or action["kind"] == "time":
                for sid, src in sources.items():
                    self.db.execute("UPDATE sources SET data=? WHERE id=?", (pack(src), sid))
            self.setting("plan", plan)
            self.setting("lastPlan", backup)
            self.setting("epoch", self.epoch()+1)
        return self.snapshot()

    def resolve(self, fid):
        frame = self.record("frames", fid, False)
        if frame:
            return frame
        sid, index = fid.split(".")
        src = self.record("sources", valid_id(sid))
        frame = media.frame_info(src, int(index))
        require(frame["id"] == fid, "无效的帧号")
        return frame

    def details(self, fid):
        with self.lock:
            frame = self.resolve(fid)
            src = self.record("sources", frame["source"])
            proposals = [] if src.get("blind") else self.entries("proposals", "WHERE frame=?", (fid,))
            return dict(frame, proposals=proposals)

    def pixels(self, fid, oid=None, thumb=False):
        with self.lock:
            frame = self.resolve(fid)
            source = self.record("sources", frame["source"])
            window = None
            if oid:
                item = self.item(oid)[0]
                require(item and item.get("frame") == fid, "切图来源已变")
                window = item["window"]
        pixels, digest = self.cache.read(source, frame)
        require(not frame["pixels"] or frame["pixels"] == digest, "原件像素已变化")
        if not thumb and not frame["pixels"]:
            frame["pixels"] = digest
            with self.write():
                self.db.execute("INSERT OR REPLACE INTO frames VALUES (?,?)", (fid, pack(frame)))
        return media.encoded(pixels, window, thumb)

    def detect(self, fid, minimum=None, maximum=None):
        with self.lock:
            frame = self.record("frames", fid)
            src = self.record("sources", frame["source"])
            require(not src.get("blind") and src["mode"] in ("photo", "video"), "该素材不能自动生成候选")
        for n in (minimum, maximum):
            require(n is None or media.number(n) and 1 <= n <= min(frame["size"]), "直径范围超出原图")
        require(not minimum or not maximum or minimum <= maximum, "最小直径不能超过最大直径")
        pixels, _ = self.cache.read(src, frame)
        circles = detect.circles(pixels, minimum, maximum)
        with self.write():
            if not src.get("exposed"):
                src = self.record("sources", frame["source"])
                src["exposed"] = True
                self.db.execute("UPDATE sources SET data=? WHERE id=?", (pack(src), src["id"]))
            for p in circles:
                self.insert_hint(frame, p)
        return dict(count=len(circles), details=self.details(fid))

    def changes(self, command):
        action = command["type"]
        key = valid_id(command["item"])
        if action == "batch":
            selections = command["cuts"]
            require(isinstance(selections, list) and 1 <= len(selections) <= 100, "请选择 1 至 100 颗球")
            result = {}
            seen = set()
            for cut in selections:
                oid = valid_id(cut["item"])
                pid = valid_id(cut["proposal"])
                require(oid not in result and pid not in seen, "不能重复切同一候选")
                seen.add(pid)
                result.update(self.changes(dict(type="create", frame=command["frame"], item=oid, proposal=pid)))
            require(key in result, "当前球不在所选切图内")
            return result
        if action == "replace":
            source = self.item(valid_id(command["from"]))[0]
            target = self.item(key)[0]
            require(source and target and key != command["from"] and target.get("circle"), "请选择另一张有效切图")
            require(not source["removed"] and not source["parent"] and not target["removed"] and not target["parent"],
                    "已移除图不能用于重连")
            a = self.record("frames", source["frame"])
            b = self.record("frames", target["frame"])
            require(self.record("sources", b["source"])["mode"] in ("video", "photo"), "重连目标必须来自完整原片")
            require(a["source"] != b["source"] or a["sample"] != b["sample"] or source["id"] != key, "同一张图")
            updated = dict(target, linked=source["id"])
            require(not target.get("linked") and source.get("linked") != key, "请先核对现有重连关系")
            result = {key: updated}
            if command.get("remove"):
                result[source["id"]] = dict(source, removed={"reason": "换图", "replacement": key})
            return result
        if action == "create":
            frame = self.record("frames", command["frame"])
            require(frame["pixels"], "请先解码并核对原图")
            src = self.record("sources", frame["source"])
            require(src["mode"] != "reference", "带线图只作参考，请重连干净原片")
            require(not src.get("blind") or not command.get("proposal"), "盲标模式下只能手画")
            result = super().changes(command)
            item = result[key]
            p = item.get("proposal") or {}
            item["suggested"] = p.get("n")
            if "crop" in p:
                item["crop"] = p["crop"]
                item["window"] = media.crop_window(item["circle"], item["crop"], frame["size"])
            if src["mode"] == "cropLocal":
                item.update(local=src["mode"], optOut=True)
            if src.get("blind"):
                item["blind"] = True
            return result
        item = self.item(key)[0]
        require(item and item.get("local") != "reference" and not item.get("removed") and not item.get("parent"),
                "该图不可修改，请先恢复或重连原片")
        return super().changes(command)
