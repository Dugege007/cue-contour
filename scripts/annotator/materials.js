import {$, node, button, select, option, input, field, numeric, modal, run, toast} from "./widgets.js";
import {api, id} from "./session.js";
import {bounds} from "./canvas.js";

const clock = time => time?.slice(11,16) || "";
const local = src => src.mode==="cropLocal" || src.mode==="reference";
const station = (p,sample) => sample>=p.start && sample<p.end;
const readers = new Map(),cached = new Map();

export function thumbnail(el, frame, item=null) {
    const request=JSON.stringify({frame,item,rev:el.dataset.rev});
    el.dataset.src=request;
    const pending=cached.has(request)?Promise.resolve(cached.get(request)):
        (readers.get(request) || api("image",{frame,item,thumb:true}));
    readers.set(request,pending);
    pending.then(blob=>{
        if (cached.size>=160) cached.delete(cached.keys().next().value);
        cached.set(request,blob);
        if (el.dataset.src!==request || !el.isConnected) return;
        const url=URL.createObjectURL(blob);
        el.onload=el.onerror=()=>URL.revokeObjectURL(url);
        el.src=url;
    }).catch(e=>{
        el.title=e.message;
        el.alt="原图待核";
    }).finally(()=>readers.delete(request));
}
export function preview(o, image, width=172, height=118) {
    const el=node("canvas");
    el.width=width;el.height=height;
    const ctx=el.getContext("2d");
    const [l,t,r,b]=o.circle?bounds(o):[0,0,image.width,image.height];
    const scale=Math.min(width/(r-l),height/(b-t)), w=(r-l)*scale, h=(b-t)*scale;
    ctx.drawImage(image,l,t,r-l,b-t,(width-w)/2,(height-h)/2,w,h);
    return el;
}
function checkLabel(text, box, cls="check") {
    const l=node("label","",cls);
    l.append(box,node("span",text));return l;
}
function sceneSpan(plan,key) {
    const dates=plan.parts.filter(p=>p.scene===key && p.begin);
    const starts=dates.map(p=>p.begin).sort(), ends=dates.map(p=>p.finish).sort();
    return [starts[0],ends.at(-1)];
}
function breakdown(plan) {
    return Object.values(plan.groups).map(g=>{
        const [a,b]=sceneSpan(plan,g.id);
        return (a?a.slice(0,10)+"  "+clock(a)+"–"+clock(b):"时间待核")+"　"+g.name+(g.manual?" · 手动":"");
    }).join("\n");
}

export class Materials {
    constructor(editor) {
        this.e=editor;
        this.s=editor.s;
        const on=(key,fn)=>$(key).onclick=run(fn);
        on("gallery",()=>this.gallery());
        on("organize",()=>this.organize());
        on("backFrame",()=>this.seek(this.e.frame.sample-1));
        on("forwardFrame",()=>this.seek(this.e.frame.sample+1));
        on("suggest",()=>this.suggest());
        on("cutMany",()=>this.cuts());
        on("crop",()=>this.crop());
        on("replace",()=>this.replace());
        $("sample").onchange=run(()=>this.seek(numeric($("sample"))));
        $("sample").onkeydown=e=>{if (e.key==="Enter") e.target.blur();};
        $("seek").oninput=e=>{$("sample").value=e.target.value;};
        $("seek").onchange=run(e=>this.seek(Number(e.target.value)));
    }
    get plan() {return this.s.plan;}
    get part() {
        const f=this.e.frame;
        return f && this.plan.parts.find(p=>p.source===f.source && station(p,f.sample));
    }
    get group() {return this.plan.groups[this.part?.scene];}
    get members() {
        return this.plan.parts.filter(p=>p.scene===this.group?.id).sort((a,b)=>
            (a.begin||"~").localeCompare(b.begin||"~")||a.source.localeCompare(b.source)||a.start-b.start);
    }
    source(id) {return this.s.sources.find(s=>s.id===id);}
    label(p) {
        const src=this.source(p.source);
        return src.name+(src.mode==="video"?" · "+p.start+"–"+(p.end-1):"");
    }
    async openPart(p, reviewing=false) {
        const o=this.e.review?.first(p.scene);
        if (o && reviewing) return this.e.go({frame:o.frame,item:o.id,mode:"focus",filter:o.parent||o.removed?"removed":
            o.nonBall?"nonBall":o.confirmed[this.e.review.cfg.goal]?"all":"pending",goal:this.e.review.cfg.goal});
        const item=[...this.s.items.values()].find(o=>o.frame===p.source+"."+p.start && !o.parent && !o.removed && !o.nonBall);
        await this.e.go({frame:p.source+"."+p.start,mode:item?"focus":"full",item:item?.id||""});
    }
    async seek(n) {
        const src=this.e.source;
        if (!src || !Number.isInteger(n) || n<0 || n>=src.count) {
            $("sample").value=this.e.frame?.sample;
            throw Error("请输入有效的零起始帧号");
        }
        return this.e.go({frame:src.id+"."+n,mode:"full"});
    }

