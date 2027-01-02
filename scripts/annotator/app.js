import {Materials} from "./materials.js";
import {View} from "./canvas.js";
import {Session, api, id} from "./session.js";
import {$, node, toast, run, option, input, field, modal, numeric} from "./widgets.js";

const dims = ["cx","cy","diameter"];
const readouts = ["dx","dy","dd"];
const value = ([x,y,r]) => [x,y,r*2];
const same = (a,b) => JSON.stringify(a)===JSON.stringify(b);
const fmt = n => String(Number(n.toFixed(4)));

class Editor {
    constructor() {
        this.nav = {};
        this.loadNo = 0;
        this.session = new Session(()=>this.render(),(text,error)=>this.report(text,error));
        this.view = new View($("view"),$("map"),{
            ready:()=>this.ready(),
            canEdit:()=>this.writable() && !this.current?.candidate,
            preview:o=>this.values(o),
            edit:run(c=>this.edit(c)),
            add:run(c=>this.add(c)),
            pick:run(hits=>this.pick(hits)),
            crop:run(crop=>this.crop(crop))
        });
        this.materials=new Materials(this);
        this.bind();
    }
    get s() { return this.session; }
    get current() {
        if (!this.frame) return;
        return this.s.display(this.nav.item) || this.frame.proposals.find(p=>p.id===this.nav.item);
    }
    get source() { return this.s.sources?.find(v=>v.id===this.frame?.source); }
    get frameItems() {
        return [...this.s.items.values()].filter(o=>o.frame===this.frame?.id && !o.removed && !o.parent);
    }
    get visible() {
        const obs=this.frameItems;
        const used=new Set(obs.map(o=>o.proposal?.id));
        return [...obs,...(this.frame?.proposals||[]).filter(p=>!used.has(p.id))];
    }
    ready() { return !!this.frame && !!this.view.img && !this.changing && !this.invalid; }
    writable() { return this.s.writable && !this.s.stalled && !this.changing; }

    async open(take=false) {
        await this.s.open(take);
        this.nav = {...this.s.nav};
        if (!this.nav.frame) {
            const first=[...this.s.items.values()].find(o=>o.frame&&!o.parent&&!o.removed);
            if (first) this.nav={item:first.id,frame:first.frame,mode:"focus"};
        }
        await this.go(this.nav,true);
        if (this.s.stalled) this.report(this.s.stalled,true);
    }

    report(text,error=false) {
        const el=$("status");
        el.textContent=text;
        el.title=text;
        el.classList.toggle("error",!!error);
        $("retry").hidden=$("conflict").hidden=!error;
        $("takeover").hidden=this.s.writable!==false;
    }

    async before() {
        if (this.invalid) throw Error("数值有误，请修正或按 Esc 恢复");
        if (this.view.drag) throw Error("请先结束当前拖动");
        await this.s.flush();
    }

