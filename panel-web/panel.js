// Panel de la pantalla de abajo (v4) con datos en directo.
// MewPanel.java llama a mew.recibir(lineas, vivo) unas 4 veces por segundo:
//   lineas: texto nuevo del registro de combate del juego (BEGIN TURN, Trigger Ability, character died…)
//   vivo:   lo que android_main.c lee de la memoria del juego (ficha de quien juega + todas las unidades) o null
// y el panel manda las acciones al juego por window.Mew (teclas que el propio juego tiene asignadas).
"use strict";
// Textos: se escriben en español con T`…`; en inglés se buscan en ingles.js (los huecos son {0}, {1}…).
const T = (s, ...v) => { const k = s.reduce((a, x, i) => `${a}{${i - 1}}${x}`);
  return (IDIOMA === "es" ? k : EN[k] || k).replace(/\{(\d)\}/g, (_, i) => v[i]); };
const $ = s => document.querySelector(s);
const panel = $("#panel"), escala = $("#escala");
const ajustar = () => { const k = Math.min(innerWidth / 1240, innerHeight / 1080); escala.style.transformOrigin = "0 0";
  escala.style.transform = `translate(${(innerWidth - 1240 * k) / 2}px, ${(innerHeight - 1080 * k) / 2}px) scale(${k})`; };
addEventListener("resize", ajustar); ajustar();

// Puente con Java (en un navegador normal, para probar, solo apunta lo que haría).
const MEW = window.Mew || { tecla: k => console.log("tecla", k), vibrar: () => {}, examinar: () => false, tactica: () => false };
const AJ = Object.assign({ color: "si", vib: "si", aten: "45", letra: "normal", lado: "der" }, JSON.parse(localStorage.getItem("mewAjustes") || "{}"));
const vibrar = ms => { if (AJ.vib !== "no") try { MEW.vibrar(Array.isArray(ms) ? ms[0] : ms); } catch (e) { } };
const tecla = k => { try { MEW.tecla(k); } catch (e) { } };

// ----- textos y dibujos del juego (datos.js) -----
const COLOR_ENEMIGO = "#6F7D45", COLOR_NEUTRO = "#909090";   // gris del collar «Sin collar»
const STATS = { shield: T`Escudo`, health: T`Salud`, mana: T`Maná` };
ST.forEach(s => { s[1] = s[1].replace(/\[img:[^\]]*\]\s*/g, "").trim(); STATS[s[0]] = s[1]; });
const CLAVE_ST = ["str", "dex", "con", "int", "spd", "cha", "lck"];
const TECLAS_HUECO = ["W", "E", "R", "T", "2", "3"];
const bonito = id => id.replace(/^wp_/, "").replace(/_/g, " ").replace(/([a-z])([A-Z])/g, "$1 $2");

function habilidad(h, tecla) {
  if (!h || !h.id) return null;
  const d = HAB[h.id] || [bonito(h.id), "", null, null];
  return { id: h.id, nombre: d[0] || bonito(h.id), desc: d[1] || "", ic: d[2] ? `img/ab/${d[2]}.png` : null,
           mana: d[3] === "X" ? "X" : Math.max(0, h.m | 0), tecla };
}
function objeto(h, tecla) {
  if (!h || !h.id) return null;
  const o = OBJ[h.id];
  if (!o) { const c = habilidad(h, tecla); return c && { ...c, esObj: true, tipo: T`Objeto`, rareza: "" }; }
  const tipo = o.c ? T`Comida` : o.t === "weapon" ? T`Arma` : T`Abalorio`;
  const rareza = { common: T`común`, uncommon: T`poco común`, rare: T`rara`, legendary: T`legendaria` }[o.r] || "";
  return { id: h.id, nombre: o.n, desc: o.d, ic: o.ic ? `img/obj/${o.k}.png` : null, mana: 0, esObj: true, tipo, rareza, tecla };
}
function claseDe(c) { const x = CLASES[c]; return x ? { nombre: x[0], color: x[1], ic: `img/clase/${c}.png` } : { nombre: c || "", color: COLOR_NEUTRO, ic: null }; }
function enemigoDe(clave) { return ENE[clave] || null; }

function textoJuego(s) {
  const esc = t => t.replace(/[&<>]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;" }[c]));
  return esc(s || "").replace(/\[s:[^\]]*\]\((.*?)\)\.?\[\/s\]/g, "<small>($1).</small>").replace(/\[\/?[a-z]:?[^\]]*\]/g, m => m.startsWith("[img:") ? m : "")
    .replace(/\[img:(\w+)\]/g, (_, k) => `<span class="pill">${STATS[k] || k}</span>`).replace(/\n/g, " ").replace(/\{v\d+\}/g, "X");
}
const limpiar = s => s.replace(/\[img:[^\]]*\]/g, "").replace(/\s*\([A-Za-z]+\)\s*$/, "").trim();
const inicial = n => (n.trim()[0] || "?").toUpperCase();

// ----- estado -----
let vivo = null, turnos = -1, nombres = {}, ultimoNombre = null, nombreHora = 0, uPendiente = null;
let ronda = [], prevista = null, elegida = -1, enCombate = false, ultimaLinea = 0, propios = new Set();
let resumen = { remates: {}, usadas: {} }, quienJuega = null, manaAntes = -1;

function emparejar() {
  if (uPendiente && ultimoNombre && Math.abs(Date.now() - nombreHora) < 4000) {
    nombres[uPendiente] = ultimoNombre; uPendiente = null; ultimoNombre = null; pintar();
  }
}

// ----- lo que llega del juego -----
window.mew = {
  recibir(lineas, v) {
    if (lineas) lineas.split("\n").forEach(linea);
    if (v) {
      const nuevoTurno = v.turnos !== turnos;
      vivo = v;
      if (nuevoTurno) { turnos = v.turnos; nuevoTurnoDe(v.ahora.u); }
      else refrescar();
    }
  },
  toggles(ex, tac) { $("#uExaminar").classList.toggle("on", ex); $("#uExaminar").setAttribute("aria-pressed", ex); $("#uTactica").classList.toggle("on", tac); $("#uTactica").setAttribute("aria-pressed", tac); },
};

// Fin del combate: el juego no lo escribe. Cada muerte va seguida de su «character popped», menos la última,
// tras la que ya no pasa nada. Así que: muere alguien, 3,5 s sin más actividad y ningún enemigo vivo = fin.
// Sin datos de memoria solo vale la pista del registro (última muerte sin «popped»).
let finPendiente = null, turnosCombate = 0, ultimaPopped = false;
const hostil = clave => { const e = ENE[clave]; return !!e && e.b !== "none" && e.b !== "allies"; };
const quedanEnemigos = () => !!vivo && (vivo.todos || []).some(t => t.clave !== "PLAYER_CAT_NAME" && t.vida[0] > 0 && hostil(t.clave));
function comprobarFin() {
  finPendiente = null;
  if (!enCombate) return;
  if (vivo ? quedanEnemigos() : ultimaPopped) return;
  enCombate = false; finCombate();
}

function linea(l) {
  l = l.trim(); if (!l) return;
  ultimaLinea = Date.now();
  if (finPendiente && /^(BEGIN TURN|END TURN|Trigger Ability)/.test(l)) { clearTimeout(finPendiente); finPendiente = null; }
  if (l.startsWith("character popped") && turnosCombate && enCombate) { ultimaPopped = true; clearTimeout(finPendiente); finPendiente = setTimeout(comprobarFin, 3500); return; }
  if (l.startsWith("LOAD LEVEL")) { nuevoCombate(); return; }
  // mapa de aventura generado: hay partida cargada aunque no haya casa ni combate que lo diga
  // («Starting Game» no sirve: sale ya al abrir el menú)
  if (l.startsWith("Map group gen")) { if (!cargada || !enMapa) { cargada = enMapa = true; despertar(); if (!enCombate) fuera(); } return; }
  if (l.startsWith("BEGIN TURN:")) { enCombate = true; turnosCombate++; ultimoNombre = limpiar(l.slice(11)); nombreHora = Date.now(); quienJuega = ultimoNombre; emparejar(); return; }
  if (l.startsWith("Trigger Ability")) {
    const id = l.split(" ")[2] || "";
    if (id !== "DefaultMove" && quienJuega) resumen.usadas[quienJuega] = (resumen.usadas[quienJuega] || 0) + 1;
    if (elegida >= 0) { elegida = -1; pintarMano(); }
    return;
  }
  if (l.startsWith("character died:")) {
    const n = limpiar(l.slice(16));
    if (!turnosCombate) return;                       // cadáveres que el nivel ya trae puestos
    if (esPropio(n)) aviso(T`${n} ha caído`, "", "caida");
    ultimaPopped = false; clearTimeout(finPendiente); finPendiente = setTimeout(comprobarFin, 3500);
    return;
  }
  if (l.startsWith("killed by:")) { const n = limpiar(l.slice(10)); if (esPropio(n)) resumen.remates[n] = (resumen.remates[n] || 0) + 1; return; }
}
const esPropio = n => propios.has(n);

function nuevoCombate() {
  cargada = enMapa = true;
  nombres = {}; ronda = []; prevista = null; elegida = -1; resumen = { remates: {}, usadas: {} }; enCombate = true;
  turnosCombate = 0; clearTimeout(finPendiente); finPendiente = null; evento = null;
  panel.classList.remove("resumiendo", "equipando");
}

function nuevoTurnoDe(u) {
  uPendiente = u; emparejar();
  enCombate = true;
  panel.classList.remove("resumiendo", "equipando");
  // orden de turnos: cuando alguien repite, empieza otra ronda y la anterior sirve de previsión
  if (ronda.includes(u)) { prevista = ronda; ronda = []; }
  ronda.push(u);
  elegida = -1; manaAntes = -1;
  const a = vivo.ahora, mio = a.clave === "PLAYER_CAT_NAME";
  pintar();
  if (mio) setTimeout(() => { const n = nombres[u]; if (n) propios.add(n); aviso(T`¡Te toca!`, `${n || ""}${n ? " · " : ""}${claseDe(a.clase).nombre}`); }, 300);
}

// Sin turno nuevo: solo cambian números (maná, vida, escudo, costes).
function refrescar() {
  const a = vivo.ahora;
  if (a.clave === "PLAYER_CAT_NAME" && manaAntes !== a.mana[0]) { if (manaAntes >= 0 && a.mana[0] < manaAntes) elegida = -1; manaAntes = a.mana[0]; pintar(); return; }
  if (panel.classList.contains("enemigo")) barra("#vida", a.vida); else if (!panel.classList.contains("leyendo")) pintar();
}

