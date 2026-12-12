/* Jarvis pelo Chrome: the shortcuts of the Android Jarvis, ported to the browser.
   rotear() recognizes the common requests (time, date, weather, search, timer, flashlight,
   open an app, a saved login, VPN) and answers them without the AI, in milliseconds.
   Everything else goes to the model. No DOM here: app.js does the screen, so this file
   is also tested on its own with Node (teste-ferramentas.mjs). */

/* ---------- texto ---------- */
export const dobrar = s => String(s).normalize("NFD").replace(/\p{Mn}+/gu, "").toLowerCase();
const WAKE = /^\s*(?:ok\s+|ei\s+|e ai\s+|oi\s+)?jarvis[\s,!:.]*/;
export function semNome(t){
  const f = dobrar(t), m = f.match(WAKE);
  if (!m) return t.trim();
  return (f.length === t.length ? t.slice(m[0].length) : f.slice(m[0].length)).trim();
}

const UNID = {zero:0, um:1, uma:1, dois:2, duas:2, tres:3, quatro:4, cinco:5, seis:6, sete:7, oito:8, nove:9};
const DEZ = {dez:10, onze:11, doze:12, treze:13, quatorze:14, catorze:14, quinze:15, dezesseis:16, dezessete:17, dezoito:18, dezenove:19};
const DEZENAS = {vinte:20, trinta:30, quarenta:40, cinquenta:50, sessenta:60, setenta:70, oitenta:80, noventa:90};
/* "sete e meia" -> "7 e meia", "vinte e cinco minutos" -> "25 minutos" (folded text in, folded text out). */
export function digitos(t){
  const w = t.split(/\s+/).filter(Boolean), out = [];
  for (let i = 0; i < w.length; i++) {
    if (DEZENAS[w[i]] !== undefined) {
      let v = DEZENAS[w[i]];
      if (w[i + 1] === "e" && UNID[w[i + 2]] > 0) { v += UNID[w[i + 2]]; i += 2; }
      out.push(String(v));
    } else if (DEZ[w[i]] !== undefined) out.push(String(DEZ[w[i]]));
    else if (UNID[w[i]] !== undefined && !(w[i] === "uma" && w[i + 1] && !/^(hora|horas|minuto|minutos|segundo|segundos)$/.test(w[i + 1]) && w[i - 1] !== "as" && w[i - 1] !== "a")) out.push(String(UNID[w[i]]));
    else out.push(w[i]);
  }
  return out.join(" ");
}

/* ---------- hora e data ---------- */
const MESES = ["janeiro", "fevereiro", "março", "abril", "maio", "junho", "julho", "agosto", "setembro", "outubro", "novembro", "dezembro"];
const SEMANA = ["domingo", "segunda-feira", "terça-feira", "quarta-feira", "quinta-feira", "sexta-feira", "sábado"];
export const fraseHora = d => { const h = d.getHours(), hm = h + ":" + String(d.getMinutes()).padStart(2, "0"); return (h === 1 ? "É " : "São ") + hm + "."; };
export const fraseData = d => `Hoje é ${SEMANA[d.getDay()]}, ${d.getDate()} de ${MESES[d.getMonth()]} de ${d.getFullYear()}.`;

