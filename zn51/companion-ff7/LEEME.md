# Companion de FINAL FANTASY VII

Segunda pantalla para FF7 (`0100A5B00BDC6000`, update 1.0.3, build `8CAAD5A4E142D2B8…`). Lee los datos del juego y no los modifica.

- Sin partida cargada: la espada del título y el nombre del juego (texto).
- Con partida: ubicación, Gil, tiempo y, por cada miembro del grupo (1 a 3), retrato, nombre, nivel, HP y MP. En batalla, los HP y MP son los de la batalla.
- En batalla, además: TIME, LIMIT, las dos barreras (arriba la física, abajo la mágica), los estados y el marco amarillo de quien tiene el turno.
- En batalla, mientras esta página está a la vista, el juego no dibuja su propio panel (nombres, HP, MP, BARRIER, LIMIT, TIME). Los menús de comandos siguen arriba. Si la página se oculta o el companion se detiene, el panel vuelve solo.

El panel se saca con un *load plan* (`guest/panel.s`, `gen_plan.py`): desvía las dos llamadas con las que el juego dibuja sus ventanas y saltea la número 0. No toca archivos; se aplica al abrir el juego, solo si `main` tiene ahí las instrucciones originales.

Armar: `ANDROID_NDK=<ndk> ./build.sh 0.3.0`. Con `--test` y `RT_HOST` también corre `ff7_test` (un juego simulado en memoria) y deja las capturas en `out/test`.

Las direcciones y de dónde salen están al principio de `ff7_module.cpp`. Fuente: Exo 2 (SIL OFL 1.1). El paquete no incluye arte del juego: los retratos y la espada se leen de `menu_us.lgp` de la copia instalada.
