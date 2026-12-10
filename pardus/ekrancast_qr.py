# -*- coding: utf-8 -*-
"""
EkranCast karekod ureticisi (Python). pardus/qr.js ile birebir ayni algoritma: bayt kipi, hata duzeltme M,
surum 1-6 (en cok 106 bayt), ayni maske secimi. Ciktisi tools/qr-vektor-uret.js vektorleriyle sinanir.

Kullanim: encode(metin[, maske]) -> {"size": n, "version": v, "modules": [[bool]]}
Yalnizca python3 standart kutuphanesi (3.7 uyumlu).
"""

# Surum basina (M seviyesi): blok basina hata duzeltme, blok sayisi, blok basina veri, hizalama konumlari.
VERSIONS = [
    None,
    {"ec": 10, "blocks": 1, "data": 16, "align": []},
    {"ec": 16, "blocks": 1, "data": 28, "align": [6, 18]},
    {"ec": 26, "blocks": 1, "data": 44, "align": [6, 22]},
    {"ec": 18, "blocks": 2, "data": 32, "align": [6, 26]},
    {"ec": 24, "blocks": 2, "data": 43, "align": [6, 30]},
    {"ec": 16, "blocks": 4, "data": 27, "align": [6, 34]},
]

# GF(256), indirgeyici x^8 + x^4 + x^3 + x^2 + 1
EXP = [0] * 512
LOG = [0] * 256
_x = 1
for _i in range(255):
    EXP[_i] = _x
    LOG[_x] = _i
    _x <<= 1
    if _x & 0x100:
        _x ^= 0x11D
for _j in range(255, 512):
    EXP[_j] = EXP[_j - 255]


def _gmul(a, b):
    if a == 0 or b == 0:
        return 0
    return EXP[LOG[a] + LOG[b]]


def _generator(n):
    g = [1]
    for i in range(n):
        nxt = [0] * (len(g) + 1)
        for j in range(len(g)):
            nxt[j] ^= g[j]
            nxt[j + 1] ^= _gmul(g[j], EXP[i])
        g = nxt
    return g[1:]


def _rs_remainder(data, n):
    gen = _generator(n)
    rem = [0] * n
    for d in data:
        factor = d ^ rem[0]
        rem = rem[1:] + [0]
        for k in range(n):
            rem[k] ^= _gmul(gen[k], factor)
    return rem


def _codewords(data_bytes, v):
    info = VERSIONS[v]
    capacity = info["data"] * info["blocks"]
    bits = []

    def put(value, length):
        for i in range(length - 1, -1, -1):
            bits.append((value >> i) & 1)

    put(4, 4)  # bayt kipi
    put(len(data_bytes), 8)
    for b in data_bytes:
        put(b, 8)
    room = capacity * 8
    t = 0
    while t < 4 and len(bits) < room:
        bits.append(0)
        t += 1
    while len(bits) % 8:
        bits.append(0)
    data = []
    for b in range(0, len(bits), 8):
        x = 0
        for k in range(8):
            x = (x << 1) | bits[b + k]
        data.append(x)
    p = 0
    while len(data) < capacity:
        data.append(0x11 if p % 2 else 0xEC)
        p += 1

    blocks = []
    ecs = []
    for bi in range(info["blocks"]):
        blk = data[bi * info["data"]:(bi + 1) * info["data"]]
        blocks.append(blk)
        ecs.append(_rs_remainder(blk, info["ec"]))
    out = []
    for c in range(info["data"]):
        for q in range(info["blocks"]):
            out.append(blocks[q][c])
    for e in range(info["ec"]):
        for r in range(info["blocks"]):
            out.append(ecs[r][e])
    return out


