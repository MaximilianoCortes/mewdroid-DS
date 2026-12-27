// MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
// SPDX-License-Identifier: GPL-3.0-or-later
//! The panel's texts in one language: abilities, items, passives, enemies, classes, statuses, furniture and events.

use crate::events::Words;
use crate::gpak::Gpak;
use crate::stats;
use crate::text::{translations, untag, Gon};
use serde_json::{json, Map, Value};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::path::{Path, PathBuf};

/// name, colour of its collar (sprite ClassCollar of ui.swf)
pub const CLASSES: [(&str, &str); 14] = [
    ("Fighter", "#B17373"), ("Hunter", "#425D3D"), ("Mage", "#787899"), ("Medic", "#FDFDFD"), ("Tank", "#857348"), ("Thief", "#FFFBB5"),
    ("Monk", "#787878"), ("Butcher", "#AC4457"), ("Druid", "#5B4237"), ("Tinkerer", "#97DFCB"), ("Necromancer", "#3E3A3D"),
    ("Psychic", "#645379"), ("Jester", "#FFFAFF"), ("Colorless", "#909090"),
];

/// Emblem of a card, as in the game: what the ability says or, if it says nothing, that of its template.
const EMBLEMS: [(&str, &str); 7] = [
    ("movement", "move teleport swap leave return jump_move"), ("spawn", "spawn"), ("buff", "self_buff multihit_self_buff"),
    ("melee", "melee_attack melee_spell dash_attack trample_dash jump_attack tile_targeted_melee_attack"),
    ("ranged", "ranged_attack lobbed_attack throw_attack straightshot_attack laser"), ("magic", "spell"), ("debuff", "targeted_status"),
];

/// The panel's languages and their columns in combined.csv: the game's European ones (the others get English).
pub const LANGUAGES: [(&str, &str); 7] = [("es", "sp"), ("en", "en"), ("fr", "fr"), ("de", "de"), ("it", "it"), ("pt", "pt-br"), ("ru", "ru")];

/// What the game's data says, whatever the language.
pub struct Data {
    /// combined.csv and, in the Butch Jobs beta, butchquests_dlc.csv
    csv: Vec<String>,
    abilities: BTreeMap<String, Gon>,
    items: BTreeMap<String, Gon>,
    passives: BTreeMap<String, Gon>,
    characters: Vec<(String, Gon)>,
    statuses: Gon,
    cats: Gon,
    palettes: HashMap<String, i64>,
    furniture: Gon,
    injuries: Gon,
    events: Vec<Gon>,
    mutations: Vec<(String, Gon)>,
    stat_mods: (Map<String, Value>, Vec<String>),
    mods: Vec<Mod>,
    /// label of AbilityIcon -> frame
    icons: HashMap<String, usize>,
    /// the same for PassiveIcon
    passive_icons: HashMap<String, usize>,
}

struct Mod {
    dir: PathBuf,
    csv: Vec<String>,
    classes: Vec<Gon>,
    abilities: Vec<Gon>,
    passives: Vec<Gon>,
    characters: Vec<Gon>,
    statuses: Vec<Gon>,
    info: Value,
}

/// Drawings that the texts mention.
#[derive(Default)]
pub struct Wanted {
    pub abilities: HashSet<usize>,
    pub passives: HashSet<usize>,
    /// item -> (kind, frame)
    pub items: BTreeMap<String, (String, usize)>,
    pub portraits: HashSet<String>,
}

fn s<'a>(g: Option<&'a Gon>) -> &'a str { g.and_then(Gon::str).unwrap_or("") }
fn raw(g: Option<&Gon>) -> Value { g.map_or(Value::Null, Gon::json) }
fn is_int(t: &str) -> bool { let d = t.trim_start_matches('-'); !d.is_empty() && d.bytes().all(|b| b.is_ascii_digit()) }

