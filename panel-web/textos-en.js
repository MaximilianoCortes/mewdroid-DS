// English texts of the panel: Spanish text in the code → English. {0}, {1}… are filled in by T`…` (panel.js).
// One file per language (textos-<lang>.js), all with the same keys; tools/check_panel_texts.py checks them.
// Game terms (Downed, Retired, Examine, Tactical View…) follow the game's own English text.
const TX = {
  // words
  " y ": " and ", " · escudo {0}": " · shield {0}", "Escudo": "Shield", "Salud": "Health", "Maná": "Mana",
  "Abalorio": "Trinket", "Arma": "Weapon", "Comida": "Food", "Usar": "Use", "Va sobre este gato: toca «Usar» para confirmar": "Targets this cat: tap Use to confirm", "Usos que le quedan: {0}": "Uses left: {0}", "Objeto": "Item", "Cabeza": "Head", "Cara": "Face", "Cuello": "Neck",
  "común": "common", "poco común": "uncommon", "rara": "rare", "legendaria": "legendary", "{0} {1}": "{0} · {1}",
  "Pasiva": "Passive", "Pasiva mejorada": "Upgraded passive", "Pasivas: {0}": "Passives: {0}", "Pasivas de {0}": "{0}'s passives", "Pasivas": "Passives", "Trastorno": "Disorder", "Cartas": "Cards", "Lleva": "Equipped", "Lleva:": "Equipped:",
  "Monedas": "Coins", "vida": "health", "Enemigo": "Enemy", "Clases": "Classes", "Evento": "Event", "Total": "Total",
  "Macho": "Male", "Hembra": "Female", "Sin sexo": "No sex",
  "Desván": "Attic", "Planta baja": "First floor", "Primera planta": "Second floor", "Sótano": "Basement",
  // fight
  "¡Te toca!": "Your turn!", "Esperando turno…": "Waiting for a turn…",
  "No puedo leer las cartas en esta partida.<br>Los botones de abajo siguen funcionando.": "I can't read the cards in this game.<br>The buttons below still work.",
  "{0} · vida {1}/{2}": "{0} · health {1}/{2}", "Vida {0}/{1}": "Health {0}/{1}", "vida {0}/{1}": "health {0}/{1}", "{0} · vida {1} · maná {2}": "{0} · health {1} · mana {2}",
  "Ficha de {0}": "{0}'s details", "Escudo: {0}": "Shield: {0}", "Estados: {0}": "Statuses: {0}", "Estados de {0}": "{0}'s statuses", "{0} de escudo": "{0} shield",
  "Bloquea el daño que recibe hasta que se gasta.": "Blocks incoming damage until it runs out.",
  "todo": "all", "gratis": "free", "Gratis": "Free", "Todo el maná": "All mana", "{0} de maná": "{0} mana", "Cancelar": "Cancel",
  "Suelta para cerrar sin usarla": "Release to close without using it", "Toca para cerrar": "Tap to close",
 "Es su turno. Espera a que acabe.": "It's their turn. Wait for it to end.", "Sus ataques": "Attacks",
  "{0} ha caído": "{0} is downed", "Ha caído": "Downed", "Ha muerto": "Dead", "{0} ha muerto": "{0} has died", "1 gato muerto": "1 cat dead", "{0} gatos muertos": "{0} cats dead", "Cuerpo {0}/{1}": "Body {0}/{1}",
  "Fin del combate": "Battle over", "Nadie ha caído": "Nobody was downed", "Han caído todos": "Everyone was downed", "Hoy no hay caja": "No box today", "Termina el día para tener otra": "End the day to get a new one", "Muertos · su cuerpo sigue en casa": "Dead · their body is still in the house", "1 gato caído": "1 cat downed", "{0} gatos caídos": "{0} cats downed",
  "remates": "kills", "habilidades": "abilities",
  // adventure box
  "Me he parado": "Stopped", "no ha salido de la caja": "didn't leave the box", "el juego no lo deja entrar": "the game won't let it in",
  "A la caja": "Into the box", "Fuera de la caja": "Out of the box", "{0} se queda en casa": "{0} stays home", "{0} se va de aventura": "{0} is going on an adventure",
  "No ha salido": "Didn't leave", "No ha entrado": "Didn't get in", "El juego no deja sacar a {0}": "The game won't let {0} out", "El juego no deja meter a {0}": "The game won't let {0} in",
  "No lo encuentro": "Can't find it", "{0} no está ahora en casa": "{0} isn't home right now",
  "En la caja": "In the box", "Meter en la caja de aventura": "Put in the adventure box", "Sacar de la caja de aventura": "Take out of the adventure box",
  "La caja de aventura ya está llena": "The adventure box is full", "Entra en casa para meterlos en la caja": "Go home to put them in the box", "Ya están en la caja": "Already in the box",
  "Cambiar la caja por estos {0}": "Swap the box for these {0}", "Meter los {0} en la caja": "Put all {0} in the box", "Meter los {0} que faltan en la caja": "Add the {0} missing to the box",
  // home
  "En casa": "At home", "Día {0}": "Day {0}", "Jefe en 1 día": "Boss in 1 day", "Jefe en {0} días": "Boss in {0} days",
  "Pueden ir de aventura": "Ready for adventure", "Gatitos · aún no pueden salir de aventura": "Kittens · too young for adventures",
  "Vagabundo, fuera de casa": "Stray, outside the house",
  "Jubilados · ya no salen de aventura, pero pueden defender la casa": "Retired · no more adventures, but they can defend the house",
  "Jubiladísimos · ya defendieron la casa y no vuelven a luchar": "Ultra retired · they defended the house and won't fight again",
  "Jubiladísimo: ya defendió la casa y no vuelve a luchar": "Ultra retired: defended the house and won't fight again",
  "Jubilado: no puede volver a salir de aventura": "Retired: can't go on adventures again",
  "No hay {0} en casa": "No {0} at home", "Toca la clase de arriba para quitar el filtro.": "Tap the class above to clear the filter.",
  "No veo gatos en casa": "No cats at home", "Cuando el juego guarde la partida aparecerán aquí.": "They will show up here once the game saves.",
  "Sin cartas aprendidas": "No cards learned", "Ordenar la lista": "Sort the list", "Ordenar por {0}": "Sort by {0}", "Jóvenes": "Young", "quitar filtro": "clear filter",
  "Filtrar por clase": "Filter by class", "Toca una para ver solo esos gatos": "Tap one to see only those cats",
  "Sugerir equipo": "Suggest team", "Equipo sugerido": "Suggested team",
  "Los que más suman, con clases distintas si se puede y cubriendo todas las características": "Highest totals, with different classes if possible and every stat covered",
  "el mejor en {0} ({1})": "best {0} ({1})", "{0} en total": "{0} in total", "Nadie puede salir": "Nobody can go", "No hay gatos libres para ir de aventura": "No cats are free to go on an adventure",
 "Toda la casa": "Whole house", "Tu casa": "Your house",
  "Los números de los carteles del juego · toca para cerrar": "The numbers on the signs in the game · tap to close",
  "({0} de muebles − {1} por gatos de más)": "({0} from furniture − {1} for extra cats)",
  "Cada habitación cuenta por separado, salvo el atractivo, que es de toda la casa. La comodidad baja 1 por cada gato a partir del quinto en la misma habitación: repartirlos ayuda. La caca resta comodidad y salud.":
    "Each room counts on its own, except Appeal, which covers the whole house. Comfort drops by 1 for every cat from the fifth on in the same room, so spreading them out helps. Poop lowers Comfort and Health.",
  // family
  "Familia": "Family", "Hija de {0} y {1}": "Daughter of {0} and {1}", "Hijo de {0} y {1}": "Son of {0} and {1}", "Cría de {0} y {1}": "Child of {0} and {1}",
  "un gato que ya no está": "a cat that is gone", "Llegó de fuera: sus padres no son de tu casa": "Came from outside: its parents aren't from your house",
  "Mejores parejas en casa": "Best mates at home",
  "Cada gatito saca cada característica de uno de los dos padres: estos números son lo máximo que puede sacar (con más Estimulación en casa, más fácil). En verde, lo que mejora a {0}.":
    "A kitten takes each stat from one of its parents: these numbers are the most it can get (more Stimulation at home makes it likelier). Green marks what improves on {0}.",
  // details of a cat
  "nivel {0}": "level {0}", "lesionado": "injured", "Lesión:": "Injury:", "Lesiones:": "Injuries:", "{0} y otras": "{0} and others",
  "Sin objeto": "No item", "No disponible": "Not available",
  "¡Le queda 1 golpe!": "1 hit left!", "{0}: si le vuelven a pegar, muere de verdad": "{0}: one more hit and they die for good", "(ya contado)": "(already counted)",
  "Toca una carta para leer qué hace": "Tap a card to read what it does", "Murió el día {0}": "Died on day {0}", "El juego no trae descripción.": "The game has no description.",
  // adventure and events
  "De aventura": "On an adventure", "Fuera de combate": "Out of battle",
  "Aún no conozco a tu equipo": "I don't know your team yet", "Aparecerá aquí en cuanto el juego guarde o cada gato juegue su primer turno.": "It will show up here once the game saves or each cat plays its first turn.",
 "a veces": "sometimes",
  "Ver el equipo": "See the team", "Sin tirada": "No check", "Pide llevar: {0}": "Needs: {0}", "Pide algo": "Has a requirement", "Lo lleva {0}": "Carried by {0}",
  ", pero el evento lo hace {0}": ", but {0} is doing the event", "Nadie del equipo lo lleva": "Nobody on the team has it", "lo hace": "doing it",
  "Si sale bien": "On success", "Si sale mal": "On failure", "Qué pasa": "What happens",

  // fixed texts of index.html
  "Orden de turnos": "Turn order", "Ficha del enemigo": "Enemy details", "Mover": "Move", "Terminar turno": "End Turn",
  "Pausa (mantén pulsado para los ajustes del panel)": "Pause (hold for the panel settings)", "Examinar": "Examine", "Vista táctica": "Tactical View",
  "Resumen del combate": "Battle summary", "Tu equipo": "Your team", "Ajustes del panel": "Panel settings", "Colores según quién juega": "Colors follow the active cat",
  "Sí": "Yes", "No": "No", "Vibración": "Vibration", "Atenuar si no lo tocas": "Dim when not touched", "30 s": "30 s", "45 s": "45 s", "2 min": "2 min", "Nunca": "Never",
  "Tamaño de letra": "Text size", "Normal": "Normal", "Grande": "Large", "«Terminar turno»": "“End Turn”", "A la derecha": "On the right", "A la izquierda": "On the left",
  "Se guardan solos. Para volver aquí: el engranaje de arriba a la derecha fuera de combate, o mantén pulsada la pausa en combate.": "Saved automatically. To come back: the gear at the top right out of battle, or hold pause in battle.",
  "Listo": "Done",
  "Ataques": "Attacks", "Ataque elegido": "Chosen attack", "Elige dónde en la pantalla de arriba": "Pick a target on the top screen", "Gatos animados": "Animated cats",
  "Habitaciones": "Rooms", "Nv. {0}": "Lv. {0}", "libre": "empty", "{0}, en la caja": "{0}, in the box",
};
