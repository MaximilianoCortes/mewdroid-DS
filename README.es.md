<p align="center">
  <img src="docs/images/mewdroid-ds-title.png" alt="MewDroid DS!" width="420">
</p>

<p align="center">
  <img src="docs/images/logo.png" alt="Emblema de MewDroid DS de consola de doble pantalla" width="160">
</p>

<p align="center">
  <strong>Port no oficial de <em>Mewgenics</em> para Android ARM64 — pensado para consolas de doble pantalla con integración nativa de Steam.</strong>
</p>

<p align="center">
  <code>v1.0.6</code> · Clean-Room Lazy JIT ARM64 NEON · Steam Cloud, Depot y Logros en vivo · Menú en 7 idiomas · Licencia GPLv3+
</p>

<p align="center">
  <em>Read in English: <a href="README.md">README.md</a> · Deutsche Version (upstream): <a href="README.de.md">README.de.md</a></em>
</p>

---

**MewDroid DS** ejecuta la versión de PC de **Mewgenics** de forma nativa en Android (`arm64-v8a`) usando un Clean-Room Lazy JIT ARM64 NEON en Rust/Cranelift, un runtime Win64 propio en C, SDL3 y OpenGL ES — **sin Wine, sin Box64 y sin emuladores**.

> **Atribución y origen:**
> **Basado en MewDroid Duo de espi0207, https://github.com/espi0207/mewdroid-duo**, creador del panel en vivo de segunda pantalla (`panel-web` / `panelkit`), las optimizaciones del JIT ARM64 NEON / GPU y el launcher original. Ambos proyectos se apoyan en el trabajo fundacional de **zwaetschge** (`mewgenics-android`), autor del runtime Win64, del pipeline de recompilación y del Lazy JIT ARM64. Sin su trabajo, MewDroid DS no existiría.

> **Aviso de hardware probado:**
> Por ahora, **MewDroid DS ha sido probado y ajustado principalmente en una AYN Thor Pro (12 GB de RAM, Snapdragon 8 Gen 2 / Adreno 740)**, corriendo con fluidez a **60 fps con ambas pantallas OLED activas**. Aunque debería funcionar también en otros dispositivos Android ARM64 (incluidos teléfonos o tablets de una sola pantalla, donde el panel inferior queda desactivado), ¡los reportes de prueba en otros equipos son muy bienvenidos!

---

## Características principales

### 1. Integración nativa con Steam (JavaSteam / protocolo CM)
- **Inicio de sesión directo desde el Launcher** (código QR o credenciales de Steam).
- **Descarga directa acelerada por rama (`v1.0.3+`):** baja o actualiza tu copia legal (`Mewgenics.exe` y `resources.gpak`) directo a la consola usando **16 workers en paralelo repartidos en 4 clientes CDN** con conmutación automática y escritura posicional sin bloqueos, eligiendo entre la rama **Estable** o **Beta**.
- **Steam Cloud con protección anti-borrado:** comprobación solo de descarga antes de lanzar, subida automática tras guardar archivos `.sav` (ruta canónica `%WinAppDataRoaming%` + `CompleteAppUploadBatchBlocking`), diálogo interactivo de conflictos con respaldos `.zip` rotativos automáticos y **bloqueo automático de subida en builds Beta**.
- **Logros de Steam en vivo:** anuncia `CMsgClientGamesPlayed` (AppID `686060`), espera confirmación real del servidor (`ClientStoreUserStatsResponse`), fusiona máscaras de bits sin sobrescribir progreso previo y mantiene una cola offline persistente.

### 2. Experiencia Dual-Screen, perfiles AMOLED y controles físicos (AYN Thor)
- **Launcher y escena de carga estilo Mewgenics:** interfaz estética de papel rasgado en **7 idiomas** (Español, English, Deutsch, Français, Italiano, Português, Русский), navegable con mando y animación de carga fluida a 60 fps.
- **Perfiles granulares AMOLED y batería para la pantalla inferior:** fondo negro puro `#000000` **activado por defecto**, con cambio rápido entre **Normal**, **AMOLED**, **Eco AMOLED** y **Personalizado** — permitiendo ajustar por separado el fondo negro puro, la velocidad de sondeo pasivo (`150 ms` / `320 ms` / `700 ms`, con despertar inmediato de ~45 ms al tocar o pulsar un botón) y los segundos de atenuación rápida (`Nunca` / `10 s` / `15 s` / `30 s` / `60 s`) **sin modificar jamás tu brillo de hardware**.
- **Sin HUD arriba (nativo):** oculta la barra inferior de combate, barra de estado y orden de turnos redundantes en la pantalla superior usando el flag nativo del motor (`TacticsTest+0xb4`), sin recortes ni zoom artificial, funcionando tanto en **Estable (`1.1.21239`)** como en **Butch Jobs (`1.2.21765`)**.
- **Configuración DS in-game (⚙️):** menú en vivo accesible en pleno combate con atajos de cruceta personalizables en 4 direcciones, Stick derecho apunta, Sin HUD arriba, Auto-zoom en combate, Zoom de cámara + / −, selector de perfil AMOLED, Logros y Steam Cloud HUD y Ajustes visuales del panel.
- **Trackpad dedicado y limpio** + **Terminar turno real (`F5`) con regeneración exacta de maná** + **Auto-pausa al cerrar la tapa**.

