"""Direct GL imports must resolve by name even if the game never calls eglGetProcAddress."""
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[2] / 'engine/gfx/vk_android/vka_gl.c'

# Compile the forwards with a recorder in place of the system GLES library.
BEFORE = r"""
#include <assert.h>
#include <stdint.h>
#include <string.h>
typedef unsigned GLenum, GLuint;
typedef int GLint, GLsizei;
typedef char GLchar;
typedef float GLfloat;
#define HOOK(name, ret, ...) static ret h_##name(__VA_ARGS__)
#define FP_IN
#define FP_OUT
#define GRED(...) assert(0)
static const char *want;
static void *entry;
#define sym(name) (assert(!strcmp(want, name)), entry)
static int calls;
static int attrib(unsigned p, const char *s) { calls++; assert(p == 7 && !strcmp(s, "pos")); return -1; }
static void face(unsigned m) { calls++; assert(m == 0x0901); }
static void iv(int l, int n, const int *v) { calls++; assert(l == 3 && n == 1 && *v == 5); }
static void matrix(int l, int n, uint32_t t, const float *v) { calls++; assert(l == 4 && n == 1 && !t && *v == 6); }
"""
AFTER = r"""
int main(void) {
    int i[4] = {5}; float m[9] = {6};
    want = "glGetAttribLocation"; entry = attrib; assert(h_glGetAttribLocation(7, "pos") == -1);
    want = "glFrontFace"; entry = face; h_glFrontFace(0x0901);
    entry = iv;
    want = "glUniform2iv"; h_glUniform2iv(3, 1, i);
    want = "glUniform3iv"; h_glUniform3iv(3, 1, i);
    want = "glUniform4iv"; h_glUniform4iv(3, 1, i);
    entry = matrix;
    want = "glUniformMatrix2fv"; h_glUniformMatrix2fv(4, 1, 0, m);
    want = "glUniformMatrix3fv"; h_glUniformMatrix3fv(4, 1, 0, m);
    assert(calls == 7);
}
"""