    async go(nav, initial=false) {
        if (!initial) await this.before();
        const stamp=++this.loadNo;
        this.setAdding(false);
        this.view.rem=0;
        this.view.rectMode=false;
        const fid=nav.frame || this.s.frames.keys().next().value;
        if (!fid) {
            this.nav={};
            this.frame=null;
            this.view.reset();
            $("empty").hidden=false;
            this.render();
            return;
        }
        this.changing=true;
        $("empty").hidden=true;
        const load=fid!==this.frame?.id || !this.view.img;
        if (load) {
            this.frame=null;
            this.view.reset();
            $("loading").hidden=false;
            $("loading").textContent="读取原图…";
        }
        let image;
        try {
            let next=this.frame;
            if (load) {
                const details=await api("frame",{frame:fid});
                if (stamp!==this.loadNo) return;
                next={...details,proposals:details.proposals.map(p=>({...p,candidate:true}))};
                image=await createImageBitmap(await api("image",{frame:fid}));
                if (stamp!==this.loadNo) {image.close();return;}
                if (image.width!==next.size[0] || image.height!==next.size[1]) throw Error("图片画幅与记录不同");
            }
            const previous=this.nav;
            const dest={...nav,frame:fid};
            if (!dest.item && !dest.blank) {
                dest.item=[...this.s.items.values()].find(o=>o.frame===fid&&!o.removed&&!o.parent)?.id ||
                    next.proposals.find(p=>p.circle)?.id || "";
            }
            if (!initial && !same(dest,previous)) await this.s.remember(dest);
            if (stamp!==this.loadNo) {image?.close();return;}
            this.nav=dest;
            this.frame=next;
            this.s.frames.set(fid,next);
            if (load) this.view.setImage(image);
            $("loading").hidden=true;
            if (this.nav.mode==="focus" && this.current?.circle) this.view.focus(this.current);
            else if (load || this.nav.mode!==previous.mode) this.view.fit();
            if (this.source.mode!=="reference" && this.s.writable && !this.s.stalled &&
                (!this.visible.length || this.current && !this.current.circle && !this.current.hidden)) this.setAdding(true);
        } catch (e) {
            if (stamp!==this.loadNo) return;
            $("loading").textContent=e.message;
            $("loading").hidden=false;
            throw e;
        } finally {
            if (stamp===this.loadNo) {
                this.changing=false;
                this.render();
            }
        }
    }


    setAdding(value) {
        this.view.adding=value;
        $("add").textContent=value?"取消补球":"＋ 补球";
        $("add").classList.toggle("active",value);
        $("tip").textContent="在球心按住左键，拖至球缘松开  ·  Esc 取消";
        $("tip").hidden=!value;
    }

    async pick(hits) {
        if (hits.length===1) return this.jump(hits[0]);
        modal("选择重叠的球框",["可按住 Alt 单击，切换重叠区域里的球。"],
            hits.map(o=>[this.name(o),()=>this.jump(o)]));
    }

    jump(o,mode=this.nav.mode) {
        return this.go({...this.nav,frame:o.frame,item:o.id,mode,blank:false});
    }

    near(circle) {
        const [x,y,r]=circle;
        return this.frameItems.find(o=>o.circle && Math.hypot(o.circle[0]-x,o.circle[1]-y)<Math.min(r,o.circle[2])*.7);
    }
    async add(circle,proposal=null,allow=false) {
        if (!this.ready() || !this.writable()) return;
        this.validate(circle);
        const similar=this.near(circle);
        if (!allow && similar) {
            modal("同一位置已有切图",["请核对是否为另一颗贴球。同一颗球请从已有切图调整，避免重复计数。"],[
                ["取消"],["确为另一颗",()=>this.add(circle,proposal,true)],["选已有",()=>this.jump(similar,"focus")]]);
            return;
        }
        if (this.current?.local==="cropLocal"&&!this.current.circle) {
            this.setAdding(false);
            return this.edit(circle);
        }
        const oid=id(), dest={...this.nav,item:oid,frame:this.frame.id,blank:false};
        this.setAdding(false);
        try {
            const saved=this.s.send({type:"create",item:oid,frame:this.frame.id,circle,proposal},dest);
            this.changing=true;
            if (await saved) {
                this.nav=dest;
                if (dest.mode==="focus") this.view.focus(this.current);
            }
        } finally { this.changing=false;this.render(); }
    }
    validate(c) {
        const [x,y,r]=c, [w,h]=this.frame.size;
        if (!c.every(Number.isFinite) || !(x>=0&&x<w&&y>=0&&y<h&&r>=.5&&r<=Math.min(w,h)/2))
            throw Error("圆心应在原图内，直径为 1 至 "+Math.min(w,h)+" px");
    }
    edit(c) {
        const o=this.current;
        if (!o || o.candidate || !this.writable() || same(o.circle,c)) return;
        this.validate(c);
        if (this.view.lockXY) c.splice(0,2,...o.circle.slice(0,2));
        if (this.view.lockD) c[2]=o.circle[2];
        if (!same(o.circle,c)) return this.s.send({type:"edit",item:o.id,circle:[...c]},this.nav);
    }
    crop(crop) {
        this.materials.validCrop(this.current,crop);
        if (!same(this.current.crop,crop)) return this.s.send({type:"edit",item:this.current.id,crop},this.nav);
    }
    async undo(redo=false) {
        if (this.view.drag) return;
        await this.before();
        const o=this.current;
        if (!o || !(redo?o.redo:o.undo) || !this.writable()) return;
        await this.s.send({type:redo?"redo":"undo",item:o.id},this.nav);
        this.render();
    }
    async step(delta) {
        const row=this.row();
        const target=row[row.findIndex(o=>o.id===this.nav.item)+delta];
        if (target) await this.jump(target);
    }
    row() {return this.visible.filter(o=>o.circle);}
    name(o) {
        if (o.candidate) return (o.origin || "检测候选")+" "+(this.frame.proposals.indexOf(o)+1)+
            (o.n!==null&&o.n!==undefined?" · "+o.n+" 号":o.hint?" · "+o.hint:"");
        return "切图 "+String(this.frameItems.findIndex(x=>x.id===o.id)+1).padStart(2,"0");
    }
    values(o) {
        if (!o?.circle) return;
        const base=o.proposal?.circle;
        value(o.circle).forEach((n,i)=>{
            const el=$(dims[i]);
            if (document.activeElement!==el && this.invalid!==el) el.value=fmt(n);
            const diff=base ? n-value(base)[i] : 0;
            $(readouts[i]).value=base ? (diff>0?"+":"")+fmt(diff) : "—";
        });
        const [x,y,r]=o.circle, [w,h]=this.frame.size;
        $("edge").textContent=x<r||y<r||x+r>w||y+r>h?"原片截边 · 轮廓不完整":"";
    }

