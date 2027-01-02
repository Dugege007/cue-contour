import {api, id} from "./session.js";
import {$, node, button, option, input, field, select, modal, toast, run} from "./widgets.js";
import {thumbnail} from "./materials.js";

const kinds={UNKNOWN:"待定",CUE:"母球",BLACK:"黑八",SOLID:"全色",STRIPE:"花色"};
const goals={circle:"位置",kind:"球组",number:"号码"};
const flags={clear:"清晰",occluded:"遮挡",glare:"反光",blur:"模糊",edge:"截边",unreadable:"数字不可读",
    mixed:"混套",uncertain:"轮廓不确定"};
const checks={circle:"okCircle",kind:"okKind",number:"okNumber"};
const tones=["#f7eed5","#e4b333","#2e65bf","#d85136","#8664b7","#ec813c","#319066","#8f424d","#080d12"];
const numbers=[["","号码待定"],...Array.from({length:16},(_,n)=>[String(n),n?n+" 号":"母球"])];
const byNumber=n=>n===null || n===undefined?"UNKNOWN":n===0?"CUE":n===8?"BLACK":n<8?"SOLID":"STRIPE";
const active=o=>!(o.parent||o.removed||o.nonBall);
const known=o=>o.n??o.suggested;
const kind=o=>o.kind==="UNKNOWN"?byNumber(known(o)):o.kind;
const caption=o=>{
    const n=known(o);
    return (n==null?kinds[kind(o)]:n===0?"母球":n+" 号")+(o.n==null && o.suggested!=null?" · 建议":"");
};
const diff=o=>{
    if (!o.circle || !o.proposal?.circle) return 0;
    const [x,y,r]=o.circle,[u,v,t]=o.proposal.circle;
    return Math.max(Math.hypot(x-u,y-v),Math.abs(r-t));
};
const state=o=>o.parent?"整帧已移除":o.removed?"已移除":o.nonBall?"已标非球":o.review?"待复核":
    Object.keys(o.confirmed).length?"已核对":"待确认";
const locked=o=>o?.locked||o?.removed||o?.parent||o?.nonBall;
const showKey=o=>o.ball?"实体 "+o.ball.slice(0,5).toUpperCase():"未关联实物";
const labels={"remove":"移除切图","restore":"恢复切图","removeFrame":"移除整帧","restoreFrame":"恢复整帧",
    "move":"改挂实物","classify":"更正归属","confirm":"确认","quality":"画面质量","optOut":"调整用途",
    "review":"复核标记","nonBall":"非球标记","lock":"调整锁定","unconfirm":"撤回确认"};

function fill(el, entries) {
    el.replaceChildren();
    for (const [k,name] of entries) el.add(new Option(name,k));
}
function check(text,box) {
    const l=node("label","","check");l.append(box,node("span",text));return l;
}
function matchGroup(o,group) {
    if (!group || group==="all") return true;
    if (group.startsWith("n:")) return known(o)===Number(group.slice(2));
    if (group.startsWith("b:")) return o.ball===group.slice(2);
    if (group.startsWith("f:")) return o.frame===group.slice(2);
    return group===kind(o);
}
function matchFilter(o,f,goal) {
    if (f==="removed") return o.removed || o.parent;
    if (f==="nonBall") return o.nonBall && !(o.removed || o.parent);
    if (!active(o)) return false;
    if (f==="pending") return !o.confirmed[goal];
    if (f==="done") return !!o.confirmed[goal];
    if (f==="changed") return diff(o)>=2;
    if (f==="occluded") return o.quality.includes("occluded");
    if (f==="manual") return !o.proposal;
    if (f==="review") return o.review;
    if (f==="optOut") return o.optOut;
    return true;
}
const config=(n)=>({group:n.group||"all",filter:n.filter||"all",goal:n.goal||"circle",sort:n.sort||"time"});

