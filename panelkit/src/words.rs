//! The words events.rs writes about events, in the panel's other languages, keyed by its English text.
//! Game terms follow the game's own text in each language (data/text/combined.csv): K.O. / Ohnmacht / KO / inconsciente /
//! вырубает, trouble / Störung / disturbo / transtorno / недуг, familier / Begleiter / famiglio / familiar / фамильяр…

/// The languages here, in the order of each row below.
pub const LANGS: [&str; 5] = ["fr", "de", "it", "pt", "ru"];

const WORDS: &[(&str, [&str; 5])] = &[
    ("random stat", ["stat aléatoire", "zufälliges Attribut", "statistica casuale", "atributo aleatório", "случайный стат"]),
    (" (everyone)", [" (tous)", " (alle)", " (tutti)", " (todos)", " (все)"]),
    ("One of: ", ["Au choix : ", "Eins von: ", "Uno tra: ", "Um destes: ", "Что-то одно: "]),
    ("Heals the team", ["Soigne l'équipe", "Heilt das Team", "Cura la squadra", "Cura a equipe", "Лечит отряд"]),
    ("Heal {0}", ["Soin {0}", "Heilung {0}", "Cura {0}", "Cura {0}", "Лечение {0}"]),
    ("Full heal", ["Soin complet", "Volle Heilung", "Cura completa", "Cura total", "Полное лечение"]),
    ("food", ["nourriture", "Futter", "cibo", "comida", "еды"]),
    ("coins", ["pièces", "Münzen", "monete", "moedas", "монет"]),
    ("Nearly dies", ["Frôle la mort", "Stirbt fast", "Quasi muore", "Quase morre", "Чуть не умирает"]),
    ("−{0} health", ["−{0} PV", "−{0} LP", "−{0} PS", "−{0} PV", "−{0} ОЗ"]),
    ("Injury", ["Blessure", "Verletzung", "Ferita", "Ferimento", "Повреждение"]),
    ("Cures an injury", ["Soigne une blessure", "Heilt eine Verletzung", "Cura una ferita", "Cura um ferimento", "Лечит повреждение"]),
    ("Disorder", ["Trouble", "Störung", "Disturbo", "Transtorno", "Недуг"]),
    ("Removes a disorder", ["Retire un trouble", "Entfernt eine Störung", "Toglie un disturbo", "Remove um transtorno", "Снимает недуг"]),
    ("Mutation", ["Mutation", "Mutation", "Mutazione", "Mutação", "Мутация"]),
    ("Item", ["Objet", "Gegenstand", "Oggetto", "Item", "Предмет"]),
    ("Random item", ["Objet aléatoire", "Zufälliger Gegenstand", "Oggetto casuale", "Item aleatório", "Случайный предмет"]),
    ("You lose an item", ["Vous perdez un objet", "Du verlierst einen Gegenstand", "Perdi un oggetto", "Você perde um item", "Теряешь предмет"]),
    ("Familiar", ["Familier", "Begleiter", "Famiglio", "Familiar", "Фамильяр"]),
    (" permanently", [" pour toujours", " dauerhaft", " per sempre", " para sempre", " навсегда"]),
    (" next battle", [" au prochain combat", " im nächsten Kampf", " nel prossimo combattimento", " na próxima batalha", " в следующем бою"]),
    ("Things appear on your side next battle", ["Des choses apparaissent de votre côté au prochain combat", "Im nächsten Kampf erscheint etwas auf deiner Seite",
        "Nel prossimo combattimento appare qualcosa dalla tua parte", "Coisas aparecem do seu lado na próxima batalha", "В следующем бою на твоей стороне что-то появится"]),
    ("Things appear next battle", ["Des choses apparaissent au prochain combat", "Im nächsten Kampf erscheint etwas", "Nel prossimo combattimento appare qualcosa",
        "Coisas aparecem na próxima batalha", "В следующем бою что-то появится"]),
    ("You ambush enemies in the next battles", ["Vous prenez les ennemis par surprise aux prochains combats", "Du überraschst die Gegner in den nächsten Kämpfen",
        "Sorprendi i nemici nei prossimi combattimenti", "Você embosca os inimigos nas próximas batalhas", "В следующих боях ты нападаешь первым"]),
    ("You get ambushed in the next battles", ["Vous êtes pris par surprise aux prochains combats", "Du wirst in den nächsten Kämpfen überrascht",
        "Vieni sorpreso nei prossimi combattimenti", "Você é emboscado nas próximas batalhas", "В следующих боях на тебя нападают из засады"]),
    ("Parasite", ["Parasite", "Parasit", "Parassita", "Parasita", "Паразит"]),
    ("The weather changes", ["La météo change", "Das Wetter ändert sich", "Il tempo cambia", "O tempo muda", "Меняется погода"]),
    ("Levels up", ["Gagne un niveau", "Steigt im Level auf", "Sale di livello", "Sobe de nível", "Получает уровень"]),
    ("Learns an ability", ["Apprend une compétence", "Lernt eine Fähigkeit", "Impara un'abilità", "Aprende uma habilidade", "Учит умение"]),
    ("Learns a passive", ["Apprend un passif", "Lernt einen Passiveffekt", "Impara una passiva", "Aprende uma passiva", "Учит пассивку"]),
    ("Upgrades an ability", ["Améliore une compétence", "Verbessert eine Fähigkeit", "Potenzia un'abilità", "Aprimora uma habilidade", "Улучшает умение"]),
    ("Upgrades a passive", ["Améliore un passif", "Verbessert einen Passiveffekt", "Potenzia una passiva", "Aprimora uma passiva", "Улучшает пассивку"]),
    ("The cat dies", ["Le chat meurt", "Die Katze stirbt", "Il gatto muore", "O gato morre", "Кот умирает"]),
    ("Leaves the team for a while", ["Quitte l'équipe un moment", "Verlässt das Team eine Weile", "Lascia la squadra per un po'", "Sai da equipe por um tempo",
        "На время уходит из отряда"]),
    ("Opens a shop", ["Ouvre une boutique", "Öffnet einen Laden", "Apre un negozio", "Abre uma loja", "Открывает лавку"]),
    ("Battle", ["Combat", "Kampf", "Combattimento", "Batalha", "Бой"]),
    ("Gets old", ["Vieillit", "Wird alt", "Invecchia", "Envelhece", "Стареет"]),
    ("Shuffles its abilities", ["Mélange ses compétences", "Mischt seine Fähigkeiten", "Mescola le sue abilità", "Embaralha suas habilidades", "Перемешивает умения"]),
    ("Transforms an item", ["Transforme un objet", "Verwandelt einen Gegenstand", "Trasforma un oggetto", "Transforma um item", "Превращает предмет"]),
    ("Copy for the team", ["Copie pour l'équipe", "Kopie fürs Team", "Copia per la squadra", "Cópia para a equipe", "Копия для отряда"]),
    ("Enemies start with ", ["Les ennemis commencent avec ", "Gegner beginnen mit ", "I nemici iniziano con ", "Os inimigos começam com ", "Враги начинают с: "]),
    ("Enemies die when the next battle starts", ["Des ennemis meurent au début du prochain combat", "Gegner sterben zu Beginn des nächsten Kampfes",
        "Alcuni nemici muoiono all'inizio del prossimo combattimento", "Inimigos morrem no início da próxima batalha", "В начале следующего боя умирают враги"]),
    ("Status effects when the next battle starts", ["États au début du prochain combat", "Zustände zu Beginn des nächsten Kampfes",
        "Stati all'inizio del prossimo combattimento", "Estados no início da próxima batalha", "Состояния в начале следующего боя"]),
    ("Something changes next battle", ["Quelque chose change au prochain combat", "Im nächsten Kampf ändert sich etwas", "Qualcosa cambia nel prossimo combattimento",
        "Algo muda na próxima batalha", "В следующем бою что-то изменится"]),
    ("Nothing", ["Rien", "Nichts", "Nulla", "Nada", "Ничего"]),
    ("The tile under the cat changes", ["La case sous le chat change", "Das Feld unter der Katze ändert sich", "La casella sotto il gatto cambia",
        "O espaço sob o gato muda", "Клетка под котом меняется"]),
    ("Temporary Strength", ["Force temporaire", "Vorübergehende Stärke", "Forza temporanea", "Força temporária", "Временная сила"]),
    ("Goes first", ["Joue en premier", "Ist zuerst dran", "Gioca per primo", "Joga primeiro", "Ходит первым"]),
    ("Full starting mana", ["Mana de départ au maximum", "Volles Start-Mana", "Mana iniziale al massimo", "Mana inicial no máximo", "Полная мана на старте"]),
    ("Starting mana", ["Mana de départ", "Start-Mana", "Mana iniziale", "Mana inicial", "Мана на старте"]),
    ("Uses an ability at the start", ["Utilise une compétence au début", "Setzt zu Beginn eine Fähigkeit ein", "Usa un'abilità all'inizio",
        "Usa uma habilidade no início", "Применяет умение в начале"]),
];