    render() {
        const o = this.current, active=!!o?.circle;
        this.view.current=active?o:null;
        this.view.layers=this.nav.mode==="focus" ? (active?[o]:[]) :
            this.visible.map(row=>row.id===o?.id ? o : row);
        this.view.draw();
        for (const el of document.querySelectorAll("[data-write]")) el.disabled=!this.writable();
        $("zoom").value=String(this.view.zoom);
        $("zoom").disabled=!this.frame;
        $("full").classList.toggle("selected",this.nav.mode!=="focus");
        $("focus").classList.toggle("selected",this.nav.mode==="focus");
        $("focus").disabled=!active;
        $("filename").textContent=this.source?.name || "";
        $("filename").title=$("filename").textContent;
        $("info").textContent=this.source ? this.frame.size.join(" × ")+" px · "+this.source.info.transform : "";
        $("props").hidden=!active;
        $("emptyRight").hidden=active;
        $("emptyRight").textContent=o?.hidden?"已撤销此图，可按 Ctrl + Y 重做。":"从原图选中一个球，或手动画圆。";
        $("undo").disabled=!this.writable() || !o?.undo;
        $("redo").disabled=!this.writable() || !o?.redo;
        $("reset").disabled=!this.writable() || !o?.proposal?.circle;
        const old=o?.proposal?.origin==="旧手标" || o?.proposal?.origin==="清单映射";
        $("reset").textContent=old?"还原原标注":"还原检测圆";
        $("layerName").textContent=old?"原标注":"检测圆";
        $("add").disabled=$("numeric").disabled=!this.writable()||!this.frame;
        $("manual").textContent=o?.candidate?"采用此圆":"输入新圆";
        $("manual").className=o?.candidate?"primary":"link";
        dims.forEach((k,i)=>$(k).disabled=!this.writable() || !!o?.candidate || (i===2?this.view.lockD:this.view.lockXY));
        this.values(o);
        this.lists();
        this.materials.render();
    }

