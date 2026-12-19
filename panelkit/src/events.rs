//! Sums up the adventure events (data/events/*.gon): for every option, its button, the statistic it tests and, in a few
//! words, what can happen if it goes well or badly (the usual and the rare).

use crate::text::{untag, Gon};
use serde_json::{json, Map, Value};
use std::collections::{HashMap, HashSet};

/// (tone, text): b good, m bad, n neither
type Effects = Vec<(char, String)>;

const STATS: [(&str, &str); 7] = [("str", "FUE"), ("dex", "DES"), ("con", "CON"), ("int", "INT"), ("spd", "VEL"), ("cha", "CAR"), ("lck", "SUE")];
/// The status that raises each of STATS
const STAT_UPS: [&str; 7] = ["StrengthUp", "DexterityUp", "ConstitutionUp", "IntelligenceUp", "SpeedUp", "CharismaUp", "LuckUp"];
const GOOD: [&str; 9] = ["DivineShield", "HealthRegenUp", "AddStartingMana", "MaxStartingMana", "DoubleCast", "AlphaTurns", "AddInitiative", "AllStatsUp", "RandomStatUp"];
/// statuses without a text of their own in the game
const NO_TEXT: [(&str, &str, &str); 6] = [
    ("ChangeTileUnderCharacterAtStart", "El suelo cambia bajo el gato", "The tile under the cat changes"),
    ("TempStrengthUp", "Fuerza temporal", "Temporary Strength"),
    ("AlphaTurns", "Turnos primero", "Goes first"),
    ("MaxStartingMana", "Maná inicial al máximo", "Full starting mana"),
    ("AddStartingMana", "Maná inicial", "Starting mana"),
    ("AbilityOnBattleStart", "Usa una habilidad al empezar", "Uses an ability at the start"),
];

pub struct Words<'a> {
    pub loc: &'a HashMap<String, String>,
    /// the panel's language: es, en or one of words::LANGS
    pub lang: &'a str,
    pub status: &'a dyn Fn(&str) -> String,
    pub item: &'a dyn Fn(&str) -> Option<String>,
}

fn range(v: &Gon) -> String {
    match v {
        Gon::L(l) => {
            let s: Vec<&str> = l.iter().filter_map(Gon::str).collect();
            if s.len() >= 2 && s[0] != s[1] { format!("{}–{}", s[0], s[1]) } else { s.first().copied().unwrap_or("").into() }
        }
        _ => v.str().unwrap_or("").into(),
    }
}