// ----- pintar -----
let ficha = null; // gato o enemigo que se enseña
function pintar() {
  if (!vivo) { sinDatos(); return; }
  const a = vivo.ahora, mio = a.clave === "PLAYER_CAT_NAME", nombre = nombres[a.u] || ultimoNombre || "";
  aplicarAjustes();
  panel.classList.toggle("enemigo", !mio);
  if (mio) {
    const cl = claseDe(a.clase);
    if (nombre) { propios.add(nombre); recordar(nombre, a); }
    const st = {}; CLAVE_ST.forEach((k, i) => st[k] = [a.st[i], a.base[i]]);
    const huecos = a.huecos || [];
    const cartas = [habilidad(a.basico, "Q"), ...huecos.slice(0, 4).map((h, i) => habilidad(h, TECLAS_HUECO[i]))].filter(Boolean);
    const objs = huecos.slice(4, 6).map((h, i) => objeto(h, TECLAS_HUECO[4 + i])).filter(Boolean);
    ficha = { nombre: nombre || cl.nombre, clase: cl.nombre, cl: cl.ic, color: cl.color, vida: a.vida, mana: a.mana, escudo: a.escudo, stats: st, cartas, objs };
    tema(panel, ficha.color);
    cabecera(ficha, false);
    pintarMano();
  } else {
    const e = enemigoDe(a.clave) || { n: nombre || T`Enemigo`, d: "", ret: null, ab: [] };
    ficha = { nombre: nombre || e.n, vida: a.vida, escudo: a.escudo, ret: e.ret ? `img/ret/${e.ret}.png` : null, desc: e.d,
              ataques: e.ab.map(id => habilidad({ id, m: 0 })).filter(x => x && x.desc) };
    tema(panel, COLOR_ENEMIGO);
    cabecera(ficha, true);
    pintarEnemigo(ficha);
  }
  pintarOrden();
}

function sinDatos() {
  const nombre = quienJuega || T`Esperando turno…`;
  aplicarAjustes(); tema(panel, COLOR_NEUTRO); panel.classList.remove("enemigo");
  $("#nombre").textContent = nombre; $("#rol").textContent = ""; $("#chips").innerHTML = "";
  $("#mano").innerHTML = ""; $("#orden").innerHTML = "";
  $("#detalle").innerHTML = `<div class="ayuda">${T`No puedo leer las cartas en esta partida.<br>Los botones de abajo siguen funcionando.`}</div>`;
}

// ----- colores -----
function luz(hex) { const [r, g, b] = [1, 3, 5].map(i => parseInt(hex.slice(i, i + 2), 16) / 255).map(c => c <= .04045 ? c / 12.92 : ((c + .055) / 1.055) ** 2.4); return .2126 * r + .7152 * g + .0722 * b; }
function tema(el, color) {
  const c = AJ.color === "no" ? COLOR_NEUTRO : color, l = luz(c);
  const claro = (l + .05) / (luz("#120c0d") + .05) > (luz("#efe9df") + .05) / (l + .05);
  el.style.setProperty("--carne", c);
  el.style.setProperty("--sobre", claro ? "var(--tinta)" : "var(--papel)");
  el.style.setProperty("--fi", claro ? "brightness(0)" : "brightness(0) invert(1)");
  // mezclas hechas aquí: el WebView de la Thor (Chrome 109) no entiende color-mix()
  el.style.setProperty("--fondo", mezcla(c, .2, "#0b0708"));
  el.style.setProperty("--fondo2", mezcla(c, .16, "#0b0708"));
  el.style.setProperty("--rolc", mezcla(c, .55, "#ffffff"));
  el.style.setProperty("--tetocac", mezcla(claro ? "#120c0d" : "#efe9df", .72, c));
}
function mezcla(a, p, b) {
  const h = x => [1, 3, 5].map(i => parseInt(x.slice(i, i + 2), 16));
  const A = h(a), B = h(b);
  return "#" + A.map((v, i) => Math.round(v * p + B[i] * (1 - p)).toString(16).padStart(2, "0")).join("");
}
function estilo(color) { const d = document.createElement("i"); tema(d, color); return d.getAttribute("style"); }

// ----- orden de turnos -----
function pintarOrden() {
  const o = $("#orden"); o.innerHTML = "";
  const todos = Object.fromEntries((vivo.todos || []).map(t => [t.u, t]));
  const vivoU = u => !todos[u] || todos[u].vida[0] > 0;
  const base = prevista || ronda;
  let lista = base.filter(vivoU);
  ronda.forEach(u => { if (!lista.includes(u) && vivoU(u)) lista.push(u); });
  const ahora = vivo.ahora.u, idx = Math.max(0, lista.indexOf(ahora));
  // empezar por quien juega para que se vea qué viene después
  lista = [...lista.slice(idx), ...lista.slice(0, idx)].slice(0, 8);
  lista.forEach((u, i) => {
    const t = todos[u] || (u === ahora ? vivo.ahora : null); if (!t) return;
    const mio = t.clave === "PLAYER_CAT_NAME", n = nombres[u] || (mio ? claseDe(t.clase).nombre : (enemigoDe(t.clave) || { n: "?" }).n);
    const b = document.createElement("button");
    b.className = "ficha-t" + (mio ? " aliado" : "") + (i === 0 ? " ahora" : "");
    if (mio) { const cl = claseDe(t.clase); b.innerHTML = cl.ic ? `<img class="cl" src="${cl.ic}" alt="">` : `<span class="ini">${inicial(n)}</span>`; tema(b, cl.color); }
    else { const e = enemigoDe(t.clave); b.innerHTML = e && e.ret ? `<img class="rt" src="img/ret/${e.ret}.png" alt="">` : `<span class="ini">${inicial(n)}</span>`; }
    b.setAttribute("aria-label", T`${n} · vida ${t.vida[0]}/${t.vida[1]}`);
    b.onclick = () => leer({ nombre: n, ic: null, sub: T`Vida ${t.vida[0]}/${t.vida[1]}` + (t.escudo ? T` · escudo ${t.escudo}` : ""), desc: mio ? claseDe(t.clase).nombre : ((enemigoDe(t.clave) || {}).d || "") }, false);
    o.append(b);
  });
  const sigue = lista[1] ? (nombres[lista[1]] || "") : "";
  o.insertAdjacentHTML("beforeend", `<div class="ronda">${T`Ahora:`} <b>${esc(nombres[ahora] || ficha.nombre)}</b>${sigue ? `<br>${T`Sigue:`} ${esc(sigue)}` : prevista ? "" : `<br><small>${T`orden: en la ronda 2`}</small>`}</div>`);
}

// ----- cabecera -----
function barra(sel, [v, max], gasto = 0) {
  const b = $(sel); max = Math.max(1, max);
  b.querySelector("i").style.width = `${Math.max(0, Math.min(100, 100 * v / max))}%`;
  const g = b.querySelector("u");
  if (g) { g.style.left = `${100 * (v - gasto) / max}%`; g.style.width = `${100 * gasto / max}%`; g.hidden = !gasto; }
  b.querySelector("span").textContent = gasto ? `${v} → ${v - gasto}` : `${v}/${max}`;
  b.classList.toggle("critica", sel === "#vida" && v / max <= .25);
}
let nombreVisto = "";
function cabecera(q, enemigo) {
  const n = $("#nombre");
  if (n.textContent !== q.nombre) {
    n.textContent = q.nombre; n.classList.remove("entra"); void n.offsetWidth; n.classList.add("entra");
    let f = 62; n.style.fontSize = f + "px";
    while (n.scrollWidth > n.clientWidth && f > 30) n.style.fontSize = --f + "px";
  }
  $("#rol").textContent = enemigo ? T`Enemigo` : q.clase;
  const s = $("#sello"); s.classList.toggle("enemigo", !!enemigo); s.classList.toggle("sin-ret", !!enemigo && !q.ret);
  if (!enemigo && q.cl) $("#claseIc").src = q.cl;
  if (enemigo && q.ret) $("#retIc").src = q.ret;
  $("#selloIni").textContent = inicial(q.nombre);
  s.setAttribute("aria-label", enemigo ? q.nombre : T`Ficha de ${q.nombre}`);
  barra("#vida", q.vida);
  const c = $("#chips"); c.innerHTML = "";
  if (q.escudo > 0) {
    const b = document.createElement("button"); b.className = "chip";
    b.innerHTML = `<img class="est" src="img/est/10.png" alt="">${q.escudo}`;
    b.setAttribute("aria-label", T`Escudo: ${q.escudo}`);
    b.onclick = () => leer({ nombre: T`Escudo`, ic: "img/est/10.png", sub: T`${q.escudo} de escudo`, desc: T`Bloquea el daño que recibe hasta que se gasta.` }, false);
    c.append(b);
  }
}
$("#sello").onclick = () => !panel.classList.contains("enemigo") && ficha && leerFicha(ficha);

