<p align="center">
  <img src="docs/images/mewdroid-ds-title.png" alt="MewDroid DS!" width="420">
</p>

<p align="center">
  <img src="docs/images/logo.png" alt="Emblema de MewDroid DS con Choclo y Alba dentro de una consola de doble pantalla" width="160">
</p>

<p align="center">
  <strong>Port no oficial de <em>Mewgenics</em> para Android ARM64 — pensado para consolas de doble pantalla con integración nativa de Steam.</strong>
</p>

<p align="center">
  <code>v1.0.2</code> · Clean-Room Lazy JIT (ARM64) · Steam Cloud y Logros en vivo · Soporte de ramas Beta · Licencia MIT
</p>

<p align="center">
  <em>Read in English: <a href="README.md">README.md</a> · Deutsche Version (upstream): <a href="README.de.md">README.de.md</a></em>
</p>

---

**MewDroid DS** ejecuta la versión de PC de **Mewgenics** de forma nativa en Android (`arm64-v8a`) usando un Clean-Room Lazy JIT en Rust/Cranelift, un runtime Win64 propio en C, SDL3 y OpenGL ES — **sin Wine, sin Box64 y sin emuladores**.

> **Origen y créditos del fork:**
> Este repositorio es un fork de [**espi0207/mewdroid-duo**](https://github.com/espi0207/mewdroid-duo), creador del panel en vivo de segunda pantalla (`panel-web` / `panelkit`) y del launcher original. Ambos proyectos se apoyan en el trabajo fundacional de **zwaetschge** (`mewgenics-android`), autor del runtime Win64, del pipeline de recompilación y del Lazy JIT ARM64. Sin su trabajo, MewDroid DS no existiría.

> **Aviso de hardware probado (`v1.0.0`):**
> Por ahora, **MewDroid DS solo ha sido probado y ajustado en una AYN Thor Pro (12 GB de RAM, Snapdragon 8 Gen 2 / Adreno 740)**, donde corre a **60 fps con ambas pantallas activas consumiendo ~4.5 W** durante el juego normal. Aunque debería funcionar también en otros dispositivos Android ARM64 (incluidos teléfonos o tablets de una sola pantalla, donde el panel inferior queda desactivado), todavía no se ha verificado fuera de la **AYN Thor Pro 12 GB**. ¡Los reportes de prueba en otros equipos son más que bienvenidos!

---

## Novedades de MewDroid DS `v1.0.0`

`v1.0.0` marca el **primer hito completamente jugable** de este fork:

### 1. Integración nativa con Steam (JavaSteam / protocolo CM)
- **Inicio de sesión directo desde el Launcher** (código QR o credenciales de Steam).
- **Descarga directa del juego por rama:** baja tu copia legal (`Mewgenics.exe` y `resources.gpak`) directo a la consola eligiendo entre la rama **Estable** o **Beta**.
- **Steam Cloud:** descarga antes de lanzar y subida automática tras guardar archivos `.sav` con verificación SHA-1, respaldos `.zip` rotativos automáticos y **bloqueo automático de subida en builds Beta** para proteger tu partida principal.
- **Logros de Steam en vivo:** anuncia `CMsgClientGamesPlayed` (AppID `686060`), fusiona máscaras de bits sin sobrescribir tu progreso previo y mantiene una cola offline persistente para cuando juegues sin conexión.

### 2. Soporte de ramas Beta y múltiples versiones
- **Caché JIT indexada por SHA-256 (`user/jit_cache/<sha256>/`):** permite alternar entre actualizaciones o builds Beta sin corromper el código ARM64 traducido.
- **Pattern scanning dinámico (AoB / RTTI):** los hooks del runtime y lectores del panel inferior se adaptan dinámicamente a cambios del binario con degradación segura.
- **Perfiles separados:** carpetas de juego y guardado independientes para **Estable** y **Beta**.

### 3. Experiencia Dual-Screen y controles físicos (AYN Thor)
- **Launcher y escena de carga estilo Mewgenics:** interfaz estética de papel rasgado navegable con mando + animación de carga fluida a 60 fps protagonizada por **Choclo y Alba**.
- **Sin HUD arriba (nativo):** oculta la barra inferior de combate, barra de estado y orden de turnos redundantes en la pantalla superior usando el flag nativo del motor (`TacticsTest+0xb4`), sin recortes ni zoom artificial.
- **Configuración DS in-game (⚙️):** menú en vivo en la pantalla inferior accesible en pleno combate:
  - **Atajos de cruceta personalizables en 4 direcciones** (se cambian y prueban al instante): por defecto `▲ Mover`, `▼ Habilidades`, `◀ Terminar turno`, `▶ Ataque básico` (con 1 o 2 toques extra a la derecha pasas directo a Objetos). El foco de la cruceta queda aislado en el panel inferior mientras eliges acción y vuelve al juego arriba al apuntar.
  - **Stick derecho apunta (`Stick der. apunta`):** invierte en vivo el stick derecho con el izquierdo para navegar abajo con la cruceta izquierda y apuntar arriba con el stick derecho (mientras el stick izquierdo mueve la cámara).
  - Controles en vivo de **Sin HUD arriba**, **Auto-zoom en combate**, **Zoom de cámara + / −**, **Logros y Steam Cloud** y **Ajustes visuales del panel**.
- **Trackpad dedicado y limpio:** solo el área táctil + `Clic izq` y `Clic der`.
- **Terminar turno real (`F5`) + regeneración exacta de maná:** muestra el maná exacto que ganarás al terminar turno (`+X`) leído directo del motor y pastillas de pasivas mucho más legibles.

### 4. Base de rendimiento para Snapdragon 8 Gen 2 / Adreno 740
- **Sincronización a 60 Hz fijos** con la segunda pantalla activa (120 Hz disponibles en pantalla única).
- Caché persistente de binarios de shaders GLES (`GL_OES_get_program_binary`), perfil dinámico de RAM y soporte `APerformanceHintManager` (ADPF).

---

## Conoce a Choclo y Alba (Curiosidad de los assets)

<p align="center">
  <img src="docs/images/choclo-and-alba.jpg" alt="Choclo (gatito blanco con collar amarillo) y Alba (gatita gris con collar verde) al estilo Mewgenics" width="520">
</p>

Como guiño personal del fork, los dos gatos reales del autor protagonizan el icono de la aplicación, el emblema del launcher y la animación de carga, dibujados con la estética de trazo grueso hecha a mano inspirada en *Mewgenics*:

- **Choclo** — el gatito blanco con manchas oscuras y **collar amarillo** (en la pantalla superior de la DS).
- **Alba** — la gatita gris con **collar verde** (en la pantalla inferior de la DS).

---

## Hoja de ruta (Roadmap)

- **`v1.0.0` (Completada):** Primer hito jugable completo — rebrand MewDroid DS, integración con Steam (Descarga directa, Cloud y Logros), soporte Beta, Sin HUD arriba nativo y Configuración DS personalizable in-game.
- **`v1.0.1` (Completada — Calidad de vida / QoL + Steam Cloud arreglado):** Corrección integral de Steam Cloud (ruta canónica `%WinAppDataRoaming%`, `CompleteAppUploadBatchBlocking`, `client_id`/`app_build_id`, desbloqueo de builds `public` actualizados, hooks `FlushFileBuffers`/`-journal`/rename y migración de saves offline), botón manual *Sincronizar Cloud ahora* con diálogo interactivo de conflictos, exportar/importar respaldos locales `.zip` desde el Launcher, auto-pausa al cerrar la tapa y Modo Eco AMOLED en la pantalla inferior.
- **`v1.0.2` (Actual — Eficiencia energética y rendimiento interno sin perder calidad):** Eliminación de *thundering-herd* en hilos trabajadores (`wobj_t` con condvars `CLOCK_MONOTONIC` por objeto), limpieza de *busy-waits* y *leaks*, reducción del spin de `SDL_DelayPrecise` en 70% con `yield` ARM64, sonda de audio desactivada por defecto, S3TC/DXT5 hardware selectivo para `GL_TEXTURE_2D` en Adreno 740 + decodificador DXT sin asignaciones, reducción de syscalls en `mew_housecat_hook` (~3,000/s → ~2/s), `REP STOS`/`MOVS` vectorizados en el JIT, protección anti-borrado en primer inicio de Steam Cloud y confirmación real (`ClientStoreUserStatsResponse`) en sincronización de logros.

---

## Instalación y uso

1. Instala `MewDroid-DS-1.0.2.apk` desde [Releases](../../releases) (o compílalo tú mismo):
   ```sh
   adb install -r out/MewDroid-DS-1.0.2.apk
   ```
   *(El APK mantiene `io.github.espi0207.mewdroidduo` como `applicationId` por defecto para actualizar encima de instalaciones previas sin perder tus 5.1 GB de datos ni tu sesión; si quieres instalarlo aparte, define `MEW_APP_ID` al compilar).*
2. Aporta tu propia copia legal de **Mewgenics** (`Mewgenics.exe` + `resources.gpak`, ~5.1 GB):
   - **Opción 1 (Integrada):** Inicia sesión con tu cuenta de Steam en el Launcher y descárgalo directo (Estable o Beta).
   - **Opción 2 (Manual):** Usa **Importar archivos del juego** en el Launcher o copia ambos archivos a `Android/data/io.github.espi0207.mewdroidduo/files/game/`.
3. Abre **MewDroid DS** y pulsa **Jugar**. La primera vez que abras un hash nuevo de `Mewgenics.exe`, el Lazy JIT traduce el ejecutable a ARM64 (~30–45 s en la AYN Thor Pro) y lo guarda en `user/jit_cache/<sha256>/`.

---

## Compilación desde código fuente

### APK Clean-Room Lazy JIT (Recomendado — no requiere `Mewgenics.exe` al compilar)

```sh
git clone https://github.com/MaximilianoCortes/mewdroid-DS.git && cd mewdroid-DS
docker build -t mewgenics-build docker/
docker run --rm -v "$PWD":/w mewgenics-build tools/build.sh --lazy
```

Esto compila `jit/` y `panelkit/` (`libmewjit.a`), enlaza `libmain.so` sin código del juego y genera `out/MewDroid-DS-1.0.2.apk`.

---

## Avisos importantes (Disclaimers)

### Transparencia sobre el uso de Inteligencia Artificial
Este fork (**MewDroid DS**) fue desarrollado con **asistencia intensiva de herramientas de Inteligencia Artificial** (ingeniería y refactorización en C/Java/Kotlin/JS, integración con Steam, interfaz del launcher y panel inferior, análisis asistido de offsets y creación/estilización de los assets de **Choclo y Alba**). Todos los cambios fueron dirigidos, revisados, compilados y validados iterativamente en hardware real (**AYN Thor Pro 12 GB**) por el autor.

### Aviso legal y derechos de autor
**Este repositorio y sus releases NO incluyen ni distribuyen ningún archivo, binario ni asset de *Mewgenics*.** Debes aportar `Mewgenics.exe` y `resources.gpak` desde tu propia copia legal de Steam.

*Mewgenics* es © Glaiel Games / Edmund McMillen y Tyler Glaiel. Este es un port técnico no oficial de la comunidad y **no está afiliado, respaldado ni soportado por Glaiel Games ni por Valve/Steam**.

---

## Licencia

El código de este repositorio está bajo licencia **MIT** (ver [`LICENSE`](LICENSE)):
- © 2026 **zwaetschge** (port original `mewgenics-android`)
- © 2026 **espi0207** (segunda pantalla y launcher de `mewdroid-duo`)
- © 2026 **Maximiliano Cortés** (cambios de `MewDroid DS`)

Los componentes de terceros y sus licencias figuran en [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md). El juego, su código ejecutable y sus datos siguen siendo propiedad exclusiva de sus respectivos dueños.
