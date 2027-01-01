# Donkey Kong Bananza (`040074A01BF12000`)
<!-- games table row: sdk=20.5.19 | engine=Nintendo EPD (sead / agl / gsys) -->

A Switch 2 game, in the zn51 fork only: Peanuts Native carries Switch 1 profiles. Update v458752 over the base game, SDK 20.5.19 built for the Switch 2, NVN2. Modules `main` and `sdk`. The profile is Peanuts' own from before 2026-11-26 (commit `5089fa48a` removed it), brought to today's engine, with a lite mode for phones with 12 GB.

## Status

Plays: with the 0.2.3.18 test build the player reached the playable part, at a good speed by their report. No log of that run, no frame times and no memory use yet.

The first run (0.2.3.17) stopped at the start: the main thread asks for cores a Switch 1 has not (`Result 0xe201` from svc 0xf), which a host check newer than the earlier profile refused (#3492). A Switch 2 game's cores are taken now (`engine/host/hle_thread.c`).

## Tested on

- One phone with 12 GB, 2027-01-01: Prepare to its end, the start, and into the playable part (0.2.3.18). The phone, the driver and the options in use were not noted.
- The code stubs, on an emulated CPU with made-up textures and heaps, 2027-01-01: textures keep their levels up to 512, every heap unit is handed out once and comes back, the game's registers are kept.

## Builds

| Version | `main` build ID |
|---|---|
| v458752 | `e25c90c1c136638885659fd55bf8a03b` |

## Open

- Measured numbers: memory in use, frame rate, a long session. Each lite option by itself, the terrain with the textures at 512, saving and loading.
- The picture shapes other than 16:9 that the earlier profile had are left out.
- The base game without the update is not listed.

## Lite mode

[`patches.tsv`](patches.tsv) and two options of [`game.tsv`](game.tsv), from Ounce2NX (MIT), which was made for the same build:

| Part | When | What it does |
|---|---|---|
| Textures | always | a file texture over 512 loads without its larger levels. A lower cap needs more work: the terrain's 512 array textures are filled level for level from loaded ones |
| Unit heaps | always | a fresh heap is not written through: Ounce2NX measured about 1 GB less at the start of play |
| 1280x720 | the default Game resolution | the game's own window is 2880x1620. Its renderer set-up and two screen-sized textures have 1920x1080 fixed, so under 1080p the picture lost its right and bottom (a player's picture of the title, 0.2.3.18); four stubs make them no larger than the window, and the host cuts the game's 1920x1080 window crop to the texture |
| No shadows | option | no shadow passes: about 3,900 of the first level's 8,000 draws |
| Simpler distant terrain | option | the terrain's distance LOD on, from half the distance, and the models' steps halved |

## Memory

The NPDM declares no system resource; the game sets a heap. `app_pool` is 9 GB: with a Switch 1's pool the game's heaps did not fit. Only what the game touches is in use.
