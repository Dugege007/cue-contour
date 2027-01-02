// All geometry is in upright source pixels. Device pixel ratio only sizes the drawing buffer.
export const clamp = (v, lo, hi) => Math.min(hi, Math.max(lo, v));
export function bounds(o) {
    if (o.crop?.rect) return o.crop.rect;
    const [x, y, r] = o.circle, d = r * (o.crop?.margin || 1.5);
    return [x-d, y-d, x+d, y+d];
}
const mint = "#74f7d3", yellow = "#ffcf67";

export class View {
    constructor(canvas, mini, actions) {
        this.canvas = canvas;
        this.mini = mini;
        this.a = actions;
        this.cursor = [0, 0];
        this.flags = {show: true, detect: true, cross: true, grid: false, smooth: true};
        this.layers = [];
        this.zoom = "fit";
        this.rem = 0;
        this.z = 1;
        this.ox = this.oy = 0;
        this.resize = new ResizeObserver(() => {
            const {width:w, height:h} = canvas.getBoundingClientRect();
            if (!w || !h) return;
            this.ox += (w - (this.width || w)) / 2;
            this.oy += (h - (this.height || h)) / 2;
            this.width = w;
            this.height = h;
            this.dpr = window.devicePixelRatio || 1;
            canvas.width = Math.round(w * this.dpr);
            canvas.height = Math.round(h * this.dpr);
            if (this.zoom === "fit" && this.img) this.fit();
            this.draw();
        });
        this.resize.observe(canvas);
        canvas.onpointerdown = e => this.start(e);
        canvas.onpointermove = e => this.move(e);
        canvas.onpointerup = e => this.finish(e);
        canvas.onpointercancel = canvas.onlostpointercapture = e => {
            if (this.drag?.pointer === e.pointerId) this.cancel();
        };
        canvas.addEventListener("wheel", e => this.wheel(e), {passive: false});
        mini.onpointerdown = e => {
            if (!this.img || this.drag) return;
            const m = mini.getBoundingClientRect();
            this.center((e.clientX-m.left)/m.width*this.img.width, (e.clientY-m.top)/m.height*this.img.height);
            this.draw();
        };
    }

    reset() {
        this.drag = this.preview = null;
        this.clean = this.space = false;
        this.img?.close();
        this.img = null;
        this.current = null;
        this.layers = [];
        this.rem = 0;
        this.draw();
    }

    setImage(img) {
        if (this.img !== img) this.img?.close();
        this.img = img;
        this.rem = 0;
        this.fit();
    }

    center(x, y) {
        this.ox = this.width/2 - x*this.z;
        this.oy = this.height/2 - y*this.z;
    }

    fit() {
        this.zoom = "fit";
        if (!this.img) return;
        this.z = Math.min(this.width/this.img.width, this.height/this.img.height);
        this.center(this.img.width/2, this.img.height/2);
        this.draw();
    }

    magnify(value, c = this.current?.circle) {
        if (this.drag || !this.img) return;
        if (value === "fit") return this.fit();
        this.zoom = value;
        const pos = c || this.inverse(this.width/2, this.height/2);
        this.z = Number(value);
        this.center(...pos);
        this.draw();
    }

    focus(o) {
        if (!o || !this.img) return this.fit();
        const z = Math.min(this.width, this.height) / (o.circle[2] * 2.85);
        const scale = [32,16,12,8,6,4,3,2,1,.5,.25,.125].find(v => v <= z);
        this.magnify(scale || "fit", o.circle);
    }