/* "6 e meia", "7:15", "7 horas", "meio dia", "8 da noite" -> [hora, minuto] */
export function relogio(t){
  if (/\bmeio dia\b/.test(t)) return [12, /\bmeio dia e meia\b/.test(t) ? 30 : 0];
  if (/\bmeia noite\b/.test(t)) return [0, /\bmeia noite e meia\b/.test(t) ? 30 : 0];
  const re = /\b(as |para |pra |a )?(\d{1,2})(?:\s*(?::|h|horas?)\s*(\d{1,2})?)?(?:\s+e\s+(meia|\d{1,2})(?:\s+minutos?)?)?\b/g;
  const cand = [];
  for (const m of t.matchAll(re)) {
    if (+m[2] > 23) continue;
    if (/^\s*(alarme|despertador)/.test(t.slice(m.index + m[0].length))) continue;
    cand.push(m);
  }
  const m = cand.find(c => c[1]) || cand[0];
  if (!m) return null;
  let h = +m[2];
  const min = m[3] ? +m[3] : m[4] === "meia" ? 30 : m[4] ? +m[4] : 0;
  if (min > 59) return null;
  if (h >= 1 && h <= 11 && /\b(da tarde|da noite)\b/.test(t)) h += 12;
  if (h === 12 && /\b(da madrugada|da noite)\b/.test(t)) h = 0;
  return [h, min];
}
/* "5 minutos", "meia hora", "1 hora e 30 minutos", "90 segundos" -> segundos */
export function duracao(t){
  let total = 0, achou = false;
  if (/\bmeia hora\b/.test(t)) { total += 1800; achou = true; }
  for (const m of t.matchAll(/(\d+)\s*(segundos?|minutos?|min|horas?|h)\b/g)) {
    const n = +m[1];
    total += m[2].startsWith("seg") ? n : m[2].startsWith("min") ? n * 60 : n * 3600;
    achou = true;
  }
  if (/\be meia\b/.test(t) && /\bhoras?\b/.test(t)) total += 1800;
  return achou && total >= 1 && total <= 86400 ? total : null;
}
export function falarDuracao(s){
  const h = Math.floor(s / 3600), m = Math.floor(s % 3600 / 60), seg = s % 60, p = [];
  if (h) p.push(h + (h === 1 ? " hora" : " horas"));
  if (m) p.push(m + (m === 1 ? " minuto" : " minutos"));
  if (seg) p.push(seg + (seg === 1 ? " segundo" : " segundos"));
  return p.join(" e ");
}

/* ---------- apps: abrir pelo Chrome ----------
   Chrome can only start an app through a link the app accepts. Most big apps accept their own
   website address, so the link goes to the app when it is installed and to the site when it is not.
   For any other app, the Play Store page has an "Abrir" button. */
export const APPS = [
  {nome:"WhatsApp", chaves:["whatsapp", "zap", "wpp"], pkg:"com.whatsapp", web:"https://wa.me/"},
  {nome:"Instagram", chaves:["instagram", "insta"], pkg:"com.instagram.android", web:"https://www.instagram.com/"},
  {nome:"YouTube", chaves:["youtube"], pkg:"com.google.android.youtube", web:"https://www.youtube.com/"},
  {nome:"Facebook", chaves:["facebook", "face"], pkg:"com.facebook.katana", web:"https://www.facebook.com/"},
  {nome:"TikTok", chaves:["tiktok", "tik tok"], pkg:"com.zhiliaoapp.musically", web:"https://www.tiktok.com/"},
  {nome:"Spotify", chaves:["spotify"], pkg:"com.spotify.music", web:"https://open.spotify.com/"},
  {nome:"Telegram", chaves:["telegram"], pkg:"org.telegram.messenger", web:"https://t.me/"},
  {nome:"X (Twitter)", chaves:["twitter", "x"], pkg:"com.twitter.android", web:"https://x.com/"},
  {nome:"Gmail", chaves:["gmail", "email", "e-mail"], pkg:"com.google.android.gm", web:"https://mail.google.com/"},
  {nome:"Google Maps", chaves:["maps", "mapa", "mapas", "google maps"], pkg:"com.google.android.apps.maps", web:"https://www.google.com/maps"},
  {nome:"Netflix", chaves:["netflix"], pkg:"com.netflix.mediaclient", web:"https://www.netflix.com/"},
  {nome:"Mercado Livre", chaves:["mercado livre"], pkg:"com.mercadolibre", web:"https://www.mercadolivre.com.br/"},
  {nome:"Shopee", chaves:["shopee"], pkg:"com.shopee.br", web:"https://shopee.com.br/"},
  {nome:"iFood", chaves:["ifood"], pkg:"br.com.brainweb.ifood", web:"https://www.ifood.com.br/"},
  {nome:"Uber", chaves:["uber"], pkg:"com.ubercab", web:"https://m.uber.com/"},
  {nome:"Discord", chaves:["discord"], pkg:"com.discord", web:"https://discord.com/app"},
  {nome:"LinkedIn", chaves:["linkedin"], pkg:"com.linkedin.android", web:"https://www.linkedin.com/"},
  {nome:"Pinterest", chaves:["pinterest"], pkg:"com.pinterest", web:"https://br.pinterest.com/"},
  {nome:"Twitch", chaves:["twitch"], pkg:"tv.twitch.android.app", web:"https://www.twitch.tv/"},
  {nome:"Kwai", chaves:["kwai"], pkg:"com.kwai.video", web:"https://www.kwai.com/"},
  {nome:"Relógio", chaves:["relogio", "despertador", "alarme"], pkg:"com.google.android.deskclock"},
];
export const VPNS = [
  {id:"proton", nome:"Proton VPN", pkg:"ch.protonvpn.android"},
  {id:"cloudflare", nome:"1.1.1.1 (Cloudflare)", pkg:"com.cloudflare.onedotonedotonedotone"},
  {id:"windscribe", nome:"Windscribe", pkg:"com.windscribe.vpn"},
  {id:"tunnelbear", nome:"TunnelBear", pkg:"com.tunnelbear.android"},
];
export function acharApp(nome){
  const n = dobrar(nome).replace(/^(o|a|no|na|meu|minha)\s+/, "").replace(/\s+app$/, "").trim();
  if (!n) return null;
  return APPS.find(a => a.chaves.some(c => n === c || (c.length > 2 && (n.startsWith(c + " ") || n.endsWith(" " + c))))) || null;
}
export const lojaUrl = pkg => `intent://details?id=${encodeURIComponent(pkg)}#Intent;scheme=market;package=com.android.vending;S.browser_fallback_url=${encodeURIComponent("https://play.google.com/store/apps/details?id=" + pkg)};end`;
/* Link that opens the app itself (its website address, handed to the app's package). */
export function abrirUrl(app){
  if (!app.web) return lojaUrl(app.pkg);
  const u = new URL(app.web);
  return `intent://${u.host}${u.pathname}#Intent;scheme=https;package=${app.pkg};S.browser_fallback_url=${encodeURIComponent(app.web)};end`;
}