impl Data {
    pub fn read(g: &Gpak, icons: HashMap<String, usize>, passive_icons: HashMap<String, usize>, mods: Option<&Path>) -> Result<Data, String> {
        let plain = |dir: &str| -> Result<Vec<Gon>, String> { g.dir(dir, ".gon").iter().map(|f| Ok(Gon::parse(&g.text(f)?))).collect() };
        let last = |v: &[Gon]| -> BTreeMap<String, Gon> {
            v.iter().flat_map(|f| f.clone().unique().pairs().to_vec()).filter(|p| p.1.is_obj()).collect()
        };
        let mods = read_mods(mods);
        let (items, passives) = (plain("data/items/")?, plain("data/passives/")?);
        let mut classes = plain("data/classes/")?;
        for m in &mods { classes.extend(m.classes.iter().cloned()) }
        let mut palettes = HashMap::new();
        for (c, v) in classes.iter().flat_map(Gon::pairs) {
            let Some(gr) = v.get("graphics") else { continue };
            let n = s(gr.get("hud_palette").or_else(|| gr.get("palette")));
            if is_int(n) && !n.starts_with('-') { palettes.insert(c.clone(), n.parse().unwrap_or(0)); }
        }
        let mutations = g.dir("data/mutations/", ".gon").iter()
            .map(|f| Ok((f["data/mutations/".len()..f.len() - 4].to_string(), Gon::parse(&g.text(f)?)))).collect::<Result<Vec<_>, String>>()?;
        let one = |f: &str| -> Result<Gon, String> { Ok(Gon::parse(&g.text(f)?)) };

        // every ability on top of its variant and its template
        let mut own = last(&plain("data/abilities/")?);
        for m in &mods { own.extend(last(&m.abilities)) }
        let templates = last(&plain("data/ability_templates/")?);
        fn resolve(n: &str, own: &BTreeMap<String, Gon>, tp: &BTreeMap<String, Gon>, done: &mut BTreeMap<String, Gon>, depth: u32) -> Gon {
            if let Some(r) = done.get(n) { return r.clone() }
            let a = &own[n];
            let mut base = match a.get("variant_of").and_then(Gon::str) {
                Some(v) if depth < 12 && own.contains_key(v) => resolve(v, own, tp, done, depth + 1),
                _ => Gon::O(vec![]),
            };
            let t = a.get("template").or_else(|| base.get("template")).and_then(Gon::str).and_then(|t| tp.get(t));
            if let Some(t) = t { base = t.merged(&base) }
            let r = base.merged(a);
            done.insert(n.into(), r.clone());
            r
        }
        let mut abilities = BTreeMap::new();
        for n in own.keys() { resolve(n, &own, &templates, &mut abilities, 0); }
        // the variant's own line decides the icon, not the inherited one
        for (n, a) in &mut abilities {
            let Gon::O(o) = a else { continue };
            o.retain(|p| p.0 != "variant_of");
            if let Some(v) = own[n].get("variant_of") { o.push(("variant_of".into(), v.clone())) }
        }
        // every item on top of the one it is a variant of («TutorialStick { variant_of Stick  durability 4 }»), as the
        // game reads them; without this the variants have no name nor kind and the panel drops them
        fn item(n: &str, own: &BTreeMap<String, Gon>, done: &mut BTreeMap<String, Gon>, depth: u32) -> Gon {
            if let Some(r) = done.get(n) { return r.clone() }
            let a = &own[n];
            let base = match a.get("variant_of").and_then(Gon::str) {
                Some(v) if depth < 12 && own.contains_key(v) => item(v, own, done, depth + 1),
                _ => Gon::O(vec![]),
            };
            let r = base.merged(a);
            done.insert(n.into(), r.clone());
            r
        }
        let own_items = last(&items);
        let mut items_r = BTreeMap::new();
        for n in own_items.keys() { item(n, &own_items, &mut items_r, 0); }
        let items_all = [Gon::O(items_r.iter().map(|(k, v)| (k.clone(), v.clone())).collect())];
        Ok(Data {
            csv: g.dir("data/text/", ".csv").iter().map(|f| g.text(f)).collect::<Result<_, _>>()?,
            abilities,
            stat_mods: stats::stat_mods(&classes, &passives, &items_all, &mutations),
            mutations,
            items: items_r,
            passives: { let mut p = last(&passives); for m in &mods { p.extend(last(&m.passives)) } p },
            characters: plain("data/characters/")?.into_iter().chain(mods.iter().flat_map(|m| m.characters.iter().cloned())).flat_map(|f| f.unique().pairs().to_vec()).filter(|p| p.1.is_obj()).collect(),
            statuses: mods.iter().flat_map(|m| &m.statuses).fold(one("data/keyword_tooltips.gon")?.unique(), |a, m| a.merged(m)),
            cats: one("data/custom_cats.gon")?.unique(),
            palettes,
            furniture: one("data/furniture_effects.gon")?.unique(),
            injuries: one("data/injuries.gon")?,
            events: g.dir("data/events/", ".gon").iter().filter(|f| !f.ends_with("/debug_events.gon") && !f.ends_with("/wip_events.gon"))
                .map(|f| one(f)).collect::<Result<_, _>>()?,
            mods,
            icons,
            passive_icons,
        })
    }