    lists() {
        $("nFound").textContent=this.visible.length+" 个";
        $("objects").replaceChildren(...this.visible.map(o=>
            option(this.name(o),o.circle?"Ø "+fmt(o.circle[2]*2):"补半径",o.id===this.nav.item,()=>this.jump(o))));
        const row=this.row();
        const i=row.findIndex(o=>o.id===this.nav.item);
        $("prev").disabled=i<=0;
        $("next").disabled=i>=row.length-1;
        $("stripTitle").textContent=row.length?"本帧 · "+(i+1)+" / "+row.length:"原图选球";
        const strip=$("thumbs");
        const key=this.frame?.id+":"+this.nav.item+":"+row.map(o=>o.id+"."+o.rev).join(",");
        if (strip.dataset.key===key) return;
        strip.dataset.key=key;
        strip.replaceChildren();
        for (const o of row) {
            const b=node("button","",o.id===this.nav.item?"selected":"");
            const img=node("img");
            img.alt="";
            const c=node("canvas");
            c.width=150;c.height=110;
            const [x,y,r]=o.circle;
            c.getContext("2d").drawImage(this.view.img,x-1.8*r,y-1.32*r,3.6*r,2.64*r,0,0,150,110);
            img.src=c.toDataURL();
            b.append(img,node("span",this.name(o)));
            b.onclick=run(()=>this.jump(o,"focus"));
            strip.append(b);
        }
        strip.querySelector(".selected")?.scrollIntoView({block:"nearest",inline:"nearest"});
    }
    manual() {
        if (!this.frame) return;
        const [w,h]=this.frame.size;
        const fields=[w/2,h/2,Math.min(40,w,h)].map(n=>input("number",n));
        modal("按原图坐标补球",fields.map((f,i)=>field(["圆心 X","圆心 Y","直径 D"][i],f)),[
            ["取消"],["添加圆",()=>this.add([numeric(fields[0]),numeric(fields[1]),numeric(fields[2])/2])]
        ]);
    }
    choose() {return this.materials.choose();}
    bind() {
        const click=(key,fn)=>$(key).onclick=run(fn);
        click("takeover",()=>modal("在此窗口继续编辑",[
            "先前的窗口会转为只读。若它仍然打开，请先确认已完成保存。将核对本浏览器中未收到回执的记录。"
        ],[["取消"],["接管编辑",()=>this.open(true)]]));
        click("import",()=>this.choose());
        click("start",()=>this.choose());
        click("undo",()=>this.undo());
        click("redo",()=>this.undo(true));
        click("prev",()=>this.step(-1));
        click("next",()=>this.step(1));
        click("full",()=>this.go({...this.nav,mode:"full"}));
        click("focus",()=>this.go({...this.nav,mode:"focus"}));
        click("add",()=>this.setAdding(!this.view.adding));
        click("numeric",()=>this.manual());
        click("manual",()=>this.current?.candidate?this.add(this.current.circle,this.current.id):this.manual());
        click("reset",()=>this.edit([...this.current.proposal.circle]));
        click("retry",async()=>{await this.s.retry();if(!this.s.stalled)await this.go(this.s.nav,true);});
        click("conflict",()=>this.resolve());
        click("help",()=>modal("快捷操作",[
            "补球　按住左键从圆心拖向球缘。点击候选后选择「采用此圆」。",
            "校圆　圈内左键拖动，滚轮向上放大、向下缩小。方向键移动， [ 和 ] 调直径。按住 Shift 精调至 0.25 px。",
            "查看　空格加左键拖动画面。按住 H 隐藏标线。重叠时 Alt 加单击选球。Esc 取消本次拖动。",
            "记录　Ctrl + Z 撤销，Ctrl + Y 重做。J / K 切换上一张和下一张。切换或关闭时自动保存。"
        ]));
        click("close",async()=>{
            await this.before();
            await this.s.close();
            document.body.replaceChildren(node("p","　已关闭逐球标注。可安全关闭此页面，再次运行启动器继续。"));
        });
        $("zoom").onchange=e=>{this.view.magnify(e.target.value);$("view").focus();};
        for (const el of document.querySelectorAll("[data-layer]")) el.onchange=()=>{
            this.view.flags[el.dataset.layer]=el.checked;
            this.view.draw();
        };
        for (const key of ["lockXY","lockD"]) $(key).onchange=e=>{this.view[key]=e.target.checked;this.render();};
        $("hide").onpointerdown=e=>{
            $("hide").setPointerCapture(e.pointerId);
            this.view.clean=true;this.view.draw();
        };
        $("hide").onlostpointercapture=()=>{this.view.clean=false;this.view.draw();};
        dims.forEach((key,i)=>{
            const el=$(key);
            el.oninput=()=>{
                try {
                    const c=[...this.current.circle];
                    c[i]=numeric(el)/(i===2?2:1);
                    this.validate(c);
                    el.removeAttribute("aria-invalid");
                    this.invalid=null;
                } catch {
                    this.invalid=el;
                    el.setAttribute("aria-invalid","true");
                }
            };
            el.onchange=run(()=>{
                const c=[...this.current.circle];
                c[i]=numeric(el)/(i===2?2:1);
                this.validate(c);
                this.invalid=null;
                return this.edit(c);
            });
            el.onkeydown=e=>{
                if (e.key==="Escape") {
                    el.value=String(value(this.current.circle)[i]);
                    this.invalid=null;
                    el.removeAttribute("aria-invalid");
                    el.blur();
                }
                if (e.key==="Enter") el.blur();
            };
        });
        window.addEventListener("keydown",run(e=>this.key(e)));
        window.addEventListener("keyup",e=>{
            if (e.code==="Space") this.view.space=false;
            if (e.key.toLowerCase()==="h") {this.view.clean=false;this.view.draw();}
        });
        window.addEventListener("blur",()=>this.view.cancel());
    }

