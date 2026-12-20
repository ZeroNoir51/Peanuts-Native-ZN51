// PEANUTS: what the Android GL layer changes in a desktop GL game's GLSL before the system's OpenGL ES compiler gets it (vka_gl.c glShaderSource). NVIDIA's compiler, which the
// game was written against, accepts these and the ES compilers do not; the Mac's offline translation makes the same changes (dm/gfx/tools/gl_shaders.py fixups):
//   · a plain output declaration of gl_Position, also through a macro (Digimon Story Cyber Sleuth's built-in sprite shader: `#define vPosition gl_Position`, then
//     `out float4 vPosition;`): Adreno's compiler stops at "'gl_Position' : reserved built-in name". The declaration goes; the built-in is the same output
//   · the GLSL ES 1.0 texture functions in GLSL ES 3.x code (texture2D, textureCube and their Lod / Proj forms; 89 of Digimon's fragment shaders): the ES 3 names
//   · textureOffset with an offset that is not a constant expression (Digimon's built-in FXAA shader; ES wants a constant: "'textureOffset' : offset must be constant"):
//     texture(s, (P) + vec2(offset) / vec2(textureSize(s, 0))), the same texel at level 0
// Free of GL's headers so the Mac's unit test (dm/host/tests/t_android_glsl_fix.c) can check it
#ifndef VKA_GLSL_FIX_H
#define VKA_GLSL_FIX_H
#include <stdlib.h>
#include <string.h>

