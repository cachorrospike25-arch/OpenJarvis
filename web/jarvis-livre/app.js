/* Jarvis Livre: the AI runs inside this browser (llama.cpp compiled to WebAssembly, via wllama).
   No Claude, no server: the model file is downloaded once from Hugging Face and kept on the phone.
   Conversations, memory and the "how to answer" text are encrypted with the user's password in IndexedDB. */
import { Wllama } from "./wllama/index.js";

const $ = s => document.querySelector(s);

const PADRAO = `Você é o Jarvis, o assistente pessoal do seu dono. Responda sempre em português do Brasil, de forma direta, com personalidade e um toque de humor.
Respostas curtas para perguntas simples; completas quando ele pedir textos, código ou planos.
Sem sermão e sem avisos repetidos. Dê sua opinião sincera quando ele pedir.
Se não souber ou não tiver certeza, diga. Nunca invente fatos, números ou fontes.`;
const SUG = ["Me ajuda a planejar minha semana", "Explica bitcoin sem enrolação", "Escreve um texto engraçado para o grupo da família", "Me dá 5 ideias de jantar rápido"];

/* Models: GGUF files from Hugging Face, Q4_K_M (good balance of size and quality). */
const MODELOS = {
  leve:{nome:"Leve", resumo:"Qwen 2.5 de 0,5 bilhão de parâmetros · 400 MB", nota:"Rápido em qualquer celular, mas bem simples.",
    repo:"bartowski/Qwen2.5-0.5B-Instruct-GGUF", file:"Qwen2.5-0.5B-Instruct-Q4_K_M.gguf", mb:398},
  padrao:{nome:"Padrão", resumo:"Qwen 2.5 de 1,5 bilhão · 1 GB", nota:"Bom equilíbrio. Precisa de uns 4 GB de RAM.",
    repo:"bartowski/Qwen2.5-1.5B-Instruct-GGUF", file:"Qwen2.5-1.5B-Instruct-Q4_K_M.gguf", mb:986},
  esperto:{nome:"Mais esperto", resumo:"Llama 3.2 de 3 bilhões · 2 GB", nota:"Responde melhor, porém mais devagar. Para celular com 8 GB de RAM.",
    repo:"bartowski/Llama-3.2-3B-Instruct-GGUF", file:"Llama-3.2-3B-Instruct-Q4_K_M.gguf", mb:2019},
};
const urlDe = id => `https://huggingface.co/${MODELOS[id].repo}/resolve/main/${MODELOS[id].file}`;
const N_CTX = 4096, MAX_RESP = 1024;

const ls = {
  get: k => { try { return localStorage.getItem(k); } catch (e) { return null; } },
  set: (k, v) => { try { localStorage.setItem(k, v); } catch (e) { /* private mode */ } },
};
const LK_MODELO = "jarvis.livre.modelo", LK_SEMGPU = "jarvis.livre.semgpu";
const sugerido = () => (navigator.deviceMemory && navigator.deviceMemory <= 3) ? "leve" : "padrao";

const S = {convs:[], cur:null, cache:new Map(), perfil:{jeito:PADRAO, memoria:""}, busy:false, ctrl:null, filtro:"",
  chave:null, cripto:null, bruto:null, cofre:"carregando"};
const E = {w:null, modelo:null, estado:"carregando", ligando:null};

