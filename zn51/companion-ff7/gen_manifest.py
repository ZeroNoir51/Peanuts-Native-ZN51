#!/usr/bin/env python3
"""Writes dualscreen/manifest.json: the pages. The portraits and the sword come from the player's own game (ff7_module.cpp)."""
import math, json, os, struct, zlib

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


def marker(name, size, inside):
    """A picture for the map: inside(x, y) with x, y in -1..1 gives a colour or None."""
    rows, fine = b'', 4
    for y in range(size):
        rows += b'\0'
        for x in range(size):
            hits = [c for i in range(fine * fine) if (c := inside(((x + (i % fine + .5) / fine) / size) * 2 - 1, ((y + (i // fine + .5) / fine) / size) * 2 - 1))]
            rows += bytes(sum(c[k] for c in hits) // len(hits) for k in range(3)) + bytes([255 * len(hits) // fine ** 2]) if hits else bytes(4)
    chunk = lambda t, d: struct.pack('>I', len(d)) + t + d + struct.pack('>I', zlib.crc32(t + d))
    with open(os.path.join(HERE, 'dualscreen', name), 'wb') as f:
        f.write(b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', size, size, 8, 6, 0, 0, 0)) + chunk(b'IDAT', zlib.compress(rows, 9)) +
                chunk(b'IEND', b''))


def arrow(x, y):
    """Points up; white in a red border in a dark one."""
    def deep(m): # how far inside the shape grown by m
        half = (y + .8 + m) * .42
        return y > -.8 - m and abs(x) < half and y < .62 + m - .38 * max(0, 1 - abs(x) / .5)
    return (255, 255, 255) if deep(-.16) else (230, 30, 40) if deep(0) else (20, 10, 30) if deep(.1) else None


def five(fill):
    """A star of five points in a dark border."""
    def deep(x, y, r):
        a = (math.degrees(math.atan2(x, -y)) + 36) % 72 - 36 # from the nearest point
        px, py = math.hypot(x, y) * math.sin(math.radians(abs(a))), math.hypot(x, y) * math.cos(math.radians(a))
        ix, iy = r * .45 * math.sin(math.radians(36)), r * .45 * math.cos(math.radians(36))
        return ix * (py - r) - px * (iy - r) < 0
    return lambda x, y: fill if deep(x, y + .04, .78) else (20, 16, 40) if deep(x, y + .04, 1.02) else None


def spot(fill):
    return lambda x, y: fill if x * x + y * y < .4 else (15, 15, 35) if x * x + y * y < .95 else None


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
    """What the game writes down instead of drawing (guest/panel.c), at the places and in the size the module gives: MenuX, MenuY... there."""
    out = [dict(type='image', rect=[20, 48, 1200, 316], src_bind='menu', need_bind='menu.on')]
    at = lambda k, w=0, h=0: dict(rect=[0, 0, w, h], x_bind=k + '.x', y_bind=k + '.y')
    for i in range(40):
        for size in range(5, 11): # SizeLeast..SizeMost
            out.append(dict(type='label', bind_text=f't{i}.s', text_scale=size, color=TEXT, color_markup=True, need_bind=f't{i}.z{size}',
                            **at(f't{i}')))
    for i in range(16):
        out.append(dict(type='image', src_bind=f'i{i}.src', src_hold=False, need_bind=f'i{i}.on', **at(f'i{i}', 180, 120)))
    out.append(dict(type='rect', bg='#FFB8C0D8', color='#FF585C68', frame=2, need_bind='scroll', **at('scroll', 14, 45)))
    out.append(dict(type='image', src_bind='hand.src', need_bind='hand', **at('hand', 180, 120)))
    return out


waiting = [
    dict(type='image', rect=[250, 30, 740, 740], src='module:title'),
    label(W // 2, 770, 'FINAL FANTASY VII', 11, align='center'),
    label(W // 2, 900, 'Load a save to see your party', 4, DIM, align='center', need_bind='start'),
    label(W // 2, 970, bind_text='module_error_message', scale=3, color='#FFFF8080', align='center', need_bind='module_error',
          wrap_width=1100, max_lines=3),
]
field, battle = dict(need_bind='field'), dict(need_bind='battle')
party = panel(20, 20, W - 40, 180, **field) + [
    label(50, 36, 'LOCATION', 3, DIM, **field),
    label(50, 80, bind_text='place', scale=7, fit_text=True, text_min_scale=4, wrap_width=700, max_lines=1, **field),
    label(1085, 36, 'GIL', 3, DIM, align='right', **field),
    dict(type='value', rect=[1085, 80, 0, 0], bind='gil', group=True, text_scale=7, color=TEXT, align='right', **field),
    label(50, 156, 'TIME', 3, DIM, **field),
    label(140, 156, bind_text='time', scale=3, **field),
] + [w for i in range(3) for w in calm(i)]
fighting = [
    label(970, 14, 'GIL', 4, DIM, align='right', **battle),
    dict(type='value', rect=[1145, 14, 0, 0], bind='gil', group=True, text_scale=4, color=TEXT, align='right', **battle),
] + [w for i in range(3) for w in fight(i)] + menus()
def star(x, y, size, touch, gate):
    """Fills HP, MP and LIMIT. The place to touch is larger than the star."""
    both = lambda need: {'need_bind': gate + need}
    return [dict(type='rect', rect=touch, bg='#00000000', color='#00000000', on_tap='fill', need_bind=gate),
            dict(type='image', rect=[x, y, size, size], src='file:star.png', color='#FFFFFF', **both('.star')),
            dict(type='image', rect=[x, y, size, size], src='file:star-on.png', color='#FFFFFF', **both('.filling'))]


def talk_button(x, y, w, h):
    """Opens what was said, as R3 + down does (the module reads the buttons, the game keeps them)"""
    return [dict(type='rect', id='talk', rect=[x, y, w, h], bg='#FF24349A', color=EDGE, frame=3, on_tap='log'),
            label(x + w // 2, y + h // 2 - 10, 'DIALOGUE', 4, align='center')]


party += [dict(w, **field) for w in talk_button(470, 130, 300, 58)] + star(1112, 66, 84, [1095, 20, 125, 180], 'field')
fighting += star(1168, 0, 46, [1100, 0, 140, 110], 'battle')
# What was said: blocks of twenty lines (LogBlock), one of them up
LINE, BLOCK, BLOCKS = 46, 20, 30
TOP = 136
talk = panel(20, 20, W - 40, 100) + [
    label(50, 48, 'DIALOGUE', 7),
    label(960, 62, 'R3 + down', 3, DIM, align='right'),
    dict(type='rect', rect=[985, 38, 210, 64], bg='#FF24349A', color=EDGE, frame=3, on_tap='log'),
    label(1090, 60, 'CLOSE', 4, align='center'),
    label(W // 2, 560, 'Nothing was said yet', 5, DIM, align='center', need_bind='log.none'),
] + [dict(type='label', rect=[44, TOP + 4 + k * LINE, 0, 0], bind_text='log{i}.' + str(k), text_scale=6, color=TEXT, color_markup=True, fit_text=True,
          text_min_scale=4, wrap_width=1140, max_lines=1, repeat=BLOCKS, repeat_dy=LINE * BLOCK, scroll='lines') for k in range(BLOCK)]
talk_scroll = dict(id='lines', rect=[20, TOP, W - 40, LINE * BLOCK], count_bind='log.blocks', row_h=LINE * BLOCK, follow_bind='log.last', follow_open=True,
                   bar=EDGE, bar_track='#FF141E5A', bar_w=10)
# The world map, as large as the page is wide: the places are the module's MapX, MapY, MapW, MapH; the picture is drawn there from the player's own game
world = [
    label(W // 2, 14, bind_text='area', scale=12, align='center', fit_text=True, text_min_scale=6, wrap_width=520, max_lines=1),
    dict(type='image', color='#FFFFFF', rect=[0, 116, 1240, 964], src='module:world'),
] + [dict(type='image', color='#FFFFFF', rect=[0, 0, 30, 30], src='file:vehicle.png', x_bind=f'v{i}.x', y_bind=f'v{i}.y', need_bind=f'v{i}.on') for i in range(5)] + [
    dict(type='image', color='#FFFFFF', rect=[0, 0, 36, 36], src='file:here.png', x_bind='me.spot.x', y_bind='me.spot.y', need_bind='me.spot'),
    dict(type='image', color='#FFFFFF', rect=[0, 0, 60, 60], src='file:arrow.png', x_bind='me.x', y_bind='me.y', rotate_bind='me.turn', need_bind='me.moving'),
] + talk_button(900, 24, 220, 64) + star(1140, 16, 80, [1125, 0, 115, 114], 'field') + [
    dict(type='rect', rect=[270, 1004, 700, 60], bg='#FF141E5A', color=EDGE, frame=3, need_bind='note'),
    label(W // 2, 1022, bind_text='note.text', color='#FFFFD030', align='center', need_bind='note'),
]
# For the panel: `dim` after a while without a button or a touch, `rest` on the way to the logo every five minutes (the module's Rest)
def veil(gate, bg, ms):
    return dict(type='rect', rect=[0, 0, W, H], bg=bg, color='#00000000', frame=0, anim=dict({'bind': gate, 'from': 'fade'}, ms=ms))


for page in (waiting, party, fighting, world, talk):
    page.insert(0, dict(type='rect', rect=[0, 0, W, H], bg='#00000000', color='#00000000', on_tap='wake', need_bind='dim'))
    page += ([] if page is waiting else [veil('rest', '#E0000000', 420)]) + [veil('dim', '#B4000000', 900)]
marker('arrow.png', 152, arrow)
marker('star.png', 96, five((255, 208, 48)))
marker('star-on.png', 96, five((255, 255, 255)))
marker('here.png', 88, spot((255, 60, 60)))
marker('vehicle.png', 60, spot((90, 240, 255)))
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
    'actions': {'log': {'kind': 'module', 'action': 'log'}, 'fill': {'kind': 'module', 'action': 'fill'},
                'wake': {'kind': 'module', 'action': 'wake'}},
    'pages': [{'id': 'waiting', 'title': 'waiting', 'widgets': waiting}, {'id': 'field', 'title': 'field', 'widgets': party},
              {'id': 'battle', 'title': 'battle', 'widgets': fighting}, {'id': 'world', 'title': 'world', 'widgets': world},
              {'id': 'talk', 'title': 'talk', 'widgets': talk, 'scrolls': [talk_scroll]}],
    'page_binds': [{'point': 'view', 'equals': i, 'when_equal': {'page': p, 'transition': 'fade', 'duration_ms': 450, 'easing': 'ease_in_out'}}
                   for i, p in enumerate(('waiting', 'field', 'battle', 'world', 'talk'))],
}
out = os.path.join(HERE, 'dualscreen', 'manifest.json')
with open(out, 'w', encoding='utf-8') as f:
    json.dump(manifest, f, indent=1, ensure_ascii=False)
    f.write('\n')