export class ReviewPanel {
    constructor(editor) {
        this.e=editor;
        this.s=editor.s;
        this.marked=new Set();
        this.bind();
    }
    get item() {return this.e.current;}
    get nav() {return this.e.nav;}
    get plan() {return this.s.plan;}
    get cfg() {return config(this.nav);}
    get isSample() {return !!(this.item?.frame&&!this.item?.candidate);}
    get focused() {return this.nav.mode==="focus" && (this.isSample||this.item?.hidden);}
    get scene() {return this.e.materials.group?.id;}
    get index() {
        if (this._list?.epoch===this.s.epoch && this._list?.lib===this.s.library) return this._list;
        const parts=new Map(),all=[], ids=new Map();
        for (const p of this.plan.parts) {
            if (!parts.has(p.source)) parts.set(p.source,[]);
            parts.get(p.source).push(p);
        }
        for (const o of this.s.items.values()) {
            if (!o.frame || o.hidden) continue;
            const [src,index]=o.frame.split("."),sample=Number(index);
            const part=parts.get(src)?.find(p=>sample>=p.start&&sample<p.end);
            if (!part) continue;
            const frame=this.s.frames.get(o.frame);
            const start=this.s.frames.get(src+"."+part.start);
            const ms=part.begin?Date.parse(part.begin):0;
            const at=ms+(frame?.pts!=null?(frame.pts-(part.startPts??start?.pts??frame.pts))/1000:0);
            ids.set(o.id,{scene:part.scene,at:ms===0?Number.MAX_SAFE_INTEGER:at,src,sample});
            all.push(o);
        }
        all.sort((a,b)=>{
            const x=ids.get(a.id),y=ids.get(b.id);
            return x.at-y.at||x.src.localeCompare(y.src)||x.sample-y.sample;
        });
        this._list={all,ids,epoch:this.s.epoch,lib:this.s.library};
        return this._list;
    }
    inScene(scene=this.scene) {
        const {all,ids}=this.index;
        return all.filter(o=>ids.get(o.id).scene===scene);
    }
    first(scene) {return this.inScene(scene).find(o=>active(o)&&!o.confirmed[this.cfg.goal])||
        this.inScene(scene).find(active)||this.inScene(scene)[0];}
    queue(cfg=this.cfg, list=this.inScene()) {
        const row=list.filter(o=>matchGroup(o,cfg.group)&&matchFilter(o,cfg.filter,cfg.goal));
        if (cfg.sort==="reverse") row.reverse();
        if (cfg.sort==="delta") row.sort((a,b)=>diff(b)-diff(a));
        if (cfg.filter==="conflict") return row.filter(o=>known(o)!=null && list.some(t=>t.id!==o.id && active(t)
            && ((t.frame===o.frame && known(t)===known(o))||(o.ball&&t.ball===o.ball&&known(t)!=null&&known(t)!==known(o)))));
        return row;
    }
    get selected() {
        return Array.from(this.marked).filter(k=>this.s.items.has(k)&&this.index.ids.get(k)?.scene===this.scene);
    }
    async filter(patch, retain=false) {
        const cfg={...this.cfg,...patch};
        let row=this.queue(cfg);
        if (!row.length && (patch.group || patch.goal) && ["pending","done","review"].includes(cfg.filter)) {
            cfg.filter="all";row=this.queue(cfg);
        }
        if (!row.length) {this.render();throw Error("当前范围没有匹配的切图");}
        const current=retain && row.find(o=>o.id===this.nav.item);
        const next=current||row[0];
        this.marked.clear();
        await this.e.go({...cfg,item:next.id,frame:next.frame,mode:"focus"});
    }
    async select(o) {
        if (this.waiting) return;
        await this.e.go({...this.cfg,frame:o.frame,item:o.id,mode:"focus"});
    }
    mark(o) {
        if (this.marked.has(o.id)) this.marked.delete(o.id);
        else this.marked.add(o.id);
        this.filmKey=null;
        this.render();
    }
    rowName(o) {
        const f=this.s.frames.get(o.frame), pre=o.confirmed[this.cfg.goal]?"✓ ":o.review?"? ":"";
        const src=this.e.materials.source(f.source);
        return pre+(src.count>1?"第 "+f.sample+" 帧":src.name);
    }