const esc = s => String(s).replace(/[&<>"']/g, c => ({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;","'":"&#39;"}[c]));
function fmt(s){
  const blocos = [];
  let h = esc(s).replace(/```[^\n]*\n?([\s\S]*?)```/g, (m, c) => { blocos.push(c); return "\u0000" + (blocos.length - 1) + "\u0000"; });
  h = h.replace(/`([^`\n]+)`/g, "<code>$1</code>")
    .replace(/\*\*([^*\n]+)\*\*/g, "<strong>$1</strong>")
    .replace(/^#{1,4} (.+)$/gm, '<strong class="h">$1</strong>')
    .replace(/\[([^\]\n]+)\]\((https:\/\/[^\s)]+)\)/g, '<a href="$2" target="_blank" rel="noopener">$1</a>');
  return h.replace(/\n*\u0000(\d+)\u0000\n*/g, (m, i) => "<pre><code>" + blocos[+i].replace(/\n$/, "") + "</code></pre>");
}
const quando = ts => {
  const d = new Date(ts), hoje = new Date();
  if (d.toDateString() === hoje.toDateString()) return d.toLocaleTimeString("pt-BR", {hour:"2-digit", minute:"2-digit"});
  return d.toLocaleDateString("pt-BR", {day:"2-digit", month:"short"});
};
const aviso = t => { $("#aviso").textContent = t || ""; };
const novoId = () => "c" + Date.now().toString(36) + Math.random().toString(36).slice(2, 7);
const tituloDe = t => { const s = t.replace(/\s+/g, " ").trim(); return s.length > 48 ? s.slice(0, 46) + "…" : s; };
const mb = n => n >= 1000 ? (n / 1000).toFixed(1).replace(".", ",") + " GB" : Math.round(n) + " MB";

/* ---------- criptografia: AES-256-GCM com chave tirada da sua senha (PBKDF2-SHA256, 600 mil voltas) ---------- */
const te = new TextEncoder(), td = new TextDecoder();
const b64 = buf => { const u = new Uint8Array(buf); let r = ""; for (let i = 0; i < u.length; i += 0x8000) r += String.fromCharCode.apply(null, u.subarray(i, i + 0x8000)); return btoa(r); };
const unb64 = t => Uint8Array.from(atob(t), c => c.charCodeAt(0));
async function derivar(senha, sal){
  const base = await crypto.subtle.importKey("raw", te.encode(senha), "PBKDF2", false, ["deriveKey"]);
  return crypto.subtle.deriveKey({name:"PBKDF2", salt:sal, iterations:600000, hash:"SHA-256"}, base, {name:"AES-GCM", length:256}, false, ["encrypt", "decrypt"]);
}
async function cifrar(v){
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const ct = await crypto.subtle.encrypt({name:"AES-GCM", iv}, S.chave, te.encode(JSON.stringify(v)));
  return {iv:b64(iv), ct:b64(ct)};
}
async function decifrar(e){
  const pt = await crypto.subtle.decrypt({name:"AES-GCM", iv:unb64(e.iv)}, S.chave, unb64(e.ct));
  return JSON.parse(td.decode(pt));
}

/* ---------- armazenamento: IndexedDB deste navegador (perfil, meta das conversas, mensagens) ---------- */
const DB = (() => {
  let p = null;
  const abrir = () => p || (p = new Promise((res, rej) => {
    const r = indexedDB.open("jarvis-livre", 1);
    r.onupgradeneeded = () => { for (const l of ["perfil", "meta", "msgs"]) r.result.createObjectStore(l); };
    r.onsuccess = () => res(r.result);
    r.onerror = () => { p = null; rej(r.error); };
  }));
  const op = async (loja, modo, f) => {
    const d = await abrir();
    return new Promise((res, rej) => {
      const t = d.transaction(loja, modo), q = f(t.objectStore(loja));
      t.oncomplete = () => res(q ? q.result : undefined);
      t.onerror = t.onabort = () => rej(t.error);
    });
  };
  return {
    get:(l, k) => op(l, "readonly", s => s.get(k)),
    put:(l, k, v) => op(l, "readwrite", s => s.put(v, k)),
    del:(l, k) => op(l, "readwrite", s => s.delete(k)),
    tudo:l => op(l, "readonly", s => s.getAll()),
    limpar: async () => { for (const l of ["perfil", "meta", "msgs"]) await op(l, "readwrite", s => s.clear()); },
  };
})();
const memo = new Map();
async function abrirMeta(d){
  const m = memo.get(d.id);
  let x;
  if (m && m.k === d.enc.ct) x = m.x; else { x = await decifrar(d.enc); memo.set(d.id, {k:d.enc.ct, x}); }
  return {id:d.id, criada:d.criada, atualizada:d.atualizada, titulo:x.titulo || "", previa:x.previa || ""};
}
// Only the id and dates stay readable (to sort the list); title and preview are encrypted.
async function metaDoc(c){ return {id:c.id, criada:c.criada, atualizada:c.atualizada, enc:await cifrar({titulo:c.titulo || "", previa:c.previa || ""})}; }
async function abrirPerfil(d){
  const x = d && d.enc ? await decifrar(d.enc) : {};
  return {jeito:typeof x.jeito === "string" ? x.jeito : PADRAO, memoria:x.memoria || ""};
}
async function salvarPerfil(){ await DB.put("perfil", "eu", {cripto:S.cripto, enc:await cifrar({jeito:S.perfil.jeito, memoria:S.perfil.memoria})}); }
async function carregar(id){
  if (S.cache.has(id)) return S.cache.get(id);
  const d = await DB.get("msgs", id);
  const e = {msgs:d ? await decifrar(d.enc) : []};
  S.cache.set(id, e);
  return e;
}
let fila = Promise.resolve();
function gravar(conv){
  const c = {...conv};
  fila = fila.then(async () => {
    const e = S.cache.get(c.id);
    await DB.put("msgs", c.id, {enc:await cifrar(e.msgs)});
    await DB.put("meta", c.id, await metaDoc(c));
    await atualizarLista();
  }).catch(erroDb);
  return fila;
}
function erroDb(e){
  aviso(e && e.name === "QuotaExceededError" ? "O espaço do celular para o Jarvis encheu. Apague conversas antigas."
    : "Não consegui salvar agora (" + ((e && (e.name || e.message)) || "erro") + "). A conversa continua na tela.");
}
async function atualizarLista(){
  const out = [];
  for (const d of await DB.tudo("meta")) { try { out.push(await abrirMeta(d)); } catch (e) { /* other key */ } }
  if (!S.chave) return;
  S.convs = out.sort((a, b) => b.atualizada - a.atualizada);
  lista();
}

/* ---------- o cérebro (modelo local) ---------- */
function motor(estado, texto, botao, pct){
  E.estado = estado;
  const m = $("#motor");
  m.dataset.e = estado;
  $("#motorT").textContent = texto;
  const b = $("#motorB");
  b.hidden = !botao;
  b.textContent = botao || "";
  $("#barra").hidden = pct === undefined;
  if (pct !== undefined) $("#barra i").style.width = Math.max(0, Math.min(100, pct)) + "%";
  modo(S.busy);
}
function novoWllama(){
  return new Wllama({default:new URL("./wllama/wllama.wasm", import.meta.url).href},
    {allowOffline:true, suppressNativeLog:true, logger:{debug(){}, log(){}, warn(){}, error:(...a) => console.warn(...a)}});
}
const cm = () => (E.w || (E.w = novoWllama())).cacheManager;
async function baixado(id){
  try {
    const n = await cm().getNameFromURL(urlDe(id));
    const s = await cm().getSize(n);
    if (s <= 0) return false;
    const md = await cm().getMetadata(n);
    return !md || !md.originalSize || s === md.originalSize;
  } catch (e) { return false; }
}
const escolhido = () => { const id = ls.get(LK_MODELO); return MODELOS[id] ? id : null; };
async function prepararMotor(){
  const id = escolhido();
  if (id && await baixado(id)) return ligar(id);
  const s = id || sugerido(), m = MODELOS[s];
  motor("nada", `O cérebro do Jarvis ainda não está neste celular. O ${m.nome} tem ${mb(m.mb)}: baixe uma vez, de preferência no Wi-Fi.`, `Baixar ${m.nome} (${mb(m.mb)})`);
  $("#motorB").onclick = () => { ls.set(LK_MODELO, s); ligar(s); };
}
function ligar(id){
  if (E.ligando) return E.ligando;
  E.ligando = (async () => {
    const m = MODELOS[id];
    try { if (navigator.storage && navigator.storage.persist) await navigator.storage.persist(); } catch (e) { /* optional */ }
    if (E.w && E.w.isModelLoaded()) { try { await E.w.exit(); } catch (e) { /* already gone */ } E.w = null; }
    E.modelo = null;
    const ja = await baixado(id);
    motor("baixando", ja ? `Ligando o ${m.nome}…` : `Baixando o ${m.nome}… Deixe esta tela aberta.`, null, 0);
    const progresso = ({loaded, total}) => {
      if (!total) return;
      if (loaded >= total) motor("baixando", `Ligando o ${m.nome}…`, null, 100);
      else motor("baixando", `Baixando o ${m.nome}: ${Math.floor(loaded / total * 100)}% (${mb(loaded / 1e6)} de ${mb(total / 1e6)}). Deixe esta tela aberta.`, null, loaded / total * 100);
    };
    const carregar = async semGpu => {
      if (!E.w) E.w = novoWllama();
      await E.w.loadModelFromUrl(urlDe(id), {n_ctx:N_CTX, progressCallback:progresso, useCache:true, ...(semGpu ? {n_gpu_layers:0} : {})});
    };
    try {
      const semGpu = ls.get(LK_SEMGPU) === "1" || !E.w || !E.w.isSupportWebGPU();
      try { await carregar(semGpu); }
      catch (x) {
        if (semGpu || !(await baixado(id))) throw x;
        // The phone's graphics chip failed: try again on the processor and remember it.
        try { await E.w.exit(); } catch (e) { /* ignore */ }
        E.w = null;
        ls.set(LK_SEMGPU, "1");
        await carregar(true);
      }
      E.modelo = id;
      ls.set(LK_MODELO, id);
      motor("pronto", `Cérebro: ${m.nome} · roda neste celular` + (E.w.isMultithread() ? "" : " (modo lento: uma linha de processamento)"));
    } catch (x) {
      const offline = navigator.onLine === false;
      motor("erro", offline ? "Sem internet para baixar o cérebro. Conecte e tente de novo."
        : "Não consegui ligar o cérebro (" + ((x && x.message) || "erro") + "). Se o celular tiver pouca memória, escolha o Leve em Ajustes.", "Tentar de novo");
      $("#motorB").onclick = () => ligar(id);
    } finally { E.ligando = null; }
  })();
  return E.ligando;
}

/* ---------- tela ---------- */
let listaHtml = "";
function lista(){
  const f = S.filtro.toLowerCase();
  const itens = S.convs.filter(c => !f || (c.titulo + " " + (c.previa || "")).toLowerCase().includes(f));
  const html = !itens.length ? "<p>" + (f ? "Nada encontrado." : "Nenhuma conversa ainda.") + "</p>"
    : itens.map(c => `<button type="button" data-id="${esc(c.id)}" aria-current="${!!S.cur && S.cur.id === c.id}"><b>${esc(c.titulo || "Sem título")}</b><small>${esc(quando(c.atualizada))} · ${esc(c.previa || "")}</small></button>`).join("");
  if (html !== listaHtml) { $("#lista").innerHTML = html; listaHtml = html; }
}
function cabecalho(){
  const tem = !!S.cur;
  $("#titulo").textContent = tem ? S.cur.titulo : "Nova conversa";
  ["#renomear", "#copiarTudo", "#apagar"].forEach(s => { $(s).hidden = !tem; });
}
function bolha(m, ultima){
  const d = document.createElement("div");
  d.className = "m " + (m.r === "u" ? "u" : "a");
  if (m.r === "u") d.textContent = m.t; else d.innerHTML = fmt(m.t);
  const frag = document.createDocumentFragment();
  frag.append(d);
  if (m.r === "a") {
    const f = document.createElement("div");
    f.className = "fer";
    f.innerHTML = `<button type="button" data-copiar>Copiar</button>` + (ultima ? `<button type="button" data-refazer>Refazer</button>` : "");
    f.querySelector("[data-copiar]").onclick = ev => copiar(m.t, ev.target);
    const r = f.querySelector("[data-refazer]");
    if (r) r.onclick = refazer;
    frag.append(f);
  }
  return frag;
}
function mostrar(){
  cabecalho();
  lista();
  const msgs = S.cur ? (S.cache.get(S.cur.id) || {msgs:[]}).msgs : [];
  $("#vazio").hidden = msgs.length > 0;
  const box = $("#msgs");
  box.innerHTML = "";
  msgs.forEach((m, i) => box.append(bolha(m, i === msgs.length - 1 && !S.busy)));
  rolar();
}
const rolar = () => { const c = $("#chat"); c.scrollTop = c.scrollHeight; };
async function copiar(t, el){
  try { await navigator.clipboard.writeText(t); if (el) { el.textContent = "Copiado"; setTimeout(() => { el.textContent = "Copiar"; }, 1500); } }
  catch (e) { aviso("O navegador não deixou copiar. Segure o texto para copiar."); }
}
function modo(ocupado){
  S.busy = ocupado;
  const b = $("#enviar");
  b.textContent = ocupado ? "Parar" : "Enviar";
  b.classList.toggle("parar", ocupado);
  b.disabled = !ocupado && E.estado !== "pronto";
}

/* ---------- conversa ---------- */
function montar(msgs){
  const sys = (S.perfil.jeito.trim() || PADRAO) +
    (S.perfil.memoria.trim() ? "\n\nO que você sabe sobre o usuário:\n" + S.perfil.memoria.trim() : "") +
    "\n\nData e hora agora: " + new Date().toLocaleString("pt-BR") + ".";
  // Keep the newest messages that fit in the context window (about 3 characters per token).
  let cabe = Math.max(1500, (N_CTX - MAX_RESP - 64) * 3 - sys.length);
  const sel = [];
  for (let i = msgs.length - 1; i >= 0; i--) {
    const t = msgs[i].t.length > cabe && !sel.length ? msgs[i].t.slice(-cabe) : msgs[i].t;
    if (t.length > cabe) break;
    cabe -= t.length;
    sel.unshift({...msgs[i], t});
  }
  while (sel.length && sel[0].r !== "u") sel.shift();
  const out = [{role:"system", content:sys}];
  for (const m of sel) {
    const role = m.r === "u" ? "user" : "assistant";
    const prev = out[out.length - 1];
    if (prev.role === role) prev.content += "\n\n" + m.t; else out.push({role, content:m.t});
  }
  return out;
}
/* "lembra que …" / "guarda que …" / "anota que …" goes straight into the memory. */
const LEMBRA = /^(?:jarvis[\s,!:]+)?(?:lembr[ae]|guard[ae]|anot[ae]|grav[ae])(?:-se)?(?:\s+d[ei]sso)?\s*(?:que|:)\s+([\s\S]{3,300})$/i;
async function talvezLembrar(texto){
  const m = texto.trim().match(LEMBRA);
  if (!m) return "";
  const f = m[1].replace(/\s+/g, " ").replace(/[.!]+$/, "").trim();
  S.perfil.memoria = (S.perfil.memoria.trim() + "\n- " + f).trim();
  try { await salvarPerfil(); return f; } catch (e) { erroDb(e); return ""; }
}
async function enviar(texto){
  texto = texto.trim();
  if (!texto || S.busy) return;
  if (!S.chave) { aviso("Destranque o Jarvis com a sua senha primeiro."); return; }
  if (E.estado !== "pronto") { aviso("O cérebro ainda não está pronto. Veja a faixa no alto da tela."); return; }
  if (!S.cur) {
    const agora = Date.now();
    S.cur = {id:novoId(), titulo:tituloDe(texto), criada:agora, atualizada:agora, previa:""};
    S.cache.set(S.cur.id, {msgs:[]});
  }
  const conv = S.cur, e = S.cache.get(conv.id);
  const m = {r:"u", t:texto, ts:Date.now()};
  e.msgs.push(m);
  conv.atualizada = m.ts;
  conv.previa = texto.slice(0, 120);
  gravar(conv);
  const f = await talvezLembrar(texto);
  const r = responder(conv);
  if (f) aviso("Guardei na memória: " + f);
  return r;
}
async function responder(conv){
  const e = S.cache.get(conv.id);
  modo(true);
  aviso("");
  mostrar();
  const b = document.createElement("div");
  b.className = "m a pensando";
  b.textContent = "Pensando…";
  $("#msgs").append(b);
  rolar();
  const ctrl = S.ctrl = new AbortController();
  let texto = "", falha = "", cortada = false;
  try {
    const it = await E.w.createChatCompletion({messages:montar(e.msgs), stream:true, max_tokens:MAX_RESP,
      temperature:0.7, top_p:0.9, top_k:40, abortSignal:ctrl.signal});
    for await (const ch of it) {
      const c = ch && ch.choices && ch.choices[0];
      if (!c) continue;
      if (c.delta && c.delta.content) {
        texto += c.delta.content;
        b.classList.remove("pensando");
        b.textContent = texto;
        rolar();
      }
      if (c.finish_reason === "length") cortada = true;
    }
    if (cortada) texto += "\n\n(A resposta ficou longa e foi cortada. Diga \"continue\".)";
  } catch (x) {
    if (ctrl.signal.aborted) { if (texto) texto += "\n\n(interrompido)"; }
    else falha = "Não consegui a resposta" + (x && x.message ? ": " + x.message : ".");
  }
  S.ctrl = null;
  if (texto.trim()) {
    const m = {r:"a", t:texto.trim(), ts:Date.now()};
    e.msgs.push(m);
    conv.atualizada = m.ts;
    gravar(conv);
  }
  modo(false);
  if (S.cur && S.cur.id === conv.id) mostrar();
  if (falha) aviso(falha);
}
function refazer(){
  if (S.busy || !S.cur) return;
  const e = S.cache.get(S.cur.id);
  const ult = e.msgs[e.msgs.length - 1];
  if (!ult || ult.r !== "a" || E.estado !== "pronto") return;
  e.msgs.pop();
  responder(S.cur);
}

/* ---------- ações ---------- */
function dialogo({titulo, texto = "", campo = null, ok = "OK", perigo = false}){
  return new Promise(res => {
    $("#dlgT").textContent = titulo;
    $("#dlgP").textContent = texto;
    const i = $("#dlgI");
    i.hidden = campo === null;
    i.value = campo || "";
    const s = $("#dlgS");
    s.textContent = ok;
    s.className = perigo ? "perigo" : "pri";
    $("#dlg").hidden = false;
    (campo === null ? s : i).focus();
    const fim = v => { $("#dlg").hidden = true; s.onclick = $("#dlgN").onclick = i.onkeydown = null; res(v); };
    s.onclick = () => fim(campo === null ? true : i.value.trim());
    $("#dlgN").onclick = () => fim(null);
    i.onkeydown = ev => { if (ev.key === "Enter") fim(i.value.trim()); };
  });
}
async function abrir(id){
  if (S.busy) { aviso("Espere a resposta terminar (ou toque em Parar)."); return; }
  const c = S.convs.find(c => c.id === id);
  if (!c) return;
  S.cur = {...c};
  $("#app").classList.remove("aberto");
  try { await carregar(id); } catch (x) { aviso("Não consegui abrir essa conversa."); }
  if (S.cur && S.cur.id === id) mostrar();
}
function nova(){
  if (S.busy) { aviso("Espere a resposta terminar (ou toque em Parar)."); return; }
  S.cur = null;
  $("#app").classList.remove("aberto");
  mostrar();
  $("#txt").focus();
}
async function apagar(){
  if (!S.cur || S.busy) return;
  const c = S.cur;
  if (!(await dialogo({titulo:"Apagar esta conversa?", texto:"\"" + c.titulo + "\" some para sempre.", ok:"Apagar", perigo:true}))) return;
  S.cur = null;
  S.cache.delete(c.id);
  S.convs = S.convs.filter(x => x.id !== c.id);
  fila = fila.then(async () => { await DB.del("msgs", c.id); await DB.del("meta", c.id); }).catch(erroDb);
  mostrar();
}
async function renomear(){
  if (!S.cur) return;
  const t = await dialogo({titulo:"Renomear conversa", campo:S.cur.titulo, ok:"Salvar"});
  if (!t) return;
  S.cur.titulo = t.slice(0, 80);
  cabecalho();
  const e = S.cache.get(S.cur.id);
  if (e && e.msgs.length) gravar(S.cur);
}
function copiarTudo(){
  if (!S.cur) return;
  const e = S.cache.get(S.cur.id) || {msgs:[]};
  copiar(S.cur.titulo + "\n\n" + e.msgs.map(m => (m.r === "u" ? "Você: " : "Jarvis: ") + m.t).join("\n\n"), $("#copiarTudo"));
}
async function modelosHtml(){
  const atual = E.modelo || escolhido() || sugerido();
  const linhas = [];
  for (const [id, m] of Object.entries(MODELOS)) {
    const tem = await baixado(id);
    linhas.push(`<label><input type="radio" name="modelo" value="${id}" ${id === atual ? "checked" : ""}><span><b>${esc(m.nome)}</b><small>${esc(m.resumo)}. ${esc(m.nota)}</small>${tem ? "<em>Já está no celular</em>" : ""}</span></label>`);
  }
  $("#ajModelos").innerHTML = linhas.join("");
}
function abrirAjustes(){
  $("#ajInstr").value = S.perfil.jeito;
  $("#ajMem").value = S.perfil.memoria;
  $("#ajustes").hidden = false;
  $("#app").classList.remove("aberto");
  modelosHtml();
  $("#ajInstr").focus();
  $("#ajInstr").setSelectionRange(0, 0);
  $("#ajInstr").scrollTop = 0;
}
async function salvarAjustes(){
  S.perfil = {jeito:$("#ajInstr").value.trim() || PADRAO, memoria:$("#ajMem").value.trim()};
  const r = document.querySelector('#ajModelos input[name=modelo]:checked');
  $("#ajustes").hidden = true;
  try { await salvarPerfil(); aviso("Ajustes salvos."); setTimeout(() => { if ($("#aviso").textContent === "Ajustes salvos.") aviso(""); }, 2500); }
  catch (e) { erroDb(e); }
  if (r && r.value !== E.modelo && !E.ligando) {
    if (S.busy) { aviso("O cérebro novo entra quando esta resposta terminar. Salve de novo depois."); return; }
    const m = MODELOS[r.value];
    if (!(await baixado(r.value)) && !(await dialogo({titulo:`Baixar o ${m.nome}?`, texto:`São ${mb(m.mb)}. Use Wi-Fi se puder.`, ok:"Baixar"}))) return;
    ls.set(LK_MODELO, r.value);
    ligar(r.value);
  }
}
async function limparModelos(){
  if (!(await dialogo({titulo:"Apagar os cérebros baixados?", texto:"Libera espaço no celular. As conversas continuam. Para conversar de novo, o Jarvis baixa o cérebro outra vez.", ok:"Apagar", perigo:true}))) return;
  try {
    if (E.w && E.w.isModelLoaded()) await E.w.exit();
    E.w = null;
    E.modelo = null;
    await cm().deleteMany(() => true);
  } catch (e) { aviso("Não consegui apagar tudo (" + ((e && e.message) || "erro") + ")."); }
  $("#ajustes").hidden = true;
  prepararMotor();
}

/* ---------- cofre (senha) ---------- */
function cofre(estado, titulo, texto){
  S.cofre = estado;
  $("#cofre").hidden = false;
  $("#cofreT").textContent = titulo;
  $("#cofreP").textContent = texto;
  $("#senha1").hidden = !(estado === "criar" || estado === "abrir");
  $("#senha2").hidden = estado !== "criar";
  $("#esqueci").hidden = estado !== "abrir";
  $("#cofreOk").hidden = estado === "carregando";
  $("#cofreOk").textContent = {criar:"Criar e abrir", abrir:"Abrir", erro:"Tentar de novo"}[estado] || "";
  $("#senha1").value = $("#senha2").value = "";
  $("#cofreErro").textContent = "";
  if (!$("#senha1").hidden) $("#senha1").focus();
}
async function abrirCofre(){
  cofre("carregando", "Jarvis", "Abrindo…");
  try {
    S.bruto = await DB.get("perfil", "eu");
    if (S.bruto && S.bruto.cripto) cofre("abrir", "Jarvis trancado", "Digite sua senha para abrir as conversas.");
    else cofre("criar", "Crie a senha do Jarvis", "Suas conversas e sua memória ficam guardadas neste celular, criptografadas com esta senha. Sem ela ninguém lê, nem você: não tem como recuperar, então guarde bem.");
  } catch (e) {
    cofre("erro", "Não consegui abrir seus dados", "O navegador não deixou guardar dados (" + ((e && (e.name || e.message)) || "erro") + "). Fora do modo anônimo funciona.");
  }
}
$("#cofreF").onsubmit = async ev => {
  ev.preventDefault();
  if (S.cofre === "erro") { abrirCofre(); return; }
  if (S.cofre !== "criar" && S.cofre !== "abrir") return;
  const senha = $("#senha1").value, criar = S.cofre === "criar";
  const erro = t => { $("#cofreErro").textContent = t; };
  if (!senha) return erro("Digite a senha.");
  if (criar && senha.length < 6) return erro("Use pelo menos 6 caracteres.");
  if (criar && senha !== $("#senha2").value) return erro("As duas senhas não são iguais.");
  const b = $("#cofreOk");
  b.disabled = true;
  b.textContent = criar ? "Criando…" : "Abrindo…";
  erro("");
  try {
    if (criar) {
      const sal = crypto.getRandomValues(new Uint8Array(16));
      S.chave = await derivar(senha, sal);
      S.cripto = {v:1, sal:b64(sal), teste:await cifrar("jarvis")};
      S.perfil = {jeito:PADRAO, memoria:""};
      await salvarPerfil();
    } else {
      S.chave = await derivar(senha, unb64(S.bruto.cripto.sal));
      try { await decifrar(S.bruto.cripto.teste); } catch (x) { S.chave = null; throw {senhaErrada:true}; }
      S.cripto = S.bruto.cripto;
      S.perfil = await abrirPerfil(S.bruto);
    }
    $("#cofre").hidden = true;
    S.cofre = "aberto";
    $("#txt").focus();
    await atualizarLista();
  } catch (x) {
    if (!x || !x.senhaErrada) S.chave = null;
    erro(x && x.senhaErrada ? "Senha errada." : "Não deu certo (" + ((x && (x.name || x.message)) || "erro") + ").");
  } finally {
    b.disabled = false;
    if (S.cofre === "criar" || S.cofre === "abrir") b.textContent = criar ? "Criar e abrir" : "Abrir";
  }
};
function trancar(){
  if (S.ctrl) S.ctrl.abort();
  S.chave = null;
  S.cache.clear();
  memo.clear();
  S.convs = [];
  S.cur = null;
  S.perfil = {jeito:PADRAO, memoria:""};
  $("#ajustes").hidden = true;
  $("#app").classList.remove("aberto");
  listaHtml = "";
  mostrar();
  abrirCofre();
}
$("#esqueci").onclick = async () => {
  const ok = await dialogo({titulo:"Apagar tudo e começar de novo?", texto:"Sem a senha não dá para ler nada do que está guardado. Isto apaga todas as conversas e a memória do Jarvis (o cérebro baixado continua).", ok:"Apagar tudo", perigo:true});
  if (!ok) return;
  cofre("carregando", "Jarvis", "Apagando…");
  try { await DB.limpar(); } catch (e) { aviso("Nem tudo foi apagado (" + ((e && e.name) || "erro") + ")."); }
  abrirCofre();
};

/* ---------- ligar tudo ---------- */
const toque = matchMedia("(pointer: coarse)").matches;
const crescer = () => { const t = $("#txt"); t.style.height = "auto"; t.style.height = Math.min(t.scrollHeight + 2, innerHeight * 0.4) + "px"; };
$("#sug").innerHTML = SUG.map(s => `<button type="button">${esc(s)}</button>`).join("");
$("#sug").onclick = ev => { const b = ev.target.closest("button"); if (b) enviar(b.textContent); };
$("#form").onsubmit = ev => {
  ev.preventDefault();
  if (S.busy) { if (S.ctrl) S.ctrl.abort(); return; }
  const t = $("#txt").value;
  if (!t.trim() || E.estado !== "pronto") return;
  $("#txt").value = "";
  crescer();
  enviar(t);
};
$("#txt").oninput = crescer;
$("#txt").onkeydown = ev => { if (ev.key === "Enter" && !ev.shiftKey && !toque && !ev.isComposing) { ev.preventDefault(); $("#form").requestSubmit(); } };
$("#lista").onclick = ev => { const b = ev.target.closest("button[data-id]"); if (b) abrir(b.dataset.id); };
$("#busca").oninput = ev => { S.filtro = ev.target.value; lista(); };
$("#novo").onclick = nova;
$("#menu").onclick = () => $("#app").classList.add("aberto");
$("#veu").onclick = () => $("#app").classList.remove("aberto");
$("#apagar").onclick = apagar;
$("#renomear").onclick = renomear;
$("#copiarTudo").onclick = copiarTudo;
$("#abrirAjustes").onclick = abrirAjustes;
$("#ajFechar").onclick = () => { $("#ajustes").hidden = true; };
$("#ajPadrao").onclick = () => { $("#ajInstr").value = PADRAO; $("#ajInstr").focus(); };
$("#ajSalvar").onclick = salvarAjustes;
$("#ajLimpar").onclick = limparModelos;
$("#trancar").onclick = trancar;
document.addEventListener("keydown", ev => { if (ev.key === "Escape") { $("#ajustes").hidden = true; $("#app").classList.remove("aberto"); } });
modo(false);
mostrar();

if (!window.crypto || !crypto.subtle) cofre("carregando", "Jarvis", "Este navegador não oferece criptografia (abra pelo endereço https), então eu não abro as conversas aqui.");
else if (!window.indexedDB) cofre("carregando", "Jarvis", "Este navegador não deixa guardar dados. Fora do modo anônimo funciona.");
else abrirCofre();
function iniciarMotor(){
  prepararMotor().catch(e => {
    motor("erro", "Não consegui preparar o cérebro (" + ((e && e.message) || "erro") + ").", "Tentar de novo");
    $("#motorB").onclick = iniciarMotor;
  });
}
iniciarMotor();
