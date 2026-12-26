// Dibuja los gatos de la partida con sus propias piezas, pelaje y colores, y los mueve con las animaciones 2D del juego.
// Los datos salen de arte/ (panelkit/src/art.rs): cada pieza en grises; aquí se tiñen con la fila de la paleta del gato.
// Cada parte se pinta una sola vez en un lienzo pequeño; animar es recolocar esos lienzos, así que cuesta muy poco.

const P_ = { cuerpo: 0, cabeza: 1, cola: 2, pata: 3 };   // sitio en g.dib: 3 + 2 × pieza
const HUECO = {}, ENCARGO = {};                          // piezas cargadas · archivos pedidos

// cada archivo de arte/ llama aquí: idx = {número de pieza: puesto en la lista}
function TROZO(parte, idx, lista) { const h = HUECO[parte] || (HUECO[parte] = {}); for (const n in idx) h[n] = lista[idx[n]]; }

function traer(parte, n) {
  if (!(n > 0)) return null;
  const f = `${parte}-${Math.floor((n - 1) / TROZO_N)}`;
  return ENCARGO[f] || (ENCARGO[f] = new Promise(ok => {
    const s = document.createElement("script");
    s.src = `arte/${f}.js`; s.onload = ok; s.onerror = ok; document.head.append(s);
  }));
}
const pieza = (parte, n) => (HUECO[parte] || {})[n] || null;

const tono = (c, fila) => typeof c === "number" ? "#" + PALETA[fila].substr(c * 6, 6) : c;

// pinta una pieza (en décimas de píxel) sobre un contexto ya colocado
function trazar(x, ops, fila, pelo) {
  if (!ops) return;
  for (const o of ops) {
    const c = o[0];
    if (Array.isArray(o) && o.length === 4 && typeof o[1] === "number" && typeof c === "number") continue;   // la caja
    if (c === "c") { x.save(); x.clip(new Path2D(o[1])); }
    else if (c === "z") x.restore();
    else if (c === "t") { if (pelo) { x.save(); x.transform(o[1], o[2], o[3], o[4], o[5], o[6]); trazar(x, pelo, fila, null); x.restore(); } }
    else if (o.length === 3) { x.strokeStyle = tono(c, fila); x.lineWidth = o[2]; x.lineCap = x.lineJoin = "round"; x.stroke(new Path2D(o[1])); }
    else { x.fillStyle = tono(c, fila); x.fill(new Path2D(o[1]), "evenodd"); }
  }
}
const cajaDe = ops => ops && ops[0] && typeof ops[0][0] === "number" && ops[0].length === 4 && typeof ops[0][1] === "number" ? ops[0] : null;

function lienzo(x, y, w, h, e, pintar) {
  const c = document.createElement("canvas");
  c.width = Math.max(1, Math.ceil(w / 10 * e) + 2); c.height = Math.max(1, Math.ceil(h / 10 * e) + 2);
  const k = c.getContext("2d");
  k.setTransform(e / 10, 0, 0, e / 10, 1 - x / 10 * e, 1 - y / 10 * e);
  pintar(k);
  return { c, x: x / 10 - 1 / e, y: y / 10 - 1 / e, w: c.width / e, h: c.height / e };
}

