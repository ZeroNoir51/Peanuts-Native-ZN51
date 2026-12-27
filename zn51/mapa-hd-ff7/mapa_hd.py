#!/usr/bin/env python3
"""FF7 (Switch, 1.0.3): a clear world map for one screen, as one Peanuts Native mod folder.

    python3 mapa_hd.py --lgp world_us.lgp --map wm0.map --out "FF7 Mapa HD"

Both files come from the player's own copy (romfs/ff7/workingdir/data/wm/); nothing of the game is in this script. It draws the world from wm0.map, the
ground the game walks on, and puts the pictures into a copy of world_us.lgp: radar.tex (the small map), midlmap.tex and midlmap2.tex (the large one, the
second with the lake near Junon) and the marks in map.tex. The .ips makes them opaque: the game draws them at half strength (see LEEME.md).
Needs numpy and Pillow."""
import argparse, os, struct
import numpy as np
from PIL import Image

BUILD = '8CAAD5A4E142D2B8EBC1811B5AF05125594B6839'
LIT, FLAT, WATER = 0, 1, 2
# By kind of ground (the low 5 bits of a triangle's 4th byte), as in zn51/companion-ff7/ff7_module.cpp
GROUNDS = [(112, 186, 78, LIT), (30, 112, 56, LIT), (146, 116, 88, LIT), (16, 44, 96, WATER),
           (74, 150, 222, WATER), (58, 134, 214, WATER), (44, 104, 178, WATER), (74, 124, 66, LIT),
           (236, 208, 130, LIT), (226, 200, 128, LIT), (236, 242, 250, LIT), (150, 180, 110, LIT),
           (186, 160, 124, LIT), (190, 120, 70, FLAT), (190, 120, 70, FLAT), (112, 186, 78, LIT),
           (160, 146, 92, LIT), (238, 222, 160, LIT), (120, 120, 134, FLAT), (190, 104, 64, LIT),
           (150, 126, 100, LIT), (190, 120, 70, FLAT), (120, 180, 230, WATER), (112, 186, 78, LIT),
           (240, 200, 120, LIT), (92, 160, 62, LIT), (16, 44, 96, WATER), (96, 72, 84, LIT),
           (214, 172, 104, LIT), (170, 150, 130, FLAT), (120, 100, 90, LIT), (112, 186, 78, LIT)]
TOWNS = [(129024, 72363), (37956, 88474), (156331, 89293), (201660, 112230), (185549, 120013), (83831, 120695), (110319, 124382), (140902, 124791), (92433, 136124), (239206, 137489), (169847, 146364), (120422, 154146), (203298, 169574), (87245, 170257), (169984, 182272), (220092, 201660)]
WORLD_W, WORLD_H, BLOCK = 9 * 32768, 7 * 32768, 0xB800
HEADER = 0xEC  # of a TEX; then the palette (BGRA), then the texels


def unpack(s):
    out, ring, w, i = bytearray(), bytearray(4096), 0xFEE, 0
    while i < len(s):
        flags = s[i]
        i += 1
        for bit in range(8):
            if i >= len(s):
                break
            if flags >> bit & 1:
                run, i = s[i:i + 1], i + 1
                out += run
                ring[w] = run[0]
                w = (w + 1) & 4095
            elif i + 1 < len(s):
                a, n = s[i] | (s[i + 1] & 0xF0) << 4, (s[i + 1] & 15) + 3
                i += 2
                for k in range(n):
                    c = ring[(a + k) & 4095]
                    out.append(c)
                    ring[w] = c
                    w = (w + 1) & 4095
            else:
                return bytes(out)
    return bytes(out)


def pieces(world, lake):
    """Per piece: its place, triangles (corner 0..2, ground) and corners (east, height, south, 0) with their normals."""
    for b in range(63):
        base = (64 if lake and b == 41 else b) * BLOCK
        for p in range(16):
            at = base + struct.unpack_from('<I', world, base + p * 4)[0]
            d = unpack(world[at + 4:at + 4 + struct.unpack_from('<I', world, at)[0]])
            nt, nv = struct.unpack_from('<HH', d)
            tri = np.frombuffer(d, np.uint8, nt * 12, 4).reshape(nt, 12)[:, :4]
            v = np.frombuffer(d, '<i2', nv * 8, 4 + nt * 12).reshape(2, nv, 4).astype(float)
            yield b % 9 * 32768 + p % 4 * 8192, b // 9 * 32768 + p // 4 * 8192, tri, v[0], v[1]