    inverse(u, v) { return [(u-this.ox)/this.z, (v-this.oy)/this.z]; }
    point(e) {
        const b = this.canvas.getBoundingClientRect();
        return this.inverse(e.clientX-b.left, e.clientY-b.top);
    }
    inside(p) {
        return p[0]>=0 && p[1]>=0 && p[0]<this.img.width && p[1]<this.img.height;
    }
    hit(p) {
        if (!this.inside(p)) return [];
        return this.layers.filter(o => {
            if (!o.circle) return false;
            const [x,y,r] = o.circle;
            return Math.hypot(p[0]-x,p[1]-y) <= r;
        }).sort((a,b) => Number(b.id===this.current?.id)-Number(a.id===this.current?.id));
    }
    start(e) {
        if (e.button !== 0 || !this.img || this.drag || !this.a.ready()) return;
        this.canvas.focus({preventScroll: true});
        const point = this.point(e);
        let type = "pan";
        if (!this.space) {
            if (!this.inside(point) || this.clean) return;
            if (this.adding && this.a.canEdit()) type = "add";
            else if (this.rectMode && this.current && this.a.canEdit()) type = "rect";
            else {
                const hits = this.hit(point);
                if (!hits.length) return;
                if (hits[0].id !== this.current?.id) return this.a.pick(hits);
                if (e.altKey && hits.length > 1) return this.a.pick(hits);
                if (!this.a.canEdit() || this.lockXY) return;
                type = "move";
            }
        }
        this.drag = {type, pointer:e.pointerId, point, x:e.clientX, y:e.clientY, ox:this.ox, oy:this.oy,
                     item:this.current, z:this.z};
        this.canvas.setPointerCapture(e.pointerId);
        this.canvas.style.cursor = type==="add" ? "crosshair" : "grabbing";
        e.preventDefault();
    }
    move(e) {
        if (!this.img) return;
        const d = this.drag;
        if (!d) {
            const p = this.point(e);
            this.cursor = p;
            this.canvas.style.cursor = this.space ? "grab" : this.adding || this.rectMode ? "crosshair" :
                this.hit(p).length ? "grab" : "default";
            return;
        }
        if (d.pointer !== e.pointerId) return;
        const u = e.clientX-d.x, v = e.clientY-d.y;
        const dx = u/d.z, dy = v/d.z;
        if (d.type === "pan") {
            this.ox = d.ox + u;
            this.oy = d.oy + v;
        } else if (d.type === "add") {
            const r = Math.min(Math.min(this.img.width, this.img.height)/2, Math.hypot(dx, dy));
            this.preview = {id:"+", circle:[...d.point,r]};
        } else if (d.type === "rect") {
            const [l,t,r,b] = bounds(d.item);
            this.preview = {...d.item, crop:{rect:[l+dx,t+dy,r+dx,b+dy]}};
        } else {
            const [x,y,r] = d.item.circle;
            this.preview = {...d.item,circle:[clamp(x+dx,0,this.img.width-.00001),
                clamp(y+dy,0,this.img.height-.00001),r]};
        }
        if (this.preview) this.a.preview(this.preview);
        this.draw();
    }
    finish(e) {
        const d = this.drag;
        if (!d || d.pointer !== e.pointerId) return;
        this.move(e);
        const result = this.preview;
        this.drag = this.preview = null;
        if (d.type === "add" && result.circle[2] >= .5) this.a.add(result.circle);
        else if (d.type === "move") this.a.edit(result.circle);
        else if (d.type === "rect") this.a.crop(result.crop);
        this.draw();
    }
    cancel() {
        this.drag = this.preview = null;
        this.clean = this.space = false;
        if (this.current) this.a.preview(this.current);
        this.draw();
    }
    wheel(e) {
        if (!this.current || !this.img || e.ctrlKey || !this.a.ready() || !this.a.canEdit()) return;
        e.preventDefault();
        if (this.drag || this.lockD || this.clean || this.adding || !e.deltaY) return;
        if (Math.sign(this.rem) !== Math.sign(e.deltaY)) this.rem = 0;
        // On scaled desktops a 100-unit wheel message may arrive divided by devicePixelRatio.
        const raw = Math.abs(e.deltaY), scaled = raw * (window.devicePixelRatio || 1);
        const detent = n => n>=90 && n<=130;
        let delta = e.deltaMode===1 ? raw/3 : e.deltaMode===2 ? 1 : scaled/100;
        if (e.deltaMode===0 && (detent(raw)||detent(scaled))) delta = 1;
        this.rem += Math.sign(e.deltaY)*delta;
        const count = clamp(Math.trunc(this.rem),-25,25);
        this.rem -= count;
        if (Math.abs(this.rem) >= 1) this.rem = 0;
        for (let i=0; i<Math.abs(count); i++) this.adjust(0,0,-Math.sign(count)*(e.shiftKey?.25:1));
    }
    adjust(dx,dy,diameter) {
        if (!this.current || this.drag || !this.img || !this.a.canEdit()) return;
        if ((this.lockXY && (dx||dy)) || (this.lockD && diameter)) return;
        const [x,y,r] = this.current.circle;
        this.a.edit([clamp(x+dx,0,this.img.width-.00001),clamp(y+dy,0,this.img.height-.00001),
            clamp(r+diameter/2,.5,Math.min(this.img.width,this.img.height)/2)]);
    }