    chooseGroup(group,filter="all") {return this.filter({group,filter});}
    createGroups() {
        const {goal,group,filter}=this.cfg;
        const key=[this.scene,this.s.epoch,goal,group,filter,this.nav.mode].join("|");
        if (key===this.groupKey) return;
        this.groupKey=key;
        const list=this.inScene(), valid=list.filter(active), verified=valid.filter(o=>o.confirmed[goal]);
        $("progress").max=valid.length||1;
        $("progress").value=verified.length;
        $("progress").title=goals[goal]+"已核 "+verified.length+" / "+valid.length;
        const nodes=[];
        const row=(value,text,subset,tone,stripe=false,indent=false)=>{
            const count=subset.filter(o=>o.confirmed[goal]).length;
            const b=option(text,count+" / "+subset.length,group===value && !["removed","nonBall"].includes(filter),
                ()=>this.chooseGroup(value));
            if (tone) {
                const dot=node("i","",stripe?"stripe":"");
                dot.style.setProperty("--tone",tone);b.prepend(dot);
            }
            if (indent) b.classList.add("indent");
            if (!subset.length) b.disabled=true;
            nodes.push(b);
        };
        row("all","全部",valid);
        for (const [k,label,color] of [["CUE","母球",0],["BLACK","黑八",8],["SOLID","全色 1–7",5],
            ["STRIPE","花色 9–15",2],["UNKNOWN","待定"]]) {
            const sub=valid.filter(o=>kind(o)===k);
            row(k,label,sub,tones[color],k==="STRIPE");
            if (k==="SOLID" || k==="STRIPE") {
                const ns=[...new Set(sub.map(known).filter(n=>n!=null))].sort((a,b)=>a-b);
                for (const n of ns) {
                    const m=sub.filter(o=>known(o)===n);
                    const hint=m.some(o=>o.n==null)?" · 建议":"";
                    row("n:"+n,n+" 号"+hint,m,tones[n>8?n-8:n],n>8,true);
                }
            }
        }
        for (const [value,text] of [["review","待复核"],["removed","已移除"],["nonBall","非球"]]) {
            const count=list.filter(o=>matchFilter(o,value,goal)).length;
            const b=option(text,String(count),filter===value,()=>this.chooseGroup("all",value));
            if (value==="review") b.classList.add("divider");
            b.disabled=!count;
            nodes.push(b);
        }
        const scroll=$("left").scrollTop;
        $("groups").replaceChildren(...nodes);
        $("left").scrollTop=scroll;
    }

    film() {
        const queue=this.queue(), i=queue.findIndex(o=>o.id===this.nav.item), selected=this.selected;
        const group=this.cfg.group;
        const title=group.startsWith("b:")?"本球":group.startsWith("f:")?"本帧":
            group.startsWith("n:")?group.slice(2)+" 号":kinds[group]||"切图";
        const position=i>=0?(i+1)+" / "+queue.length:queue.length?"另有 "+queue.length+" 张":"本组已处理完";
        $("stripTitle").textContent=title+" · "+position+(selected.length?"　已选 "+selected.length:"");
        $("prev").disabled=i<1;
        $("next").disabled=i===queue.length-1;
        const from=Math.max(0,Math.min(i-6,queue.length-13)), visible=queue.slice(from,from+13);
        const k=this.nav.item+"|"+this.cfg.goal+"|"+visible.map(o=>o.id+"."+o.rev).join();
        const strip=$("thumbs");
        if (this.filmKey===k && strip.dataset.key===k) return;
        this.filmKey=strip.dataset.key=k;
        const nodes=[];
        for (const o of visible) {
            const b=button("",event=>event.shiftKey?this.mark(o):this.select(o));
            const img=node("img");img.alt="";img.dataset.rev=o.rev;
            b.classList.toggle("selected",o.id===this.nav.item);
            b.classList.toggle("marked",this.marked.has(o.id));
            b.classList.toggle("done",!!o.confirmed[this.cfg.goal]);
            const label=this.rowName(o);
            b.append(img,node("span",label));
            b.title=caption(o)+" · "+label+" · "+state(o)+"　Shift + 点击多选";
            nodes.push(b);
            thumbnail(img,o.frame,o.id);
        }
        if (!nodes.length) nodes.push(node("p","这一组已审完，可选择其他球组或切回全部状态。"));
        strip.replaceChildren(...nodes);
        const cur=strip.querySelector(".selected");
        if (cur) strip.scrollLeft=cur.offsetLeft-strip.offsetLeft-strip.clientWidth/2+cur.clientWidth/2;
    }