    async choose() {
        await this.e.before();
        const mode=select([["photo","照片 / 录像 / 报告或计划"],["cropLocal","旧切图 · 仅有局部像素"],
            ["reference","烧线、拼图 · 仅供参考"],["blind","盲标 · 仅干净原图"]]);
        const note=node("p","只读原文件。可多选，目录只读取当前层的照片和视频。复算和旧手标请选相应 JSON 清单。");
        const status=node("p");
        const ask=async directory=>{
            status.textContent="请在系统窗口选择素材。视频将逐帧核对时间，长片需要稍等。";
            const data=await api("choose",{directory,mode:mode.value});
            if (!data.files.length && !data.issues.length) {status.textContent="已取消选择。";return false;}
            this.previewImport(data);
            return false;
        };
        modal("导入素材",[field("素材类型",mode),note,status],[["取消"],["选择目录",()=>ask(true)],["选择文件",()=>ask(false)]]);
    }

    previewImport(data) {
        const boxes=[], container=node("div");
        let count=0;
        data.files.forEach((f,i)=>{
            const box=input("checkbox",f.state!=="用途冲突");
            box.disabled=f.state==="用途冲突";
            boxes.push(box);
            count+=f.prior;
            const text=f.name+"　"+f.state;
            const row=checkLabel(text,box,"entry");
            const info=[f.size.join(" × "),(f.count>1?f.count+" 帧":""),f.timeFrom,
                f.time?.replace("T"," "),f.inferred?"推定时区 "+this.plan.zone:"",
                f.hint?"容器时间待核 "+f.hint:"",f.proposals?f.proposals+" 条候选":"",f.warning];
            row.lastChild.append(node("small",info.filter(Boolean).join(" · ")));
            container.append(row);
        });
        const seed=input("checkbox",count>0), changed=input("checkbox",false);
        const parts=[data.files.length+" 份可核对素材 · "+data.issues.length+" 条提示。已存在的原件只补充新候选。",container];
        if (count) parts.push(checkLabel("从 "+count+" 个旧人工圆或已映射切图建立待审记录",seed));
        if (data.files.some(f=>f.state==="同名异件")) parts.push(checkLabel("同名异件作为独立原件加入，保留旧件",changed));
        if (data.issues.length) parts.push(node("div",data.issues.join("\n"),"warning"));
        const importNow=async()=>{
            const selected=boxes.flatMap((box,i)=>box.checked?[i]:[]);
            if (!selected.length) throw Error("没有可加入的素材");
            const next=await api("import",{ticket:data.ticket,selected,seed:seed.checked,changed:changed.checked});
            const prior=new Set(this.s.items.keys());
            this.s.load(next);
            const first=next.items.find(o=>o.frame&&!prior.has(o.id));
            const sid=data.files[selected[0]].id;
            this.e.frame=null;
            await this.e.go(first?{item:first.id,frame:first.frame,mode:"focus"}:{frame:sid+".0",mode:"full"});
            const {new:added,hints,cuts}=next.stats;
            toast("已加入 "+added+" 份素材 · "+hints+" 个候选 · "+cuts+" 张待审切图");
        };
        modal("核对来源",parts,data.files.length?[["取消"],["加入工作库",importNow]]:[["返回"]]);
    }