// ----- cartas -----
function pintarMano() {
  const m = $("#mano"); m.innerHTML = "";
  const g = ficha, mana = g.mana[0];
  const lista = [...g.cartas, ...g.objs];
  m.style.gridTemplateColumns = `repeat(${lista.length}, minmax(0, 190px))`;
  m.classList.toggle("llena", lista.length > 6);
  lista.forEach((c, i) => {
    const caro = !c.esObj && c.mana !== "X" && c.mana > mana;
    const b = document.createElement("button");
    b.className = "carta" + (c.esObj ? " objeto" : "") + (caro ? " sin-mana" : "") + (i === elegida ? " elegida" : "");
    if (c.esObj) b.dataset.tipo = c.tipo;
    const pie = c.esObj ? `<span class="suave">${c.tipo.toLowerCase()}</span>`
      : c.mana === "X" ? `<img src="img/mana.png" alt=""><b>${T`todo`}</b>` : c.mana ? `<img src="img/mana.png" alt=""><b>${c.mana}</b>` : `<span class="suave">${T`gratis`}</span>`;
    b.innerHTML = `<div class="cuerpo"><div class="dibujo">${c.ic ? `<img src="${c.ic}" alt="">` : `<span class="ini">${inicial(c.nombre)}</span>`}</div><div class="pie">${pie}</div></div>
      <div class="titulo">${c.nombre}</div>`;
    b.setAttribute("aria-label", `${c.esObj ? c.tipo + ": " : ""}${c.nombre}`);
    let t = null, leyendo = false;
    b.addEventListener("pointerdown", e => { b.setPointerCapture(e.pointerId); leyendo = false;
      t = setTimeout(() => { leyendo = true; vibrar(8); leer(c.esObj ? { ...c, sub: c.rareza ? T`${c.tipo} ${c.rareza}` : c.tipo } : c, true); }, 380); });
    b.addEventListener("pointerup", () => {
      clearTimeout(t);
      if (leyendo) { cerrar(); return; }
      if (caro) { vibrar([10, 40, 10]); b.animate([{ transform: "translateX(0)" }, { transform: "translateX(-10px)" }, { transform: "translateX(10px)" }, { transform: "translateX(0)" }], { duration: 220 }); return; }
      vibrar(12);
      if (elegida === i) { tecla("ESC"); elegida = -1; } else { tecla(c.tecla); elegida = i; }
      pintarMano();
    });
    b.addEventListener("pointercancel", () => { clearTimeout(t); cerrar(); });
    m.append(b);
  });
  const base = lista.length > 6 ? 22 : 26;
  document.querySelectorAll(".carta .titulo").forEach(t => { let f = base; t.style.fontSize = f + "px";
    while ((t.scrollWidth > t.clientWidth || t.offsetHeight > 2.1 * f) && f > 18) t.style.fontSize = --f + "px"; });
  const d = $("#detalle"), sel = lista[elegida];
  const gasto = sel && !sel.esObj && sel.mana !== "X" ? sel.mana : sel && sel.mana === "X" ? mana : 0;
  barra("#mana", g.mana, Math.min(gasto, mana));
  if (sel) {
    d.innerHTML = `${sel.ic ? `<img src="${sel.ic}" alt="">` : ""}<div class="texto"><b>${sel.nombre}</b><span>${textoJuego(sel.desc)}</span></div><button class="cancelar" id="cancelar">${T`Cancelar`}</button>`;
    $("#cancelar").onclick = () => { vibrar(8); tecla("ESC"); elegida = -1; pintarMano(); };
  } else {
    const nada = lista.every(c => !c.esObj && c.mana !== "X" && c.mana > mana && c.mana > 0);
    d.innerHTML = `<div class="ayuda">${nada ? T`No te llega el maná para ninguna carta.<br>Muévete o termina el turno.`
      : T`Toca una carta para elegirla y apunta arriba.<br>Mantenla pulsada para leer qué hace.`}</div>`;
  }
}

// ----- hoja -----
function abrirHoja({ ic, clase, color, nombre, sub, html, mantenido, ficha: esFicha, completa }) {
  const i = $("#hIc"), cl = $("#hCl"); i.hidden = !ic || !!clase; cl.hidden = !clase;
  if (clase) { cl.querySelector("img").src = ic; tema(cl, color); } else if (ic) i.src = ic; i.classList.toggle("clase", !!clase);
  $("#hNom").textContent = nombre; $("#hCoste").innerHTML = sub; $("#hDesc").innerHTML = html;
  $("#hoja").classList.toggle("ficha", !!esFicha); $("#hoja").classList.toggle("completa", !!completa);
  $("#hSuelta").textContent = mantenido ? T`Suelta para cerrar sin usarla` : T`Toca para cerrar`;
  panel.classList.add("leyendo");
}
function leer(c, mantenido) {
  abrirHoja({ ic: c.ic, nombre: c.nombre, mantenido,
    sub: c.sub ? c.sub : (c.mana === "X" ? `<img src="img/mana.png" alt="">${T`Todo el maná`}` : c.mana ? `<img src="img/mana.png" alt="">${T`${c.mana} de maná`}` : T`Gratis`), html: textoJuego(c.desc) });
}
function leerFicha(g) {
  abrirHoja({ ic: g.cl, clase: true, color: g.color, nombre: g.nombre, ficha: true,
    sub: T`${g.clase} · vida ${g.vida.join("/")} · maná ${g.mana.join("/")}` + (g.objs.length ? `<br>${T`Lleva:`} ${g.objs.map(o => o.nombre).join(", ")}` : ""),
    html: `<span class="stats-h">${ST.map(([k, n, d]) => { const [v, b] = g.stats[k]; const dif = v - b;
      return `<span class="st"><img src="img/st-${k}.png" alt=""><span><b>${n} <em>${v}${dif ? ` (${dif > 0 ? "+" : ""}${dif})` : ""}</em></b><small>${d}</small></span></span>`; }).join("")}</span>` });
}
function cerrar() { panel.classList.remove("leyendo"); }
$("#velo").onclick = () => { cerrar(); cerrarAjustes(); }; $("#hoja").onclick = cerrar;

// ----- ficha del enemigo -----
function pintarEnemigo(e) {
  $("#enemigoF").innerHTML = `<div class="foto">${e.ret ? `<img src="${e.ret}" alt="">` : `<span class="ini">${inicial(e.nombre)}</span><small>${T`sin retrato en el juego`}</small>`}</div>
    <div><p class="que">${textoJuego(e.desc) || T`Es su turno. Espera a que acabe.`}</p>${e.ataques.length ? `<h2 class="sus">${T`Sus ataques`}</h2>
    ${e.ataques.slice(0, 4).map(a => `<div class="ataque">${a.ic ? `<img src="${a.ic}" alt="">` : ""}<div><b>${a.nombre}</b><span>${textoJuego(a.desc)}</span></div></div>`).join("")}` : ""}</div>`;
}

// ----- avisos -----
function aviso(titulo, sub, tipo) {
  const t = $("#tetoca"); t.className = "capa tetoca " + (tipo || "");
  t.querySelector("b").textContent = titulo; $("#tetocaN").textContent = sub;
  void t.offsetWidth; vibrar(tipo ? 60 : 30);
  if (matchMedia("(prefers-reduced-motion: reduce)").matches) { t.classList.add("fijo"); setTimeout(() => t.classList.remove("fijo"), tipo ? 3200 : 2000); }
  else t.classList.add("ya");
}

// ----- fin del combate: resumen -----
const CORONA = '<svg class="corona" viewBox="0 0 22 22"><path d="M0 19V5.5l6.2 6.6L11 0l4.8 12.1L22 5.5V19Z"/></svg>';
function equipoActual() {
  return (vivo ? vivo.todos : []).filter(t => t.clave === "PLAYER_CAT_NAME").map(t => ({ ...t, nombre: nombres[t.u] || claseDe(t.clase).nombre, cl: claseDe(t.clase) }));
}
function finCombate() {
  const eq = equipoActual();
  if (!eq.length) { fuera(); return; }
  eq.forEach(g => { if (EQ.gatos[g.nombre]) EQ.gatos[g.nombre].vida = g.vida; }); guardarEq();
  const filas = eq.map(g => [g, resumen.remates[g.nombre] || 0, resumen.usadas[g.nombre] || 0]).sort((a, b) => b[1] - a[1] || b[2] - a[2]);
  const caidos = eq.filter(g => g.vida[0] <= 0).length;
  $("#resumen").innerHTML = `<h2>${T`Fin del combate`}</h2><div class="sub">${caidos > 1 ? T`${caidos} gatos caídos` : caidos ? T`1 gato caído` : T`Nadie ha caído`}</div>
    <div class="fila" style="border:0;padding:0 14px 6px"><span></span><span></span>
      <span class="n"><small>${T`vida`}</small></span><span class="n"><small>${T`remates`}</small></span><span class="n"><small>${T`habilidades`}</small></span></div>
    ${filas.map(([g, r, u], i) => `<div class="fila${i === 0 && (r || u) ? " mvp" : ""}">
      <div class="sello" style="${estilo(g.cl.color)}">${g.cl.ic ? `<img class="cl" src="${g.cl.ic}" alt="">` : ""}</div>
      <div><b>${g.nombre}${i === 0 && (r || u) ? CORONA : ""}</b><div class="rolm">${g.cl.nombre}</div></div>
      <div class="n">${Math.max(0, g.vida[0])}</div><div class="n">${r}</div><div class="n">${u}</div></div>`).join("")}
    <div class="pie-r">${T`Toca para cerrar`}</div>`;
  panel.classList.remove("leyendo", "enemigo"); panel.classList.add("resumiendo");
}
// ----- fuera de combate -----
// En casa: todos los gatos de casa con sus características, cartas y objetos, para elegir el equipo arriba.
// De aventura: los 4 del equipo (los que han salido en combate) con su vida de la última vez.
// Lo de casa y los objetos salen de la partida guardada, que MewPanel.java lee y pasa con mew.partida().
let partida = null, vista = [];
// casaViva: el juego está moviendo los gatos de casa ahora mismo (la casa está cargada, no el menú principal).
// cargada: en esta sesión ya se ha visto la casa o un combate (si no, aún no has elegido partida).
// enMapa: desde la última vez en casa se ha visto un mapa, un evento o un combate (estás de aventura).
let casaViva = false, cargada = false, enMapa = false, enCaja = new Set(), cajaPedida = null;
const EQ = Object.assign({ gatos: {}, casa: false }, JSON.parse(localStorage.getItem("mewEquipo") || "{}"));
const guardarEq = () => { try { localStorage.setItem("mewEquipo", JSON.stringify(EQ)); } catch (e) { } };
const esc = s => String(s).replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" }[c]));
const SALA = { Attic: T`Desván`, Floor1_Large: T`Planta baja`, Floor1_Small: T`Planta baja`, Floor2_Large: T`Primera planta`, Floor2_Small: T`Primera planta`, Basement: T`Sótano` };
const deAventura = () => partida ? !!partida.p.on_adventure : null;
const suma = a => a.reduce((x, y) => x + y, 0);