/* ---------- o roteador ---------- */
const R = {
  hora:/\b(que horas|que hora e|horas sao|horas agora|me (diz|diga|fala) as horas|qual (e )?a hora)\b/,
  data:/\b(que dia e hoje|que dia (e )?hoje|hoje e que dia|qual (e )?a data|data de hoje|que data e hoje|dia da semana e hoje)\b/,
  lanternaOn:/\b(liga|ligar|ligue|acende|acender|acenda)\b.*\blanterna\b/,
  lanternaOff:/\b(desliga|desligar|desligue|apaga|apagar|apague)\b.*\blanterna\b/,
  alarme:/\b(alarme|despertador|desperta|me acorda|me acorde|acordar)\b/,
  timer:/\b(timer|temporizador|cronometro|contagem regressiva|me avisa em|me avise em|daqui a)\b/,
  pesquisa:/^(?:pesquis[ae]r?|procur[ae]r?|busc[ae]r?|ve|veja)\s+(?:na internet|no google|na web|online)\s+(?:sobre |por )?(.{2,})$|^(?:pesquis[ae]r?)\s+(?:sobre |por )?(.{2,})$/,
  vpn:/\bvpn\b/,
  vpnOn:/\b(liga|ligar|ligue|ativa|ativar|ative|conecta|conectar|abre|abrir|abra)\b/,
  vpnOff:/\b(desliga|desligar|desligue|desativa|desativar|desconecta|desconectar)\b/,
  login:/^(?:faz|faca|fazer)\s+(?:o\s+)?login\s+(?:no|na|em)\s+(.{2,40})$|^(?:loga|logar|logue|loge)\s+(?:no|na|em)\s+(.{2,40})$|^(?:entra|entrar|entre|abre|abrir|abra)\s+(?:no|na|em|o|a)?\s*(.{2,40}?)\s+(?:com|usando)\s+(?:o\s+|a\s+)?(?:meu\s+|minha\s+)?(?:login|senha|conta)$|^(?:qual (?:e )?(?:o |a )?(?:meu |minha )?(?:login|usuario|senha) d[oae]s?|minha senha d[oae]s?|meu login d[oae]s?)\s+(.{2,40})$/,
  abrir:/^(?:abre|abrir|abra|abri|entra|entrar|entre|vai|va)\s+(?:no|na|o|a|em|pro|pra)?\s*(?:app\s+(?:do|da|de)?\s*)?(.{2,30})$/,
  tempo:/\b(previsao do tempo|como (esta|ta) o tempo|como vai estar o tempo|vai chover|esta chovendo|ta chovendo|temperatura (de |em |la |aqui|hoje|agora|amanha)|quantos graus|clima (de |em |hoje|agora|amanha))/,
};
const NOVA = new Set(["nova conversa", "comecar de novo", "esquece a conversa", "limpar conversa", "limpa a conversa"]);

