"""Packs PNG icons into a Windows .res file, which the linker puts into the .exe.
Usage: python3 make_res.py out.res icon256.png icon48.png icon32.png icon16.png"""
import struct, sys

def entry(rtype, rid, data, flags):
    head = struct.pack('<HHHHIHHII', 0xFFFF, rtype, 0xFFFF, rid, 0, flags, 0x0409, 0, 0)
    out = struct.pack('<II', len(data), 8 + len(head)) + head + data
    return out + b'\0' * (-len(out) % 4)

def png_size(data):
    return struct.unpack('>II', data[16:24])

out = entry(0, 0, b'', 0)
pngs = [open(p, 'rb').read() for p in sys.argv[2:]]
group = struct.pack('<HHH', 0, 1, len(pngs))
for i, png in enumerate(pngs, 1):
    w, h = png_size(png)
    out += entry(3, i, png, 0x1010)                                   # RT_ICON
    group += struct.pack('<BBBBHHIH', w % 256, h % 256, 0, 0, 1, 32, len(png), i)
out += entry(14, 1, group, 0x1030)                                    # RT_GROUP_ICON
open(sys.argv[1], 'wb').write(out)