// ----- la caja de aventura (meter y sacar), el evento de ahora y la cola de «Sugerir equipo» -----
// MewPanel.java llama a mew.caja() cuando cambia algo: ¿casa cargada?, quién hay en la caja, la respuesta a la última
// petición (res: 1 hecho · 2 el juego no deja · 3 no está en casa · 4 pendiente; op: 1 meter · 2 sacar) y, de
// aventura, el evento que acaba de empezar (ev = su nombre en data/events, evn = cuántos van).
// menu: cuántas veces se ha abierto la pantalla de título; si sube, ya no hay partida cargada y vuelve el logo.
let cajaCola = [], evento = null, titulos = 0, salida = null, enPausa = false, pausaT = 0;
mew.caja = e => {
  if (!e) return;
  if (enPausa && !e.pausa) pausaT = Date.now();
  enPausa = !!e.pausa;
  clearTimeout(salida); salida = null;
  if (e.menu && e.menu !== titulos) {
    titulos = e.menu; casaViva = cargada = enMapa = enCombate = false; evento = null; cajaCola = []; cajaPedida = null;
    clearTimeout(finPendiente); finPendiente = null; cerrar(); cerrarAjustes(); despertar(); fuera();
  } else if (casaViva && !e.casa && !e.ev) {
    // los gatos han dejado de moverse: puede ser un tirón o una carga; si en 1,5 s siguen quietos, es que has salido
    salida = setTimeout(() => { salida = null; cajaAhora(e); }, 1500); return;
  }
  cajaAhora(e);
};
const cajaAhora = e => {
  const antes = casaViva + "|" + [...enCaja].join();
  if (!!e.casa !== casaViva) despertar();   // la casa acaba de cargarse (o de cerrarse): que se vea
  if (e.casa && !casaViva) enMapa = false;
  casaViva = !!e.casa; if (casaViva) { cargada = true; evento = null; }
  enCaja = new Set((e.caja || []).map(String));
  if (cajaPedida && String(e.id) === cajaPedida.k && e.res !== 4 && e.res !== 0) {
    const { nombre: n, op } = cajaPedida; cajaPedida = null;
    if (cajaCola.length) {   // «Sugerir equipo»: va pidiendo uno tras otro
      if (e.res !== 1) { cajaCola = []; aviso(T`Me he parado`, `${n}: ${op === 2 ? T`no ha salido de la caja` : T`el juego no lo deja entrar`}`, "caida"); }
      else setTimeout(siguienteCaja, 250);
    } else if (e.res === 1) aviso(op === 2 ? T`Fuera de la caja` : T`A la caja`, op === 2 ? T`${n} se queda en casa` : T`${n} se va de aventura`);
    else if (e.res === 2) aviso(op === 2 ? T`No ha salido` : T`No ha entrado`, op === 2 ? T`El juego no deja sacar a ${n}` : T`El juego no deja meter a ${n}`, "caida");
    else aviso(T`No lo encuentro`, T`${n} no está ahora en casa`, "caida");
  }
  if (e.ev && (!evento || evento.n !== e.evn) && !casaViva) {
    cargada = enMapa = true;
    evento = { id: e.ev, n: e.evn, t: Date.now(), oculto: false, k: e.evk ? String(e.evk) : null };
    if (EVENTOS[e.ev] && !enCombate) { despertar(); fuera(); return; }
  } else if (evento && e.evn === evento.n && e.evk && String(e.evk) !== evento.k) {
    // el juego elige el gato del evento un poco después de empezar: repintar cuando llega
    evento.k = String(e.evk);
    if (!evento.oculto && $("#equipo").classList.contains("evento")) pintarEvento();
  }
  if (panel.classList.contains("equipando") && antes !== casaViva + "|" + [...enCaja].join()) pintarFuera();
};
function pedirCaja(m, op) {
  if (!m.k) return;
  cajaPedida = { k: String(m.k), nombre: m.nombre, op };
  try { MEW.caja(op === 2 ? "-" + m.k : String(m.k)); } catch (e) { cajaPedida = null; cajaCola = []; }
}
function meterEnCaja(m, op = 1) { vibrar(20); cerrar(); pedirCaja(m, op); }
function siguienteCaja() {
  const x = cajaCola.shift();
  if (!x) return;
  if (!cajaCola.length) x.ultimo = true;
  pedirCaja(x.m, x.op);
}
mew.partida = p => {
  if (!p || !p.p) return;
  const antes = partida;
  partida = p; kinMemo.clear();
  // al salir de casa empieza otra aventura: el equipo de la anterior ya no vale
  if (p.p.on_adventure) { if (EQ.casa) { EQ.gatos = {}; EQ.casa = false; guardarEq(); } }
  else if (!EQ.casa) { EQ.casa = true; guardarEq(); }
  // el juego guarda al acabar cada combate: si se estaba en combate y ya no llega nada del registro, se ha acabado
  // (el aviso de la memoria no siempre llega: tras el último golpe los datos del combate se quedan como estaban)
  // … salvo que guarde desde el menú de pausa («Guardar y salir»), que también vale a mitad de combate
  const desdePausa = enPausa || Date.now() - pausaT < 8000;
  if (enCombate && turnosCombate && antes && antes.t !== p.t && p.p.on_adventure && !desdePausa && Date.now() - ultimaLinea > 2500) {
    enCombate = false; clearTimeout(finPendiente); finPendiente = null; finCombate(); return;
  }
  // el juego guarda al acabar el evento: pasado un rato, el evento ya no es el de ahora
  if (evento && antes && antes.t !== p.t && Date.now() - evento.t > 6000) evento = null;
  if (panel.classList.contains("equipando")) pintarFuera();
};
// lo que se ve de cada gato propio en combate se recuerda (cartas, características, vida)
function recordar(nombre, a) {
  if (!nombre) return;
  const h = a.huecos || [];
  EQ.gatos[nombre] = { clase: a.clase, vida: a.vida, mana: a.mana, st: a.st, base: a.base, t: Date.now(),
    cartas: [a.basico, ...h.slice(0, 4)].map(x => x && x.id).filter(Boolean), objs: h.slice(4, 6).map(x => x && x.id).filter(Boolean) };
  guardarEq();
}
function cartaDe(id) { const d = HAB[id]; if (!d) return null;
  return { id, nombre: d[0] || bonito(id), desc: d[1] || "", ic: d[2] ? `img/ab/${d[2]}.png` : null, mana: d[3] === "X" ? "X" : +d[3] || 0 }; }
function pasivaDe(id) { const d = PAS[id]; return d && { nombre: d[0], desc: d[1], mal: d[2] === "Disorder", sub: d[2] === "Disorder" ? T`Trastorno` : T`Pasiva` }; }
function objetoDe(id) { const d = OBJK[id]; return d && { nombre: d[0], desc: d[1], ic: d[3] ? `img/obj/${id}.png` : null,
  sub: { weapon: T`Arma`, trinket: T`Abalorio`, head: T`Cabeza`, face: T`Cara`, neck: T`Cuello` }[d[2]] || T`Objeto` }; }
// un gato de la partida (g) y lo recordado de combate (r), si lo hay, en lo que pinta el panel
// Características de verdad fuera de combate (las que miran los eventos): las de la partida, que ya llevan restadas
// las lesiones de caer en combate (−1 a una al azar), + clase + pasivas y trastornos (según su nivel) + objetos;
// luego «+n a todas por cada trastorno» y «ninguna por debajo de n». Tabla STMOD sacada de los .gon del juego.
const modDe = (id, nivel) => (nivel >= 2 && STMOD[id + "@2"]) || STMOD[id];
function statsReales(g) {
  if (!g || !g.st) return g ? g.st : null;
  const v = g.st.slice(); let td = 0, mn = 0, trast = 0;
  const suma = m => { if (!m) return; const f = Array.isArray(m) ? m : m.v;
    f.forEach((x, i) => v[i] += x); if (!Array.isArray(m)) { td += m.td || 0; mn = Math.max(mn, m.min || 0); } };
  suma(STMOD[g.cl]);
  const pas = g.pas || (g.s || []).filter(id => STMOD[id] && id !== g.cl).map(id => [id, 1]);   // partidas leídas antes
  for (const [id, nv] of pas) { suma(modDe(id, nv)); if (TRAST.includes(id)) trast++; }
  for (const id of g.obj || []) {
    const m = STMOD[id]; suma(m);
    if (m && m.aux) m.aux.forEach((x, i) => v[i] += x * ((g.aux || {})[id] || 0));   // bono = contador del objeto (Meteorito vibrante)
  }
  for (const id of g.mut || []) suma(STMOD[id]);   // mutaciones y defectos del cuerpo («legs:431»)
  return v.map(x => { const y = x + td * trast; return mn ? Math.max(mn, y) : y; });
}
// ajustes del panel también fuera de combate (en combate: mantener pulsada la pausa)
const BOTON_AJ = `<button class="dato aj" aria-label="${T`Ajustes del panel`}"><svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="3.2"/><path d="M12 2.8v2.6M12 18.6v2.6M2.8 12h2.6M18.6 12h2.6M5.5 5.5l1.8 1.8M16.7 16.7l1.8 1.8M5.5 18.5l1.8-1.8M16.7 7.3l1.8-1.8"/></svg></button>`;
// dibujos del juego para el contador (como arriba en el mapa)
const ICO_MONEDA = `<img src="img/casa/moneda.png" alt="${T`Monedas`}">`, ICO_COMIDA = `<img src="img/casa/comida.png" alt="${T`Comida`}">`;
function modelo(g, r) {
  const vistos = new Set(), m = { cartas: [], pasivas: [], objs: [] };
  for (const id of g ? g.s : []) {
    if (vistos.has(id) || id === "DefaultMove" || id === g.cl) continue; vistos.add(id);
    let x;
    if ((x = cartaDe(id))) m.cartas.push(x); else if ((x = pasivaDe(id))) m.pasivas.push(x); else if ((x = objetoDe(id))) m.objs.push(x);
  }
  if (r) {   // en combate se ven las cartas y la vida de ahora
    const c = (r.cartas || []).map(cartaDe).filter(Boolean);
    if (c.length) m.cartas = c;
    if (!m.objs.length) m.objs = (r.objs || []).map(id => objeto({ id, m: 0 })).filter(Boolean).map(o => ({ ...o, sub: o.tipo }));
  }
  // en combate, las de ese momento (con sus subidas y bajadas); fuera, las de verdad de la partida
  const st = r && r.st && (enCombate || !g) ? r.st : statsReales(g), base = r && r.base ? r.base : g.base;
  // de aventura, la vida de ahora sale de la partida (-1 = sin daño); la máxima, de lo visto en combate
  // fuera de combate el máximo es 4 × CON (Shak CON 10 → 40, Halowee 6 → 24, como en el juego) y la vida guardada
  // se recorta a él (Shak acabó el combate con 44 por una subida de CON que ya no tiene)
  let vida = r && r.vida ? r.vida.slice() : null;
  if (g && g.hp != null && partida && partida.p.on_adventure && !(r && enCombate)) {
    const max = st && st[2] > 0 ? 4 * st[2] : vida ? vida[1] : null;
    if (max) vida = [g.hp >= 0 ? Math.min(g.hp, max) : max, max];
    else if (g.hp >= 0) vida = [g.hp, g.hp];
  }
  return { ...m, nombre: g ? g.n : r.nombre, cl: claseDe(r && r.clase ? r.clase : g.cl), st, base, g,
    vida, sala: !r && g && g.hab ? SALA[g.hab] || bonito(g.hab) : "", caido: !!(r && r.vida && r.vida[0] <= 0),
    // jubilado: ya ha ido de aventura y no puede volver a salir · jubiladísimo: ya ha defendido la casa y no lucha más
    les: g && g.les && LES[g.les] ? LES[g.les] : null,
    nv: g && g.nv ? g.nv : null,
    jub: !!(g && g.jub > 0), ultra: !!(g && g.def > 0), k: g ? g.k : null, sx: g ? g.sx : null, nac: g ? g.nac : null,
    gatito: !!(g && g.nac != null && partida && partida.p.current_day != null && partida.p.current_day - g.nac <= 1) };
}
const JUB = '<img class="jb" src="img/jubilado.png" alt="">';
const SEXO = { 0: ["male", T`Macho`], 1: ["female", T`Hembra`], 2: ["neutral", T`Sin sexo`] };   // como en la ficha del juego (15 gatos comprobados)
const sexo = m => SEXO[m.sx] ? `<img class="sx" src="img/casa/${SEXO[m.sx][0]}.png" alt="${SEXO[m.sx][1]}">` : "";
const etiqueta = m => m.ultra ? `<span class="tag ultra">${JUB}${T`Jubiladísimo`}</span>` : m.jub ? `<span class="tag">${JUB}${T`Jubilado`}</span>`
  : m.k && enCaja.has(String(m.k)) ? `<span class="tag caja">${T`En la caja`}</span>` : m.gatito ? `<span class="tag gatito">${T`Gatito`}</span>` : "";
