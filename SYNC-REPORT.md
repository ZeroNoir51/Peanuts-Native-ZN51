# Sincronización con el Peanuts oficial (28/12/2026)

- **Versión oficial 0.2.3** (`075173975`): ya está unida en `main` del fork, publicada como v0.2.3.5. Falta probarla en un dispositivo.
- **dev hasta el 26/12** (`15348bac7`): 9 commits que el fork todavía no tiene. Se unen sin conflictos de texto (`git merge-tree`); no se compilaron ni se probaron.
  - `15348bac7` companions: lectura de la memoria de fuentes compartidas del sistema
  - `cd065c996` controles: gatillos por los ejes Z / RZ en mandos sin mapa propio
  - `13d0a2f2f` NSP/XCI directo: conserva la versión del archivo base
  - `66f3dd106` menú del juego: sin barra inferior cuando no hay mando
  - `4c2f71a9b`, `33bbb6bc5`, `60b62eacf`, `7e2c3f1fe`: FAQ, lista de juegos, kits y créditos
  - `949dcb797` **a decidir:** el build de release trae encendida la cuenta de peanuts-native.dev y "Send report". En el fork está apagado; se deja así con `-PnxSiteLink=false`.
- No tocan Android GL, Vulkan Android, el perfil de FF7 (0100A5B00BDC6000) ni otros perfiles.
- **Nuevo en dev el 27/12** (`1521c8b26`): 38 commits, 21 sin contar los merges. Con los 9 de antes son 47 pendientes. Se unen a `main` del fork sin conflictos de texto (`git merge-tree`); no se compilaron ni se probaron.
  - **Vulkan Android (5):** `ce4a1060c` memoria con `mremap` atómico, `bfceea194` texturas RGB5A1, `693a04ab4` límites de clip y cull, `b858b7413` aviso de la lista de shaders, `5e6a16525` teléfonos sin Vulkan 1.3
  - **Motor:** `d67c30a49` esperas de hilos sin consumir de más, `c5c6a42bc` companions: lectura de la pila del hilo principal
  - **Mods y armado:** `bec2a169d` instalar un mod ya no se traba en la pregunta del kit, `83e49fdaa` Cancel frena el armado con mods, `7be365fa7` un armado no toma los shaders del juego anterior
  - **Controles:** `e2af478fe` vibración en mandos USB desde el panel del juego
  - El resto: biblioteca, kits, importación, textos y diagnóstico
  - No tocan Android GL ni el perfil de FF7 (0100A5B00BDC6000) ni `games/`. `1a543e152` cambia cómo se instala el perfil genérico de los kits.
- **Nuevo en dev el 28/12** (`3086b5186`): 13 commits, 7 sin contar los merges. Son 60 pendientes en total. Se unen a `main` del fork (`3c13ad50f`, v0.2.3.14) sin conflictos de texto; no se compilaron ni se probaron.
  - **Motor NVN (común, también Vulkan Android):** `4e20447ab` consultar un sync que nunca se envió ya no responde "listo"
  - **Avisos de cierre:** `c81057a66`, `bc0081fef` un juego que se detiene solo muestra su propio texto y no se culpa a la CPU
  - **Kits y shaders:** `3086b5186`, `4cf1a82af`, `0b8b54c28` (juegos de Next Level Games), `752787eec`
  - No tocan Android GL, el perfil de FF7 (0100A5B00BDC6000) ni `games/`.
- **PR #3154** (Android GL): sigue abierto, mismo commit `95af705f6`.
- **Para unir dev:** `git fetch origin +refs/heads/dev:refs/remotes/origin/dev` (el clon solo sigue `main`) y `git merge origin/dev`. `main` ya usa las carpetas nuevas.

Esta rama solo guarda el estado de la tarea diaria. `main` no se toca desde acá.
