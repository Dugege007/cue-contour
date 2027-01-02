// The recovery journal contains commands only. The server independently checks each receipt.
const token = location.hash.slice(1) || sessionStorage.getItem("session");
if (token) sessionStorage.setItem("session", token);
history.replaceState(null, "", "/");
export const id = () => crypto.randomUUID();
const client = id();
export async function api(route, value = {}, keepalive = false) {
    const response = await fetch("/api/" + route, {
        method: "POST", keepalive,
        headers: {"X-Session": token || "", "Content-Type": "application/json"},
        body: JSON.stringify({client, ...value})
    }).catch(() => { throw Error("未连接本机工作库，请检查启动器或重新打开"); });
    if (route === "image" && response.ok) return response.blob();
    const data = await response.json();
    if (!response.ok) throw Error(data.error || "本机请求未完成");
    return data;
}

export class Session {
    constructor(refresh, report) {
        this.refresh = refresh;
        this.report = report;
        this.queue = [];
        this.items = new Map();
        this.busy = null;
        this.stalled = "";
        this.navWrite = Promise.resolve();
        this.navPending = 0;
    }

    load(data) {
        this.library = data.library;
        this.epoch = data.epoch;
        this.sources = data.sources;
        this.plan = data.plan;
        this.canUndoPlan = data.canUndoPlan;
        this.frames = new Map(data.frames.map(f => [f.id, f]));
        this.items = new Map(data.items.map(o => [o.id, o]));
        this.nav = data.nav;
        this.key = "cue-journal-v1/" + this.library;
    }

    async open(take=false) {
        const data = await api(take?"takeover":"open");
        this.load(data);
        this.writable = data.writable;
        if (!this.writable) {
            this.report("只读 · 另一窗口正在编辑");
            return;
        }
        try { localStorage.setItem(this.key+"/writer",client); }
        catch {
            this.writable = false;
            throw Error("无法写入浏览器恢复日志，请允许本机站点存储，再打开工作库");
        }
        window.addEventListener("storage", e => {
            if (e.key===this.key+"/writer" && e.newValue!==client) {
                this.writable=false;
                clearInterval(this.timer);
                this.report("只读 · 编辑权已切换");
                this.refresh();
            }
        });
        this.queue = JSON.parse(localStorage.getItem(this.key) || "[]");
        if (this.queue.length) await this.pump();
        else this.report("已连接工作库");
        this.timer = setInterval(async () => {
            try {
                if (!(await api("ping")).writable) {
                    this.writable = false;
                    clearInterval(this.timer);
                    this.report("编辑权已切换 · 重新打开以核对", true);
                    this.refresh();
                }
            } catch (e) { this.report(e.message, true); }
        }, 18000);
        window.addEventListener("pagehide", () => {
            clearInterval(this.timer);
            if (this.writable && !this.exited) api("release", {}, true).catch(() => {});
        });
        window.addEventListener("pageshow", e => { if (e.persisted) location.reload(); });
        window.addEventListener("beforeunload", e => {
            if (this.stalled || this.unlogged) { e.preventDefault(); e.returnValue = true; }
        });
    }

    display(key) {
        let item = this.items.get(key);
        if (!item) return;
        for (const c of this.queue) {
            if (c.item === key && c.type === "edit") {
                item = {...item, undo: true, redo: false, circle: c.circle || item.circle, crop: c.crop || item.crop};
            }
        }
        return item;
    }

    saveConflict() {
        if (!this.writable || localStorage.getItem(this.key+"/writer")!==client) throw Error("请在编辑窗口核对草稿");
        if (this.busy) throw Error("正在写盘，请稍后核对");
        if (this.queue.length) {
            const archive={time:Date.now(),commands:this.queue};
            try { localStorage.setItem(this.key+"/conflict/"+id(),JSON.stringify(archive)); }
            catch { throw Error("无法保留冲突副本，请先恢复本机存储空间"); }
            localStorage.removeItem(this.key);
        }
        this.stalled="";
        this.unlogged=false;
    }

    conflicts() {
        const prefix=this.key+"/conflict/", copies=[];
        for (let i=0; i<localStorage.length; i++) {
            const key=localStorage.key(i);
            if (!key?.startsWith(prefix)) continue;
            const data=JSON.parse(localStorage.getItem(key));
            const commands=Array.isArray(data)?data:data.commands;
            for (const c of commands) {
                if (c.library===this.library) copies.push({time:data.time||0,command:c});
            }
        }
        return copies.sort((a,b)=>b.time-a.time);
    }

    log() {
        try {
            if (localStorage.getItem(this.key+"/writer") !== client) return;
            if (this.queue.length) localStorage.setItem(this.key, JSON.stringify(this.queue));
            else localStorage.removeItem(this.key);
            this.unlogged = false;
        } catch {
            this.unlogged = true;
            this.report("恢复日志不可用 · 正在直接写盘", true);
        }
    }

    send(action, nav = this.nav) {
        if (!this.writable || this.stalled) throw Error(this.stalled || "当前窗口只读");
        if (localStorage.getItem(this.key+"/writer")!==client) throw Error("编辑权已切换");
        const rev = this.items.get(action.item)?.rev || 0;
        const epoch = this.epoch + this.queue.length;
        const op = {op: id(), library: this.library, epoch, nav, ...action};
        if (!this.queue.length) op.rev = rev;
        this.queue.push(op);
        this.log();
        this.refresh();
        return this.pump();
    }

    async run() {
        while (this.queue.length) {
            this.report(this.unlogged ? "写盘中 · 请勿关闭" : "正在自动保存…");
            const command = this.queue[0];
            try {
                const data = await api("save", {command}, JSON.stringify(command).length < 12000);
                if (data.rejected) {
                    if (this.queue.length>1) throw Error(data.rejected);
                    this.queue.shift();
                    this.log();
                    this.lastRejection=data.rejected;
                    this.report("未更改 · "+data.rejected);
                    this.refresh();
                    return false;
                }
                this.lastRejection=null;
                if (data.duplicate) this.load(data);
                else {
                    this.epoch = data.epoch;
                    for (const item of data.items) this.items.set(item.id, item);
                    this.nav = command.nav;
                }
                this.queue.shift();
                this.log();
                this.refresh();
            } catch (e) {
                this.stalled = e.message;
                this.report("保存失败 · " + e.message, true);
                this.refresh();
                return false;
            }
        }
        this.report("草稿已自动保存");
        return true;
    }

    pump() {
        if (!this.busy) this.busy = this.run().finally(() => { this.busy = null; });
        return this.busy;
    }

    async flush() {
        if (this.busy) await this.busy;
        await this.navWrite;
        if (this.stalled || this.queue.length) throw Error("请先处理未保存的修改");
    }

    async retry() {
        this.stalled = "";
        if (this.queue.length) await this.pump();
        else if (this.pendingNav) await this.remember(this.pendingNav);
        else location.reload();
    }

    async remember(nav) {
        if (!this.writable) return;
        this.navPending++;
        this.navWrite = this.navWrite.then(async () => {
            try {
                await api("nav", {nav}, true);
                this.nav = nav;
                this.pendingNav = null;
            } catch (e) {
                this.pendingNav = nav;
                this.stalled = e.message;
                this.report("进度未保存 · " + e.message, true);
            } finally {
                this.navPending--;
            }
        });
        await this.navWrite;
        if (this.stalled) throw Error(this.stalled);
    }

    async close() {
        await this.flush();
        if (this.writable) await api("close");
        this.exited = true;
        clearInterval(this.timer);
    }
}
