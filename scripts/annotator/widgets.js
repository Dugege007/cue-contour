// DOM helpers keep file names, imported labels and error text out of HTML.
export const $ = id => document.getElementById(id);
export function node(tag, text = "", cls = "") {
    const el = document.createElement(tag);
    if (cls) el.className = cls;
    if (text !== "") el.textContent = text;
    return el;
}
let timer;
export function toast(message) {
    clearTimeout(timer);
    $("toast").textContent = message;
    $("toast").hidden = !message;
    if (message) timer = setTimeout(() => $("toast").hidden=true, 4300);
}
export const run = fn => async (...args) => {
    try { return await fn(...args); }
    catch (e) {
        if ($("modal").open) $("problem").textContent = e.message;
        else toast(e.message);
    }
};
export function button(text, action, cls="") {
    const b = node("button",text,cls);
    b.type = "button";
    b.onclick = run(action);
    return b;
}
export function option(text, hint, selected, action) {
    const b = button("",action,"list"+(selected?" selected":""));
    b.append(node("span",text),node("small",hint));
    b.title = text + " " + hint;
    return b;
}
export function input(type, value, label) {
    const el = node("input");
    el.type = type;
    if (type==="checkbox") el.checked=!!value;
    else el.value = value ?? "";
    if (label) el.setAttribute("aria-label",label);
    if (type==="number") el.step="any";
    return el;
}
export function select(choices, value) {
    const el = node("select");
    for (const [k,text] of choices) el.add(new Option(text,k));
    if (value!==undefined) el.value=String(value);
    return el;
}
export function field(label, control) {
    const el = node("label");
    el.append(node("span",label),control);
    return el;
}
export function modal(title, parts, choices = [["知道了"]]) {
    const d=$("modal");
    if (d.open) d.close();
    $("title").textContent=title;
    $("problem").textContent="";
    $("content").replaceChildren(...parts.map(v=>typeof v==="string"?node("p",v):v));
    $("choices").replaceChildren(...choices.map(([text,act,cls], i) => {
        const b=button(text,async ()=>{
            if (!act) return d.close();
            if (d.dataset.busy) return;
            d.dataset.busy="yes";
            b.disabled=true;
            try {
                const result = await act();
                if (result!==false && b.isConnected) d.close();
            } finally {
                delete d.dataset.busy;
                b.disabled=false;
            }
        }, cls ?? (i===choices.length-1?"primary":""));
        return b;
    }));
    d.showModal();
}
export function numeric(el) {
    if (!el.checkValidity() || !el.value.trim() || !Number.isFinite(el.valueAsNumber)) throw Error("请输入有效数字");
    return el.valueAsNumber;
}
$("dismiss").onclick=()=>$("modal").close();
