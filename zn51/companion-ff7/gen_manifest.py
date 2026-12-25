#!/usr/bin/env python3
"""Writes dualscreen/manifest.json: the pages. The portraits and the sword come from the player's own game (ff7_module.cpp)."""
import json, os, struct, zlib

HERE = os.path.dirname(os.path.abspath(__file__))
W, H = 1240, 1080
BG, PANEL, EDGE, DIM, TEXT = '#FF05060F', '#FF141E5A', '#FFB8C0D8', '#FF7C88B8', '#FFFFFFFF'
OK, LOW, KO = '#FFFFFFFF', '#FFFFE040', '#FFFF5050'
HPBAR, MPBAR, TROUGH = '#FF3090FF', '#FF30E090', '#FF060A28'


def panel(x, y, w, h, **k):
    return [dict(type='rect', rect=[x, y, w, h], bg=PANEL, color=EDGE, frame=4, **k)]


def label(x, y, text=None, scale=4, color=TEXT, **k):
    d = dict(type='label', rect=[x, y, 0, 0], text_scale=scale, color=color, **k)
    if text is not None:
        d['text'] = text
    return d


def gauge(x, y, w, h, bind, top, color, **k):
    return dict(type='bar', rect=[x, y, w, h], bind=bind, max=top, color=color, bg=TROUGH, frame=2, **k)


def gradient(name, left, right):
    """A strip from one colour to the other. A bar lays it over its filled part, as the game shades its own HP and MP."""
    row = b'\0' + b''.join(bytes(round(a + (b - a) * x / 127) for a, b in zip(left, right)) for x in range(128))
    chunk = lambda t, d: struct.pack('>I', len(d)) + t + d + struct.pack('>I', zlib.crc32(t + d))
    with open(os.path.join(HERE, 'dualscreen', name), 'wb') as f:
        f.write(b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', 128, 4, 8, 2, 0, 0, 0)) +
                chunk(b'IDAT', zlib.compress(row * 4, 9)) + chunk(b'IEND', b''))


def stat(p, name, bar, x, y, w, h, size, gate, dy):
    """HP or MP: the word, the bar and the numbers, whose colour says how bad it is."""
    g = gate['need_bind']
    out = [label(x, y + dy, name.upper(), 5, DIM, **gate),
           dict(type='bar', rect=[x + 95, y + dy + 4, w, h], bind=p + name, max_bind=p + name + 'max', color=bar, bg=TROUGH, frame=2,
                image=f'file:{name}.png', fill='slice', slice=[0, 0, 0, 0], **gate)]
    for need, color in (((g + '.ok', OK), (g + '.low', LOW), (g + '.ko', KO)) if name == 'hp' else ((g, OK),)):
        out.append(dict(type='value', rect=[1185, y + dy - 8, 0, 0], bind=p + name, max_bind=p + name + 'max', max_sep=' / ',
                        text_scale=size, color=color, align='right', need_bind=need))
    return out


def card(i, y, gate, empty, h, face, turn=None):
    out = [dict(type='rect', rect=[20, y, W - 40, h], bg='#FF0A0F2C', color='#FF2A3668', frame=3, need_bind=empty)]
    out += panel(20, y, W - 40, h, **gate)
    if turn:
        out += [dict(type='rect', rect=[20, y, W - 40, h], bg='#FF24349A', color=LOW, frame=6, need_bind=turn)]
    fw, fh = face
    top = y + (h - fh) // 2
    return out + [dict(type='rect', rect=[43, top - 2, fw + 4, fh + 4], bg='#FF0B1138', color=EDGE, frame=2, **gate), # while it loads
                  dict(type='image', rect=[45, top, fw, fh], src_bind=f'p{i}.face', **gate)]


def calm(i):
    p, y, gate = f'p{i}.', 220 + i * 284, dict(need_bind=f'p{i}.c')
    return card(i, y, gate, p + 'c.empty', 270, (190, 220)) + [
        label(275, y + 26, bind_text=p + 'name', scale=7, **gate),
        label(1050, y + 36, 'LV', 5, DIM, align='right', **gate),
        dict(type='value', rect=[1185, y + 26, 0, 0], bind=p + 'lv', text_scale=7, color=TEXT, align='right', **gate),
    ] + stat(p, 'hp', HPBAR, 275, y, 430, 34, 6, gate, 112) + stat(p, 'mp', MPBAR, 275, y, 430, 34, 6, gate, 194)