    /// Classes added by mods, with the folder where their icon may be.
    pub fn mod_classes(&self) -> Vec<(String, PathBuf)> {
        self.mods.iter().flat_map(|m| m.classes.iter().flat_map(Gon::pairs).filter(|p| p.1.is_obj()).map(|p| (p.0.clone(), m.dir.join("panel")))).collect()
    }

    /// The game's texts in one language, by key.
    fn texts(&self, col: &str) -> HashMap<String, String> {
        let mut loc = HashMap::new();
        for c in self.csv.iter().chain(self.mods.iter().flat_map(|m| &m.csv)) { translations(c, col, &mut loc) }
        loc
    }

    /// datos-<lang>.js. `col`: the language's column in combined.csv; `portraits`: those that exist.
    pub fn js(&self, lang: &str, col: &str, portraits: &HashSet<String>, want: &mut Wanted) -> String {
        let loc = self.texts(col);
        let t = |g: Option<&Gon>| g.and_then(Gon::str).and_then(|k| loc.get(k)).cloned().unwrap_or_default();
        let english = self.texts("en");     // the limit of uses is read from the English text
        let en = |g: Option<&Gon>| g.and_then(Gon::str).and_then(|k| english.get(k)).cloned().unwrap_or_default();

        // ability -> [name, text, icon, mana, emblem, elements, class, limit]
        let mut hab = Map::new();
        for (n, a) in &self.abilities {
            let none = Gon::O(vec![]);
            let meta = a.get("meta").unwrap_or(&none);
            let (name, desc) = (t(meta.get("name")), t(meta.get("desc")));
            if name.is_empty() && desc.is_empty() { continue }
            let icon = self.icon(n);
            want.abilities.extend(icon);
            let kind = match s(meta.get("type_icon").or_else(|| a.get("type_icon"))) {
                "" => EMBLEMS.iter().find(|e| e.1.split(' ').any(|t| t == s(a.get("template")))).map_or("", |e| e.0),
                "attack" => "melee",
                "move" => "movement",
                k => k,
            };
            let mut el = Vec::new();
            elements(a, &mut el);
            let mana = raw(a.get("cost").and_then(|c| c.get("mana")));
            hab.insert(n.clone(), json!([name, desc, icon, mana, kind, el, s(meta.get("class")), limit(&en(meta.get("desc")))]));
        }

        // ability wp_X -> item (if several use the same one, the one called X) and item -> its sheet
        let (mut obj, mut objk) = (Map::new(), Map::new());
        let item_name = |k: &str| self.items.get(k).filter(|v| v.get("kind").is_some()).map(|v| t(v.get("name"))).filter(|n| !n.is_empty());
        for (k, v) in self.items.iter().filter(|p| p.1.get("kind").is_some()) {
            let Some(name) = item_name(k) else { continue };
            let mut desc = t(v.get("desc"));
            if let Some(x) = v.get("aux").and_then(Gon::str) { desc = desc.replace("{aux}", x) }
            let kind = s(v.get("kind"));
            let frame = Some(s(v.get("frame"))).filter(|f| is_int(f)).and_then(|f| f.parse::<usize>().ok());
            let drawn = frame.is_some_and(|f| want.item_exists(kind, f));
            if let (true, Some(f)) = (drawn, frame) { want.items.insert(k.clone(), (kind.into(), f)); }
            let uses = match v.get("durability") { Some(Gon::L(l)) => raw(l.first()), g => raw(g.filter(|g| g.str().is_some())) };
            let wp = s(v.get("ability"));
            if !wp.is_empty() && (!obj.contains_key(wp) || wp.get(3..) == Some(k)) {
                obj.insert(wp.into(), json!({ "k": k, "n": name, "d": desc, "t": raw(v.get("kind")), "r": raw(v.get("rarity")), "u": uses,
                    "c": s(v.get("consumable")) == "true", "ic": drawn }));
            }
            objk.insert(k.clone(), json!([name, desc, raw(v.get("kind")), drawn, frame, raw(v.get("ability")), raw(v.get("rarity"))]));
        }

        // passive -> [name, text, class, icon, text once upgraded]
        let pas: Map<String, Value> = self.passives.iter().map(|(k, v)| (k, v, t(v.get("name")))).filter(|p| !p.2.is_empty())
            .map(|(k, v, n)| {
                let icon = self.passive_icons.get(k).copied();
                want.passives.extend(icon);
                (k.clone(), json!([n, t(v.get("desc")), raw(v.get("class")), icon, t(v.get("2").and_then(|u| u.get("desc")))]))
            }).collect();

        // enemies, by the key of their name (ENEMY_LILRAT_NAME)
        let last: HashMap<&str, &Gon> = self.characters.iter().map(|(k, v)| (k.as_str(), v)).collect();
        let mut ene = Map::new();
        for (k, v) in &self.characters {
            let Some(key) = v.get("graphics").and_then(|g| g.get("name")).and_then(Gon::str) else { continue };
            if ene.contains_key(key) { continue }
            let v = last[k.as_str()];
            let Some(g) = v.get("graphics") else { continue };
            let name = t(g.get("name"));
            if name.is_empty() { continue }
            let clip = match g.get("movieclip") { Some(Gon::L(l)) => s(l.first()), m => s(m) };
            let face = Some(format!("{clip}Portrait")).filter(|p| !clip.is_empty() && portraits.contains(p));
            if let Some(f) = &face { want.portraits.insert(f.clone()); }
            let ab = v.get("abilities");
            let spells: Vec<&str> = match ab.and_then(|a| a.get("spells")) { Some(Gon::L(l)) => l.iter().filter_map(Gon::str).collect(), x => x.and_then(Gon::str).into_iter().collect() };
            let attack = ab.and_then(|a| a.get("attack")).and_then(Gon::str).filter(|a| !a.is_empty());
            let side = match s(v.get("properties").and_then(|p| p.get("faction"))) { "" => "enemies", x => x };
            let mut e = json!({ "n": name, "d": t(g.get("tooltip")), "ret": face, "ab": attack.into_iter().chain(spells).collect::<Vec<_>>(), "b": side });
            // enemies that are cats have no portrait: the game, and the panel, build them from the parts in custom_cats.gon
            if face.is_none() && s(g.get("movieclip")) == "_CAT" {
                if let Some(d) = self.cat(s(g.get("custom_cat_data"))) { e["dib"] = json!(d) }
            }
            ene.insert(key.into(), e);
        }
        // character -> [its portrait, the one it has as a champion], with the game's own rule (0x1400f1efa): the name in
        // graphics.override_portrait, the character's and its movieclip's, in that order, each with «ChampionPortrait» first
        // if it is one and then with «Portrait». Variants inherit what they do not say.
        let says = |k: &str, what: &str| -> String {
            let mut c = k;
            for _ in 0..12 {
                let Some(v) = last.get(c) else { break };
                match v.get("graphics").and_then(|g| g.get(what)) {
                    Some(Gon::L(l)) if !s(l.first()).is_empty() => return s(l.first()).into(),
                    g if !s(g).is_empty() => return s(g).into(),
                    _ => {}
                }
                c = s(v.get("variant_of"));
            }
            String::new()
        };
        let mut ret = Map::new();
        for k in last.keys() {
            let names = [says(k, "override_portrait"), k.to_string(), says(k, "movieclip")];
            let face = |ends: &[&str]| names.iter().filter(|n| !n.is_empty())
                .flat_map(|n| ends.iter().map(move |e| format!("{n}{e}"))).find(|p| portraits.contains(p));
            let (plain, champion) = (face(&["Portrait"]), face(&["ChampionPortrait", "Portrait"]));
            if champion.is_none() { continue }
            want.portraits.extend(plain.iter().chain(&champion).cloned());
            ret.insert(k.to_string(), json!([plain, champion]));
        }

        // classes: official name, colour and the row of palette.png the game tints them with
        let mut all = loc.clone();
        for c in self.mods.iter().flat_map(|m| &m.csv) { translations(c, col, &mut all) }
        let l = |k: &str| all.get(k).cloned().unwrap_or_default();
        let or = |k: String, d: &str| all.get(&k).filter(|v| !v.is_empty()).map_or(d.to_string(), |v| v.clone());
        let mut classes = Map::new();
        for (c, tint) in CLASSES {
            classes.insert(c.into(), json!([or(format!("CAT_CLASS_{}_NAME", c.to_uppercase()), c), tint, self.palettes.get(c)]));
        }
        for m in &self.mods {
            for (c, v) in m.classes.iter().flat_map(Gon::pairs).filter(|p| p.1.is_obj()) {
                if classes.contains_key(c) { continue }
                let tint = m.info[c]["color"].as_str().unwrap_or("#909090");
                classes.insert(c.clone(), json!([all.get(s(v.get("meta").and_then(|m| m.get("name")))).unwrap_or(c), tint, self.palettes.get(c)]));
            }
        }

        let st: Vec<Value> = ["str", "dex", "con", "int", "spd", "cha", "lck"].iter().map(|k| {
            let u = k.to_uppercase();
            json!([k, all.get(&format!("HOUSE_CAT_INFO_{u}_NAME")).map_or(*k, |s| s), l(&format!("HOUSE_CAT_INFO_{u}_DESC"))])
        }).collect();
        let mut est: Vec<(&String, Value)> = Vec::new();
        for (k, v) in self.statuses.pairs().iter().filter(|p| p.1.is_obj()) {
            let d = ["tooltip", "tooltip_stackless", "tooltip_stacks", "tooltip_stacks_pos"].iter().find_map(|n| v.get(n).filter(|g| g.str() != Some("")));
            let n = v.get("name").and_then(Gon::str).map(&l).unwrap_or_default();
            if !n.is_empty() { est.push((k, json!([n, d.and_then(Gon::str).map(&l).unwrap_or_default()]))) }
        }
        est.sort_by(|a, b| a.0.cmp(b.0));
        let est: Map<String, Value> = est.into_iter().map(|(k, v)| (k.clone(), v)).collect();

        let home: Vec<Value> = ["comfort", "stimulation", "appeal", "evolution", "health"].iter().map(|k| {
            let u = k.to_uppercase();
            json!([k, untag(all.get(&format!("KEYWORD_{u}_NAME")).map_or(*k, |s| s), true).trim(), l(&format!("KEYWORD_{u}_DESC"))])
        }).collect();
        // furniture -> [comfort, stimulation, appeal, mutation, health]
        let mue: Map<String, Value> = self.furniture.pairs().iter().filter(|p| p.1.is_obj()).map(|(k, v)| {
            (k, ["Comfort", "Stimulation", "Appeal", "Evolution", "Health"].map(|x| crate::text::int(s(v.get(x)))))
        }).filter(|p| p.1 != [0; 5]).map(|(k, v)| (k.clone(), json!(v))).collect();
        let inbred: Vec<String> = (0..5).map(|i| l(&format!("HOUSE_CAT_INFO_INBRED{i}"))).collect();
        let mut zones: Vec<(String, &String)> = all.iter().filter(|(k, _)| k.starts_with("AREA_NAME_") && !k.ends_with("_BANNER"))
            .map(|(k, v)| (k["AREA_NAME_".len()..].to_lowercase(), v)).collect();
        zones.sort();
        let zones: Map<String, Value> = zones.into_iter().map(|(k, v)| (k, json!(v))).collect();
        let status = |k: &str| est.get(k).and_then(|v| v[0].as_str()).unwrap_or(k).to_string();
        let events = Words { loc: &all, lang, status: &status, item: &item_name }.events(&self.events);
        // injuries: name and what they take away (already taken in the save)
        let les: Map<String, Value> = self.injuries.pairs().iter().filter(|p| p.1.is_obj()).map(|(k, v)| {
            (k.clone(), json!([all.get(s(v.get("text"))).unwrap_or(k), stats::row(v.get("stats"))]))
        }).collect();
        // mutations & birth defects: "part:id" -> [desc, [str..lck], is_defect(0|1), shield?, divine_shield?]
        let has_tag = |g: &Gon, needle: &str| match g {
            Gon::S(x) => x == needle,
            Gon::L(l) => l.iter().any(|x| x.str() == Some(needle)),
            _ => false,
        };
        let mut muts = Map::new();
        for (kind, g) in &self.mutations {
            let ku = kind.to_uppercase();
            for (sec, block) in g.pairs().iter().filter(|p| p.1.is_obj()) {
                let sec_def = sec.to_ascii_lowercase().contains("defect");
                for (k, v) in block.pairs().iter().filter(|p| p.1.is_obj()) {
                    if !is_int(k) { continue }
                    let st_row = stats::row(Some(v));
                    let shield = crate::text::int(s(v.get("shield")));
                    let divine = crate::text::int(s(v.get("divine_shield")));
                    let is_def = k.starts_with('-') || sec_def || s(v.get("birth_defect")) == "true"
                        || v.pairs().iter().any(|(pk, pv)| (pk == "tag" || pk == "tags") && has_tag(pv, "birth_defect"));
                    let dk = s(v.get("desc"));
                    let mut desc = if !dk.is_empty() {
                        all.get(dk).cloned().unwrap_or_else(|| if dk.contains(' ') { dk.to_string() } else { String::new() })
                    } else {
                        all.get(&format!("MUTATION_{ku}_{k}_DESC")).cloned().unwrap_or_default()
                    };
                    if desc.is_empty() {
                        let pnames: Vec<String> = v.get("passives").map_or(&[][..], Gon::pairs).iter()
                            .filter_map(|(pk, _)| self.passives.get(pk).map(|pv| t(pv.get("name"))).filter(|n| !n.is_empty()))
                            .collect();
                        if !pnames.is_empty() { desc = pnames.join(", "); }
                    }
                    if desc.is_empty() && st_row == [0; 7] && !is_def && shield == 0 && divine == 0 { continue }
                    let entry = if shield != 0 || divine != 0 {
                        json!([desc, st_row, is_def as u8, shield, divine])
                    } else {
                        json!([desc, st_row, is_def as u8])
                    };
                    muts.insert(format!("{kind}:{k}"), entry);
                }
            }
        }

        let mut out = String::from("// Made on this device with texts from your own copy of the game.\n");
        for (n, v) in [("HAB", Value::Object(hab)), ("OBJ", Value::Object(obj)), ("OBJK", Value::Object(objk)), ("PAS", Value::Object(pas)),
            ("ENE", Value::Object(ene)), ("RET", Value::Object(ret)), ("CLASES", Value::Object(classes)), ("ST", json!(st)), ("EST", Value::Object(est)), ("CASA", json!(home)),
            ("MUE", Value::Object(mue)), ("ENDO", json!(inbred)), ("ZONA", Value::Object(zones)), ("EVENTOS", Value::Object(events)),
            ("STMOD", Value::Object(self.stat_mods.0.clone())), ("TRAST", json!(self.stat_mods.1)), ("LES", Value::Object(les)), ("MUT", Value::Object(muts))] {
            out += &format!("const {n} = {v};\n");
        }
        out
    }