const selloMini = cl => `<span class="sello mini" style="${estilo(cl.color)}">${cl.ic ? `<img class="cl" src="${cl.ic}" alt="">` : ""}</span>`;
function tarjeta(m, i, top, enCasa, marca) {
  const iconos = m.cartas.filter(c => c.ic).slice(0, 6).map(c => `<img src="${c.ic}" alt="">`).join("");
  const objs = m.objs.filter(o => o.ic).map(o => `<img class="o" src="${o.ic}" alt="">`).join("");
  const tag = enCasa ? etiqueta(m) : "", sub = [enCasa && m.g && m.g.cl === "Colorless" && m.sala && !tag ? "" : m.cl.nombre + (m.nv > 1 ? T` · Nv. ${m.nv}` : ""), m.les && !enCasa ? T`lesionado` : "", tag ? "" : m.sala].filter(Boolean).join(" · ");
  const lesJ = j => m.les && m.les[1] && m.les[1][j] < 0;   // la característica que bajó la lesión (ya restada)
  return `<button class="gato${m.caido ? " caido" : ""}${enCasa && m.ultra ? " gastado" : ""}" data-i="${i}" aria-label="${esc(m.nombre)}, ${esc(sub)}${m.ultra ? `, ${T`Jubiladísimo`}` : m.jub && enCasa ? `, ${T`Jubilado`}` : ""}">
    <div class="fila1"><div class="sello" style="${estilo(m.cl.color)}">${m.cl.ic ? `<img class="cl" src="${m.cl.ic}" alt="">` : ""}</div>
      <div class="quien"><b>${sexo(m)}${esc(m.nombre)}</b><div class="rolm">${esc(m.caido ? T`Ha caído` : sub)}</div>${m.caido ? "" : tag}
      ${m.vida ? `<div class="barra"><i style="width:${Math.max(0, 100 * m.vida[0] / Math.max(1, m.vida[1]))}%"></i><span>${Math.max(0, m.vida[0])}/${m.vida[1]}</span></div>` : ""}</div></div>
    <div class="sts">${CLAVE_ST.map((k, j) => `<span class="${[top && top[j] === m.st[j] ? "top" : "", marca === k ? "marca" : "", lesJ(j) ? "les" : ""].join(" ").trim()}"${lesJ(j) ? ` title="${T`Bajada por una lesión`}"` : ""}><img src="img/st-${k}.png" alt="">${m.st[j]}</span>`).join("")}</div>
    <div class="lleva">${iconos}${objs ? `<i></i>${objs}` : ""}${!iconos && !objs ? `<em>${T`Sin cartas aprendidas`}</em>` : ""}</div></button>`;
}
// lo mejor de cada característica en un grupo, solo si destaca (como mucho 2 empatados; si no, el dorado no dice nada)
const mejores = ms => ms.length > 1 ? CLAVE_ST.map((k, j) => { const mx = Math.max(...ms.map(m => m.st[j]));
  return ms.filter(m => m.st[j] === mx).length <= 2 ? mx : null; }) : null;
const stNombre = k => (ST.find(s => s[0] === k) || [k, k.toUpperCase()])[1];

// ----- familia: padres, endogamia y mejores parejas (archivo «pedigree» de la partida) -----
// Coeficiente de endogamia clásico; da el mismo valor que guarda el juego (comprobado en los 301 gatos de la partida).
const kinMemo = new Map();
function kin(x, y) {
  if (x == null || y == null || x < 0 || y < 0) return 0;
  if (x === y) { const p = partida.ped[x]; return (1 + (p ? kin(p[0], p[1]) : 0)) / 2; }
  if (x < y) [x, y] = [y, x];   // el de clave mayor nació después: no puede ser antepasado del otro
  const c = x + "|" + y;
  if (kinMemo.has(c)) return kinMemo.get(c);
  const p = partida.ped[x], v = p ? (kin(p[0], y) + kin(p[1], y)) / 2 : 0;
  kinMemo.set(c, v); return v;
}
const nivelEndo = f => f > .8 ? 4 : f > .5 ? 3 : f > .25 ? 2 : f > .1 ? 1 : 0;   // umbrales del juego
function nombreDe(k) {
  if (k == null || k < 0) return null;
  const g = partida && [...(partida.casa || []), ...(partida.fuera || [])].find(x => x.k === k);
  return g ? g.n : partida && partida.nom && partida.nom[k] || null;
}
function parejas(m) {
  if (!partida || !partida.ped || m.k == null) return [];
  return (partida.casa || []).map(g => modelo(g, null))
    .filter(o => o.k !== m.k && !o.gatito && (m.sx === 2 || o.sx === 2 || m.sx !== o.sx))
    .map(o => { const f = kin(m.k, o.k), mx = CLAVE_ST.map((k, j) => Math.max(m.base[j], o.base[j]));
      return { o, f, n: nivelEndo(f), mx, pot: suma(mx) }; })
    .sort((a, b) => (b.pot - 6 * Math.max(0, b.n - 1)) - (a.pot - 6 * Math.max(0, a.n - 1)) || a.f - b.f).slice(0, 3);
}
function htmlFamilia(m) {
  if (!partida || !partida.ped || m.k == null) return "";
  const p = partida.ped[m.k];
  const padre = k => esc(nombreDe(k) || T`un gato que ya no está`);
  const padres = !p || (p[0] < 0 && p[1] < 0) ? T`Llegó de fuera: sus padres no son de tu casa` : m.sx === 1 ? T`Hija de ${padre(p[0])} y ${padre(p[1])}` : m.sx === 0 ? T`Hijo de ${padre(p[0])} y ${padre(p[1])}` : T`Cría de ${padre(p[0])} y ${padre(p[1])}`;
  const n = p ? nivelEndo(p[2]) : 0, ps = m.gatito ? [] : parejas(m);
  return `<h3>${T`Familia`}</h3><div class="fam"><span>${padres}</span><span class="endo e${n}">${esc(ENDO[n] || "")}</span></div>
    ${ps.length ? `<h3>${T`Mejores parejas en casa`}</h3>
    <div class="parejas">${ps.map(x => `<div class="pareja">${selloMini(x.o.cl)}
      <div class="pq"><b>${sexo(x.o)}${esc(x.o.nombre)}</b><span class="endo e${x.n}">${esc(ENDO[x.n] || "")}</span></div>
      <div class="pmx">${CLAVE_ST.map((k, j) => `<span${x.mx[j] > m.base[j] ? ' class="sube"' : ""}><img src="img/st-${k}.png" alt="">${x.mx[j]}</span>`).join("")}</div></div>`).join("")}</div>
    <div class="nota-c">${T`Cada gatito saca cada característica de uno de los dos padres: estos números son lo máximo que puede sacar (con más Estimulación en casa, más fácil). En verde, lo que mejora a ${esc(m.nombre)}.`}</div>` : ""}`;
}

// ----- la casa: lo que dan los muebles de cada habitación -----
// Comprobado con los carteles del juego: cada habitación tiene su comodidad, estimulación, salud y mutación; la
// comodidad baja 1 por cada gato a partir del 5.º; el atractivo es de toda la casa (la suma de todos los muebles).
const CASA_IC = k => `<img class="ci" src="img/casa/${k}.png" alt="">`;
const POR_SALA = [0, 1, 4, 3];   // índices de CASA en el orden del cartel del juego
function salas() {
  if (!partida || !partida.mue) return [];
  const por = {};
  for (const [mu, hab] of partida.mue) {
    if (!hab) continue;   // guardado, sin colocar
    const s = por[hab] || (por[hab] = { hab, v: [0, 0, 0, 0, 0], n: 0, gatos: 0 });
    const e = MUE[mu]; if (e) e.forEach((x, i) => s.v[i] += x); s.n++;
  }
  for (const g of partida.casa || []) if (por[g.hab]) por[g.hab].gatos++;
  const ss = Object.values(por).sort((a, b) => b.gatos - a.gatos || b.n - a.n);
  ss.forEach(s => { s.muebles = s.v[0]; s.v[0] -= Math.max(0, s.gatos - 4); });
  return ss;
}
const atractivo = ss => suma(ss.map(s => s.v[2]));
function htmlSalas() {
  const ss = salas();
  if (!ss.length) return "";
  return `<button class="salas" id="bSalas" aria-label="${T`Estadísticas de la casa, toca para ver qué hace cada una`}">${ss.map(s => `<span class="sala"><span class="sn"><b>${esc(SALA[s.hab] || bonito(s.hab))}</b><small>${s.gatos === 1 ? T`1 gato` : T`${s.gatos} gatos`}</small></span>
    ${POR_SALA.map(i => `<span class="cv${s.v[i] < 0 ? " neg" : ""}">${CASA_IC(CASA[i][0])}${s.v[i]}</span>`).join("")}</span>`).join("")}
    <span class="sala toda"><span class="cv">${CASA_IC("appeal")}${atractivo(ss)}</span></span></button>`;
}
function leerSalas() {
  const ss = salas(), nom = s => esc(SALA[s.hab] || bonito(s.hab));
  const fila = i => i === 2 ? `<em>${T`Toda la casa`} <b>${atractivo(ss)}</b></em>`
    : ss.map(s => `<em>${nom(s)} <b>${s.v[i]}</b>${i === 0 && s.gatos > 4 ? ` <small>${T`(${s.muebles} de muebles − ${s.gatos - 4} por gatos de más)`}</small>` : ""}</em>`).join("");
  abrirHoja({ nombre: T`Tu casa`, ficha: true, completa: true, sub: T`Lo mismo que los carteles del juego, sacado de tus muebles · toca para cerrar`,
    html: `<div class="casa-ex">${[0, 1, 2, 4, 3].map(i => `<div class="cx"><span class="cxi">${CASA_IC(CASA[i][0])}</span><div><b>${esc(CASA[i][1])}</b><span>${esc(CASA[i][2])}</span>
      <div class="cxs">${fila(i)}</div></div></div>`).join("")}</div>
      <div class="nota-c">${T`Cada habitación cuenta por separado, salvo el atractivo, que es de toda la casa. La comodidad baja 1 por cada gato a partir del quinto en la misma habitación: repartirlos ayuda. La caca resta comodidad y salud.`}</div>` });
}

