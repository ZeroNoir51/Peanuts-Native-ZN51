# Kits del fork zn51

Un kit (`.pnk`) agrega un juego a Peanuts sin actualizar la app. Solo lleva tablas de texto: ni código, ni archivos del juego, ni claves.

| Juego | Title ID | Versión del juego | Kit |
|---|---|---|---|
| Ys Memoire: Revelations in Celceta | `01006E0022D04000` | 1.0.0, sin actualización | [0.1.0](01006E0022D04000-0.1.0.pnk) |
| FINAL FANTASY VII | `0100A5B00BDC6000` | 1.0.3 | [1.0.0](0100A5B00BDC6000-1.0.0.pnk) |

**Instalar:** Settings › App › Build kits › **Import a file**, elegir el `.pnk` y activar **I trust this file** (no está firmado). Después, **Build** en la página del juego. Hace falta tu propia copia del juego.

**FF7 solo funciona en PN51 (zn51):** dibuja con OpenGL y necesita los arreglos de esta app; con el Peanuts oficial el kit no alcanza. PN51 ya trae el perfil de FF7, así que ahí no hace falta instalarlo.

El mismo perfil está en `games/<title ID>/`: las APK de zn51 compiladas desde aquí en adelante ya lo traen y no necesitan el kit.
