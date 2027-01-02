"""Per-item approval and atomic multi-view corrections. No export or training in this module."""
import json
from copy import deepcopy

from capture_format import require

from .catalog import Catalog, fingerprint
from .scenes import find
from .store import valid_id

KINDS = {"UNKNOWN", "CUE", "BLACK", "SOLID", "STRIPE"}
QUALITY = {"clear", "occluded", "glare", "blur", "edge", "unreadable", "mixed", "uncertain"}
FIELDS = {"circle", "kind", "number"}
EVIDENCE = {"visibleDigit", "otherPhoto", "physical", "distinctive"}


def ball_kind(number):
    if number is None:
        return "UNKNOWN"
    require(type(number) is int and 0 <= number <= 15, "号码必须为 0 至 15 或未知")
    return "CUE" if number == 0 else "BLACK" if number == 8 else "SOLID" if number < 8 else "STRIPE"


def text(value, limit=200):
    require(isinstance(value, str) and len(value.strip()) <= limit, f"文字长度不能超过 {limit}")
    return value.strip()


def active(item):
    return not (item.get("removed") or item.get("parent") or item.get("nonBall"))


def invalidate(item, *names):
    for name in names:
        item["confirmed"].pop(name, None)


def approval(item, fields, cmd, revision):
    require(type(fields) is list and fields and set(fields) <= FIELDS, "请明确勾选本次要核定的项目")
    require(item.get("local") != "reference" and not item.get("nonBall"), "参考图或非球不能确认")
    if "circle" in fields:
        require(item["circle"] and "uncertain" not in item["quality"], "轮廓待核，请先补圆或取消位置确认")
        item["confirmed"]["circle"] = dict(revision=revision, value=item["circle"])
        item["lastCircle"] = item["circle"]
    if "kind" in fields:
        require(item["kind"] != "UNKNOWN", "请先选择球组")
        item["confirmed"]["kind"] = dict(revision=revision, value=item["kind"])
    if "number" in fields:
        require(item["n"] is not None, "请先明确号码或母球，建议号不能直接确认")
        evidence = cmd.get("evidence")
        note = text(cmd.get("note", ""))
        require(evidence in EVIDENCE, "请说明号码依据")
        if evidence == "visibleDigit":
            require(item["n"] != 0 and "unreadable" not in item["quality"], "母球无数字，或本图已标为数字不可读")
        if evidence == "distinctive":
            require(item["n"] in (0, 8), "外观特征只适用于已核对的母球和黑八")
        if evidence in ("otherPhoto", "physical"):
            require(note, "请写明近照位置或实物核对依据")
        item["confirmed"]["number"] = dict(revision=revision, value=item["n"], source=evidence,
                                           note=note, readable=evidence == "visibleDigit")
    item["review"] = ""


