// PEANUTS: what vka_gl.c changes in a game's EGL calls before the system's EGL gets them (NVIDIA's driver takes the desktop GL API with ES shaders; the system's takes ES).
// Free of EGL's headers so the Mac's unit test (dm/host/tests/t_android_glattr.c) can check it
#ifndef VKA_GLATTR_H
#define VKA_GLATTR_H
#include <stdint.h>
#include <stdio.h>    // snprintf (vkg_desktop_version)
#include <string.h>   // PEANUTS: strcmp (the wide-name tables below)

#define VKG_NONE 0x3038
#define VKG_RENDERABLE_TYPE 0x3040
#define VKG_CONFORMANT 0x3042
#define VKG_OPENGL_BIT 0x0008
#define VKG_OPENGL_ES3_BIT 0x0040
#define VKG_OPENGL_API 0x30A2
#define VKG_OPENGL_ES_API 0x30A0
#define VKG_CONTEXT_MAJOR_VERSION 0x3098   // EGL_CONTEXT_CLIENT_VERSION's value
#define VKG_CONTEXT_MINOR_VERSION 0x30FB
#define VKG_CONTEXT_FLAGS 0x30FC
#define VKG_CONTEXT_PROFILE_MASK 0x30FD
#define VKG_FORWARD_COMPATIBLE_BIT 0x0002

static inline uint32_t vkg_api(uint32_t api) { return api == VKG_OPENGL_API ? VKG_OPENGL_ES_API : api; }

// The game's config attributes (NULL: none) into out (cap ints, at least 1), with the renderable type's and conformance's desktop GL bit replaced by the ES 3 bit; the pairs that do
// not fit are left out. Returns the number of pairs written; out ends with VKG_NONE
static inline int vkg_config_attrs(const int32_t *in, int32_t *out, int cap) {
    int k = 0;
    for (int i = 0; in && in[i] != VKG_NONE && k + 2 < cap; i += 2) {
        out[k] = in[i]; out[k + 1] = in[i + 1];
        if ((in[i] == VKG_RENDERABLE_TYPE || in[i] == VKG_CONFORMANT) && (in[i + 1] & VKG_OPENGL_BIT)) out[k + 1] = (in[i + 1] & ~VKG_OPENGL_BIT) | VKG_OPENGL_ES3_BIT;
        k += 2;
    }
    out[k] = VKG_NONE;
    return k / 2;
}
// The game's context attributes without the desktop ones: the profile mask goes, the flags lose forward compatibility. The version: OpenGL ES ends at 3.2, so a desktop version
// past it becomes the ES version with its features (4.x: 3.2, which has what GL 4.3 to 4.5 add over 3.3 that a game can ask of ES: compute, images, tessellation; 3.3: 3.0).
// The system's EGL refuses a version ES does not have (EGL_BAD_MATCH: Digimon Story Cyber Sleuth asks 4.5 core). The rest as the game gave it
static inline int vkg_context_attrs(const int32_t *in, int32_t *out, int cap) {
    int k = 0, major = -1, minor = -1;
    for (int i = 0; in && in[i] != VKG_NONE; i += 2) {
        if (in[i] == VKG_CONTEXT_MAJOR_VERSION) major = in[i + 1];
        if (in[i] == VKG_CONTEXT_MINOR_VERSION) minor = in[i + 1];
    }
    int es_major = major, es_minor = minor;
    if (major >= 4) { es_major = 3; es_minor = 2; }
    else if (major == 3 && minor > 2) es_minor = 0;
    int add_minor = es_minor >= 0 && minor < 0;   // the game named no minor version but its desktop major needs one
    for (int i = 0; in && in[i] != VKG_NONE && k + 2 < cap; i += 2) {
        if (in[i] == VKG_CONTEXT_PROFILE_MASK) continue;
        out[k] = in[i];
        out[k + 1] = in[i] == VKG_CONTEXT_FLAGS ? in[i + 1] & ~VKG_FORWARD_COMPATIBLE_BIT : in[i] == VKG_CONTEXT_MAJOR_VERSION ? es_major : in[i] == VKG_CONTEXT_MINOR_VERSION ? es_minor : in[i + 1];
        k += 2;
    }
    if (add_minor && k + 2 < cap) { out[k] = VKG_CONTEXT_MINOR_VERSION; out[k + 1] = es_minor; k += 2; }
    out[k] = VKG_NONE;
    return k / 2;
}

// GL_VERSION for a game that made a desktop context (eglBindAPI EGL_OPENGL_API, a version named): desktop GL's form, "<major>.<minor>.0 <vendor text>", with the version the game
// asked and the system's own string as the vendor text. OpenGL ES answers "OpenGL ES 3.2 V@...", which a desktop loader reads as version 0 (Digimon Story Cyber Sleuth's,
// main+0x52c460, strtol on the string: its loader then fails and the game asserts). Returns out
static inline char *vkg_desktop_version(char *out, size_t cap, int major, int minor, const char *es) {
    if (!cap) return out;
    int n = snprintf(out, cap, "%d.%d.0 %s", major, minor < 0 ? 0 : minor, es ? es : "");
    if (n < 0) out[0] = 0;
    return out;
}
// PEANUTS begin: the OpenGL ES 3.2 functions and extensions (the NDK's gl32.h and gl2ext.h) with more than two stack-passed arguments (AAPCS64: integers and pointers in x0-x7,
// floats in s0-s7 apart; glDrawVkImageNV's ninth float is one stack slot and fits). The plain forward stub carries x0-x7 and two stack slots, so these never go through it.
// Wrapped (vka_gl.c WIDE): a wrapper of its own reads the arguments past x7 from the game's stack. The NDK declares each of them with the same parameters as its core function
static const char *const vkg_wide_wrapped[] = {
    "glTexSubImage3D", "glTexSubImage3DOES",                             // 11
    "glCompressedTexSubImage3D", "glCompressedTexSubImage3DOES",         // 11
    "glCopyImageSubData", "glCopyImageSubDataEXT", "glCopyImageSubDataOES",   // 15
};
// Refused: eglGetProcAddress gives a null pointer and a red line (their 11th and later integer arguments would be garbage). glCopyImageSubDataNV and GL_NV_texture_array's
// glTexSubImage3DNV / glCompressedTexSubImage3DNV are not in the NDK's headers (the Khronos registry's prototypes)
static const char *const vkg_wide_refused[] = {
    "glCopyImageSubDataNV",                                              // 15
    "glTexSubImage3DNV", "glCompressedTexSubImage3DNV",                  // 11
    "glExtGetTexSubImageQCOM",                                           // 11
    "glClearTexSubImageEXT",                                             // 11
    "glGetPerfCounterInfoINTEL",                                         // 11
};
static inline int vkg_name_in(const char *const *list, size_t n, const char *name) { for (size_t i = 0; i < n; i++) if (!strcmp(list[i], name)) return 1; return 0; }
static inline int vkg_wide_is_wrapped(const char *name) { return vkg_name_in(vkg_wide_wrapped, sizeof vkg_wide_wrapped / sizeof *vkg_wide_wrapped, name); }
static inline int vkg_wide_is_refused(const char *name) { return vkg_name_in(vkg_wide_refused, sizeof vkg_wide_refused / sizeof *vkg_wide_refused, name); }
// PEANUTS end
#endif
