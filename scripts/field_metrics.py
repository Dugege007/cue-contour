"""Count every scheduled target, including missed balls and withdrawals. Never use the answer to match."""
import math
from collections import Counter,defaultdict

from capture_format import require,stats
from field_plan import integer,scalar
from field_sources import MODES


def associate(truth, dots, fraction):
    """Only mutual one-to-one matches within the labelled radius. Never choose by paint or number."""
    edges = {}
    for i,target in enumerate(truth):
        for j,dot in enumerate(dots):
            dx,dy = dot["x"]-target["x"],dot["y"]-target["y"]
            if math.hypot(dx,dy) <= fraction*target["r"] and .45 <= dot["radius"]/target["r"] <= 2.2:
                edges[i,j] = (dx,dy)
    labels,candidates = Counter(i for i,_ in edges),Counter(j for _,j in edges)
    matches = {i:(j,*p) for (i,j),p in edges.items() if labels[i]==1 and candidates[j]==1}
    return matches, set(labels)-matches.keys(), len(dots)-len(candidates), len(candidates)-len(matches)


def line_distance(point, segment):
    (x,y),(u,v) = segment
    a,b = u-x,v-y
    s,t = point["x"]-x,point["y"]-y
    q = max(0,min(1,(a*s+b*t)/max(1e-9,a*a+b*b)))
    return math.hypot(s-a*q,t-b*q)


def ratio(a,b):
    return a/b if b else None


class Numbers:
    def __init__(self):
        self.count = Counter()
        self.states = Counter()
        self.mistakes = Counter()
        self.cohorts = defaultdict(Counter)

    def add(self,truth,choice,default):
        n = truth["n"]
        state = choice["state"] if choice else default
        require(state in ("CONFIRMED","INFERRED","CONFLICT","UNKNOWN","TENTATIVE","MISS","AMBIGUOUS","UNTRACKED"),
                "未知号码状态")
        shown = state in ("CONFIRMED","INFERRED")
        if choice and choice.get("number") is not None:
            require(integer(choice["number"],1,15),"号码值无效")
        if shown:
            require(choice.get("number") is not None,"单一号码缺失")
        if n is None or n == 0:
            code = "cue" if n==0 else "unverified"
            self.count[code] += 1
            self.count[code+"Shown"] += shown
            return
        self.states[state] += 1
        correct = shown and choice["number"]==n
        wrong = shown and not correct
        if wrong:
            self.mistakes[f'{n}->{choice["number"]}'] += 1
        for counts in (self.count,self.cohorts[truth["cohort"]]):
            counts["targets"] += 1
            counts["given"] += shown
            counts["correct"] += correct
            counts["wrong"] += wrong
            counts["wrongConfirmed"] += wrong and state=="CONFIRMED"
            counts["wrongInferred"] += wrong and state=="INFERRED"
            counts["paletteGiven"] += shown and choice.get("source")=="LOCAL_COLOR"

    @staticmethod
    def rates(c):
        return dict(c,targets=c["targets"],given=c["given"],correct=c["correct"],wrong=c["wrong"],
                    abstain=c["targets"]-c["given"],coverage=ratio(c["correct"],c["targets"]),
                    wrongRate=ratio(c["wrong"],c["given"]))

    def report(self):
        return dict(self.rates(self.count), states=dict(self.states),confusions=dict(self.mistakes),
                    cohorts={key:self.rates(c) for key,c in self.cohorts.items()})


class Metrics:
    def __init__(self,phone):
        self.count,self.measures = Counter(),defaultdict(list)
        self.numbers = {k:Numbers() for k in (["diagnostic"] if phone else MODES)}
        self.phone = phone

    def add(self, result):
        self.count.update(result["counts"])
        for name,values in result["measures"].items():
            self.measures[name].extend(values)
        for truth,dot,default in result["observations"]:
            for name,curve in self.numbers.items():
                curve.add(truth,dot.get("status" if self.phone else name),default)
            if "focus" in dot and truth["n"] is not None:
                self.count["knownFocus"] += 1
                self.count["wrongFocus"] += dot["focus"] != truth["n"]

    def report(self):
        n = self.count
        coverage = ratio(n["matched"],n["expected"])
        measurements = {key:stats(values) for key,values in self.measures.items()}
        numbers = {key:v.report() for key,v in self.numbers.items()}
        return {"counts":dict(n),"centerCoverage":coverage,"errors":measurements,"numbers":numbers}


def evaluate(take,points,fraction,profile,phone=False):
    """Identity checks reset for every take. No claim that a gap was continuously visible."""
    last, owners = {},{}
    width = {"STUDY":1260,"HUACAI":1270}.get(profile)
    for frame in take["points"]:
        i = frame["sample"]
        state = points.get(i,{"dots":[],"rails":[],"local":False,"edges":0})
        dots,truth = state["dots"],frame["balls"]
        matches,ambiguous,extras,contested = associate(truth,dots,fraction)
        c = Counter(checks=1,expected=len(truth),matched=len(matches),ambiguous=len(ambiguous),
                    missed=len(truth)-len(matches)-len(ambiguous),noTable=int(not state["edges"]),
                    local=int(state["local"]),noGraphics=int(not state["rails"] and not dots),
                    missingLabelOwner=int(state.get("noLabelId",False)),failed=int(bool(take.get("failure"))))
        if frame["complete"]:
            c.update(fullChecks=1,extra=extras,contestedDots=contested)
        else:
            c.update(partialChecks=1,unjudgedDots=extras+contested)
        errors,observations,mm = defaultdict(list),[],{}
        for idx,item in enumerate(truth):
            key = item["id"]
            if idx not in matches:
                observations.append((item,{},"AMBIGUOUS" if idx in ambiguous else "MISS"))
                continue
            j,dx,dy = matches[idx]
            dot = dots[j]
            observations.append((item,dot,"UNTRACKED"))
            errors["centerPx"].append(math.hypot(dx,dy))
            errors["centerRadii"].append(math.hypot(dx,dy)/item["r"])
            track = dot.get("track")
            if track is not None:
                require(integer(track,1,2**63-1),"跟踪编号无效")
                if track in owners and owners[track]!=key:
                    c["changedTarget"] += 1
                owners[track] = key
                if key in last:
                    before,x,y,previous = last[key]
                    c["trackComparisons"] += 1
                    c["sameTrack"] += track==before
                    if previous+1==i and track==before:
                        errors["residualChangePx"].append(math.hypot(dx-x,dy-y))
                last[key] = (track,dx,dy,i)
            if state["edges"] and not state["local"] and "xMm" in dot:
                x,y = dot["xMm"],dot["yMm"]
                require(scalar(x,-5000,5000) and scalar(y,-5000,5000), "无效的台面坐标")
                mm[key] = (x,y)
                if width and "gapMm" in item:
                    computed = min(x,y,width-x,2540-y)-57.15/2
                    errors["nearestStraightGapMm"].append(abs(computed-item["gapMm"]))
        c["gapTargets"] += sum("gapMm" in row for row in truth)
        for pair in frame.get("pairs",[]):
            a,b = pair["a"],pair["b"]
            c["pairTargets"] += 1
            if a in mm and b in mm:
                errors["pairMm"].append(abs(math.dist(mm[a],mm[b])-pair["mm"]))
        for p in frame.get("nose",[]):
            c["noseTargets"] += 1
            if state["rails"]:
                errors["noseNearestInkPx"].append(min(line_distance(p,line) for line in state["rails"]))
        yield frame,{"counts":c,"measures":errors,"observations":observations}