def draw(world, w, h, ring, dot, lake=False):
    W, H = w * 2, h * 2  # drawn at twice the size
    px = np.empty((H, W, 3))
    px[:] = GROUNDS[3][:3]
    water = np.ones((H, W), bool)
    for ox, oy, tri, v, n in pieces(world, lake):
        X, Y = (ox + v[:, 0]) * W / WORLD_W, (oy + v[:, 2]) * H / WORLD_H
        light = np.clip((n[:, 2] - n[:, 0]) / 4096, -1, 1)  # from the north-west
        for a, b, c, kind in tri.tolist():
            x, y = (X[a], X[b], X[c]), (Y[a], Y[b], Y[c])
            area = (x[1] - x[0]) * (y[2] - y[0]) - (x[2] - x[0]) * (y[1] - y[0])
            if abs(area) < 1e-9:
                continue
            x0, x1 = max(0, int(min(x) - .5)), min(W - 1, int(max(x) + .5))
            y0, y1 = max(0, int(min(y) - .5)), min(H - 1, int(max(y) + .5))
            cx, cy = np.arange(x0, x1 + 1) + .5 - x[0], (np.arange(y0, y1 + 1) + .5 - y[0])[:, None]
            w1 = (cx * (y[2] - y[0]) - (x[2] - x[0]) * cy) / area
            w2 = ((x[1] - x[0]) * cy - cx * (y[1] - y[0])) / area
            w0 = 1 - w1 - w2
            on = (w0 >= -1e-6) & (w1 >= -1e-6) & (w2 >= -1e-6)
            if not on.any():
                continue
            r, g, bl, how = GROUNDS[kind & 31]
            lit = 1.0 if how else 1 + .45 * (w0 * light[a] + w1 * light[b] + w2 * light[c])[on][:, None]
            px[y0:y1 + 1, x0:x1 + 1][on] = np.minimum(255, np.array((r, g, bl)) * lit)
            water[y0:y1 + 1, x0:x1 + 1][on] = how == WATER
    near = np.zeros_like(water)  # a dark line along the land's edge
    near[1:] |= water[:-1]
    near[:-1] |= water[1:]
    near[:, 1:] |= water[:, :-1]
    near[:, :-1] |= water[:, 1:]
    px[near & ~water] *= .4
    out = px.reshape(h, 2, w, 2, 3).mean((1, 3))
    yy, xx = np.mgrid[0:h, 0:w] + .5
    for tx, ty in TOWNS:
        far = np.hypot(xx - tx * w / WORLD_W, yy - ty * h / WORLD_H)
        out_a, in_a = np.clip(ring + .5 - far, 0, 1)[..., None], np.clip(dot + .5 - far, 0, 1)[..., None]
        out = out * (1 - out_a) + (np.array((30, 12, 24)) * (1 - in_a) + np.array((255, 236, 70)) * in_a) * out_a
    return Image.fromarray(out.astype(np.uint8))


def page(art, w, h):
    """The art 4 texels in: the game samples the picture from one texel of its own inside the edge, and these are 4 per texel."""
    a, b = np.empty((h, w, 3), np.uint8), np.asarray(art)
    a[:] = GROUNDS[3][:3]
    a[4:4 + b.shape[0], 4:4 + b.shape[1]] = b
    return Image.fromarray(a)


def header(old, w, h, key):
    d = bytearray(old[:HEADER])
    d[0x6C:0xBC] = bytes(0x50)
    # 8 bits per texel, one palette of 256: the same fields 7th Heaven NX writes
    for at, value in ((0x08, key), (0x14, 8), (0x18, 8), (0x1C, 0), (0x20, 8), (0x24, 8), (0x28, 32), (0x30, 1), (0x34, 256), (0x38, 8), (0x3C, w),
                      (0x40, h), (0x44, w), (0x4C, 1), (0x50, 8), (0x58, 256), (0x5C, 256), (0x64, 8), (0x68, 1), (0x9C, 8), (0xA0, 8), (0xA4, 8), (0xA8, 8)):
        struct.pack_into('<I', d, at, value)
    return bytes(d)


def texture(old, img):
    q = img.quantize(256, method=Image.Quantize.MEDIANCUT, dither=Image.Dither.NONE)
    p = (q.getpalette() or [])[:768]
    p += [0] * (768 - len(p))
    return header(old, *img.size, 0) + b''.join(bytes((p[i + 2], p[i + 1], p[i], 255)) for i in range(0, 768, 3)) + q.tobytes()