    key(e) {
        if ($("modal").open || this.s.exited) return;
        if (e.key==="Escape" && this.invalid) {
            this.invalid.value=String(value(this.current.circle)[dims.indexOf(this.invalid.id)]);
            this.invalid.removeAttribute("aria-invalid");
            this.invalid=null;
            return;
        }
        if (e.target.matches("input:not([type=checkbox]),textarea,select,[contenteditable]")) return;
        const key=e.key.toLowerCase(), step=e.shiftKey?.25:1;
        if (e.ctrlKey||e.metaKey) {
            if (key==="z"||key==="y") {
                e.preventDefault();
                if (!e.repeat) return this.undo(key==="y");
            }
            return;
        }
        if (e.altKey) return;
        if (key==="escape") {this.view.rectMode=false;this.view.cancel();this.setAdding(false);this.render();return;}
        if (key==="h") {this.view.clean=true;this.view.draw();return;}
        if (e.code==="Space") {e.preventDefault();this.view.space=true;return;}
        if (!this.ready()) return;
        if (key==="j" || key==="k") {e.preventDefault();return this.step(key==="k"?1:-1);}
        const move={arrowleft:[-step,0,0],arrowright:[step,0,0],arrowup:[0,-step,0],arrowdown:[0,step,0],
                    BracketLeft:[0,0,-step],BracketRight:[0,0,step]};
        const nudge=move[key]||move[e.code];
        if (nudge) {e.preventDefault();this.view.adjust(...nudge);}
    }

    resolve() {
        const pending=this.s.queue;
        const known=this.s.items.get(pending[0]?.item);
        modal("核对未保存的修改",[
            this.s.stalled || "请检查工作库是否仍在运行。",
            "工作库读数 "+(known?.circle?.join(" / ") || "—")+"　待写 "+pending.length+" 步",
            ...pending.slice(-6).map(c=>c.type+"　"+(c.circle?.join(" / ")||c.item)),
            "重试会按原编号核对。若已另行编辑，可保留冲突副本并重新读库。"
        ],[["取消"],["保留副本并重读",()=>{
            if (pending.length) localStorage.setItem(this.s.key+"/conflict/"+id(),JSON.stringify(pending));
            localStorage.removeItem(this.s.key);
            this.s.stalled="";
            this.s.unlogged=false;
            location.reload();
        }],["重试",()=>this.s.retry()]]);
    }
}

const editor=new Editor();
editor.open().catch(e=>editor.report(e.message,true));
