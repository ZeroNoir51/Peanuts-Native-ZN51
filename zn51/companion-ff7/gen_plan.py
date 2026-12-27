#!/usr/bin/env python3
"""gen_plan.py <clang>: guest/panel.c -> dualscreen/guest/<build>/load-plan.json."""
import json, os, struct, subprocess, sys, tempfile

here = os.path.dirname(os.path.abspath(__file__))
BUILD = '8CAAD5A4E142D2B8EBC1811B5AF05125594B6839000000000000000000000000'
# address in main, the word there, `bl` or `b`, the function of guest/panel.c it goes to instead
PATCHES = (
    (0xD148A8, '36250194', 'bl', 'draw_window'), (0xD15048, 'e6230194', 'bl', 'draw_window_low'),
    (0xD14948, '9e170094', 'bl', 'after_windows'), (0xD150E8, 'ae200094', 'bl', 'after_windows_low'),
    (0xD1BA34, '0786f697', 'bl', 'draw_hand'), (0xD1C65C, 'fd82f697', 'bl', 'draw_hand'),
    (0xABD250, 'f44fbea9', 'b', 'enter_room'), (0x10E3E30, 'f90f1bf8', 'b', 'enter_text'), (0x10E4110, 'f70f1cf8', 'b', 'enter_text_2'),
    (0x10E3C90, '680f00f0', 'b', 'enter_letter'), (0xCE3E20, 'e80f19fc', 'b', 'enter_number'), (0xCB0D60, 'e80f1bfc', 'b', 'enter_icon'),
    (0xCC6270, 'e80f1afc', 'b', 'enter_glyph'), (0x10E5CA0, '680f00b0', 'b', 'enter_needed'), (0xD74780, 'f44fbea9', 'b', 'enter_scroll'),
    (0xF2AAF4, 'c3460094', 'bl', 'world_map'),
)
KINDS = {275: 'adrp', 277: 'add_lo12', 282: 'branch26', 283: 'branch26', 285: 'ldr32_lo12', 286: 'ldr64_lo12'}  # ELF relocation types


def compiled():
    """The code, its relocations against `mailbox` and `main_<address>`, and where each function is."""
    with tempfile.TemporaryDirectory() as t:
        o = os.path.join(t, 'o')
        subprocess.run([sys.argv[1], '--target=aarch64-linux-gnu', '-O2', '-std=c11', '-Wall', '-Wextra', '-Werror', '-ffreestanding', '-fno-builtin',
                        '-fno-pic', '-ffixed-x18', '-mgeneral-regs-only', '-fno-stack-protector', '-fno-jump-tables', '-fno-vectorize',
                        '-fno-slp-vectorize', '-fno-asynchronous-unwind-tables', '-mbranch-protection=none', '-c',
                        os.path.join(here, 'guest', 'panel.c'), '-o', o], check=True)
        d = open(o, 'rb').read()
    shoff, = struct.unpack_from('<Q', d, 0x28)
    n, names = struct.unpack_from('<HH', d, 0x3C)
    S = [struct.unpack_from('<IIQQQQIIQQ', d, shoff + i * 64) for i in range(n)]
    text = lambda at: d[at:d.index(b'\0', at)].decode()
    name = [text(S[names][4] + s[0]) for s in S]
    code_at = name.index('.text')
    for i, s in enumerate(S):  # nothing but code
        assert not (s[2] & 2 and s[5] and i != code_at), name[i]
    code = d[S[code_at][4]:S[code_at][4] + S[code_at][5]]
    sym = S[name.index('.symtab')]
    syms = []
    for at in range(sym[4], sym[4] + sym[5], 24):
        nm, _, _, shndx, value, _ = struct.unpack_from('<IBBHQQ', d, at)
        syms.append((text(S[sym[6]][4] + nm), shndx, value))
    relocs = []
    rel = S[name.index('.rela.text')]
    for at in range(rel[4], rel[4] + rel[5], 24):
        off, info, addend = struct.unpack_from('<QQq', d, at)
        nm, shndx, value = syms[info >> 32]
        kind = KINDS[info & 0xFFFFFFFF]
        if shndx:
            assert shndx == code_at
            relocs.append(reloc(off, kind, 'code', value + addend))
        elif nm == 'mailbox':
            relocs.append(reloc(off, kind, 'mailbox', addend))
        else:
            assert nm.startswith('main_'), nm
            relocs.append(reloc(off, kind, 'main', int(nm[5:], 16) + addend))
    return code, relocs, {nm: value for nm, shndx, value in syms if shndx == code_at}


def reloc(at, kind, target, addend):
    return dict(offset=at, kind='aarch64_' + kind, target=target, addend=addend)


code, relocs, at_of = compiled()
for (word,) in struct.iter_unpack('<I', code):  # what the runtime refuses: system instructions
    assert word >> 24 != 0xD4 and (word >> 24 != 0xD5 or word == 0xD503201F), hex(word)
plan = {
    'title_id': '0100A5B00BDC6000', 'build_id': BUILD, 'module': 'main', 'format': 2,
    'layout': {'segments': [{'location': 0, 'size': 18163296}, {'location': 18165760, 'size': 1154104},
                            {'location': 19320832, 'size': 400600}], 'bss_size': 0x2D1D328},
    'mailbox_size': 0x4000, 'mailbox_epoch_offset': 4092,
    'patches': [dict(offset=at, expected=was, replacement={'bl': '00000094', 'b': '00000014'}[how],
                     relocations=[reloc(0, 'branch26', 'code', at_of[to])]) for at, was, how, to in PATCHES],
    'guest_code': {'bytes': code.hex(), 'relocations': relocs},
}
out = os.path.join(here, 'dualscreen', 'guest', BUILD)
os.makedirs(out, exist_ok=True)
with open(os.path.join(out, 'load-plan.json'), 'w', encoding='utf-8') as f:
    json.dump(plan, f, indent=1)
    f.write('\n')
