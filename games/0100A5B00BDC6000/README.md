# FINAL FANTASY VII (`0100A5B00BDC6000`)
<!-- games table row: sdk=7.3.2 | engine=Square Enix (the PC version) | graphics=OpenGL -->

Update 1.0.3, SDK 7.3.2. Square Enix's port of the PC version, rendering with **OpenGL**, not NVN, through EGL. Modules `main`, `subsdk0` (NVIDIA's OpenGL driver), `subsdk1` (GLSLC), `subsdk2` (the SDK's movie library) and `sdk`; `subsdk0` and `subsdk1` are never loaded.

## Status

Plays on the AYN Odin 3 through the Android GL layer: the field, dialog, random battles and the movies, with the 4:3 picture filling the panel's height (pillarboxed, as on a TV). The GL layer presents about 60 frames a second; the game keeps its own pace (Game owned: no frame step, no engine limit the host writes; the log's `present cap 60 fps not applied`).

## Tested on

- AYN Odin 3 (Snapdragon 8 Elite, Adreno 830, Android 15), Turnip T31v2 by Mr_Purple_666 (27.0.0-T31v2-1.4.368) as the Vulkan driver, Adreno's OpenGL ES 3.2 V@0800.72 for the game's GL, 2026-12-20: Midgar from the bombing mission's opening to the train station, field, dialog, random battles, movies. Logs: the runs of 2026-12-20 16:40 and later.

## Builds

| Version | `main` build ID |
|---|---|
| 1.0.3 (`v393216`) | `8caad5a4e142d2b8ebc1811b5af05125` |

## Open

- Frame times and game speed are measured with 7th Heaven NX's 60 fps build on a 60 Hz panel only (Frame rate); the stock build at 60 Hz, a 120 Hz panel that the system does not switch, and the memory peak are not measured.
- Sound: the audio renderer runs and follows the game's pace in the log; not checked by ear over a session.
- `mem_used` is the survey's guess (`# guess` in `game.tsv`).
- A prewarm keys file from a fresh cache and a 10-minute run (the release tier) are still to do.
- 7th Heaven NX: its "Output resolution 1080p" calls the SDK's sized `nn::vi::CreateLayer` by address (from `main`'s `longjmp` GOT slot plus the distance in this `sdk`), past the forced takeover, and the SDK's own code crashes on the host's display object (SIGSEGV at `sdk+0x3adebc` from `main+0x113bdc0`). Its "720p (as shipped)" output leaves that call alone.

## Frame rate

The game holds its own rate with the PC version's limiter, about 15.3 ms a frame in battles with 7th Heaven NX's 60 fps patches. `present_interval display` makes the Android GL layer leave it alone: no pacer and no swap interval of the host's, the panel's vsync holds the frames, and the window asks the system for 60 Hz (`vka_gl.c` `self_paced`; `DM_GL_FPS` or `DM_PRESENT_INTERVAL=game` go back to the pacer). The launcher's frame limit does not apply.

| AYN Odin 3, 7th Heaven NX Full 60 FPS (720p output) | Battles | Field | Game speed |
|---|---|---|---|
| Pacer at 60, panel at 120 Hz | 45 to 52 fps, frames at 16.4, 24.5 and 32.5 ms | 60 | 0.73 to 0.86 of real time in battles |
| No pacer (`DM_GL_FPS=0`), panel at 120 Hz | 64 to 65 fps (15.3 ms) | 61 to 68 | 0.96 to 1.02 |
| No pacer, panel at 60 Hz | 60 | 60 | median 0.993; 600 of 600 frames at 16.5 ms in every report |

## What it needs

| Setting | Where | Why |
|---|---|---|
| `modules main subsdk2 sdk` | [`game.tsv`](game.tsv) | `subsdk0` (NVIDIA's GL driver) and `subsdk1` (GLSLC) stay unloaded: the GL layer answers `main`'s EGL and GL imports |
| `sys_resource 0x0`, 4 GB layout | `game.tsv` | the NPDM declares no system resource |
| `mem_used 0x7000000` | `game.tsv` | about 84 MB of modules before the rewrite, more than the default 64 MB (guess) |
| No NVN shader tables | `game.tsv` `shader_note` | the game's GLSL goes to the system's OpenGL ES compiler |

## Rendering (OpenGL)

- `main` imports 9 EGL functions (`eglBindAPI`, `eglChooseConfig`, `eglCreateContext`, `eglCreateWindowSurface`, `eglGetDisplay`, `eglInitialize`, `eglMakeCurrent`, `eglQuerySurface`, `eglSwapBuffers`) and 74 GL functions directly, with no `eglGetProcAddress`: an OpenGL ES 3 set (`glClearDepthf`, `glTexStorage2D`, uniform blocks, `glBlitFramebuffer`, compressed textures), with no fixed-function call. The only NVN calls are `nv::InitializeGraphics` and `nv::SetGraphicsAllocator`.
- Ten of those imports had no wrapper in the Android GL layer and resolved to the host's `UNIMPL` stubs: `glBindBufferBase`, `glBlitFramebuffer`, `glCompressedTexSubImage2D`, `glCullFace`, `glGetBooleanv`, `glGetUniformBlockIndex`, `glIsEnabled`, `glStencilFuncSeparate`, `glStencilOpSeparate`, `glUniformBlockBinding`. They are forwarded now (`vka_gl.c`; `packer/tests/test_android_gl_imports.py`).

## Shaders

- 17 GLSL files in `ff7/shaders` (`*_vv.glsl` vertex, `*_p.glsl` fragment: the 2D paths, the field and battle shaders `lmain` / `tlmain`, FXAA, the 2xSaI and hq4x filters, text, video). Each starts `#version 320` with no `es`: NVIDIA's compiler takes it as GLSL ES 3.20, Adreno's refuses the line. The GL layer adds `es` to a bare 300 / 310 / 320 (no desktop GLSL has those numbers) and then applies the desktop titles' fix-ups (`vka_glsl_fix.h` `vkgs_fix_version`; `engine/host/tests/t_android_glsl_fix.c`).
