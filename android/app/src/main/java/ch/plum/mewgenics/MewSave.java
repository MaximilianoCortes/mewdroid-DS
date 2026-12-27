package ch.plum.mewgenics;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lee la partida guardada (SQLite del juego) para el panel de abajo fuera de combate: si estás en casa o de
 * aventura, día, comida, oro, jefe de la casa y los gatos de casa con su clase, características, cartas,
 * pasivas y objetos. Nunca abre el archivo del juego: lo copia a la caché de la app y abre la copia en solo lectura.
 *
 * Formato (visto en partidas reales, ver docs/second-screen.md):
 *  - properties(key, data): on_adventure, current_day, house_food, house_gold, next_house_boss, house_boss_countdown…
 *  - files('house_state'): u32 0, u32 n, y n × {u64 clave del gato, u64 largo, habitación, 3 double}.
 *  - cats(key, data): u32 tamaño + bloque LZ4. Dentro: nombre UTF-16 desde el byte 20; cadenas {u64 largo, texto};
 *    3 × 7 i32 (características base y dos tandas de bonus) 84 bytes antes de la cadena previa a «DefaultMove»;
 *    tras «DefaultMove», habilidades, pasivas, trastornos y objetos por su id, y la clase la última.
 *    Sexo: u32 8 bytes tras el nombre (0 macho, 1 hembra, 2 neutro).
 *  - files('pedigree'): tabla con registros {u64 gato, u64 madre, u64 padre, double endogamia} (−1 = sin padre).
 *    Se buscan por contenido; la endogamia del juego coincide con el coeficiente clásico (comprobado en 301 gatos).
 *  - files('adventure_state') (solo de aventura): u32 versión, u32 n y n gatos (u32 en 12 + 8·i).
 *  - files('chapter_map'): el primer «xxx.gon» es la zona de la aventura.
 *  - furniture(key, data): u32, {u64 largo, nombre}, u64, {u64 largo, habitación} ("" = guardado), posición…
 */
public final class MewSave {
    private MewSave() { }

    /** El archivo con ese nombre bajo pref/Glaiel Games/Mewgenics/<id>/saves, o null. Con varios <id>, el más reciente. */
    static File find(File userDir, String name) {
        File base = new File(userDir, "pref/Glaiel Games/Mewgenics");
        File best = null;
        File[] ids = base.listFiles();
        if (ids == null) return null;
        for (File id : ids) {
            File f = new File(new File(id, "saves"), name);
            if (f.isFile() && (best == null || f.lastModified() > best.lastModified())) best = f;
        }
        return best;
    }

    /**
     * Writes to `copy` the save in a form that Android's SQLite can read. The game's tables are STRICT (SQLite 3.37+), and
     * up to Android 13 the system's SQLite is older: it calls such a file corrupt, and then deletes it. In the copy
     * ") STRICT" becomes ")" and spaces in the schema (first pages): same length, so the file stays valid and the data
     * do not change. For reading only; the save itself is never touched.
     */
    public static void readableCopy(File sav, File copy) throws java.io.IOException {
        byte[] raw = Files.readAllBytes(sav.toPath());
        // "ANY" keeps a value as it came only in a STRICT table. In any other it means numeric affinity, and Android 14+
        // SQLite then rejects the Steam account text in properties.data as corrupt ("TEXT value in properties.data").
        blank(raw, "data ANY) STRICT", 5, 3);
        blank(raw, ") STRICT", 1, 7);
        Files.write(copy.toPath(), raw);
    }

    /** Spaces over `n` letters from the `from`th of each `text` in the tables' definitions, which are at the beginning. */
    private static void blank(byte[] raw, String text, int from, int n) {
        byte[] pat = text.getBytes(StandardCharsets.US_ASCII);
        int lim = Math.min(raw.length - pat.length, 65536);
        for (int i = 0; i <= lim; i++) {
            int j = 0;
            while (j < pat.length && raw[i + j] == pat[j]) j++;
            if (j == pat.length) java.util.Arrays.fill(raw, i + from, i + from + n, (byte) ' ');
        }
    }