/// `en` in `lang`, if it is one of LANGS and the text is in the table.
pub fn word(lang: &str, en: &str) -> Option<&'static str> {
    let i = LANGS.iter().position(|l| *l == lang)?;
    WORDS.iter().find(|w| w.0 == en).map(|w| w.1[i])
}

#[cfg(test)]
mod tests {
    /// Every English text events.rs passes to t() (and the statuses without a text of their own) is in the table,
    /// with the same gaps.
    #[test]
    fn all_there() {
        let src = include_str!("events.rs");
        let lit = |s: &str| -> Option<(String, usize)> {
            let s0 = s.find('"')?;
            let mut out = String::new();
            let mut it = s[s0 + 1..].char_indices();
            while let Some((i, c)) = it.next() {
                match c { '\\' => { it.next(); } '"' => return Some((out, s0 + 1 + i + 1)), c => out.push(c) }
            }
            None
        };
        let mut found = Vec::new();
        for (p, _) in src.match_indices("self.t(") {
            let rest = &src[p + 7..];
            if !rest.trim_start().starts_with('"') { continue }
            let (_, end) = lit(rest).unwrap();
            let rest = rest[end..].trim_start().trim_start_matches(',').trim_start();
            if rest.starts_with('"') { found.push(lit(rest).unwrap().0) }
        }
        let table = &src[src.find("const NO_TEXT").unwrap()..];
        for line in table.lines().skip(1).take_while(|l| l.trim_start().starts_with("(\"")) {
            found.push(line.rsplit("\", \"").next().unwrap().trim_end_matches("\"),").to_string());
        }
        assert!(found.len() > 40, "{found:?}");
        for en in &found {
            let w = super::WORDS.iter().find(|w| w.0 == en).unwrap_or_else(|| panic!("missing in words.rs: {en:?}"));
            for t in w.1 { assert_eq!(t.contains("{0}"), en.contains("{0}"), "{en:?} -> {t:?}") }
        }
    }
}