### 3. Optimizaciones de JIT ARM64, GPU y batería (sin sacrificar calidad)
- **Lazy JIT ARM64 NEON:** más de 90 instrucciones SSE/SSE2 compiladas nativamente a ARM64 NEON, llamadas directas enlazadas, fusión de comparación+salto, atómicas LSE, `REP STOS`/`MOVS` vectorizados y caché por build indexada por SHA-256 (`user/jit_cache/<sha256>/`).
- **50% menos trabajo de GPU en combates + ahorro de ancho de banda TBDR:** iluminación del suelo en 16 bits (`RGBA16F`), más de 4.600 llamadas GL redundantes eliminadas por frame (`gl_state.c` + caché de bindings `gl_es.c` para `glBindTexture`/`glBindBuffer`/`glBindFramebuffer`), descarte TBDR `glInvalidateFramebuffer(GL_DEPTH, GL_STENCIL)` antes del swap para Adreno/Mali, S3TC/DXT5 hardware autoverificado (`gl_s3tc.c`), búfer staging para `glBufferSubData` en Adreno, caché persistente de binarios de shaders y opciones de **Detalle del dibujo** y **Efectos ligeros**.
- **Reemplazos nativos ARM64 y bucles sin desperdicio:** teselador `libtess2`, descompresión `libdeflate 1.25`, compresión DXT5 NEON, mezcla de audio en C + rutas rápidas de silencio/ganancia unitaria/estéreo directo, pool lock-free para bloques pequeños, `SDL_GetPerformanceCounter` sin mutex, readahead secuencial de 256 KB, condvars `CLOCK_MONOTONIC` por objeto, ADPF (`APerformanceHintManager`), deduplicación FNV-1a en C del panel, timers en 0 Hz al atenuar la pantalla inferior, pausa de la píldora táctil oculta y sondeo pasivo de Steam a 0.2 Hz.

---

## Hoja de ruta (Roadmap)

- **`v1.0.0` (Completada):** Primer hito jugable completo — rebrand MewDroid DS, integración con Steam (Descarga directa, Cloud y Logros), soporte Beta, Sin HUD arriba nativo y Configuración DS personalizable in-game.
- **`v1.0.1` (Completada — QoL + Steam Cloud arreglado):** Corrección integral de Steam Cloud (`%WinAppDataRoaming%`, `CompleteAppUploadBatchBlocking`, hooks `FlushFileBuffers`/`-journal`/rename y migración de saves offline), botón manual *Sincronizar Cloud ahora* con diálogo de conflictos, exportar/importar respaldos `.zip` y auto-pausa al cerrar la tapa.
- **`v1.0.2` (Completada — Eficiencia energética y anti-borrado):** Condvars `CLOCK_MONOTONIC` por objeto, eliminación de *busy-waits*, 70% menos spin en `SDL_DelayPrecise`, S3TC selectivo, `mew_housecat_hook` optimizado, `REP STOS`/`MOVS` vectorizados, protección anti-borrado en primer inicio de Cloud y confirmación real en logros.
- **`v1.0.3` (Completada — Sincronización upstream 0.6.1, Descargador 16 workers, 7 idiomas, Perfiles AMOLED y Firma persistente):** Integración completa de las mejoras de JIT ARM64 NEON / GPU / runtime de `mewdroid-duo` hasta `0.6.1`, descarte TBDR de depth/stencil en Adreno, caché GL ampliada, timers en 0 Hz al reposar el panel inferior, descargador de Steam con 16 workers y 4 CDNs, menú de inicio en 7 idiomas, perfiles AMOLED/Eco granulares, licencia GPLv3+ y firma persistente para actualizaciones directas en Obtainium.
- **`v1.0.4` (Completada — Auditoría profunda del sistema, paridad Butch Jobs 1.2.21765 y cero desperdicio):** Compatibilidad dinámica `mew_build` del panel/HUD para Butch Jobs `1.2.21765`, guarda anti-crash en JIT para builds Beta no listadas, carga determinista ordenada de mods, caché GLES de `glBindTexture`/`glBindBuffer`, reloj `SDL_GetPerformanceCounter` sin mutex, deduplicación FNV-1a sin asignaciones + backoff al pensar en combate, 25× menos despertares ociosos de Steam CM3, cero despertares/GC de la píldora oculta y liberación de ~6–8 MB de RAM de bitmaps de carga.
- **`v1.0.5` (Completada — Corrección de regresión, caché FBO y rutas rápidas DSP de audio):** Resuelta la colisión de `glDeleteProgram`/`glLinkProgram` para garantizar caché persistente de shaders + invalidación `gl_state` determinista, añadida caché GLES de `glBindFramebuffer`, rutas rápidas de audio (`g==1`, bus silenciado y estéreo directo sin shuffles) en `mew_natives.c` y 3× menos IPCs térmicos síncronos en el hilo de render.
- **`v1.0.6` (Actual — Corrección de carga de partidas, patitas centradas y UX sin scroll al faltar archivos):** Corregido `ISteamUser::BLoggedOn()` devolviendo `0` al iniciar + respaldo temprano `W64_STEAM_ID` para que las partidas descargadas de Steam Cloud carguen siempre, geometría de patitas centrada matemáticamente en `(12, 12)` + selectores uniformes de `86 dp`, y panel izquierdo compacto cuando faltan archivos del juego para ver los botones de descarga e importación sin hacer scroll.