// ----- orden y filtro de la lista de casa (se recuerdan) -----
const ORD = Object.assign({ k: "total", cl: "" }, JSON.parse(localStorage.getItem("mewOrden") || "{}"));
const guardarOrd = () => { try { localStorage.setItem("mewOrden", JSON.stringify(ORD)); } catch (e) { } };
function ordenar(ms) {
  const j = CLAVE_ST.indexOf(ORD.k);
  const f = ORD.k === "edad" ? (a, b) => (b.nac || 0) - (a.nac || 0) || suma(b.st) - suma(a.st)
    : j >= 0 ? (a, b) => b.st[j] - a.st[j] || suma(b.st) - suma(a.st) : (a, b) => suma(b.st) - suma(a.st);
  return ms.sort(f);
}
function htmlHerramientas() {
  const cl = ORD.cl && CLASES[ORD.cl] ? claseDe(ORD.cl) : null;
  return `<div class="herr">
    <div class="ord" role="group" aria-label="${T`Ordenar la lista`}">
      <button data-o="total" aria-pressed="${ORD.k === "total"}">${T`Total`}</button>
      ${CLAVE_ST.map(k => `<button class="ic" data-o="${k}" aria-pressed="${ORD.k === k}" aria-label="${T`Ordenar por ${esc(stNombre(k))}`}"><img src="img/st-${k}.png" alt=""></button>`).join("")}
      <button data-o="edad" aria-pressed="${ORD.k === "edad"}">${T`Jóvenes`}</button>
    </div>
    <button class="fcl${cl ? " on" : ""}" id="bClase">${cl ? `${selloMini(cl)}${esc(cl.nombre)}<i aria-label="${T`quitar filtro`}">×</i>` : T`Clases`}</button>
    <button class="sugerir" id="bSugerir">${T`Sugerir equipo`}</button>
  </div>`;
}
function elegirClase(todos) {
  const cuenta = {};
  todos.forEach(m => { const c = m.g && m.g.cl; if (c) cuenta[c] = (cuenta[c] || 0) + 1; });
  abrirHoja({ nombre: T`Filtrar por clase`, ficha: true, completa: true, sub: T`Toca una para ver solo esos gatos`,
    html: `<div class="clases">${Object.keys(cuenta).sort((a, b) => cuenta[b] - cuenta[a]).map(c => { const x = claseDe(c);
      return `<button class="cla" data-c="${c}">${selloMini(x)}<span>${esc(x.nombre)}</span><small>${cuenta[c]}</small></button>`; }).join("")}</div>` });
  $("#hDesc").querySelectorAll(".cla").forEach(b => b.onclick = e => { e.stopPropagation(); ORD.cl = b.dataset.c; guardarOrd(); vibrar(8); cerrar(); pintarFuera(); });
}

// ----- sugerir equipo: los 4 mejores que pueden salir, con clases distintas si se puede -----
function sugerir(todos) {
  const cand = todos.filter(m => !m.jub && !m.ultra && !m.gatito).sort((a, b) => suma(b.st) - suma(a.st)).slice(0, 14);
  if (cand.length <= 4) return cand;
  let mejor = null, mv = -1e9;
  const n = cand.length;
  for (let a = 0; a < n; a++) for (let b = a + 1; b < n; b++) for (let c = b + 1; c < n; c++) for (let d = c + 1; d < n; d++) {
    const eq = [cand[a], cand[b], cand[c], cand[d]];
    // total de puntos + clases distintas + cubrir bien cada característica (cada evento mira una)
    const v = suma(eq.map(m => suma(m.st))) + 3 * new Set(eq.map(m => m.cl.nombre)).size
      + .5 * suma(CLAVE_ST.map((k, j) => Math.max(...eq.map(m => m.st[j]))));
    if (v > mv) { mv = v; mejor = eq; }
  }
  return mejor;
}
function porQue(m, eq) {
  // su punto fuerte dentro del equipo propuesto
  let best = null;
  CLAVE_ST.forEach((k, j) => { const mx = Math.max(...eq.map(o => o.st[j]));
    if (m.st[j] === mx && eq.filter(o => o.st[j] === mx).length === 1 && (!best || m.st[j] > best[1])) best = [k, m.st[j]]; });
  return best ? T`el mejor en ${stNombre(best[0]).toLowerCase()} (${best[1]})` : T`${suma(m.st)} puntos en total`;
}
function abrirSugerencia(todos) {
  const eq = sugerir(todos);
  if (!eq || !eq.length) { aviso(T`Nadie puede salir`, T`No hay gatos libres para ir de aventura`, "caida"); return; }
  const ks = new Set(eq.map(m => String(m.k))), sobran = [...enCaja].filter(k => !ks.has(k)), faltan = eq.filter(m => !enCaja.has(String(m.k)));
  abrirHoja({ nombre: T`Equipo sugerido`, ficha: true, completa: true,
    sub: T`Los que más suman, con clases distintas si se puede y cubriendo todas las características`,
    html: `<div class="sug">${eq.map(m => `<div class="sg">${selloMini(m.cl)}
        <div class="sq"><b>${sexo(m)}${esc(m.nombre)}</b><span>${esc(m.cl.nombre)} · ${esc(porQue(m, eq))}</span></div>
        ${enCaja.has(String(m.k)) ? `<span class="ya">${T`En la caja`}</span>` : ""}
        <div class="pmx">${CLAVE_ST.map((k, j) => `<span><img src="img/st-${k}.png" alt="">${m.st[j]}</span>`).join("")}</div></div>`).join("")}</div>
      ${!casaViva ? `<div class="encaja llena">${T`Entra en casa para meterlos en la caja`}</div>`
        : !faltan.length && !sobran.length ? `<div class="encaja">${T`Ya están en la caja`}</div>`
        : `<button class="a-caja" id="aSug">${sobran.length ? T`Cambiar la caja por estos ${eq.length}` : faltan.length === eq.length ? T`Meter los ${eq.length} en la caja` : T`Meter los ${faltan.length} que faltan en la caja`}</button>`}` });
  const b = $("#aSug");
  if (b) b.onclick = e => { e.stopPropagation(); vibrar(20); cerrar();
    const quien = k => (partida.casa || []).map(g => modelo(g, null)).find(m => String(m.k) === k);
    cajaCola = [...sobran.map(k => ({ m: quien(k), op: 2 })).filter(x => x.m), ...faltan.map(m => ({ m, op: 1 }))];
    siguienteCaja(); };
}

// ----- sin partida cargada: la tierra de debajo de la colina del título, con el logo -----
// [objeto del juego, x, y, ancho, giro]
const ENTERRADO = [["BonesHat", 1112, 236, 124, 14], ["GoldenEgg", 84, 236, 84, -20], ["DryBoneMask", 400, 214, 118, -10], ["WishBone", 706, 208, 84, 24],
  ["HeavyRock", 1172, 556, 96, 6], ["BoneClub", 86, 600, 128, 38], ["MomsRing", 520, 668, 82, 16], ["GoldenTooth", 800, 690, 84, -14],
  ["SoulJar", 620, 882, 150, -9], ["RaptorEgg", 1080, 956, 168, 12], ["Pinworm", 470, 968, 82, 10], ["Rocks", 842, 972, 118, -4], ["CowSkull", 262, 1016, 124, -8]];
function pintarTitulo(el) {
  if (el.classList.contains("titulo")) return;
  el.className = "capa equipo titulo";
  const ojos = `<svg class="ojos" viewBox="0 0 170 74">${[40, 130].map((x, i) => `<g transform="rotate(${i ? -10 : 10} ${x} 37)"><path class="iris" d="M${x - 33} 37C${x - 24} 10 ${x - 10} 4 ${x} 4S${x + 24} 10 ${x + 33} 37C${x + 24} 62 ${x + 10} 69 ${x} 69S${x - 24} 62 ${x - 33} 37Z"/><g class="pupila"><ellipse cx="${x}" cy="36" rx="11" ry="25" fill="#080506"/><circle cx="${x + 6}" cy="22" r="5" fill="#f4eee4"/></g></g>`).join("")}</svg>`;
  el.innerHTML = ENTERRADO.map(([n, x, y, w, r]) => `<img class="ent" src="img/obj/${n}.png" alt="" draggable="false" style="--x:${x}px;--y:${y}px;--w:${w}px;--r:${r}deg">`).join("")
    + `<div class="arana"><img src="img/obj/SpiderHat.png" alt=""></div><div class="boca esta" style="left:20px;top:757px">${ojos}</div><div class="boca" style="left:940px;top:634px">${ojos}</div>`
    + `<img class="logo" src="img/logo.svg" alt="Mewgenics" draggable="false">`;
  el.querySelectorAll(".ent").forEach(o => {
    o.onpointerdown = () => { vibrar(8); o.classList.remove("toca"); void o.offsetWidth; o.classList.add("toca"); };
    o.onanimationend = () => o.classList.remove("toca");
  });
}
function despedirTitulo(el) {
  el.classList.remove("titulo");
  const v = document.createElement("div"); v.className = "capa equipo titulo adios"; v.setAttribute("aria-hidden", "true");
  v.append(...el.childNodes); el.after(v); setTimeout(() => v.remove(), 620);
}
// el gato de la madriguera: mira hacia donde tocas y, si lo tocas a él (o se aburre), se va a la otra boca
let mudanza = null;
function mudarGato() {
  const a = document.querySelector("#equipo.titulo .boca.esta"); if (!a || mudanza) return;
  const b = [...document.querySelectorAll("#equipo.titulo .boca")].find(x => x !== a);
  a.classList.remove("esta"); mudanza = setTimeout(() => { mudanza = null; b.classList.add("esta"); }, 900);
}
$("#equipo").addEventListener("pointerdown", e => {
  const b = document.querySelector("#equipo.titulo .boca.esta"); if (!b) return;
  if (e.target.closest(".boca") === b) { vibrar(15); mudarGato(); return; }
  const r = b.getBoundingClientRect(), dx = e.clientX - r.left - r.width / 2, dy = e.clientY - r.top - r.height / 2, d = Math.hypot(dx, dy) || 1;
  b.style.setProperty("--ox", `${Math.round(dx / d * 13)}px`); b.style.setProperty("--oy", `${Math.round(dy / d * 7)}px`);
});
setInterval(() => { if (!panel.classList.contains("atenuado")) mudarGato(); }, 17000);

