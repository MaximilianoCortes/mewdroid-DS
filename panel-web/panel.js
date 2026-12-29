// Panel de la pantalla de abajo (v4) con datos en directo.
// MewPanel.java llama a mew.recibir(lineas, vivo) unas 4 veces por segundo:
//   lineas: texto nuevo del registro de combate del juego (BEGIN TURN, Trigger Ability, character died…)
//   vivo:   lo que android_main.c lee de la memoria del juego (ficha de quien juega + todas las unidades) o null
// y el panel manda las acciones al juego por window.Mew (teclas que el propio juego tiene asignadas).
"use strict";
// Textos: se escriben en español con T`…`; en los demás idiomas se buscan en textos-<idioma>.js (los huecos son {0}, {1}…).
const T = (s, ...v) => { const k = s.reduce((a, x, i) => `${a}{${i - 1}}${x}`);
  return (IDIOMA === "es" ? k : TX[k] || k).replace(/\{(\d)\}/g, (_, i) => v[i]); };
const $ = s => document.querySelector(s);
const panel = $("#panel"), escala = $("#escala");
const ajustar = () => { const k = Math.min(innerWidth / 1240, innerHeight / 1080); escala.style.transformOrigin = "0 0";
  escala.style.transform = `translate(${(innerWidth - 1240 * k) / 2}px, ${(innerHeight - 1080 * k) / 2}px) scale(${k})`; };
addEventListener("resize", ajustar); ajustar();

// Puente con Java (en un navegador normal, para probar, solo apunta lo que haría).
const MEW = window.Mew || { tecla: k => console.log("tecla", k), vibrar: () => {}, examinar: () => false, tactica: () => false };
const AJ = Object.assign({ anima: "si", color: "si", vib: "si", aten: "60", letra: "normal", lado: "der", amoled: "si",
  dpadUp: "mover", dpadDown: "card", dpadLeft: "fin", dpadRight: "basic" }, JSON.parse(localStorage.getItem("mewAjustes") || "{}"));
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
  if (!h || !h.id || h.id === "None") return null;   // «None»: el juego lo pone a quien no tiene ataque
  const d = HAB[h.id] || [bonito(h.id), "", null, null];
  return { id: h.id, nombre: d[0] || bonito(h.id), desc: d[1] || "", ic: d[2] ? `img/ab/${d[2]}.png` : null, emb: d[4], el: d[5] || [],
           mana: d[3] === "X" ? "X" : Math.max(0, h.m | 0), tecla, cl: CLASES[d[6]] ? d[6] : "", falta: h.f | 0, gris: h.g };
}
// g: el gato que lo lleva. Varios objetos pueden usar la misma habilidad (las hierbas gateras): se busca el suyo
function objeto(h, tecla, g) {
  if (!h || !h.id) return null;
  let o = OBJ[h.id];
  const suyo = ((g && g.obj) || []).find(id => OBJK[id] && OBJK[id][5] === h.id);
  if (suyo && (!o || o.k !== suyo)) { const x = OBJK[suyo]; o = { k: suyo, n: x[0], d: x[1], t: x[2], ic: x[3], r: x[6], c: /^consumable/.test(x[6] || "") }; }
  // usos que le quedan en este combate (Habilidad+0x38 en la memoria del juego; −1 o sin dato = sin límite)
  const usos = typeof h.us === "number" && h.us >= 0 ? h.us : null;
  if (!o) { const c = habilidad(h, tecla); return c && { ...c, esObj: true, tipo: T`Objeto`, rareza: "", usos }; }
  const tipo = o.c ? T`Comida` : o.t === "weapon" ? T`Arma` : T`Abalorio`;
  const rareza = { consumable_common: "", common: T`común`, uncommon: T`poco común`, rare: T`rara`, legendary: T`legendaria` }[o.r] || "";
  // La tecla va con el tipo de objeto, no con el hueco: el primer objeto de la lista puede ser un arma (tecla de arma, 2)
  // o comida/abalorio (tecla de abalorio, 3). Con «2» la comida no se usaba (comprobado en la Thor el 18-dic).
  const suTecla = o.t === "weapon" ? "2" : o.t === "trinket" ? "3" : tecla;
  return { id: h.id, nombre: o.n, desc: o.d, ic: o.ic ? `img/obj/${o.k}.png` : null, mana: 0, esObj: true, tipo, rareza, tecla: suTecla, usos, falta: h.f | 0, gris: h.g };
}
// «Sin collar» lleva el gris del juego; una clase de un mod, el color que diga su carpeta
function claseDe(c) { const x = CLASES[c]; return x ? { id: c, nombre: x[0], color: x[1], fila: x[2], ic: `img/clase/${c}.png` } : { id: "", nombre: c || "", color: COLOR_NEUTRO, ic: null }; }
const chapa = (cl, cls = "collar-m") => cl.id && PIEZA["collar-" + cl.id] ? `<span class="${cls}">${dibujo("collar-" + cl.id)}</span>`
  : cl.ic ? `<span class="${cls}"><img src="${cl.ic}" alt="" style="width:100%;height:100%;object-fit:contain"></span>` : "";

// ----- los gatos de la partida, para dibujarlos -----
const PUESTO = { head: "gorro", face: "gafas", neck: "collar" };
function registrar(g) {
  if (!g || !g.dib) return "";
  const k = "g" + g.k;
  GATOS[k] = { dib: g.dib, puesto: (g.obj || []).map(id => OBJK[id]).filter(o => o && PUESTO[o[2]] && o[4]).map(o => [PUESTO[o[2]], o[4]]) };
  return k;
}
const gatoLlamado = n => partida && n ? [...(partida.fuera || []), ...(partida.casa || [])].find(g => g.n === n) : null;
// el gato dibujado o, si no se sabe cómo es (aún no hay partida leída), la chapa de su clase
function gatoHtml(g, cl, w, h, esc, mas = "") {
  const k = registrar(g);
  return k ? `<canvas class="gato" data-k="${k}" width="${w}" height="${h}" data-esc="${esc}" ${mas}></canvas>` : cl ? chapa(cl) : "";
}
// la cara de un enemigo: su retrato, el gato montado con sus piezas o, si no hay nada, su collar
// el retrato que le pone el juego: por personaje, con uno aparte si es campeón (RET, ver panelkit)
function caraEnemigo(t, jefe, w, h, esc, mas = "data-busto") {
  const clave = t.clave, e = ENE[clave], r = typeof RET !== "undefined" && RET[t.per], cara = r && r[t.cp ? 1 : 0];
  if (cara) return `<img src="img/ret/${cara}.png" alt="">`;
  if (e && e.ret) return `<img src="img/ret/${e.ret}.png" alt="">`;
  if (e && e.dib) return gatoHtml({ k: clave, dib: e.dib }, null, w, h, esc, mas);
  return `<span class="collar-m">${dibujo(jefe ? "collar-Boss" : "collar-Enemy")}</span>`;
}
// qué postura le va: caído, herido, mayor…
const postura = m => m.caido || m.muerto ? "dead" : m.gatito ? "sittingIdle" : m.ultra ? "sleepingIdle" : m.jub ? "oldIdle" : m.vida && m.vida[0] <= m.vida[1] * .3 ? "scaredIdle"
  : ["standingIdle", "sittingIdle", "layingIdle", "proudIdle", "sittingIdle"][(+m.k || 0) % 5];

function enemigoDe(clave) { return ENE[clave] || null; }

// huecos que rellena el juego y aquí no se saben ({buddyname}, {str_aux_item_desc}…): se quita la frase, nunca se ven las llaves
function sinHuecos(s) {
  s = s.replace(/\{v\d+\}/g, "X").replace(/^\{he\} (.)/, (_, c) => c.toUpperCase());
  if (!s.includes("{")) return s;
  return s.replace(/\s*\(\{\w+\}\)/g, "").split(/(?<=[.!?。！？…])\s+|\r?\n/).filter(f => !/[{}]/.test(f)).join(" ").trim();
}
function textoJuego(s) {
  const esc = t => t.replace(/[&<>]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;" }[c]));
  return esc(sinHuecos(s || "")).replace(/\[image:/g, "[img:").replace(/\[s:[^\]]*\]\((.*?)\)\.?\[\/s\]/g, "<small>($1).</small>").replace(/\[\/?[a-z]:?[^\]]*\]/g, m => m.startsWith("[img:") ? m : "")
    .replace(/\[img:(\w+)\]/g, (_, k) => `<span class="pill">${STATS[k] || k}</span>`).replace(/\n/g, " ");
}
const limpiar = s => s.replace(/\[img:[^\]]*\]/g, "").replace(/\s*\([A-Za-z]+\)\s*$/, "").trim();
const inicial = n => (n.trim()[0] || "?").toUpperCase();

// ----- estado -----
let reales = null, vivo = null, turnos = -1, nombres = {};
let elegida = -1, armada = -1, enCombate = false, ultimaLinea = 0, propios = new Set();
let resumen = { remates: {}, usadas: {}, muertos: new Set(), visto: {}, peligro: new Set(), enemigos: new Set() }, quienJuega = null, manaAntes = -1;
// Nombres: los que lleva cada personaje en el juego (Character+0x290)
function ponerNombres(v) {
  for (const t of [v.ahora, ...(v.todos || [])]) if (t && t.n) { nombres[t.u] = limpiar(t.n); if (t.clave === "PLAYER_CAT_NAME") propios.add(nombres[t.u]); else if (t.h && t.cat !== 4) resumen.enemigos.add(nombres[t.u]); }
}

// ----- lo que llega del juego -----
// deRepaso: el combate que el panel cree en curso solo lo ha sacado del repaso del registro, sin verlo aún en el juego.
// Si el juego dice que no hay nivel, ese combate ya acabó (19-dic: tras volver de otra app, el mapa enseñaba las
// características y cartas del último combate, con sus subidas de un turno, en vez de las de verdad).
let repasando = false, deRepaso = false;
window.mew = {
  // el panel es nuevo (se volvió de otra aplicación) y el combate ya había empezado: lo ocurrido, sin avisos
  repasar(lineas) { repasando = true; try { lineas.split("\n").forEach(linea); } finally { repasando = false; } deRepaso = enCombate; },
  recibir(lineas, v) {
    if (v) ponerNombres(v);
    if (lineas) lineas.split("\n").forEach(linea);
    if (v) {
      deRepaso = false;
      ponerNombres(v);
      const nuevoTurno = v.turnos !== turnos;
      if (casaViva && !nuevoTurno) return;   // lo que queda en la memoria del combate que acaba de terminar
      vivo = v;
      if (!nuevoTurno) seguirJuego(v.ahora);
      if (nuevoTurno) { turnos = v.turnos; nuevoTurnoDe(v.ahora.u); }
      else refrescar();
      vigilarFin();
    } else if (vivo || deRepaso) {   // el nivel del combate ya no existe en el juego
      vivo = null; clearTimeout(finT); finT = null;
      if (enCombate && (turnosCombate || deRepaso)) { enCombate = false; elegida = armada = -1; cerrar(); fuera(); }
      else if (panel.classList.contains("resumiendo")) fuera();   // ya estás en el mapa: el resumen no se queda puesto
      deRepaso = false;
    }
  },
  // lo que calcula el propio juego fuera de combate: características, vida, gatitos y habitaciones (ver nativeGatos)
  reales(r) {
    reales = r;
    if (r) {
      for (const k of Object.keys(habOverride)) {
        if (habOverride[k] === "__OUTSIDE__") {
          if (r.f && r.f.some(x => String(x) === k)) delete habOverride[k];
        } else if (r.h && r.h[k] === habOverride[k]) {
          delete habOverride[k];
        }
      }
    }
    if (panel.classList.contains("equipando")) pintarFuera();
  },
  toggles(ex, tac) { $("#uExaminar").classList.toggle("on", ex); $("#uExaminar").setAttribute("aria-pressed", ex); $("#uTactica").classList.toggle("on", tac); $("#uTactica").setAttribute("aria-pressed", tac); },
};

// Fin del combate: lo marca el propio juego en su nivel (vivo.fin: 1 victoria, 2 derrota, 0 sigue; ver nativeLive).
// La quita si en el último momento sale otro enemigo: por eso se espera un pelo. Antes se deducía de las muertes del
// registro y romper una piedra podía «acabar» el combate con enemigos vivos (19-dic).
let finT = null, turnosCombate = 0, combateDesde = 0;
const quedanEnemigos = () => !!vivo && (vivo.todos || []).some(t => t.h && t.tab && !t.ab);
function vigilarFin() {
  if (!vivo || !vivo.fin) { clearTimeout(finT); finT = null; return; }
  if (enCombate && turnosCombate && !finT) finT = setTimeout(() => { finT = null; if (enCombate && vivo && vivo.fin) { enCombate = false; finCombate(); } }, 700);
}

function linea(l) {
  l = l.trim(); if (!l) return;
  ultimaLinea = Date.now();
  if (l.startsWith("LOAD LEVEL")) { nuevoCombate(); return; }
  // mapa de aventura generado: hay partida cargada aunque no haya casa ni combate que lo diga
  // («Starting Game» no sirve: sale ya al abrir el menú)
  if (l.startsWith("Map group gen")) { if (!cargada || !enMapa) { cargada = enMapa = true; despertar(); if (!enCombate) fuera(); } return; }
  if (l.startsWith("BEGIN TURN:")) { enCombate = true; turnosCombate++; quienJuega = limpiar(l.slice(11)); return; }
  if (l.startsWith("Trigger Ability")) {
    const id = l.split(" ")[2] || "";
    if (id !== "DefaultMove" && quienJuega) resumen.usadas[quienJuega] = (resumen.usadas[quienJuega] || 0) + 1;
    if (elegida >= 0) elegida = armada = -1;
    pintarMano();
    return;
  }
  if (l.startsWith("character died:")) {
    const n = ultimoMuerto = limpiar(l.slice(16));
    if (!turnosCombate) return;                       // cadáveres que el nivel ya trae puestos
    if (esPropio(n)) {
      aviso(T`${n} ha caído`, "", "caida");
      // su cuerpo puede desaparecer del tablero y entonces no sale en el recuento del final
      const r = EQ.gatos[n]; if (r && r.vida) { r.vida = [0, r.vida[1]]; r.t = Date.now(); guardarEq(); }
    }
    return;
  }
  if (l.startsWith("killed by:")) { const n = limpiar(l.slice(10)); if (esPropio(n) && resumen.enemigos.has(ultimoMuerto)) resumen.remates[n] = (resumen.remates[n] || 0) + 1; return; }
}
let ultimoMuerto = "";   // remate = matar a un enemigo (bando y categoría del juego); romper una roca no cuenta
const esPropio = n => propios.has(n);

function nuevoCombate() {
  if (!repasando) deRepaso = false;   // uno nuevo de verdad: su nivel aún no se ve en el juego
  cargada = enMapa = true;
  nombres = {}; combateDesde = Date.now(); elegida = armada = -1; resumen = { remates: {}, usadas: {}, muertos: new Set(), visto: {}, peligro: new Set(), enemigos: new Set() }; enCombate = true;
  turnosCombate = 0; clearTimeout(finT); finT = null; evento = null;
  if (panel.classList.contains("resumiendo")) fuera();   // mientras carga, sigue el equipo a la vista: las cartas salen con el primer turno
}

function nuevoTurnoDe(u) {
  enCombate = true;
  if (mew.dpadClear) mew.dpadClear();
  panel.classList.remove("resumiendo", "equipando");
  elegida = armada = -1; manaAntes = -1;
  const a = vivo.ahora, mio = conCartas(a);
  pintar();
  const r = mio ? $("#mano") : $("#enemigoF");   // se reparten las cartas / cae el retrato del enemigo
  r.classList.remove("reparte", "entra"); void r.offsetWidth; r.classList.add(mio ? "reparte" : "entra"); setTimeout(() => r.classList.remove("reparte", "entra"), 900);
  if (mio) setTimeout(() => { const n = nombres[u], g = esGato(a); if (n && g) propios.add(n); aviso(T`¡Te toca!`, [n || (ficha && ficha.nombre), g && claseDe(a.clase).nombre].filter(Boolean).join(" · "), "", g ? n : ""); }, 260);
}

// Sin turno nuevo: solo cambian números (maná, vida, escudo, costes).
function refrescar() {
  const a = vivo.ahora;
  if (conCartas(a) === panel.classList.contains("enemigo")) { elegida = armada = -1; pintar(); return; }   // ha cambiado de manos a mitad de turno
  if (conCartas(a) && manaAntes !== a.mana[0]) { if (manaAntes >= 0 && a.mana[0] < manaAntes) elegida = armada = -1; manaAntes = a.mana[0]; pintar(); return; }
  if (panel.classList.contains("enemigo")) { barra("#vidaR", a.vida); if (ficha) { ponerEstados($("#estadosR"), { ...ficha, es: a.es }); encajarRival($("#enemigoF .datos-r")); } pintarOrden(); refrescarTropa(); } else if (!panel.classList.contains("leyendo")) pintar();
}

// ----- pintar -----
// ¿Se enseñan sus cartas? Si en este momento lo maneja quien juega, sea un gato, un familiar o el traje robótico: lo dice el
// juego (vivo.ahora.j, ver maneja_jugador), no su nombre ni su bando. Un gato poseído o con la rabia juega solo: sin cartas.
const esGato = a => a.clave === "PLAYER_CAT_NAME", conCartas = a => a.j === undefined ? esGato(a) : a.j === 1;
let ficha = null; // gato o enemigo que se enseña
function pintar() {
  if (!vivo) { sinDatos(); return; }
  const a = vivo.ahora, mio = conCartas(a), gato = esGato(a), nombre = nombres[a.u] || "";
  aplicarAjustes();
  panel.classList.toggle("enemigo", !mio);
  if (nombre && gato) { propios.add(nombre); recordar(nombre, a); }
  if (mio) {
    const cl = claseDe(a.clase);
    const st = {}; CLAVE_ST.forEach((k, i) => st[k] = [a.st[i], a.base[i]]);
    const huecos = a.huecos || [];
    const basico = habilidad(a.basico, "Q"); if (basico) { basico.basico = true; basico.src = "bas"; }
    // src: de dónde sale cada carta, para reconocer la que el juego dice que está elegida (vivo.ahora.sel)
    const cartas = [basico, ...huecos.slice(0, 4).map((h, i) => { const c = habilidad(h, TECLAS_HUECO[i]); if (c) c.src = "h" + i; return c; })].filter(Boolean);
    const objs = huecos.slice(4, 6).map((h, i) => { const o = objeto(h, TECLAS_HUECO[4 + i], gatoLlamado(nombre)); if (o) o.src = "h" + (4 + i); return o; }).filter(Boolean);
    const en = gato ? null : enemigoDe(a.clave) || { n: "", d: "" };
    ficha = { u: a.u, nombre: nombre || (en ? en.n : cl.nombre), clase: cl.nombre, cl, g: gato ? gatoLlamado(nombre) : null, familiar: en && { desc: en.d, cara: caraEnemigo(a, false, 230, 190, 1.55) }, vida: a.vida, mana: a.mana, escudo: a.escudo, es: a.es, stats: st, cartas, objs, pas: pasivasDe(a.pas) };
    tema(panel, cl.color, cl.fila); silueta(cl.id);
    cabecera(ficha);
    $("#mover").classList.toggle("gastado", !!a.mf); $("#fin").classList.toggle("gastado", !!vivo.tf);
    pintarRegenFin(a);
    pintarMano();
  } else {
    const e = enemigoDe(a.clave) || { n: nombre || T`Enemigo`, d: "", ret: null, ab: [] };
    ficha = { clave: a.clave, g: gato ? gatoLlamado(nombre) : null, cl: gato ? claseDe(a.clase) : null, nombre: nombre || (gato ? claseDe(a.clase).nombre : e.n), vida: a.vida, escudo: a.escudo, es: a.es, ret: e.ret ? `img/ret/${e.ret}.png` : null, desc: gato ? "" : e.d,
              ataques: e.ab.map(id => habilidad({ id, m: 0 })).filter(x => x && (x.desc || x.ic)) };
    tema(panel, COLOR_ENEMIGO);
    pintarEnemigo(ficha);
  }
  pintarOrden();
  if (mew.syncDpadState) mew.syncDpadState();
}

function sinDatos() {
  aplicarAjustes(); tema(panel, COLOR_NEUTRO); silueta(""); panel.classList.remove("enemigo", "apuntando");
  $("#nombre").textContent = quienJuega || T`Esperando turno…`; $("#chips").innerHTML = ""; $("#estadosYo").hidden = true; $("#estadosYo").dataset.v = ""; $("#pasivas").hidden = true; $("#pasivas").dataset.v = ""; $("#bolsa").innerHTML = ""; $("#orden").innerHTML = ""; ordenVisto = manoVista = "";
  $("#mano").innerHTML = `<div class="sin-cartas">${T`No puedo leer las cartas en esta partida.<br>Los botones de abajo siguen funcionando.`}</div>`;
  if (mew.dpadClear) mew.dpadClear();
}