    /// Frame of AbilityIcon: its own, that of what it varies or, for the upgraded «Spin2», that of «Spin».
    fn icon(&self, n: &str) -> Option<usize> {
        let of = |n: &str| self.icons.get(n).or_else(|| self.icons.get(s(self.abilities.get(n)?.get("variant_of")))).copied();
        of(n).or_else(|| of(n.trim_end_matches(|c: char| c.is_ascii_digit())))
    }

    /// texture, palette, -1 and then (drawing, texture) of every part
    fn cat(&self, name: &str) -> Option<Vec<i64>> {
        let c = self.cats.get(name)?;
        let num = |k: &str| c.get(k).and_then(Gon::str).filter(|v| is_int(v)).and_then(|v| v.parse::<i64>().ok());
        let (base, pal, tex) = (num("default_frame")?, num("palette")?, num("texture").unwrap_or(1));
        let face = num("default_face").unwrap_or(base);
        let mut d = vec![tex, pal, -1];
        for p in ["body", "head", "tail", "leg1", "leg2", "arm1", "arm2"] { d.extend([num(p).unwrap_or(base), tex]) }
        for p in ["lefteye", "righteye", "lefteyebrow", "righteyebrow", "leftear", "rightear", "mouth"] {
            let ear = p.ends_with("ear");
            d.extend([num(p).unwrap_or(if ear { base } else { face }), if ear { tex } else { 0 }]);
        }
        Some(d)
    }
}