def marks(old):
    """The party's and the vehicles' marks: 8 x 8 texels at (4, 4) of the first three 16 x 16 cells, white in a dark ring; the game tints them."""
    w, h, n = *struct.unpack_from('<II', old, 0x3C), struct.unpack_from('<I', old, 0x58)[0]
    if (w, h) != (128, 64) or n > 254:
        raise SystemExit('map.tex is not the original')
    pal = np.zeros((256, 4), np.uint8)
    pal[:, 3] = 255
    pal[:n] = np.frombuffer(old, np.uint8, n * 4, HEADER).reshape(n, 4)
    pal[n], pal[n + 1] = (12, 8, 8, 255), (255, 255, 255, 255)
    ix = np.frombuffer(old, np.uint8, w * h, HEADER + n * 4).reshape(h, w).copy()
    for cell, r in ((0, 1.6), (1, 1.0), (2, 2.3)):
        ix[cell * 16:cell * 16 + 16, :16] = 0
        for y in range(8):
            for x in range(8):
                d = ((x - 3.5) ** 2 + (y - 3.5) ** 2) ** .5
                if d <= r + 1:
                    ix[cell * 16 + 4 + y, 4 + x] = n + 1 if d <= r else n
    return header(old, w, h, 1) + pal.tobytes() + ix.tobytes()


def entries(lgp):
    if lgp[2:12] != b'SQUARESOFT':
        raise SystemExit('not an LGP archive')
    for i in range(struct.unpack_from('<I', lgp, 12)[0]):
        at = 16 + 27 * i
        off = struct.unpack_from('<I', lgp, at + 20)[0]
        yield at + 20, lgp[at:at + 20].split(b'\0')[0].decode('latin-1').lower(), off, lgp[off:off + 20], struct.unpack_from('<I', lgp, off + 20)[0]


def replace(lgp, new):
    """The archive with some files' contents changed; every other file, the order and the tables stay."""
    toc = sorted(entries(lgp), key=lambda e: e[2])
    head = bytearray(lgp[:toc[0][2]])
    body, end = bytearray(), 0
    for at, name, off, label, size in toc:
        data = new.get(name, lgp[off + 24:off + 24 + size])
        struct.pack_into('<I', head, at, len(head) + len(body))
        body += label + struct.pack('<I', len(data)) + data
        end = off + 24 + size
    return bytes(head + body) + lgp[end:]


def patch():
    """main 1.0.3, x86 0x75A5D5 (makes the world's 2D objects): the three objects of the map get blend mode 4 (none) instead of 0 (half), and the
    settings go back to 0 before the next object, which is not the map's."""
    code = [0xB9401288, 0x51004100, 0xB9001280, 0x940614F5, 0xB9000017, 0x52800108, 0xB9000408, 0xB9401689,
            0x5101F138, 0xB9000818, 0xB9000C1F, 0xB9000A98, 0x11008300, 0x940614EB, 0xB900001F, 0x14000008]
    out = b'PATCH'
    for at, words in ((0xF76C10, [0x52800096]), (0xF76FC0, code)):  # an NSO's header counts in an IPS: + 0x100
        out += (at + 0x100).to_bytes(3, 'big') + (4 * len(words)).to_bytes(2, 'big') + struct.pack('<%dI' % len(words), *words)
    return out + b'EOF'


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--lgp', required=True)
    ap.add_argument('--map', required=True)
    ap.add_argument('--out', default='FF7 Mapa HD')
    a = ap.parse_args()
    lgp, world = open(a.lgp, 'rb').read(), open(a.map, 'rb').read()
    if len(world) != 69 * BLOCK:
        raise SystemExit('not wm0.map')
    old = {name: lgp[off + 24:off + 24 + size] for _, name, off, _, size in entries(lgp) if name in ('radar.tex', 'midlmap.tex', 'midlmap2.tex', 'map.tex')}
    if len(old) != 4:
        raise SystemExit('not world_us.lgp')
    new = {'midlmap.tex': texture(old['midlmap.tex'], page(draw(world, 856, 664, 9.5, 6.4), 1024, 1024)),
           'midlmap2.tex': texture(old['midlmap2.tex'], page(draw(world, 856, 664, 9.5, 6.4, True), 1024, 1024)),
           'radar.tex': texture(old['radar.tex'], page(draw(world, 1120, 864, 21, 14.5).resize((280, 216), Image.LANCZOS), 512, 256)),
           'map.tex': marks(old['map.tex'])}
    for name, data in (('romfs/ff7/workingdir/data/wm/world_us.lgp', replace(lgp, new)), ('exefs/%s.ips' % BUILD, patch())):
        path = os.path.join(a.out, name)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, 'wb') as f:
            f.write(data)
        print(path, len(data))


if __name__ == '__main__':
    main()