---

## Instalación y uso

1. Instala `MewDroid-DS-1.0.6.apk` desde [Releases](../../releases) (o actualízalo con **Obtainium**):
   ```sh
   adb install -r out/MewDroid-DS-1.0.6.apk
   ```
   - **Obtainium y actualizaciones sin perder datos (`v1.0.3+`):** A partir de `v1.0.3`, las releases oficiales se firman siempre con la misma clave persistente de lanzamiento, por lo que todas las futuras actualizaciones se instalan encima **sin volver a descargar el juego ni volver a iniciar sesión en Steam**. *(Si vienes de `v1.0.2` o anterior, sincroniza/respalda tus partidas una vez, desinstala el APK viejo y realiza una instalación limpia; de ahí en adelante es automático.)*
   - *(El APK mantiene `io.github.espi0207.mewdroidduo` como `applicationId` por defecto; define `MEW_APP_ID` al compilar si prefieres una instalación paralela).*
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

Esto compila `jit/` y `panelkit/` (`libmewjit.a`), enlaza `libmain.so` sin código del juego y genera `out/MewDroid-DS-1.0.3.apk`.

---

## Avisos importantes (Disclaimers)

### Transparencia sobre el uso de Inteligencia Artificial
Este fork (**MewDroid DS**) fue desarrollado con **asistencia intensiva de herramientas de Inteligencia Artificial** (ingeniería y refactorización en C/Java/Kotlin/JS, integración con Steam, interfaz del launcher y panel inferior, análisis asistido de offsets y estilización de assets gráficos). Todos los cambios fueron dirigidos, revisados, compilados y validados iterativamente en hardware real (**AYN Thor Pro 12 GB**) por el autor.

### Aviso legal y derechos de autor
**Este repositorio y sus releases NO incluyen ni distribuyen ningún archivo, binario ni asset de *Mewgenics*.** Debes aportar `Mewgenics.exe` y `resources.gpak` desde tu propia copia legal de Steam.

*Mewgenics* es © Glaiel Games / Edmund McMillen y Tyler Glaiel. Este es un port técnico no oficial de la comunidad y **no está afiliado, respaldado ni soportado por Glaiel Games ni por Valve/Steam**.

---

## Licencia

Desde `v1.0.3` en adelante, **MewDroid DS** en su conjunto es software libre bajo licencia **GNU General Public License v3.0 o posterior (GPLv3+)** (ver [`LICENSE`](LICENSE) y [`NOTICE.md`](NOTICE.md)):
- **Basado en MewDroid Duo de espi0207, https://github.com/espi0207/mewdroid-duo**
- © 2026 **zwaetschge** (port original `mewgenics-android`, MIT — ver [`LICENSE-MIT.txt`](LICENSE-MIT.txt))
- © 2026 **espi0207** (segunda pantalla, JIT NEON y optimizaciones GPU de `mewdroid-duo`)
- © 2026 **Maximiliano Cortés** (cambios de `MewDroid DS`)

Los componentes de terceros y sus licencias figuran en [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md). El juego, su código ejecutable y sus datos siguen siendo propiedad exclusiva de sus respectivos dueños.