// ----- un gato con sus partes ya pintadas a una escala -----
// dib = [textura, paleta, paleta de clase, (pieza, textura) × 14: cuerpo, cabeza, cola, 4 patas, 2 ojos, 2 cejas, 2 orejas, boca, y si es viejo: canas, arrugas]
const VESTUARIO = new Map();
function vestido(g, e) {
  const puesto = (g.puesto || []).join(), clave = g.dib.join() + "|" + puesto + "|" + e;
  let v = VESTUARIO.get(clave);
  if (v) { VESTUARIO.delete(clave); VESTUARIO.set(clave, v); return v; }
  v = { listo: false, e, d: g.dib, fila: g.dib[2] >= 0 ? g.dib[2] : g.dib[1], puesto: g.puesto || [], partes: [], caras: {} };
  if (!PALETA[v.fila]) v.fila = 0;
  const d = v.d, id = i => d[3 + 2 * i], tx = i => d[4 + 2 * i], pide = [];
  const p = (parte, i, pelo = true) => { pide.push(traer(parte, id(i))); if (pelo) pide.push(traer("pelo-" + parte, tx(i))); };
  p("cuerpo", 0); p("cabeza", 1); p("cola", 2); for (const i of [3, 4, 5, 6]) p("pata", i);
  p("ojo", 7, false); p("ojod", 8, false); p("cerrado", 7, false); p("cerradod", 8, false);
  p("ceja", 9, false); p("ceja", 10, false); p("oreja", 11); p("oreja", 12); p("boca", 13, false);
  if (d[31]) pide.push(traer("canas", d[31]), traer("arrugas", d[32]));
  for (const [parte, n] of v.puesto) pide.push(traer(parte, n), traer(parte + "b", n));
  v.carga = Promise.all(pide).then(() => { v.listo = true; });
  VESTUARIO.set(clave, v);
  if (VESTUARIO.size > 90) VESTUARIO.delete(VESTUARIO.keys().next().value);
  return v;
}
// partes 0-5: cola, cuerpo, pata de atrás ×2, pata de delante ×2 (como en ANI)
const DE_ANI = [["cola", 2], ["cuerpo", 0], ["pata", 3], ["pata", 4], ["pata", 5], ["pata", 6]];
function parteDe(v, k) {
  if (v.partes[k] !== undefined) return v.partes[k];
  const [parte, i] = DE_ANI[k], ops = pieza(parte, v.d[3 + 2 * i]), b = cajaDe(ops);
  return v.partes[k] = b ? lienzo(...b, v.e, x => trazar(x, ops, v.fila, pieza("pelo-" + parte, v.d[4 + 2 * i]))) : null;
}
// la cabeza entera, con la cara hacia un lado (como el juego cuando anda) o de frente, y los ojos abiertos o cerrados
const SOBRE_OJO = -140;   // las cejas van por encima del ojo
function caraDe(v, frente, cerrados) {
  const clave = frente + "|" + cerrados;
  if (v.caras[clave]) return v.caras[clave];
  const d = v.d, n = i => d[3 + 2 * i], s = CABEZA[n(1) - 1] || CABEZA[0], fx = frente ? 0 : 100, fy = 60;
  return v.caras[clave] = lienzo(-1300, -1600, 2600, 2400, v.e, x => {
    const en = (j, ops, o = {}) => {
      if (!ops || s[2 * j] == null) return;
      x.save(); x.translate(s[2 * j] + (o.dx || 0), s[2 * j + 1] + (o.dy || 0));
      if (o.espejo) x.scale(-1, 1);
      trazar(x, ops, v.fila, o.pelo); x.restore();
    };
    const pon = (nombre, j, o) => { for (const [parte, f] of v.puesto) if (parte === nombre.replace(/b$/, "")) en(j, pieza(nombre, f), o); };
    pon("gorrob", 5); pon("collarb", 6); pon("gafasb", 7, { dx: fx });
    en(0, pieza("oreja", n(11)), { pelo: pieza("pelo-oreja", d[4 + 22]) });
    en(1, pieza("oreja", n(12)), { pelo: pieza("pelo-oreja", d[4 + 24]), espejo: true });
    x.save(); x.translate(0, 30); const pelo = pieza("pelo-cabeza", d[4 + 2]) || [];
    trazar(x, pieza("cabeza", n(1)), v.fila, d[31] ? [...pelo, ...(pieza("canas", d[31]) || []), ...(pieza("arrugas", d[32]) || [])] : pelo); x.restore();
    const cara = { dx: fx, dy: fy };
    en(2, cerrados ? pieza("cerrado", n(7)) || pieza("ojo", n(7)) : pieza("ojo", n(7)), cara);
    en(3, cerrados ? pieza("cerradod", n(8)) || pieza("ojod", n(8)) : pieza("ojod", n(8)), { ...cara, espejo: true });
    en(2, pieza("ceja", n(9)), { dx: fx, dy: fy + SOBRE_OJO }); en(3, pieza("ceja", n(10)), { dx: fx, dy: fy + SOBRE_OJO, espejo: true });
    en(4, pieza("boca", n(13)), cara);
    pon("collar", 6); pon("gafas", 7, { dx: fx }); pon("gorro", 5);
  });
}