static inline int vkgs_word(char c) { return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_'; }
static inline const char *vkgs_skip_blank(const char *p, const char *e) { while (p < e && (*p == ' ' || *p == '\t')) p++; return p; }
static inline int vkgs_is(const char *p, const char *e, const char *w) { size_t n = strlen(w); return (size_t)(e - p) >= n && !memcmp(p, w, n) && (p + n == e || !vkgs_word(p[n])); }

// #version 3xx es (GLSL ES 3.00 to 3.20): the ES 1.0 texture functions are gone there
static inline int vkgs_es3(const char *s, size_t n) {
    const char *e = s + n, *p = s;
    while (p < e) {
        const char *l = vkgs_skip_blank(p, e);
        if (vkgs_is(l, e, "#version")) {
            l = vkgs_skip_blank(l + 8, e);
            int v = 0; while (l < e && *l >= '0' && *l <= '9') v = v * 10 + (*l++ - '0');
            l = vkgs_skip_blank(l, e);
            return v >= 300 && v < 400 && vkgs_is(l, e, "es");
        }
        const char *nl = memchr(p, '\n', (size_t)(e - p)); if (!nl) break; p = nl + 1;
    }
    return 0;
}

// `#version 300` / `310` / `320` with no profile word (FINAL FANTASY VII's 17 RomFS shaders, ff7/shaders/*.glsl: `#version 320`). Desktop GLSL has no such
// versions, so they can only be GLSL ES; NVIDIA's compiler takes them so, Adreno's refuses the line. Returns a new string (malloc'd) with ` es` after the number, or NULL
static inline char *vkgs_fix_version(const char *s, size_t n) {
    const char *e = s + n, *p = s;
    while (p < e) {
        const char *l = vkgs_skip_blank(p, e);
        if (vkgs_is(l, e, "#version")) {
            const char *d = vkgs_skip_blank(l + 8, e), *v = d;
            int ver = 0; while (v < e && *v >= '0' && *v <= '9') ver = ver * 10 + (*v++ - '0');
            if (v == d || (ver != 300 && ver != 310 && ver != 320)) return NULL;
            const char *t = vkgs_skip_blank(v, e);
            if (t < e && *t != '\n' && *t != '\r' && !(t + 1 < e && t[0] == '/' && (t[1] == '/' || t[1] == '*'))) return NULL;   // a profile word already
            char *out = malloc(n + 4); if (!out) return NULL;
            size_t a = (size_t)(v - s);
            memcpy(out, s, a); memcpy(out + a, " es", 3); memcpy(out + a + 3, v, n - a); out[n + 3] = 0;
            return out;
        }
        const char *nl = memchr(p, '\n', (size_t)(e - p)); if (!nl) break; p = nl + 1;
    }
    return NULL;
}

// The textureOffset calls whose offset names a variable (anything but the [iu]vecN constructors) rewritten (see above). Returns a new string (malloc'd) or NULL when none
static inline int vkgs_has_variable(const char *a, const char *e) {
    for (const char *p = a; p < e;) {
        if (vkgs_word(*p) && !(*p >= '0' && *p <= '9')) {
            const char *w = p; while (p < e && vkgs_word(*p)) p++;
            size_t l = (size_t)(p - w);
            int ctor = (l == 4 && !memcmp(w, "vec", 3)) || (l == 5 && (w[0] == 'i' || w[0] == 'u') && !memcmp(w + 1, "vec", 3));
            if (ctor && w[l - 1] >= '2' && w[l - 1] <= '4') continue;
            return 1;
        }
        if (*p >= '0' && *p <= '9') { while (p < e && (vkgs_word(*p) || *p == '.')) p++; continue; }   // a number (1, 0.5, 2u, 1e3)
        p++;
    }
    return 0;
}
static inline const char *vkgs_trim(const char **a, const char *e) { while (*a < e && (**a == ' ' || **a == '\t' || **a == '\n' || **a == '\r')) (*a)++; while (e > *a && (e[-1] == ' ' || e[-1] == '\t' || e[-1] == '\n' || e[-1] == '\r')) e--; return e; }
static inline char *vkgs_fix_offsets(const char *s, size_t n, int *changes) {
    const char *e = s + n; size_t cap = n + 1, len = 0; char *out = NULL; const char *from = s;
    #define VKGS_PUT(src, l) do { size_t l_ = (l); if (len + l_ + 1 > cap || !out) { size_t nc = (cap + l_) * 2; char *nb = realloc(out, nc); if (!nb) { free(out); return NULL; } out = nb; cap = nc; } memcpy(out + len, (src), l_); len += l_; } while (0)
    // textureOffset(s, P, o), textureLodOffset(s, P, lod, o) (FINAL FANTASY VII's FXAA 3.11: `#define FxaaTexOff(t, p, o, r) textureLodOffset(t, p, 0.0, o)`)
    // and textureGatherOffset(s, P, o [, comp]): the same sample at P + o / the level's size   // PEANUTS: the Lod and Gather forms
    static const struct { const char *kw, *call; int nargs, off, lod, comp; } fx[] = {
        {"textureOffset", "texture(", 3, 2, -1, -1}, {"textureLodOffset", "textureLod(", 4, 3, 2, -1},
        {"textureGatherOffset", "textureGather(", 3, 2, -1, -1}, {"textureGatherOffset", "textureGather(", 4, 2, -1, 3}};
    for (const char *c = s; c < e; c++) {
        if (c > s && vkgs_word(c[-1])) continue;
        size_t kl = 0; int hit = 0;
        for (size_t f = 0; f < sizeof fx / sizeof *fx && !hit; f++) { kl = strlen(fx[f].kw); hit = (size_t)(e - c) > kl && !memcmp(c, fx[f].kw, kl) && !vkgs_word(c[kl]); }
        if (!hit) continue;
        const char *q = vkgs_skip_blank(c + kl, e);
        if (q >= e || *q != '(') continue;
        const char *arg[5], *aend[5]; int na = 0, depth = 0; const char *k = q, *start = q + 1, *close = NULL;
        for (; k < e; k++) {
            if (*k == '(') depth++;
            else if (*k == ')') { if (--depth == 0) { if (na < 5) { arg[na] = start; aend[na] = k; } na++; close = k; break; } }
            else if (*k == ',' && depth == 1) { if (na < 5) { arg[na] = start; aend[na] = k; } na++; start = k + 1; }
        }
        if (!close) continue;
        int which = -1;
        for (size_t f = 0; f < sizeof fx / sizeof *fx; f++) if (strlen(fx[f].kw) == kl && !memcmp(c, fx[f].kw, kl) && fx[f].nargs == na) which = (int)f;
        if (which < 0 || !vkgs_has_variable(arg[fx[which].off], aend[fx[which].off])) continue;
        for (int i = 0; i < na; i++) aend[i] = vkgs_trim(&arg[i], aend[i]);
        int o = fx[which].off, lod = fx[which].lod, comp = fx[which].comp;
        #define VKGS_ARG(i) VKGS_PUT(arg[i], (size_t)(aend[i] - arg[i]))
        VKGS_PUT(from, (size_t)(c - from));
        VKGS_PUT(fx[which].call, strlen(fx[which].call)); VKGS_ARG(0); VKGS_PUT(", (", 3); VKGS_ARG(1);
        VKGS_PUT(") + vec2(", 9); VKGS_ARG(o); VKGS_PUT(") / vec2(textureSize(", 21); VKGS_ARG(0);
        if (lod >= 0) { VKGS_PUT(", int(", 6); VKGS_ARG(lod); VKGS_PUT(")))", 3); VKGS_PUT(", ", 2); VKGS_ARG(lod); VKGS_PUT(")", 1); }
        else { VKGS_PUT(", 0))", 5); if (comp >= 0) { VKGS_PUT(", ", 2); VKGS_ARG(comp); } VKGS_PUT(")", 1); }
        #undef VKGS_ARG
        (*changes)++; from = close + 1; c = close;
    }
    if (!out) return NULL;
    VKGS_PUT(from, (size_t)(e - from));
    out[len] = 0;
    #undef VKGS_PUT
    return out;
}

// The source fixed (malloc'd, NUL-ended; *changes: the number of changes) or NULL when nothing changes or no memory
static inline char *vkgs_fix(const char *s, size_t n, int *changes) {
    *changes = 0;
    const char *e = s + n;
    // the names standing for gl_Position: itself and every `#define NAME gl_Position`
    enum { NALIAS = 8 }; const char *alias[NALIAS]; size_t alen[NALIAS]; int na = 0;
    alias[na] = "gl_Position"; alen[na++] = 11;
    for (const char *p = s; p < e;) {
        const char *l = vkgs_skip_blank(p, e);
        if (vkgs_is(l, e, "#define")) {
            const char *a = vkgs_skip_blank(l + 7, e), *b = a; while (b < e && vkgs_word(*b)) b++;
            const char *v = vkgs_skip_blank(b, e);
            if (b > a && vkgs_is(v, e, "gl_Position") && na < NALIAS) { alias[na] = a; alen[na++] = (size_t)(b - a); }
        }
        const char *nl = memchr(p, '\n', (size_t)(e - p)); if (!nl) break; p = nl + 1;
    }
    static const char *const old_tex[][2] = {{"texture2DLod", "textureLod"}, {"textureCubeLod", "textureLod"}, {"texture2DProj", "textureProj"}, {"texture2D", "texture"}, {"textureCube", "texture"}};
    int es3 = vkgs_es3(s, n);
    char *out = malloc(n + 1); if (!out) return NULL;   // every change makes the text shorter
    char *o = out;
    for (const char *p = s; p < e;) {
        const char *nl = memchr(p, '\n', (size_t)(e - p)); const char *le = nl ? nl + 1 : e;
        // `out [precision] TYPE NAME;` with NAME one of the gl_Position names: the line goes
        const char *l = vkgs_skip_blank(p, e);
        if (vkgs_is(l, le, "out")) {
            const char *q = vkgs_skip_blank(l + 3, le);
            if (vkgs_is(q, le, "highp") || vkgs_is(q, le, "mediump") || vkgs_is(q, le, "lowp")) { while (q < le && vkgs_word(*q)) q++; q = vkgs_skip_blank(q, le); }
            const char *t = q; while (q < le && vkgs_word(*q)) q++;
            if (q > t) {
                q = vkgs_skip_blank(q, le);
                const char *nm = q; while (q < le && vkgs_word(*q)) q++;
                size_t nml = (size_t)(q - nm); q = vkgs_skip_blank(q, le);
                int hit = 0; for (int i = 0; i < na && !hit; i++) hit = nml == alen[i] && !memcmp(nm, alias[i], nml);
                if (hit && q < le && *q == ';') { if (nl) *o++ = '\n'; (*changes)++; p = le; continue; }
            }
        }
        // the line, with the ES 1.0 texture functions renamed in ES 3 code
        for (const char *c = p; c < le;) {
            int done = 0;
            if (es3 && (c == s || !vkgs_word(c[-1])))
                for (size_t k = 0; k < sizeof old_tex / sizeof *old_tex && !done; k++) {
                    size_t ol = strlen(old_tex[k][0]);
                    if ((size_t)(le - c) > ol && !memcmp(c, old_tex[k][0], ol) && !vkgs_word(c[ol]) && *vkgs_skip_blank(c + ol, le) == '(') {
                        size_t nlen = strlen(old_tex[k][1]); memcpy(o, old_tex[k][1], nlen); o += nlen; c += ol; (*changes)++; done = 1;
                    }
                }
            if (!done) *o++ = *c++;
        }
        p = le;
    }
    *o = 0;
    char *t2 = vkgs_fix_offsets(out, (size_t)(o - out), changes);
    if (t2) { free(out); out = t2; }
    if (!*changes) { free(out); return NULL; }
    return out;
}
#endif
