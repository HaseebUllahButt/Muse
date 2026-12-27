#!/usr/bin/env python3
"""Write the list of Muse code that Android compiles while it installs an update.

Without it, Android 12 and newer run a new version uncompiled until the phone charges overnight.
Usage: speed-list.py classes.dex base.dm. The format is ART profile 015, used from Android 12.
"""
import struct
import sys
import zipfile
import zlib

PACKAGES = ('Ldev/player/', 'Lokhttp3/', 'Lokio/')
dex = open(sys.argv[1], 'rb').read()


def u16(o): return struct.unpack_from('<H', dex, o)[0]
def u32(o): return struct.unpack_from('<I', dex, o)[0]


def leb(o):
    value = shift = 0
    while True:
        b = dex[o]
        o += 1
        value |= (b & 127) << shift
        shift += 7
        if b < 128:
            return value, o


if dex[:4] != b'dex\n':
    sys.exit('Not a dex file')
strings, (type_count, types) = u32(60), struct.unpack_from('<II', dex, 64)
method_count, (class_count, classes) = u32(88), struct.unpack_from('<II', dex, 96)


def type_name(i):
    _, o = leb(u32(strings + 4 * u32(types + 4 * i)))
    return dex[o:dex.index(b'\0', o)].decode('utf-8', 'replace')


type_ids, methods = [], []
for i in range(class_count):
    item = classes + 32 * i
    if not type_name(u32(item)).startswith(PACKAGES):
        continue
    type_ids.append(u32(item))
    o = u32(item + 24)
    if not o:
        continue
    counts = []
    for _ in range(4):
        n, o = leb(o)
        counts.append(n)
    for _ in range(counts[0] + counts[1]):
        _, o = leb(o)
        _, o = leb(o)
    for n in counts[2:]:
        index = 0
        for _ in range(n):
            step, o = leb(o)
            _, o = leb(o)
            code, o = leb(o)
            index += step
            if code:
                methods.append(index)
type_ids.sort()
methods.sort()


def steps(values, tail=b''):
    last, out = 0, bytearray()
    for v in values:
        out += struct.pack('<H', v - last) + tail
        last = v
    return bytes(out)


name = b'base.apk'
files = struct.pack('<HIIIH', 1, zlib.crc32(dex), type_count, method_count, len(name)) + name
class_part = struct.pack('<HH', 0, len(type_ids)) + steps(type_ids)
# Every method is hot, used at start (first half of the bits) and used later (second half).
bits = bytearray((2 * method_count + 7) // 8)
for m in methods:
    for b in (m, m + method_count):
        bits[b // 8] |= 1 << b % 8
body = struct.pack('<H', 1 | 2 | 4) + bytes(bits) + steps(methods, b'\0\0')
method_part = struct.pack('<HI', 0, len(body)) + body

parts = [(0, files, 0)]
for kind, raw in ((2, class_part), (3, method_part)):
    parts.append((kind, zlib.compress(raw, 9), len(raw)))
offset = 12 + 16 * len(parts)
head, data = b'pro\x00015\0' + struct.pack('<I', len(parts)), b''
for kind, part, size in parts:
    head += struct.pack('<IIII', kind, offset + len(data), len(part), size)
    data += part
with zipfile.ZipFile(sys.argv[2], 'w', zipfile.ZIP_STORED) as z:
    z.writestr(zipfile.ZipInfo('primary.prof', (2020, 1, 1, 0, 0, 0)), head + data)
print(f'speed list: {len(type_ids)} classes, {len(methods)} methods, {len(head + data)} bytes')
