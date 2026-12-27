# Mapa HD de FINAL FANTASY VII

Mod para equipos con una sola pantalla (`0100A5B00BDC6000`, update 1.0.3, build `8CAAD5A4E142D2B8…`): redibuja el mapa chico y el grande del world map, con ciudades y marcadores claros, y los deja sólidos (el juego los dibuja al 50%).

El repo no incluye archivos ni arte del juego. `mapa_hd.py` arma el mod con dos archivos de la copia propia, los dos en `romfs/ff7/workingdir/data/wm/`:

```bash
python3 mapa_hd.py --lgp world_us.lgp --map wm0.map --out "FF7 Mapa HD"
```

Necesita `numpy` y `Pillow`. La carpeta que sale va en `mods/` del juego en Peanuts Native. No conviene compartirla: contiene `world_us.lgp`.

- **Con 7HNX:** si el armado de 7HNX trae su propio `world_us.lgp`, pasar ese archivo en `--lgp` para no perder sus cambios. El mod va más arriba que el de 7HNX en **Change order**.
- **Texturas:** `radar.tex` (chico), `midlmap.tex` y `midlmap2.tex` (grande) y `map.tex` (marcadores).
- **Parche:** en `main+0xF76C10` y `main+0xF76FC0` (x86 `0x75A5D5`) los tres objetos del mapa se crean sin transparencia; los demás quedan igual.

Estado: probado con las texturas y el código del juego en un emulador de CPU; todavía sin confirmar en un equipo.