def fight(i):
    """Smaller, for the menus above; with what the game's own panel shows: states, TIME, LIMIT and the barriers there are."""
    p, y, gate, x = f'p{i}.', 376 + i * 232, dict(need_bind=f'p{i}.f'), 215
    dy = y + 172
    bars = dict(need_bind=p + 'g')
    return card(i, y, gate, p + 'f.empty', 222, (150, 174), p + 'turn') + [
        label(x, y + 10, bind_text=p + 'name', scale=6, **gate),
        label(1080, y + 20, 'LV', 4, DIM, align='right', **gate),
        dict(type='value', rect=[1185, y + 10, 0, 0], bind=p + 'lv', text_scale=6, color=TEXT, align='right', **gate),
        label(560, y + 22, bind_text=p + 'states', scale=4, color='#FFFF9FE0', fit_text=True, text_min_scale=2, wrap_width=450,
              max_lines=2, **bars),
    ] + stat(p, 'hp', HPBAR, x, y, 480, 28, 6, gate, 68) + stat(p, 'mp', MPBAR, x, y, 480, 28, 6, gate, 118) + [
        label(x, dy, 'TIME', 4, DIM, **bars),
        gauge(x + 95, dy, 210, 28, p + 'time', 65535, '#FFE8ECFF', need_bind=p + 'charging'),
        gauge(x + 95, dy, 210, 28, p + 'time', 65535, LOW, need_bind=p + 'charged'),
        label(545, dy, 'LIMIT', 4, DIM, **bars),
        gauge(645, dy, 210, 28, p + 'limit', 65535, '#FFFF80B0', need_bind=p + 'filling'),
        gauge(645, dy, 210, 28, p + 'limit', 65535, '#FFFF5020', need_bind=p + 'ready'),
        gauge(645, dy, 210, 28, p + 'limit', 65535, '#FFFFF0A0', need_bind=p + 'ready2'),
        label(885, dy - 6, 'BARRIER', 3, DIM, need_bind=p + 'has'),
        gauge(1035, dy - 3, 150, 14, p + 'bar', 256, '#FFC8D840', need_bind=p + 'has'),
        label(885, dy + 17, 'M. BARRIER', 3, DIM, need_bind=p + 'mhas'),
        gauge(1035, dy + 20, 150, 14, p + 'mbar', 256, '#FFFF8060', need_bind=p + 'mhas')]


def menus():
    """What the game writes down instead of drawing (guest/panel.c), at the places the module gives: MenuX, MenuY... there."""
    out = [dict(type='image', rect=[20, 72, 1200, 292], src_bind='menu', need_bind='menu.on')]
    at = lambda k: dict(rect=[0, 0, 0, 0], x_bind=k + '.x', y_bind=k + '.y')
    for i in range(40):
        for name, color in (('grey', '#FF8088A0'), ('cyan', '#FF60E8F0'), ('red', '#FFFF6060'), ('yellow', LOW), ('white', TEXT)):
            out.append(dict(type='label', bind_text=f't{i}.s', text_scale=5, color=color, need_bind=f't{i}.{name}', **at(f't{i}')))
    for i in range(16):
        out.append(dict(type='image', src_bind=f'i{i}.src', src_hold=False, need_bind=f'i{i}.on', **{**at(f'i{i}'), 'rect': [0, 0, 180, 60]}))
    out.append(dict(type='rect', bg='#FFB8C0D8', color='#FF585C68', frame=2, need_bind='scroll', **{**at('scroll'), 'rect': [0, 0, 14, 45]}))
    out.append(dict(type='image', src='module:icon/448_16_48_26_1', need_bind='hand', **{**at('hand'), 'rect': [0, 0, 120, 40]}))
    return out


waiting = [
    dict(type='image', rect=[250, 30, 740, 740], src='module:title'),
    label(W // 2, 770, 'FINAL FANTASY VII', 11, align='center'),
    label(W // 2, 900, 'Load a save to see your party', 4, DIM, align='center'),
    label(W // 2, 970, bind_text='module_error_message', scale=3, color='#FFFF8080', align='center', need_bind='module_error',
          wrap_width=1100, max_lines=3),
]
field, battle = dict(need_bind='field'), dict(need_bind='battle')
party = panel(20, 20, W - 40, 180, **field) + [
    label(50, 36, 'LOCATION', 3, DIM, **field),
    label(50, 80, bind_text='place', scale=7, fit_text=True, text_min_scale=4, wrap_width=700, max_lines=1, **field),
    label(1185, 36, 'GIL', 3, DIM, align='right', **field),
    dict(type='value', rect=[1185, 80, 0, 0], bind='gil', group=True, text_scale=7, color=TEXT, align='right', **field),
    label(50, 156, 'TIME', 3, DIM, **field),
    label(140, 156, bind_text='time', scale=3, **field),
] + panel(20, 10, W - 40, 52, **battle) + [
    label(45, 22, bind_text='place', scale=4, fit_text=True, text_min_scale=3, wrap_width=700, max_lines=1, **battle),
    label(960, 22, 'GIL', 4, DIM, align='right', **battle),
    dict(type='value', rect=[1185, 22, 0, 0], bind='gil', group=True, text_scale=4, color=TEXT, align='right', **battle),
]
for i in range(3):
    party += calm(i) + fight(i)
party += menus()
gradient('hp.png', (0, 128, 255), (200, 200, 200))
gradient('mp.png', (0, 255, 128), (200, 200, 200))

manifest = {
    'format': 1,
    'title_id': '0100A5B00BDC6000',
    'name': 'FINAL FANTASY VII party',
    'min_runtime': 25,
    'requires_module': True,
    'module': {'abi': 1, 'build_ids': ['8CAAD5A4E142D2B8']},
    'load_plan': 'guest/<build>/load-plan.json',
    '_note': 'No game art is shipped. GPL-3.0-or-later; font Exo 2, SIL OFL 1.1.',
    'canvas_w': W, 'canvas_h': H, 'background': BG,
    'font': 'file:font.mfnt', 'font_atlas': 'file:font.png',
    'nav': False,
    'pages': [{'id': 'waiting', 'title': 'waiting', 'widgets': waiting}, {'id': 'party', 'title': 'party', 'widgets': party}],
    'page_binds': [{'point': 'loaded', 'equals': 1, 'when_equal': {'page': 'party', 'transition': 'fade', 'duration_ms': 250},
                    'when_not_equal': {'page': 'waiting', 'transition': 'fade', 'duration_ms': 250}}],
}
out = os.path.join(HERE, 'dualscreen', 'manifest.json')
with open(out, 'w', encoding='utf-8') as f:
    json.dump(manifest, f, indent=1, ensure_ascii=False)
    f.write('\n')
