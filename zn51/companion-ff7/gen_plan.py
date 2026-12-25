#!/usr/bin/env python3
"""gen_plan.py <clang> <llvm-objcopy>: guest/panel.s -> dualscreen/guest/<build>/load-plan.json (two calls of main go to it)."""
import json, os, subprocess, sys, tempfile

here = os.path.dirname(os.path.abspath(__file__))
BUILD = '8CAAD5A4E142D2B8EBC1811B5AF05125594B6839000000000000000000000000'
REGS, POINTER = 0x12CE2B0, 0x10FC3A0  # the pointer to the x86 registers; x86 address -> pointer
# The calls that draw a window, in x86 0x6D83C8 and 0x6D8550, and what they call: x86 0x6D82EA and 0x6D8359
CALLS = ((0xD148A8, '36250194', 0xD5DD80), (0xD15048, 'e6230194', 0xD5DFE0))
WORDS = 28  # of guest/panel.s for one of them

with tempfile.TemporaryDirectory() as t:
    o, b = os.path.join(t, 'o'), os.path.join(t, 'b')
    subprocess.run([sys.argv[1], '--target=aarch64-linux-gnu', '-c', os.path.join(here, 'guest', 'panel.s'), '-o', o], check=True)
    subprocess.run([sys.argv[2], '-O', 'binary', '-j', '.text', o, b], check=True)
    code = open(b, 'rb').read()
assert len(code) == WORDS * 4 * len(CALLS)


def reloc(at, kind, target, addend):
    return dict(offset=at, kind='aarch64_' + kind, target=target, addend=addend)


relocs = []
for i, (_, _, draw) in enumerate(CALLS):
    for word, kind, target, addend in ((0, 'adrp', 'mailbox', 0), (1, 'add_lo12', 'mailbox', 0), (6, 'adrp', 'main', REGS),
                                       (7, 'ldr64_lo12', 'main', REGS), (10, 'branch26', 'main', POINTER), (13, 'adrp', 'mailbox', 0),
                                       (14, 'add_lo12', 'mailbox', 0), (WORDS - 1, 'branch26', 'main', draw)):
        relocs.append(reloc((i * WORDS + word) * 4, kind, target, addend))
plan = {
    'title_id': '0100A5B00BDC6000', 'build_id': BUILD, 'module': 'main', 'format': 2,
    'layout': {'segments': [{'location': 0, 'size': 18163296}, {'location': 18165760, 'size': 1154104},
                            {'location': 19320832, 'size': 400600}], 'bss_size': 0x2D1D328},
    'mailbox_size': 4096, 'mailbox_epoch_offset': 4092,
    'patches': [dict(offset=at, expected=was, replacement='00000094', relocations=[reloc(0, 'branch26', 'code', i * WORDS * 4)])
                for i, (at, was, _) in enumerate(CALLS)],
    'guest_code': {'bytes': code.hex(), 'relocations': relocs},
}
out = os.path.join(here, 'dualscreen', 'guest', BUILD)
os.makedirs(out, exist_ok=True)
with open(os.path.join(out, 'load-plan.json'), 'w', encoding='utf-8') as f:
    json.dump(plan, f, indent=1)
    f.write('\n')