    overview() {
        const row=this.queue(), grid=node("div","","grid");
        const note=node("p","点图跳转。按住 Shift 点图可多选，改组、移除或排除时会列出范围。");
        const watch=new IntersectionObserver(events=>{
            for (const entry of events) {
                if (!entry.isIntersecting) continue;
                const img=entry.target, o=this.s.items.get(img.dataset.id);
                if (o) thumbnail(img,o.frame,o.id);
                watch.unobserve(img);
            }
        });
        for (const o of row) {
            const img=node("img");img.alt="";img.dataset.id=o.id;img.dataset.rev=o.rev;
            const b=button("",async event=>{
                if (event.shiftKey) {
                    this.mark(o);
                    b.classList.toggle("marked",this.marked.has(o.id));
                    note.textContent="已选 "+this.selected.length+" 张。执行批量操作时包含当前图。";
                } else {await this.select(o);$("modal").close();}
            });
            b.append(img,node("span",caption(o)),node("small",this.rowName(o)));
            b.classList.toggle("selected",o.id===this.nav.item);
            b.classList.toggle("marked",this.marked.has(o.id));
            grid.append(b);
            watch.observe(img);
        }
        modal("切图总览 · "+row.length+" 张",[note,grid],[["清除多选",()=>{
            this.marked.clear();this.filmKey=null;this.render();
        }],["返回"]]);
        $("modal").addEventListener("close",()=>watch.disconnect(),{once:true});
    }

    async apply(args, advance=false) {
        if (this.waiting || !this.e.writable() || !this.isSample || this.e.changing) return false;
        this.waiting=true;
        const key=this.item.id, original={...this.nav}, row=this.queue(), index=row.findIndex(o=>o.id===key);
        try {
            await this.e.before();
            if (key!==this.item?.id) return false;
            const saved=await this.s.send({...args,item:key},original);
            if (!saved) throw Error(this.s.lastRejection||this.s.stalled||"修改未能保存");
            this.marked.clear();
            this.filmKey=null;
            const current=this.s.items.get(key);
            if (this.focused && (advance || !this.queue().some(o=>o.id===key))) {
                const still=new Set(this.queue().map(o=>o.id));
                const after=index>=0 && row.slice(index+1).find(o=>still.has(o.id));
                // Removing the last view must keep a usable selection. A confirmation
                // that stays in the queue should instead stop on that same view.
                const back=!still.has(key) && row.slice(0,Math.max(index,0)).reverse().find(o=>still.has(o.id));
                const next=after||back;
                if (next) {
                    await this.e.go({...original,item:next.id,frame:next.frame});
                    this.previous={nav:original,revision:current.rev};
                    $("returnBar").hidden=false;
                    $("returnNote").textContent="上张已"+labels[args.type];
                    if (!after) toast("已到本组末尾，回到前一张。");
                } else {
                    toast(still.size?"已到本组最后一张，可回看前面的切图。":"本组已处理完，请选择下一组。");
                }
            }
            if (args.type==="confirm") this.s.report("已保存核对结果");
            return true;
        } finally {
            this.waiting=false;
            this.e.render();
        }
    }
    async back(undo) {
        const last=this.previous;
        if (!last || this.waiting) return;
        await this.e.before();
        if (undo) {
            const o=this.s.items.get(last.nav.item);
            if (o?.rev!==last.revision || !o.undo) throw Error("该图已有新操作，请先回看");
            if (!await this.s.send({type:"undo",item:o.id},last.nav)) throw Error(this.s.lastRejection||"未撤回");
        }
        this.clearBack();
        await this.e.go({...last.nav,filter:undo?last.nav.filter:"all",group:undo?last.nav.group:"all"});
    }
    clearBack() {this.previous=null;$("returnBar").hidden=true;}

    targets() {
        const selected=[...new Set([this.item.id,...this.selected])];
        return selected.length>1?{scope:"selection",selected}:{scope:"one"};
    }
    async preview(args,advance=false) {
        const key=this.item.id;
        await this.e.before();
        const epoch=this.s.epoch;
        // Reuse the operation ID so an entity created here keeps its previewed identity.
        const proposed={...args,op:id()};
        const result=await api("preview",{command:{...proposed,item:key,library:this.s.library,epoch}});
        const list=result.items;
        const lines=list.map(o=>{
            const prior=this.s.items.get(o.id);
            const text=args.type==="move"||args.type==="classify"?
                caption(prior)+" → "+caption(o)+"　"+showKey(prior)+" → "+showKey(o):state(prior)+" → "+state(o);
            return this.rowName(prior)+"　"+text;
        });
        const reset=list.filter(o=>Object.keys(o.confirmed).length<Object.keys(this.s.items.get(o.id).confirmed).length);
        const parts=[node("div","将修改 "+list.length+" 张 · 锁定 0 张 · "+reset.length+" 张需重新核对","pill"),
            lines.join("\n")];
        if (args.type==="removeFrame") parts.push("该帧所有切图将一起移除，可以恢复。原片及其他帧不受影响。");
        if (args.scope==="entity") parts.push("更正当前实物的全部有效视角。更正不会自动确认号码。");
        modal("确认"+labels[args.type],parts,[["取消"],["确认修改 "+list.length+" 张",async()=>{
            if (this.s.epoch!==epoch || this.item?.id!==key) throw Error("当前图已改变，请重新预览");
            return this.apply(proposed,advance);
        }]]);
        return false;
    }