def _mask_bit(mask, r, c):
    if mask == 0:
        return (r + c) % 2 == 0
    if mask == 1:
        return r % 2 == 0
    if mask == 2:
        return c % 3 == 0
    if mask == 3:
        return (r + c) % 3 == 0
    if mask == 4:
        return (r // 2 + c // 3) % 2 == 0
    if mask == 5:
        return (r * c) % 2 + (r * c) % 3 == 0
    if mask == 6:
        return ((r * c) % 2 + (r * c) % 3) % 2 == 0
    return ((r + c) % 2 + (r * c) % 3) % 2 == 0


def _format_bits(mask):
    data = (0 << 3) | mask  # M seviyesi = 00
    rem = data
    for _ in range(10):
        rem = (rem << 1) ^ ((rem >> 9) * 0x537)
    return ((data << 10) | rem) ^ 0x5412


def _build(v, cw, mask):
    size = 17 + 4 * v
    m = [[False] * size for _ in range(size)]
    fn = [[False] * size for _ in range(size)]

    def setm(x, y, dark):
        m[y][x] = dark
        fn[y][x] = True

    for i in range(size):
        setm(6, i, i % 2 == 0)
        setm(i, 6, i % 2 == 0)

    def finder(cx, cy):
        for dy in range(-4, 5):
            for dx in range(-4, 5):
                xx = cx + dx
                yy = cy + dy
                if xx < 0 or yy < 0 or xx >= size or yy >= size:
                    continue
                d = max(abs(dx), abs(dy))
                setm(xx, yy, d != 2 and d != 4)

    finder(3, 3)
    finder(size - 4, 3)
    finder(3, size - 4)
    al = VERSIONS[v]["align"]
    for a in range(len(al)):
        for b in range(len(al)):
            if (a == 0 and b == 0) or (a == 0 and b == len(al) - 1) or (a == len(al) - 1 and b == 0):
                continue
            for ay in range(-2, 3):
                for ax in range(-2, 3):
                    setm(al[a] + ax, al[b] + ay, max(abs(ax), abs(ay)) != 1)

    def draw_format(bits):
        def bit(k):
            return ((bits >> k) & 1) == 1

        for k in range(0, 6):
            setm(8, k, bit(k))
        setm(8, 7, bit(6))
        setm(8, 8, bit(7))
        setm(7, 8, bit(8))
        for k in range(9, 15):
            setm(14 - k, 8, bit(k))
        for k in range(0, 8):
            setm(size - 1 - k, 8, bit(k))
        for k in range(8, 15):
            setm(8, size - 15 + k, bit(k))
        setm(8, size - 8, True)  # karanlik modul

    draw_format(0)

    total = len(cw) * 8
    idx = 0
    right = size - 1
    while right >= 1:
        if right == 6:
            right = 5
        for vert in range(size):
            for j in range(2):
                xx = right - j
                upward = ((right + 1) & 2) == 0
                yy = size - 1 - vert if upward else vert
                if fn[yy][xx]:
                    continue
                dark = False
                if idx < total:
                    dark = ((cw[idx >> 3] >> (7 - (idx & 7))) & 1) == 1
                idx += 1
                m[yy][xx] = dark != _mask_bit(mask, yy, xx)
        right -= 2
    draw_format(_format_bits(mask))
    return m


def _penalty(m):
    size = len(m)
    score = 0
    for pas in range(2):
        for r in range(size):
            run = 1
            for c in range(1, size + 1):
                cur = (m[c][r] if pas else m[r][c]) if c < size else None
                prev = m[c - 1][r] if pas else m[r][c - 1]
                if cur is not None and cur == prev:
                    run += 1
                else:
                    if run >= 5:
                        score += run - 2
                    run = 1
    for r in range(size - 1):
        for c in range(size - 1):
            v = m[r][c]
            if v == m[r][c + 1] and v == m[r + 1][c] and v == m[r + 1][c + 1]:
                score += 3
    pat1 = [True, False, True, True, True, False, True, False, False, False, False]
    pat2 = [False, False, False, False, True, False, True, True, True, False, True]
    for r in range(size):
        c = 0
        while c + 11 <= size:
            h1 = h2 = v1 = v2 = True
            for k in range(11):
                if m[r][c + k] != pat1[k]:
                    h1 = False
                if m[r][c + k] != pat2[k]:
                    h2 = False
                if m[c + k][r] != pat1[k]:
                    v1 = False
                if m[c + k][r] != pat2[k]:
                    v2 = False
            score += 40 * (int(h1) + int(h2) + int(v1) + int(v2))
            c += 1
    dark = sum(1 for row in m for x in row if x)
    pct = (dark * 100.0) / (size * size)
    score += int(abs(pct - 50) // 5) * 10
    return score


def encode(text, forced_mask=None):
    data_bytes = text.encode("utf-8") if isinstance(text, str) else bytes(text)
    v = 1
    while v <= 6 and VERSIONS[v]["data"] * VERSIONS[v]["blocks"] - 2 < len(data_bytes):
        v += 1
    if v > 6:
        raise ValueError("Karekod metni cok uzun: %d bayt" % len(data_bytes))
    cw = _codewords(data_bytes, v)
    best = None
    best_score = None
    for mask in range(8):
        if forced_mask is not None and mask != forced_mask:
            continue
        m = _build(v, cw, mask)
        s = 0 if forced_mask is not None else _penalty(m)
        if best_score is None or s < best_score:
            best_score = s
            best = m
    return {"size": len(best), "version": v, "modules": best}


def vektorleri_sina(yol):
    """tools/qr-vektor-uret.js ciktisiyla karsilastirir. (gecen, toplam, ilk hata) doner."""
    import base64
    gecen = toplam = 0
    ilk = None
    with open(yol, encoding="utf-8") as f:
        for satir in f:
            satir = satir.strip()
            if not satir:
                continue
            b64, surum, maske, matris = satir.split("\t")
            metin = base64.b64decode(b64).decode("utf-8")
            maske = int(maske)
            r = encode(metin, None if maske < 0 else maske)
            bizim = "/".join("".join("1" if x else "0" for x in row) for row in r["modules"])
            toplam += 1
            if bizim == matris and str(r["version"]) == surum:
                gecen += 1
            elif ilk is None:
                ilk = "%r maske %d" % (metin, maske)
    return gecen, toplam, ilk