    draw() {
        const ctx = this.canvas.getContext("2d");
        if (!this.width) return;
        const {width:w,height:h,ox,oy,z,img,flags:f} = this;
        ctx.setTransform(this.canvas.width/w,0,0,this.canvas.height/h,0,0);
        ctx.clearRect(0,0,w,h);
        this.mini.hidden = !img || this.clean || this.zoom==="fit";
        if (!img) return;
        ctx.imageSmoothingEnabled = f.smooth;
        ctx.imageSmoothingQuality = "high";
        ctx.drawImage(img,ox,oy,img.width*z,img.height*z);
        if (this.clean) return;
        if (f.grid && z>=4) {
            ctx.beginPath();
            for (let x=ox%z; x<w; x+=z) {ctx.moveTo(x,0);ctx.lineTo(x,h);}
            for (let y=oy%z; y<h; y+=z) {ctx.moveTo(0,y);ctx.lineTo(w,y);}
            ctx.strokeStyle="rgba(255,255,255,.25)"; ctx.lineWidth=.6; ctx.stroke();
        }
        const line = (color, thick=1.5, dash=[]) => {
            ctx.setLineDash(dash);
            ctx.strokeStyle="rgba(0,12,24,.60)"; ctx.lineWidth=thick+1.8; ctx.stroke();
            ctx.strokeStyle=color; ctx.lineWidth=thick; ctx.stroke();
            ctx.setLineDash([]);
        };
        const ring = (circle,color,dash,center=false) => {
            const [cx,cy,r] = circle, x=ox+cx*z, y=oy+cy*z;
            ctx.beginPath(); ctx.arc(x,y,r*z,0,2*Math.PI);
            line(color,center?1.6:1.3,dash);
            if (center && f.cross) {
                ctx.beginPath();
                ctx.moveTo(x-9,y); ctx.lineTo(x+9,y); ctx.moveTo(x,y-9); ctx.lineTo(x,y+9);
                line(color,1);
            }
        };
        for (const layer of this.layers) {
            if (layer.id===this.current?.id) continue;
            if (!layer.circle && layer.center && f.detect) {
                const [cx,cy] = layer.center;
                const x=ox+cx*z,y=oy+cy*z;
                ctx.beginPath(); ctx.moveTo(x-5,y); ctx.lineTo(x+5,y); ctx.moveTo(x,y-5); ctx.lineTo(x,y+5);
                line(yellow,1.2);
            } else if (layer.circle && (layer.candidate ? f.detect : f.show)) {
                ring(layer.circle, layer.candidate ? yellow : "rgba(181,255,232,.68)",layer.candidate?[5,4]:[]);
            }
        }
        const o = this.preview || this.current;
        if (o?.proposal?.circle && f.detect) ring(o.proposal.circle,yellow,[9,7]);
        const proposal=o?.candidate?o:o?.proposal;
        if (proposal?.arc && f.arc) {
            const [cx,cy,r]=proposal.arc;
            for (const a of [20,200]) {
                ctx.beginPath();
                ctx.arc(ox+cx*z,oy+cy*z,r*z,a*Math.PI/180,(a+(proposal.repeated?100:55))*Math.PI/180);
                line("#fff",1.8);
            }
        }
        if (o?.circle && f.show) ring(o.circle,mint,[],true);
        if (o && (f.crop || this.rectMode)) {
            const [l,t,r,b]=bounds(o);
            ctx.beginPath();ctx.rect(ox+l*z,oy+t*z,(r-l)*z,(b-t)*z);line("#fff",1,[4,4]);
        }
        if (!this.mini.hidden) {
            const m=this.mini, c=m.getContext("2d");
            const scale=300/Math.max(img.width,img.height);
            m.width=Math.round(img.width*scale); m.height=Math.round(img.height*scale);
            c.drawImage(img,0,0,m.width,m.height);
            c.strokeStyle=mint;c.lineWidth=3;
            c.strokeRect(-ox*scale/z,-oy*scale/z,w*scale/z,h*scale/z);
        }
    }
}