    async assign(k,n) {
        const o=this.item;
        if (!this.isSample || locked(o)) return;
        if (o.kind===k && o.n===n && o.suggested==null && !this.selected.length) return;
        const change={type:"classify",...this.targets(),kind:k,n};
        const other=this.index.all.filter(x=>active(x)&&o.ball&&o.ball===x.ball&&x.id!==o.id);
        const different=(n!=null&&known(o)!=null&&n!==known(o)) ||
            (k!=="UNKNOWN"&&kind(o)!=="UNKNOWN"&&k!==kind(o));
        if (this.selected.length || (other.length && different)) {
            this.render();
            return this.classify(k,n);
        }
        return this.apply(change);
    }
    classify(k=this.item.kind,n=this.item.n,whole=false) {
        const o=this.item, target=this.targets();
        const classes=select(Object.entries(kinds),k);
        const num=select(numbers,n??"");
        const kit=input("text",o.set||"");
        const mixed=input("checkbox",o.quality.includes("mixed"));
        const scopes=[["one","仅当前图 · 保留实物"],["new","仅当前图 · 拆为新实物"]];
        if (o.ball) scopes.push(["entity","本局这颗实物的所有有效图"]);
        if (target.selected) scopes.push(["selection","所选 "+target.selected.length+" 张 · 仅改标签"]);
        const scope=select(scopes,whole&&o.ball?"entity":target.selected?"selection":o.ball?"new":"one");
        num.onchange=()=>{if(num.value!=="") classes.value=byNumber(Number(num.value));};
        classes.onchange=()=>{if (byNumber(Number(num.value))!==classes.value) num.value="";};
        modal("更正类别和号码",[
            "当前为 "+caption(o)+"，"+showKey(o)+"。仅纠正所属球时，也可以使用「移到其他球」。",
            field("修改范围",scope),field("球组",classes),field("号码",num),
            check("混套同号 · 区分实物",mixed),field("新实物球套",kit)
        ],[["取消"],["核对变动范围",()=>{
            const args={type:"classify",kind:classes.value,n:num.value===""?null:Number(num.value),
                scope:scope.value==="new"?"one":scope.value,newBall:scope.value==="new",set:kit.value,mixed:mixed.checked};
            if (scope.value==="selection") args.selected=target.selected;
            return this.preview(args);
        }]]);
    }

    move() {
        const o=this.item, target=this.targets();
        const entities=new Map();
        for (const x of this.inScene()) {
            if (!active(x) || !x.ball || o.ball===x.ball || !!o.blind!==!!x.blind) continue;
            const cur=entities.get(x.ball);
            if (!cur || (x.n!=null && cur.n==null)) entities.set(x.ball,x);
        }
        const all=Array.from(entities.values()).sort((a,b)=>(known(a)??99)-(known(b)??99));
        const pick=select([["","新建一个待定实物"],...all.map(t=>[t.id,
            [caption(t),showKey(t),t.set].filter(Boolean).join(" · ")])]);
        const pair=node("div","","grid"), before=node("img"),after=node("img");
        pair.append(before,after);
        thumbnail(before,o.frame,o.id);
        pick.onchange=()=>{
            const dest=this.s.items.get(pick.value);
            after.hidden=!dest;
            if (dest) thumbnail(after,dest.frame,dest.id);
        };
        pick.onchange();
        const kit=input("text",o.set||"");
        modal("移到其他球",[
            "当前 "+caption(o)+" · "+showKey(o)+"。将改挂 "+(target.selected?.length||1)+" 张，不改变原图坐标。",
            field("目标实物",pick),pair,field("新实物球套",kit)
        ],[["取消"],["核对变动范围",()=>{
            if (!pick.value && target.selected) throw Error("批量关联请指定已有目标实物");
            if (!pick.value) return this.preview({type:"classify",kind:"UNKNOWN",n:null,newBall:true,set:kit.value});
            return this.preview({type:"move",...target,target:pick.value});
        }]]);
    }

