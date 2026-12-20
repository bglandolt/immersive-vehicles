#!/usr/bin/env python3
"""Writes the small original .rcst test structures in src/test/resources/rcst/.

They were built for this project (no Recurrent Complex or ToroQuest structure is copied) in the
layout Recurrent Complex 1.12 uses: a zip with structure.json and a gzip NBT worldData.nbt holding
blockCollection {width, height, length, mapping, blocks {blocksCompressed}, metadata}, tileEntities
and entities. Block order is ((z * height) + y) * width + x; blocksCompressed packs each mapping
number in data_bitLength bits, most significant bit first.

The output is the same byte for byte on every run (fixed zip and gzip times), so the files can be
regenerated after a change: python3 -I tools/make_rcst_fixtures.py
"""
import gzip
import io
import os
import struct
import zipfile

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "src", "test", "resources", "rcst")

END, BYTE, SHORT, INT, STRING, LIST, COMPOUND, BYTE_ARRAY = 0, 1, 2, 3, 8, 9, 10, 7


def utf(s):
    b = s.encode("utf-8")
    return struct.pack(">H", len(b)) + b


def payload(kind, value):
    if kind == BYTE:
        return struct.pack(">b", value)
    if kind == SHORT:
        return struct.pack(">h", value)
    if kind == INT:
        return struct.pack(">i", value)
    if kind == STRING:
        return utf(value)
    if kind == BYTE_ARRAY:
        return struct.pack(">i", len(value)) + bytes(value)
    if kind == LIST:
        item_kind, items = value
        return struct.pack(">bi", item_kind if items else END, len(items)) + b"".join(payload(item_kind, i) for i in items)
    if kind == COMPOUND:
        return b"".join(struct.pack(">b", k) + utf(n) + payload(k, v) for n, (k, v) in value) + struct.pack(">b", END)
    raise ValueError(kind)


def pack(values, bits):
    out = bytearray((len(values) * bits + 7) // 8)
    pos = 0
    for v in values:
        for k in range(bits - 1, -1, -1):
            if (v >> k) & 1:
                out[pos >> 3] |= 0x80 >> (pos & 7)
            pos += 1
    return bytes(out)


def rcst(path, w, h, l, mapping, cells, tiles=()):
    """cells: {(x, y, z): (mapping name, metadata)}; anything missing is mapping[0]."""
    blocks = [0] * (w * h * l)
    metas = [0] * (w * h * l)
    for (x, y, z), (name, meta) in cells.items():
        i = (z * h + y) * w + x
        blocks[i] = mapping.index(name)
        metas[i] = meta
    bits = (len(mapping) - 1).bit_length()
    world = payload(COMPOUND, [
        ("blockCollection", (COMPOUND, [
            ("width", (INT, w)), ("height", (INT, h)), ("length", (INT, l)),
            ("mapping", (LIST, (STRING, mapping))),
            ("blocks", (COMPOUND, [("blocksCompressed", (COMPOUND, [
                ("data_bytes", (BYTE_ARRAY, pack(blocks, bits))),
                ("data_bitLength", (BYTE, bits)),
                ("data_length", (INT, len(blocks))),
            ]))])),
            ("metadata", (BYTE_ARRAY, [m & 0xFF for m in metas])),
        ])),
        ("tileEntities", (LIST, (COMPOUND, list(tiles)))),
        ("entities", (LIST, (COMPOUND, []))),
    ])
    nbt = struct.pack(">b", COMPOUND) + utf("") + world
    gz = io.BytesIO()
    with gzip.GzipFile(fileobj=gz, mode="wb", mtime=0) as g:
        g.write(nbt)
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        for name, data in (("structure.json", b'{"rotatable":true,"mirrorable":false}'), ("worldData.nbt", gz.getvalue())):
            info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            z.writestr(info, data)


def main():
    os.makedirs(OUT, exist_ok=True)

    # A 3x3 oak deck with a chest in the middle, two fence posts at the front corners and one
    # Recurrent Complex "generic space" marker. 3 wide, 2 high, 3 long.
    cells = {(x, 0, z): ("minecraft:planks", 0) for x in range(3) for z in range(3)}
    cells[(1, 1, 1)] = ("minecraft:chest", 2)
    cells[(0, 1, 0)] = ("minecraft:fence", 0)
    cells[(2, 1, 0)] = ("minecraft:fence", 0)
    cells[(2, 1, 2)] = ("reccomplex:generic_space", 0)
    chest = [
        ("id", (STRING, "minecraft:chest")),
        ("x", (INT, 1)), ("y", (INT, 1)), ("z", (INT, 1)),
        ("Items", (LIST, (COMPOUND, [[
            ("Slot", (BYTE, 0)), ("id", (STRING, "minecraft:stick")), ("Count", (BYTE, 3)), ("Damage", (SHORT, 0)),
        ]]))),
    ]
    rcst(os.path.join(OUT, "deck_chest_3x3.rcst"), 3, 2, 3,
         ["minecraft:air", "minecraft:planks", "minecraft:chest", "minecraft:fence", "reccomplex:generic_space"],
         cells, [chest])

    # A 2x2 raft of spruce planks: one block type, so every mapping number takes zero bits.
    rcst(os.path.join(OUT, "raft_spruce_2x2.rcst"), 2, 1, 2, ["minecraft:planks"],
         {(x, 0, z): ("minecraft:planks", 1) for x in range(2) for z in range(2)})


if __name__ == "__main__":
    main()
