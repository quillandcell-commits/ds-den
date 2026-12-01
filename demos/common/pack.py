#!/usr/bin/env python3
# Packs ARM9/ARM7 binaries + an icon into a homebrew .nds file. Original code, (c) 2026 Quill and Cell LLC, GPLv3.
# Usage: pack.py arm9.bin arm7.bin icon.png "Short title" GAMECODE "Banner line 1" "Banner line 2" out.nds
import struct, sys
from PIL import Image

def crc16(data, crc=0xFFFF):
    for b in data:
        crc ^= b
        for _ in range(8):
            crc = (crc >> 1) ^ 0xA001 if crc & 1 else crc >> 1
    return crc & 0xFFFF

def align(b, n):
    return b + b"\0" * ((-len(b)) % n)

def make_banner(icon_path, line1, line2):
    img = Image.open(icon_path).convert("RGBA").resize((32, 32), Image.LANCZOS)
    rgb = Image.new("RGB", (32, 32), (0, 0, 0))
    rgb.paste(img, mask=img.split()[3])
    q = rgb.quantize(colors=15, method=Image.MEDIANCUT)
    pal = q.getpalette()[:45]
    alpha = img.split()[3].load()
    idx = q.load()
    pixels = [[0 if alpha[x, y] < 128 else idx[x, y] + 1 for x in range(32)] for y in range(32)]
    bitmap = bytearray()
    for ty in range(4):
        for tx in range(4):
            for y in range(8):
                for x in range(0, 8, 2):
                    a = pixels[ty * 8 + y][tx * 8 + x]
                    b = pixels[ty * 8 + y][tx * 8 + x + 1]
                    bitmap.append(a | (b << 4))
    palette = bytearray(struct.pack("<H", 0))
    for i in range(15):
        r, g, b = pal[i * 3: i * 3 + 3] if i * 3 + 2 < len(pal) else (0, 0, 0)
        palette += struct.pack("<H", (r >> 3) | ((g >> 3) << 5) | ((b >> 3) << 10))
    title = (line1 + "\n" + line2).encode("utf-16-le")
    title = title[:0xFE].ljust(0x100, b"\0")
    banner = bytearray(0x840)
    struct.pack_into("<H", banner, 0, 1)
    banner[0x20:0x220] = bitmap
    banner[0x220:0x240] = palette
    for i in range(6):
        banner[0x240 + i * 0x100: 0x340 + i * 0x100] = title
    struct.pack_into("<H", banner, 2, crc16(banner[0x20:0x840]))
    return bytes(banner)

def main():
    arm9, arm7, icon, short, code, l1, l2, out = sys.argv[1:9]
    a9 = align(open(arm9, "rb").read(), 0x200)
    a7 = align(open(arm7, "rb").read(), 0x200)
    banner = make_banner(icon, l1, l2)
    a9off = 0x8000                       # past the secure area
    a7off = a9off + len(a9)
    boff = align(b"\0" * (a7off + len(a7)), 0x200).__len__()
    total = boff + len(banner)
    size = 0x20000
    while size < total:
        size *= 2
    rom = bytearray(size)                 # power-of-two size, like a real cart
    hdr = bytearray(0x200)
    hdr[0:12] = short.upper().encode("ascii")[:12].ljust(12, b"\0")
    hdr[0x0C:0x10] = code.encode("ascii")
    hdr[0x10:0x12] = b"QC"                # maker code
    cap = 0
    while (0x20000 << cap) < len(rom):
        cap += 1
    hdr[0x14] = cap
    struct.pack_into("<IIII", hdr, 0x20, a9off, 0x02000000, 0x02000000, len(a9))
    struct.pack_into("<IIII", hdr, 0x30, a7off, 0x03800000, 0x03800000, len(a7))
    struct.pack_into("<I", hdr, 0x60, 0x00586000)
    struct.pack_into("<I", hdr, 0x64, 0x001808F8)
    struct.pack_into("<I", hdr, 0x68, boff)
    struct.pack_into("<H", hdr, 0x6E, 0x051E)
    struct.pack_into("<I", hdr, 0x80, len(rom))
    struct.pack_into("<I", hdr, 0x84, 0x4000)
    struct.pack_into("<H", hdr, 0x15E, crc16(hdr[0:0x15E]))
    rom[0:0x200] = hdr
    rom[a9off:a9off + len(a9)] = a9
    rom[a7off:a7off + len(a7)] = a7
    rom[boff:boff + len(banner)] = banner
    open(out, "wb").write(rom)
    print(f"{out}: {len(rom)} bytes, arm9 {len(a9)}, arm7 {len(a7)}")

main()