    gallery() {
        const grid=node("div","","grid");
        for (const p of this.members) {
            const b=button("",async()=>{await this.openPart(p);$("modal").close();},p===this.part?"selected":"");
            const img=node("img");
            b.append(img,node("span",this.label(p)),node("small",p.begin?.slice(0,19).replace("T"," ")||"时间待核"));
            b.title=this.label(p);
            grid.append(b);
            thumbnail(img,p.source+"."+p.start);
        }
        modal("选择原图或片段",[grid],[["返回"]]);
    }

    async arrange(action,preview=false) {
        const result=await api("arrange",{epoch:this.s.epoch,action,preview});
        if (preview) return result;
        this.s.load(result);
        this.e.render();
        toast("已保存时段调整");
    }

    async organize() {
        await this.e.before();
        const p=this.part,g=this.group,plan=this.plan,src=this.e.source;
        const buttons=node("div","","flat"), body=node("div"),grid=node("div","","grid");
        const zone=input("text",src?.zone||plan.zone);
        const minutes=input("number",plan.minutes);
        const at=input("datetime-local",(src?.manualTime||src?.taken||"").slice(0,19));
        at.step="1";
        const targets=Object.values(plan.groups).filter(x=>x!==g);
        const to=select([["","新建场景"],...targets.map(s=>[s.id,s.name+" "+(sceneSpan(plan,s.id)[0]?.slice(0,10)||"")])]);
        const start=input("number",this.e.frame?.sample),end=input("number",this.e.frame?.sample);
        const fields={name:input("text",g?.name)};
        const names={name:"场景名称",venue:"场地",table:"球桌",set:"球套",game:"局次"};
        const initial=Object.entries(names).map(([k,v])=>field(v,fields[k]??=input("text",g?.[k])));
        const name=input("text","");
        const err=$("problem");
        const preview=node("p");
        let apply;
        const show=(parts,action)=>{
            body.replaceChildren(...parts);apply=action;err.textContent="";
            preview.textContent="";
        };
        const tab=(label,fn)=>buttons.append(button(label,fn));
        const arrange=action=>this.arrange({scene:g?.id,...action});
        if (p) {
            for (const [sample,title] of [[p.start,"首帧"],[p.end-1,"末帧"]]) {
                if (sample===p.start && title==="末帧") continue;
                const part=node("div"),img=node("img");
                part.append(img,node("small",title+" · "+sample));
                grid.append(part);thumbnail(img,p.source+"."+sample);
            }
            const edit=()=>show([grid,...initial],()=>arrange({kind:"rename",...Object.fromEntries(
                Object.entries(fields).map(([k,v])=>[k,v.value]))}));
            tab("名称与场地",edit);edit();
            tab("拍摄时间",()=>show([
                node("p",src.name+" · "+src.timeFrom+" "+(src.taken||"")+(src.timeHint?"\n容器时间供核对 "+src.timeHint:"")),
                field("原片开始时间",at),field("拍摄地时区",zone),
                node("p","按整份原件校正。清空时间可恢复原值，已手动分段的边界保留。")
            ],()=>arrange({kind:"time",source:src.id,at:at.value,zone:zone.value})));
            tab("拆分",()=>show([node("p","在当前素材的指定帧之前拆开，后续素材归入新时段。"),field("新时段从第几帧开始",start),
                field("新时段名称",name)],()=>arrange({kind:"split",source:p.source,start:numeric(start),name:name.value})));
            tab("移动",()=>show([node("p",this.label(p)+"\n起止帧都包含在内，照片按第 0 帧移动。"),
                field("第一帧",start),field("最后一帧",end),field("移至",to),field("新场景名称",name)],
                ()=>arrange({kind:"move",target:to.value,name:name.value,source:p.source,start:numeric(start),end:numeric(end)+1})));
            if (targets.length) tab("合并",()=>{
                if (!to.value) to.value=targets[0].id;
                show([node("p","将「"+g.name+"」中的所有区间合并到目标时段，原片和标注不变。"),field("目标时段",to)],
                    ()=>arrange({kind:"merge",target:to.value}));
            });
        }
        tab("新建",()=>show([field("场景名称",name)],()=>arrange({kind:"new",name:name.value})));
        const auto=()=>{
            const action=()=>({kind:"auto",minutes:numeric(minutes),zone:zone.value});
            let seen="";
            const previewBtn=button("预览重排",async()=>{
                const next=await this.arrange(action(),true);
                seen=JSON.stringify(action());preview.textContent="原时段\n"+breakdown(plan)+"\n建议时段\n"+breakdown(next);
            });
            show([field("间隔分钟",minutes),field("缺失时区时采用",zone),node("p","手动拆分、移动或改名的时段保持原样。"),
                previewBtn,preview],()=>{
                    if (seen!==JSON.stringify(action())) throw Error("请先预览当前设置");
                    return arrange(action());
                });
        };
        tab("自动分段",auto);
        if (!p) auto();
        const opts=[["取消"],["保存调整",()=>apply()]];
        if (this.s.canUndoPlan) opts.unshift(["撤回上次整理",()=>arrange({kind:"revert"})]);
        modal("整理拍摄时段",[buttons,body],opts);
    }