// ----- colores -----
function luz(hex) { const [r, g, b] = [1, 3, 5].map(i => parseInt(hex.slice(i, i + 2), 16) / 255).map(c => c <= .04045 ? c / 12.92 : ((c + .055) / 1.055) ** 2.4); return .2126 * r + .7152 * g + .0722 * b; }
// Los menús del juego son grises teñidos con una fila de la paleta: --g0…--g15. Sin fila (enemigos, clases de mods), se
// saca una parecida del color. --c: color de la clase · --sobre: tinta que se lee encima · --noche: el fondo
function tema(el, color, fila) {
  if (AJ.color === "no") { color = "#a9a3a1"; fila = null; }
  const p = fila != null && PALETA[fila], g = i => "#" + p.substr(i * 6, 6);
  let c = p ? g(1) : color; if (luz(c) > .8) c = mezcla(c, .9, "#000000");   // el blanco del Clérigo, un pelo más suave
  const s = mezcla(c, .62, "#000000");
  const claro = (luz(c) + .05) / .05 > 1.05 / (luz(c) + .05);
  const v = { "--c": c, "--c-sombra": mezcla(c, .5, "#000000"), "--sobre": claro ? "#000" : "#fff", "--noche": mezcla(c, .13, "#0b0809"),
    "--noche2": mezcla(c, .34, "#0b0809"), "--noche3": mezcla(c, .2, "#080606") };
  [[0, "#000000"], [1, c], [2, c], [3, s], [4, s], [5, s], [6, s], [7, mezcla(c, .7, "#000000")], [8, mezcla(c, .75, "#000000")]].forEach(([i, x]) => v["--g" + i] = p && i > 2 && i < 7 ? g(i) : x);
  // las clases muy oscuras (Cazador, Nigromante) se aclaran un pelo para que la tinta negra se siga viendo
  if (luz(c) < .035) { v["--c"] = v["--g1"] = v["--g2"] = mezcla(c, .8, "#ffffff"); v["--sobre"] = "#fff"; }
  for (const k in v) el.style.setProperty(k, v[k]);
}
// la silueta que el juego pone detrás del menú de cada clase
let siluetaVista = null;
function silueta(clase) { if (siluetaVista !== clase) { siluetaVista = clase; $("#fondo").innerHTML = dibujo("fondo-" + clase) || dibujo("fondo-Tank"); } }
function mezcla(a, p, b) {
  const h = x => [1, 3, 5].map(i => parseInt(x.slice(i, i + 2), 16));
  const A = h(a), B = h(b);
  return "#" + A.map((v, i) => Math.round(v * p + B[i] * (1 - p)).toString(16).padStart(2, "0")).join("");
}
// el color de la clase de una habilidad: las de otro collar (por un «Alma de…») con el suyo y las universales en gris
const colorCarta = c => c && c.cl && !c.esObj ? estilo(claseDe(c.cl)) + ";" : "";
function estilo(cl) { const d = document.createElement("i"); tema(d, cl.color, cl.fila); return d.getAttribute("style").replace(/"/g, "'"); }

// ----- el cartón recortado a mano de cada botón: tinta gorda, canto de color y el brillo blanco de arriba -----
const dado = s => () => (s = s * 16807 % 2147483647) / 2147483647;
function base(w, h, semilla, forma) {
  const r = dado(semilla * 7919 + 13); for (let i = 0; i < 4; i++) r();
  const j = (a = 5) => r() * 2 * a - a, q = 24;
  const pts = forma === "corona" ? [[9, 20], [w * .3, 44], [w * .5, 26], [w * .7, 44], [w - 9, 20], [w - 24, h - 16], [24, h - 16]]
    : forma === "tira" ? [[8, 9], [w - 9, 7], [w - 12, h - 15], [11, h - 13]]
    : [[q, 8], [w - q, 7], [w - 8, q], [w - 8, h - q - 14], [w - q, h - 15], [q, h - 14], [8, h - q - 14], [8, q]];
  const P = pts.map(([x, y]) => [x + j(), y + j(4)]), d = "M" + P.map(p => p.map(v => v.toFixed(1)).join(" ")).join("L") + "Z";
  const cx = w / 2, cy = h / 2, den = ([x, y]) => [x + Math.sign(cx - x) * 14, y + Math.sign(cy - y) * 13];
  const luzP = (forma === "corona" ? P.slice(3, 6) : forma === "tira" ? P.slice(0, 3) : P.slice(0, 4)).map(den);
  return `<svg class="base" viewBox="0 0 ${w} ${h}" width="${w}" height="${h}" aria-hidden="true"><path d="${d}" transform="translate(-5 11)" fill="var(--c-sombra)" stroke="var(--c-sombra)" stroke-width="9" stroke-linejoin="round"/>
    <path d="${d}" fill="var(--c)" stroke="#000" stroke-width="10" stroke-linejoin="round"/><path d="M${luzP.map(p => p.map(v => v.toFixed(1)).join(" ")).join("L")}" fill="none" stroke="#fff" stroke-width="5" opacity=".9"/></svg>`;
}

// ----- orden de turnos -----
let ordenVisto = "", ahoraVisto = "";
function pintarOrden() {
  const todos = Object.fromEntries((vivo.todos || []).map(t => [t.u, t]));
  // la lista es la del juego (su cola de turnos); oi = por dónde va
  let lista = (vivo.orden || []).filter(u => todos[u]);
  const ahora = vivo.ahora.u, idx = vivo.oi >= 0 && lista[vivo.oi] === ahora ? vivo.oi : Math.max(0, lista.indexOf(ahora));
  // empezar por quien juega para que se vea qué viene después
  lista = [...lista.slice(idx), ...lista.slice(0, idx)].slice(0, 7);
  const visto = lista.map(u => u + (nombres[u] || "") + (todos[u] ? todos[u].vida : "")).join() + (partida ? partida.t : "");
  if (visto === ordenVisto) return;
  ordenVisto = visto;
  const o = $("#orden"); o.innerHTML = "";
  lista.forEach((u, i) => {
    const t = todos[u] || (u === ahora ? vivo.ahora : null); if (!t) return;
    const mio = t.clave === "PLAYER_CAT_NAME", en = enemigoDe(t.clave), amigo = !t.h, cl = claseDe(t.clase);
    const n = nombres[u] || (mio ? cl.nombre : (en || { n: "?" }).n), jefe = t.cat === 2;   // categoría del juego: 2 = jefe
    const b = document.createElement("button");
    b.className = "colgado" + (amigo ? " aliado" : "") + (i === 0 ? " ahora" : "");
    if (i === 0 && ahoraVisto === u) b.style.animation = "none";
    b.innerHTML = dibujo(`turno-${amigo ? "aliado" : jefe ? "jefe" : "enemigo"}-${i ? 2 : 1}`)
      + (mio ? gatoHtml(gatoLlamado(n), cl, i ? 78 : 122, i ? 72 : 112, i ? .47 : .72, "data-busto")
         : caraEnemigo(t, jefe, i ? 78 : 122, i ? 72 : 112, i ? .47 : .72))
      + `<span class="vidita"><i style="transform:scaleX(${Math.max(0, Math.min(1, t.vida[0] / Math.max(1, t.vida[1])))})"></i></span>` + (i ? "" : `<span class="flechita">${dibujo("indicador")}</span>`);
    b.setAttribute("aria-label", T`${n} · vida ${t.vida[0]}/${t.vida[1]}`);
    b.onclick = () => leer({ nombre: n, ic: null, sub: T`Vida ${t.vida[0]}/${t.vida[1]}` + (t.escudo ? T` · escudo ${t.escudo}` : ""), desc: mio ? cl.nombre : (en || {}).d || "" }, false);
    o.append(b);
  });
  ahoraVisto = ahora;
  vestirGatos(o);
  if (ficha && ficha.cl) { ponerPasivas(ficha); ponerEstados($("#estadosYo"), ficha); }
}

// baja la letra hasta que el texto quepa en su hueco, de ancho (sin partir palabras) y de alto
function encajar(el, max, min, lineas) {
  let f = max; el.style.fontSize = f + "px"; el.style.textAlign = "left";   // centrado, el navegador solo cuenta lo que sobra por la derecha
  while (f > min && (el.scrollWidth > el.clientWidth + 1 || (lineas ? el.offsetHeight > f * (lineas + .1) : el.scrollHeight > el.clientHeight + 2))) el.style.fontSize = (f -= 1) + "px";
  el.style.textAlign = ""; return f;
}
// lo mismo en una tira de papel de alto fijo, con el texto centrado
function encajarRotulo(el, max, min) {
  el.innerHTML = `<span>${el.innerHTML}</span>`; const t = el.firstChild, alto = el.clientHeight - 24;   // lo que mide el papel sin sus bordes rotos
  const cabe = f => { el.style.fontSize = f + "px"; return t.offsetHeight <= alto && t.scrollWidth <= el.clientWidth - 26; };
  for (let f = max; f >= min; f--) if (cabe(f)) return;
  el.style.overflowWrap = "anywhere"; el.style.hyphens = "auto";   // una palabra más larga que el papel («Scharfschützengewehr»): se parte
  for (let f = min + 2; !cabe(f) && f > 10; f--);
}
// recorta un texto por palabras enteras para que quepa en «alto» (line-clamp se come los rabitos de la g y la p)
function recortar(el, alto) {
  if (el.offsetHeight <= alto) return;
  const w = document.createTreeWalker(el, NodeFilter.SHOW_TEXT), trozos = []; let total = 0;
  while (w.nextNode()) { const p = w.currentNode.data.split(/(?<=\s)/); trozos.push([w.currentNode, p, total]); total += p.length; }
  const deja = n => trozos.forEach(([t, p, i]) => { const k = Math.max(0, Math.min(p.length, n - i)), fin = n > i && n <= i + p.length;
    t.data = fin ? p.slice(0, k).join("").replace(/[\s.,;:(]+$/, "") + "…" : p.slice(0, k).join(""); });
  let a = 1, b = total - 1; while (a < b) { const m = (a + b + 1) >> 1; deja(m); if (el.offsetHeight <= alto) a = m; else b = m - 1; }
  deja(a);
}
// ----- marcador -----
function barra(sel, [v, max], gasto = 0) {
  const b = $(sel); if (!b) return; max = Math.max(1, max);
  const k = Math.max(0, Math.min(1, v / max)), i = b.querySelector("i"), s = b.querySelector("s"), g = b.querySelector("u");
  i.style.transform = `scaleX(${k})`; if (s) s.style.transform = `scaleX(${k})`;
  if (g) { const w = b.clientWidth - 14; g.style.left = `${6 + w * Math.max(0, v - gasto) / max}px`; g.style.width = `${w * gasto / max}px`; g.hidden = !gasto; }
  b.querySelector("span").textContent = gasto ? `${v} → ${v - gasto}` : `${v}/${max}`;
  b.classList.toggle("critica", sel === "#vida" && v / max <= .25);
}
function ajustarLetra(el, f, min) {   // se mide sin el margen derecho: el navegador no lo cuenta y el texto acababa pegado al borde
  el.style.fontSize = f + "px"; el.style.width = el.offsetWidth - parseFloat(getComputedStyle(el).paddingRight) + "px";
  while (el.scrollWidth > el.clientWidth + 1 && f > min) el.style.fontSize = (f -= 2) + "px";
  el.style.width = "";
}
// ----- estados (veneno, moratón…): los mismos iconos y números que el juego pone sobre cada uno -----
// es = [[clase en el juego, número, fotograma del icono], …]; solo los que tienen nombre en el juego
const conNombre = es => (es || []).filter(([k]) => EST[k] && EST[k][0]);
const iconosEst = (es, max) => { const l = conNombre(es), ve = l.length > max ? l.slice(0, max - 1) : l;
  return ve.map(([, n, f]) => `<span class="es"><img src="img/est/${f}.png" alt="" draggable="false">${n > 1 ? `<b>${n}</b>` : ""}</span>`).join("") + (l.length > ve.length ? `<span class="es mas"><b>+${l.length - ve.length}</b></span>` : ""); };
const dichosEst = es => conNombre(es).map(([k, n]) => limpiar(EST[k][0]) + (n > 1 ? " " + n : "")).join(", ");
function ponerEstados(el, q) {
  // en tu turno van junto al retrato grande del orden de turnos, en el lado con más hueco de los que dejan las pasivas
  let max = 9;
  if (el.id === "estadosYo") {
    const [x, w] = huecosFila.reduce((a, b) => b[1] > a[1] ? b : a);
    max = Math.max(2, Math.floor(w / 64)); el.style.left = x + "px";
  }
  const l = conNombre(q.es), v = max + JSON.stringify(l); if (el.dataset.v === v && el.dataset.de === q.nombre) return;
  el.dataset.v = v; el.dataset.de = q.nombre; el.hidden = !l.length; el.innerHTML = iconosEst(q.es, max);
  el.setAttribute("aria-label", T`Estados: ${dichosEst(q.es)}`);
  el.onclick = () => leerEstados(q);
}
// ----- pasivas y trastornos: pastillas claras con ícono y nombre legible en la cabecera -----
// Van en la misma fila que los estados. Si hay espacio (1-3 pasivas), muestran ícono + nombre visible;
// tocándolas o pulsando A con la cruceta se abre la hoja completa con tarjetas grandes de alto contraste.
let huecosFila = [[598, 632]];
const casillaPas = (p, conNom = false) => `<span class="cas${p.mal ? " mal" : ""}${conNom ? " con-nom" : ""}"><span class="cas-ic">${p.ic ? `<img src="${p.ic}" alt="" draggable="false">` : `<span class="ini">${inicial(p.nombre)}</span>`}${p.mas ? "<b>+</b>" : ""}</span>${conNom ? `<span class="pas-nom">${esc(p.nombre)}${p.mas ? "+" : ""}</span>` : ""}</span>`;
function ponerPasivas(q) {
  const n = Math.max(1, $("#orden").children.length), der = 1230 - 85 * (n - 1), lados = [[508, Math.max(0, der - 130 - 508)], [der - 2, 1238 - der]];
  const el = $("#pasivas"), l = q.pas || [];
  const best = lados[0][1] >= lados[1][1] ? lados[0] : lados[1];
  const conNom = l.length > 0 && l.length <= 3 && Math.floor(best[1] / l.length) >= 120;
  const anchoObj = !conNom ? 90 : (l.length === 1 ? 305 : l.length === 2 ? 215 : 162);
  const pide = l.length * anchoObj;
  const caben = lados.filter(s => s[1] >= pide).sort((a, b) => a[1] - b[1]), s = caben[0] || best;
  const otro = s === lados[0] ? lados[1][1] : lados[0][1], sitio = 64 * Math.min(3, conNombre(q.es).length), deja = otro >= sitio ? 0 : sitio + 8;
  const minW = conNom ? 120 : 70;
  const ancho = l.length ? Math.min(anchoObj, Math.max(minW, Math.floor((s[1] - deja) / l.length))) : 0, usa = ancho * l.length;
  huecosFila = lados.map(x => x === s ? [x[0] + usa + (usa ? 6 : 0), x[1] - usa - (usa ? 6 : 0)] : x);
  const v = [s[0], ancho, conNom ? 1 : 0, l.map(p => p.id + p.nv)].join("|"); if (el.dataset.v === v) return;
  el.dataset.v = v; el.hidden = !l.length; el.style.left = s[0] + "px"; el.style.setProperty("--w", ancho - 6 + "px");
  el.innerHTML = l.map(p => casillaPas(p, conNom)).join(""); el.setAttribute("aria-label", T`Pasivas: ${l.map(p => p.nombre).join(", ")}`);
  if (mew.syncDpadState) mew.syncDpadState();
}
$("#pasivas").onclick = () => { if (ficha && ficha.pas) leerPasivas(ficha); };
function leerPasivas(q) {
  abrirHoja({ nombre: T`Pasivas de ${q.nombre}`, completa: q.pas.length > 1, html: `<span class="lista-es lista-pas">${q.pas.map(p =>
    `<span class="st${p.mal ? " mal-card" : ""}">${casillaPas(p, false)}<span><b>${esc(p.nombre)}${p.mas ? "+" : ""}</b>${p.sub !== T`Pasiva` ? ` <em>${p.sub}</em>` : (p.mas ? ` <em>+</em>` : "")}<small>${textoJuego(p.desc)}</small></span></span>`).join("")}</span>` });
}
function pintarRegenFin(a) {
  const fin = $("#fin"), rg = $("#finRegen");
  if (!fin || !rg) return;
  const mr = a && a.mr > 0 ? (a.mr | 0) : 0;
  const hr = a && a.hr > 0 ? (a.hr | 0) : 0;
  let html = "";
  if (mr > 0) html += `<span class="rg rg-m">${dibujo("mana")}+${mr}</span>`;
  if (hr > 0) html += `<span class="rg rg-h">${dibujo("vida")}+${hr}</span>`;
  rg.innerHTML = html;
  rg.hidden = !html;
  fin.classList.toggle("con-regen", !!html);
}
function leerEstados(q) {
  abrirHoja({ nombre: T`Estados de ${q.nombre}`, completa: conNombre(q.es).length > 4, html: `<span class="lista-es">${conNombre(q.es).map(([k, n, f]) =>
    `<span class="st"><img src="img/est/${f}.png" alt=""><span><b>${esc(limpiar(EST[k][0]))}${n > 1 ? ` <em>${n}</em>` : ""}</b><small>${textoJuego((EST[k][1] || "").replace(/\{stacks\}/g, n))}</small></span></span>`).join("")}</span>` });
}
function cabecera(q) {
  const n = $("#nombre");
  if (n.textContent !== q.nombre) { n.textContent = q.nombre; n.classList.remove("entra"); void n.offsetWidth; n.classList.add("entra"); ajustarLetra(n, 50, 28); }
  // un familiar no es un gato de la partida: en la gatera va el retrato que le pone el juego
  const k = registrar(q.g), c = $("#caraYo"), r = $("#retratoYo"), cara = q.familiar ? q.familiar.cara : "";
  c.hidden = !k; if (k) ponGato(c, k);
  r.hidden = !cara; if (r.dataset.v !== cara) { r.dataset.v = cara; r.innerHTML = cara; vestirGatos(r); }
  $("#mana").parentNode.hidden = !(q.mana[1] > 0);   // hay quien no gasta maná
  if ($("#collarYo").dataset.c !== q.cl.id) { $("#collarYo").dataset.c = q.cl.id; $("#collarYo").innerHTML = chapa(q.cl, "pz"); }
  $("#sello").setAttribute("aria-label", T`Ficha de ${q.nombre}`);
  barra("#vida", q.vida); ponerPasivas(q); ponerEstados($("#estadosYo"), q);
  const ch = $("#chips"); ch.innerHTML = "";
  if (q.escudo > 0) {
    const b = document.createElement("button"); b.className = "chip gris";
    b.innerHTML = `${dibujo("escudo")}<b>${q.escudo}</b>`;
    b.setAttribute("aria-label", T`Escudo: ${q.escudo}`);
    b.onclick = () => leer({ nombre: T`Escudo`, ic: null, sub: T`${q.escudo} de escudo`, desc: T`Bloquea el daño que recibe hasta que se gasta.` }, false);
    ch.append(b);
  }
}
$("#sello").onclick = () => ficha && ficha.cl && leerFicha(ficha);

// ----- ataques -----
const COSTE = c => c.esObj ? "" : c.mana === "X" ? `<span class="coste todo">${dibujo("mana")}<b>${T`todo`}</b></span>` : c.mana ? `<span class="coste">${dibujo("mana")}<b>${c.mana}</b></span>` : `<span class="coste gratis">${T`gratis`}</span>`;
const MARCO = c => `<span class="marco${c.esObj ? " cosa" : ""}">${c.ic ? `<img src="${c.ic}" alt="" draggable="false">` : `<span class="ini">${inicial(c.nombre)}</span>`}</span>`;
const EMBLEMA = c => `<span class="emblema gris">${dibujo("tipo-" + (c.emb || "misc")) || dibujo("tipo-misc")}</span>`;
// cuántos usos le quedan a un objeto: la etiqueta con el número que el juego pone en la esquina de la carta
const USOS = c => c.esObj && c.usos != null ? `<span class="usos" aria-label="${T`Usos que le quedan: ${c.usos}`}">${c.usos}</span>` : "";
// Apagada = lo está su botón en el menú del juego (gris). Si el menú no la tiene, se comparan sus costes como él.
const sinMana = (c, mana) => !c.esObj && c.mana !== "X" && c.mana > mana;
const caroPara = (c, mana) => c.gris === undefined ? sinMana(c, mana) || !!c.falta : c.gris === 1;
// Mientras el juego resuelve algo (empieza el turno, un golpe a medias) apaga el menú entero: se atenúa, sin rótulo.
const ocupado = () => { const a = vivo && vivo.ahora; return !!a && a.mf === 1 && [a.basico, ...(a.huecos || [])].every(h => !h || h.g === undefined || h.g === 1); };
const GASTADA = `<span class="coste gastada">${T`No disponible`}</span>`;
const manoDe = g => [...g.cartas, ...g.objs];

// tocar = elegir (arriba se apunta) · mantener = leerlo entero
// Al levantar el dedo sobre una carta, el panel cambia de vista y el navegador manda después un «clic» al botón que
// haya quedado debajo (p. ej. tocar la bolsa elegía el «Tiro en arco»). Estos botones solo responden si el dedo se
// apoyó en ellos.
function alToque(b, fn) {
  let apoyado = false;
  b._act = () => fn();
  b.addEventListener("pointerdown", () => { apoyado = true; });
  b.addEventListener("click", e => { if (!apoyado) return; apoyado = false; fn(e); });
}
function tocable(b, c, i, caro) {
  b.setAttribute("aria-label", `${c.esObj ? c.tipo + ": " : ""}${c.nombre}`);
  b._act = () => {
    if (caro) { vibrar([10, 40, 10]); b.classList.remove("no"); void b.offsetWidth; b.classList.add("no"); return false; }
    vibrar(12); elegir(c, i); return true;
  };
  let t = null, leyendo = false;
  b.addEventListener("pointerdown", e => { b.setPointerCapture(e.pointerId); leyendo = false;
    t = setTimeout(() => { leyendo = true; vibrar(8); leer(c.esObj ? { ...c, sub: c.rareza ? T`${c.tipo} ${c.rareza}` : c.tipo } : c, true); }, 380); });
  b.addEventListener("pointerup", () => {
    clearTimeout(t);
    if (leyendo) { cerrar(); return; }
    b._act();
  });
  b.addEventListener("pointercancel", () => { clearTimeout(t); if (leyendo) cerrar(); });
}
// dónde va cada ataque según cuántos hay: como en Pokémon, llenan la pantalla
const SITIOS = { 1: [[12, 0, 1216, 508]], 2: [[12, 0, 602, 508], [626, 0, 602, 508]], 3: [[12, 0, 602, 248], [626, 0, 602, 248], [12, 260, 1216, 248]],
  4: [[12, 0, 602, 248], [626, 0, 602, 248], [12, 260, 602, 248], [626, 260, 602, 248]] };
let manoVista = "";
function pintarMano() {
  const g = ficha; if (!g || !g.cartas) return;
  // se llama varias veces por segundo: si nada ha cambiado no se toca, o se perderían las pulsaciones a medias
  const visto = [g.nombre, g.mana, elegida, armada, AJ.letra, AJ.color, AJ.lado, manoDe(g).map(c => c.id + c.mana + "/" + c.usos + "/" + (c.falta | 0) + c.gris)].join("|") + (document.fonts.status === "loaded");
  if (visto === manoVista) return;
  manoVista = visto;
  const mana = g.mana[0], lista = manoDe(g), sel = lista[elegida];
  const gasto = sel && !sel.esObj ? sel.mana === "X" ? mana : sel.mana : 0;
  barra("#mana", g.mana, Math.min(gasto, mana));
  panel.classList.toggle("apuntando", !!sel);
  if (sel) { pintarMira(sel, lista, mana); return; }

  const m = $("#mano"), bolsa = $("#bolsa"); m.innerHTML = ""; bolsa.innerHTML = "";
  let ataques = g.cartas.filter(c => !c.basico).slice(0, 4), basico = g.cartas.find(c => c.basico);
  if (!ataques.length && basico) { ataques = [basico]; basico = null; }
  ataques.forEach((c, i) => {
    const [x, y, w, h] = SITIOS[ataques.length][i], caro = caroPara(c, mana), b = document.createElement("button");
    const usada = caro && !sinMana(c, mana) && !(ocupado() && !c.falta);   // tiene maná y aun así el juego no deja: ya usada, silenciado…
    b.className = "ataque" + (w > 1000 ? h > 400 ? " enorme" : " ancho" : h > 400 ? " alto" : "") + (caro ? " sin-mana" : "") + (usada ? " usada" : "");
    b.style.cssText = `${colorCarta(c)}left:${x}px;top:${y}px;width:${w}px;height:${h}px;--i:${i}` + (caro ? ";--c:#342d2d;--c-sombra:#171314" : "");
    b.innerHTML = `${base(w, h, i + 3)}${MARCO(c)}${EMBLEMA(c)}<span class="txt"><b class="nom">${c.nombre}</b><span class="desc">${textoJuego(c.desc)}</span></span>
      ${c.el.length ? `<span class="elems gris">${c.el.map(e => dibujo("elem-" + e)).join("")}</span>` : ""}${usada ? GASTADA : COSTE(c)}`;
    tocable(b, c, lista.indexOf(c), caro); m.append(b);
  });
  // medir todo y luego escribir: el nombre en 2 líneas como mucho y la descripción, lo que quepa debajo
  [...m.querySelectorAll(".ataque")].forEach(b => {
    const n = b.querySelector(".nom"), d = b.querySelector(".desc"), t = b.querySelector(".txt");
    const f = parseFloat(getComputedStyle(n).fontSize); encajar(n, f, f * .6, 2);
    recortar(d, t.clientHeight - n.offsetHeight - 6);
  });
  if (basico) {
    // sin objetos, el básico no se estira: su hueco se queda vacío a la derecha, como en el juego
    const b = document.createElement("button"), largo = false, ancho = g.objs.length > 1 ? 200 : 244, caro = caroPara(basico, mana);
    b.className = "basico" + (largo ? " largo" : "") + (caro ? " sin-mana" : "");
    b.style.cssText = colorCarta(basico) + (caro ? "--c:#342d2d;--c-sombra:#171314;" : ""); b.style.flexBasis = ancho + "px";
    b.innerHTML = `${base(ancho, 280, 11, largo ? "" : "corona")}${MARCO(basico)}${EMBLEMA(basico)}<b class="nom">${basico.nombre.replace(/\//g, "/<wbr>")}</b><span class="desc">${textoJuego(basico.desc)}</span>`;
    tocable(b, basico, lista.indexOf(basico), caro); bolsa.append(b);
    const n = b.querySelector(".nom"); encajar(n, largo ? 42 : 30, 15, largo ? 2 : 0);
    if (largo) { const d = b.querySelector(".desc"); d.style.top = 48 + n.offsetHeight + "px"; recortar(d, 196 - n.offsetHeight); }
  }
  g.objs.forEach(o => {
    const b = document.createElement("button"); b.className = "trasto" + (caroPara(o, mana) ? " sin-mana" : "");
    b.innerHTML = `<span class="ficha">${o.ic ? `<img src="${o.ic}" alt="" draggable="false">` : `<span class="ini">${inicial(o.nombre)}</span>`}${USOS(o)}</span><b class="rot">${o.nombre}</b>`;
    tocable(b, o, lista.indexOf(o), caroPara(o, mana)); bolsa.append(b);
  });
  // con todos puestos: el segundo objeto estrecha la tira del primero
  bolsa.querySelectorAll(".rot").forEach(r => encajarRotulo(r, 28, 14));
  if (!g.objs.length) bolsa.insertAdjacentHTML("beforeend", `<div class="trasto vacio" role="img" aria-label="${T`Sin objeto`}"><span class="ficha"></span></div>`);
  if (mew.syncDpadState) mew.syncDpadState();
}
// Lo elegido lo manda el juego (vivo.ahora.sel, ver nativeLive): así el panel se entera de la B del mando, de Esc
// o de elegir arriba. Al tocar abajo la tecla tarda un momento en llegar: hasta entonces vale lo del panel.
let elegidaHora = 0, revision = null;
const ESPERA_JUEGO = 700;
// pasada la espera se vuelve a mirar: si el juego no ha cambiado no llegan datos nuevos (p. ej. la comida se usa al
// momento, sin apuntar, o la tecla no hizo nada) y sin esto el panel se quedaría con la carta elegida
function revisarLuego() {
  clearTimeout(revision);
  revision = setTimeout(() => { if (vivo && vivo.ahora) { seguirJuego(vivo.ahora); pintarMano(); } }, ESPERA_JUEGO + 60);
}
// Lo que se usa en uno mismo (comida, «Hacerse el muerto», «Barrera creciente»…) no se elige: la primera pulsación lo
// deja «preparado» (se ilumina el retrato; el juego lo dice con "prep") y la segunda lo usa, como al pulsar dos veces su
// tecla. Medio segundo después: si está preparado, un objeto se usa ya (pulsando otra vez) y un ataque se queda «armado»
// y el panel pide confirmarlo con «Usar», porque un toque sin querer podría, p. ej., tumbar al gato. Si no hay nada
// elegido ni preparado, el juego no lo ha aceptado (p. ej. «Aplastarrocas» sin roca cerca): se avisa y se vuelve.
// Lo que hay que apuntar sí queda elegido y no se toca.
function elegir(c, i) {
  tecla(c.tecla); elegida = i; armada = -1; elegidaHora = Date.now(); pintarMano(); revisarLuego();
  const turno = turnos;
  setTimeout(() => {
    const a = vivo && vivo.ahora;
    if (!a || a.sel !== "no" || turnos !== turno || elegida !== i) return;
    const prep = a.prep === undefined ? true : a.prep;   // libmain.so sin "prep": como antes
    if (!prep) { vibrar([10, 40, 10]); elegida = -1; pintarMano(); }
    else if (c.esObj) tecla(c.tecla);
    else { armada = i; pintarMano(); }
  }, 450);
}
function usarArmada() {
  const c = ficha && manoDe(ficha)[armada];
  vibrar(14); if (c) tecla(c.tecla);
  elegida = armada = -1; elegidaHora = Date.now(); pintarMano(); revisarLuego();
}
function seguirJuego(a) {
  if (!a || a.sel === undefined || !conCartas(a) || Date.now() - elegidaHora < ESPERA_JUEGO) return;
  if (armada >= 0 && a.sel === "no" && a.prep !== false) { elegida = armada; return; }   // preparada: no cuenta como elegida
  armada = -1;
  const i = ficha && ficha.cartas ? manoDe(ficha).findIndex(c => c.src === a.sel) : -1;   // «no», «mov» o «?» = nada
  if (i !== elegida) elegida = i;
}
// Esc sin nada elegido abre el menú de pausa del juego: solo se manda si el juego tiene algo elegido (o no se sabe)
function soltarCarta() {
  vibrar(8);
  const s = vivo && vivo.ahora && vivo.ahora.sel;
  // Esc con algo «preparado» también abre la pausa: «Mover» lo sustituye (y eso sí es una selección) y Esc la quita
  if (armada >= 0) { tecla("1"); setTimeout(() => tecla("ESC"), 220); }
  else if (s !== "no" || Date.now() - elegidaHora < ESPERA_JUEGO) tecla("ESC");
  elegida = armada = -1; elegidaHora = Date.now(); pintarMano(); revisarLuego();
}
function pintarMira(c, lista, mana) {
  const armado = armada >= 0 && lista[armada] === c;
  const otras = lista.map((x, i) => [x, i]).filter(([x]) => x !== c);
  $("#mira").innerHTML = `<div class="carton" style="${colorCarta(c)}">${base(1216, 560, 5)}${MARCO(c)}${c.esObj ? USOS(c) : EMBLEMA(c)}<b class="nom">${c.nombre}</b><div class="desc">${textoJuego(c.desc)}</div>${c.esObj ? `<span class="coste">${c.tipo}</span>` : COSTE(c)}
      <div class="arriba-flecha gris">${dibujo("tipo-buff")}${armado ? T`Va sobre este gato: toca «Usar» para confirmar` : T`Elige dónde en la pantalla de arriba`}</div></div>
    <div class="otras">${otras.map(([x, i]) => `<button class="otra${caroPara(x, mana) ? " sin-mana" : ""}" data-i="${i}" aria-label="${esc(x.nombre)}">${x.ic ? `<img src="${x.ic}" alt="">` : `<span class="ini">${inicial(x.nombre)}</span>`}</button>`).join("")}</div>
    ${armado ? `<button class="cancelar usar" id="usar">${base(796, 122, 12, "tira")}<span>${T`Usar`}</span></button><button class="cancelar corto" id="cancelar">${base(404, 122, 9, "tira")}<span>${T`Cancelar`}</span></button>`
      : `<button class="cancelar" id="cancelar">${base(1216, 122, 9, "tira")}<span>${T`Cancelar`}</span></button>`}`;
  const n = $("#mira .nom"), d = $("#mira .desc"); let t = parseFloat(getComputedStyle(d).fontSize); encajar(n, 70, 44, 2);
  const y = 62 + n.offsetHeight; d.style.top = y + "px";
  while (y + d.offsetHeight > 462 && t > 24) d.style.fontSize = --t + "px";
  alToque($("#cancelar"), soltarCarta);
  if (armado) alToque($("#usar"), usarArmada);
  $("#mira").querySelectorAll(".otra").forEach(b => alToque(b, () => { const i = +b.dataset.i; if (caroPara(lista[i], mana)) { vibrar([10, 40, 10]); return; } vibrar(12); elegir(lista[i], i); }));
  if (mew.syncDpadState) mew.syncDpadState();
}

// ----- hoja -----
function abrirHoja({ ic, suelto, cabeza, nombre, sub, html, mantenido, gatuna, completa, interactiva, pie }) {
  const i = $("#hIc"), cl = $("#hCl"); i.hidden = !ic; cl.hidden = !cabeza;
  i.innerHTML = ic ? `<img src="${ic}" alt="">` : ""; i.classList.toggle("suelto", !!suelto);
  cl.innerHTML = cabeza || ""; cl.className = gatuna ? "pose" : "ic-cl";
  $("#hNom").textContent = nombre; $("#hCoste").innerHTML = sub || ""; $("#hDesc").innerHTML = html; $("#hDesc").scrollTop = 0;
  $("#hoja").classList.toggle("completa", !!completa); $("#hoja").classList.toggle("gatuna", !!gatuna);
  $("#hoja").classList.toggle("interactiva", !!interactiva);
  const hs = $("#hSuelta");
  hs.hidden = pie === "";
  hs.textContent = pie !== undefined ? pie : (mantenido ? T`Suelta para cerrar sin usarla` : T`Toca para cerrar`);
  panel.classList.add("leyendo"); vestirGatos($("#hoja"));
  if (mew.syncDpadState) mew.syncDpadState();
}
function leer(c, mantenido) {
  abrirHoja({ ic: c.ic, suelto: c.esObj || /img\/(obj|est)\//.test(c.ic || ""), nombre: c.nombre, mantenido,
    sub: c.sub ? c.sub : (c.mana === "X" ? `${dibujo("mana")}${T`Todo el maná`}` : c.mana ? `${dibujo("mana")}${T`${c.mana} de maná`}` : T`Gratis`), html: textoJuego(c.desc) });
}
const poseHtml = (g, cl, pose) => `<span style="${estilo(cl)};position:absolute;inset:0"></span>${gatoHtml(g, cl, 390, 300, 1.5, `data-pose="${pose}" data-suelo="24"`)}${chapa(cl, "collar")}`;
function leerFicha(g) {
  const f = g.familiar;
  abrirHoja({ cabeza: f ? `<span style="${estilo(g.cl)};position:absolute;inset:0"></span><span class="retrato-h">${f.cara}</span>` : poseHtml(g.g, g.cl, "standingIdle"), gatuna: true, completa: true, nombre: g.nombre,
    sub: (f ? T`Vida ${g.vida[0]}/${g.vida[1]}` : T`${g.clase} · vida ${g.vida.join("/")} · maná ${g.mana.join("/")}`) + (g.objs.length ? `<br>${T`Lleva:`} ${g.objs.map(o => o.nombre).join(", ")}` : ""),
    html: `${f && f.desc ? `<span class="sobre-h">${textoJuego(f.desc)}</span>` : ""}<span class="stats-h">${ST.map(([k, n, d]) => { const [v, b] = g.stats[k]; const dif = v - b;
      return `<span class="st"><img src="img/st-${k}.png" alt=""><span><b>${n} <em>${v}${dif ? ` (${dif > 0 ? "+" : ""}${dif})` : ""}</em></b><small>${d}</small></span></span>`; }).join("")}</span>` });
  acariciar();
}
// tocar al gato de la ficha: reacciona
function acariciar() { const c = $("#hoja .pose canvas"); if (c) c.onclick = e => { e.stopPropagation(); vibrar(10); actuar(c, ["swat", "hissing", "playfulRoll", "jumpFull", "buttWiggle", "licking"][azar(6)]); }; }
function cerrar() { $("#hoja").classList.remove("interactiva"); panel.classList.remove("leyendo"); if (mew.dpadClear) mew.dpadClear(); }
$("#velo").onclick = () => { cerrar(); cerrarAjustes(); }; $("#hoja").onclick = () => { if (!$("#hoja").classList.contains("interactiva")) cerrar(); };

// ----- turno del enemigo: su retrato colgado, qué hace y cómo está tu equipo -----
function pintarEnemigo(e) {
  const eq = equipoActual(), tuyo = e.cl && !vivo.ahora.h, [papel, canto] = tuyo ? ["#8fb87d", "#3d5534"] : ["#b96a68", "#5c2a2b"];   // un gato tuyo que juega solo: su cara y el verde de los aliados
  $("#enemigoF").innerHTML = `<div class="retrato"><div class="cuadro"><svg viewBox="0 0 430 620"><path d="M215-60V206" stroke="#000" stroke-width="9"/>
      <path d="M78 214 372 196 414 590 18 604Z" transform="translate(-8 14)" fill="${canto}"/><path d="M78 214 372 196 414 590 18 604Z" fill="${papel}" stroke="#000" stroke-width="13" stroke-linejoin="round"/><path d="M96 232 356 215" stroke="#fff" stroke-width="7" opacity=".85"/></svg>
      ${e.cl ? gatoHtml(e.g, e.cl, 350, 330, 1.9, 'data-pose="angryIdle"') : caraEnemigo(vivo.ahora, vivo.ahora.cat === 2, 350, 330, 1.9, 'data-pose="angryIdle"')}</div></div>
    <div class="datos-r"><div class="nombre">${esc(e.nombre)}</div><div class="medidor v"><span class="ic">${dibujo("vida")}</span><div class="barra" id="vidaR"><s></s><i></i><span></span></div></div><button class="estados" id="estadosR" hidden></button>
      <p class="que${e.ataques.length ? "" : " sola"}">${textoJuego(e.desc) || (e.ataques.length ? "" : T`Es su turno. Espera a que acabe.`)}</p>${e.ataques.length ? `<h3 class="sus">${T`Sus ataques`}</h3>
      ${e.ataques.slice(0, 3).map(a => `<div class="golpe">${MARCO(a)}<div><b>${a.nombre}</b><span>${textoJuego(a.desc)}</span></div></div>`).join("")}` : ""}</div>
    <div class="tropa">${eq.slice(0, 4).map(miembro).join("")}</div>`;
  ajustarLetra($("#enemigoF .nombre"), 60, 34);
  barra("#vidaR", e.vida); ponerEstados($("#estadosR"), e); vestirGatos($("#enemigoF"));
  $("#enemigoF").querySelectorAll(".golpe span").forEach(s => recortar(s, 62));
  encajarRival($("#enemigoF .datos-r"));
}
// lo que se cuenta del enemigo no puede bajar hasta tu equipo: letra más pequeña, luego los ataques solo con su nombre
function encajarRival(d, alto = 512) {
  if (!d) return;
  const cabe = () => d.offsetHeight <= alto, que = d.querySelector(".que");
  for (const c of ["prieto", "nombres"]) { if (cabe()) return; d.classList.add(c); }
  if (!cabe() && que) recortar(que, que.offsetHeight - (d.offsetHeight - alto));
}

// tu equipo, mirando cómo juega el enemigo
const animo = g => { const k = g.vida[0] / Math.max(1, g.vida[1]); return g.muerto ? "muerto" : k <= 0 ? "dead" : k <= .3 ? "scaredIdle" : "standingIdle"; };
// abatido: la barra pasa a ser la del cuerpo (los golpes que aguanta antes de morir de verdad)
// cu = [golpes que le quedan (−1 = no se sabe), los que aguanta en total]
const cuerpo = g => g.vida[0] <= 0 && !g.muerto && g.cu && g.cu[0] >= 0 && g.cu[1] > 0 && g.cu[1] < 999999 ? g.cu : null;
const barraTropa = g => { const c = cuerpo(g), [a, b] = c || g.vida;
  // el cuerpo puede aguantar más de lo normal (un «Despertar» sobre un abatido le sumó uno: 4 en la calavera, 19-dic)
  const tope = c ? Math.max(a, b) : b;
  return { k: Math.max(0, Math.min(1, a / Math.max(1, tope))), txt: g.muerto ? T`Ha muerto` : c ? T`Cuerpo ${Math.max(0, a)}/${tope}` : g.vida[0] <= 0 ? T`Ha caído` : `${Math.max(0, a)}/${b}`, c,
    peligro: !!(c && a === 1) }; };   // un golpe más y muere de verdad
function miembro(g) {
  const br = barraTropa(g);
  return `<div class="miembro${g.vida[0] <= 0 ? " caido" : ""}${g.muerto ? " muerto" : ""}" data-u="${g.u}" data-vida="${g.vida[0]}/${g.cu ? g.cu[0] : ""}" data-animo="${animo(g)}">${gatoHtml(gatoLlamado(g.nombre), g.cl, 284, 262, 1.35, `data-pose="${g.vida[0] <= 0 ? "dead" : animo(g)}"`)}
    <div class="es-tropa">${g.vida[0] > 0 ? iconosEst(g.es, 4) : ""}</div>
    <div class="rotulo"><b>${esc(g.nombre)}</b><div class="barra${br.c ? " de-cuerpo" : ""}${br.peligro ? " peligro" : ""}"><i style="transform:scaleX(${br.k})"></i><span>${br.txt}</span></div></div></div>`;
}
// la vida baja en directo: quien recibe un golpe da un respingo y, si cambia de ánimo, cambia de postura
function refrescarTropa() {
  for (const g of equipoActual()) {
    let m = $(`#enemigoF .miembro[data-u="${g.u}"]`);
    if (m) { const e = m.querySelector(".es-tropa"), h = g.vida[0] > 0 ? iconosEst(g.es, 4) : ""; if (e.dataset.h !== h) { e.dataset.h = h; e.innerHTML = h; } }
    const clave = `${g.vida[0]}/${g.cu ? g.cu[0] : ""}`;
    if (!m || m.dataset.vida === clave) continue;
    const [v0, c0] = m.dataset.vida.split("/"), golpe = g.vida[0] < +v0 || (c0 !== "" && g.cu && g.cu[0] < +c0);
    const cambia = m.dataset.animo !== animo(g) || m.classList.contains("caido") !== g.vida[0] <= 0;
    if (cambia) { const t = document.createElement("div"); t.innerHTML = miembro(g); const n = t.firstElementChild; m.replaceWith(n); m = n; vestirGatos(m); }
    else {
      const br = barraTropa(g); m.dataset.vida = clave; m.querySelector(".barra i").style.transform = `scaleX(${br.k})`;
      m.querySelector(".barra").classList.toggle("de-cuerpo", !!br.c); m.querySelector(".barra").classList.toggle("peligro", br.peligro);
      m.querySelector(".barra span").textContent = br.txt;
    }
    if (golpe) { m.classList.remove("golpeado"); void m.offsetWidth; m.classList.add("golpeado"); }
  }
}

// ----- avisos -----
function aviso(titulo, sub, tipo, quien) {
  if (repasando) return;
  if (panel.classList.contains("resumiendo")) return;   // con el resumen final a la vista, nada encima (19-dic)
  const t = $("#tetoca"), k = quien && registrar(gatoLlamado(quien)), c = $("#tetocaG"); t.className = "capa tetoca " + (tipo || "");
  const tb = t.querySelector("b"); tb.textContent = titulo; $("#tetocaN").textContent = sub;
  // que el título quepa en la mancha («¡Le queda 1 golpe!» se salía): se baja la letra lo justo
  tb.style.fontSize = ""; const ancho = tb.scrollWidth; if (ancho > 860) tb.style.fontSize = parseFloat(getComputedStyle(tb).fontSize) * 860 / ancho + "px";
  c.hidden = !k; if (k) ponGato(c, k);
  void t.offsetWidth; vibrar(tipo ? 60 : 30);
  if (QUIETO.matches) { t.classList.add("fijo"); setTimeout(() => t.classList.remove("fijo"), tipo ? 2600 : 1100); }
  else t.classList.add("ya");
}

// ----- fin del combate: resumen -----
function equipoActual() {
  const eq = (vivo ? vivo.todos : []).filter(t => t.clave === "PLAYER_CAT_NAME").map(t => ({ ...t, nombre: nombres[t.u] || claseDe(t.clase).nombre, conNombre: !!nombres[t.u], cl: claseDe(t.clase) }));
  // muerto de verdad, según el juego: lo marca al morir (+0xe50, "fin") o está abatido con el cuerpo a 0.
  // Que un gato deje de salir en la lista no vale: la lista se saca recorriendo la memoria y a veces se salta alguno
  // (comprobado el 18-dic: tras una derrota ninguno había muerto)
  for (const g of eq) {
    if (g.fin || (g.ab && g.cu && g.cu[0] === 0)) marcarMuerto(g.nombre);
    // al cuerpo le queda un golpe: se avisa una vez (otra si se levanta y vuelve a caer)
    else if (g.ab && g.cu && g.cu[0] === 1 && enCombate) {
      if (!resumen.peligro.has(g.nombre)) { resumen.peligro.add(g.nombre); if (esPropio(g.nombre)) aviso(T`¡Le queda 1 golpe!`, T`${g.nombre}: si le vuelven a pegar, muere de verdad`, "caida", g.nombre); }
    } else if (!g.ab) resumen.peligro.delete(g.nombre);
    if (g.conNombre) resumen.visto[g.nombre] = g;   // los que aún salen con el nombre de su clase, no
  }
  // La lista de la memoria a veces se salta gatos (y el cuerpo de un muerto desaparece del tablero): se completa con
  // lo último que se vio de cada uno en este combate, en el orden en que aparecieron. Antes el resumen final podía
  // salir con dos gatos de cuatro (19-dic).
  const todosVistos = [...eq.filter(x => !x.conNombre), ...Object.keys(resumen.visto).map(n => eq.find(x => x.nombre === n) ||
    (resumen.muertos.has(n) ? { ...resumen.visto[n], vida: [0, resumen.visto[n].vida[1]], cu: [0, 0] } : { ...resumen.visto[n] }))];
  const lista = eq.length || enCombate ? todosVistos : eq;
  lista.forEach(g => { g.muerto = resumen.muertos.has(g.nombre); });
  return lista;
}
function marcarMuerto(n) {
  if (!n || resumen.muertos.has(n)) return;
  resumen.muertos.add(n);
  if (esPropio(n)) aviso(T`${n} ha muerto`, "", "caida");
  const r = EQ.gatos[n]; if (r) { r.vida = [0, r.vida ? r.vida[1] : 0]; r.muerto = true; guardarEq(); }
}
function finCombate() {
  const eq = equipoActual();
  if (!eq.length) { fuera(); return; }
  eq.forEach(g => { if (EQ.gatos[g.nombre]) EQ.gatos[g.nombre].vida = g.vida; }); guardarEq();
  const filas = eq.map(g => [g, resumen.remates[g.nombre] || 0, resumen.usadas[g.nombre] || 0]).sort((a, b) => b[1] - a[1] || b[2] - a[2]);
  const muertos = eq.filter(g => g.muerto).length, caidos = eq.filter(g => g.vida[0] <= 0 && !g.muerto).length;
  const sub = !muertos && !caidos ? T`Nadie ha caído` : !muertos && caidos === eq.length ? T`Han caído todos`
    : [muertos > 1 ? T`${muertos} gatos muertos` : muertos ? T`1 gato muerto` : "", caidos > 1 ? T`${caidos} gatos caídos` : caidos ? T`1 gato caído` : ""].filter(Boolean).join(" · ");
  // el mejor, en el centro y más alto
  const orden = filas.length > 2 ? [filas[1], filas[0], ...filas.slice(2)] : filas;
  $("#resumen").innerHTML = `<div class="cinta"><h2>${T`Fin del combate`}</h2></div><div class="sub">${sub}</div>
    <div class="podio">${orden.slice(0, 4).map((f, i) => { const [g, r, u] = f, mvp = f === filas[0] && (r || u), muerto = g.vida[0] <= 0;
      return `<div class="puesto${mvp ? " mvp" : ""}" style="--i:${i}">${gatoHtml(gatoLlamado(g.nombre), g.cl, 330, 330, 1.7, `data-pose="${muerto ? "dead" : mvp ? "proudIdle" : "sittingIdle"}"${mvp && !muerto ? " data-corona" : ""}`)}
        <div class="tarima${g.muerto ? " rip" : ""}"><b>${esc(g.nombre)}</b><div class="cifras"><span>${g.muerto ? `<em>${T`Ha muerto`}</em>` : `${T`vida`} <em>${Math.max(0, g.vida[0])}/${g.vida[1]}</em>`}</span><span>${T`remates`} <em>${r}</em></span><span>${T`habilidades`} <em>${u}</em></span></div></div></div>`; }).join("")}</div>
    <div class="pie-r">${T`Toca para cerrar`}</div>`;
  vestirGatos($("#resumen"));
  encajar($("#resumen .cinta h2"), 92, 50, 1);
  $("#resumen").querySelectorAll(".tarima b").forEach(b => ajustarLetra(b, 42, 24));
  panel.classList.remove("leyendo", "enemigo", "apuntando"); panel.classList.add("resumiendo");
  $("#tetoca").classList.remove("ya", "fijo");
}
// ----- fuera de combate -----
// En casa: todos los gatos de casa con sus características, cartas y objetos, para elegir el equipo arriba.
// De aventura: los 4 del equipo (los que han salido en combate) con su vida de la última vez.
// Lo de casa y los objetos salen de la partida guardada, que MewPanel.java lee y pasa con mew.partida().
let partida = null, vista = [];
// casaViva: el juego está moviendo los gatos de casa ahora mismo (la casa está cargada, no el menú principal).
// cargada: en esta sesión ya se ha visto la casa o un combate (si no, aún no has elegido partida).
// enMapa: desde la última vez en casa se ha visto un mapa, un evento o un combate (estás de aventura).
let hayCaja = true, hayFuera = false, casaViva = false, cargada = false, enMapa = false, enCaja = new Set(), cajaPedida = null;
let modoMover = false, moviendoGato = null, viendoMapa = false, salaPedida = null, listaScrollGuardado = 0;
const habOverride = {};
const EQ = Object.assign({ gatos: {}, casa: false }, JSON.parse(localStorage.getItem("mewEquipo") || "{}"));
const guardarEq = () => { try { localStorage.setItem("mewEquipo", JSON.stringify(EQ)); } catch (e) { } };
const esc = s => String(s).replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" }[c]));
const normTxt = s => String(s || "").normalize("NFD").replace(/[\u0300-\u036f]/g, "").toLowerCase();
const SALA = { Attic: T`Desván`, Floor1_Large: T`Planta baja`, Floor1_Small: T`Planta baja`, Floor2_Large: T`Primera planta`, Floor2_Small: T`Primera planta`, Basement: T`Sótano` };
function nombreSala(hab, ss) {
  if (!hab) return "";
  if (hab === "__OUTSIDE__") return T`Afuera`;
  const base = SALA[hab] || bonito(hab);
  const lista = ss || salas();
  if (hab === "Floor1_Large" && lista.some(s => s.hab === "Floor1_Small")) return `${base} (${T`grande`})`;
  if (hab === "Floor1_Small" && lista.some(s => s.hab === "Floor1_Large")) return `${base} (${T`pequeña`})`;
  if (hab === "Floor2_Large" && lista.some(s => s.hab === "Floor2_Small")) return `${base} (${T`grande`})`;
  if (hab === "Floor2_Small" && lista.some(s => s.hab === "Floor2_Large")) return `${base} (${T`pequeña`})`;
  return base;
}

// ----- Etiquetas personalizadas por habitación (se recuerdan en el dispositivo) -----
const ROOM_TAGS = [
  { id: "cria",      n: T`Cría`,      ic: "img/casa/heart.png",       col: "#b64866" },
  { id: "aventura",  n: T`Aventura`,  ic: "img/casa/stimulation.png", col: "#3f8750" },
  { id: "mutacion",  n: T`Mutación`,  ic: "img/casa/evolution.png",   col: "#7f4a9c" },
  { id: "pelea",     n: T`Pelea`,     ic: "img/st-str.png",           col: "#ad3f38" },
  { id: "salud",     n: T`Salud`,     ic: "img/casa/health.png",      col: "#3b7999" },
  { id: "guarderia", n: T`Guardería`, ic: "img/casa/comfort.png",     col: "#be8032" },
  { id: "jubilados", n: T`Jubilados`, ic: "img/jubilado.png",         col: "#726862" },
  { id: "favoritos", n: T`Favoritos`, ic: "img/casa/appeal.png",      col: "#c2942a" },
  { id: "parejas",   n: T`Parejas`,   ic: "img/casa/heart.png",       col: "#a85683" },
  { id: "sincria",   n: T`Sin cría`,  ic: "img/casa/neutral.png",     col: "#55606e" },
];
const ROOM_TAG_MAP = Object.fromEntries(ROOM_TAGS.map(t => [t.id, t]));
let RTAGS = {};
try { RTAGS = JSON.parse(localStorage.getItem("mewRoomTags") || "{}") || {}; } catch (e) { RTAGS = {}; }
const guardarRTags = () => { try { localStorage.setItem("mewRoomTags", JSON.stringify(RTAGS)); } catch (e) { } };
function tagsDeSala(hab) {
  const r = hab && RTAGS[hab];
  if (!r || typeof r !== "object") return { tags: [], nota: "" };
  return { tags: (Array.isArray(r.tags) ? r.tags : []).filter(id => ROOM_TAG_MAP[id]), nota: String(r.nota || "").trim().slice(0, 24) };
}
function etiquetaSala(hab, ss) {
  const base = nombreSala(hab, ss);
  const { tags, nota } = tagsDeSala(hab);
  const objs = tags.map(id => ROOM_TAG_MAP[id]);
  const color = objs[0] ? objs[0].col : "";
  const extra = nota || (objs[0] ? objs[0].n : "");
  return { base, nota, tags, objs, color, extra };
}
function abrirTagsSala(hab, ss) {
  if (!hab) return;
  const s = (ss || salas()).find(x => x.hab === hab);
  const base = nombreSala(hab, ss);
  let { tags, nota } = tagsDeSala(hab);
  tags = tags.slice();
  const pintarModal = () => {
    const statsHtml = s ? `<div class="rt-stats">${POR_SALA.map(i => `<span>${CASA_IC(CASA[i][0])}${esc(CASA[i][1])} <b>${s.v[i]}</b></span>`).join("")}</div>` : "";
    abrirHoja({
      nombre: T`Etiquetas de ${base}`, completa: true, interactiva: true, pie: "",
      sub: T`Personaliza esta habitación: aparece en el mapa, en cada gato y en los filtros`,
      html: `${statsHtml}
        <div class="rt-sec">
          <label class="rt-lbl" for="rtNota">${T`Nombre o nota corta (opcional)`}</label>
          <input class="rt-inp" id="rtNota" type="text" maxlength="24" value="${esc(nota)}" placeholder="${T`Ej: Top fuerza, sin endogamia…`}">
        </div>
        <div class="rt-sec">
          <div class="rt-lbl">${T`Etiquetas rápidas`}</div>
          <div class="rt-grid">${ROOM_TAGS.map(t => `<button class="rt-chip${tags.includes(t.id) ? " on" : ""}" data-rt="${t.id}" style="--tc:${t.col}"><img src="${t.ic}" alt=""><span>${esc(t.n)}</span></button>`).join("")}</div>
        </div>
        <div class="rt-acc">
          <button class="rt-btn sec" id="rtLimpiar">${T`Quitar etiquetas`}</button>
          <button class="rt-btn pri" id="rtListo">${T`Listo`}</button>
        </div>`
    });
    const inp = $("#rtNota");
    if (inp) {
      inp.onclick = e => e.stopPropagation();
      inp.oninput = () => { nota = inp.value.trim().slice(0, 24); guardar(); };
    }
    const guardar = () => {
      if (tags.length || nota) RTAGS[hab] = { tags: tags.slice(), nota };
      else delete RTAGS[hab];
      guardarRTags();
    };
    $("#hDesc").querySelectorAll(".rt-chip").forEach(b => b.onclick = e => {
      e.stopPropagation(); vibrar(8);
      const id = b.dataset.rt;
      const idx = tags.indexOf(id);
      if (idx >= 0) tags.splice(idx, 1); else tags.push(id);
      b.classList.toggle("on", tags.includes(id));
      guardar();
    });
    $("#rtLimpiar").onclick = e => {
      e.stopPropagation(); vibrar(10);
      tags = []; nota = "";
      delete RTAGS[hab]; guardarRTags();
      if (inp) inp.value = "";
      $("#hDesc").querySelectorAll(".rt-chip").forEach(b => b.classList.remove("on"));
    };
    $("#rtListo").onclick = e => {
      e.stopPropagation(); vibrar(10);
      guardar(); cerrar(); pintarFuera();
    };
  };
  pintarModal();
}

const deAventura = () => partida ? !!partida.p.on_adventure : null;
const suma = a => a.reduce((x, y) => x + y, 0);

// ----- Mutaciones y defectos de nacimiento (tabla MUT de datos-<lang>.js + respaldo STMOD) -----
const TIENE_MUT = typeof MUT !== "undefined";
const MUTS = TIENE_MUT ? MUT : {};
const PART_NOM = {
  body: T`Cuerpo`, head: T`Cabeza`, tail: T`Cola`, legs: T`Patas`,
  eyes: T`Ojos`, eyebrows: T`Cejas`, ears: T`Orejas`, mouth: T`Boca`, texture: T`Pelaje`,
};
function fmtMutStatsTexto(st, shield, divine) {
  const p = [];
  CLAVE_ST.forEach((k, j) => { if (st && st[j]) p.push(`${st[j] > 0 ? "+" : ""}${st[j]} ${stNombre(k)}`); });
  if (shield) p.push(`${shield > 0 ? "+" : ""}${shield} ${STATS.shield}`);
  if (divine) p.push(`+${divine} ${T`Escudo divino`}`);
  return p.join(", ");
}
function mutStatsHtml(st, shield, divine) {
  const p = [];
  CLAVE_ST.forEach((k, j) => {
    if (st && st[j]) p.push(`<span class="ms ${st[j] > 0 ? "pos" : "neg"}">${st[j] > 0 ? "+" : ""}${st[j]}<img src="img/st-${k}.png" alt="${esc(stNombre(k))}"></span>`);
  });
  if (shield) p.push(`<span class="ms ${shield > 0 ? "pos" : "neg"}">${shield > 0 ? "+" : ""}${shield} ${esc(STATS.shield)}</span>`);
  if (divine) p.push(`<span class="ms pos">+${divine} ${T`Escudo divino`}</span>`);
  return p.length ? `<div class="mc-sts">${p.join("")}</div>` : "";
}
function mutacionesDe(g) {
  const muts = [];
  let mutPos = 0, mutDef = 0;
  for (const id of (g && g.mut) || []) {
    const [part, rawNum] = String(id).split(":");
    const num = parseInt(rawNum, 10);
    const d = MUTS[id];
    let desc = "", st = [0, 0, 0, 0, 0, 0, 0], defect = false, shield = 0, divine = 0;
    if (d) {
      desc = d[0] || "";
      if (Array.isArray(d[1])) st = d[1];
      defect = !!d[2];
      shield = d[3] || 0;
      divine = d[4] || 0;
    } else if (!TIENE_MUT || STMOD[id] || num < 0) {
      const sm = STMOD[id];
      st = Array.isArray(sm) ? sm : (sm && Array.isArray(sm.v) ? sm.v : [0, 0, 0, 0, 0, 0, 0]);
      defect = num < 0 || (num >= 700 && num <= 707);
    } else {
      continue;
    }
    const partNom = PART_NOM[part] || bonito(part || "");
    const titulo = defect ? T`Defecto de ${partNom}` : T`Mutación de ${partNom}`;
    const descLimpia = sinHuecos(desc).replace(/\[\/?[a-z]:?[^\]]*\]/g, "").replace(/\s+/g, " ").trim();
    const stTxt = fmtMutStatsTexto(st, shield, divine);
    const resumen = descLimpia || stTxt || `#${rawNum}`;
    const corta = resumen.length > 44 ? resumen.slice(0, 43).trimEnd() + "…" : resumen;
    if (defect) mutDef++; else mutPos++;
    muts.push({
      id, part, partNom, titulo, desc, st, shield, divine, defect, resumen, corta,
      search: normTxt(`${titulo} ${partNom} ${descLimpia} ${stTxt} ${id}`)
    });
  }
  return { muts, mutPos, mutDef };
}

// ----- la caja de aventura (meter y sacar), mover entre habitaciones, el evento de ahora y la cola de «Sugerir equipo» -----
// MewPanel.java llama a mew.caja() cuando cambia algo: ¿casa cargada?, quién hay en la caja, la respuesta a la última
// petición (res: 1 hecho · 2 el juego no deja · 3 no está en casa · 4 pendiente · 5 no hay caja; hay: ¿está puesta?; op: 1 meter · 2 sacar) y, de
// aventura, el evento que acaba de empezar (ev = su nombre en data/events, evn = cuántos van).
// menu: cuántas veces se ha abierto la pantalla de título; si sube, ya no hay partida cargada y vuelve el logo.
let cajaCola = [], evento = null, titulos = 0, enPausa = false;
let preparando = [];   // los que iban en la caja al salir de casa: se eligen sus collares y aún no consta la aventura en la partida
mew.caja = e => {
  if (!e) return;
  enPausa = !!e.pausa;
  if (e.menu && e.menu !== titulos) {
    titulos = e.menu; casaViva = cargada = enMapa = enCombate = false; preparando = []; evento = null; cajaCola = []; cajaPedida = null;
    modoMover = false; moviendoGato = null; viendoMapa = false; salaPedida = null; hayFuera = false;
    clearTimeout(finT); finT = null; cerrar(); cerrarAjustes(); despertar(); fuera();
  }
  cajaAhora(e);
};
const cajaAhora = e => {
  const antes = casaViva + "|" + hayCaja + "|" + hayFuera + "|" + [...enCaja].join();
  if (!!e.casa !== casaViva) { despertar(); cerrar(); if (!e.casa) { modoMover = false; moviendoGato = null; viendoMapa = false; hayFuera = false; } }   // la casa acaba de cargarse (o de cerrarse): que se vea, sin fichas de la escena anterior
  if (e.casa && !casaViva) {
    enMapa = false;
    if (enCombate) { enCombate = false; elegida = armada = -1; clearTimeout(finT); finT = null; cerrar(); fuera(); }   // derrota o huida: de vuelta en casa
  }
  if (e.casa) preparando = []; else if (casaViva && enCaja.size) preparando = [...enCaja];
  casaViva = !!e.casa; if (casaViva) { cargada = true; evento = null; }
  if (e.hay !== undefined && !enPausa) hayCaja = !!e.hay;   // en pausa el juego no la mueve: vale lo de antes
  if (e.out !== undefined && !enPausa) hayFuera = !!e.out;
  enCaja = new Set((e.caja || []).map(String));
  if (cajaPedida && String(e.id) === cajaPedida.k && e.res !== 4 && e.res !== 0) {
    const { nombre: n, op } = cajaPedida; cajaPedida = null;
    if (cajaCola.length) {   // «Sugerir equipo»: va pidiendo uno tras otro
      if (e.res !== 1) { cajaCola = []; aviso(T`Me he parado`, `${n}: ${op === 2 ? T`no ha salido de la caja` : T`el juego no lo deja entrar`}`, "caida"); }
      else setTimeout(siguienteCaja, 250);
    } else if (e.res === 1) aviso(op === 2 ? T`Fuera de la caja` : T`A la caja`, op === 2 ? T`${n} se queda en casa` : T`${n} se va de aventura`);
    else if (e.res === 2) aviso(op === 2 ? T`No ha salido` : T`No ha entrado`, op === 2 ? T`El juego no deja sacar a ${n}` : T`El juego no deja meter a ${n}`, "caida");
    else if (e.res === 5) aviso(T`Hoy no hay caja`, T`Termina el día para tener otra`, "caida");
    else aviso(T`No lo encuentro`, T`${n} no está ahora en casa`, "caida");
  }
  if (salaPedida && String(e.mid) === salaPedida.k && e.mres !== 4 && e.mres !== 0) {
    const { k, nombre: n, hab } = salaPedida; salaPedida = null;
    if (e.mres === 1) {
      const salaNom = nombreSala(hab);
      aviso(T`Movido`, T`${n} ahora está en ${salaNom}`);
    } else {
      delete habOverride[k];
      if (e.mres === 2) aviso(T`No se ha movido`, T`El juego no dejó mover a ${n}`, "caida");
      else aviso(T`No lo encuentro`, T`${n} no está ahora en casa`, "caida");
      if (panel.classList.contains("equipando")) pintarFuera();
    }
  }
  if (evento && !e.ev) {   // el evento ya no existe en el juego
    evento = null;
    if ($("#equipo").classList.contains("evento")) pintarFuera();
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
  if (panel.classList.contains("equipando") && antes !== casaViva + "|" + hayCaja + "|" + hayFuera + "|" + [...enCaja].join()) pintarFuera();
};
function pedirCaja(m, op) {
  if (!m.k) return;
  cajaPedida = { k: String(m.k), nombre: m.nombre, op };
  try { MEW.caja(op === 2 ? "-" + m.k : String(m.k)); } catch (e) { cajaPedida = null; cajaCola = []; }
}
function moverCatASala(m, hab) {
  if (!m || !m.k || !hab) return;
  const k = String(m.k);
  habOverride[k] = hab;
  salaPedida = { k, nombre: m.nombre, hab };
  try { MEW.moverSala(k, hab); } catch (e) { delete habOverride[k]; salaPedida = null; }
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
  partida = p; kinMemo.clear();
  // al salir de casa empieza otra aventura: el equipo de la anterior ya no vale
  if (p.p.on_adventure) { if (EQ.casa) { EQ.gatos = {}; EQ.casa = false; guardarEq(); } }
  else if (!EQ.casa) { EQ.casa = true; guardarEq(); }
  if (panel.classList.contains("equipando")) pintarFuera();
  // la partida puede llegar después del turno: entonces se sabe quién es cada gato y cómo es
  else if (enCombate && vivo) { ordenVisto = ""; refrescar(); if (!panel.classList.contains("leyendo")) pintar(); }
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
// nivel 2 = mejorada: tiene su propio texto (los trastornos no se mejoran)
function pasivaDe(id, nv = 1) {
  const d = PAS[id]; if (!d) return;
  const mal = d[2] === "Disorder", mas = nv > 1 && !mal;
  return { id, nv, nombre: d[0], desc: mas && d[4] || d[1], ic: d[3] ? `img/pas/${d[3]}.png` : null, mal, mas, sub: mal ? T`Trastorno` : mas ? T`Pasiva mejorada` : T`Pasiva` };
}
const pasivasDe = l => (l || []).map(([id, nv]) => pasivaDe(id, nv)).filter(Boolean);
function objetoDe(id) { const d = OBJK[id]; return d && { nombre: d[0], desc: d[1], ic: d[3] ? `img/obj/${id}.png` : null,
  sub: { weapon: T`Arma`, trinket: T`Abalorio`, head: T`Cabeza`, face: T`Cara`, neck: T`Cuello` }[d[2]] || T`Objeto` }; }
// un gato de la partida (g) y lo recordado de combate (r), si lo hay, en lo que pinta el panel
// Características de verdad fuera de combate (las que miran los eventos): las de la partida, que ya llevan restadas
// las lesiones de caer en combate (−1 a una al azar), + clase + pasivas y trastornos (según su nivel) + objetos;
// luego «+n a todas por cada trastorno» y «ninguna por debajo de n». Tabla STMOD sacada de los .gon del juego.
const modDe = (id, nivel) => (nivel >= 2 && STMOD[id + "@2"]) || STMOD[id];
const realDe = g => g && reales && reales.g[g.k] || null;   // [7 características, vida máxima, vida, ha caído, gatito, jubilado, jubiladísimo]
function statsReales(g) {
  const q = realDe(g); if (q) return q.slice(0, 7);          // las calcula el juego (0x1400c1820)
  if (!g || !g.st) return g ? g.st : null;                    // aún sin cargar en el juego: de la partida guardada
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
    if ((x = cartaDe(id))) m.cartas.push(x); else if (PAS[id]) { if (!g.pas) m.pasivas.push(pasivaDe(id)); } else if ((x = objetoDe(id))) m.objs.push(x);
  }
  if (g && g.pas) m.pasivas = pasivasDe(g.pas);
  if (r && (enCombate || !g)) {   // en combate se ven las cartas y la vida de ahora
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
  if (g && g.hp != null && partida && partida.p.on_adventure && !(r && enCombate && r.t >= combateDesde)) {
    const q = realDe(g);
    if (q) vida = [q[9] ? 0 : q[8] >= 0 ? Math.min(q[8], q[7]) : q[7], q[7]];   // vida máxima: 0x1400c2360
    const max = q ? 0 : st && st[2] > 0 ? 4 * st[2] : vida ? vida[1] : null;
    if (max) vida = [g.hp >= 0 ? Math.min(g.hp, max) : max, max];
    else if (!q && g.hp >= 0) vida = [g.hp, g.hp];
  }
  const ov = !r && g && g.k != null ? habOverride[String(g.k)] : null;
  const habKey = !r && g ? (ov === "__OUTSIDE__" ? "" : ov || (reales && reales.h && g.k != null && reales.h[g.k]) || g.hab || "") : "";
  const ped = g && g.k != null && partida && partida.ped ? partida.ped[g.k] : null;
  const endoN = ped ? nivelEndo(ped[2]) : 0;
  const { muts, mutPos, mutDef } = mutacionesDe(g);
  return { ...m, muts, mutPos, mutDef, nombre: g ? g.n : r.nombre, cl: claseDe(r && r.clase ? r.clase : g.cl), st, base, g,
    vida, habKey, endoN, sala: habKey ? nombreSala(habKey) : "", caido: !!(vida && vida[0] <= 0),   // con la vida de ahora: la del combate anterior (en el que cayó) ya no vale
    // jubilado: ya ha ido de aventura y no puede volver a salir · jubiladísimo: ya ha defendido la casa y no lucha más
    les: lesiones(g),
    nv: g && g.nv ? g.nv : null,
    // vagabundo: aún fuera de las habitaciones (el juego lo cuenta así, ver «f» en android_main.c); sin eso, la partida lo guarda sin habitación
    fuera: !!(g && g.k != null && (ov === "__OUTSIDE__" || (!ov && (reales && reales.f ? reales.f.some(x => String(x) === String(g.k)) : habKey === "")))),
    jub: realDe(g) && realDe(g)[11] != null ? !!realDe(g)[11] : !!(g && g.jub > 0), ultra: realDe(g) && realDe(g)[12] != null ? !!realDe(g)[12] : !!(g && g.def > 0), k: g ? g.k : null, sx: g ? g.sx : null, nac: g ? g.nac : null, muerto: !!(g && g.mue > 0),
    gatito: realDe(g) ? !!realDe(g)[10] : !!(g && g.nac != null && partida && partida.p.current_day != null && partida.p.current_day - g.nac <= 1) };
}
// Lesiones: un gato puede llevar varias (cada vez que cae, una). La partida guarda la suma de lo que restan en el
// tercer bloque de sus características (lesv) y el nombre de la última; las que se curan (Supervendaje, Atrapasueños,
// días en casa) desaparecen de esa suma. Visto en la partida real: Nari −1 en seis, Honk Donkey −2 CON (19-dic).
// → [nombre de la última, lo que resta cada característica, hay más que la última, se sabe cuál fue la última]
function lesiones(g) {
  if (!g) return null;
  const ult = g.les && LES[g.les], v = Array.isArray(g.lesv) ? g.lesv : ult ? ult[1] : null;
  if (!v || !v.some(x => x < 0)) return null;
  const mas = ult ? v.some((x, i) => x !== ult[1][i]) : true;
  return [ult ? ult[0] : "", v, mas, !!ult];
}
const JUB = '<img class="jb" src="img/jubilado.png" alt="">';
const SEXO = { 0: ["male", T`Macho`], 1: ["female", T`Hembra`], 2: ["neutral", T`Sin sexo`] };   // como en la ficha del juego (15 gatos comprobados)
const sexo = m => SEXO[m.sx] ? `<img class="sx" src="img/casa/${SEXO[m.sx][0]}.png" alt="${SEXO[m.sx][1]}">` : "";
const mini = m => gatoHtml(m.g, m.cl, 104, 96, .64, "data-busto") || `<span class="sincara"></span>`;
const valsDe = m => (FIL.base && m.base ? m.base : m.st) || [0, 0, 0, 0, 0, 0, 0];
const scoreCombo = m => { const v = valsDe(m); return FIL.stats.reduce((acc, k) => acc + (v[CLAVE_ST.indexOf(k)] || 0), 0); };
const iconoSt = (m, top, marcas, usarBase = false) => (k, j) => {
  const v = (usarBase && m.base ? m.base : m.st) || [0, 0, 0, 0, 0, 0, 0];
  const les = !usarBase && m.les && m.les[1] && m.les[1][j] < 0;
  const sel = Array.isArray(marcas) ? marcas.includes(k) : marcas === k;
  return `<span class="${[top && top[j] === v[j] ? "top" : "", sel ? "marca" : "", les ? "les" : ""].join(" ").trim()}"><img src="img/st-${k}.png" alt="${esc(stNombre(k))}">${v[j]}</span>`;
};
const ICO_EDIT = `<svg class="ic-edit" viewBox="0 0 24 24" aria-hidden="true"><path d="M4 20h4.2L19.4 8.8l-4.2-4.2L4 15.8V20zM13.6 6.2l4.2 4.2"/></svg>`;
// en casa: cada gato en su balda con tag de habitación (o En la caja) arriba, suma multi-stat, mutaciones y datos de cría
function balda(m, i, top, ss, enCajaFlag = false) {
  const habRef = m.fuera ? "__OUTSIDE__" : m.habKey;
  const et = habRef ? etiquetaSala(habRef, ss) : null;
  const sub = [m.g && m.g.cl === "Colorless" ? "" : m.cl.nombre, m.nv > 1 ? T`Nv. ${m.nv}` : "", m.gatito ? T`Gatito` : m.ultra ? T`Jubiladísimo` : m.jub ? T`Jubilado` : ""].filter(Boolean).join(" · ");
  const bSum = m.base ? suma(m.base) : 0;
  const tags = [];
  if (FIL.stats.length >= 2) tags.push(`<span class="btag oro">Σ ${scoreCombo(m)}</span>`);
  else if (FIL.ord === "cria" || FIL.base) { if (bSum > 0) tags.push(`<span class="btag${FIL.ord === "cria" ? " oro" : ""}">${T`Base ${bSum}`}</span>`); }
  if (m.mutPos > 0) tags.push(`<span class="btag mut${FIL.stats.length === 0 && FIL.ord === "mut" ? " oro" : ""}"><img src="img/casa/evolution.png" alt="">+${m.mutPos}</span>`);
  if (m.mutDef > 0) tags.push(`<span class="btag def">!${m.mutDef}</span>`);
  if (m.endoN >= 2 && ENDO[m.endoN]) tags.push(`<span class="btag mal">${esc(ENDO[m.endoN])}</span>`);
  const salaChip = enCajaFlag
    ? `<span class="sala-tag encaja"><b>${T`En la caja`}</b></span>`
    : et ? `<span class="sala-tag${m.fuera ? " fuera" : ""}"${et.color ? ` style="--rc:${et.color}"` : ""}><b>${esc(et.base)}</b>${et.extra ? `<em>${esc(et.extra)}</em>` : ""}</span>` : "";
  const movCls = modoMover && casaViva && m.k && !m.muerto ? " movible" : "";
  const subFinal = sub || (bSum > 0 ? T`Base ${bSum}` : m.cl.nombre);
  return `<button class="balda${m.ultra || m.muerto ? " gastado" : ""}${enCajaFlag ? " en-caja" : ""}${movCls}" data-i="${i}" aria-label="${esc(m.nombre)}, ${esc(enCajaFlag ? T`En la caja` : (et ? et.base : subFinal))}">${gatoHtml(m.g, null, 224, 184, .94, `data-pose="${postura(m)}"`)}
    ${salaChip}
    ${tags.length ? `<span class="cria-tags">${tags.join("")}</span>` : ""}
    <span class="sts">${CLAVE_ST.map(iconoSt(m, top, FIL.stats, FIL.base)).join("")}</span>${chapa(m.cl)}<span class="nm"><b>${sexo(m)}${esc(m.nombre)}</b><small>${esc(subFinal)}</small></span></button>`;
}
// de aventura: un cartel del color de su clase
function cartelGato(m, i, n, alto, top) {
  const iconos = m.cartas.filter(c => c.ic).slice(0, 6).map(c => `<img src="${c.ic}" alt="">`).join(""), objs = m.objs.filter(o => o.ic).map(o => `<img class="o" src="${o.ic}" alt="">`).join("");
  const e = Math.min(1.45, alto / 205);
  return `<button class="tira-gato${m.caido || m.muerto ? " caido" : ""}${m.muerto ? " muerto" : ""}${/--sobre: ?#000/.test(estilo(m.cl)) ? " claro" : ""}" data-i="${i}" style="${estilo(m.cl)};--sx:0;top:${i * (alto + 8)}px;height:${alto}px" aria-label="${esc(m.nombre)}, ${esc(m.cl.nombre)}">${base(1216, alto, i + 21)}
    ${gatoHtml(m.g, null, 320, Math.round(alto - 14), e.toFixed(2), `data-pose="${m.caido || m.muerto ? "dead" : m.vida && m.vida[0] <= m.vida[1] * .3 ? "scaredIdle" : ["standingIdle", "sittingIdle", "standingIdle", "proudIdle"][i % 4]}"`)}${chapa(m.cl)}
    <span class="cuerpo"><span class="lin"><b>${sexo(m)}${esc(m.nombre)}</b><small>${esc([m.cl.nombre, m.nv > 1 ? T`Nv. ${m.nv}` : "", m.les ? T`lesionado` : ""].filter(Boolean).join(" · "))}</small>
      ${m.vida ? `<span class="barra${m.vida[0] / Math.max(1, m.vida[1]) <= .25 ? " critica" : ""}"><i style="transform:scaleX(${Math.max(0, Math.min(1, m.vida[0] / Math.max(1, m.vida[1])))})"></i><span>${m.muerto ? T`Ha muerto` : m.caido ? T`Ha caído` : `${Math.max(0, m.vida[0])}/${m.vida[1]}`}</span></span>` : ""}</span>
    <span class="sts">${CLAVE_ST.map(iconoSt(m, top)).join("")}</span><span class="lleva">${iconos}${m.pasivas.length ? `<i></i>${m.pasivas.map(casillaPas).join("")}` : ""}${objs ? `<i></i>${objs}` : ""}${!iconos && !objs && !m.pasivas.length ? `<em>${T`Sin cartas aprendidas`}</em>` : ""}</span></span></button>`;
}
// lo mejor de cada característica en un grupo, solo si destaca (como mucho 2 empatados; si no, el dorado no dice nada)
const mejores = (ms, usarBase = false) => ms.length > 1 ? CLAVE_ST.map((k, j) => { const vs = ms.map(m => ((usarBase && m.base ? m.base : m.st) || [])[j] || 0); const mx = Math.max(...vs);
  return vs.filter(v => v === mx).length <= 2 ? mx : null; }) : null;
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
    .filter(o => o.k !== m.k && !o.gatito && !o.muerto && (m.sx === 2 || o.sx === 2 || m.sx !== o.sx))
    .map(o => { const f = kin(m.k, o.k), mx = CLAVE_ST.map((k, j) => Math.max(m.base[j], o.base[j]));
      return { o, f, n: nivelEndo(f), mx, pot: suma(mx) }; })
    .sort((a, b) => (b.pot - 6 * Math.max(0, b.n - 1)) - (a.pot - 6 * Math.max(0, a.n - 1)) || a.f - b.f).slice(0, 3);
}
function htmlFamilia(m) {
  if (!partida || !partida.ped || m.k == null) return "";
  const p = partida.ped[m.k];
  const padre = k => esc(nombreDe(k) || T`un gato que ya no está`);
  const padres = !p || (p[0] < 0 && p[1] < 0) ? T`Llegó de fuera: sus padres no son de tu casa` : m.sx === 1 ? T`Hija de ${padre(p[0])} y ${padre(p[1])}` : m.sx === 0 ? T`Hijo de ${padre(p[0])} y ${padre(p[1])}` : T`Cría de ${padre(p[0])} y ${padre(p[1])}`;
  const n = p ? nivelEndo(p[2]) : 0, ps = m.gatito || m.muerto ? [] : parejas(m);
  return `<h3>${T`Familia`}</h3><div class="fam"><span>${padres}</span><span class="endo e${n}">${esc(ENDO[n] || "")}</span></div>
    ${ps.length ? `<h3>${T`Mejores parejas en casa`}</h3>
    <div class="parejas">${ps.map(x => `<div class="pareja">${mini(x.o)}
      <div class="pq"><b>${sexo(x.o)}${esc(x.o.nombre)}</b><span class="endo e${x.n}">${esc(ENDO[x.n] || "")}</span></div>
      <div class="pmx">${CLAVE_ST.map((k, j) => `<span${x.mx[j] > m.base[j] ? ' class="sube"' : ""}><img src="img/st-${k}.png" alt="">${x.mx[j]}</span>`).join("")}</div></div>`).join("")}</div>
    <div class="nota-c">${T`Cada gatito saca cada característica de uno de los dos padres: estos números son lo máximo que puede sacar (con más Estimulación en casa, más fácil). En verde, lo que mejora a ${esc(m.nombre)}.`}</div>` : ""}`;
}

// ----- la casa: lo que dan los muebles de cada habitación -----
// Comprobado con los carteles del juego: cada habitación tiene su comodidad, estimulación, salud y mutación; la
// comodidad baja 1 por cada gato a partir del 5.º; el atractivo es de toda la casa (la suma de todos los muebles).
const CASA_IC = k => `<img class="ci" src="img/casa/${k}.png" alt="">`;
const POR_SALA = [0, 1, 4, 3];   // índices de CASA en el orden del cartel del juego
const EFECTO = ["Comfort", "Stimulation", "Appeal", "Evolution", "Health"];   // como los llama el juego, en el orden de CASA
function salasReales() {
  if (!casaViva || !reales || !reales.s.length) return null;
  return reales.s.map(s => ({ hab: s.hab, v: EFECTO.map((k, i) => i ? Math.trunc(s.e[k] || 0) : s.c), muebles: Math.trunc(s.e.Comfort || 0), gatos: s.n, g: Array.isArray(s.g) ? s.g : null })).sort((a, b) => b.gatos - a.gatos);
}
function salas() {
  const deVerdad = salasReales(); if (deVerdad) return deVerdad;
  if (!partida || !partida.mue) return [];
  const por = {};
  for (const [mu, hab] of partida.mue) {
    if (!hab) continue;   // guardado, sin colocar
    const s = por[hab] || (por[hab] = { hab, v: [0, 0, 0, 0, 0], n: 0, gatos: 0, g: null });
    const e = MUE[mu]; if (e) e.forEach((x, i) => s.v[i] += x); s.n++;
  }
  for (const g of partida.casa || []) if (por[g.hab]) por[g.hab].gatos++;
  const ss = Object.values(por).sort((a, b) => b.gatos - a.gatos || b.n - a.n);
  ss.forEach(s => { s.muebles = s.v[0]; s.v[0] -= Math.max(0, s.gatos - 4); });
  return ss;
}
const atractivo = ss => suma(ss.map(s => s.v[2]));
function leerSalas() {
  const ss = salas(), nom = s => { const et = etiquetaSala(s.hab, ss); return esc(et.extra ? `${et.base} (${et.extra})` : et.base); };
  const fila = i => i === 2 ? `<em>${T`Toda la casa`} <b>${atractivo(ss)}</b></em>`
    : ss.map(s => `<em>${nom(s)} <b>${s.v[i]}</b>${i === 0 && s.gatos > 4 ? ` <small>${T`(${s.muebles} de muebles − ${s.gatos - 4} por gatos de más)`}</small>` : ""}</em>`).join("");
  abrirHoja({ nombre: T`Tu casa`, completa: true, sub: T`Los números de los carteles del juego · toca para cerrar`,
    html: `<div class="casa-ex">${[0, 1, 2, 4, 3].map(i => `<div class="cx"><span class="cxi">${CASA_IC(CASA[i][0])}</span><div><b>${esc(CASA[i][1])}</b><span>${esc(CASA[i][2])}</span>
      <div class="cxs">${fila(i)}</div></div></div>`).join("")}</div>
      <div class="nota-c">${T`Cada habitación cuenta por separado, salvo el atractivo, que es de toda la casa. La comodidad baja 1 por cada gato a partir del quinto en la misma habitación: repartirlos ayuda. La caca resta comodidad y salud.`}</div>` });
}

// ----- orden multi-stat / mutaciones y filtros avanzados de casa (se recuerdan) -----
const FIL_DEF = () => ({
  stats: [], ord: "total", dir: -1, base: false, cat: "todos", cl: "",
  salas: [], rtags: [], sexos: [], mutModo: "", noTrast: false, noEndo: false, noLes: false,
  minBase: 0, minMut: 0, muts: [], pases: [], matchAll: true, q: ""
});
const FIL = (() => {
  const d = FIL_DEF();
  try {
    const saved = JSON.parse(localStorage.getItem("mewFiltros") || "null");
    if (saved && typeof saved === "object") {
      Object.assign(d, saved);
    } else {
      const old = JSON.parse(localStorage.getItem("mewOrden") || "null");
      if (old) {
        if (CLAVE_ST.includes(old.k)) d.stats = [old.k];
        else if (["total", "cria", "edad", "mut"].includes(old.k)) d.ord = old.k;
        if (old.cl) d.cl = old.cl;
      }
    }
  } catch (e) {}
  d.stats = (Array.isArray(d.stats) ? d.stats : []).filter(k => CLAVE_ST.includes(k));
  d.salas = Array.isArray(d.salas) ? d.salas : [];
  d.rtags = (Array.isArray(d.rtags) ? d.rtags : []).filter(id => ROOM_TAG_MAP[id]);
  d.sexos = (Array.isArray(d.sexos) ? d.sexos : []).filter(x => x === 0 || x === 1 || x === 2);
  d.muts = Array.isArray(d.muts) ? d.muts : [];
  d.pases = Array.isArray(d.pases) ? d.pases : [];
  d.dir = d.dir === 1 ? 1 : -1;
  return d;
})();
const guardarFil = () => { try { localStorage.setItem("mewFiltros", JSON.stringify(FIL)); } catch (e) { } };
function limpiarFiltrosAvanzados() {
  FIL.cat = "todos"; FIL.cl = ""; FIL.salas = []; FIL.rtags = []; FIL.sexos = [];
  FIL.mutModo = ""; FIL.noTrast = false; FIL.noEndo = false; FIL.noLes = false;
  FIL.minBase = 0; FIL.minMut = 0; FIL.muts = []; FIL.pases = []; FIL.matchAll = true; FIL.q = "";
  guardarFil();
}
function cuentaFiltrosAvanzados() {
  return (FIL.cl ? 1 : 0) + FIL.salas.length + FIL.rtags.length + FIL.sexos.length
    + (FIL.mutModo ? 1 : 0) + (FIL.noTrast ? 1 : 0) + (FIL.noEndo ? 1 : 0) + (FIL.noLes ? 1 : 0)
    + (FIL.minBase > 0 ? 1 : 0) + (FIL.minMut > 0 ? 1 : 0) + FIL.muts.length + FIL.pases.length
    + (FIL.q.trim() ? 1 : 0) + (FIL.cat === "vagabundos" || FIL.cat === "muertos" ? 1 : 0);
}
function puntCria(m) {
  const b = m.base || m.st;
  if (!b) return 0;
  return suma(b) + (m.mutPos || 0) * 2 - (m.mutDef || 0) * 3 - 5 * Math.max(0, (m.endoN || 0) - 1) - (m.gatito ? 20 : 0) - (m.muerto ? 100 : 0);
}
function claveOrden(m) {
  if (FIL.stats.length) return scoreCombo(m);
  if (FIL.ord === "mut") return m.mutPos || 0;
  if (FIL.ord === "cria") return puntCria(m);
  if (FIL.ord === "edad") return m.nac || 0;
  return suma(valsDe(m));
}
function ordenar(ms) {
  const d = -FIL.dir; // +1 = mayor a menor (default), -1 = menor a mayor
  return ms.sort((a, b) => {
    const pa = claveOrden(a), pb = claveOrden(b);
    if (pb !== pa) return (pb - pa) * d;
    if (!FIL.stats.length && FIL.ord === "mut" && (a.mutDef || 0) !== (b.mutDef || 0)) return ((a.mutDef || 0) - (b.mutDef || 0)) * d;
    const ta = suma(valsDe(a)), tb = suma(valsDe(b));
    if (tb !== ta) return (tb - ta) * d;
    return (b.mutPos || 0) - (a.mutPos || 0);
  });
}
function filtrarCasa(todosCasa, dentro, ss) {
  const q = normTxt(FIL.q.trim());
  return todosCasa.filter(m => {
    const enC = dentro(m);
    if (FIL.cat === "aventura" && (m.muerto || m.jub || m.ultra || m.gatito)) return false;
    if (FIL.cat === "gatitos" && (m.muerto || !m.gatito || m.jub || m.ultra)) return false;
    if (FIL.cat === "jubilados" && (m.muerto || (!m.jub && !m.ultra))) return false;
    if (FIL.cat === "vagabundos" && (m.muerto || !m.fuera || enC)) return false;
    if (FIL.cat === "muertos" && !m.muerto) return false;
    if (FIL.cl && (!m.g || m.g.cl !== FIL.cl)) return false;
    if (FIL.salas.length) {
      const okSala = FIL.salas.some(h => h === "__OUTSIDE__" ? (!m.muerto && m.fuera && !enC) : (m.habKey === h && !enC));
      if (!okSala) return false;
    }
    if (FIL.rtags.length) {
      if (enC) return false;
      const habRef = m.fuera ? "__OUTSIDE__" : m.habKey;
      const rt = tagsDeSala(habRef).tags;
      if (!FIL.rtags.some(id => rt.includes(id))) return false;
    }
    if (FIL.sexos.length && !FIL.sexos.includes(m.sx)) return false;
    if (FIL.mutModo === "con_pos" && !(m.mutPos > 0)) return false;
    if (FIL.mutModo === "sin_def" && m.mutDef > 0) return false;
    if (FIL.mutModo === "con_def" && !(m.mutDef > 0)) return false;
    if (FIL.mutModo === "sin_mut" && (m.mutPos > 0 || m.mutDef > 0)) return false;
    if (FIL.noTrast && m.pasivas.some(p => p.mal)) return false;
    if (FIL.noEndo && m.endoN >= 2) return false;
    if (FIL.noLes && m.les) return false;
    if (FIL.minBase > 0 && suma(m.base || m.st || []) < FIL.minBase) return false;
    if (FIL.minMut > 0 && (m.mutPos || 0) < FIL.minMut) return false;
    if (FIL.muts.length || FIL.pases.length) {
      const mSet = new Set(m.muts.map(x => x.id));
      const pSet = new Set(m.pasivas.map(x => x.id));
      const reqs = [...FIL.muts.map(id => mSet.has(id)), ...FIL.pases.map(id => pSet.has(id))];
      if (FIL.matchAll ? reqs.some(ok => !ok) : !reqs.some(Boolean)) return false;
    }
    if (q) {
      const habRef = m.fuera ? "__OUTSIDE__" : m.habKey;
      const et = habRef ? etiquetaSala(habRef, ss) : null;
      const txt = normTxt([m.nombre, m.cl.nombre, et ? et.base : "", et ? et.nota : "", ...(et ? et.objs.map(o => o.n) : []),
        ...m.pasivas.map(p => p.nombre)].join(" "));
      if (!txt.includes(q) && !m.muts.some(x => x.search.includes(q))) return false;
    }
    return true;
  });
}
let menuRapido = null; // null | "orden" | "filtros"
const CAT_LABEL = () => ({
  todos: T`Todos`,
  aventura: T`Aventura`,
  gatitos: T`Gatitos`,
  jubilados: T`Jubilados`,
  vagabundos: T`Vagabundos`,
  muertos: T`Muertos`,
});
function resumenOrdenHtml() {
  const flecha = FIL.dir === -1 ? "↓" : "↑";
  const baseTag = FIL.base ? ` <em>${T`Base`}</em>` : "";
  if (FIL.stats.length) {
    const ics = FIL.stats.slice(0, 3).map(k => `<img src="img/st-${k}.png" alt="">`).join("");
    const mas = FIL.stats.length > 3 ? `<em>+${FIL.stats.length - 3}</em>` : "";
    return `<span class="qb-ics">${ics}</span>${mas}<span>${flecha}</span>${baseTag}`;
  }
  if (FIL.ord === "mut") return `<span class="qb-ics"><img src="img/casa/evolution.png" alt=""></span><span>${T`Mut.`} ${flecha}</span>`;
  if (FIL.ord === "cria") return `<span class="qb-ics"><img src="img/casa/heart.png" alt=""></span><span>${T`Cría`} ${flecha}</span>`;
  if (FIL.ord === "edad") return `<span>${T`Jóvenes`} ${flecha}</span>`;
  return `<span>Σ ${flecha}</span>${baseTag}`;
}
function resumenOrdenTexto() {
  const flecha = FIL.dir === -1 ? "↓" : "↑";
  if (FIL.stats.length) return `${FIL.stats.map(k => stNombre(k)).join(" + ")} ${flecha}`;
  if (FIL.ord === "mut") return `${T`Mutaciones`} ${flecha}`;
  if (FIL.ord === "cria") return `${T`Cría`} ${flecha}`;
  if (FIL.ord === "edad") return `${T`Jóvenes`} ${flecha}`;
  return `${T`Total Σ`} ${flecha}`;
}
function htmlHerramientas(todosCasa) {
  const nAv = todosCasa.filter(m => !m.muerto && !m.jub && !m.ultra && !m.gatito).length;
  const nTod = todosCasa.filter(m => !m.muerto).length;
  const nf = cuentaFiltrosAvanzados();
  const ordActivo = FIL.stats.length > 0 || FIL.ord !== "total" || FIL.dir !== -1 || FIL.base;
  const catExtra = FIL.cat !== "todos" && FIL.cat !== "aventura";
  const filtroLbl = catExtra ? (CAT_LABEL()[FIL.cat] || T`Filtros`) : T`Filtros`;
  const hayFiltros = nf > 0 || catExtra;
  return `<div class="barra-rapida">
    <button class="qb-btn" data-cat="todos" aria-pressed="${FIL.cat === "todos"}"><span>${T`Todos`}</span><em>${nTod}</em></button>
    <button class="qb-btn" data-cat="aventura" aria-pressed="${FIL.cat === "aventura"}"><span>${T`Aventura`}</span><em>${nAv}</em></button>
    <button class="qb-btn${menuRapido === "orden" ? " abierto" : (ordActivo ? " on" : "")}" id="bMenuOrden">${resumenOrdenHtml()}<span class="qb-arr">▾</span></button>
    <button class="qb-btn${menuRapido === "filtros" ? " abierto" : (hayFiltros ? " on" : "")}" id="bMenuFiltros"><span>${esc(filtroLbl)}</span>${nf ? `<b>${nf}</b>` : ""}<span class="qb-arr">▾</span></button>
    ${hayFiltros ? `<button class="qb-btn clr-btn" id="bLimpiarRapido" aria-label="${T`Limpiar filtros`}">×</button>` : ""}
  </div>`;
}
function htmlMenuRapido(todosCasa, nResult) {
  if (!menuRapido) return "";
  if (menuRapido === "orden") {
    return `<div class="qtray-wrap" id="qtrayWrap">
      <div class="qtray" role="dialog" aria-label="${T`Ordenar la lista`}">
        <div class="qt-hdr"><b>${T`Ordenar gatos`}</b><span>${esc(resumenOrdenTexto())}</span></div>
        <div class="qt-grid4">
          <button class="qt-tile" data-qt-o="total" aria-pressed="${FIL.stats.length === 0 && FIL.ord === "total"}"><span>Σ ${T`Total`}</span></button>
          <button class="qt-tile" data-qt-o="mut" aria-pressed="${FIL.stats.length === 0 && FIL.ord === "mut"}"><img src="img/casa/evolution.png" alt=""><span>${T`Mut.`}</span></button>
          <button class="qt-tile" data-qt-o="cria" aria-pressed="${FIL.stats.length === 0 && FIL.ord === "cria"}"><img src="img/casa/heart.png" alt=""><span>${T`Cría`}</span></button>
          <button class="qt-tile" data-qt-o="edad" aria-pressed="${FIL.stats.length === 0 && FIL.ord === "edad"}"><span>${T`Jóvenes`}</span></button>
        </div>
        <div class="qt-sub">${T`Combina atributos (toca varios para sumarlos)`}</div>
        <div class="qt-grid4">
          ${CLAVE_ST.map(k => `<button class="qt-tile oro" data-qt-st="${k}" aria-pressed="${FIL.stats.includes(k)}"><img src="img/st-${k}.png" alt=""><span>${esc(stNombre(k))}</span></button>`).join("")}
          <button class="qt-tile dir-tile${FIL.dir === 1 ? " asc" : ""}" id="qtDir"><span>${FIL.dir === -1 ? T`↓ Mayor` : T`↑ Menor`}</span></button>
        </div>
        <div class="qt-pie">
          <button class="qt-tile oro${FIL.base ? " on" : ""}" id="qtBase" aria-pressed="${FIL.base}"><span>${FIL.base ? T`Stats: Base` : T`Stats: Real`}</span></button>
          <button class="qt-tile pri" id="qtListo"><span>${T`Listo`}</span></button>
        </div>
      </div>
    </div>`;
  }
  const nTod = todosCasa.filter(m => !m.muerto).length;
  const nAv = todosCasa.filter(m => !m.muerto && !m.jub && !m.ultra && !m.gatito).length;
  const nGat = todosCasa.filter(m => !m.muerto && m.gatito && !m.jub && !m.ultra).length;
  const nJub = todosCasa.filter(m => !m.muerto && (m.jub || m.ultra)).length;
  const nVag = todosCasa.filter(m => !m.muerto && m.fuera).length;
  const nf = cuentaFiltrosAvanzados();
  const hayFiltros = nf > 0 || FIL.cat !== "todos";
  return `<div class="qtray-wrap" id="qtrayWrap">
    <div class="qtray" role="dialog" aria-label="${T`Filtros rápidos`}">
      <div class="qt-hdr"><b>${T`Filtros rápidos`}</b><span>${nResult === 1 ? T`1 gato` : T`${nResult} gatos`}</span></div>
      <div class="qt-cats">
        <button class="qt-tile cat-tile" data-qt-cat="todos" aria-pressed="${FIL.cat === "todos"}"><span>${T`Todos`}</span><em>${nTod}</em></button>
        <button class="qt-tile cat-tile" data-qt-cat="aventura" aria-pressed="${FIL.cat === "aventura"}"><span>${T`Aventura`}</span><em>${nAv}</em></button>
        <button class="qt-tile cat-tile" data-qt-cat="gatitos" aria-pressed="${FIL.cat === "gatitos"}"><span>${T`Gatitos`}</span><em>${nGat}</em></button>
        <button class="qt-tile cat-tile" data-qt-cat="jubilados" aria-pressed="${FIL.cat === "jubilados"}"><span>${T`Jubilados`}</span><em>${nJub}</em></button>
        ${nVag ? `<button class="qt-tile cat-tile" data-qt-cat="vagabundos" aria-pressed="${FIL.cat === "vagabundos"}"><span>${T`Vagabundos`}</span><em>${nVag}</em></button>` : ""}
      </div>
      <div class="qt-sub">${T`Atajos de cría`}</div>
      <div class="qt-grid2">
        <button class="qt-tile oro" data-qt-preset="con_pos" aria-pressed="${FIL.mutModo === "con_pos"}"><img src="img/casa/evolution.png" alt=""><span>${T`Con mutaciones +`}</span></button>
        <button class="qt-tile oro" data-qt-preset="sin_def" aria-pressed="${FIL.mutModo === "sin_def"}"><span>${T`Sin defectos`}</span></button>
        <button class="qt-tile oro" data-qt-preset="noEndo" aria-pressed="${FIL.noEndo}"><img src="img/casa/heart.png" alt=""><span>${T`Sin endogamia`}</span></button>
        <button class="qt-tile oro" data-qt-preset="noTrast" aria-pressed="${FIL.noTrast}"><span>${T`Sin trastornos`}</span></button>
      </div>
      <div class="qt-pie">
        <button class="qt-tile adv" id="qtAvanzado"><span>${T`Cuaderno avanzado…`}</span></button>
        ${hayFiltros ? `<button class="qt-tile clr" id="qtLimpiar"><span>${T`Limpiar`}</span></button>` : ""}
        <button class="qt-tile pri" id="qtListo"><span>${nResult === 1 ? T`Ver 1 gato` : T`Ver ${nResult} gatos`}</span></button>
      </div>
    </div>
  </div>`;
}
function htmlCintaFiltros(ss, nResult) {
  const chips = [];
  if (FIL.stats.length >= 2) chips.push(`<button class="fchip oro" data-rm="stats">${T`Suma:`} ${FIL.stats.map(k => esc(stNombre(k))).join(" + ")} <i>×</i></button>`);
  FIL.salas.forEach(h => chips.push(`<button class="fchip" data-rm="sala:${esc(h)}">${esc(nombreSala(h, ss))} <i>×</i></button>`));
  FIL.rtags.forEach(id => { const t = ROOM_TAG_MAP[id]; if (t) chips.push(`<button class="fchip" style="--tc:${t.col}" data-rm="rtag:${id}">${esc(t.n)} <i>×</i></button>`); });
  if (FIL.cl && CLASES[FIL.cl]) chips.push(`<button class="fchip" data-rm="cl">${esc(claseDe(FIL.cl).nombre)} <i>×</i></button>`);
  FIL.sexos.forEach(s => { if (SEXO[s]) chips.push(`<button class="fchip" data-rm="sexo:${s}">${esc(SEXO[s][1])} <i>×</i></button>`); });
  if (FIL.mutModo) {
    const lbl = { con_pos: T`Con mutaciones +`, sin_def: T`Sin defectos`, con_def: T`Solo defectos`, sin_mut: T`Sin mutaciones` }[FIL.mutModo];
    chips.push(`<button class="fchip" data-rm="mutModo">${lbl} <i>×</i></button>`);
  }
  if (FIL.noTrast) chips.push(`<button class="fchip" data-rm="noTrast">${T`Sin trastornos`} <i>×</i></button>`);
  if (FIL.noEndo) chips.push(`<button class="fchip" data-rm="noEndo">${T`Sin endogamia`} <i>×</i></button>`);
  if (FIL.noLes) chips.push(`<button class="fchip" data-rm="noLes">${T`Sin lesiones`} <i>×</i></button>`);
  if (FIL.minBase > 0) chips.push(`<button class="fchip" data-rm="minBase">${T`Base ≥ ${FIL.minBase}`} <i>×</i></button>`);
  if (FIL.minMut > 0) chips.push(`<button class="fchip" data-rm="minMut">${T`Mut. ≥ ${FIL.minMut}`} <i>×</i></button>`);
  if (FIL.cat === "gatitos") chips.push(`<button class="fchip" data-rm="cat">${T`Gatitos`} <i>×</i></button>`);
  if (FIL.cat === "jubilados") chips.push(`<button class="fchip" data-rm="cat">${T`Jubilados`} <i>×</i></button>`);
  if (FIL.cat === "vagabundos") chips.push(`<button class="fchip" data-rm="cat">${T`Vagabundos`} <i>×</i></button>`);
  if (FIL.cat === "muertos") chips.push(`<button class="fchip" data-rm="cat">${T`Muertos`} <i>×</i></button>`);
  FIL.muts.forEach(id => {
    const [part] = id.split(":");
    const m0 = MUTS[id];
    const lbl = (PART_NOM[part] || part) + ": " + (m0 && m0[0] ? sinHuecos(m0[0]).replace(/\[\/?[a-z]:?[^\]]*\]/g, "").slice(0, 22) : id.split(":")[1]);
    chips.push(`<button class="fchip${m0 && m0[2] ? " lav" : ""}" data-rm="mut:${esc(id)}">${esc(lbl)} <i>×</i></button>`);
  });
  FIL.pases.forEach(id => {
    const d = PAS[id];
    chips.push(`<button class="fchip${d && d[2] === "Disorder" ? " lav" : ""}" data-rm="pas:${esc(id)}">${esc(d ? d[0] : id)} <i>×</i></button>`);
  });
  if (FIL.q.trim()) chips.push(`<button class="fchip" data-rm="q">«${esc(FIL.q.trim())}» <i>×</i></button>`);
  if (!chips.length) return "";
  return `<div class="cinta-filtros"><div class="cf-chips">${chips.join("")}</div><span class="cf-n">${nResult === 1 ? T`1 gato` : T`${nResult} gatos`}</span></div>`;
}
function abrirFiltros(todosCasa, ss, dentro) {
  // Recolectar mutaciones, defectos, pasivas y clases reales presentes en la casa del jugador
  const mutIdx = new Map(), pasIdx = new Map(), clsIdx = {};
  for (const m of todosCasa) {
    if (m.g && m.g.cl) clsIdx[m.g.cl] = (clsIdx[m.g.cl] || 0) + 1;
    const seenM = new Set();
    for (const x of m.muts) {
      if (seenM.has(x.id)) continue; seenM.add(x.id);
      const cur = mutIdx.get(x.id);
      if (cur) cur.n++; else mutIdx.set(x.id, { ...x, n: 1 });
    }
    const seenP = new Set();
    for (const p of m.pasivas) {
      if (seenP.has(p.id)) continue; seenP.add(p.id);
      const cur = pasIdx.get(p.id);
      if (cur) cur.n++; else pasIdx.set(p.id, { ...p, n: 1, search: normTxt(`${p.nombre} ${p.desc}`) });
    }
  }
  const mutList = [...mutIdx.values()].sort((a, b) => Number(a.defect) - Number(b.defect) || b.n - a.n || a.corta.localeCompare(b.corta));
  const pasList = [...pasIdx.values()].sort((a, b) => Number(a.mal) - Number(b.mal) || b.n - a.n || a.nombre.localeCompare(b.nombre));
  const clsList = Object.keys(clsIdx).sort((a, b) => clsIdx[b] - clsIdx[a]);
  const usedRTags = ROOM_TAGS.filter(t => ss.some(s => tagsDeSala(s.hab).tags.includes(t.id)) || tagsDeSala("__OUTSIDE__").tags.includes(t.id));
  const fueraN = todosCasa.filter(m => !m.muerto && m.fuera && !dentro(m)).length;

  const cuerpoDinamico = () => {
    const q = normTxt(FIL.q.trim());
    const mFil = q ? mutList.filter(x => x.search.includes(q) || FIL.muts.includes(x.id)) : mutList;
    const pFil = q ? pasList.filter(x => x.search.includes(q) || FIL.pases.includes(x.id)) : pasList;
    const matchCount = filtrarCasa(todosCasa, dentro, ss).length;
    const btnVer = $("#afVer");
    if (btnVer) btnVer.textContent = matchCount === 1 ? T`Ver 1 gato` : T`Ver ${matchCount} gatos`;
    const mBox = $("#afMutBox");
    if (mBox) {
      mBox.innerHTML = mFil.length
        ? mFil.map(x => `<button class="af-tag${x.defect ? " def" : ""}${FIL.muts.includes(x.id) ? " on" : ""}" data-af="mut:${esc(x.id)}"><b>${esc(x.partNom)}</b> <span>${esc(x.corta)}</span> <em>${x.n}</em></button>`).join("")
        : `<span class="af-vacio">${T`Sin coincidencias en tus gatos`}</span>`;
    }
    const pBox = $("#afPasBox");
    if (pBox) {
      pBox.innerHTML = pFil.length
        ? pFil.map(p => `<button class="af-tag${p.mal ? " def" : ""}${FIL.pases.includes(p.id) ? " on" : ""}" data-af="pas:${esc(p.id)}">${p.ic ? `<img src="${p.ic}" alt="">` : ""}<span>${esc(p.nombre)}</span> <em>${p.n}</em></button>`).join("")
        : `<span class="af-vacio">${T`Sin coincidencias en tus gatos`}</span>`;
    }
    enlazarTags();
  };

  const renderCompleto = () => {
    const matchCount = filtrarCasa(todosCasa, dentro, ss).length;
    const salasOpts = [...ss.map(s => ({ hab: s.hab, n: todosCasa.filter(m => m.habKey === s.hab && !dentro(m)).length })),
      ...(fueraN > 0 ? [{ hab: "__OUTSIDE__", n: fueraN }] : [])];
    abrirHoja({
      nombre: T`Filtros avanzados`, completa: true, interactiva: true, pie: "",
      sub: T`Combina etiquetas, habitaciones, mutaciones y pasivas de tu casa`,
      html: `<div class="af-wrap">
        <div class="af-busq">
          <input class="rt-inp" id="afBusq" type="text" value="${esc(FIL.q)}" placeholder="${T`Buscar gato, mutación, pasiva o sala…`}">
          ${FIL.q ? `<button class="af-bx" id="afBusqX" aria-label="${T`Borrar búsqueda`}">×</button>` : ""}
        </div>

        <div class="af-sec">
          <div class="af-tit">${T`Estado y sexo`}</div>
          <div class="af-row">
            ${[["todos", T`Todos`], ["aventura", T`Aventura`], ["gatitos", T`Gatitos`], ["jubilados", T`Jubilados`], ["vagabundos", T`Vagabundos`], ["muertos", T`Muertos`]]
              .map(([k, l]) => `<button class="af-btn${FIL.cat === k ? " on" : ""}" data-af="cat:${k}">${l}</button>`).join("")}
          </div>
          <div class="af-row">
            ${[0, 1, 2].map(sx => `<button class="af-btn ic${FIL.sexos.includes(sx) ? " on" : ""}" data-af="sexo:${sx}"><img src="img/casa/${SEXO[sx][0]}.png" alt="">${SEXO[sx][1]}</button>`).join("")}
            <button class="af-btn${FIL.base ? " on" : ""}" data-af="toggle:base">${T`Usar stats base`}</button>
          </div>
        </div>

        ${salasOpts.length ? `<div class="af-sec">
          <div class="af-tit">${T`Habitaciones`}</div>
          <div class="af-row">
            ${salasOpts.map(s => { const et = etiquetaSala(s.hab, ss);
              return `<button class="af-btn${FIL.salas.includes(s.hab) ? " on" : ""}" data-af="sala:${esc(s.hab)}">${esc(et.base)}${et.extra ? ` · ${esc(et.extra)}` : ""} <em>${s.n}</em></button>`; }).join("")}
          </div>
          ${usedRTags.length ? `<div class="af-row">${usedRTags.map(t => `<button class="af-btn rtag${FIL.rtags.includes(t.id) ? " on" : ""}" style="--tc:${t.col}" data-af="rtag:${t.id}"><img src="${t.ic}" alt="">${esc(t.n)}</button>`).join("")}</div>` : ""}
        </div>` : ""}

        <div class="af-sec">
          <div class="af-tit">${T`Cría y salud`}</div>
          <div class="af-row">
            ${[["con_pos", T`Con mutaciones +`], ["sin_def", T`Sin defectos`], ["con_def", T`Solo defectos`], ["sin_mut", T`Sin mutaciones`]]
              .map(([k, l]) => `<button class="af-btn${k === "con_def" ? " def" : ""}${FIL.mutModo === k ? " on" : ""}" data-af="mutModo:${k}">${l}</button>`).join("")}
            <button class="af-btn${FIL.noTrast ? " on" : ""}" data-af="toggle:noTrast">${T`Sin trastornos`}</button>
            <button class="af-btn${FIL.noEndo ? " on" : ""}" data-af="toggle:noEndo">${T`Sin endogamia`}</button>
            <button class="af-btn${FIL.noLes ? " on" : ""}" data-af="toggle:noLes">${T`Sin lesiones`}</button>
          </div>
          <div class="af-steps">
            <div class="af-step"><span>${T`Base Σ mín.`}</span><button data-step="minBase:-5">−</button><b id="stMinBase">${FIL.minBase}</b><button data-step="minBase:5">+</button></div>
            <div class="af-step"><span>${T`Mutaciones + mín.`}</span><button data-step="minMut:-1">−</button><b id="stMinMut">${FIL.minMut}</b><button data-step="minMut:1">+</button></div>
          </div>
        </div>

        ${clsList.length ? `<div class="af-sec">
          <div class="af-tit">${T`Collar de clase`}</div>
          <div class="af-row">
            ${clsList.map(c => { const x = claseDe(c); return `<button class="af-btn cls${FIL.cl === c ? " on" : ""}" data-af="cl:${esc(c)}">${chapa(x)}<span>${esc(x.nombre)}</span> <em>${clsIdx[c]}</em></button>`; }).join("")}
          </div>
        </div>` : ""}

        <div class="af-sec">
          <div class="af-tit-row">
            <div class="af-tit">${T`Mutaciones y defectos en tu casa`} <em>(${mutList.length})</em></div>
            ${FIL.muts.length + FIL.pases.length >= 2 ? `<button class="af-modo" data-af="toggle:matchAll">${FIL.matchAll ? T`Coincidir: Todas` : T`Coincidir: Alguna`}</button>` : ""}
          </div>
          <div class="af-tags" id="afMutBox"></div>
        </div>

        <div class="af-sec">
          <div class="af-tit">${T`Pasivas y trastornos en tu casa`} <em>(${pasList.length})</em></div>
          <div class="af-tags" id="afPasBox"></div>
        </div>

        <div class="rt-acc af-pie">
          <button class="rt-btn sec" id="afLimpiar">${T`Limpiar todo`}</button>
          <button class="rt-btn pri" id="afVer">${matchCount === 1 ? T`Ver 1 gato` : T`Ver ${matchCount} gatos`}</button>
        </div>
      </div>`
    });
    const busq = $("#afBusq");
    if (busq) {
      busq.onclick = e => e.stopPropagation();
      busq.oninput = () => { FIL.q = busq.value; guardarFil(); cuerpoDinamico(); };
    }
    const bx = $("#afBusqX");
    if (bx) bx.onclick = e => { e.stopPropagation(); FIL.q = ""; guardarFil(); renderCompleto(); };
    $("#hDesc").querySelectorAll("[data-step]").forEach(b => b.onclick = e => {
      e.stopPropagation(); vibrar(8);
      const [k, d] = b.dataset.step.split(":");
      FIL[k] = Math.max(0, Math.min(k === "minBase" ? 90 : 12, (FIL[k] || 0) + parseInt(d, 10)));
      guardarFil();
      const out = $("#" + (k === "minBase" ? "stMinBase" : "stMinMut"));
      if (out) out.textContent = FIL[k];
      cuerpoDinamico();
    });
    $("#hDesc").querySelectorAll(".af-btn, .af-modo").forEach(b => b.onclick = e => {
      e.stopPropagation(); vibrar(8);
      aplicarAccionAf(b.dataset.af);
      renderCompleto();
    });
    $("#afLimpiar").onclick = e => { e.stopPropagation(); vibrar(10); limpiarFiltrosAvanzados(); renderCompleto(); };
    $("#afVer").onclick = e => { e.stopPropagation(); vibrar(12); listaScrollGuardado = 0; cerrar(); pintarFuera(); };
    cuerpoDinamico();
  };

  const aplicarAccionAf = act => {
    const idx = act.indexOf(":");
    const tipo = act.slice(0, idx), val = act.slice(idx + 1);
    const togArr = (arr, v) => { const i = arr.indexOf(v); if (i >= 0) arr.splice(i, 1); else arr.push(v); };
    if (tipo === "cat") FIL.cat = val;
    else if (tipo === "sexo") togArr(FIL.sexos, parseInt(val, 10));
    else if (tipo === "sala") togArr(FIL.salas, val);
    else if (tipo === "rtag") togArr(FIL.rtags, val);
    else if (tipo === "mutModo") FIL.mutModo = FIL.mutModo === val ? "" : val;
    else if (tipo === "cl") FIL.cl = FIL.cl === val ? "" : val;
    else if (tipo === "mut") togArr(FIL.muts, val);
    else if (tipo === "pas") togArr(FIL.pases, val);
    else if (tipo === "toggle") FIL[val] = !FIL[val];
    guardarFil();
  };
  const enlazarTags = () => {
    $("#hDesc").querySelectorAll(".af-tag").forEach(b => b.onclick = e => {
      e.stopPropagation(); vibrar(8);
      const antesModo = FIL.muts.length + FIL.pases.length >= 2;
      aplicarAccionAf(b.dataset.af);
      const despuesModo = FIL.muts.length + FIL.pases.length >= 2;
      if (antesModo !== despuesModo) renderCompleto();
      else { b.classList.toggle("on"); cuerpoDinamico(); }
    });
  };
  renderCompleto();
}

// ----- sugerir equipo: los 4 mejores que pueden salir, con clases distintas si se puede -----
function sugerir(todos) {
  const cand = todos.filter(m => !m.jub && !m.ultra && !m.gatito && !m.muerto).sort((a, b) => suma(b.st) - suma(a.st)).slice(0, 14);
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
  return best ? T`el mejor en ${stNombre(best[0]).toLowerCase()} (${best[1]})` : T`${suma(m.st)} en total`;
}
function abrirSugerencia(todos) {
  const eq = sugerir(todos);
  if (!eq || !eq.length) { aviso(T`Nadie puede salir`, T`No hay gatos libres para ir de aventura`, "caida"); return; }
  const ks = new Set(eq.map(m => String(m.k))), sobran = [...enCaja].filter(k => !ks.has(k)), faltan = eq.filter(m => !enCaja.has(String(m.k)));
  abrirHoja({ nombre: T`Equipo sugerido`, completa: true,
    sub: T`Los que más suman, con clases distintas si se puede y cubriendo todas las características`,
    html: `<div class="sug">${eq.map(m => `<div class="sg">${mini(m)}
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
// ----- la noche en casa: mientras arriba se cuenta lo que ha pasado, tus gatos duermen -----
const CAMAS = [[96, 486, 1.1], [466, 486, 1.1], [836, 486, 1.1], [-6, 716, 1.5], [404, 742, 1.6], [836, 716, 1.5]];   // x, y, tamaño: de atrás a delante
function pintarNoche(el) {
  if (el.classList.contains("dormidos")) return;
  if (el.classList.contains("titulo")) despedirTitulo(el);
  el.className = "capa equipo dormidos";
  const todos = partida.casa.filter(g => g.dib && !(g.mue > 0)), n = Math.min(6, todos.length), d = (+partida.p.current_day || 0) % Math.max(1, todos.length);
  const gatos = [...todos.slice(d), ...todos.slice(0, d)].slice(0, n), camas = CAMAS.slice(6 - n);
  el.innerHTML = `<svg class="cielo" viewBox="0 0 1240 1080" aria-hidden="true"><path d="M0 620 620 96 1240 620V1080H0Z" fill="#2a2638"/><path d="M-30 640 620 90 1270 640" fill="none" stroke="#000" stroke-width="54"/><path d="M-30 634 620 84 1270 634" fill="none" stroke="#4a4259" stroke-width="22"/>
      <circle cx="620" cy="368" r="128" fill="#14121f" stroke="#000" stroke-width="18"/><path d="M684 300a92 92 0 1 0 12 126 78 78 0 1 1-12-126Z" fill="#e7dfc4"/><path d="M620 240V496M492 368H748" stroke="#000" stroke-width="13"/><circle cx="620" cy="368" r="137" fill="none" stroke="#4a4259" stroke-width="10"/>
      ${[[90, 90], [214, 210], [330, 70], [1010, 88], [1130, 226], [900, 150]].map(([x, y], i) => `<path class="estrella" style="--i:${i}" d="M${x} ${y - 13}l4 9 9 4-9 4-4 9-4-9-9-4 9-4Z" fill="#e7dfc4"/>`).join("")}<path d="M0 668H1240V706H0Z" fill="#3a3347" stroke="#000" stroke-width="9"/><path d="M0 680H1240" stroke="#564c68" stroke-width="6"/><path d="M0 866H1240V1080H0Z" fill="#17141f"/><path d="M0 866H1240" stroke="#000" stroke-width="9"/></svg>`
    + gatos.map((g, i) => { const [x, y, s] = camas[i];
      return `<button class="cama" style="left:${x}px;top:${y}px;--i:${i}" aria-label="${esc(g.n)}">${gatoHtml(g, null, Math.round(270 * s), Math.round(190 * s), s, `data-pose="sleepingIdle" data-suelo="34"${i % 2 ? " data-izq" : ""}`)}<span class="zeta">z<i>z</i><u>z</u></span></button>`; }).join("");
  vestirGatos(el);
  el.querySelectorAll(".cama").forEach(b => b.onclick = () => { vibrar(12); const c = b.querySelector("canvas"); if (c) actuar(c, "layingToSitting,cleanSelf,sittingToLaying"); });
}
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
  const que = el.classList.contains("dormidos") ? "dormidos" : "titulo"; el.classList.remove(que);
  const v = document.createElement("div"); v.className = `capa equipo ${que} adios`; v.setAttribute("aria-hidden", "true");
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

// ----- Plano nativo de la casa (estilo Blueprint de Mewgenics, sin spoilers: solo las habitaciones desbloqueadas) -----
// Funciona en dos modos:
//   - m != null (Modo Mover): agarrando a m, cada habitación muestra vista previa de cría, comodidad y ocupación.
//   - m == null (Explorar mapa): plano interactivo; tocar una sala filtra la lista y ✎ edita sus etiquetas.
function construirFilasPlano(ss) {
  const attic = ss.find(s => s.hab === "Attic") || null;
  const cuerpo = ss.filter(s => s.hab !== "Attic");
  const conGeom = cuerpo.length > 0 && cuerpo.every(s => Array.isArray(s.g) && s.g.length === 4 && s.g[2] > 0 && s.g[3] > 0);
  const filas = [];
  if (conGeom) {
    let minX = Infinity, maxX = -Infinity;
    for (const s of cuerpo) { minX = Math.min(minX, s.g[0]); maxX = Math.max(maxX, s.g[0] + s.g[2]); }
    const spanX = Math.max(1, maxX - minX);
    const grupos = [];
    for (const s of cuerpo) {
      let g = grupos.find(r => Math.abs(r.y - s.g[1]) <= 1.5);
      if (!g) { g = { y: s.g[1], rh: s.g[3], salas: [] }; grupos.push(g); }
      g.salas.push(s);
      g.rh = Math.max(g.rh, s.g[3]);
    }
    grupos.sort((a, b) => b.y - a.y);
    const seams = [];
    const filasRaw = grupos.map(g => {
      g.salas.sort((a, b) => a.g[0] - b.g[0]);
      const rects = g.salas.map(s => ({ s, x0: s.g[0], x1: s.g[0] + s.g[2] }));
      for (let i = 1; i < rects.length; i++) {
        if (rects[i].x0 < rects[i - 1].x1 && rects[i - 1].x1 - rects[i].x0 <= 2.5) {
          const mid = (rects[i - 1].x1 + rects[i].x0) / 2;
          rects[i - 1].x1 = mid;
          rects[i].x0 = mid;
          seams.push(mid);
        }
      }
      return { rh: g.rh, rects };
    });
    for (const f of filasRaw) {
      for (const r of f.rects) {
        for (const sm of seams) {
          if (Math.abs(r.x0 - sm) <= 0.8) r.x0 = sm;
          if (Math.abs(r.x1 - sm) <= 0.8) r.x1 = sm;
        }
      }
      filas.push({
        rh: f.rh,
        items: f.rects.map(r => ({
          s: r.s,
          left: Math.max(0, (r.x0 - minX) / spanX * 100),
          width: Math.min(100, (r.x1 - r.x0) / spanX * 100),
        })),
      });
    }
  } else {
    const por = Object.fromEntries(cuerpo.map(s => [s.hab, s]));
    const p2 = ["Floor2_Small", "Floor2_Large"].filter(k => por[k]);
    const p1 = ["Floor1_Large", "Floor1_Small"].filter(k => por[k]);
    const est = new Set(["Floor2_Small", "Floor2_Large", "Floor1_Large", "Floor1_Small"]);
    const extras = cuerpo.filter(s => !est.has(s.hab));
    const doble = p1.length === 2 || p2.length === 2;
    if (p2.length) {
      filas.push({ rh: 8, items: p2.length === 2
        ? [{ s: por.Floor2_Small, left: 0, width: 50 }, { s: por.Floor2_Large, left: 50, width: 50 }]
        : [{ s: por[p2[0]], left: doble && p2[0] === "Floor2_Large" ? 50 : 0, width: doble ? 50 : 100 }] });
    }
    if (p1.length) {
      filas.push({ rh: 8, items: p1.length === 2
        ? [{ s: por.Floor1_Large, left: 0, width: 50 }, { s: por.Floor1_Small, left: 50, width: 50 }]
        : [{ s: por[p1[0]], left: doble && p1[0] === "Floor1_Small" ? 50 : 0, width: doble ? 50 : 100 }] });
    }
    if (extras.length) {
      const w = 100 / extras.length;
      filas.push({ rh: 6, items: extras.map((s, i) => ({ s, left: i * w, width: w })) });
    }
  }
  return { attic, filas };
}

function htmlCasaTop(todosCasa, ss, enMapa, moviendo) {
  const cajaN = todosCasa.filter(o => o.k && enCaja.has(String(o.k))).length;
  const conMapa = ss.length > 0 && casaViva;
  const botonAjCasa = `<button class="ct-btn aj" aria-label="${T`Ajustes del panel`}"><svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="3.2"/><path d="M12 2.8v2.6M12 18.6v2.6M2.8 12h2.6M18.6 12h2.6M5.5 5.5l1.8 1.8M16.7 16.7l1.8 1.8M5.5 18.5l1.8-1.8M16.7 7.3l1.8-1.8"/></svg></button>`;
  const seg = conMapa
    ? `<div class="casa-seg" role="tablist">
         <button class="cs-tab${!enMapa ? " on" : ""}" id="bVistaGatos" role="tab" aria-selected="${!enMapa}">${T`Gatos`}</button>
         <button class="cs-tab${enMapa ? " on" : ""}" id="bVistaMapa" role="tab" aria-selected="${enMapa}">${T`Mapa`}${FIL.salas.length ? `<i class="cs-dot" aria-hidden="true"></i>` : ""}</button>
       </div>`
    : (ss.length ? `<button class="ct-btn salas${FIL.salas.length ? " on" : ""}" id="bSalas">${T`Mapa`}<span>${CASA_IC("appeal")}${atractivo(ss)}</span></button>` : "");
  return `<div class="casa-top">
      <div class="casa-acc">
        ${seg}
        ${ss.length ? `<button class="ct-btn mover-btn${modoMover || moviendo ? " on" : ""}" id="bMover" aria-pressed="${modoMover || moviendo}">${T`Mover`}</button>` : ""}
        <button class="ct-btn sugerir" id="bSugerir"><span>${T`Sugerir equipo`}</span>${cajaN ? `<em>${cajaN}/4</em>` : ""}</button>
      </div>
      ${botonAjCasa}
    </div>`;
}

function htmlMapaCasa(m, todosCasa, ss, datos) {
  const moviendo = !!m;
  const topIds = moviendo && !m.gatito && !m.muerto ? new Set(parejas(m).map(x => String(x.o.k))) : new Set();
  const dentroCaja = moviendo && m.k && enCaja.has(String(m.k));
  const esGatoMov = o => moviendo && o && m && String(o.k) === String(m.k);
  const ponerPrimero = arr => {
    if (!moviendo) return arr;
    const idx = arr.findIndex(esGatoMov);
    if (idx <= 0) return arr;
    return [arr[idx], ...arr.slice(0, idx), ...arr.slice(idx + 1)];
  };
  const caraMapa = (o, w, h, sc, compacto = false) => esGatoMov(o)
    ? `<span class="zr-moviendo${compacto ? " chico" : ""}">${
        compacto
          ? gatoHtml(o.g, o.cl, Math.round(w * 1.16), Math.round(h * 1.16), +(sc * 1.15).toFixed(2), "data-busto")
          : gatoHtml(o.g, o.cl, 108, 96, .58, 'data-pose="dragging" data-suelo="14"')
      }<i class="zr-mov-ico" aria-hidden="true">↗</i></span>`
    : gatoHtml(o.g, o.cl, w, h, sc, "data-busto");

  const enCajaList = ponerPrimero(todosCasa.filter(o => o.k && enCaja.has(String(o.k)))).slice(0, 4);
  const fueraRaw = todosCasa.filter(o => !o.muerto && o.fuera && !(o.k && enCaja.has(String(o.k))));
  const esFueraActual = moviendo && !dentroCaja && m.fuera;
  const fueraList = esFueraActual
    ? ponerPrimero(fueraRaw.some(esGatoMov) ? fueraRaw : [m, ...fueraRaw])
    : fueraRaw;

  const zonaSala = (s, extraCls = "", estiloPos = "", maxCaras = 3) => {
    if (!s) return "";
    const esTecho = extraCls.includes("techo");
    const esActual = moviendo && !dentroCaja && !m.fuera && m.habKey === s.hab;
    const elegida = FIL.salas.includes(s.hab);
    const et = etiquetaSala(s.hab, ss);
    const ocupBase = todosCasa.filter(o => !o.muerto && o.habKey === s.hab && !(o.k && enCaja.has(String(o.k))));
    const ocup = esActual
      ? ponerPrimero(ocupBase.some(esGatoMov) ? ocupBase : [m, ...ocupBase])
      : ocupBase;
    const nActual = ocup.length;
    const nMachos = ocup.filter(o => o.sx === 0).length;
    const nHembras = ocup.filter(o => o.sx === 1).length;
    const nTras = !moviendo ? nActual : esActual ? Math.max(0, nActual - 1) : nActual + 1;
    const penAhora = Math.max(0, nActual - 4), penTras = Math.max(0, nTras - 4);
    const comTras = s.v[0] - (penTras - penAhora);
    const comBaja = moviendo && !esActual && comTras < s.v[0];
    const sexosHtml = (nMachos || nHembras)
      ? `<span class="zr-sex">${nMachos ? `${nMachos}<img src="img/casa/male.png" alt="">` : ""}${nHembras ? `${nHembras}<img src="img/casa/female.png" alt="">` : ""}</span>`
      : "";

    let notaHtml = "", estadoCls = "";
    if (moviendo) {
      if (esActual) {
        notaHtml = `<span class="zr-nota origen">${esc(m.nombre)} ↗</span>`;
      } else if (m.gatito) {
        notaHtml = `<span class="zr-nota neutro">${T`Gatito`}</span>`;
      } else if (!m.muerto && partida && partida.ped && m.base) {
        const mates = ocup
          .filter(o => o.k !== m.k && !o.gatito && !o.muerto && o.base && (m.sx === 2 || o.sx === 2 || m.sx !== o.sx))
          .map(o => {
            const f = kin(m.k, o.k), n = nivelEndo(f);
            const mx = CLAVE_ST.map((k, j) => Math.max(m.base[j], o.base[j]));
            return { o, f, n, pot: suma(mx) };
          });
        const bad = mates.filter(x => x.n >= 2).sort((a, b) => b.f - a.f)[0];
        const best = mates.sort((a, b) => (b.pot - 6 * Math.max(0, b.n - 1)) - (a.pot - 6 * Math.max(0, a.n - 1)) || a.f - b.f)[0];
        if (bad) {
          estadoCls = " peligro";
          notaHtml = `<span class="zr-nota mal">${T`Riesgo de endogamia con ${esc(bad.o.nombre)}`}</span>`;
        } else if (best) {
          const ideal = topIds.has(String(best.o.k));
          estadoCls = ideal ? " ideal" : " bien";
          notaHtml = `<span class="zr-nota ${ideal ? "ideal" : "bien"}">${ideal ? T`Pareja ideal: ${esc(best.o.nombre)} · Σ${best.pot}` : T`Pareja: ${esc(best.o.nombre)} · Σ${best.pot}`}</span>`;
        }
      }
    } else if (nActual === 0) {
      notaHtml = `<span class="zr-nota neutro">${T`Sin gatos`}</span>`;
    }

    const tagSlips = [];
    if (et.nota) tagSlips.push(`<span class="zr-rtag nota">${esc(et.nota)}</span>`);
    et.objs.slice(0, 2).forEach(t => tagSlips.push(`<span class="zr-rtag" style="--tc:${t.col}"><img src="${t.ic}" alt="">${esc(t.n)}</span>`));

    const cw = esTecho ? 64 : 78, ch = esTecho ? 58 : 70, csc = esTecho ? .40 : .47;
    const caras = ocup.slice(0, maxCaras).map(o => caraMapa(o, cw, ch, csc, esTecho)).join("")
      + (ocup.length > maxCaras ? `<span class="zr-mas">+${ocup.length - maxCaras}</span>` : "");

    const tintStyle = et.color ? `--rc:${et.color};` : "";
    const contTexto = moviendo ? `${nActual}→${nTras}` : `${nActual}`;
    return `<div class="bp-sala ${extraCls}${esActual ? " actual" : ""}${comBaja ? " llena" : ""}${estadoCls}${elegida ? " elegida" : ""}${et.color ? " con-tint" : ""}" role="button" tabindex="0" data-hab="${esc(s.hab)}" style="${tintStyle}${estiloPos}">
      <div class="zr-top">
        <div class="zr-head">
          <span class="zr-rot"><b>${esc(et.base)}</b>${esActual ? `<em>${T`Aquí`}</em>` : ""}</span>
          <button class="zr-edit" type="button" data-tag-hab="${esc(s.hab)}" aria-label="${T`Etiquetar ${esc(et.base)}`}">${ICO_EDIT}</button>
        </div>
        <span class="zr-cont${comBaja || nActual > 4 ? " lleno" : ""}"><b>${contTexto}</b>${sexosHtml}</span>
      </div>
      ${tagSlips.length ? `<div class="zr-rtags">${tagSlips.join("")}</div>` : ""}
      <div class="zr-medio">
        <div class="zr-gatos">${caras}</div>
        ${notaHtml}
      </div>
      <div class="zr-stats">
        <span class="${comBaja || s.v[0] < 0 ? "baja" : ""}">${CASA_IC(CASA[0][0])}${s.v[0]}${comBaja ? `→${comTras}` : ""}</span>
        <span>${CASA_IC(CASA[1][0])}${s.v[1]}</span>
        <span>${CASA_IC(CASA[4][0])}${s.v[4]}</span>
        <span>${CASA_IC(CASA[3][0])}${s.v[3]}</span>
      </div>
    </div>`;
  };

  const { attic, filas } = construirFilasPlano(ss);

  const techoHtml = attic
    ? `<div class="bp-techo-wrap">
        <svg class="bp-techo-svg" viewBox="0 0 880 264" preserveAspectRatio="none" aria-hidden="true">
          <polygon points="440,10 18,86 18,262 862,262 862,86" fill="rgba(255,255,255,0.08)" stroke="rgba(244,248,252,0.94)" stroke-width="5" stroke-linejoin="round"/>
          <polyline points="2,90 440,8 878,90" fill="none" stroke="#ffffff" stroke-width="7" stroke-linejoin="round"/>
        </svg>
        ${zonaSala(attic, "techo", "", 4)}
      </div>`
    : `<div class="bp-techo-cap" aria-hidden="true">
        <svg class="bp-techo-svg" viewBox="0 0 880 108" preserveAspectRatio="none">
          <polygon points="440,10 18,104 862,104" fill="rgba(255,255,255,0.06)" stroke="rgba(244,248,252,0.78)" stroke-width="4" stroke-linejoin="round"/>
          <polyline points="2,106 440,8 878,106" fill="none" stroke="#ffffff" stroke-width="7" stroke-linejoin="round"/>
        </svg>
      </div>`;

  const pisosHtml = filas.map(f => `<div class="bp-fila" style="flex:${Math.max(4, f.rh)}">${
    f.items.map(it => zonaSala(it.s, it.width >= 95 ? "sola" : "", `left:${it.left.toFixed(2)}%;width:${it.width.toFixed(2)}%;`, it.width >= 95 ? 5 : 3)).join("")
  }</div>`).join("");

  // Zona exterior derecha: patio/afuera + caja de aventura
  const puedeFuera = moviendo ? (esFueraActual || hayFuera) : fueraList.length > 0;
  const carasFuera = fueraList.slice(0, 3).map(o => caraMapa(o, 78, 70, .47, false)).join("")
    + (fueraList.length > 3 ? `<span class="zr-mas">+${fueraList.length - 3}</span>` : "");
  const etFuera = etiquetaSala("__OUTSIDE__", ss);
  const contFuera = moviendo
    ? (esFueraActual ? `${fueraList.length}→${Math.max(0, fueraList.length - 1)}` : (hayFuera ? `${fueraList.length}→${fueraList.length + 1}` : `${fueraList.length}`))
    : `${fueraList.length}`;
  const patioInner = `<div class="zr-top">
      <div class="zr-head">
        <span class="zr-rot"><b>${moviendo && hayFuera && !esFueraActual ? T`Dejar fuera` : T`Afuera`}</b>${esFueraActual ? `<em>${T`Aquí`}</em>` : ""}</span>
        <button class="zr-edit" type="button" data-tag-hab="__OUTSIDE__" aria-label="${T`Etiquetar ${T`Afuera`}`}">${ICO_EDIT}</button>
      </div>
      <span class="zr-cont"><b>${contFuera}</b></span>
    </div>
    ${etFuera.nota || etFuera.objs.length ? `<div class="zr-rtags">${etFuera.nota ? `<span class="zr-rtag nota">${esc(etFuera.nota)}</span>` : ""}${etFuera.objs.slice(0, 1).map(t => `<span class="zr-rtag" style="--tc:${t.col}"><img src="${t.ic}" alt="">${esc(t.n)}</span>`).join("")}</div>` : ""}
    <div class="zr-gatos">${carasFuera || `<span class="zr-vacio">${moviendo && hayFuera && !esFueraActual ? T`Toca para sacar fuera` : T`Sin vagabundos`}</span>`}</div>`;
  const patioHtml = puedeFuera
    ? `<div class="bp-patio-box${esFueraActual ? " actual" : ""}${moviendo && hayFuera && !esFueraActual ? " destino" : ""}${FIL.salas.includes("__OUTSIDE__") ? " elegida" : ""}" role="button" tabindex="0" data-hab="__OUTSIDE__">${patioInner}</div>`
    : `<div class="bp-patio-box pasiva">${patioInner}</div>`;

  const puedeCaja = moviendo && !m.jub && !m.ultra && !m.gatito && !m.muerto && hayCaja && (dentroCaja || enCaja.size < 4);
  const carasCaja = enCajaList.slice(0, 4).map(o => caraMapa(o, 64, 58, .39, true)).join("");
  const cajaInner = `<div class="zr-top">
      <span class="zr-rot caja-rot"><b>${moviendo && dentroCaja ? T`Sacar de caja` : T`Caja`}</b>${dentroCaja ? `<em>${T`Aquí`}</em>` : ""}</span>
      <span class="zr-cont"><b>${enCaja.size}/4</b></span>
    </div>
    <div class="zr-gatos">${carasCaja || `<span class="zr-vacio">${hayCaja ? T`libre` : T`Hoy no hay caja`}</span>`}</div>`;
  const cajaHtml = puedeCaja
    ? `<button class="bp-caja${dentroCaja ? " actual sacar" : " destino"}" id="bMoverCaja">${cajaInner}</button>`
    : `<div class="bp-caja${dentroCaja ? " actual" : ""}${hayCaja ? "" : " apagada"}">${cajaInner}</div>`;

  const barraSup = moviendo ? (() => {
    const bSum = m.base ? suma(m.base) : 0;
    const habRef = m.fuera ? "__OUTSIDE__" : m.habKey;
    const etM = habRef ? etiquetaSala(habRef, ss) : null;
    return `<div class="mover-barra papel-barra">
      ${gatoHtml(m.g, null, 158, 138, .74, 'data-pose="dragging" data-suelo="24"')}
      <div class="mb-info">
        <div class="mb-nom"><b>${sexo(m)}${esc(m.nombre)}</b><span>${esc([m.g && m.g.cl === "Colorless" ? "" : m.cl.nombre, dentroCaja ? T`En la caja` : (etM ? etM.base : "")].filter(Boolean).join(" · "))}</span>
          ${m.mutPos > 0 ? `<em class="mb-chip"><img src="img/casa/evolution.png" alt="">+${m.mutPos}</em>` : ""}
          ${m.mutDef > 0 ? `<em class="mb-chip def">!${m.mutDef}</em>` : ""}
          ${m.endoN >= 2 && ENDO[m.endoN] ? `<em class="endo e${m.endoN}">${esc(ENDO[m.endoN])}</em>` : ""}</div>
        ${m.base ? `<div class="mb-sts"><span class="mb-bsum">${T`Base ${bSum}`}</span>${CLAVE_ST.map((k, j) => `<span><img src="img/st-${k}.png" alt="">${m.base[j]}</span>`).join("")}</div>` : ""}
      </div>
      <button class="mb-cancel" id="bCancelarMover">${T`Cancelar`}</button>
    </div>`;
  })() : (() => {
    const vivosCasa = todosCasa.filter(o => !o.muerto).length;
    return `<div class="barra-rapida mapa-sub">
      <div class="mp-sub-info">
        <b>${T`Toca una sala para filtrar`}</b>
        <span>${vivosCasa === 1 ? T`1 gato` : T`${vivosCasa} gatos`} · ${CASA_IC("appeal")} ${atractivo(ss)} · <i class="mp-ed">${ICO_EDIT} ${T`Etiquetar`}</i></span>
      </div>
      ${FIL.salas.length ? `<button class="qb-btn on mp-sub-btn" id="bMapaVerTodas">${T`Ver todas`}</button>` : ""}
      <button class="qb-btn mp-sub-btn" id="bMapaDetalles">${T`Detalles`}</button>
    </div>`;
  })();

  return `${htmlCasaTop(todosCasa, ss, true, moviendo)}
    ${barraSup}
    <div class="bp-escena${filas.length <= 1 ? " baja-casa" : ""}">
      <div class="bp-casa">
        ${techoHtml}
        <div class="bp-cuerpo">
          ${pisosHtml}
        </div>
      </div>
      <div class="bp-lado">
        ${patioHtml}
        ${cajaHtml}
      </div>
    </div>`;
}

// ----- pintar fuera de combate -----
function pintarFuera() {
  const p = partida ? partida.p : {}, el = $("#equipo"), datos = [];
  // qué enseñar: la casa solo si está cargada de verdad; antes de elegir partida, una espera
  // (al salir de casa al menú suena la intro: sin aventura en marcha, ya sale el logo y no el equipo de la última)
  const av = casaViva ? false : cargada && (enMapa || preparando.length || deAventura()) ? true : null;
  el.classList.remove("evento");
  if (av === null) {
    vista = []; if (cargada && partida && (partida.casa || []).length) pintarNoche(el); else pintarTitulo(el);
    return;
  }
  // la casa se está abriendo y la partida aún no ha llegado: sigue la misma escena
  if (av === false && !partida) { pintarTitulo(el); return; }
  if (el.classList.contains("titulo") || el.classList.contains("dormidos")) despedirTitulo(el);
  if (av && evento && !evento.oculto && EVENTOS[evento.id]) { pintarEvento(); return; }
  if (p.current_day) datos.push(`<span class="dato">${T`Día ${p.current_day}`}</span>`);
  const jefe = p.next_house_boss && p.house_boss_countdown > 0 ? `<span class="dato jefe">${p.house_boss_countdown > 1 ? T`Jefe en ${p.house_boss_countdown} días` : T`Jefe en 1 día`}</span>` : "";
  let html, todosCasa = [], ss = [], arriba = el.querySelector(".lista") ? el.querySelector(".lista").scrollTop : listaScrollGuardado;
  if (!el.classList.contains(av ? "aventura" : "casa")) arriba = 0;
  let enMapaCasa = false;
  const dentro = m => m.k && enCaja.has(String(m.k)) ? 1 : 0;
  if (av === false) {
    todosCasa = (partida.casa || []).map(g => modelo(g, null));
    ss = salas();
    if (p.house_gold != null) datos.push(`<span class="dato rec">${ICO_MONEDA}${p.house_gold}</span>`);
    if (p.house_food != null) datos.push(`<span class="dato rec">${ICO_COMIDA}${p.house_food}</span>`);
    if (jefe) datos.push(jefe);

    const catMov = moviendoGato ? todosCasa.find(m => String(m.k) === moviendoGato) : null;
    if ((catMov || viendoMapa) && ss.length && casaViva) {
      enMapaCasa = true;
      vista = catMov ? [catMov] : [];
      html = htmlMapaCasa(catMov, todosCasa, ss, datos);
    } else {
      moviendoGato = null; viendoMapa = false;
      // Quitar salas que ya no existen en la partida actual
      FIL.salas = FIL.salas.filter(h => h === "__OUTSIDE__" || ss.some(s => s.hab === h));
      const cajaTotal = todosCasa.filter(dentro);
      const filtrados = filtrarCasa(todosCasa, dentro, ss);
      const caja = ordenar(filtrados.filter(dentro));
      const todos = ordenar(filtrados.filter(m => !dentro(m)));
      const vivos = todos.filter(m => !m.muerto);
      const sinFiltroCat = FIL.cat === "todos";
      let grupos = [];
      if (caja.length && (sinFiltroCat || FIL.cat === "aventura")) grupos.push([T`En la caja`, caja, true, true]);
      if (sinFiltroCat) {
        // los vagabundos que siguen fuera también pueden salir de aventura (0x1400aec00 no mira si está en casa): van con los demás
        grupos.push(
          [T`Pueden ir de aventura`, vivos.filter(m => !m.jub && !m.ultra && !m.gatito), true, false],
          [T`Gatitos · aún no pueden salir de aventura`, vivos.filter(m => m.gatito && !m.jub && !m.ultra), false, false],
          [T`Jubilados · ya no salen de aventura, pero pueden defender la casa`, vivos.filter(m => m.jub && !m.ultra), true, false],
          [T`Jubiladísimos · ya defendieron la casa y no vuelven a luchar`, vivos.filter(m => m.ultra), false, false],
          [T`Muertos · su cuerpo sigue en casa`, todos.filter(m => m.muerto), false, false]
        );
      } else {
        const titCat = {
          aventura: T`Pueden ir de aventura`,
          gatitos: T`Gatitos · aún no pueden salir de aventura`,
          jubilados: T`Jubilados · ya no salen de aventura, pero pueden defender la casa`,
          vagabundos: T`Vagabundos · fuera de la casa`,
          muertos: T`Muertos · su cuerpo sigue en casa`,
        }[FIL.cat] || T`Gatos`;
        if (todos.length) grupos.push([titCat, todos, FIL.cat === "aventura" || FIL.cat === "jubilados", false]);
      }
      grupos = grupos.filter(gr => gr[1].length);
      vista = grupos.flatMap(gr => gr[1]);
      const avisoMover = modoMover ? `<div class="mover-aviso"><span>${T`Modo mover · toca un gato para elegir habitación`}</span><button id="bSalirMover">${T`Salir`}</button></div>` : "";
      const cintaFiltros = htmlCintaFiltros(ss, vista.length);
      const hayAlgunFiltro = cuentaFiltrosAvanzados() > 0 || FIL.cat !== "todos";
      html = `${htmlCasaTop(todosCasa, ss, false, false)}
        ${htmlHerramientas(todosCasa)}
        <div class="lista">${avisoMover}${cintaFiltros}${grupos.length ? grupos.map(([titulo, ms, oro, esCaja]) =>
            `<h3 class="grupo${esCaja ? " gr-caja" : ""}">${titulo.replace(/ · (.+)/, "")} <b>${esCaja ? `${ms.length}/4` : ms.length}</b>${!esCaja && / · /.test(titulo) ? `<small>${titulo.split(" · ")[1]}</small>` : ""}</h3><div class="rejilla">${ms.map(m => balda(m, vista.indexOf(m), oro ? mejores(ms, FIL.base) : null, ss, esCaja)).join("")}</div>`).join("")
          : hayAlgunFiltro ? `<div class="vacio"><b>${T`Sin coincidencias`}</b>${T`Ningún gato cumple los filtros activos.`}<br><button class="vacio-btn" id="bVacioLimpiar">${T`Limpiar filtros`}</button></div>`
          : `<div class="vacio"><b>${T`No veo gatos en casa`}</b>${T`Cuando el juego guarde la partida aparecerán aquí.`}</div>`}</div>
        ${htmlMenuRapido(todosCasa, vista.length)}`;
    }
  } else {
    menuRapido = null;
    vista = equipoAventura();
    if (p.on_adventure) {
      if (p.adventure_coins != null) datos.push(`<span class="dato rec">${ICO_MONEDA}${p.adventure_coins}</span>`);
      if (p.adventure_food != null) datos.push(`<span class="dato rec">${ICO_COMIDA}${p.adventure_food}</span>`);
      if (jefe) datos.push(jefe);
    }
    const zona = partida && partida.zona && ZONA[partida.zona], n = Math.max(3, Math.min(5, vista.length)), alto = Math.floor(930 / n) - 8;
    html = `<img class="noche" src="img/papel/noche.webp" alt=""><div class="cabecera"><div class="cinta"><h2>${p.on_adventure || preparando.length ? esc(p.on_adventure && zona || T`De aventura`) : T`Fuera de combate`}</h2></div><div class="datos">${datos.join("")}${BOTON_AJ}</div></div>
      <div class="lista${n < 4 ? " pocos" : ""}">${vista.length ? vista.slice(0, 5).map((m, i) => cartelGato(m, i, n, alto, mejores(vista))).join("")
        : `<div class="vacio"><b>${T`Aún no conozco a tu equipo`}</b>${T`Aparecerá aquí en cuanto el juego guarde o cada gato juegue su primer turno.`}</div>`}</div>`;
  }
  el.classList.toggle("aventura", av !== false); el.classList.toggle("casa", av === false);
  el.classList.toggle("moviendo-sala", enMapaCasa);
  el.innerHTML = html;
  const li = el.querySelector(".lista"); if (li) li.scrollTop = arriba;
  el.querySelectorAll(".dato.aj, .ct-btn.aj").forEach(b => b.onclick = () => { menuRapido = null; abrirAjustes(); });
  ajustarTitulo(); ajustarNombres(); vestirGatos(el);

  // Navegación superior permanente de la casa: exactamente los mismos botones y posiciones en Gatos, Mapa y Mover
  if (av === false) {
    const bvg = $("#bVistaGatos");
    if (bvg) bvg.onclick = () => {
      vibrar(8); menuRapido = null;
      if (enMapaCasa || moviendoGato) { moviendoGato = null; viendoMapa = false; pintarFuera(); }
      else { const l = el.querySelector(".lista"); if (l && l.scrollTop > 0) l.scrollTo({ top: 0, behavior: "smooth" }); }
    };
    const bvm = $("#bVistaMapa");
    if (bvm) bvm.onclick = () => {
      vibrar(10); menuRapido = null;
      if (moviendoGato) { moviendoGato = null; viendoMapa = true; pintarFuera(); }
      else if (!viendoMapa) { viendoMapa = true; pintarFuera(); }
    };
    const bs = $("#bSalas");
    if (bs) bs.onclick = () => { vibrar(10); menuRapido = null; if (casaViva) { viendoMapa = true; pintarFuera(); } else leerSalas(); };
    const bm = $("#bMover");
    if (bm) bm.onclick = () => {
      vibrar(12); menuRapido = null;
      if (moviendoGato) { moviendoGato = null; modoMover = true; viendoMapa = false; }
      else if (viendoMapa) { modoMover = true; viendoMapa = false; }
      else { modoMover = !modoMover; }
      pintarFuera();
    };
    const bg = $("#bSugerir");
    if (bg) bg.onclick = () => { vibrar(12); menuRapido = null; if (hayCaja) abrirSugerencia(todosCasa); else aviso(T`Hoy no hay caja`, T`Termina el día para tener otra`, "caida"); };
  }

  if (enMapaCasa) {
    menuRapido = null;
    el.querySelectorAll("[data-tag-hab]").forEach(b => b.onclick = e => {
      e.stopPropagation(); vibrar(10);
      abrirTagsSala(b.dataset.tagHab, ss);
    });
    const m = vista[0] || null;
    if (m) {
      const bc = $("#bCancelarMover");
      if (bc) bc.onclick = () => { vibrar(8); moviendoGato = null; pintarFuera(); };
      el.querySelectorAll("[data-hab]").forEach(b => b.onclick = () => {
        const hab = b.dataset.hab;
        if (!hab) return;
        const enC = m.k && enCaja.has(String(m.k));
        if (!enC && ((hab === "__OUTSIDE__" && m.fuera) || hab === m.habKey)) { vibrar(8); moviendoGato = null; pintarFuera(); return; }
        vibrar(20);
        moverCatASala(m, hab);
        moviendoGato = null;
        pintarFuera();
      });
      const bmc = $("#bMoverCaja");
      if (bmc) bmc.onclick = () => {
        const dentroC = m.k && enCaja.has(String(m.k));
        moviendoGato = null;
        meterEnCaja(m, dentroC ? 2 : 1);
        pintarFuera();
      };
    } else {
      const bmd = $("#bMapaDetalles");
      if (bmd) bmd.onclick = () => { vibrar(8); leerSalas(); };
      const bvt = $("#bMapaVerTodas");
      if (bvt) bvt.onclick = () => { vibrar(8); FIL.salas = []; guardarFil(); listaScrollGuardado = 0; viendoMapa = false; pintarFuera(); };
      el.querySelectorAll("[data-hab]").forEach(b => b.onclick = () => {
        const hab = b.dataset.hab;
        if (!hab) return;
        vibrar(12);
        FIL.salas = (FIL.salas.length === 1 && FIL.salas[0] === hab) ? [] : [hab];
        guardarFil();
        listaScrollGuardado = 0;
        viendoMapa = false;
        pintarFuera();
      });
    }
    return;
  }

  el.querySelectorAll("[data-i]").forEach(b => b.onclick = () => {
    if (Date.now() < noTocar) return;
    menuRapido = null;
    const m = vista[+b.dataset.i];
    if (modoMover && casaViva && m && m.k && !m.muerto && salas().length) {
      vibrar(16);
      const l = el.querySelector(".lista");
      listaScrollGuardado = l ? l.scrollTop : 0;
      moviendoGato = String(m.k);
      pintarFuera();
      return;
    }
    vibrar(8);
    leerGato(m);
  });
  const bsm = $("#bSalirMover");
  if (bsm) bsm.onclick = () => { vibrar(8); modoMover = false; moviendoGato = null; pintarFuera(); };

  // Barra rápida unificada (divulgación progresiva) y Menús Rápidos flotantes
  el.querySelectorAll(".barra-rapida [data-cat]").forEach(b => b.onclick = () => {
    FIL.cat = b.dataset.cat; menuRapido = null; listaScrollGuardado = 0; guardarFil(); vibrar(8); pintarFuera();
  });
  const bmo = $("#bMenuOrden");
  if (bmo) bmo.onclick = () => { vibrar(10); menuRapido = menuRapido === "orden" ? null : "orden"; pintarFuera(); };
  const bmf = $("#bMenuFiltros");
  if (bmf) bmf.onclick = () => { vibrar(10); menuRapido = menuRapido === "filtros" ? null : "filtros"; pintarFuera(); };
  const blr = $("#bLimpiarRapido");
  if (blr) blr.onclick = () => { vibrar(10); menuRapido = null; limpiarFiltrosAvanzados(); listaScrollGuardado = 0; pintarFuera(); };
  const bvl = $("#bVacioLimpiar");
  if (bvl) bvl.onclick = () => { vibrar(10); menuRapido = null; limpiarFiltrosAvanzados(); listaScrollGuardado = 0; pintarFuera(); };

  // Acciones dentro de los Menús Rápidos (.qtray-wrap)
  const qtw = $("#qtrayWrap");
  if (qtw) {
    qtw.onclick = e => { if (e.target === qtw) { vibrar(8); menuRapido = null; pintarFuera(); } };
    qtw.querySelectorAll("[data-qt-o]").forEach(b => b.onclick = () => {
      const o = b.dataset.qtO;
      if (FIL.stats.length === 0 && FIL.ord === o) FIL.dir = -FIL.dir;
      else { FIL.stats = []; FIL.ord = o; FIL.dir = -1; }
      guardarFil(); vibrar(8); pintarFuera();
    });
    qtw.querySelectorAll("[data-qt-st]").forEach(b => b.onclick = () => {
      const k = b.dataset.qtSt;
      const idx = FIL.stats.indexOf(k);
      if (idx >= 0) FIL.stats.splice(idx, 1); else FIL.stats.push(k);
      guardarFil(); vibrar(8); pintarFuera();
    });
    const qdir = $("#qtDir");
    if (qdir) qdir.onclick = () => { FIL.dir = -FIL.dir; guardarFil(); vibrar(8); pintarFuera(); };
    const qbase = $("#qtBase");
    if (qbase) qbase.onclick = () => { FIL.base = !FIL.base; guardarFil(); vibrar(8); pintarFuera(); };
    const qlisto = $("#qtListo");
    if (qlisto) qlisto.onclick = () => { vibrar(8); menuRapido = null; pintarFuera(); };
    qtw.querySelectorAll("[data-qt-cat]").forEach(b => b.onclick = () => {
      FIL.cat = b.dataset.qtCat; listaScrollGuardado = 0; guardarFil(); vibrar(8); pintarFuera();
    });
    qtw.querySelectorAll("[data-qt-preset]").forEach(b => b.onclick = () => {
      const pr = b.dataset.qtPreset;
      if (pr === "con_pos" || pr === "sin_def") FIL.mutModo = FIL.mutModo === pr ? "" : pr;
      else if (pr === "noEndo") FIL.noEndo = !FIL.noEndo;
      else if (pr === "noTrast") FIL.noTrast = !FIL.noTrast;
      listaScrollGuardado = 0; guardarFil(); vibrar(8); pintarFuera();
    });
    const qadv = $("#qtAvanzado");
    if (qadv) qadv.onclick = () => { vibrar(10); menuRapido = null; pintarFuera(); abrirFiltros(todosCasa, ss, dentro); };
    const qclr = $("#qtLimpiar");
    if (qclr) qclr.onclick = () => { vibrar(10); limpiarFiltrosAvanzados(); listaScrollGuardado = 0; pintarFuera(); };
  }

  el.querySelectorAll(".cinta-filtros [data-rm]").forEach(b => b.onclick = () => {
    const rm = b.dataset.rm;
    vibrar(8);
    if (rm === "stats") FIL.stats = [];
    else if (rm.startsWith("sala:")) FIL.salas = FIL.salas.filter(x => x !== rm.slice(5));
    else if (rm.startsWith("rtag:")) FIL.rtags = FIL.rtags.filter(x => x !== rm.slice(5));
    else if (rm === "cl") FIL.cl = "";
    else if (rm.startsWith("sexo:")) FIL.sexos = FIL.sexos.filter(x => x !== parseInt(rm.slice(5), 10));
    else if (rm === "mutModo") FIL.mutModo = "";
    else if (rm === "noTrast") FIL.noTrast = false;
    else if (rm === "noEndo") FIL.noEndo = false;
    else if (rm === "noLes") FIL.noLes = false;
    else if (rm === "minBase") FIL.minBase = 0;
    else if (rm === "minMut") FIL.minMut = 0;
    else if (rm === "cat") FIL.cat = "todos";
    else if (rm.startsWith("mut:")) FIL.muts = FIL.muts.filter(x => x !== rm.slice(4));
    else if (rm.startsWith("pas:")) FIL.pases = FIL.pases.filter(x => x !== rm.slice(4));
    else if (rm === "q") FIL.q = "";
    guardarFil(); listaScrollGuardado = 0; pintarFuera();
  });
}

// coger un gato de la estantería (mantener pulsado) y soltarlo en la caja de aventura
let cogido = null, noTocar = 0;
function cogible(b, m) {
  if (!m || !m.k || m.jub || m.ultra || m.gatito || m.muerto) return;
  let t = null, x0 = 0, y0 = 0;
  b.addEventListener("pointerdown", e => { x0 = e.clientX; y0 = e.clientY;
    t = setTimeout(() => { if (!casaViva || !hayCaja || enCaja.size >= 4 || !registrar(m.g)) return; vibrar(25); coger(b, m, x0, y0); }, 280); });
  b.addEventListener("pointermove", e => { if (t && Math.hypot(e.clientX - x0, e.clientY - y0) > 14) { clearTimeout(t); t = null; } });
  for (const ev of ["pointerup", "pointercancel", "pointerleave"]) b.addEventListener(ev, () => { clearTimeout(t); t = null; });
}
const enLienzo = (x, y) => { const r = escala.getBoundingClientRect(), k = r.width / 1240; return [(x - r.left) / k, (y - r.top) / k]; };
function coger(b, m, x, y) {
  const c = document.createElement("canvas"); c.className = "gato arrastre"; c.width = 300; c.height = 290;
  c.dataset.k = registrar(m.g); c.dataset.esc = "1.2"; c.dataset.pose = "dragging"; c.dataset.suelo = "40";
  $("#equipo").append(c); ponGato(c, c.dataset.k); b.classList.add("cogido");
  cogido = { c, b, m }; noTocar = Infinity; llevar(x, y);
  document.querySelectorAll(".cajon.libre").forEach(q => q.classList.add("diana"));
}
function llevar(x, y) { const [a, d] = enLienzo(x, y); cogido.c.style.transform = `translate(${a - 150}px, ${d - 70}px)`; cogido.y = d; }
function soltarGato(vale) {
  const { c, b, m, y } = cogido; cogido = null; noTocar = Date.now() + 350; c.remove(); b.classList.remove("cogido");
  document.querySelectorAll(".cajon.diana").forEach(q => q.classList.remove("diana"));
  if (vale && y < 420) meterEnCaja(m, 1);
}
addEventListener("touchmove", e => { if (cogido) { e.preventDefault(); llevar(e.touches[0].clientX, e.touches[0].clientY); } }, { passive: false });
addEventListener("pointermove", e => { if (cogido && e.pointerType !== "touch") llevar(e.clientX, e.clientY); });
addEventListener("touchend", () => cogido && soltarGato(true)); addEventListener("touchcancel", () => cogido && soltarGato(false));
addEventListener("pointerup", e => cogido && e.pointerType !== "touch" && soltarGato(true));

// el equipo de aventura: de la partida (archivo adventure_state) y, si no, lo visto en combate
function equipoAventura() {
  const todos = partida ? [...(partida.fuera || []), ...(partida.casa || [])] : [];
  const ids = partida && partida.p.on_adventure ? partida.equipo || [] : [];
  if (!ids.length && preparando.length) return preparando.map(k => todos.find(g => String(g.k) === k)).filter(Boolean).map(g => modelo(g, null));
  if (ids.length) return ids.map(k => todos.find(g => g.k === k)).filter(Boolean).map(g => modelo(g, EQ.gatos[g.n] || null));
  return Object.entries(EQ.gatos).sort((a, b) => b[1].t - a[1].t).slice(0, 4)
    .map(([n, r]) => modelo(todos.find(g => g.n === n) || null, { ...r, nombre: n }));
}

// ----- un evento de aventura: cada opción, qué característica mira, tu equipo en ella y qué puede pasar -----
function pintarEvento() {
  const ev = EVENTOS[evento.id], el = $("#equipo"), eq = equipoAventura();
  vista = eq;
  const res = r => r.map(([t, s]) => `<span class="ef ${t}">${esc(s)}</span>`).join("");
  const rama = (x, titulo, cls) => x && ((x.c || []).length || (x.r || []).length) ? `<div class="rama ${cls}"><em>${titulo}</em><div>${res(x.c || [])}${x.r && x.r.length ? `<span class="aveces">${T`a veces`}</span>${res(x.r)}` : ""}</div></div>` : "";
  // el gato que hace el evento (lo dice el juego: evk); los demás quedan como referencia
  const hace = evento.k ? eq.find(m => String(m.k) === evento.k) : null;
  const resto = hace ? eq.filter(m => m !== hace) : eq, prota = hace || eq[0];
  el.classList.remove("casa"); el.classList.add("aventura", "evento");
  el.innerHTML = `<div class="pagina"></div><div class="cabecera"><div class="cinta"><h2>${esc(ev.t || T`Evento`)}</h2></div>
      <div class="datos"><button class="dato volver" id="bVolver">${T`Ver el equipo`}</button>${BOTON_AJ}</div></div>
    <div class="protas">${prota ? `<div class="hace"><span class="mancheta"></span>${gatoHtml(prota.g, prota.cl, 310, 250, 1.25, `data-pose="${postura(prota)}"`)}<b>${hace ? `<small>${T`lo hace`}</small>` : ""}${esc(prota.nombre)}</b></div>` : ""}
      <div class="resto">${resto.filter(m => m !== prota).map(m => `<span>${mini(m)}${esc(m.nombre)}</span>`).join("")}</div></div>
    <div class="lista">${ev.o.map(o => {
      const j = CLAVE_ST.indexOf(o.st), vals = j >= 0 ? eq.map(m => m.st[j]) : [], mx = vals.length ? Math.max(...vals) : 0, v = j >= 0 && prota ? prota.st[j] : null;
      const con = typeof o.req === "string" ? eq.filter(m => m.g && (m.g.obj || []).includes(o.req)) : [];   // ¿quién lo lleva? (según la partida)
      return `<div class="op-ev"><span class="dado${j < 0 ? " sin" : v === mx && v > 0 ? " alto" : ""}">${j >= 0 ? `<img src="img/st-${o.st}.png" alt="">${v == null ? "?" : v}<small>${esc(stNombre(o.st))}</small>` : T`Sin tirada`}</span>
        <b>${esc(o.l)}</b>
        ${j >= 0 && eq.length > 1 ? `<div class="otros">${eq.filter(m => m !== prota).map(m => `<span>${esc(m.nombre)} <b>${m.st[j]}</b></span>`).join("")}</div>` : ""}
        ${o.req ? `<div class="req${con.length ? " si" : ""}">${typeof o.req === "string" ? T`Pide llevar: ${esc(OBJK[o.req] ? OBJK[o.req][0] : OBJ[o.req] ? OBJ[o.req].n : o.req)}` + " · " + (con.length
            ? T`Lo lleva ${con.map(m => esc(m.nombre)).join(T` y `)}` + (hace && !con.includes(hace) ? T`, pero el evento lo hace ${esc(hace.nombre)}` : "") : T`Nadie del equipo lo lleva`) : T`Pide algo`}</div>` : ""}
        ${rama(o.g, j >= 0 ? T`Si sale bien` : T`Qué pasa`, "bien")}${rama(o.b, T`Si sale mal`, "mal")}</div>`; }).join("")}</div>`;
  vestirGatos(el);
  ajustarTitulo();
  $("#bVolver").onclick = () => { vibrar(8); evento.oculto = true; pintarFuera(); };
  document.querySelectorAll("#equipo .dato.aj").forEach(b => b.onclick = () => abrirAjustes());
  ajustarTitulo();
}

function leerGato(m) {
  const lista = [];
  const item = (x, sub) => { const i = lista.push(x) - 1;
    return `<button class="it${x.mal ? " mal" : ""}${x.ic ? "" : " sin"}" data-l="${i}">${/img\/pas\//.test(x.ic || "") ? casillaPas(x) : x.ic ? `<img class="${/img\/ab\//.test(x.ic) ? "sobre" : ""}" src="${x.ic}" alt="">` : ""}<span>${esc(x.nombre)}<small>${esc(sub)}</small></span></button>`; };
  const coste = c => c.mana === "X" ? T`Todo el maná` : c.mana ? T`${c.mana} de maná` : T`Gratis`;
  const dentro = m.k && enCaja.has(String(m.k));
  const ss = salas();
  const habRef = m.fuera ? "__OUTSIDE__" : m.habKey;
  const et = habRef ? etiquetaSala(habRef, ss) : null;
  const salaTxt = et ? (et.extra ? `${et.base} (${et.extra})` : et.base) : "";
  const puedeMoverSala = casaViva && m.k && !m.muerto && !m.vida && ss.length > 0;
  const mutHtml = m.muts && m.muts.length
    ? `<h3>${T`Mutaciones y defectos`}</h3><div class="mut-grid">${m.muts.map(x => `<div class="mut-card${x.defect ? " defecto" : ""}">
        <div class="mc-top"><b>${esc(x.titulo)}</b></div>
        ${mutStatsHtml(x.st, x.shield, x.divine)}
        ${x.desc ? `<div class="mc-desc">${textoJuego(x.desc)}</div>` : ""}
      </div>`).join("")}</div>`
    : "";
  const html = `<div class="sts7">${CLAVE_ST.map((k, j) => { const d = m.st[j] - m.base[j];
      return `<span><img src="img/st-${k}.png" alt="">${m.st[j]}<small class="${d < 0 ? "menos" : ""}">${d ? `${d > 0 ? "+" : ""}${d}` : "&nbsp;"}</small></span>`; }).join("")}</div>
    ${m.les ? `<div class="lesion"><b>${m.les[2] ? T`Lesiones:` : T`Lesión:`}</b> ${esc(!m.les[2] ? m.les[0] : m.les[3] ? T`${m.les[0]} y otras` : "")}${m.les[1].some(x => x) ? `${m.les[2] && !m.les[3] ? "" : " · "}${CLAVE_ST.map((k, j) => m.les[1][j]
        ? `${m.les[1][j] > 0 ? "+" : "−"}${Math.abs(m.les[1][j])} <img src="img/st-${k}.png" alt="${k}">` : "").join(" ")} ${T`(ya contado)`}` : ""}</div>` : ""}
    ${casaViva && m.k && !m.jub && !m.ultra && !m.gatito && !m.muerto && !m.vida ? (dentro
        ? `<button class="a-caja sacar" id="aSacar">${T`Sacar de la caja de aventura`}</button>`
        : enCaja.size >= 4 ? `<div class="encaja llena">${T`La caja de aventura ya está llena`}</div>`
        : hayCaja ? `<button class="a-caja" id="aCaja">${T`Meter en la caja de aventura`}</button>` : "") : ""}
    ${puedeMoverSala ? `<button class="a-caja mover-sala" id="aMoverSala">${T`Mover de habitación`}</button>` : ""}
    ${mutHtml}
    ${m.cartas.length ? `<h3>${T`Cartas`}</h3><div class="lst">${m.cartas.map(c => item(c, coste(c))).join("")}</div>` : ""}
    ${m.pasivas.length ? `<h3>${T`Pasivas`}</h3><div class="lst">${m.pasivas.map(x => item(x, x.sub)).join("")}</div>` : ""}
    ${m.objs.length ? `<h3>${T`Lleva`}</h3><div class="lst">${m.objs.map(o => item(o, o.sub || T`Objeto`)).join("")}</div>` : ""}
    ${partida && !partida.p.on_adventure ? htmlFamilia(m) : ""}`;
  abrirHoja({ cabeza: poseHtml(m.g, m.cl, postura(m)), gatuna: true, nombre: m.nombre, completa: true,
    sub: [m.cl.nombre, m.nv ? T`nivel ${m.nv}` : "", SEXO[m.sx] ? SEXO[m.sx][1] : "", m.vida ? T`vida ${Math.max(0, m.vida[0])}/${m.vida[1]}` : "", salaTxt].filter(Boolean).join(" · ")
      + (m.muerto ? `<br>${T`Murió el día ${m.g.mue}`}` : m.ultra ? `<br>${T`Jubiladísimo: ya defendió la casa y no vuelve a luchar`}` : m.jub && !m.vida ? `<br>${T`Jubilado: no puede volver a salir de aventura`}` : "")
      + (m.cartas.length ? `<br>${T`Toca una carta para leer qué hace`}` : ""), html });
  acariciar();
  const bc = $("#aCaja"); if (bc) bc.onclick = e => { e.stopPropagation(); meterEnCaja(m, 1); };
  const bs = $("#aSacar"); if (bs) bs.onclick = e => { e.stopPropagation(); meterEnCaja(m, 2); };
  const bm = $("#aMoverSala"); if (bm) bm.onclick = e => {
    e.stopPropagation(); vibrar(14); cerrar();
    const l = $("#equipo").querySelector(".lista");
    listaScrollGuardado = l ? l.scrollTop : 0;
    moviendoGato = String(m.k);
    pintarFuera();
  };
  $("#hDesc").querySelectorAll(".it").forEach(b => b.onclick = e => { e.stopPropagation(); vibrar(8);
    const x = lista[+b.dataset.l];
    leer({ ...x, sub: x.mana === undefined ? esc(x.sub || "") : undefined, desc: x.desc || T`El juego no trae descripción.` }); });
}
let temporizador = null;
function fuera() {
  clearTimeout(temporizador);
  tema(panel, COLOR_NEUTRO); silueta(""); pintarFuera();
  panel.classList.remove("resumiendo", "leyendo", "enemigo", "apuntando"); panel.classList.add("equipando");
}
$("#resumen").onclick = fuera;
setInterval(() => { if (!enCombate && !panel.classList.contains("equipando") && !panel.classList.contains("resumiendo")) fuera(); }, 5000);

// ----- cuidar el OLED: reloj propio para animaciones infinitas + atenuación configurable (sin tocar brillo hardware) -----
let quieto = null, dormir = null, panelProfile = "amoled", ecoAmoled = false;
const SINFIN = new Set(); let relojSF = 0, antesSF = 0, vueltaSF = 0;
const seVe = e => (!panel.matches(".equipando, .resumiendo") || !!e.closest(".equipo, .resumen"))
  && (!e.checkVisibility || e.checkVisibility({ opacityProperty: true, visibilityProperty: true }));
function cogerSF(a) {
  if (!a.effect || !a.effect.target || a.effect.getTiming().iterations !== Infinity || a.playState !== "running") return;
  const t = +a.currentTime || 0; a.pause(); a.currentTime = t;
  SINFIN.add({ a, t, turno: SINFIN.size % 8, seve: true, saltos: /^step/.test((a.effect.getKeyframes()[0] || {}).easing || "") });
}
function andaSF() {
  const ahora = performance.now(), pasa = Math.min(ahora - antesSF, 140); antesSF = ahora; vueltaSF++;
  for (const m of SINFIN) {
    if (m.a.playState !== "paused" || !m.a.effect.target.isConnected) { SINFIN.delete(m); continue; }
    m.t += pasa;
    if (vueltaSF % 8 === m.turno) m.seve = seVe(m.a.effect.target);
    if (!m.seve) continue;
    if (!m.saltos || vueltaSF & 1) m.a.currentTime = m.t;
  }
  if (!SINFIN.size) pararSF();
}
function pararSF() { clearInterval(relojSF); relojSF = 0; }
function seguirSF() {
  if (!relojSF && SINFIN.size && !ecoAmoled && !panel.classList.contains("atenuado")) {
    antesSF = performance.now(); relojSF = setInterval(andaSF, 1000 / 15);
  }
}
if (Element.prototype.getAnimations) {
  document.addEventListener("animationstart", ev => { ev.target.getAnimations({ subtree: true }).forEach(cogerSF); seguirSF(); });
  document.getAnimations().forEach(cogerSF); seguirSF();
  new MutationObserver(() => {
    const dim = panel.classList.contains("atenuado") || ecoAmoled;
    if (dim) { pararSF(); pararLatido(); } else { seguirSF(); seguirLatido(); }
  }).observe(panel, { attributes: true, attributeFilter: ["class"] });
}

const despertar = () => {
  panel.classList.remove("atenuado", "dormido");
  clearTimeout(quieto); clearTimeout(dormir);
  const dimSec = +AJ.aten || 0;
  if (dimSec > 0) quieto = setTimeout(() => panel.classList.add("atenuado"), dimSec * 1000);
  dormir = setTimeout(() => { if (!enCombate) panel.classList.add("atenuado", "dormido"); }, ecoAmoled ? 120000 : 300000);
  seguirSF(); seguirLatido();
};
panel.addEventListener("pointerdown", despertar, true);
setInterval(() => { panel.style.setProperty("--dx", `${Math.round(Math.random() * 4 - 2)}px`); panel.style.setProperty("--dy", `${Math.round(Math.random() * 4 - 2)}px`); }, 30000);

// ----- botones de abajo y ajustes -----
function aplicarAjustes() {
  animar = !ecoAmoled && AJ.anima !== "no";
  panel.classList.toggle("grande", AJ.letra === "grande");
  panel.classList.toggle("izq", AJ.lado === "izq");
  panel.classList.toggle("amoled", AJ.amoled !== "no");
  panel.classList.toggle("eco-amoled", ecoAmoled);
  if (ecoAmoled || !animar) { pararSF(); pararLatido(); } else { seguirSF(); seguirLatido(); }
  document.querySelectorAll(".seg").forEach(g => g.querySelectorAll("button").forEach(b => b.setAttribute("aria-pressed", AJ[g.dataset.k] === b.dataset.v)));
}
// títulos largos (nombre de evento o de zona): bajar la letra hasta que quepan, sin cortar con «…»
function ajustarTitulo() {
  const h = document.querySelector("#equipo .cinta h2"); if (h) encajar(h, 54, 26, 1);
  document.querySelectorAll("#equipo .dado small").forEach(s => { const a = s.offsetWidth; if (a > 144) s.style.fontSize = Math.floor(21 * 144 / a) + "px"; });
  const b = $("#bSugerir > span"); if (b) ajustarLetra(b, 33, 23);
}
// los textos fijos que en algún idioma son más largos que su hueco
function ajustarFijos() { encajar($("#mover b"), 42, 26, 1); document.querySelectorAll(".ajustes .op > span").forEach(s => encajar(s, 36, 24, 1)); }
// nombres largos de gato: se mide todo primero y se cambia después, para que el navegador calcule una sola vez
function ajustarNombres() {
  [...document.querySelectorAll("#equipo .balda .nm b, #equipo .balda .nm small, #equipo .cajon b, #equipo .tira-gato .lin > b")].map(b => [b, b.clientWidth / b.scrollWidth, parseFloat(getComputedStyle(b).fontSize)])
    .forEach(([b, k, f]) => { if (k < 1) b.style.fontSize = Math.max(18, Math.floor(f * k) - 1) + "px"; });
  // el nombre manda: si no caben los dos, primero encoge lo de al lado («Tanque • Nv. 2 • lesionado»)
  document.querySelectorAll("#equipo .tira-gato .lin").forEach(l => {
    const b = l.querySelector("b"), s = l.querySelector("small"); if (!b || !s) return;
    b.style.fontSize = s.style.fontSize = "";
    const f = parseFloat(getComputedStyle(s).fontSize), libre = b.clientWidth + s.offsetWidth - b.scrollWidth;
    if (b.scrollWidth > b.clientWidth) s.style.fontSize = Math.max(f * .62, Math.floor(f * libre / s.offsetWidth) - 1) + "px";
  });
  document.querySelectorAll("#equipo .tira-gato .lin > b").forEach(b => encajar(b, parseFloat(getComputedStyle(b).fontSize), 26, 1));
}
function abrirAjustes() { aplicarAjustes(); panel.classList.add("ajustando"); vibrar(15); }
function cerrarAjustes() { panel.classList.remove("ajustando"); }
document.querySelectorAll(".seg").forEach(g => g.querySelectorAll("button").forEach(b => b.onclick = () => {
  AJ[g.dataset.k] = b.dataset.v; localStorage.setItem("mewAjustes", JSON.stringify(AJ)); vibrar(8);
  try {
    if (g.dataset.k === "amoled" && MEW.setAmoledBg) MEW.setAmoledBg(b.dataset.v !== "no");
    if (g.dataset.k === "aten" && MEW.setPanelDimSecs) MEW.setPanelDimSecs(parseInt(b.dataset.v, 10) || 0);
  } catch (e) {}
  aplicarAjustes(); despertar();
  if (vivo) pintar();
}));
$("#listo").onclick = cerrarAjustes;
{ let t = null, largo = false; const p = $("#uPausa");
  p._act = () => { vibrar(10); tecla("ESC"); };
  p.addEventListener("pointerdown", () => { largo = false; t = setTimeout(() => { largo = true; abrirAjustes(); }, 500); });
  p.addEventListener("pointerup", () => { clearTimeout(t); if (!largo) { vibrar(10); tecla("ESC"); } });
  p.addEventListener("pointercancel", () => clearTimeout(t)); }
$("#uExaminar").onclick = () => { vibrar(10); mew.toggles(MEW.examinar(), $("#uTactica").classList.contains("on")); };
$("#uTactica").onclick = () => { vibrar(10); mew.toggles($("#uExaminar").classList.contains("on"), MEW.tactica()); };
$("#mover").onclick = () => { vibrar(12); tecla("1"); };
$("#fin").onclick = e => { vibrar(20); tecla("F5"); elegida = armada = -1; const b = e.currentTarget; if (!b.classList.contains("gastado")) b.classList.add("va"); setTimeout(() => b.classList.remove("va"), 700); };
document.querySelectorAll("[data-pz]").forEach(e => e.innerHTML = dibujo(e.dataset.pz));

// textos fijos de index.html
if (IDIOMA !== "es") {
  const w = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT);
  while (w.nextNode()) { const n = w.currentNode, k = n.data.trim(); if (TX[k] && n.parentNode.tagName !== "SCRIPT") n.data = n.data.replace(k, TX[k]); }
  document.querySelectorAll("[aria-label],[alt]").forEach(e => ["aria-label", "alt"].forEach(a => { const k = e.getAttribute(a); if (k && TX[k]) e.setAttribute(a, TX[k]); }));
  document.title = "Mewgenics panel";
}

// arranque: hasta que llegue el primer turno, el panel descansa
aplicarAjustes(); despertar(); fuera();

// ----- Phase 4: AYN Thor DS Config Hub, customizable D-Pad shortcuts, Trackpad & Steam HUD -----
{
  const DS_MODES = ["main", "trackpad", "config", "steam"];
  const DPAD_OPTS = [
    ["mover", "Mover"],
    ["card", "Habilidades"],
    ["basic", "Ataque básico"],
    ["item", "Objetos"],
    ["fin", "Terminar turno"],
    ["pasivas", "Pasivas"],
  ];
  let dsModeIdx = 0;
  let cardIdx = -1;

  const dpadLabel = id => (DPAD_OPTS.find(o => o[0] === id) || DPAD_OPTS[0])[1];

  const profileLabel = p => ({ normal: "Normal", amoled: "AMOLED", eco_amoled: "Eco AMOLED", custom: "Custom" }[p] || "AMOLED");

  const syncConfigHub = () => {
    document.querySelectorAll(".cfg-dpad-btn").forEach(b => {
      const k = b.dataset.dir;
      const val = b.querySelector(".val");
      if (val) val.textContent = dpadLabel(AJ[k]);
    });
    const rs = $("#cfgRightStick");
    if (rs) {
      let on = false;
      try { on = !!(MEW.rightStickAimState && MEW.rightStickAimState()); } catch (e) {}
      rs.classList.toggle("on", on);
      rs.textContent = on ? "Stick der. apunta: ON" : "Stick der. apunta: OFF";
    }
    const ch = $("#cfgCleanHud");
    if (ch) {
      let on = false;
      try { on = !!(MEW.cleanHudState && MEW.cleanHudState()); } catch (e) {}
      ch.classList.toggle("on", on);
      ch.textContent = on ? "Sin HUD arriba: ON" : "Sin HUD arriba: OFF";
    }
    const az = $("#cfgAutoZoom");
    if (az) {
      let on = false;
      try { on = !!(MEW.combatZoomState && MEW.combatZoomState()); } catch (e) {}
      az.classList.toggle("on", on);
      az.textContent = on ? "Auto-zoom combate: ON" : "Auto-zoom combate: OFF";
    }
    const lp = $("#cfgLidPause");
    if (lp) {
      let on = true;
      try { on = MEW.lidAutoPauseState ? !!MEW.lidAutoPauseState() : true; } catch (e) {}
      lp.classList.toggle("on", on);
      lp.textContent = on ? "Auto-pausa tapa: ON" : "Auto-pausa tapa: OFF";
    }
    const ea = $("#cfgEcoAmoled");
    if (ea) {
      let p = panelProfile;
      try { if (MEW.panelProfileState) p = String(MEW.panelProfileState()); } catch (e) {}
      ea.classList.toggle("on", p !== "normal");
      ea.textContent = `Perfil panel: ${profileLabel(p)}`;
    }
  };

  mew.setPanelPower = (profile, amoledBg, dimSecs) => {
    panelProfile = profile || "amoled";
    ecoAmoled = panelProfile === "eco_amoled";
    if (typeof amoledBg === "boolean") AJ.amoled = amoledBg ? "si" : "no";
    if (typeof dimSecs === "number" && dimSecs >= 0) AJ.aten = String(dimSecs);
    localStorage.setItem("mewAjustes", JSON.stringify(AJ));
    aplicarAjustes();
    despertar();
    syncConfigHub();
  };
  mew.setEco = on => mew.setPanelPower(on ? "eco_amoled" : "amoled", true, on ? 15 : 60);
  try {
    if (MEW.panelPowerJson) {
      const s = JSON.parse(MEW.panelPowerJson());
      mew.setPanelPower(s.profile, s.amoledBg, s.dimSecs);
    } else if (MEW.ecoAmoledState) {
      mew.setEco(!!MEW.ecoAmoledState());
    }
  } catch (e) {}

  const setDsMode = idx => {
    dsModeIdx = ((idx % DS_MODES.length) + DS_MODES.length) % DS_MODES.length;
    const mode = DS_MODES[dsModeIdx];
    panel.classList.toggle("ds-trackpad", mode === "trackpad");
    panel.classList.toggle("ds-config", mode === "config");
    panel.classList.toggle("ds-steam", mode === "steam");
    $("#uTrackpad")?.classList.toggle("on", mode === "trackpad");
    $("#uConfig")?.classList.toggle("on", mode === "config" || mode === "steam");
    if (mode === "config") syncConfigHub();
    if (mode === "steam") renderSteamHud();
    if (mew.syncDpadState) mew.syncDpadState();
    despertar();
  };

  let shFilter = "all"; // "all" | "unlocked" | "locked"
  let shSort = "steam"; // "steam" | "progress" | "recent"
  const shRevealed = new Set();
  const escHtml = s => String(s == null ? "" : s).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");

  const SH_SVG_TROPHY = `<svg viewBox="0 0 24 24"><path fill="currentColor" d="M7 4h10v2h3v3a4 4 0 0 1-4 4h-.4a4.5 4.5 0 0 1-3.6 2.82V18h3v2H9v-2h3v-2.18A4.5 4.5 0 0 1 8.4 13H8a4 4 0 0 1-4-4V6h3V4zm-1 4v1a2 2 0 0 0 2 2V8H6zm12 0h-2v3a2 2 0 0 0 2-2V8z"/></svg>`;
  const SH_SVG_LOCK = `<svg viewBox="0 0 24 24"><path fill="currentColor" d="M18 8h-1V6a5 5 0 0 0-10 0v2H6a2 2 0 0 0-2 2v10a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V10a2 2 0 0 0-2-2zm-6 9a2 2 0 1 1 0-4 2 2 0 0 1 0 4zm3-9H9V6a3 3 0 0 1 6 0v2z"/></svg>`;
  const SH_SVG_EYE = `<svg viewBox="0 0 24 24"><path fill="currentColor" d="M12 5C7 5 2.73 8.11 1 12.5 2.73 16.89 7 20 12 20s9.27-3.11 11-7.5C21.27 8.11 17 5 12 5zm0 12.5a5 5 0 1 1 0-10 5 5 0 0 1 0 10zm0-8a3 3 0 1 0 0 6 3 3 0 0 0 0-6z"/></svg>`;

  $("#shSync")?.addEventListener("click", () => {
    vibrar(12);
    const sb = $("#shSync");
    if (sb) sb.classList.add("spinning");
    try { if (MEW.refreshSteamAchievements) MEW.refreshSteamAchievements(); } catch (e) {}
  });
  $("#shTest")?.addEventListener("click", () => {
    vibrar(12);
    try { if (MEW.testAchievementToast) MEW.testAchievementToast(); } catch (e) {}
  });

  const renderSteamHud = () => {
    let data = { loggedIn: false, unlocked: 0, total: 0, items: [] };
    try { if (MEW.steamHud) data = JSON.parse(MEW.steamHud()); } catch (e) {}
    const title = $("#shTitle"), badge = $("#shBadge"), stats = $("#shStats"), tabs = $("#shTabs"), list = $("#shList");
    const syncBtn = $("#shSync"), testBtn = $("#shTest");
    const items = data.items || [];
    const total = data.total || items.length;
    const unlocked = data.unlocked || items.filter(a => a.u).length;
    const locked = Math.max(0, total - unlocked);
    const pct = total > 0 ? Math.floor((unlocked * 100) / total) : 0;
    const perfect = total > 0 && unlocked >= total;

    if (title) title.textContent = data.loggedIn ? (data.persona || data.steamId) : T`Logros de Steam`;
    if (badge) {
      badge.textContent = data.loggedIn ? (data.cloud || T`Conectado`) : T`Modo offline`;
      badge.classList.toggle("online", !!data.loggedIn && !data.beta);
      badge.classList.toggle("beta", !!data.loggedIn && !!data.beta);
    }
    if (syncBtn) {
      syncBtn.hidden = !data.loggedIn;
      syncBtn.classList.remove("spinning");
      syncBtn.setAttribute("aria-label", T`Actualizar`);
    }
    if (testBtn) testBtn.setAttribute("aria-label", T`Probar aviso`);

    if (stats) {
      const sortLbl = shSort === "progress" ? T`Progreso` : (shSort === "recent" ? T`Recientes` : "Steam");
      stats.innerHTML = `<div class="sh-stats-top">`
        + `<span class="sh-count">${T`Logros`}: <b>${unlocked}</b> / ${total}</span>`
        + (perfect ? `<span class="sh-perfect-pill">★ ${T`Juego perfecto`}</span>` : "")
        + (data.beta ? `<span class="beta-pill">${T`BETA · Cloud bloqueado`}</span>` : "")
        + (items.length > 1 ? `<button class="sh-sort-btn" id="shSortBtn" type="button">${T`Orden`}: ${sortLbl} ▾</button>` : "")
        + `<span class="sh-pct${perfect ? " perfect" : ""}">${pct}%</span>`
        + `</div>`
        + `<div class="sh-bar"><div class="sh-bar-fill${perfect ? " perfect" : ""}" style="width:${pct}%"></div></div>`;
      $("#shSortBtn")?.addEventListener("click", () => {
        vibrar(10);
        shSort = shSort === "steam" ? "progress" : (shSort === "progress" ? "recent" : "steam");
        renderSteamHud();
      });
    }

    if (tabs) {
      tabs.innerHTML =
        `<button class="sh-tab${shFilter === "all" ? " on" : ""}" data-shf="all" type="button"><span>${T`Todos`}</span><span class="sh-tcnt">${total}</span></button>`
        + `<button class="sh-tab${shFilter === "unlocked" ? " on" : ""}" data-shf="unlocked" type="button"><span>${T`Desbloqueados`}</span><span class="sh-tcnt">${unlocked}</span></button>`
        + `<button class="sh-tab${shFilter === "locked" ? " on" : ""}" data-shf="locked" type="button"><span>${T`Pendientes`}</span><span class="sh-tcnt">${locked}</span></button>`;
      tabs.querySelectorAll("[data-shf]").forEach(btn => {
        btn.addEventListener("click", () => {
          vibrar(10);
          shFilter = btn.dataset.shf;
          renderSteamHud();
        });
      });
    }

    if (list) {
      let shown = shFilter === "unlocked" ? items.filter(a => a.u)
        : shFilter === "locked" ? items.filter(a => !a.u)
        : items.slice();
      if (shSort === "progress") {
        shown.sort((a, b) => {
          const pa = (!a.u && a.pm > 0) ? (a.pc || 0) / a.pm : -1;
          const pb = (!b.u && b.pm > 0) ? (b.pc || 0) / b.pm : -1;
          if (pb !== pa) return pb - pa;
          if (!!b.pm !== !!a.pm) return (b.pm ? 1 : 0) - (a.pm ? 1 : 0);
          if (!!a.u !== !!b.u) return (a.u ? 1 : 0) - (b.u ? 1 : 0);
          return (a.n || a.id).localeCompare(b.n || b.id);
        });
      } else if (shSort === "recent") {
        shown.sort((a, b) => {
          if (!!b.u !== !!a.u) return (b.u ? 1 : 0) - (a.u ? 1 : 0);
          if ((b.t || 0) !== (a.t || 0)) return (b.t || 0) - (a.t || 0);
          return (a.n || a.id).localeCompare(b.n || b.id);
        });
      }
      if (!items.length) {
        list.innerHTML = `<div class="sh-item empty-card">${SH_SVG_TROPHY}<b>${T`Sin logros en caché todavía`}</b><small>${T`Inicia sesión en Steam desde el lanzador para sincronizar logros y Cloud.`}</small></div>`;
      } else if (!shown.length) {
        list.innerHTML = `<div class="sh-item empty-card"><b>${T`Ningún logro en esta vista`}</b></div>`;
      } else {
        list.innerHTML = shown.map(a => {
          const isUnl = !!a.u;
          const isHidMasked = !!a.h && !isUnl && !shRevealed.has(a.id);
          const cls = isUnl ? "sh-item unlocked" : (isHidMasked ? "sh-item hidden-locked" : "sh-item locked");
          const badgeInner = (!isHidMasked && a.ic)
            ? `<img src="steam-icon/${encodeURIComponent(a.ic)}" alt="" draggable="false">`
            : (isUnl ? SH_SVG_TROPHY : (isHidMasked ? SH_SVG_EYE : SH_SVG_LOCK));
          const nm = isHidMasked ? T`Logro oculto` : (a.n || a.id);
          const desc = isHidMasked ? T`Toca para revelar los detalles` : (a.d || "");
          const dt = (isUnl && a.t) ? `<span class="sh-date">${T`Desbloqueado el ${new Date(a.t * 1000).toLocaleDateString()}`}</span>` : "";
          let progHtml = "";
          if (!isHidMasked && a.pm > 0) {
            const pc = Math.max(0, Math.min(a.pm, a.pc || 0));
            const pp = Math.round((pc * 100) / a.pm);
            progHtml = `<div class="sh-prog"><div class="sh-prog-bar"><div class="sh-prog-fill" style="width:${pp}%"></div></div><span class="sh-prog-txt">${pc} / ${a.pm}</span></div>`;
          }
          const tapAttr = (a.h && !isUnl) ? ` data-sh-hid="${escHtml(a.id)}"` : "";
          return `<div class="${cls}"${tapAttr}><div class="sh-badge">${badgeInner}</div><div class="sh-body"><b>${escHtml(nm)}</b>${desc ? `<small>${escHtml(desc)}</small>` : ""}${progHtml}${dt}</div></div>`;
        }).join("");
        list.querySelectorAll("[data-sh-hid]").forEach(el => {
          el.addEventListener("click", () => {
            vibrar(10);
            const id = el.getAttribute("data-sh-hid");
            if (shRevealed.has(id)) shRevealed.delete(id);
            else shRevealed.add(id);
            renderSteamHud();
          });
        });
      }
    }
  };
  mew.refreshSteam = () => { if (panel.classList.contains("ds-steam")) renderSteamHud(); };

  // Persistent logical key (NEVER breaks when pintarMano() rebuilds #mano/#bolsa DOM!)
  let dpadKey = null;

  const isVis = el => {
    if (!el || el.hidden) return false;
    const r = el.getBoundingClientRect();
    return r.width > 4 && r.height > 4 && getComputedStyle(el).visibility !== "hidden" && getComputedStyle(el).display !== "none";
  };

  /** Build deterministic, ordered rows matching the exact visual layout of the bottom screen. */
  const buildGrid = () => {
    const rows = [];
    if (panel.classList.contains("ds-trackpad")) {
      const b = [...document.querySelectorAll("#trackpad .tp-bar button")].filter(isVis).map((el, i) => ({ key: "tp:" + i, el }));
      if (isVis($("#tpClose"))) rows.push([{ key: "tpClose", el: $("#tpClose") }]);
      if (b.length) rows.push(b);
      return rows;
    }
    if (panel.classList.contains("ds-config")) {
      if (isVis($("#cfgClose"))) rows.push([{ key: "cfgClose", el: $("#cfgClose") }]);
      rows.push([{ key: "cfgU", el: $("#cfgDpadUp") }, { key: "cfgD", el: $("#cfgDpadDown") }].filter(x => isVis(x.el)));
      rows.push([{ key: "cfgL", el: $("#cfgDpadLeft") }, { key: "cfgR", el: $("#cfgDpadRight") }].filter(x => isVis(x.el)));
      rows.push([{ key: "cfgRS", el: $("#cfgRightStick") }, { key: "cfgCH", el: $("#cfgCleanHud") }, { key: "cfgAZ", el: $("#cfgAutoZoom") }].filter(x => isVis(x.el)));
      rows.push([{ key: "cfgZI", el: $("#cfgZoomIn") }, { key: "cfgZO", el: $("#cfgZoomOut") }, { key: "cfgLP", el: $("#cfgLidPause") }].filter(x => isVis(x.el)));
      rows.push([{ key: "cfgST", el: $("#cfgOpenSteam") }, { key: "cfgEA", el: $("#cfgEcoAmoled") }, { key: "cfgVS", el: $("#cfgOpenVisual") }].filter(x => isVis(x.el)));
      return rows.filter(r => r.length > 0);
    }
    if (panel.classList.contains("ds-steam")) {
      if (isVis($("#shClose"))) rows.push([{ key: "shClose", el: $("#shClose") }]);
      return rows;
    }
    if (panel.classList.contains("apuntando")) {
      const r = [];
      if (isVis($("#usar"))) r.push({ key: "usar", el: $("#usar") });
      if (isVis($("#cancelar"))) r.push({ key: "cancelar", el: $("#cancelar") });
      if (r.length) rows.push(r);
      return rows;
    }
    if (panel.classList.contains("enemigo")) return rows;

    // Row 0: Cat info header (Ficha, Pasivas, Estados)
    const r0 = [];
    if (isVis($("#sello"))) r0.push({ key: "sello", el: $("#sello") });
    if (isVis($("#pasivas"))) r0.push({ key: "pasivas", el: $("#pasivas") });
    if (isVis($("#estadosYo"))) r0.push({ key: "estados", el: $("#estadosYo") });
    if (r0.length) rows.push(r0);

    // Row 1 (and 1B if 3-4 cards): Attack cards in exact visual top/left order
    const cards = [...document.querySelectorAll("#mano button")].filter(isVis).map((el, i) => ({ key: "card:" + i, el }));
    if (cards.length <= 2) {
      if (cards.length) rows.push(cards);
    } else {
      rows.push(cards.slice(0, 2));
      rows.push(cards.slice(2));
    }

    // Row 2: Main bottom action bar (Basic attack, Items, Move, End Turn)
    const r2 = [];
    const basic = $("#bolsa .basico");
    if (isVis(basic)) r2.push({ key: "basic", el: basic });
    [...document.querySelectorAll("#bolsa button.trasto")].filter(isVis).forEach((el, i) => r2.push({ key: "item:" + i, el }));
    if (isVis($("#mover"))) r2.push({ key: "mover", el: $("#mover") });
    if (isVis($("#fin"))) r2.push({ key: "fin", el: $("#fin") });
    if (panel.classList.contains("izq")) r2.reverse();
    if (r2.length) rows.push(r2);
    return rows;
  };

  const findInGrid = (grid, key) => {
    for (let r = 0; r < grid.length; r++) {
      for (let c = 0; c < grid[r].length; c++) {
        if (grid[r][c].key === key) return { r, c, item: grid[r][c] };
      }
    }
    return null;
  };

  const paintFocus = () => {
    document.querySelectorAll(".thor-focus").forEach(x => x.classList.remove("thor-focus"));
    if (!dpadKey) return false;
    const grid = buildGrid();
    const hit = findInGrid(grid, dpadKey);
    if (hit) { hit.item.el.classList.add("thor-focus"); return true; }
    // Keep focus stable if the focused card temporarily disappeared: fall back gracefully
    if (dpadKey.startsWith("card:")) {
      const alt = findInGrid(grid, "card:0") || findInGrid(grid, "basic") || findInGrid(grid, "mover");
      if (alt) { dpadKey = alt.item.key; alt.item.el.classList.add("thor-focus"); return true; }
    }
    dpadKey = null;
    return false;
  };

  /**
   * Computes whether the bottom panel currently owns D-Pad:
   *  - TRUE when reading a bottom sheet (#hoja), overlay (#trackpad/#steamHud), armed confirm (#usar),
   *    or choosing an action on the player's turn (sel === "no").
   *  - FALSE while aiming a selected skill/Move on the top screen (sel !== "no" && !armado),
   *    enemy turn, or outside combat -> D-Pad passes 100% natively to Mewgenics!
   */
  mew.syncDpadState = () => {
    const sheetOpen = panel.classList.contains("leyendo");
    const overlayOpen = panel.classList.contains("ds-trackpad") || panel.classList.contains("ds-config") || panel.classList.contains("ds-steam");
    const isMyTurn = !!vivo && !!vivo.ahora && vivo.ahora.clave === "PLAYER_CAT_NAME" && !panel.classList.contains("enemigo");
    const armedConfirm = panel.classList.contains("apuntando") && isVis($("#usar"));
    const aimingOnTop = panel.classList.contains("apuntando") && !armedConfirm;
    const gameMovingOrAiming = isMyTurn && vivo.ahora.sel && vivo.ahora.sel !== "no" && !armedConfirm;

    const ownsDpad = sheetOpen || overlayOpen || armedConfirm || (isMyTurn && !aimingOnTop && !gameMovingOrAiming);
    if (!ownsDpad) {
      dpadKey = null;
      document.querySelectorAll(".thor-focus").forEach(x => x.classList.remove("thor-focus"));
    } else if (!sheetOpen) {
      paintFocus();
    }
    const engaged = ownsDpad && (sheetOpen || overlayOpen || armedConfirm || !!dpadKey);
    try { if (MEW.setDpadMode) MEW.setDpadMode(ownsDpad, engaged); } catch (e) {}
  };

  const resolveDpadShortcut = (grid, targetId) => {
    switch (targetId) {
      case "fin":     return findInGrid(grid, "fin");
      case "mover":   return findInGrid(grid, "mover");
      case "basic":   return findInGrid(grid, "basic");
      case "item":    return findInGrid(grid, "item:0") || findInGrid(grid, "basic");
      case "pasivas": return findInGrid(grid, "pasivas") || findInGrid(grid, "sello");
      case "card": {
        const usable = grid.flat().find(x => x.key.startsWith("card:") && !x.el.classList.contains("sin-mana"));
        return (usable ? findInGrid(grid, usable.key) : null) || findInGrid(grid, "card:0");
      }
      default: return null;
    }
  };

  mew.dpadClear = () => {
    dpadKey = null;
    document.querySelectorAll(".thor-focus").forEach(x => x.classList.remove("thor-focus"));
    mew.syncDpadState();
  };

  mew.dpadMove = (dx, dy) => {
    despertar();
    if (panel.classList.contains("leyendo")) {
      if (dy !== 0) $("#hDesc")?.scrollBy({ top: dy * 180, behavior: "smooth" });
      mew.syncDpadState();
      return;
    }
    if (panel.classList.contains("ds-steam")) {
      if (dy !== 0) {
        $("#shList")?.scrollBy({ top: dy * 180, behavior: "smooth" });
        mew.syncDpadState();
        return;
      }
      if (dx !== 0) {
        const order = ["all", "unlocked", "locked"];
        const cur = order.indexOf(shFilter);
        shFilter = order[((cur < 0 ? 0 : cur) + (dx > 0 ? 1 : -1) + order.length) % order.length];
        renderSteamHud();
        vibrar(8);
        mew.syncDpadState();
        return;
      }
    }
    const grid = buildGrid();
    if (!grid.length) { mew.dpadClear(); return; }

    let pos = dpadKey ? findInGrid(grid, dpadKey) : null;
    if (!pos) {
      // Respect user-customizable 4-way D-Pad shortcuts (defaults: Up=Mover, Down=Habilidades, Left=Terminar turno, Right=Ataque básico)
      let def = findInGrid(grid, "usar");
      if (!def && !panel.classList.contains("ds-config") && !panel.classList.contains("ds-trackpad") && !panel.classList.contains("ds-steam")) {
        const targetId = dy < 0 ? AJ.dpadUp : dy > 0 ? AJ.dpadDown : dx < 0 ? AJ.dpadLeft : AJ.dpadRight;
        def = resolveDpadShortcut(grid, targetId);
      }
      if (!def) def = findInGrid(grid, "card:0") || findInGrid(grid, "basic") || findInGrid(grid, "mover") || { r: 0, c: 0, item: grid[0][0] };
      dpadKey = def.item.key;
      paintFocus();
      mew.syncDpadState();
      vibrar(8);
      return;
    }

    let { r, c } = pos;
    if (dx !== 0) {
      const len = grid[r].length;
      c = ((c + (dx > 0 ? 1 : -1)) % len + len) % len;
    } else if (dy !== 0) {
      // Preserve horizontal proportion cleanly when moving between rows of different widths!
      const frac = grid[r].length > 1 ? c / (grid[r].length - 1) : 0.5;
      r = Math.max(0, Math.min(grid.length - 1, r + (dy > 0 ? 1 : -1)));
      c = grid[r].length > 1 ? Math.round(frac * (grid[r].length - 1)) : 0;
    }
    dpadKey = grid[r][c].key;
    paintFocus();
    mew.syncDpadState();
    vibrar(8);
  };

  mew.dpadConfirm = () => {
    despertar();
    if (panel.classList.contains("leyendo")) {
      cerrar();
      vibrar(10);
      return;
    }
    const grid = buildGrid();
    const hit = dpadKey ? findInGrid(grid, dpadKey) : null;
    if (!hit) { mew.dpadClear(); return; }
    const target = hit.item.el;
    const key = hit.item.key;
    const keepInPanel = key === "pasivas" || key === "sello" || key === "estados"
      || key.startsWith("tp") || key.startsWith("cfg") || key === "shClose";
    let ok = true;
    if (typeof target._act === "function") ok = target._act() !== false;
    else if (target.classList.contains("gastado")) { vibrar([10, 40, 10]); ok = false; }
    else target.click();
    if (!keepInPanel && ok) {
      dpadKey = null;
      document.querySelectorAll(".thor-focus").forEach(x => x.classList.remove("thor-focus"));
    }
    mew.syncDpadState();
  };

  mew.dpadCancel = () => {
    despertar();
    vibrar(8);
    if (menuRapido) { menuRapido = null; pintarFuera(); return; }
    if (panel.classList.contains("leyendo")) { cerrar(); return; }
    if (moviendoGato) { moviendoGato = null; pintarFuera(); return; }
    if (viendoMapa) { viendoMapa = false; pintarFuera(); return; }
    if (modoMover) { modoMover = false; pintarFuera(); return; }
    if (panel.classList.contains("ds-steam")) { setDsMode(2); return; }
    if (panel.classList.contains("ds-config") || panel.classList.contains("ds-trackpad")) { setDsMode(0); mew.dpadClear(); return; }
    if (panel.classList.contains("apuntando")) { soltarCarta(); mew.dpadClear(); return; }
    mew.dpadClear();
  };

  mew.cycleTab = dir => { vibrar(8); setDsMode(dsModeIdx + (dir < 0 ? -1 : 1)); mew.syncDpadState(); };
  mew.cycleCard = dir => {
    if (dsModeIdx !== 0) setDsMode(0);
    const btns = [...document.querySelectorAll("#mano button:not(.sin-mana), #bolsa .basico:not(.sin-mana), #bolsa button.trasto:not(.sin-mana)")];
    if (!btns.length) return;
    cardIdx = ((cardIdx + (dir < 0 ? -1 : 1)) % btns.length + btns.length) % btns.length;
    const target = btns[cardIdx];
    if (typeof target._act === "function") target._act();
    else target.click();
    dpadKey = null;
    mew.syncDpadState();
    despertar();
  };

  $("#uTrackpad")?.addEventListener("click", () => { vibrar(10); setDsMode(dsModeIdx === 1 ? 0 : 1); });
  $("#uConfig")?.addEventListener("click", () => { vibrar(10); setDsMode(dsModeIdx === 2 ? 0 : 2); });
  $("#tpClose")?.addEventListener("click", () => { vibrar(8); setDsMode(0); });
  $("#cfgClose")?.addEventListener("click", () => { vibrar(8); setDsMode(0); });
  $("#shClose")?.addEventListener("click", () => { vibrar(8); setDsMode(2); });
  $("#tpLeft")?.addEventListener("click", () => { vibrar(8); try { MEW.trackpadClick(1); } catch (e) {} });
  $("#tpRight")?.addEventListener("click", () => { vibrar(8); try { MEW.trackpadClick(3); } catch (e) {} });

  document.querySelectorAll(".cfg-dpad-btn").forEach(b => {
    b.addEventListener("click", () => {
      const k = b.dataset.dir;
      const curIdx = DPAD_OPTS.findIndex(o => o[0] === AJ[k]);
      const next = DPAD_OPTS[(curIdx + 1) % DPAD_OPTS.length][0];
      AJ[k] = next;
      localStorage.setItem("mewAjustes", JSON.stringify(AJ));
      vibrar(10);
      syncConfigHub();
    });
  });
  $("#cfgRightStick")?.addEventListener("click", () => { vibrar(12); try { if (MEW.rightStickAimToggle) MEW.rightStickAimToggle(); } catch (e) {} syncConfigHub(); });
  $("#cfgCleanHud")?.addEventListener("click", () => { vibrar(12); try { if (MEW.cleanHudToggle) MEW.cleanHudToggle(); } catch (e) {} syncConfigHub(); });
  $("#cfgAutoZoom")?.addEventListener("click", () => { vibrar(12); try { if (MEW.combatZoomToggle) MEW.combatZoomToggle(); } catch (e) {} syncConfigHub(); });
  $("#cfgZoomIn")?.addEventListener("click", () => { vibrar(8); try { MEW.trackpadWheel(1.0); } catch (e) {} });
  $("#cfgZoomOut")?.addEventListener("click", () => { vibrar(8); try { MEW.trackpadWheel(-1.0); } catch (e) {} });
  $("#cfgLidPause")?.addEventListener("click", () => { vibrar(12); try { if (MEW.lidAutoPauseToggle) MEW.lidAutoPauseToggle(); } catch (e) {} syncConfigHub(); });
  $("#cfgEcoAmoled")?.addEventListener("click", () => {
    vibrar(12);
    try {
      if (MEW.cyclePanelProfile) {
        const s = JSON.parse(MEW.cyclePanelProfile());
        mew.setPanelPower(s.profile, s.amoledBg, s.dimSecs);
        return;
      }
    } catch (e) {}
    const order = ["normal", "amoled", "eco_amoled"];
    const next = order[(order.indexOf(panelProfile) + 1) % order.length];
    mew.setPanelPower(next, next !== "normal", next === "eco_amoled" ? 15 : 60);
  });
  $("#cfgOpenSteam")?.addEventListener("click", () => { vibrar(10); setDsMode(3); });
  $("#cfgOpenVisual")?.addEventListener("click", () => { vibrar(10); setDsMode(0); abrirAjustes(); });

  const pad = $("#tpPad");
  if (pad) {
    const pts = new Map();
    let downAt = 0, moved = false, maxFingers = 0, wheelAccum = 0;
    pad.addEventListener("pointerdown", e => {
      pad.setPointerCapture(e.pointerId);
      pts.set(e.pointerId, { x: e.clientX, y: e.clientY });
      if (pts.size === 1) { downAt = Date.now(); moved = false; maxFingers = 1; wheelAccum = 0; }
      else if (pts.size > maxFingers) maxFingers = pts.size;
      despertar();
    });
    pad.addEventListener("pointermove", e => {
      const prev = pts.get(e.pointerId);
      if (!prev) return;
      const dx = e.clientX - prev.x, dy = e.clientY - prev.y;
      pts.set(e.pointerId, { x: e.clientX, y: e.clientY });
      if (Math.abs(dx) + Math.abs(dy) > 2) moved = true;
      if (pts.size >= 2) {
        wheelAccum += dy;
        if (Math.abs(wheelAccum) >= 28) {
          try { MEW.trackpadWheel(wheelAccum < 0 ? 1.0 : -1.0); } catch (err) {}
          wheelAccum = 0;
        }
      } else {
        try { MEW.trackpadMove(dx * 1.45, dy * 1.45); } catch (err) {}
      }
    });
    const endPtr = e => {
      pts.delete(e.pointerId);
      if (pts.size === 0 && !moved && Date.now() - downAt < 260) {
        try { MEW.trackpadClick(maxFingers >= 2 ? 3 : 1); } catch (err) {}
        vibrar(8);
      }
    };
    pad.addEventListener("pointerup", endPtr);
    pad.addEventListener("pointercancel", endPtr);
  }
}
// la letra cirílica es otro archivo y el navegador no la pide hasta que hace falta: se pide ya, o se mediría con otra
Promise.all([document.fonts.ready, document.fonts.load("20px TikaFont", IDIOMA === "ru" ? "aЖ" : "a")]).then(() => { ajustarFijos(); if (vivo) pintar(); });
