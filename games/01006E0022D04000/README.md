# Ys Memoire: Revelations in Celceta (`01006E0022D04000`)
<!-- games table row: sdk=18.3.2 | engine=Nihon Falcom -->

Base game 1.0.0, SDK 18.3.2, rendering with NVN. Modules `main`, `subsdk0` (the SDK's movie library) and `sdk`.

## Status

Starts and plays the intro up to Adol's first appearance, as the player who tried the first kit (0.1.0) reports. Nothing after that was tried. No log and no frame times yet.

## Tested on

- The fork's own device with Peanuts zn51 0.2.3.14 and the kit 0.1.0, 2027-01-01: the intro, up to where Adol appears. The device and the driver were not noted.

## Builds

| Version | `main` build ID |
|---|---|
| 1.0.0 (`v0`) | `bea6d731e07302344795e0469bb05204` |

## Open

- Everything after the intro: walking, battles, menus, saving and loading.
- Any update of the game: only the base game is listed.
- Tessellation: five hull and five domain shaders (`nx_shader/shdlist_PNTriangle.csv` names the PN triangles set). Where the game uses them, and whether those draws are right, is not known.
- Frame rate, game speed and the memory peak are not measured. No smoke route yet.

## Memory

The NPDM declares no system resource and a 39-bit address space; the rest is the survey's guess, the numbers Atelier Ryza DX (SDK 18.3.2 too) has.

## Shaders

138 (89 vertex, 39 pixel, 5 hull, 5 domain), whole GLSLC outputs in the 145 `.shd` files of `nx_shader`. None in `main`, none compiled at run time.