class Review(Catalog):
    @staticmethod
    def frame_key(fid):
        return valid_id("frame_" + fid.replace(".", "_"))

    def seed(self, frame, proposal, source):
        # Keep raw exclusions separate from observations. Re-import can still add
        # proposals, but must not silently create cuts on an excluded empty frame.
        if self.item(self.frame_key(frame["id"]))[0]:
            return 0
        return super().seed(frame, proposal, source)

    def changes(self, cmd):
        action = cmd["type"]
        key = valid_id(cmd["item"])
        obj = self.item(key)[0]
        if action == "excludeEmpty":
            frame = self.record("frames", cmd["frame"])
            fid = frame["id"]
            require(key == self.frame_key(fid) and not self.samples(fid), "该帧已有切图，请核对整帧影响")
            if cmd.get("restore"):
                require(obj and obj.get("emptyFrame") == fid, "该帧未移除")
                return {key: None}
            require(not obj, "该帧已移除")
            return {key: dict(id=key, emptyFrame=fid, parent=self.removal(cmd))}
        require(not (obj and obj.get("emptyFrame")), "请从原图恢复此帧")
        if action == "create":
            require(not key.startswith("frame_"), "切图编号与帧记录冲突")
            others = self.samples(cmd["frame"])
            require(not self.item(self.frame_key(cmd["frame"]))[0] and not any(o["parent"] for o in others),
                    "该原图已移除，请先恢复整帧")
            changes = super().changes(cmd)
            fresh = changes[key]
            self.identity(fresh, cmd)
            return changes
        if action == "batch":
            return super().changes(cmd)
        require(obj, "所选切图已改变")
        if action == "replace":
            prior = self.item(cmd["from"])[0]
            require(prior and prior.get("frame") and active(prior) and active(obj), "请选择未移除的有效切图")
            require(not prior.get("locked") and not obj.get("locked"), "请先解锁关联图")
            require(not (prior.get("blind") or obj.get("blind")), "盲标图不能与其他切图重连")
            return super().changes(cmd)
        if action == "edit":
            require(not obj.get("locked"), "该图已锁定，请先解锁")
            require(not obj.get("nonBall"), "请先撤回非球标记")
            return super().changes(cmd)
        require(action in {"classify", "move", "remove", "restore", "removeFrame", "restoreFrame",
                           "quality", "review", "optOut", "lock", "confirm", "unconfirm", "nonBall"},
                "不支持的审图操作")
        scope = cmd.get("scope", "one")
        require(scope in ("one", "entity", "selection"), "请选择修改范围")
        targets = [obj]
        if action in ("removeFrame", "restoreFrame"):
            targets = self.samples(obj["frame"])
        elif scope == "entity":
            require(action == "classify" and obj.get("ball"), "未关联局内实物，不能整球更正")
            targets = [v for v in self.all_items() if v.get("ball") == obj["ball"] and active(v)]
        elif scope == "selection":
            keys = cmd["selected"]
            require(action in ("move", "classify", "remove", "optOut") and 1 <= len(keys) <= 500
                    and len(set(keys)) == len(keys) and key in keys, "请选择包括当前切图在内的有效范围")
            targets = [self.item(valid_id(k))[0] for k in keys]
            require(all(t and t.get("frame") for t in targets), "多选范围已变化")
            require(len({self.context(v)[0] for v in targets}) == 1, "多选请限制在同一拍摄场景")
        require(any(t["id"] == key for t in targets), "当前图不在所选有效范围")
        locked = [v for v in targets if v.get("locked")]
        require(not locked or action == "lock", f"其中有 {len(locked)} 张已锁定，请先解锁")
        result = {}
        for row in targets:
            updated = deepcopy(row)
            self.modify(updated, cmd)
            if row != updated:
                result[row["id"]] = updated
        require(result, "当前切图的内容没有变化")
        if key not in result:
            # A group correction can keep the initiating view unchanged. Include a
            # pointer to its operation so undo from that same view remains atomic.
            result[key] = dict(obj, groupAction=cmd["op"])
        return result

    def all_items(self):
        return [json.loads(data) for data, in self.db.execute("SELECT data FROM items WHERE data != 'null'")]

    def context(self, item):
        sid, sample = item["frame"].split(".")
        plan = self.get("plan")
        scene = find(plan, sid, int(sample))["scene"]
        group = plan["groups"][scene]
        return scene, item.get("game") or group.get("game") or scene, item.get("set") or group.get("set") or ""

    def identity(self, item, cmd):
        _, game, kit = self.context(item)
        item.update(game=game, set=kit)
        if cmd.get("newBall") or not item.get("ball"):
            item["ball"] = fingerprint("physical", item["id"], cmd.get("op", "first"))
            item["set"] = text(cmd.get("set", kit), 60)

    def classify(self, item, cmd):
        n = cmd.get("n")
        kind = cmd["kind"]
        actual = ball_kind(n)
        require(kind in KINDS and (n is None or kind == actual), "类别和号码不一致")
        require(not (cmd.get("scope") == "entity" and cmd.get("newBall")), "整球更正不能拆分实物")
        category_changed = kind != item["kind"] or n != item["n"] or item.get("suggested") is not None
        self.identity(item, cmd)
        if category_changed or cmd.get("newBall"):
            invalidate(item, "kind", "number")
        item.update(kind=kind, n=n, suggested=None)
        if cmd.get("mixed"):
            require(item["set"], "混套同号请先填写球套标识")
            item["quality"] = sorted((set(item["quality"]) - {"clear"}) | {"mixed"})

    def modify(self, item, cmd):
        action = cmd["type"]
        if action in ("removeFrame", "restoreFrame"):
            if action == "removeFrame":
                require(not item["parent"], "此原图已被移除")
                item["parent"] = self.removal(cmd)
            else:
                require(item["parent"], "原图未被移除")
                item["parent"] = None
            return
        if action == "restore":
            require(not item["parent"], "请先恢复整张原图或视频帧")
            require(item["removed"], "当前图尚未移除")
            item["removed"] = None
            return
        if action == "lock":
            item["locked"] = not item.get("locked", False)
            return
        require(not item["parent"] and not item["removed"], "当前图已移除，请先恢复")
        if action == "remove":
            item["removed"] = self.removal(cmd)
            return
        if action == "nonBall":
            require(item.get("local") != "reference", "参考图不能作非球标记")
            item["nonBall"] = not item.get("nonBall")
            item["confirmed"] = {}
            item["review"] = ""
            return
        require(not item.get("nonBall"), "该图已标为非球，请先撤回")
        if action == "classify":
            self.classify(item, cmd)
        elif action == "move":
            target = self.item(valid_id(cmd["target"]))[0]
            require(target and target.get("ball") and active(target), "目标实物不存在或尚未建立")
            _, game, kit = self.context(target)
            require(game == self.context(item)[1], "不能把不同局的图挂到同一实物")
            require(bool(target.get("blind")) == bool(item.get("blind")), "盲标与辅助校正不能混用身份")
            require(target["ball"] != item.get("ball"), "本图已属于该实物")
            item.update(ball=target["ball"], game=game, set=kit, kind=target["kind"], n=target["n"],
                        suggested=target.get("suggested"))
            invalidate(item, "number", "kind")
        elif action == "quality":
            flags = cmd["flags"]
            require(isinstance(flags, list) and set(flags) <= QUALITY and
                    ("clear" not in flags or len(flags) == 1), "画面质量组合不符")
            item["quality"] = sorted(set(flags))
            if "uncertain" in flags:
                invalidate(item, "circle")
            if "unreadable" in flags and item["confirmed"].get("number", {}).get("readable"):
                invalidate(item, "number")
        elif action == "optOut":
            require(type(cmd.get("value")) is bool, "请选择是否排除")
            require(not item.get("local") or cmd["value"], "局部或参考图请先重连干净原件")
            item["optOut"] = cmd["value"]
        elif action == "review":
            item["review"] = text(cmd["reason"])
        elif action == "confirm":
            approval(item, cmd["fields"], cmd, self.item(item["id"])[1]+1)
        elif action == "unconfirm":
            require(set(cmd["fields"]) <= FIELDS, "未知审核项")
            invalidate(item, *cmd["fields"])

    @staticmethod
    def removal(cmd):
        reason = text(cmd["reason"], 40)
        require(reason, "请说明移除原因")
        return dict(reason=reason, note=text(cmd.get("note", "")), operation=cmd["op"])

    def validate(self, changes):
        # Re-check after history replay too. An unrelated later cut may now occupy the original slot.
        current = {o["id"]: o for o in self.all_items()}
        current.update(changes)
        occupied, numbers, assigned, parents = {}, {}, {}, {}
        empty = {o["emptyFrame"] for o in current.values() if o and o.get("emptyFrame")}
        for oid, obj in current.items():
            if not obj or obj.get("emptyFrame"):
                continue
            fid = obj["frame"]
            require(fid not in empty, "该帧已有切图，请先核对整帧影响")
            require(parents.setdefault(fid, bool(obj["parent"])) == bool(obj["parent"]), "整帧的移除状态冲突")
            if not active(obj):
                continue
            ball, n, kind = obj.get("ball"), obj["n"], obj["kind"]
            if not ball:
                continue
            require(occupied.setdefault((fid, ball), oid) == oid, "同一帧已经有该实物球，请改选或拆分身份")
            if n is not None:
                require(numbers.setdefault((ball, "n"), n) == n, "同一实物有不同号码，请另建实物或整球更正")
                others = assigned.setdefault((fid, n), [])
                for other in others:
                    require(obj.get("set") != other.get("set") and
                            ("mixed" in obj["quality"] or "mixed" in other["quality"]),
                            "同帧已标相同号码。若来自另一球套，请用混套选项注明球套")
                others.append(obj)
            if kind != "UNKNOWN":
                require(numbers.setdefault((ball, "kind"), kind) == kind, "同一实物有不同类别，请拆分或整球更正")

    def preview(self, cmd):
        with self.lock:
            require(cmd["epoch"] == self.epoch() and cmd["library"] == self.library_id, "操作基线过期")
            changes = self.changes(cmd)
            self.validate(changes)
            return dict(ids=list(changes), items=list(changes.values()))