    async suggest() {
        await this.e.before();
        const low=input("number",""), high=input("number","");
        const frame=this.e.frame;
        modal("在当前帧找圆",["只添加位置建议，不覆盖已有切图。限定原图像素直径可以减少干扰，留空则按画幅估算。",
            field("最小直径",low),field("最大直径",high)],[["取消"],["生成候选",async()=>{
                const result=await api("detect",{frame:frame.id,low:low.value?numeric(low):null,high:high.value?numeric(high):null});
                if (this.e.frame?.id!==frame.id) return;
                frame.proposals=result.details.proposals.map(o=>({...o,candidate:true}));
                const o=frame.proposals.find(o=>o.origin==="本机找圆" && this.e.visible.some(v=>v.id===o.id));
                if (o) await this.e.jump(o,"full");
                this.e.render();
                toast(result.count?"找到 "+result.count+" 个圆，请核对后切图":"未找到可靠圆，请手动画圆");
            }]]);
    }

    async cuts() {
        await this.e.before();
        const grid=node("div","","grid");
        const choices=this.e.visible.filter(o=>o.candidate && o.circle);
        const version=select([...new Set(choices.map(o=>o.origin))].map(k=>[k,k]),this.e.current?.origin);
        if (version.selectedIndex<0) version.selectedIndex=0;
        const boxes=new Map();
        choices.forEach((o,i)=>{
            const box=input("checkbox",o.id===this.e.current?.id);
            const l=checkLabel("候选 "+(i+1)+(this.e.near(o.circle)?" · 已有相近图":""),box);
            l.prepend(preview(o,this.e.view.img));
            grid.append(l);
            boxes.set(o,{box,l});
        });
        version.onchange=()=>{
            for (const [o,{box,l}] of boxes) {
                l.hidden=version.value!==o.origin;
                if (l.hidden) box.checked=false;
            }
        };
        version.onchange();
        const all=button("选本版本全部",()=>{for(const {box,l} of boxes.values()) box.checked=!l.hidden;});
        const none=button("清空",()=>{for(const {box} of boxes.values()) box.checked=false;});
        const tools=node("div","","flat");tools.append(version,all,none);
        const allow=input("checkbox",false);
        const parts=[tools,grid];
        if (choices.some(o=>this.e.near(o.circle))) parts.push(checkLabel("已核对相近图，仍要单独新增所选球",allow));
        modal("本帧选球 · 只切勾选项",parts, [["取消"],["切出所选",async()=>{
            const selected=choices.filter(o=>boxes.get(o).box.checked);
            if (!allow.checked && selected.some(o=>this.e.near(o.circle))) throw Error("请先核对已有的相近切图");
            const cuts=selected.map(o=>({item:id(),proposal:o.id}));
            if (!cuts.length) throw Error("至少选一颗球");
            const nav={...this.e.nav,mode:"focus",item:cuts[0].item};
            const saved=await this.s.send({item:nav.item,type:"batch",frame:this.e.frame.id,cuts},nav);
            if (!saved) throw Error("保存失败，请重试");
            await this.e.go(nav);
        }]]);
    }