# FINAL FANTASY VII (0100A5B00BDC6000) imports these directly; each forward must reach the system's function with every argument, the return value back
FF7_BEFORE = r"""
#include <assert.h>
#include <stdint.h>
#include <string.h>
typedef unsigned GLenum, GLuint, GLbitfield;
typedef int GLint, GLsizei;
typedef char GLchar;
typedef unsigned char GLboolean;
#define HOOK(name, ret, ...) static ret h_##name(__VA_ARGS__)
#define FP_IN
#define FP_OUT
#define GRED(...) assert(0)
static const char *want;
static void *entry;
#define sym(name) (assert(!strcmp(want, name)), entry)
static int calls;
static void bbb(GLenum t, GLuint i, GLuint b) { calls++; assert(t == 0x8A11 && i == 2 && b == 9); }
static void blit(GLint a, GLint b, GLint c, GLint d, GLint e, GLint f, GLint g, GLint h, GLbitfield m, GLenum fl) {
    calls++; assert(a == 1 && b == 2 && c == 3 && d == 4 && e == 5 && f == 6 && g == 7 && h == 8 && m == 0x4000 && fl == 0x2601); }
static void ctsi(GLenum t, GLint l, GLint x, GLint y, GLsizei w, GLsizei h, GLenum f, GLsizei n, const void *d) {
    calls++; assert(t == 0x0DE1 && l == 1 && x == 4 && y == 8 && w == 16 && h == 32 && f == 0x83F1 && n == 256 && d == (void *)0x1234); }
static void cull(GLenum m) { calls++; assert(m == 0x0405); }
static void getb(GLenum p, GLboolean *v) { calls++; assert(p == 0x0B71); *v = 1; }
static GLuint ubi(GLuint p, const GLchar *n) { calls++; assert(p == 3 && !strcmp(n, "Globals")); return 5; }
static GLboolean isen(GLenum c) { calls++; assert(c == 0x0B44); return 1; }
static void sfs(GLenum face, GLenum f, GLint r, GLuint m) { calls++; assert(face == 0x0408 && f == 0x0207 && r == 1 && m == 0xFF); }
static void sos(GLenum face, GLenum a, GLenum b, GLenum c) { calls++; assert(face == 0x0404 && a == 0x1E00 && b == 0x1E01 && c == 0x1E02); }
static void ubb(GLuint p, GLuint i, GLuint b) { calls++; assert(p == 3 && i == 5 && b == 1); }
"""
FF7_AFTER = r"""
int main(void) {
    GLboolean bv = 0;
    want = "glBindBufferBase"; entry = bbb; h_glBindBufferBase(0x8A11, 2, 9);
    want = "glBlitFramebuffer"; entry = blit; h_glBlitFramebuffer(1, 2, 3, 4, 5, 6, 7, 8, 0x4000, 0x2601);
    want = "glCompressedTexSubImage2D"; entry = ctsi; h_glCompressedTexSubImage2D(0x0DE1, 1, 4, 8, 16, 32, 0x83F1, 256, (void *)0x1234);
    want = "glCullFace"; entry = cull; h_glCullFace(0x0405);
    want = "glGetBooleanv"; entry = getb; h_glGetBooleanv(0x0B71, &bv); assert(bv == 1);
    want = "glGetUniformBlockIndex"; entry = ubi; assert(h_glGetUniformBlockIndex(3, "Globals") == 5);
    want = "glIsEnabled"; entry = isen; assert(h_glIsEnabled(0x0B44) == 1);
    want = "glStencilFuncSeparate"; entry = sfs; h_glStencilFuncSeparate(0x0408, 0x0207, 1, 0xFF);
    want = "glStencilOpSeparate"; entry = sos; h_glStencilOpSeparate(0x0404, 0x1E00, 0x1E01, 0x1E02);
    want = "glUniformBlockBinding"; entry = ubb; h_glUniformBlockBinding(3, 5, 1);
    assert(calls == 10);
}
"""


class DirectGL(unittest.TestCase):
    @unittest.skipUnless(shutil.which('cc'), 'needs a C compiler')
    def test_imports(self):
        names = re.findall(r'h_(gl\w+)\(', AFTER)
        rows = [line for line in SOURCE.read_text().splitlines()
                if line.startswith(('#define FWD(', '#define FWDV(', '#define UNPAREN('))
                or (line.startswith('FWD') and any(name + ',' in line for name in names))]
        with tempfile.TemporaryDirectory() as tmp:
            exe = Path(tmp) / 'imports'
            subprocess.run(['cc', '-std=c11', '-Werror', '-x', 'c', '-', '-o', exe],
                           input=BEFORE + '\n'.join(rows) + AFTER, text=True, check=True)
            subprocess.run([exe], cwd=tmp, check=True)

    @unittest.skipUnless(shutil.which('cc'), 'needs a C compiler')
    def test_ff7_imports(self):
        names = re.findall(r'h_(gl\w+)\(', FF7_AFTER)
        rows = [line for line in SOURCE.read_text().splitlines()
                if line.startswith(('#define FWD(', '#define FWDV(', '#define UNPAREN('))
                or (line.startswith('FWD') and any('(' + name + ',' in line or ' ' + name + ',' in line for name in names))]
        self.assertEqual(len(rows), 3 + len(names), 'one forward row for each of FINAL FANTASY VII\'s direct imports')
        with tempfile.TemporaryDirectory() as tmp:
            exe = Path(tmp) / 'ff7imports'
            subprocess.run(['cc', '-std=c11', '-Werror', '-x', 'c', '-', '-o', exe],
                           input=FF7_BEFORE + '\n'.join(rows) + FF7_AFTER, text=True, check=True)
            subprocess.run([exe], cwd=tmp, check=True)


if __name__ == '__main__':
    unittest.main()