// ----- pintar fuera de combate -----
function pintarFuera() {
  const p = partida ? partida.p : {}, el = $("#equipo"), datos = [];
  // qué enseñar: la casa solo si está cargada de verdad; antes de elegir partida, una espera
  // (al salir de casa al menú suena la intro: sin aventura en marcha, ya sale el logo y no el equipo de la última)
  const av = casaViva ? false : cargada && (enMapa || deAventura()) ? true : null;
  el.classList.remove("evento");
  if (av === null) {
    vista = []; pintarTitulo(el);
    return;
  }
  // la casa se está abriendo y la partida aún no ha llegado: sigue la misma escena
  if (av === false && !partida) { pintarTitulo(el); return; }
  if (el.classList.contains("titulo")) despedirTitulo(el);
  if (av && evento && !evento.oculto && EVENTOS[evento.id]) { pintarEvento(); return; }
  if (p.current_day) datos.push(`<span class="dato">${T`Día ${p.current_day}`}</span>`);
  let html, todosCasa = [];
  if (av === false) {
    // grupos: los que pueden salir de aventura, los gatitos, los jubilados (defienden la casa) y los jubiladísimos
    const dentro = m => m.k && enCaja.has(String(m.k)) ? 1 : 0;
    todosCasa = (partida.casa || []).map(g => modelo(g, null));
    const filtro = ORD.cl ? todosCasa.filter(m => m.g && m.g.cl === ORD.cl) : todosCasa;
    const todos = ordenar(filtro.slice()).sort((x, y) => dentro(y) - dentro(x));
    if (casaViva) datos.unshift(`<span class="dato caja">${T`Caja ${enCaja.size}/4`}</span>`);
    const grupos = [[T`Pueden ir de aventura`, todos.filter(m => !m.jub && !m.ultra && !m.gatito), true],
                    [T`Gatitos · aún no pueden salir de aventura`, todos.filter(m => m.gatito && !m.jub && !m.ultra), false],
                    [T`Jubilados · ya no salen de aventura, pero pueden defender la casa`, todos.filter(m => m.jub && !m.ultra), true],
                    [T`Jubiladísimos · ya defendieron la casa y no vuelven a luchar`, todos.filter(m => m.ultra), false]].filter(gr => gr[1].length);
    vista = grupos.flatMap(gr => gr[1]);
    if (p.house_gold != null) datos.push(`<span class="dato rec">${ICO_MONEDA}${p.house_gold}</span>`);
    if (p.house_food != null) datos.push(`<span class="dato rec">${ICO_COMIDA}${p.house_food}</span>`);
    if (p.next_house_boss && p.house_boss_countdown > 0) datos.push(`<span class="dato jefe">${p.house_boss_countdown > 1 ? T`Jefe en ${p.house_boss_countdown} días` : T`Jefe en 1 día`}</span>`);
    const marca = CLAVE_ST.includes(ORD.k) ? ORD.k : null;
    html = `<div class="ecab"><div><h2>${T`En casa`}</h2>${ayuda("casa", T`Toca un gato para ver su ficha y con quién criar · en dorado, lo mejor de cada grupo`)}</div>
      <div class="datos">${datos.join("")}${BOTON_AJ}</div></div>
      ${htmlSalas()}${htmlHerramientas()}
      <div class="lista">${vista.length ? grupos.map(([titulo, ms, oro]) =>
          `<h3 class="grupo">${titulo} <b>${ms.length}</b></h3><div class="rejilla">${ms.map(m => tarjeta(m, vista.indexOf(m), oro ? mejores(ms) : null, true, marca)).join("")}</div>`).join("")
        : ORD.cl ? `<div class="vacio"><b>${T`No hay ${esc(claseDe(ORD.cl).nombre)} en casa`}</b>${T`Toca la clase de arriba para quitar el filtro.`}</div>`
        : `<div class="vacio"><b>${T`No veo gatos en casa`}</b>${T`Cuando el juego guarde la partida aparecerán aquí.`}</div>`}</div>`;
  } else {
    vista = equipoAventura();
    if (p.on_adventure) {
      if (p.adventure_coins != null) datos.push(`<span class="dato rec">${ICO_MONEDA}${p.adventure_coins}</span>`);
      if (p.adventure_food != null) datos.push(`<span class="dato rec">${ICO_COMIDA}${p.adventure_food}</span>`);
      if (p.next_house_boss && p.house_boss_countdown > 0) datos.push(`<span class="dato jefe">${p.house_boss_countdown > 1 ? T`Jefe en ${p.house_boss_countdown} días` : T`Jefe en 1 día`}</span>`);
    }
    const zona = partida && partida.zona && ZONA[partida.zona];
    html = `<div class="ecab"><div><h2>${p.on_adventure ? esc(zona || T`De aventura`) : T`Fuera de combate`}</h2>
        ${ayuda("aventura", T`En dorado, el mejor del equipo en cada característica: la que mira cada evento`)}</div>
      <div class="datos">${datos.join("")}${BOTON_AJ}</div></div>
      <div class="lista">${vista.length ? `<div class="rejilla">${vista.map((m, i) => tarjeta(m, i, mejores(vista), false)).join("")}</div>`
        : `<div class="vacio"><b>${T`Aún no conozco a tu equipo`}</b>${T`Aparecerá aquí en cuanto el juego guarde o cada gato juegue su primer turno.`}</div>`}</div>`;
  }
  el.classList.toggle("aventura", av !== false);
  el.innerHTML = html + (av !== false && AYUDA.aventura ? `<div class="pie-r">${T`Se atenúa solo para cuidar la pantalla`}</div>` : "");
  el.querySelectorAll(".gato").forEach(b => b.onclick = () => { vibrar(8); leerGato(vista[+b.dataset.i]); });
  el.querySelectorAll(".dato.aj").forEach(b => b.onclick = () => abrirAjustes());
  ajustarTitulo(); ajustarNombres();
  const bs = $("#bSalas"); if (bs) bs.onclick = () => { vibrar(8); leerSalas(); };
  el.querySelectorAll(".ord button").forEach(b => b.onclick = () => { ORD.k = b.dataset.o; guardarOrd(); vibrar(8); pintarFuera(); });
  const bc = $("#bClase"); if (bc) bc.onclick = () => { vibrar(8); if (ORD.cl) { ORD.cl = ""; guardarOrd(); pintarFuera(); } else elegirClase(todosCasa); };
  const bg = $("#bSugerir"); if (bg) bg.onclick = () => { vibrar(12); abrirSugerencia(todosCasa); };
}
// el equipo de aventura: de la partida (archivo adventure_state) y, si no, lo visto en combate
function equipoAventura() {
  const todos = partida ? [...(partida.fuera || []), ...(partida.casa || [])] : [];
  const ids = partida && partida.p.on_adventure ? partida.equipo || [] : [];
  if (ids.length) return ids.map(k => todos.find(g => g.k === k)).filter(Boolean).map(g => modelo(g, EQ.gatos[g.n] || null));
  return Object.entries(EQ.gatos).sort((a, b) => b[1].t - a[1].t).slice(0, 4)
    .map(([n, r]) => modelo(todos.find(g => g.n === n) || null, { ...r, nombre: n }));
}

// ----- un evento de aventura: cada opción, qué característica mira, tu equipo en ella y qué puede pasar -----
function pintarEvento() {
  const ev = EVENTOS[evento.id], el = $("#equipo"), eq = equipoAventura();
  vista = eq;
  const res = r => r.map(([t, s]) => `<span class="ef ${t}">${esc(s)}</span>`).join("");
  const rama = (x, titulo, cls) => x ? `<div class="rama ${cls}"><em>${titulo}</em><div>${res(x.c || [])}${x.r && x.r.length ? `<span class="aveces">${T`a veces`}</span>${res(x.r)}` : ""}</div></div>` : "";
  // el gato que hace el evento (lo dice el juego: evk); los demás quedan como referencia
  const hace = evento.k ? eq.find(m => String(m.k) === evento.k) : null;
  el.classList.add("aventura", "evento");
  el.innerHTML = `<div class="ecab"><div><h2>${esc(ev.t || T`Evento`)}</h2>
      <div class="sub">${hace ? T`Lo hace ${`<b class="hace-n">${esc(hace.nombre)}</b>`} · cada opción sale bien o mal según su característica`
        : T`Evento · cada opción sale bien o mal según una característica del gato que lo hace`}</div></div>
      <div class="datos"><button class="dato volver" id="bVolver">${T`Ver el equipo`}</button>${BOTON_AJ}</div></div>
    <div class="lista"><div class="ops">${ev.o.map(o => {
      const j = CLAVE_ST.indexOf(o.st);
      const vals = j >= 0 ? eq.map(m => [m, m.st[j]]).sort((a, b) => (b[0] === hace) - (a[0] === hace) || b[1] - a[1]) : [];
      const mx = vals.length ? Math.max(...vals.map(x => x[1])) : 0;
      return `<div class="op-ev">
        <div class="op-cab"><b>${esc(o.l)}</b>${j >= 0 ? `<span class="tira"><img src="img/st-${o.st}.png" alt="">${esc(stNombre(o.st))}</span>` : `<span class="tira sin">${T`Sin tirada`}</span>`}${o.req ? `<span class="req">${typeof o.req === "string" ? T`Pide llevar: ${esc(OBJK[o.req] ? OBJK[o.req][0] : OBJ[o.req] ? OBJ[o.req].n : o.req)}` : T`Pide algo`}</span>` : ""}</div>
        ${typeof o.req === "string" ? (() => {   // ¿quién del equipo lo lleva? (según la partida guardada)
          const con = eq.filter(m => m.g && (m.g.obj || []).includes(o.req));
          return `<div class="ev-lleva ${con.length ? "si" : "no"}">${con.length
            ? T`Lo lleva ${con.map(m => esc(m.nombre)).join(T` y `)}` + (hace && !con.includes(hace) ? T`, pero el evento lo hace ${esc(hace.nombre)}` : "")
            : T`Nadie del equipo lo lleva`}</div>`; })() : ""}
        ${vals.length ? `<div class="quien-ev${hace ? " con-hace" : ""}">${vals.map(([m, v]) => `<span class="${hace ? (m === hace ? "hace" : "otro") : v === mx ? "top" : ""}">${selloMini(m.cl)}<i>${esc(m.nombre)}${m === hace ? `<small>${T`lo hace`}</small>` : ""}</i><b>${v}</b></span>`).join("")}</div>` : ""}
        <div class="ramas">${rama(o.g, j >= 0 ? T`Si sale bien` : T`Qué pasa`, "bien")}${rama(o.b, T`Si sale mal`, "mal")}</div></div>`; }).join("")}</div></div>
    <div class="pie-r">${T`Sacado de los archivos del juego · la suerte también cuenta`}</div>`;
  $("#bVolver").onclick = () => { vibrar(8); evento.oculto = true; pintarFuera(); };
  document.querySelectorAll("#equipo .dato.aj").forEach(b => b.onclick = () => abrirAjustes());
  ajustarTitulo();
}