// un fotograma de cuerpo entero. x: contexto colocado en el suelo, entre las patas (unidades del juego)
const CORONA_2D = new Path2D("M-30 0V-34L-14-18 0-46 14-18 30-34V0Z");
function dibujarGato(x, v, ani, f, guino, corona) {
  const fila = (ANI[ani] || ANI.neutral)[f % (ANI[ani] || ANI.neutral).length];
  for (let i = 0; i < fila.length; i += 7) {
    const k = fila[i], l = k < 6 ? parteDe(v, k) : caraDe(v, k > 7, k % 2 === 1 || guino);
    if (!l) continue;
    x.save(); x.transform(fila[i + 1] / 100, fila[i + 2] / 100, fila[i + 3] / 100, fila[i + 4] / 100, fila[i + 5] / 10, fila[i + 6] / 10);
    x.drawImage(l.c, l.x, l.y, l.w, l.h);
    if (corona && k > 5) {   // el mejor del combate: la corona va pegada a la cabeza
      const s = CABEZA[v.d[5] - 1] || CABEZA[0]; x.translate((s[10] || 0) / 10, (s[11] == null ? -700 : s[11]) / 10 + 4); x.rotate(.08);
      x.fillStyle = "#e8c65a"; x.strokeStyle = "#000"; x.lineWidth = 6; x.lineJoin = "round"; x.fill(CORONA_2D); x.stroke(CORONA_2D);
    }
    x.restore();
  }
}

// ----- los <canvas class="gato"> de la página -----
// data-k: clave en GATOS · data-pose: animación · data-busto: solo la cara · data-izq: mira a la izquierda · data-esc
const GATOS = {};          // clave → { dib, puesto }
const ACTORES = new Map(); // canvas → lo que está haciendo
const QUIETO = matchMedia("(prefers-reduced-motion: reduce)");
// lo que hace de vez en cuando cada postura, y por dónde pasa para hacerlo
const RATOS = {
  standingIdle: ["licking", "stretch", "scratching", "buttWiggle", "hairballCough"],
  sittingIdle: ["sittingToStanding,cleanSelf,standingToSitting", "sittingToStanding,stretch,standingToSitting", "sittingToLaying,layingIdle,layingToSitting"],
  layingIdle: ["layingToSitting,sittingIdle,sittingToLaying", "layingToStanding,playfulRoll,standingToLaying"],
  proudIdle: ["buttWiggle", "stretch"], angryIdle: ["hissing", "swat"], oldIdle: ["hairballCough"],
};
const azar = n => Math.floor(Math.random() * n);

const vistos = new IntersectionObserver(es => es.forEach(e => { const a = ACTORES.get(e.target); if (a) { a.visible = e.isIntersecting; if (a.visible) { a.sucio = true; seguirLatido(); } } }), { rootMargin: "60px" });

function vestirGatos(raiz) { raiz.querySelectorAll("canvas.gato").forEach(c => ponGato(c, c.dataset.k)); }
// pone (o cambia) el gato de un canvas; si ya es ese mismo, lo deja como está para no cortarle la animación
function ponGato(c, k) {
  const g = GATOS[k];
  if (!g || !g.dib) { c.hidden = true; return; }
  c.hidden = false; c.dataset.k = k;
  const e = +c.dataset.esc || 1, v = vestido(g, e), ya = ACTORES.get(c);
  if (ya && ya.v === v) { seguirLatido(); return; }
  const a = { c, x: c.getContext("2d"), v, e, k: 1, dx: 0, pose: c.dataset.pose || "standingIdle", cola: [], f: azar(60), visible: true, sucio: true,
    guino: 0, busto: c.dataset.busto !== undefined, izq: c.dataset.izq !== undefined, fijo: c.dataset.fijo !== undefined, rato: 60 + azar(260) };
  ACTORES.set(c, a); vistos.observe(c);
  v.carga.then(() => { if (ACTORES.get(c) !== a || !c.isConnected) return; if (!a.busto) encuadrar(a); pintarActor(a); c.classList.add("ya"); seguirLatido(); });
}
// centra al gato en su canvas y lo encoge un poco si no cabe (hay colas enormes). Se mide pintándolo pequeño una vez
const MEDIDO = new Map(), PROBETA = document.createElement("canvas"); PROBETA.width = 160; PROBETA.height = 110;
function medida(v, pose) {
  const clave = v.d.join() + "|" + v.puesto + "|" + pose; let m = MEDIDO.get(clave);
  if (m) return m;
  const x = PROBETA.getContext("2d", { willReadFrequently: true }), q = .25;
  x.setTransform(1, 0, 0, 1, 0, 0); x.clearRect(0, 0, 160, 110); x.setTransform(q, 0, 0, q, 80, 95);
  dibujarGato(x, v, pose, 0, false);
  const p = x.getImageData(0, 0, 160, 110).data; let a = 160, b = 0, arriba = 110, abajo = 0;
  for (let j = 0; j < 110; j++) for (let i = 0; i < 160; i++) if (p[(j * 160 + i) * 4 + 3] > 60) { if (i < a) a = i; if (i > b) b = i; if (j < arriba) arriba = j; if (j > abajo) abajo = j; }
  m = b > a ? [(a - 80) / q, (b + 1 - 80) / q, (arriba - 95) / q, (abajo + 1 - 95) / q] : [-60, 60, -120, 0];
  MEDIDO.set(clave, m); if (MEDIDO.size > 300) MEDIDO.delete(MEDIDO.keys().next().value);
  return m;
}
function encuadrar(a) {
  const [x0, x1, y0] = medida(a.v, a.pose), w = a.c.width / a.e - 10, h = a.c.height / a.e - (+a.c.dataset.suelo || 8) - 6;
  a.k = Math.min(1, w / (x1 - x0), h / -y0); a.dx = -(x0 + x1) / 2;
}
// una acción suelta (tocarlo, cogerlo…): lista de animaciones separadas por comas
function actuar(c, acciones) { const a = ACTORES.get(c); if (a) { a.cola = acciones.split(","); a.f = 0; a.guino = 0; if (!relojLatido) relojLatido = setInterval(latido, 100); } }

