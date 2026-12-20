// PEANUTS: the GLSL changes the Android GL layer makes before the system's OpenGL ES compiler gets a desktop GL game's shader (vka_glsl_fix.h; vka_gl.c glShaderSource)
#include "../../gfx/vk_android/vka_glsl_fix.h"
#include <stdio.h>

static int checks, fails;
#define CHECK(c, msg) do { checks++; if (!(c)) { fails++; fprintf(stderr, "FAIL: %s\n", msg); } } while (0)

static char *fix(const char *s, int *n) { return vkgs_fix(s, strlen(s), n); }

int main(void) {
    int n;
    // Digimon's built-in sprite shader: gl_Position declared through a macro
    const char *sprite = "#version 320 es\n#define float4 vec4\n#define vPosition gl_Position\nin float4 aPos;\nout float4 vPosition;\nvoid main() { vPosition = aPos; }\n";
    char *o = fix(sprite, &n);
    CHECK(o && n == 1 && !strstr(o, "out float4 vPosition;") && strstr(o, "in float4 aPos;\n\nvoid main()"), "the macro's output declaration goes, its line kept empty");
    free(o);
    o = fix("#version 320 es\nout highp vec4 gl_Position;\nvoid main(){}\n", &n);
    CHECK(o && n == 1 && !strstr(o, "gl_Position"), "a plain declaration of gl_Position goes");
    free(o);
    CHECK(!fix("#version 320 es\nout vec4 vPos;\nvoid main(){ gl_Position = vPos; }\n", &n) && n == 0, "other outputs and uses stay: nothing changes");

    // ES 1.0 texture functions in ES 3 code
    o = fix("#version 320 es\nvoid main(){ c = textureCube(s, d) + texture2D (t, uv) + texture2DLod(t, uv, 0.0) + mytexture2D(x); }\n", &n);
    CHECK(o && n == 3 && strstr(o, "texture(s, d)") && strstr(o, "texture (t, uv)") && strstr(o, "textureLod(t, uv, 0.0)") && strstr(o, "mytexture2D(x)"), "renamed, other names untouched");
    free(o);
    CHECK(!fix("#version 100\nvoid main(){ gl_FragColor = texture2D(t, uv); }\n", &n), "GLSL ES 1.00 keeps texture2D");
    CHECK(!fix("void main(){ gl_FragColor = texture2D(t, uv); }\n", &n), "no version (1.00) keeps it too");
    CHECK(!fix("#version 320 es\nuniform sampler2D texture2DMap;\n", &n), "a name that only starts like one stays");
    // textureOffset with a variable offset (FXAA): a plain sample at P + offset / level 0 size; a constant offset stays
    o = fix("#version 320 es\nvoid main(){ a = textureOffset(tex, uv, ivec2(dx, 0)); b = textureOffset(tex, uv, ivec2(1, -1)); c = textureOffset(t, f(uv, 1), o); }\n", &n);
    CHECK(o && n == 2 && strstr(o, "a = texture(tex, (uv) + vec2(ivec2(dx, 0)) / vec2(textureSize(tex, 0)));") && strstr(o, "b = textureOffset(tex, uv, ivec2(1, -1));")
          && strstr(o, "c = texture(t, (f(uv, 1)) + vec2(o) / vec2(textureSize(t, 0)));"), "variable offsets rewritten, a constant one kept");
    free(o);
    CHECK(vkgs_es3("  #version 300 es\n", 17) && !vkgs_es3("#version 330\n", 13) && !vkgs_es3("#version 450 core\n", 18), "the ES 3 version test");

    // FINAL FANTASY VII: `#version 320` without `es` (NVIDIA's compiler takes it as ES); only the bare ES numbers change
    char *v = vkgs_fix_version("#version 320\nprecision highp float;\n", strlen("#version 320\nprecision highp float;\n"));
    CHECK(v && !strcmp(v, "#version 320 es\nprecision highp float;\n"), "a bare 320 gets es");
    free(v);
    v = vkgs_fix_version("// FF7\n  #version 300\r\nvoid main(){}\n", strlen("// FF7\n  #version 300\r\nvoid main(){}\n"));
    CHECK(v && strstr(v, "  #version 300 es\r\n") && !strncmp(v, "// FF7\n", 7), "a comment line first, CRLF kept");
    free(v);
    CHECK(!vkgs_fix_version("#version 320 es\n", strlen("#version 320 es\n")), "already es: unchanged");
    CHECK(!vkgs_fix_version("#version 330\n", strlen("#version 330\n")) && !vkgs_fix_version("#version 450 core\n", strlen("#version 450 core\n")), "desktop versions: unchanged");
    CHECK(!vkgs_fix_version("#version 100\n", strlen("#version 100\n")) && !vkgs_fix_version("void main(){}\n", strlen("void main(){}\n")), "1.00 and no version: unchanged");
    v = vkgs_fix_version("#version 310 // ff7\n", strlen("#version 310 // ff7\n"));
    CHECK(v && !strcmp(v, "#version 310 es // ff7\n"), "a trailing comment is not a profile word");
    free(v);
    // after the version fix the ES 3 renames apply
    v = vkgs_fix_version("#version 320\nvoid main(){ c = texture2D(t, uv); }\n", strlen("#version 320\nvoid main(){ c = texture2D(t, uv); }\n"));
    o = v ? fix(v, &n) : NULL;
    CHECK(o && n == 1 && strstr(o, "#version 320 es") && strstr(o, "texture(t, uv)"), "texture2D renamed once the version says es");
    free(o); free(v);

    // FINAL FANTASY VII's FXAA 3.11: textureLodOffset through a macro whose offset is a parameter; textureGatherOffset likewise
    o = fix("#version 320 es\n#define FxaaTexOff(t, p, o, r) textureLodOffset(t, p, 0.0, o)\nvoid main(){ a = FxaaTexOff(tex, pos, ivec2(1, 0), rc); b = textureLodOffset(tex, uv, 1.0, ivec2(1, -1)); }\n", &n);
    CHECK(o && n == 1 && strstr(o, "#define FxaaTexOff(t, p, o, r) textureLod(t, (p) + vec2(o) / vec2(textureSize(t, int(0.0))), 0.0)\n")
          && strstr(o, "b = textureLodOffset(tex, uv, 1.0, ivec2(1, -1));"), "textureLodOffset: a variable offset at the lod's size, a constant one kept");
    free(o);
    o = fix("#version 320 es\nvoid main(){ a = textureGatherOffset(t, uv, off); b = textureGatherOffset(t, uv, off, 1); c = textureGatherOffset(t, uv, ivec2(1, 0)); }\n", &n);
    CHECK(o && n == 2 && strstr(o, "a = textureGather(t, (uv) + vec2(off) / vec2(textureSize(t, 0)));") && strstr(o, "b = textureGather(t, (uv) + vec2(off) / vec2(textureSize(t, 0)), 1);")
          && strstr(o, "c = textureGatherOffset(t, uv, ivec2(1, 0));"), "textureGatherOffset: variable offsets rewritten, with and without the component");
    free(o);

    printf("GLSL fixes: %d/%d checks %s\n", checks - fails, checks, fails ? "FAIL" : "ok");
    return fails != 0;
}