    async crop() {
        await this.e.before();
        const o=this.e.current;
        if (this.e.view.rectMode) {this.e.view.rectMode=false;this.e.render();return;}
        const margin=input("number",o.crop.margin||1.5);
        const mode=select([["auto","随圆心自动取景"],["fixed","固定四边"]],o.crop.rect?"fixed":"auto");
        const coord=bounds(o).map(n=>input("number",n));
        const sides=coord.map((c,i)=>field(["左","上","右","下"][i],c));
        const auto=field("边长 / 直径",margin);
        const show=preview(o,this.e.view.img,500,270); show.className="preview";
        const proposed=()=>mode.value==="auto"?{margin:numeric(margin)}:{rect:coord.map(numeric)};
        const update=()=>{
            sides.forEach(el=>el.hidden=mode.value!=="fixed");auto.hidden=mode.value==="fixed";
            try {
                const crop=proposed();
                this.validCrop(o,crop);
                const tmp=preview({...o,crop},this.e.view.img,500,270);
                show.getContext("2d").clearRect(0,0,500,270);
                show.getContext("2d").drawImage(tmp,0,0);
                $("problem").textContent=this.warning(o,crop);
            } catch(e) {$("problem").textContent=e.message;}
        };
        const reset=button("扩到完整球",()=>{
            mode.value="auto";margin.value="1.5";update();
        });
        [mode,margin,...coord].forEach(el=>el.oninput=update);
        const save=async drag=>{
            const crop=proposed();
            this.validCrop(o,crop);
            await this.e.crop(crop);
            this.e.view.rectMode=drag;
            this.e.render();
        };
        modal("重切当前球 · 保留同一张标注",[show,field("裁框",mode),auto,...sides,reset],
            [["取消"],["在画布上移动裁框",()=>save(true)],["应用裁框",()=>save(false)]]);
        update();
    }

    validCrop(o,crop) {
        const [w,h]=this.e.frame.size,[l,t,r,b]=bounds({...o,crop});
        if (crop.rect && !(l>=-w && r<=2*w && t>=-h && b<=2*h && r-l>=1 && b-t>=1 &&
            l<w && t<h && r>0 && b>0)) throw Error("裁框须与原图相交，请检查四边");
        if (!crop.rect && !(crop.margin>=1 && crop.margin<=10)) throw Error("边长倍率须在 1 到 10 之间");
    }
    warning(o,crop) {
        const [x,y,r]=o.circle, [l,t,a,b]=bounds({...o,crop});
        if (l>x-r || t>y-r || a<x+r || b<y+r) return "裁框截到球缘，建议扩到完整球";
        return "";
    }
    async replace() {
        await this.e.before();
        const current=this.e.current;
        if (!this.pending) {
            this.pending=current;
            toast("去另一张原图选球、补切或改选现有图，再点「完成重连」");
            this.e.render();
            return;
        }
        const old=this.pending;
        const a=node("img"),b=node("img"),grid=node("div","","grid");
        grid.append(a,b);thumbnail(a,old.frame,old.id);
        if (current?.circle && !current.candidate) thumbnail(b,current.frame,current.id);
        const drop=input("checkbox",false);
        modal("核对新旧两张图",[grid,"左侧是旧切图，右侧是新选择。核对是否为对应的球。来源和两边的历史分别保留。",
            checkLabel("同时从审图队列移除旧切图",drop)],[["继续选择"],["取消重连",()=>{
                this.pending=null;this.e.render();
            }],["确认重连",async()=>{
                if (!current?.circle || current.candidate || current.id===old.id || local(this.e.source))
                    throw Error("请先在另一张原图中选定并切出干净的球图");
                if (await this.s.send({type:"replace",item:current.id,from:old.id,remove:drop.checked},this.e.nav)) {
                    this.pending=null;this.e.render();toast("已记录新旧关联");
                }
            }]]);
    }