    /** Lightweight campaign summary extracted from a read-only copy of a .sav file. */
    public static final class SlotProgress {
        public final long day;
        public final int cats;
        public final boolean parsed;
        SlotProgress(long day, int cats, boolean parsed) {
            this.day = day;
            this.cats = cats;
            this.parsed = parsed;
        }
        public boolean isUnplayed(long fileBytes) {
            if (fileBytes <= 4096L) return true;
            if (parsed) return day <= 0L && (cats == 0 || fileBytes <= 32768L);
            return fileBytes <= 32768L;
        }
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, SlotProgress> PROGRESS_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Reads campaign day and cat count safely via a temp copy in cacheDir, cached by path+size+mtime. */
    public static SlotProgress peekProgress(File sav, File cacheDir) {
        if (sav == null || !sav.isFile() || sav.length() < 16 || cacheDir == null) {
            return new SlotProgress(-1L, -1, false);
        }
        String key = sav.getAbsolutePath() + "|" + sav.length() + "|" + sav.lastModified();
        SlotProgress cached = PROGRESS_CACHE.get(key);
        if (cached != null) return cached;
        File work = new File(cacheDir, "peek_" + System.nanoTime() + ".db");
        SlotProgress res;
        try {
            readableCopy(sav, work);
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(work.getPath(), null,
                    SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
                long day = -1L;
                int cats = -1;
                try (Cursor c = db.rawQuery("SELECT data FROM properties WHERE key = 'current_day' LIMIT 1", null)) {
                    if (c.moveToFirst()) day = c.getLong(0);
                } catch (Exception ignored) { }
                try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM cats", null)) {
                    if (c.moveToFirst()) cats = c.getInt(0);
                } catch (Exception ignored) { }
                res = new SlotProgress(day, cats, day >= 0L || cats >= 0);
            }
        } catch (Throwable ignored) {
            res = new SlotProgress(-1L, -1, false);
        } finally {
            SQLiteDatabase.deleteDatabase(work);
        }
        if (PROGRESS_CACHE.size() > 32) PROGRESS_CACHE.clear();
        PROGRESS_CACHE.put(key, res);
        return res;
    }

