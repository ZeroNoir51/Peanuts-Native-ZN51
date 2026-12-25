#!/usr/bin/env python3
"""Writes dualscreen/manifest.json: the pages. The portraits and the sword come from the player's own game (ff7_module.cpp)."""
import json, os

W, H = 1240, 1080
BG, PANEL, EDGE, DIM, TEXT = '#FF05060F', '#FF141E5A', '#FFB8C0D8', '#FF7C88B8', '#FFFFFFFF'
OK, LOW, KO = '#FFFFFFFF', '#FFFFE040', '#FFFF5050'
HPBAR, MPBAR, TROUGH = '#FF5FA8FF', '#FF4FE0B0', '#FF060A28'


def panel(x, y, w, h, **k):
    return [dict(type='rect', rect=[x, y, w, h], bg=PANEL, color=EDGE, frame=4, **k)]


def label(x, y, text=None, scale=4, color=TEXT, **k):
    d = dict(type='label', rect=[x, y, 0, 0], text_scale=scale, color=color, **k)
    if text is not None:
        d['text'] = text
    return d


def gauge(x, y, w, h, bind, top, color, **k):
    return dict(type='bar', rect=[x, y, w, h], bind=bind, max=top, color=color, bg=TROUGH, frame=2, **k)


def card(i, y, h=270):
    p, on = f'p{i}.', dict(need_bind=f'p{i}.on')
    calm, fight = dict(need_bind=p + 'c'), dict(need_bind=p + 'f')
    out = [dict(type='rect', rect=[20, y, W - 40, h], bg='#FF0A0F2C', color='#FF2A3668', frame=3, need_bind=p + 'empty')]
    out += panel(20, y, W - 40, h, **on)
    out += [dict(type='rect', rect=[20, y, W - 40, h], bg='#FF24349A', color=LOW, frame=6, need_bind=p + 'turn')]
    # the portrait, over its empty frame while it loads
    out += [dict(type='rect', rect=[43, y + 23, 194, h - 46], bg='#FF0B1138', color=EDGE, frame=2, **on),
            dict(type='image', rect=[45, y + 25, 190, h - 50], src_bind=p + 'face', **on)]
    # calm: name, HP, MP. In battle also what the game's own panel shows: states, TIME, LIMIT and the two barriers
    for gate, top, size, rows, bh in ((calm, 26, 7, (104, 186), 34), (fight, 16, 6, (82, 138), 28)):
        g = gate['need_bind']
        out += [label(275, y + top, bind_text=p + 'name', scale=size, **gate),
                label(1050, y + top + 10, 'LV', 5, DIM, align='right', **gate),
                dict(type='value', rect=[1185, y + top, 0, 0], bind=p + 'lv', text_scale=size, color=TEXT, align='right', **gate)]
        for (name, bar), dy in zip((('hp', HPBAR), ('mp', MPBAR)), rows):
            out += [label(275, y + dy + 8, name.upper(), 5, DIM, **gate),
                    dict(type='bar', rect=[370, y + dy + 12, 430, bh], bind=p + name, max_bind=p + name + 'max', color=bar,
                         bg=TROUGH, frame=2, **gate)]
            states = ((g + '.ok', OK), (g + '.low', LOW), (g + '.ko', KO)) if name == 'hp' else ((g, OK),)
            for need, color in states:
                out.append(dict(type='value', rect=[1185, y + dy, 0, 0], bind=p + name, max_bind=p + name + 'max', max_sep=' / ',
                                text_scale=6, color=color, align='right', need_bind=need))
    dy = y + 200
    out += [label(610, y + 30, bind_text=p + 'states', scale=4, color='#FFFF9FE0', fit_text=True, text_min_scale=2, wrap_width=370,
                  max_lines=2, **fight),
            label(275, dy + 8, 'TIME', 4, DIM, **fight),
            gauge(370, dy + 8, 210, 28, p + 'time', 65535, '#FFE8ECFF', need_bind=p + 'charging'),
            gauge(370, dy + 8, 210, 28, p + 'time', 65535, LOW, need_bind=p + 'charged'),
            label(605, dy + 8, 'LIMIT', 4, DIM, **fight),
            gauge(705, dy + 8, 210, 28, p + 'limit', 65535, '#FFFF80B0', need_bind=p + 'filling'),
            gauge(705, dy + 8, 210, 28, p + 'limit', 65535, '#FFFF7020', need_bind=p + 'ready'),
            label(940, dy + 8, 'BARRIER', 3, DIM, **fight),
            gauge(1050, dy + 6, 135, 14, p + 'bar', 256, '#FFC8D840', **fight),
            gauge(1050, dy + 24, 135, 14, p + 'mbar', 256, '#FFFF8060', **fight)]
    return out


waiting = [
    dict(type='image', rect=[250, 30, 740, 740], src='module:title'),
    label(W // 2, 770, 'FINAL FANTASY VII', 11, align='center'),
    label(W // 2, 900, 'Load a save to see your party', 4, DIM, align='center'),
    label(W // 2, 970, bind_text='module_error_message', scale=3, color='#FFFF8080', align='center', need_bind='module_error',
          wrap_width=1100, max_lines=3),
]
party = panel(20, 20, W - 40, 180) + [
    label(50, 36, 'LOCATION', 3, DIM),
    label(50, 80, bind_text='place', scale=7, fit_text=True, text_min_scale=4, wrap_width=700, max_lines=1),
    label(1185, 36, 'GIL', 3, DIM, align='right'),
    dict(type='value', rect=[1185, 80, 0, 0], bind='gil', group=True, text_scale=7, color=TEXT, align='right'),
    label(50, 156, 'TIME', 3, DIM),
    label(140, 156, bind_text='time', scale=3),
    label(1185, 156, 'IN BATTLE', 3, LOW, align='right', need_bind='battle'),
]
for i in range(3):
    party += card(i, 220 + i * 284)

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
out = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'dualscreen', 'manifest.json')
with open(out, 'w', encoding='utf-8') as f:
    json.dump(manifest, f, indent=1, ensure_ascii=False)
    f.write('\n')