    excludedFrames() {
        const result=new Map();
        for (const o of this.s.items.values()) {
            if (o.parent) result.set(o.frame||o.emptyFrame,o);
        }
        return result;
    }

    listExcluded() {
        const links=node("div","","batch");
        for (const [fid,o] of this.excludedFrames()) {
            const f=this.s.frames.get(fid),src=this.e.materials.source(f.source);
            const label=src.name+(src.count>1?" · 第 "+f.sample+" 帧":"")+" · "+o.parent.reason;
            links.append(button(label,async()=>{
                await this.e.go({frame:fid,item:o.id,mode:"full",filter:"removed"});
                $("modal").close();
            }));
        }
        modal("已移除原图",["选择一张原图核对，恢复整帧会保留先前单独移除的切图。",links],[["返回"]]);
    }

    async excludeFrame() {
        const e=this.e;
        if (!e.ready() || !e.writable() || this.waiting) return;
        const frame=e.frame.id, sample=this.index.all.find(o=>o.frame===frame);
        if (sample) {
            if (!this.isSample) await e.jump(sample,"full");
            return this.remove(true);
        }
        const item="frame_"+frame.replace(".","_"), restore=!!e.frameExcluded;
        const reason=select(["模糊","重复","切错","其他"].map(x=>[x,x]));
        const note=input("text","");
        const detail=restore?["恢复后可以重新选球。"]:["本帧没有切图。只移出标注范围，保留原件和候选。",
            field("原因",reason),field("备注",note)];
        modal(restore?"恢复原图":"移除整张照片 / 这一帧",detail,[["取消"],[restore?"恢复原图":"确认移除",async()=>{
            await e.before();
            if (e.frame?.id!==frame) throw Error("所选帧已变，请再次核对");
            const nav={frame,item,mode:"full"};
            e.setAdding(false);
            const ok=await this.s.send({type:"excludeEmpty",item,frame,restore,reason:reason.value,note:note.value},nav);
            if (!ok) throw Error(this.s.lastRejection||this.s.stalled||"未能保存");
            await e.go(nav);
        }]]);
    }

    remove(parent=false) {
        const o=this.item;
        if (o.parent || (o.removed && !parent)) return this.preview({type:o.parent?"restoreFrame":"restore"});
        if (o.nonBall && !parent) return this.preview({type:"nonBall"});
        const reason=select(["模糊","重复","切错","其他"].map(x=>[x,x]));
        const note=input("text","");
        const target=parent?{}:this.targets();
        const count=parent?this.index.all.filter(x=>x.frame===o.frame).length:target.selected?.length||1;
        modal(parent?"移除整张照片 / 这一帧":"移除切图",[
            "本次影响 "+count+" 张切图。原件保留，可从「已移除」恢复。普通移除不会标成非球。",
            field("原因",reason),field("备注",note)
        ],[["取消"],[count===1&&!parent?"移除此图":"预览影响",()=>{
            const args={type:parent?"removeFrame":"remove",reason:reason.value,note:note.value,...target};
            return count===1&&!parent?this.apply(args,true):this.preview(args,true);
        }]]);
    }

    manage() {
        const o=this.item;
        const controls=node("div","","batch");
        const action=(name,fn,disabled=false)=>{
            const b=button(name,fn);
            b.disabled=!!disabled;
            controls.append(b);
        };
        const close=fn=>async()=>{if (await fn()) $("modal").close();};
        const excluded=o.removed||o.parent||o.nonBall;
        action(o.locked?"解锁当前图":"锁定当前图",close(()=>this.apply({type:"lock"})));
        action("更正类别或号码",()=>this.classify(),locked(o));
        action(o.review?"清除待复核":"标为待复核",()=>{
            if (o.review) return close(()=>this.apply({type:"review",reason:""}))();
            const reason=input("text","轮廓或身份需核对");
            modal("留待复核",[field("原因",reason)],[["取消"],["标记并下一张",()=>{
                if (!reason.value.trim()) throw Error("请说明需要复核的原因");
                return this.apply({type:"review",reason:reason.value},true);
            }]]);
        },locked(o));
        action(o.optOut?"取消排除训练":"不用于训练",()=>this.preview({type:"optOut",value:!o.optOut,...this.targets()}),
            excluded||o.local||o.locked);
        action(o.nonBall?"撤回非球标记":"标为非球",()=>this.preview({type:"nonBall"},!o.nonBall),o.parent||o.removed||o.locked||o.local==="reference");
        action(o.parent?"恢复整张原图 / 帧":"移除整张原图 / 帧",()=>this.remove(true),o.locked);
        action("撤回选中的确认",()=>this.preview({type:"unconfirm",fields:this.fields()}),
            locked(o)||!Object.keys(o.confirmed).length);
        action("清空多选",()=>{this.marked.clear();this.filmKey=null;this.render();$("modal").close();},!this.marked.size);
        const details=[showKey(o),o.game&&("局次 "+o.game.slice(0,12)),o.set&&("球套 "+o.set),"修订 "+o.rev,
            o.proposal?.origin||"手动",o.review,o.removed?.reason,o.parent?.reason].filter(Boolean);
        modal("审图操作",[node("p",details.join(" · ")),controls],[["返回"]]);
    }