function leerGato(m) {
  const lista = [];
  const item = (x, sub) => { const i = lista.push(x) - 1;
    return `<button class="it${x.mal ? " mal" : ""}${x.ic ? "" : " sin"}" data-l="${i}">${x.ic ? `<img src="${x.ic}" alt="">` : ""}<span>${esc(x.nombre)}<small>${esc(sub)}</small></span></button>`; };
  const coste = c => c.mana === "X" ? T`Todo el maná` : c.mana ? T`${c.mana} de maná` : T`Gratis`;
  const dentro = m.k && enCaja.has(String(m.k));
  const html = `<div class="sts7">${CLAVE_ST.map((k, j) => { const d = m.st[j] - m.base[j];
      return `<span><img src="img/st-${k}.png" alt="">${m.st[j]}<small>${d ? `${d > 0 ? "+" : ""}${d}` : "&nbsp;"}</small></span>`; }).join("")}</div>
    ${m.les ? `<div class="lesion"><b>${T`Lesión:`}</b> ${esc(m.les[0])}${m.les[1].some(x => x) ? ` · ${CLAVE_ST.map((k, j) => m.les[1][j]
        ? `${m.les[1][j] > 0 ? "+" : "−"}${Math.abs(m.les[1][j])} <img src="img/st-${k}.png" alt="${k}">` : "").join(" ")} ${T`(ya contado)`}` : ""}</div>` : ""}
    ${casaViva && m.k && !m.jub && !m.ultra && !m.gatito && !m.vida ? (dentro
        ? `<button class="a-caja sacar" id="aSacar">${T`Sacar de la caja de aventura`}</button>`
        : enCaja.size >= 4 ? `<div class="encaja llena">${T`La caja de aventura ya está llena`}</div>`
        : `<button class="a-caja" id="aCaja">${T`Meter en la caja de aventura`}</button>`) : ""}
    ${m.cartas.length ? `<h3>${T`Cartas`}</h3><div class="lst">${m.cartas.map(c => item(c, coste(c))).join("")}</div>` : ""}
    ${m.pasivas.length ? `<h3>${T`Pasivas`}</h3><div class="lst">${m.pasivas.map(x => item(x, x.sub)).join("")}</div>` : ""}
    ${m.objs.length ? `<h3>${T`Lleva`}</h3><div class="lst">${m.objs.map(o => item(o, o.sub || T`Objeto`)).join("")}</div>` : ""}
    ${partida && !partida.p.on_adventure ? htmlFamilia(m) : ""}`;
  abrirHoja({ ic: m.cl.ic, clase: true, color: m.cl.color, nombre: m.nombre, ficha: true, completa: true,
    sub: [m.cl.nombre, m.nv ? T`nivel ${m.nv}` : "", SEXO[m.sx] ? SEXO[m.sx][1] : "", m.vida ? T`vida ${Math.max(0, m.vida[0])}/${m.vida[1]}` : "", m.sala].filter(Boolean).join(" · ")
      + (m.ultra ? `<br>${T`Jubiladísimo: ya defendió la casa y no vuelve a luchar`}` : m.jub && !m.vida ? `<br>${T`Jubilado: no puede volver a salir de aventura`}` : "")
      + `<br>${T`Toca una para leer qué hace`}`, html });
  const bc = $("#aCaja"); if (bc) bc.onclick = e => { e.stopPropagation(); meterEnCaja(m, 1); };
  const bs = $("#aSacar"); if (bs) bs.onclick = e => { e.stopPropagation(); meterEnCaja(m, 2); };
  $("#hDesc").querySelectorAll(".it").forEach(b => b.onclick = e => { e.stopPropagation(); vibrar(8);
    const x = lista[+b.dataset.l];
    leer({ ...x, sub: x.mana === undefined ? esc(x.sub || "") : undefined, desc: x.desc || T`El juego no trae descripción.` }); });
}
let temporizador = null;
function fuera() {
  clearTimeout(temporizador);
  pintarFuera(); tema(panel, COLOR_NEUTRO);
  panel.classList.remove("resumiendo", "leyendo", "enemigo"); panel.classList.add("equipando");
}
$("#resumen").onclick = fuera;
// sin nada del combate en 2,5 min: fuera de combate
setInterval(() => { if (!enCombate && !panel.classList.contains("equipando") && !panel.classList.contains("resumiendo")) fuera();
  // mucho rato sin registro: se ha acabado, salvo que queden enemigos vivos (estás pensando la jugada)
  if (enCombate && Date.now() - ultimaLinea > 150000 && !quedanEnemigos()) { enCombate = false; fuera(); } }, 5000);

// ----- cuidar el OLED: se atenúa a los X s (ajustes) y fuera de combate, a los 5 min, casi se apaga -----
let quieto = null, dormir = null;
const despertar = () => { panel.classList.remove("atenuado", "dormido"); clearTimeout(quieto); clearTimeout(dormir);
  if (+AJ.aten) quieto = setTimeout(() => panel.classList.add("atenuado"), AJ.aten * 1000);
  dormir = setTimeout(() => { if (!enCombate) panel.classList.add("atenuado", "dormido"); }, 300000); };
panel.addEventListener("pointerdown", despertar, true);
setInterval(() => { panel.style.setProperty("--dx", `${Math.round(Math.random() * 4 - 2)}px`); panel.style.setProperty("--dy", `${Math.round(Math.random() * 4 - 2)}px`); }, 30000);

// ----- botones de abajo y ajustes -----
function aplicarAjustes() {
  panel.classList.toggle("grande", AJ.letra === "grande"); panel.classList.toggle("izq", AJ.lado === "izq");
  document.querySelectorAll(".seg").forEach(g => g.querySelectorAll("button").forEach(b => b.setAttribute("aria-pressed", AJ[g.dataset.k] === b.dataset.v)));
}
// títulos largos (nombre de evento o de zona): bajar la letra hasta que quepan, sin cortar con «…»
function ajustarTitulo() {
  const h = document.querySelector("#equipo .ecab h2"); if (!h) return;
  let f = 62; h.style.fontSize = "";
  while (h.scrollWidth > h.clientWidth + 1 && f > 38) h.style.fontSize = (f -= 2) + "px";
}
// nombres largos de gato: se mide todo primero y se cambia después, para que el navegador calcule una sola vez
function ajustarNombres() {
  [...document.querySelectorAll("#equipo .gato b")].map(b => [b, b.clientWidth / b.scrollWidth]).forEach(([b, k]) => {
    if (k < .76) b.classList.add("dos"); else if (k < 1) b.style.fontSize = Math.floor(33 * k) - 1 + "px"; });
}
// la ayuda de debajo del título sale las 3 primeras veces que abres el juego con esa vista; luego deja sitio a los gatos
const AYUDA = {};
function ayuda(vista, txt) {
  if (!(vista in AYUDA)) { const k = "mewAyuda-" + vista, n = +localStorage.getItem(k) || 0; AYUDA[vista] = n < 3; if (n < 3) localStorage.setItem(k, n + 1); }
  return AYUDA[vista] ? `<div class="sub">${txt}</div>` : "";
}
function abrirAjustes() { aplicarAjustes(); panel.classList.add("ajustando"); vibrar(15); }
function cerrarAjustes() { panel.classList.remove("ajustando"); }
document.querySelectorAll(".seg").forEach(g => g.querySelectorAll("button").forEach(b => b.onclick = () => {
  AJ[g.dataset.k] = b.dataset.v; localStorage.setItem("mewAjustes", JSON.stringify(AJ)); vibrar(8);
  aplicarAjustes(); despertar(); if (vivo) pintar();
}));
$("#listo").onclick = cerrarAjustes;
{ let t = null, largo = false; const p = $("#uPausa");
  p.addEventListener("pointerdown", () => { largo = false; t = setTimeout(() => { largo = true; abrirAjustes(); }, 500); });
  p.addEventListener("pointerup", () => { clearTimeout(t); if (!largo) { vibrar(10); tecla("ESC"); p.animate([{ background: "var(--agua)" }, { background: "transparent" }], { duration: 400 }); } });
  p.addEventListener("pointercancel", () => clearTimeout(t)); }
$("#uExaminar").onclick = () => { vibrar(10); mew.toggles(MEW.examinar(), $("#uTactica").classList.contains("on")); };
$("#uTactica").onclick = () => { vibrar(10); mew.toggles($("#uExaminar").classList.contains("on"), MEW.tactica()); };
$("#mover").onclick = () => { vibrar(12); tecla("1"); };
$("#fin").onclick = () => { vibrar(20); tecla("F5"); elegida = -1; };

// textos fijos de index.html
if (IDIOMA !== "es") {
  const w = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
  while (w.nextNode()) { const n = w.currentNode, k = n.data.trim(); if (EN[k] && n.parentNode.tagName !== "SCRIPT") n.data = n.data.replace(k, EN[k]); }
  document.querySelectorAll("[aria-label],[alt]").forEach(e => ["aria-label", "alt"].forEach(a => { const k = e.getAttribute(a); if (k && EN[k]) e.setAttribute(a, EN[k]); }));
  document.title = "Mewgenics panel";
}

// arranque: hasta que llegue el primer turno, el panel descansa
aplicarAjustes(); despertar(); fuera();
document.fonts.ready.then(() => { if (vivo) pintar(); });