/* Returns {tipo, ...} or null (null = the AI answers). */
export function rotear(dito, agora = new Date()){
  const bruto = semNome(dito).trim().replace(/[?.!]+$/, "");
  const dob = dobrar(bruto);
  let m = dob.match(R.pesquisa);
  if (m) {
    const g = m[1] !== undefined ? 1 : 2, q = m[g];
    // Keep the user's own spelling (accents) when folding kept the length.
    const ini = dob.length === bruto.length ? dob.lastIndexOf(q) : -1;
    return {tipo:"pesquisa", q:(ini >= 0 ? bruto.slice(ini, ini + q.length) : q).trim()};
  }
  m = dob.match(R.login);
  if (m) return {tipo:"login", app:(m[1] || m[2] || m[3] || m[4]).trim()};
  const t = digitos(dob.replace(/[,;!?]/g, " ").replace(/\s+/g, " ").trim());
  if (!t) return null;
  if (NOVA.has(t)) return {tipo:"nova"};
  const palavras = t.split(" ").length;
  if (R.vpn.test(t) && palavras <= 8) {
    const acao = R.vpnOff.test(t) ? "desligar" : R.vpnOn.test(t) && !/\b(esta|ta)\s+(ligada|ativa|conectada)/.test(t) ? "ligar" : "status";
    return {tipo:"vpn", acao};
  }
  if (R.tempo.test(t) && palavras <= 12) {
    const c = t.match(/\b(?:em|no|na|de)\s+([a-z][a-z ]{1,40}?)\s*(?:hoje|amanha|agora|essa semana|esta semana)?$/);
    const cidade = c && !["tempo", "hoje", "amanha", "agora", "chuva"].includes(c[1].trim()) && !c[1].startsWith("tempo") ? c[1].trim() : null;
    return {tipo:"tempo", cidade};
  }
  if (palavras > 14 || /\b(e depois|e tambem|e me|e manda|e liga)\b/.test(t)) return null;
  if (R.hora.test(t)) return {tipo:"resposta", texto:fraseHora(agora)};
  if (R.data.test(t)) return {tipo:"resposta", texto:fraseData(agora)};
  if (R.lanternaOff.test(t)) return {tipo:"lanterna", ligar:false};
  if (R.lanternaOn.test(t)) return {tipo:"lanterna", ligar:true};
  if (R.timer.test(t)) { const s = duracao(t); if (s) return {tipo:"timer", segundos:s}; }
  if (R.alarme.test(t)) { const c = relogio(t); if (c) return {tipo:"alarme", hora:c[0], minuto:c[1]}; }
  m = t.match(R.abrir);
  if (m) { const app = acharApp(m[1]); if (app) return {tipo:"abrir", app:app.nome}; }
  return null;
}