    fields() {return Object.keys(checks).filter(k=>$(checks[k]).checked);}
    async confirm() {
        if (!this.isSample || locked(this.item) || this.waiting || !this.e.ready() || this.item.local==="reference") return;
        const fields=this.fields();
        if (!fields.length) throw Error("请勾选需要确认的项目");
        const now=performance.now();
        if (now-(this.lastConfirm||-Infinity)<380) return;
        this.lastConfirm=now;
        const payload={type:"confirm",fields};
        if (fields.includes("number")) Object.assign(payload,{evidence:$("basis").value,note:$("note").value});
        if (await this.apply(payload,true)) this.lastConfirm=performance.now();
    }

    async quality(key) {
        const flags=new Set(this.item.quality);
        if (flags.has(key)) flags.delete(key);
        else {
            if (key==="clear") flags.clear();
            else flags.delete("clear");
            flags.add(key);
        }
        return this.apply({type:"quality",flags:[...flags]});
    }

    bind() {
        const click=(key,fn)=>$(key).onclick=run(fn);
        fill($("kind"),Object.entries(kinds));
        fill($("number"),numbers);
        for (const [k,v] of Object.entries(flags)) {
            const b=button(v,()=>this.quality(k));
            b.dataset.flag=k;$("quality").append(b);
        }
        click("confirm",()=>this.confirm());
        click("remove",()=>this.remove());
        click("excludeFrame",()=>this.excludeFrame());
        click("excludedFrames",()=>this.listExcluded());
        click("manage",()=>this.manage());
        click("move",()=>this.move());
        click("entity",()=>this.classify(this.item.kind,this.item.n,true));
        click("same",()=>this.filter({group:"b:"+this.item.ball,filter:"all"},true));
        click("frameCuts",()=>this.filter({group:"f:"+this.item.frame,filter:"all"},true));
        click("moreCuts",()=>this.overview());
        click("allCuts",()=>this.filter({group:"all",filter:"all"},true));
        click("skip",()=>this.e.step(1));
        click("backTo",()=>this.back(false));
        click("undoLast",()=>this.back(true));
        click("dropReturn",()=>this.clearBack());
        click("adopt",()=>this.assign(byNumber(this.item.suggested),this.item.suggested));
        click("lastCircle",()=>this.e.edit([...this.item.lastCircle]));
        $("okNumber").onchange=()=>{$("evidence").hidden=!$("okNumber").checked;};
        for (const key of ["goal","filter","sort"]) $(key).onchange=run(async e=>{
            const patch={[key]:e.target.value};
            if (["removed","nonBall"].includes(patch.filter)) patch.group="all";
            try {await this.filter(patch,true);}
            finally {
                if (key==="goal") {
                    for(const [k,v] of Object.entries(checks)) $(v).checked=k===this.cfg.goal;
                    $("evidence").hidden=this.cfg.goal!=="number";
                }
                this.render();
            }
        });
        $("kind").onchange=run(async e=>{
            const k=e.target.value;
            let n=this.item.n;
            if (byNumber(n)!==k) n=null;
            await this.assign(k,n??null);
        });
        $("number").onchange=run(async e=>{
            const n=e.target.value===""?null:Number(e.target.value);
            await this.assign(n==null?this.item.kind:byNumber(n),n);
        });
    }
    render() {
        if (!this.plan) return;
        const e=this.e,o=this.item;
        const some=this.index.all.length>0;
        $("browse").hidden=!some;
        $("review").hidden=!this.isSample;
        $("sourcePanel").hidden=this.focused;
        $("found").hidden=this.focused;
        const excluded=this.excludedFrames();
        const removed=excluded.has(e.frame?.id);
        $("excludeFrame").hidden=!e.frame;
        $("excludeFrame").textContent=(removed?"恢复":"移除")+(e.source?.mode==="video"?"这一帧":"原图");
        $("excludedFrames").hidden=!excluded.size;
        $("excludedFrames").textContent="已移除原图 "+excluded.size;
        if (removed) {
            for (const k of ["add","numeric","manual","suggest","cutMany"]) $(k).disabled=true;
        }
        $("sort").hidden=$("moreCuts").hidden=!this.focused;
        $("right").classList.toggle("compact",this.isSample);
        $("guide").hidden=this.isSample;
        $("reviewNotice").hidden=true;
        $("timeline").hidden=this.focused||this.e.source?.mode!=="video";
        $("suggest").hidden=$("cutMany").hidden=this.focused;
        if (this.focused) {
            this.film();
            $("filename").textContent=this.rowName(o.frame?o:{frame:e.frame.id,confirmed:{}})+" · "+(this.e.source?.name||"");
        }
        if (some) this.createGroups();
        for (const k of ["goal","filter","sort"]) $(k).value=this.cfg[k];
        const newItem=this.lastId!==o?.id;
        if (newItem) {
            $("basis").value="";$("note").value="";
            this.lastId=o?.id;
            this.clearBack();
            if (this.lastScene!==this.scene) {
                this.marked.clear();this.lastScene=this.scene;
            }
            if (this.cfg.goal!==this.lastGoal) {
                for (const [name,c] of Object.entries(checks)) $(c).checked=name===this.cfg.goal;
                this.lastGoal=this.cfg.goal;
            }
        }
        if (!this.isSample) return;
        const readonly=!e.writable()||this.waiting, disabled=!!(readonly||locked(o));
        if (disabled) {
            for (const k of ["cx","cy","diameter","reset","crop","manual"]) $(k).disabled=true;
        }
        $("lastCircle").hidden=disabled||!o.lastCircle||!!o.confirmed.circle;
        $("number").value=o.n??"";
        $("kind").value=o.kind;
        $("identity").textContent=showKey(o)+(o.set?" · "+o.set:"")+(o.blind?" · 盲标":"");
        $("identity").title=$("identity").textContent;
        $("adopt").hidden=o.suggested==null || o.n!=null;
        $("adopt").textContent=o.suggested==null?"":o.suggested===0?"采用建议 · 母球":"采用建议 · "+o.suggested+" 号";
        $("same").disabled=!o.ball||!active(o);
        $("entity").disabled=!o.ball||disabled;
        for (const k of ["kind","number","move","adopt","okCircle","okKind","okNumber","basis","note"]) $(k).disabled=disabled;
        $("evidence").hidden=!$("okNumber").checked;
        $("manage").disabled=readonly;
        $("remove").disabled=readonly||!!o.locked;
        $("remove").textContent=o.parent?"恢复整帧":o.removed?"恢复此图":o.nonBall?"撤回非球":"移除此图";
        $("skip").disabled=$("next").disabled||this.waiting;
        $("confirm").disabled=disabled||o.local==="reference"||!o.circle;
        for (const b of $("quality").children) {
            b.disabled=disabled;
            b.classList.toggle("selected",o.quality.includes(b.dataset.flag));
            b.setAttribute("aria-pressed",String(o.quality.includes(b.dataset.flag)));
        }
        $("verdict").textContent=state(o);
        $("verdict").classList.toggle("good",state(o)==="已核对");
        $("verified").textContent=Object.entries(goals).map(([k,v])=>(o.confirmed[k]?"✓ ":"· ")+v).join("　");
        const notice=[o.locked?"已锁定":null,o.review,o.parent?.reason,o.removed?.reason,o.optOut?"不用于训练":null,
            o.local==="reference"?"仅供参考 · 请重连干净原图":o.local?"局部坐标":null].filter(Boolean);
        $("reviewNotice").hidden=!notice.length;
        $("reviewNotice").textContent=notice.join(" · ");
        $("autoTip").textContent="切图和关闭自动保存 · "+Object.keys(o.confirmed).length+" / 3 项已核";
    }
}
