# Companion de FINAL FANTASY VII

Segunda pantalla para FF7 (`0100A5B00BDC6000`, update 1.0.3, build `8CAAD5A4E142D2B8…`). Lee los datos del juego. Solo escribe en dos casos: la estrella (rellenar) y el byte de la ayuda de R3, para dejarlo como estaba (ver el historial de diálogos).

- Sin partida cargada: la espada del título y el nombre del juego (texto).
- Con partida: ubicación, Gil, tiempo y, por cada miembro del grupo (1 a 3), retrato, nombre, nivel, HP y MP. En batalla, los HP y MP son los de la batalla.
- En batalla, además: TIME, LIMIT (parpadea cuando está lleno), los estados, cada barrera solo mientras dura (arriba la física, abajo la mágica) y el marco amarillo de quien tiene el turno.
- En batalla, mientras esta página está a la vista, el juego no dibuja su propio panel (nombres, HP, MP, BARRIER, LIMIT, TIME). Tampoco dibuja los menús (comandos, objetos, magia, invocaciones, habilidades enemigas, límites, Change, Defend, Coin, Manipulate y la ventana de objetivo): aparecen acá abajo, con la mano. Arriba quedan los textos de ayuda, los carretes de Tifa y Cait Sith y la arena. Si la página se oculta o el companion se detiene, el panel vuelve solo.
- En el mapa del mundo: solo el mapa grande y el nombre del área. La flecha es el grupo y apunta hacia donde camina (un punto rojo hasta el primer paso), los puntos celestes son los vehículos y los amarillos las ciudades del mapa original. El mapa chico del juego no se dibuja mientras esta página está a la vista; el grande (Select) sigue. Bajo el agua y en la nieve del Gran Glaciar queda la página del grupo y el mapa del juego.
- Historial de diálogos: los últimos 250 textos de los pueblos, las mazmorras y el mapa del mundo, con el lugar y quien habla. **R3 + abajo** (o el botón DIALOGUE / CLOSE) lo muestra y lo saca. El juego nunca pierde el control: se puede seguir caminando con el historial a la vista. Se actualiza solo, con lo último al final, y se desliza con el dedo. En una batalla se ve la página de batalla y después vuelve. Se borra al cerrar el juego.
  - Los botones se leen de la memoria del juego, así que funciona con cualquier Peanuts zn51.
  - El juego de Switch prende o apaga su ayuda de batalla (HP, MP y LIMIT llenos) cuando se suelta R3. Después de R3 + abajo el companion le devuelve a ese byte el valor que tenía; R3 solo sigue siendo del juego. Si R3 solo no hace nada, es la opción "Disable the right-stick cheat" de 7th Heaven NX, que viene prendida.
- La estrella, arriba a la derecha, rellena HP, MP y LIMIT al tocarla. En batalla prende medio segundo la ayuda de R3 del propio juego, que rellena en cada cuadro (no revive a nadie; con la batalla en pausa no hace nada). Fuera de batalla les da a los nueve personajes lo mismo que esa ayuda al entrar a una pelea, y ahí sí se recuperan los que están en 0. No depende de la opción de 7th Heaven NX.

El panel se saca con un *load plan* (`guest/panel.c`, `gen_plan.py`): desvía las llamadas con las que el juego dibuja sus ventanas y la mano, saltea la ventana 0 y, en los menús, anota cada texto, número e ícono en un buzón en vez de dibujarlo. El módulo lee ese buzón. En el modo de baja resolución del juego los menús siguen arriba. No toca archivos; se aplica al abrir el juego, solo si `main` tiene ahí las instrucciones originales.

Armar: `ANDROID_NDK=<ndk> ./build.sh 0.8.0`. Con `--test` y `RT_HOST` también corre `ff7_test` (un juego simulado en memoria) y deja las capturas en `out/test`.

Las direcciones y de dónde salen están al principio de `ff7_module.cpp`. Fuente: Exo 2 (SIL OFL 1.1). El paquete no incluye arte del juego: los retratos, la espada, los íconos y la mano se leen de `menu_us.lgp` de la copia instalada, y el mapa del mundo se dibuja a partir del terreno de su `wm0.map`.