/* ---------- internet (sem conta nem chave) ---------- */
const limpar = s => String(s).replace(/<[^>]+>/g, "").replace(/&quot;/g, '"').replace(/&amp;/g, "&").replace(/&lt;/g, "<").replace(/&gt;/g, ">").replace(/&#0?39;/g, "'").replace(/\s+/g, " ").trim();
export function lerWikipedia(j){
  const l = j && j.query && j.query.search;
  return Array.isArray(l) ? l.map(o => ({titulo:o.title, url:"https://pt.wikipedia.org/wiki/" + encodeURIComponent(o.title.replace(/ /g, "_")), trecho:limpar(o.snippet || "")})) : [];
}
/* Wikipedia in Portuguese: search, then the opening paragraphs of the best pages. */
export async function pesquisar(q, f = fetch){
  const base = "https://pt.wikipedia.org/w/api.php?format=json&origin=*&";
  const r = await f(base + "action=query&list=search&srlimit=5&srsearch=" + encodeURIComponent(q));
  if (!r.ok) throw new Error("a pesquisa respondeu " + r.status);
  const res = lerWikipedia(await r.json());
  if (!res.length) return res;
  try {
    const titulos = res.slice(0, 3).map(x => x.titulo).join("|");
    const e = await f(base + "action=query&prop=extracts&exintro=1&explaintext=1&exchars=700&redirects=1&titles=" + encodeURIComponent(titulos));
    const pages = e.ok ? ((await e.json()).query || {}).pages || {} : {};
    for (const p of Object.values(pages)) {
      const x = res.find(r => r.titulo === p.title);
      if (x && p.extract) x.trecho = p.extract.replace(/\s+/g, " ").trim();
    }
  } catch (x) { /* the short snippets are enough */ }
  return res;
}
export const resultadosParaIA = (q, res) => `Resultados da internet para "${q}" (Wikipédia):\n` +
  res.map((r, i) => `${i + 1}. ${r.titulo}: ${r.trecho.slice(0, 600)}`).join("\n") +
  "\nResponda à pergunta usando só esses resultados, em poucas frases. Se eles não responderem, diga isso.";

const CEU = {0:"céu limpo", 1:"quase sem nuvens", 2:"parcialmente nublado", 3:"nublado", 45:"com neblina", 48:"com neblina",
  51:"garoa", 53:"garoa", 55:"garoa", 56:"garoa", 57:"garoa", 61:"chuva", 63:"chuva", 66:"chuva", 65:"chuva forte", 67:"chuva forte",
  71:"neve", 73:"neve", 75:"neve", 77:"neve", 80:"pancadas de chuva", 81:"pancadas de chuva", 82:"pancadas fortes de chuva",
  85:"pancadas de neve", 86:"pancadas de neve", 95:"trovoadas", 96:"trovoadas com granizo", 99:"trovoadas com granizo"};
export const ceu = c => CEU[c] || "tempo variável";
export function fraseTempo(o, lugar){
  let s = "";
  const c = o.current;
  if (c) s += `${lugar} agora: ${Math.round(c.temperature_2m)} graus, ${ceu(c.weather_code)}` + (c.apparent_temperature !== undefined ? ` (sensação de ${Math.round(c.apparent_temperature)})` : "") + ". ";
  const d = o.daily;
  if (d && d.temperature_2m_max) {
    ["Hoje", "Amanhã", "Depois de amanhã"].forEach((n, i) => {
      if (i >= d.temperature_2m_max.length) return;
      s += `${n}: ` + (d.weather_code ? ceu(d.weather_code[i]) + ", " : "") + `de ${Math.round(d.temperature_2m_min[i])} a ${Math.round(d.temperature_2m_max[i])} graus` +
        (d.precipitation_probability_max && d.precipitation_probability_max[i] != null ? `, ${d.precipitation_probability_max[i]}% de chance de chuva` : "") + ". ";
    });
  }
  s = s.trim();
  return s.charAt(0).toUpperCase() + s.slice(1);
}
/* Open-Meteo: free, no key. With no city, the phone's location (asked by the browser). */
export async function previsao(cidade, local, f = fetch){
  let lat, lon, lugar;
  if (cidade) {
    const g = await f("https://geocoding-api.open-meteo.com/v1/search?count=1&language=pt&name=" + encodeURIComponent(cidade));
    const r = g.ok ? ((await g.json()).results || [])[0] : null;
    if (!r) throw new Error(`não achei a cidade "${cidade}"`);
    ({latitude:lat, longitude:lon} = r);
    lugar = r.name + (r.admin1 ? ", " + r.admin1 : "");
  } else {
    if (!local) throw new Error("diga a cidade, por exemplo: \"previsão do tempo em Recife\"");
    ({lat, lon} = await local());
    lugar = "Aqui";
  }
  const u = `https://api.open-meteo.com/v1/forecast?latitude=${lat}&longitude=${lon}&timezone=auto&forecast_days=3` +
    "&current=temperature_2m,apparent_temperature,weather_code&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max";
  const r = await f(u);
  if (!r.ok) throw new Error("a previsão respondeu " + r.status);
  return fraseTempo(await r.json(), lugar);
}

/* ---------- logins ---------- */
export function acharLogin(lista, nome){
  const n = dobrar(nome).replace(/^(o|a|meu|minha)\s+/, "").trim();
  const app = acharApp(n);
  return lista.find(l => dobrar(l.app) === n) || lista.find(l => app && dobrar(l.app) === dobrar(app.nome)) ||
    lista.find(l => dobrar(l.app).includes(n) || n.includes(dobrar(l.app))) || null;
}

/* Text read aloud: no markdown symbols, no links. */
export const paraFala = t => String(t).replace(/```[\s\S]*?```/g, " (código) ").replace(/\[([^\]]+)\]\([^)]+\)/g, "$1")
  .replace(/https?:\/\/\S+/g, "").replace(/[*_#`>]+/g, "").replace(/\s+/g, " ").trim();