impl Wanted {
    fn item_exists(&self, kind: &str, frame: usize) -> bool { self.items.contains_key(&format!("\0{kind}/{frame}")) }
    /// Tell which items have a drawing, before making the texts.
    pub fn has_item(&mut self, kind: &str, frame: usize) { self.items.insert(format!("\0{kind}/{frame}"), (kind.into(), frame)); }
    pub fn forget_marks(&mut self) { self.items.retain(|k, _| !k.starts_with('\0')) }
}

/// Every element an ability mentions, up to three.
fn elements(g: &Gon, out: &mut Vec<String>) {
    fn add(g: &Gon, out: &mut Vec<String>) {
        if let Some(e) = g.str().map(str::to_lowercase) { if out.len() < 3 && !out.contains(&e) { out.push(e) } }
    }
    match g {
        Gon::O(o) => for (k, v) in o {
            if k == "elements" || k == "element" { add(v, out); v.list().iter().for_each(|e| add(e, out)) } else { elements(v, out) }
        },
        Gon::L(l) => l.iter().for_each(|v| elements(v, out)),
        _ => {}
    }
}

/// Limit of uses, as its English text counts it: «c» once per battle, «t» once per turn. If it says both, none.
fn limit(d: &str) -> &'static str {
    let d = d.to_lowercase();
    let (c, t) = (d.contains("once per battle"), d.contains("once per turn"));
    match (c, t) { (true, false) => "c", (false, true) => "t", _ => "" }
}

