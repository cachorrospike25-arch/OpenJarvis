// Testes dos atalhos do Jarvis (sem navegador): node teste-ferramentas.mjs
import * as F from "./ferramentas.js";
import assert from "node:assert/strict";
const d = new Date(2026, 11, 12, 19, 5);
const r = s => F.rotear(s, d);
assert.deepEqual(r("Jarvis, que horas são?"), {tipo:"resposta", texto:"São 19:05."});
assert.equal(r("que dia é hoje").texto, "Hoje é sábado, 12 de dezembro de 2026.");
assert.deepEqual(r("pesquisa na internet quem descobriu o Brasil"), {tipo:"pesquisa", q:"quem descobriu o Brasil"});
assert.deepEqual(r("pesquisa São Paulo"), {tipo:"pesquisa", q:"São Paulo"});
assert.deepEqual(r("me avisa em cinco minutos"), {tipo:"timer", segundos:300});
assert.deepEqual(r("timer de meia hora"), {tipo:"timer", segundos:1800});
assert.deepEqual(r("me acorda às sete e meia"), {tipo:"alarme", hora:7, minuto:30});
assert.deepEqual(r("coloca um alarme para as 8 da noite"), {tipo:"alarme", hora:20, minuto:0});
assert.deepEqual(r("liga a lanterna"), {tipo:"lanterna", ligar:true});
assert.deepEqual(r("apaga a lanterna"), {tipo:"lanterna", ligar:false});
assert.deepEqual(r("liga a vpn"), {tipo:"vpn", acao:"ligar"});
assert.deepEqual(r("a vpn está ligada?"), {tipo:"vpn", acao:"status"});
assert.deepEqual(r("previsão do tempo em Recife"), {tipo:"tempo", cidade:"recife"});
assert.deepEqual(r("vai chover hoje?"), {tipo:"tempo", cidade:null});
assert.deepEqual(r("entra no Instagram com meu login"), {tipo:"login", app:"instagram"});
assert.deepEqual(r("faz login no Nubank"), {tipo:"login", app:"nubank"});
assert.deepEqual(r("qual é a minha senha do gmail"), {tipo:"login", app:"gmail"});
assert.deepEqual(r("qual o meu login do netflix"), {tipo:"login", app:"netflix"});
assert.deepEqual(r("abre o WhatsApp"), {tipo:"abrir", app:"WhatsApp"});
assert.deepEqual(r("abre o youtube"), {tipo:"abrir", app:"YouTube"});
assert.equal(r("abre a porta"), null);
assert.equal(r("me explica o que é bitcoin"), null);
assert.equal(r("escreve um poema de uma página sobre o mar"), null);
assert.deepEqual(r("nova conversa"), {tipo:"nova"});
assert.equal(F.duracao("1 hora e 30 minutos"), 5400);
assert.equal(F.falarDuracao(5400), "1 hora e 30 minutos");
assert.match(F.abrirUrl(F.APPS[1]), /^intent:\/\/www\.instagram\.com\/#Intent;scheme=https;package=com\.instagram\.android;S\.browser_fallback_url=https%3A/);
assert.match(F.lojaUrl("ch.protonvpn.android"), /details\?id=ch\.protonvpn\.android#Intent;scheme=market/);
const lst = [{app:"Instagram"}, {app:"Banco do Brasil"}];
assert.equal(F.acharLogin(lst, "insta").app, "Instagram");
assert.equal(F.acharLogin(lst, "banco do brasil").app, "Banco do Brasil");
assert.equal(F.acharLogin(lst, "tiktok"), null);
const w = F.lerWikipedia({query:{search:[{title:"Recife", snippet:'O <span class="searchmatch">Recife</span> &amp; Olinda'}]}});
assert.deepEqual(w, [{titulo:"Recife", url:"https://pt.wikipedia.org/wiki/Recife", trecho:"O Recife & Olinda"}]);
assert.equal(F.fraseTempo({current:{temperature_2m:27.6, apparent_temperature:30.2, weather_code:2}, daily:{weather_code:[61,0], temperature_2m_min:[22.1,21], temperature_2m_max:[30,31], precipitation_probability_max:[80,null]}}, "Recife, Pernambuco"),
  "Recife, Pernambuco agora: 28 graus, parcialmente nublado (sensação de 30). Hoje: chuva, de 22 a 30 graus, 80% de chance de chuva. Amanhã: céu limpo, de 21 a 31 graus.");
// fake network
const fake = async u => ({ok:true, json:async () => u.includes("geocoding") ? {results:[{name:"Recife", admin1:"Pernambuco", latitude:-8, longitude:-34}]}
  : u.includes("forecast") ? {current:{temperature_2m:27, weather_code:0}} : u.includes("list=search") ? {query:{search:[{title:"Pedro Álvares Cabral", snippet:"navegador"}]}}
  : {query:{pages:{1:{title:"Pedro Álvares Cabral", extract:"Pedro Álvares Cabral foi um navegador português."}}}}});
assert.equal(await F.previsao("recife", null, fake), "Recife, Pernambuco agora: 27 graus, céu limpo.");
const p = await F.pesquisar("descobriu o brasil", fake);
assert.equal(p[0].trecho, "Pedro Álvares Cabral foi um navegador português.");
assert.equal(F.paraFala("**Oi** veja [isto](https://a.b) `x`"), "Oi veja isto x");
console.log("ok");