    render() {
        if (!this.plan) return;
        const e=this.e,f=e.frame,src=e.source,o=e.current;
        const entries=Object.values(this.plan.groups).map(g=>({g,times:sceneSpan(this.plan,g.id)}))
            .sort((a,b)=>(a.times[0]||"~").localeCompare(b.times[0]||"~"));
        const key=this.s.epoch+":"+this.group?.id+":"+src?.id+":"+this.part?.start+":"+e.nav.mode;
        if (this.renderKey!==key) {
            this.renderKey=key;
            let day=null;
            const list=[];
            for (const {g,times:[a,b]} of entries) {
                const date=a?.slice(0,10)||"时间待核";
                if (day!==date) {day=date;list.push(node("div",day,"day"));}
                const members=this.plan.parts.filter(p=>p.scene===g.id);
                const first=members.sort((p,q)=>(p.begin||"~").localeCompare(q.begin||"~"))[0];
                const hint=a?clock(a)+"–"+clock(b)+(a.slice(0,10)!==b.slice(0,10)?" +":"") : members.length+" 段";
                const btn=option(g.name,hint,g.id===this.group?.id,()=>this.openPart(first,e.nav.mode==="focus"));
                btn.disabled=!first;list.push(btn);
            }
            $("scenes").replaceChildren(...list);
            $("sources").replaceChildren(...this.members.map(p=>option(this.label(p),clock(p.begin),p===this.part,()=>this.openPart(p))));
        }
        $("gallery").disabled=!this.members.length;
        $("timeline").hidden=src?.mode!=="video";
        if (src?.mode==="video") {
            for (const el of [$("sample"),$("seek")]) {
                el.max=src.count-1;
                if (document.activeElement!==el) el.value=f.sample;
            }
            $("backFrame").disabled=f.sample<=0;
            $("forwardFrame").disabled=f.sample>=src.count-1;
            $("position").textContent="末帧 "+(src.count-1)+" · PTS "+(f.pts/1e6).toFixed(6)+" s";
        }
        $("suggest").disabled=!e.writable() || !src || src.blind || local(src);
        $("cutMany").disabled=!e.writable() || !e.visible.some(v=>v.candidate&&v.circle);
        $("crop").disabled=!e.writable() || !o?.circle || o.candidate;
        $("crop").textContent=e.view.rectMode?"结束移动裁框":"调整裁切范围";
        $("replace").disabled=!e.writable() || (!this.pending && (!o || o.hidden || o.candidate || o.removed || o.parent));
        $("replace").textContent=this.pending?"完成重连":"换图或重连";
        if (src) {
            if (src.mode==="reference") $("add").disabled=$("numeric").disabled=true;
            const type=src.blind?"盲标":src.mode==="reference"?"仅参考":src.mode==="cropLocal"?"局部坐标":"";
            $("info").textContent=[type,src.size.join(" × ")+" px",
                src.manualTime?"已核对时间":src.timeFrom,src.inferred&&!src.manualTime?"推定 "+this.plan.zone:"",
                src.info.transform].filter(Boolean).join(" · ");
            if (o?.circle && !o.candidate && this.warning(o,o.crop)) $("edge").textContent=this.warning(o,o.crop);
        }
    }
}
