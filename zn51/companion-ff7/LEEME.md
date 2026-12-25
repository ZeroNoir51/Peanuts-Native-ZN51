# Companion de FINAL FANTASY VII

Segunda pantalla para FF7 (`0100A5B00BDC6000`, update 1.0.3, build `8CAAD5A4E142D2B8…`). Solo lee la memoria del juego, nunca escribe.

- Sin partida cargada: la espada del título y el nombre del juego (texto).
- Con partida: ubicación, Gil, tiempo y, por cada miembro del grupo (1 a 3), retrato, nombre, nivel, HP y MP. En batalla, los HP y MP son los de la batalla.

Armar: `ANDROID_NDK=<ndk> ./build.sh 0.2.0`. Con `--test` y `RT_HOST` también corre `ff7_test` (un juego simulado en memoria) y deja las capturas en `out/test`.

Las direcciones y de dónde salen están al principio de `ff7_module.cpp`. Fuente: Exo 2 (SIL OFL 1.1). El paquete no incluye arte del juego: los retratos y la espada se leen de `menu_us.lgp` de la copia instalada.
