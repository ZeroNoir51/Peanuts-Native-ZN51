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

    printf("GLSL fixes: %d/%d checks %s\n", checks - fails, checks, fails ? "FAIL" : "ok");
    return fails != 0;
}