impl Words<'_> {
    /// The text in the panel's language: Spanish and English here, the others in words.rs (by the English text).
    fn t(&self, es: &str, en: &str) -> String {
        match self.lang { "es" => es.into(), "en" => en.into(), l => crate::words::word(l, en).unwrap_or(en).into() }
    }

    fn stat(&self, s: &str) -> String {
        if s == "random" { return self.t("al azar", "random stat") }
        let Some(i) = STATS.iter().position(|x| x.0 == s) else { return s.to_uppercase() };
        match self.lang {
            "es" => STATS[i].1.into(),
            "en" => s.to_uppercase(),
            _ => self.stat_name(s),
        }
    }

    /// The game's own full name of a stat («[img:int] Inteligencia», without the icon)
    fn stat_name(&self, s: &str) -> String {
        let n = self.loc.get(&format!("HOUSE_CAT_INFO_{}_NAME", s.to_uppercase())).map_or("", |n| n.rsplit(']').next().unwrap_or("").trim());
        if n.is_empty() { s.to_uppercase() } else { n.into() }
    }

    fn effects(&self, o: Option<&Gon>) -> Effects {
        let mut r: Effects = Vec::new();
        let all = |si: bool| if si { self.t(" a todos", " (everyone)") } else { String::new() };
        for (k, v) in o.map_or(&[][..], Gon::pairs) {
            let k = k.as_str();
            let party = k.starts_with("party");
            match k {
                "reward" | "common" | "rare" | "else" => r.extend(self.effects(Some(v))),
                "conditional_reward" => r.extend(self.effects(v.get("reward"))),
                "random_pool" | "random_pool_consider_luck" => {
                    let parts: Vec<Effects> = v.list().iter().filter(|x| x.is_obj()).map(|x| self.effects(Some(x))).filter(|p| !p.is_empty()).collect();
                    let mut texts: Vec<String> = Vec::new();
                    for p in &parts {
                        let s = p.iter().take(2).map(|x| x.1.as_str()).collect::<Vec<_>>().join(", ");
                        if !texts.contains(&s) { texts.push(s) }
                    }
                    if texts.len() == 1 { r.extend(parts[0].iter().cloned()) }
                    if texts.len() < 2 { continue }
                    let tones: HashSet<char> = parts.iter().flatten().map(|x| x.0).collect();
                    let tone = if tones.len() == 1 { *tones.iter().next().unwrap() } else { 'n' };
                    texts.truncate(4);
                    r.push((tone, self.t("Una de: ", "One of: ") + &texts.join(" / ")));
                }
                "party_heal" | "heal" | "self_heal" => {
                    let n = range(v);
                    r.push(('b', if n == "100%" && party { self.t("Cura al equipo", "Heals the team") }
                        else { self.t("Cura {0}", "Heal {0}").replace("{0}", &n) + &all(party) }));
                }
                "full_heal" => r.push(('b', self.t("Curación completa", "Full heal"))),
                "gain_food" | "gain_coins" => {
                    let what = if k == "gain_food" { self.t("comida", "food") } else { self.t("monedas", "coins") };
                    let t = range(v);
                    r.push(match t.strip_prefix('-') { Some(n) => ('m', format!("−{n} {what}")), None => ('b', format!("+{t} {what}")) });
                }
                "damage" | "self_damage" | "party_damage" => {
                    let t = range(v);
                    let s = if t == "99%" || t == "100%" { self.t("Casi muere", "Nearly dies") } else { self.t("−{0} vida", "−{0} health").replace("{0}", &t) };
                    r.push(('m', s + &all(party)));
                }
                "injury" | "party_injury" => r.push(('m', self.t("Lesión", "Injury") + &all(party))),
                "heal_injury" | "party_heal_injury" => r.push(('b', self.t("Cura una lesión", "Cures an injury"))),
                "gain_disorder" | "gain_disorder_from_pool" | "party_gain_disorder_from_pool" => r.push(('m', self.t("Trastorno", "Disorder") + &all(party))),
                "heal_disorder" | "party_heal_disorder" => r.push(('b', self.t("Quita un trastorno", "Removes a disorder"))),
                "random_mutation" | "mutation" | "random_mutation_from_set" | "party_random_mutation" | "party_random_mutation_from_set" =>
                    r.push(('n', self.t("Mutación", "Mutation") + &all(party))),
                "get_item" | "get_and_equip_item" => r.push(('b', v.str().and_then(|s| (self.item)(s)).unwrap_or_else(|| self.t("Objeto", "Item")))),
                "get_item_from_pool" | "get_and_equip_item_from_pool" | "get_full_item_set_from_pool" => r.push(('b', self.t("Objeto al azar", "Random item"))),
                "lose_item" | "lose_specific_item" | "lose_item_from_inventory" | "lose_all_equipped_items" => r.push(('m', self.t("Pierdes un objeto", "You lose an item"))),
                "gain_familiar" | "gain_cat_familiar" | "gain_immortal_familiar" | "gain_clone_familiar" => r.push(('b', self.t("Mascota", "Familiar"))),
                "permanent_stats" | "party_permanent_stats" | "party_permanent_stats_exclude_self" => for (s, n) in v.pairs() {
                    let Some(n) = n.str().and_then(|n| n.trim().parse::<i64>().ok()) else { continue };
                    r.push((if n > 0 { 'b' } else { 'm' }, format!("{n:+} {}", self.stat(s)) + &self.t(" para siempre", " permanently") + &all(party)));
                },
                "self_status_next_fight" | "party_status_next_fight" => for (s, n) in v.pairs() {
                    let num = n.str().and_then(|n| n.trim().parse::<i64>().ok());
                    // «IntelligenceUp -3» -> «−3 Inteligencia»: every language writes «Intelligence Up» its own way
                    if let (Some(i), Some(n)) = (STAT_UPS.iter().position(|x| x == s), num) {
                        r.push((if n < 0 { 'm' } else { 'b' }, format!("{n:+} {}", self.stat_name(STATS[i].0)) + &self.t(" en el próximo combate", " next battle") + &all(party)));
                        continue;
                    }
                    let good = s.ends_with("Up") || GOOD.contains(&s.as_str());
                    let mut t = match NO_TEXT.iter().find(|x| x.0 == s) { Some(x) => self.t(x.1, x.2), None => (self.status)(s) };
                    if let Some(n) = n.str().filter(|n| { let d = n.trim_start_matches('-'); !d.is_empty() && d.bytes().all(|b| b.is_ascii_digit()) }) { t += " "; t += n }
                    r.push((if good { 'b' } else { 'm' }, t + &self.t(" en el próximo combate", " next battle") + &all(party)));
                },
                "spawn_unit_next_fight" => r.push(('n', if v.get("spawn_side").and_then(Gon::str) == Some("cats") {
                    self.t("Aparecen cosas a tu lado en el próximo combate", "Things appear on your side next battle")
                } else { self.t("Aparecen cosas en el próximo combate", "Things appear next battle") })),
                "ally_ambush_next_fights" => r.push(('b', self.t("Atacas primero en los próximos combates", "You ambush enemies in the next battles"))),
                "ambush_next_basic_fights" => r.push(('m', self.t("Te emboscan en los próximos combates", "You get ambushed in the next battles"))),
                "get_parasite" | "get_parasite_from_pool" => r.push(('m', self.t("Parásito", "Parasite"))),
                "add_weather" => r.push(('n', self.t("Cambia el tiempo", "The weather changes"))),
                "level_up" => r.push(('b', self.t("Sube de nivel", "Levels up"))),
                "learn_ability" | "learn_ability_from_pool" => r.push(('b', self.t("Aprende una habilidad", "Learns an ability"))),
                "learn_passive" | "learn_passive_from_pool" => r.push(('b', self.t("Aprende una pasiva", "Learns a passive"))),
                "upgrade_ability" => r.push(('b', self.t("Mejora una habilidad", "Upgrades an ability"))),
                "upgrade_passive" => r.push(('b', self.t("Mejora una pasiva", "Upgrades a passive"))),
                "kill" => r.push(('m', self.t("El gato muere", "The cat dies"))),
                "leave_party_temporarily" => r.push(('m', self.t("Se va del equipo un tiempo", "Leaves the team for a while"))),
                "shop_now" => r.push(('n', self.t("Abre una tienda", "Opens a shop"))),
                "battle" => r.push(('m', self.t("Combate", "Battle"))),
                "make_old" | "set_age" => r.push(('m', self.t("Envejece", "Gets old"))),
                _ if k.starts_with("scramble_") => r.push(('n', self.t("Baraja sus habilidades", "Shuffles its abilities"))),
                "transform_item" => r.push(('n', self.t("Transforma un objeto", "Transforms an item"))),
                "copy_items_to_party" | "copy_party_items" | "clone_self_to_party" => r.push(('b', self.t("Copia para el equipo", "Copy for the team"))),
                "global_effect_next_fight" => {
                    let n = r.len();
                    for (kk, vv) in v.pairs() {
                        match kk.as_str() {
                            "StatusRandomEnemiesOnBattleStart" | "KillEnemyOfTypeAtBattleStart" => {
                                let st: Vec<String> = vv.pairs().iter().filter(|p| p.0 != "count" && p.0 != "enemy_type").map(|p| (self.status)(&p.0)).collect();
                                r.push(('b', if !st.is_empty() && kk.starts_with("Status") {
                                    self.t("Los enemigos empiezan con ", "Enemies start with ") + &st.join(", ").to_lowercase()
                                } else { self.t("Mueren enemigos al empezar el próximo combate", "Enemies die when the next battle starts") }));
                            }
                            "CharacterTypeGainsStatusAtBattleStart" => r.push(('n', self.t("Estados al empezar el próximo combate", "Status effects when the next battle starts"))),
                            _ => {}
                        }
                    }
                    if r.len() == n { r.push(('n', self.t("Algo cambia en el próximo combate", "Something changes next battle"))) }
                }
                _ => {}
            }
        }
        let mut seen = HashSet::new();
        r.retain(|x| seen.insert(x.1.clone()));
        r
    }

    /// good / bad -> the usual and the rare; without that split, everything is the usual
    fn branch(&self, o: Option<&Gon>) -> Option<(Effects, Effects)> {
        let rew = o?.get("reward")?;
        let nothing = |e: Effects| if e.is_empty() { vec![('n', self.t("Nada", "Nothing"))] } else { e };
        let (c, r) = (rew.get("common"), rew.get("rare"));
        let mut out = if c.is_none() && r.is_none() { (nothing(self.effects(Some(rew))), vec![]) } else { (nothing(self.effects(c)), self.effects(r)) };
        for e in out.0.iter_mut().chain(&mut out.1) { polish(e) }
        let sure: Vec<String> = out.0.iter().map(|e| e.1.clone()).collect();
        out.1.retain(|e| !sure.contains(&e.1));
        Some(out)
    }

    fn text(&self, k: Option<&Gon>) -> String {
        let t = k.and_then(Gon::str).and_then(|k| self.loc.get(k)).map_or("", |s| s);
        untag(t, false).split_whitespace().collect::<Vec<_>>().join(" ")
    }

    /// `files`: every file of data/events, parsed
    pub fn events(&self, files: &[Gon]) -> Map<String, Value> {
        let mut out = Map::new();
        for (name, ev) in files.iter().flat_map(Gon::pairs) {
            let Some(main) = ev.get("main") else { continue };
            let mut ops = Vec::new();
            for (key, op) in main.get("options").map_or(&[][..], Gon::pairs).iter().filter(|p| p.1.is_obj()) {
                let mut d = Map::new();
                let l = self.text(op.get("label"));
                d.insert("l".into(), json!(if l.is_empty() { key.clone() } else { l }));
                let st = op.get("stat").and_then(Gon::str).filter(|s| STATS.iter().any(|x| x.0 == *s));
                if let Some(s) = st { d.insert("st".into(), json!(s)); }
                let branch = |b: Option<(Effects, Effects)>| b.map(|(c, r)| {
                    let list = |e: Effects| Value::Array(e.into_iter().map(|(t, s)| json!([t.to_string(), s])).collect());
                    let mut m = Map::from_iter([("c".to_string(), list(c))]);
                    if !r.is_empty() { m.insert("r".into(), list(r)); }
                    Value::Object(m)
                });
                if let Some(g) = branch(self.branch(op.get("good"))) { d.insert("g".into(), g); }
                if st.is_some() { if let Some(b) = branch(self.branch(op.get("bad"))) { d.insert("b".into(), b); } }
                // if it asks for an item, which one (the panel writes its name); otherwise just that it asks for something
                if let Some(rq) = op.get("requirements") {
                    d.insert("req".into(), rq.get("cat_has_item_equipped").and_then(Gon::str).map_or(json!(1), |s| json!(s)));
                }
                ops.push(Value::Object(d));
            }
            if !ops.is_empty() { out.insert(name.clone(), json!({ "t": self.text(ev.get("intro").and_then(|i| i.get("title"))), "o": ops })); }
        }
        out
    }
}

/// The minus signs as such
fn polish(e: &mut (char, String)) {
    let w = |c: char| c.is_alphanumeric() || c == '_';
    let c: Vec<char> = e.1.chars().collect();
    e.1 = c.iter().enumerate().map(|(i, &x)| {
        let free = i == 0 || !(w(c[i - 1]) || c[i - 1] == '–' || c[i - 1] == '-');
        if x == '-' && free && c.get(i + 1).is_some_and(char::is_ascii_digit) { '−' } else { x }
    }).collect();
}
