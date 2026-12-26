# Sincronización con el Peanuts oficial (26/12/2026)

- **Versión oficial 0.2.3** (`075173975`): ya está unida en `main` del fork, publicada como v0.2.3.5. Falta probarla en un dispositivo.
- **dev** (`15348bac7`): 9 commits que el fork todavía no tiene. Se unen sin conflictos de texto (`git merge-tree`); no se compilaron ni se probaron.
  - `15348bac7` companions: lectura de la memoria de fuentes compartidas del sistema
  - `cd065c996` controles: gatillos por los ejes Z / RZ en mandos sin mapa propio
  - `13d0a2f2f` NSP/XCI directo: conserva la versión del archivo base
  - `66f3dd106` menú del juego: sin barra inferior cuando no hay mando
  - `4c2f71a9b`, `33bbb6bc5`, `60b62eacf`, `7e2c3f1fe`: FAQ, lista de juegos, kits y créditos
  - `949dcb797` **a decidir:** el build de release trae encendida la cuenta de peanuts-native.dev y "Send report". En el fork está apagado; se deja así con `-PnxSiteLink=false`.
- No tocan Android GL, Vulkan Android, el perfil de FF7 (0100A5B00BDC6000) ni otros perfiles.
- **PR #3154** (Android GL): sigue abierto, mismo commit `95af705f6`.
- **Para unir dev:** `git fetch origin +refs/heads/dev:refs/remotes/origin/dev` (el clon solo sigue `main`) y `git merge origin/dev`. `main` ya usa las carpetas nuevas.

Esta rama solo guarda el estado de la tarea diaria. `main` no se toca desde acá.