function pintarActor(a) {
  const { c, x, v, e } = a;
  if (!v.listo) return;
  x.setTransform(1, 0, 0, 1, 0, 0); x.clearRect(0, 0, c.width, c.height);
  if (a.busto) {
    x.setTransform(a.izq ? -e : e, 0, 0, e, c.width / 2, 0);
    const l = caraDe(v, a.frente || false, a.guino > 0);
    x.translate(a.frente ? 0 : -4, c.height / e * .6 + (a.bote || 0));
    x.drawImage(l.c, l.x, l.y, l.w, l.h);
  } else {
    const s = e * a.k; x.setTransform(a.izq ? -s : s, 0, 0, s, c.width / 2, c.height - (+c.dataset.suelo || 8) * e);
    x.translate(a.dx, 0); dibujarGato(x, v, a.cola[0] || a.pose, a.f, a.guino > 0, c.dataset.corona !== undefined);
  }
  a.sucio = false;
}

let animar = true;   // ajuste «Gatos animados»
let relojLatido = 0;
function latidoParado() {
  return QUIETO.matches || !animar || document.hidden || panel.classList.contains("atenuado") || panel.classList.contains("leyendo-encima");
}
function pararLatido() { if (relojLatido) { clearInterval(relojLatido); relojLatido = 0; } }
function seguirLatido() {
  if (!relojLatido && ACTORES.size && !latidoParado()) relojLatido = setInterval(latido, 100);
}
function latido() {
  const parado = latidoParado();
  let activos = 0;
  for (const [c, a] of ACTORES) {
    if (!c.isConnected) { ACTORES.delete(c); vistos.unobserve(c); continue; }
    if (!a.visible || !a.v.listo) continue;
    if (parado && !a.cola.length) { if (a.sucio) { a.guino = 0; pintarActor(a); } continue; }
    activos++;
    if (a.busto) {   // la cara solo parpadea
      if (a.guino > 0) { if (--a.guino === 0) pintarActor(a); } else if (azar(36) === 0) { a.guino = 2; pintarActor(a); } else if (a.sucio) pintarActor(a);
      continue;
    }
    if (a.fijo && !a.cola.length) { if (a.sucio) pintarActor(a); continue; }
    a.f++;
    const ani = a.cola[0] || a.pose, n = (ANI[ani] || ANI.neutral).length;
    if (a.f >= n) { a.f = 0; if (a.cola.length) a.cola.shift(); }
    if (a.guino > 0) a.guino--; else if (azar(34) === 0) a.guino = 2;
    if (!a.cola.length && --a.rato <= 0) { const r = RATOS[a.pose]; a.rato = 180 + azar(280); if (r) { a.cola = r[azar(r.length)].split(","); a.f = 0; } }
    pintarActor(a);
  }
  if (!ACTORES.size || (parado && !activos)) pararLatido();
}
document.addEventListener("visibilitychange", () => document.hidden ? pararLatido() : seguirLatido());

// ----- interfaz del juego en vectorial -----
// <span class="pz"> con una pieza de PIEZA; sus grises se tiñen con --g0…--g15 (ver teñir)
function dibujo(nombre, cls = "") {
  const p = PIEZA[nombre]; if (!p) return "";
  return `<svg class="pz ${cls}" viewBox="${p[0] - 30} ${p[1] - 30} ${p[2] + 60} ${p[3] + 60}" aria-hidden="true">${p[4]}</svg>`;
}
function tintes(fila) { const p = PALETA[fila] || PALETA[0]; let s = ""; for (let i = 0; i < 16; i++) s += `--g${i}:#${p.substr(i * 6, 6)};`; return s; }