/// Unpacked active mods (skipping disabled `_` and hidden `.` folders).
fn read_mods(dir: Option<&Path>) -> Vec<Mod> {
    let list = |d: &Path, ext: &str| -> Vec<String> {
        let mut f: Vec<PathBuf> = std::fs::read_dir(d).into_iter().flatten().flatten().map(|e| e.path()).collect();
        f.sort();
        f.iter().filter(|p| p.file_name().is_some_and(|n| n.to_string_lossy().contains(ext))).filter_map(|p| std::fs::read(p).ok())
            .map(|b| String::from_utf8_lossy(&b).into_owned()).collect()
    };
    let gons = |d: &Path, ext: &str| -> Vec<Gon> { list(d, ext).iter().map(|t| Gon::parse(t)).collect() };
    let mut dirs: Vec<PathBuf> = dir.and_then(|d| std::fs::read_dir(d).ok()).into_iter().flatten().flatten()
        .map(|e| e.path())
        .filter(|p| p.is_dir() && p.file_name().is_some_and(|n| { let s = n.to_string_lossy(); !s.starts_with('_') && !s.starts_with('.') }))
        .collect();
    dirs.sort();
    dirs.into_iter().map(|dir| Mod {
        csv: list(&dir.join("data/text"), ".csv"),
        classes: gons(&dir.join("data/classes"), ".gon"),
        abilities: gons(&dir.join("data/abilities"), ".gon"),
        passives: gons(&dir.join("data/passives"), ".gon"),
        characters: gons(&dir.join("data/characters"), ".gon"),
        statuses: gons(&dir.join("data"), "keyword_tooltips.gon"),
        info: std::fs::read(dir.join("panel/clases.json")).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or(Value::Null),
        dir,
    }).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    /// MEW_GPAK=resources.gpak: every item with a name in the game's data has its text (the Butch Jobs beta keeps those of
    /// its new items in a file of their own).
    #[test]
    fn items_have_their_names() {
        let Ok(path) = std::env::var("MEW_GPAK") else { return };
        let d = Data::read(&Gpak::open(Path::new(&path)).unwrap(), HashMap::new(), HashMap::new(), None).unwrap();
        let loc = d.texts("en");
        let missing: Vec<&String> = d.items.iter().filter(|(_, g)| g.get("name").and_then(Gon::str).is_some_and(|k| !k.is_empty() && !loc.contains_key(k))).map(|(n, _)| n).collect();
        eprintln!("{} items, {} without a name: {missing:?}", d.items.len(), missing.len());
        assert!(missing.is_empty());
    }
}