    static String read(File sav, File cacheDir) {
        File copy = new File(cacheDir, "partida.db");
        SQLiteDatabase db = null;
        try {
            readableCopy(sav, copy);
            db = SQLiteDatabase.openDatabase(copy.getPath(), null, SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
            JSONObject out = new JSONObject();
            JSONObject props = new JSONObject();
            try (Cursor c = db.rawQuery("select key, data from properties", null)) {
                while (c.moveToNext()) {
                    String k = c.getString(0);
                    int t = c.getType(1);
                    if (t == Cursor.FIELD_TYPE_INTEGER) props.put(k, c.getLong(1));
                    else if (t == Cursor.FIELD_TYPE_FLOAT) props.put(k, c.getDouble(1));
                    else if (t == Cursor.FIELD_TYPE_STRING) props.put(k, c.getString(1));
                }
            }
            JSONObject p = new JSONObject();
            for (String k : new String[] { "on_adventure", "current_day", "house_food", "house_gold", "next_house_boss",
                    "house_boss_countdown", "adventure_coins", "adventure_food", "house_night" })
                if (props.has(k)) p.put(k, props.get(k));
            out.put("p", p);

            // equipo de aventura y zona
            java.util.Set<Long> equipo = new java.util.LinkedHashSet<>();
            byte[] as = blob(db, "select data from files where key='adventure_state'");
            if (as != null && as.length >= 8) {
                ByteBuffer b = ByteBuffer.wrap(as).order(ByteOrder.LITTLE_ENDIAN);
                int n = b.getInt(4);
                for (int i = 0; i < n && i < 8 && 12 + 8 * i + 4 <= as.length; i++) equipo.add((long) b.getInt(12 + 8 * i));
            }
            JSONArray eq = new JSONArray();
            for (long k : equipo) eq.put(k);
            out.put("equipo", eq);
            byte[] cm = blob(db, "select data from files where key='chapter_map'");
            if (cm != null) {
                String z = primeraGon(cm);
                if (z != null) out.put("zona", z);
            }
            // muebles colocados: [nombre, habitación]
            JSONArray mue = new JSONArray();
            try (Cursor c = db.rawQuery("select data from furniture", null)) {
                while (c.moveToNext()) {
                    byte[] f = c.getBlob(0);
                    if (f == null || f.length < 12) continue;
                    ByteBuffer b = ByteBuffer.wrap(f).order(ByteOrder.LITTLE_ENDIAN);
                    long nl = b.getLong(4);
                    if (nl <= 0 || nl > 80 || 12 + nl + 16 > f.length) continue;
                    int o = 12 + (int) nl + 8;
                    long rl = b.getLong(o);
                    if (rl <= 0 || rl > 40 || o + 8 + rl > f.length) continue;
                    mue.put(new JSONArray().put(new String(f, 12, (int) nl, StandardCharsets.US_ASCII))
                            .put(new String(f, o + 8, (int) rl, StandardCharsets.US_ASCII)));
                }
            }
            out.put("mue", mue);

            Map<Long, String> casa = new LinkedHashMap<>();
            byte[] hs = blob(db, "select data from files where key='house_state'");
            if (hs != null && hs.length >= 8) {
                ByteBuffer b = ByteBuffer.wrap(hs).order(ByteOrder.LITTLE_ENDIAN);
                int n = b.getInt(4), o = 8;
                for (int i = 0; i < n && o + 16 <= hs.length; i++) {
                    long k = b.getLong(o); long len = b.getLong(o + 8); o += 16;
                    if (len < 0 || o + len > hs.length) break;
                    casa.put(k, new String(hs, o, (int) len, StandardCharsets.US_ASCII));
                    o += (int) len + 24;
                }
            }
            JSONArray gatos = new JSONArray(), fuera = new JSONArray();
            java.util.Set<Long> todas = new java.util.HashSet<>();
            try (Cursor c = db.rawQuery("select key from cats", null)) { while (c.moveToNext()) todas.add(c.getLong(0)); }
            long maxKey = 0;
            for (long k : casa.keySet()) maxKey = Math.max(maxKey, k);
            JSONObject nom = new JSONObject();   // solo el nombre de los demás (para decir quiénes son los padres)
            try (Cursor c = db.rawQuery("select key, data from cats order by key desc", null)) {
                int otros = 0;
                while (c.moveToNext()) {
                    long k = c.getLong(0);
                    boolean enCasa = casa.containsKey(k);
                    if (!enCasa && otros >= 40 && !equipo.contains(k)) {   // de fuera de casa, los más recientes y el equipo
                        String n = nombre(c.getBlob(1));
                        if (n != null) nom.put(Long.toString(k), n);
                        continue;
                    }
                    JSONObject g = cat(c.getBlob(1));
                    if (g == null) continue;
                    g.put("k", k);
                    if (enCasa) { g.put("hab", casa.get(k)); gatos.put(g); } else { fuera.put(g); otros++; }
                }
            }
            out.put("casa", gatos);
            // padres y endogamia de todos los gatos: {clave: [madre, padre, endogamia]}
            JSONObject ped = new JSONObject();
            byte[] pg = blob(db, "select data from files where key='pedigree'");
            if (pg != null) {
                ByteBuffer b = ByteBuffer.wrap(pg).order(ByteOrder.LITTLE_ENDIAN);
                for (int o = 0; o + 32 <= pg.length; o += 8) {
                    long k = b.getLong(o), m = b.getLong(o + 8), f = b.getLong(o + 16);
                    if (!todas.contains(k) || ped.has(Long.toString(k))) continue;
                    if (!(m == -1 || todas.contains(m)) || !(f == -1 || todas.contains(f))) continue;
                    double e = b.getDouble(o + 24);
                    if (Double.isNaN(e) || e < 0 || e > 1.5) continue;
                    ped.put(Long.toString(k), new JSONArray().put(m).put(f).put(Math.round(e * 10000) / 10000.0));
                }
            }
            out.put("ped", ped);
            out.put("fuera", fuera);
            out.put("nom", nom);
            out.put("t", sav.lastModified());
            return out.toString();
        } catch (Throwable t) {
            Log.w("Mewgenics", "panel partida: " + t);
            return null;
        } finally {
            if (db != null) try { db.close(); } catch (Throwable ignored) { }
            copy.delete();
        }
    }

    /** Primera cadena {u64 largo, «….gon»} del mapa del capítulo, sin la extensión. */
    private static String primeraGon(byte[] x) {
        ByteBuffer b = ByteBuffer.wrap(x).order(ByteOrder.LITTLE_ENDIAN);
        for (int o = 0; o + 8 < x.length; o++) {
            long len = b.getLong(o);
            if (len >= 5 && len <= 40 && o + 8 + len <= x.length && printable(x, o + 8, (int) len)) {
                String t = new String(x, o + 8, (int) len, StandardCharsets.US_ASCII);
                if (t.endsWith(".gon")) return t.substring(0, t.length() - 4);
            }
        }
        return null;
    }

    private static byte[] blob(SQLiteDatabase db, String q) {
        try (Cursor c = db.rawQuery(q, null)) { return c.moveToFirst() ? c.getBlob(0) : null; }
    }

    private static JSONObject cat(byte[] raw) throws Exception {
        if (raw == null || raw.length < 8) return null;
        ByteBuffer rb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        int size = rb.getInt(0);
        if (size <= 24 || size > (1 << 20)) return null;
        byte[] x = lz4(raw, 4, size);
        if (x == null) return null;
        ByteBuffer b = ByteBuffer.wrap(x).order(ByteOrder.LITTLE_ENDIAN);
        int e = 20;
        while (e + 1 < x.length && (x[e] != 0 || x[e + 1] != 0)) e += 2;
        String name = new String(x, 20, e - 20, StandardCharsets.UTF_16LE).trim();
        // cadenas {u64 largo, texto}
        List<int[]> pos = new ArrayList<>();
        List<String> strs = new ArrayList<>();
        int o = 0;
        while (o + 8 < x.length) {
            long len = b.getLong(o);
            if (len >= 2 && len <= 48 && o + 8 + len <= x.length && printable(x, o + 8, (int) len)) {
                strs.add(new String(x, o + 8, (int) len, StandardCharsets.US_ASCII));
                pos.add(new int[] { o, (int) len });
                o += 8 + (int) len;
            } else o++;
        }
        // las 3 × 7 características van justo antes de la cadena que precede a «DefaultMove» (84 bytes antes)
        int dm = strs.indexOf("DefaultMove");
        if (dm < 1) return null;
        // De aventura puede haber cadenas de más justo antes (p. ej. «str», «Poison 2»): se prueba hacia atrás hasta
        // que las 21 cifras tengan sentido (base 1..30, bonus −30..30).
        int s = -1, hpEn = 0;
        for (int j = dm - 1; j >= 1 && j >= dm - 6 && s < 0; j--) {
            int c = pos.get(j)[0] - 84;
            if (c < 0) break;
            boolean ok = true;
            for (int i = 0; i < 21 && ok; i++) { int v = b.getInt(c + 4 * i); ok = i < 7 ? v >= 1 && v <= 30 : v >= -30 && v <= 30; }
            if (ok) { s = c; hpEn = pos.get(j)[0] + 8 + pos.get(j)[1]; }
        }
        if (s < 0) return null;
        // 3 × 7: base, mejoras y lesiones. El tercer bloque es la suma de todas sus lesiones (cada una resta 1 a una o dos
        // características; nunca es positivo y solo lo tienen los gatos lesionados: 93 de 304 en la partida real, 19-dic).
        JSONArray base = new JSONArray(), tot = new JSONArray(), lesv = new JSONArray();
        boolean lesionado = false;
        for (int i = 0; i < 7; i++) {
            int v0 = b.getInt(s + 4 * i), v1 = b.getInt(s + 28 + 4 * i), v2 = b.getInt(s + 56 + 4 * i);
            base.put(v0); tot.put(v0 + v1 + v2); lesv.put(v2); if (v2 < 0) lesionado = true;
        }
        // vida actual (de aventura): justo tras la cadena de la lesión, que no siempre mide lo mismo («none», «lck»,
        // «burned»…): contando bytes fijos, un gato lesionado salía con 0 («Ha caído», Bisso 44, 19-dic). 0x3FFFFFFF = sin daño
        // (visto en la partida antes y después de un combate: Shak 44, Halowee 24, Opera O 24)
        int hp = hpEn + 4 <= x.length ? b.getInt(hpEn) : -1;
        JSONArray rest = new JSONArray();
        // Las casillas dm+6…dm+9 son las habilidades con las que nació (lo que heredan sus crías): no las que usa. Suelen
        // repetir una activa, pero no siempre (en 18 de 321 gatos salía una carta de más: la de antes de mejorarla, etc.).
        for (int i = dm + 1; i < strs.size(); i++) {
            String t = strs.get(i);
            if ((i < dm + 6 || i > dm + 9) && !t.equals("None") && !t.equals("none")) rest.put(t);
        }
        // Tras la clase (última cadena, CatData+0xc10), según el guardado 0x14022fd73: u32 nivel (+0xc30), u64 (+0xc50), u64 día en
        // que nació (+0xc38), u64 día en que murió (+0xc40), en +28 la lista CatData+0x8 (u64 n y n bytes) y u32 etapa (+0xc34).
        // «Jubiladísimo»: 0x1400aec00, al elegir quién defiende la casa, rechaza al gato que tenga en esa lista algún valor < 9.
        int t = pos.get(pos.size() - 1)[0] + 8 + pos.get(pos.size() - 1)[1];
        // Justo tras esa lista, la etapa (0 → 1 → 2 con los días): a los viejos (2) el juego les pinta canas y arrugas.
        int def = -1, etapa = 0;
        if (t + 36 <= x.length) {
            long n = b.getLong(t + 28);
            if (n >= 0 && n <= 64 && t + 36 + n + 4 <= x.length) {
                def = 0; for (int i = 0; i < n; i++) if ((x[t + 36 + i] & 0xFF) < 9) def++;
                etapa = b.getInt(t + 36 + (int) n);
            }
        }
        // «Jubilado» (ya fue de aventura y no puede volver a salir): el bit 1 de los indicadores del gato (CatData+0xbf8),
        // que es lo que mira el juego para ponerle [img:retired] delante del nombre (0x1401faf3c) y para la pista de la
        // caja de jubilados (0x14020a29d). El guardado (0x14022f6cd) lo escribe tras el nombre: u64 cadena (vacía), u32 sexo
        // (+0x58), u32 (+0x5c) y u64 indicadores (+0xbf8), así que está 16 bytes tras el nombre.
        int jub = e + 24 <= x.length ? (int) ((b.getLong(e + 16) >> 1) & 1) : -1;
        // Tras DefaultMove: 5 activas + 4 de nacimiento y 4 casillas de pasivas/trastornos, cada una seguida de un u32
        // con su nivel (2 = mejorada); luego el equipo (5 casillas) hasta la clase, que es la última cadena.
        JSONArray pas = new JSONArray(), obj = new JSONArray();
        for (int j = dm + 10; j < Math.min(dm + 14, strs.size() - 1); j++) {
            String id = strs.get(j);
            if (id.equals("None") || id.equals("none")) continue;
            int fin = pos.get(j)[0] + 8 + pos.get(j)[1];
            pas.put(new JSONArray().put(id).put(fin + 4 <= x.length ? b.getInt(fin) : 1));
        }
        // Cada objeto: id, {u64 largo, texto} (casi siempre vacío), i32 usos (−1 = sin límite), i32 contador. Hay objetos
        // cuyos bonos son ese contador: el Meteorito vibrante da +3 a todo y pierde 1 por combate («str aux»).
        JSONObject aux = new JSONObject();
        for (int j = dm + 14; j < strs.size() - 1; j++) {
            String id = strs.get(j);
            if (id.equals("None") || id.equals("none")) continue;
            obj.put(id);
            int fin = pos.get(j)[0] + 8 + pos.get(j)[1];
            long nl = fin + 8 <= x.length ? b.getLong(fin) : -1;
            if (nl < 0 || nl > 64 || fin + 16 + nl > x.length) continue;
            int n = b.getInt(fin + 12 + (int) nl);
            if (n != 0 && n >= -99 && n <= 99) aux.put(id, n);
        }
        // lesión (al caer en combate: −1 a una característica al azar; ya va restada en «st»): la cadena justo antes
        // de DefaultMove, «none» si no tiene (str, dex, con, int, spd, cha, lck, burned, bleeding…)
        String les = null;
        if (dm >= 1) { String t0 = strs.get(dm - 1); if (t0.matches("[a-z]{3,10}") && !t0.equals("none")) les = t0; }
        JSONObject g = new JSONObject();
        int ip = piezas(b, strs, pos, dm);
        if (ip > 0) {
            JSONArray mut = partes(b, ip), dib = new JSONArray();
            if (mut.length() > 0) g.put("mut", mut);
            // para dibujarlo: textura, fila de palette.png del pelaje y la de su clase (−1 sin clase), y las 14 piezas
            // con la textura de cada una, en el orden de PARTES
            for (int i = 0; i < 3; i++) dib.put(b.getInt(ip - 12 + 4 * i));
            for (int i = 0; i < 14; i++) dib.put(b.getInt(ip + 20 * i)).put(b.getInt(ip + 20 * i + 4));
            if (etapa == 2) dib.put(b.getInt(ip + 280)).put(b.getInt(ip + 284));   // sus canas y sus arrugas (1 a 10)
            g.put("dib", dib);
        }
        g.put("n", name);
        g.put("pas", pas);
        g.put("obj", obj);
        if (aux.length() > 0) g.put("aux", aux);
        if (les != null) g.put("les", les);
        if (lesionado) g.put("lesv", lesv);
        if (e + 12 <= x.length) g.put("sx", b.getInt(e + 8));   // 0 macho, 1 hembra, 2 neutro
        // día en que nació: 12 bytes tras la clase. El juego lo trata como gatito (no puede ir de aventura)
        // mientras día actual − nacimiento ≤ 1 (L_0001400D3130)
        if (t + 16 <= x.length) g.put("nac", b.getInt(t + 12));
        // y 8 bytes después, el día en que murió (−1 = vive): su cuerpo sigue en casa hasta que lo quitas
        if (t + 24 <= x.length && b.getInt(t + 20) > 0) g.put("mue", b.getInt(t + 20));
        // nivel: u32 justo tras la clase (Opera O 2, Shak 1, Halowee 1, como en el mapa del juego)
        if (t + 4 <= x.length) { int nv = b.getInt(t); if (nv >= 1 && nv <= 99) g.put("nv", nv); }
        g.put("jub", jub);
        g.put("def", def);
        g.put("cl", strs.get(strs.size() - 1));
        g.put("base", base);
        g.put("st", tot);
        if (hp >= 0 && hp < 1000) g.put("hp", hp); else if (hp == 0x3FFFFFFF) g.put("hp", -1);
        g.put("s", rest);
        return g;
    }

    // Partes del cuerpo: 14 × 20 bytes {i32 id, u32 textura, u32, u32 marca, u32} justo antes de 2 u32 y la voz del
    // gato («male5», «female45», «spidercat»…), y la textura del pelaje 12 bytes antes de la lista. Las mutaciones
    // (id ≥ 300) y los defectos (id < 0, p. ej. −2 = sin cejas) cambian características (data/mutations/*.gon);
    // cada «tipo:id» cuenta una vez aunque esté en las dos patas u ojos (Ambrosa: patas 431 → +2 suerte −1 destreza,
    // Opera O: uniceja 702 → −1 inteligencia; comprobado con la ficha del juego). Leído en las 301 fichas de la partida.
    private static final String[] PARTES = { "body", "head", "tail", "legs", "legs", "legs", "legs",
            "eyes", "eyes", "eyebrows", "eyebrows", "ears", "ears", "mouth" };

    /** Dónde empieza la lista de piezas, o −1. */
    private static int piezas(ByteBuffer b, List<String> strs, List<int[]> pos, int hasta) {
        for (int j = 0; j < hasta && j < strs.size(); j++) {
            int p = pos.get(j)[0];
            if (p > 0x400) break;
            int o = p - 8 - 280;
            if (o < 12 || !strs.get(j).matches("[a-z][a-z0-9_]{2,23}")) continue;
            boolean ok = true;
            for (int k = 0; k < 14 && ok; k++) {
                int q = o + 20 * k, id = b.getInt(q);
                ok = id >= -10 && id < 5000 && ent(b, q + 4, 5000) && ent(b, q + 8, 5000) && ent(b, q + 12, 100) && ent(b, q + 16, 100);
            }
            if (ok) return o;
        }
        return -1;
    }

    private static JSONArray partes(ByteBuffer b, int o) {
        java.util.LinkedHashSet<String> v = new java.util.LinkedHashSet<>();
        int tx = b.getInt(o - 12);
        if (tx >= 300 || tx < 0) v.add("texture:" + tx);
        for (int k = 0; k < 14; k++) { int id = b.getInt(o + 20 * k); if (id >= 300 || id < 0) v.add(PARTES[k] + ":" + id); }
        JSONArray out = new JSONArray();
        for (String s : v) out.put(s);
        return out;
    }

    private static boolean ent(ByteBuffer b, int q, int max) { int v = b.getInt(q); return v >= 0 && v < max; }

    private static String nombre(byte[] raw) {
        if (raw == null || raw.length < 8) return null;
        int size = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).getInt(0);
        if (size <= 24 || size > (1 << 20)) return null;
        byte[] x = lz4(raw, 4, size);
        if (x == null) return null;
        int e = 20;
        while (e + 1 < x.length && (x[e] != 0 || x[e + 1] != 0)) e += 2;
        return new String(x, 20, e - 20, StandardCharsets.UTF_16LE).trim();
    }

    private static boolean printable(byte[] x, int o, int n) {
        for (int i = 0; i < n; i++) { int c = x[o + i] & 0xFF; if (c < 32 || c > 126) return false; }
        return true;
    }

    /** Bloque LZ4 (sin marco). */
    private static byte[] lz4(byte[] src, int o, int size) {
        byte[] out = new byte[size];
        int d = 0;
        try {
            while (o < src.length) {
                int t = src[o++] & 0xFF, lit = t >>> 4;
                if (lit == 15) { int v; do { v = src[o++] & 0xFF; lit += v; } while (v == 255); }
                System.arraycopy(src, o, out, d, lit); o += lit; d += lit;
                if (o >= src.length || d >= size) break;
                int off = (src[o] & 0xFF) | ((src[o + 1] & 0xFF) << 8); o += 2;
                int m = t & 15;
                if (m == 15) { int v; do { v = src[o++] & 0xFF; m += v; } while (v == 255); }
                m += 4;
                for (int i = 0; i < m; i++, d++) out[d] = out[d - off];
            }
        } catch (RuntimeException e) { return null; }
        return out;
    }
}
