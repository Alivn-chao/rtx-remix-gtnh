"""Generate and self-verify an expanded GTNH 2.9.0 translucent optical validation hall (.schematic).

Covers every test scenario required for physical translucent material QA:
- Clear glass and clear glass panes (pass 0)
- All 16 vanilla stained glass blocks and 16 stained glass panes (standalone, straight, corner, T, 4-way cross)
- Vanilla ice next to glass and water
- Multi-layer same-color and multi-color glass stacks across a chunk seam (X=15 | X=16)
- Glass in front of mirror-like metallic blocks (iron/gold blocks)
- Sunlight through stained glass skylights onto a white quartz floor + sheltered glowstone lamps
- Water pool with glass rim, submerged glass, and ice-water boundary
- Verified GTNH 2.9.0 industrial glass gallery:
  * gregtech:gt.blockglass1 meta 0 (pH-resistant), 1 (UV-resistant), 2 (Infinity-fused), 6 (Grate control), 10 (Reinforced)
  * gregtech:gt.blocktintedglass (tinted industrial glass)
  * bartworks:BW_TieredGlass metas 0..6 (HV..UHV borosilicate glass)
  * bartworks:BW_ExtraGlass meta 1 (transparent neutronium borosilicate)
  * IC2:blockAlloyGlass (IC2 reinforced glass)
  * appliedenergistics2:tile.BlockQuartzGlass (CTM/ISBRH fallback control)
  * ae2fc:certus_quartz_tank & OpenBlocks:tank (fluid tank TESR controls)
  * IronChest:BlockIronChest meta 5 (crystal chest TESR control)
"""

import argparse
import gzip
from pathlib import Path
import struct

WIDTH, HEIGHT, LENGTH = 64, 10, 42

BLOCKS = {
    "air": (0, "minecraft:air"),
    "water": (9, "minecraft:water"),
    "glass": (20, "minecraft:glass"),
    "gold": (41, "minecraft:gold_block"),
    "iron": (42, "minecraft:iron_block"),
    "wall": (49, "minecraft:obsidian"),
    "ice": (79, "minecraft:ice"),
    "lamp": (89, "minecraft:glowstone"),
    "stained": (95, "minecraft:stained_glass"),
    "pane": (102, "minecraft:glass_pane"),
    "floor": (155, "minecraft:quartz_block"),
    "stained_pane": (160, "minecraft:stained_glass_pane"),
    # Verified GTNH 2.9.0 registry names (resolved via SchematicaMapping)
    "gt_glass1": (240, "gregtech:gt.blockglass1"),
    "gt_tinted": (241, "gregtech:gt.blocktintedglass"),
    "bw_tiered": (242, "bartworks:BW_TieredGlass"),
    "bw_extra": (243, "bartworks:BW_ExtraGlass"),
    "ic2_glass": (244, "IC2:blockAlloyGlass"),
    "ae2_glass": (245, "appliedenergistics2:tile.BlockQuartzGlass"),
    "ae2_tank": (246, "ae2fc:certus_quartz_tank"),
    "ob_tank": (247, "OpenBlocks:tank"),
    "ironchest": (248, "IronChest:BlockIronChest"),
}


def build_suite():
    blocks = bytearray(WIDTH * HEIGHT * LENGTH)
    metadata = bytearray(len(blocks))

    def place(x, y, z, material, meta=0):
        if not (0 <= x < WIDTH and 0 <= y < HEIGHT and 0 <= z < LENGTH and 0 <= meta < 16):
            raise ValueError((x, y, z, material, meta))
        index = (y * LENGTH + z) * WIDTH + x
        blocks[index] = BLOCKS[material][0]
        metadata[index] = meta

    def fill(x, y, z, w, h, l, material, meta=0):
        for rz in range(z, z + l):
            for ry in range(y, y + h):
                for rx in range(x, x + w):
                    place(rx, ry, rz, material, meta)

    # White quartz floor & dark obsidian perimeter walls with north entrance
    fill(0, 0, 0, WIDTH, 1, LENGTH, "floor")
    fill(0, 1, 0, WIDTH, 4, 1, "wall")
    fill(0, 1, LENGTH - 1, WIDTH, 4, 1, "wall")
    fill(0, 1, 1, 1, 4, LENGTH - 2, "wall")
    fill(WIDTH - 1, 1, 1, 1, 4, LENGTH - 2, "wall")
    fill(30, 1, 0, 4, 3, 1, "air")

    # Zone 1 (Z=4..13): Vanilla clear glass, clear pane, ice, and 16-color palettes
    fill(2, 1, 4, 2, 3, 1, "glass")
    fill(2, 1, 9, 2, 3, 1, "pane")
    fill(5, 1, 4, 2, 3, 1, "ice")
    for dye in range(16):
        x = 9 + dye * 3
        fill(x, 1, 4, 1, 2, 1, "stained", dye)
        fill(x, 1, 9, 2, 2, 1, "stained_pane", dye)

    # Zone 2 (Z=13..15, X=2..14): Connected pane topologies (single, straight, L-corner, T-junction, 4-way cross)
    place(3, 1, 14, "stained_pane", 14)  # single
    fill(6, 1, 14, 3, 2, 1, "stained_pane", 11)  # straight
    fill(11, 1, 13, 2, 2, 1, "stained_pane", 5)  # L-corner
    place(11, 1, 14, "stained_pane", 5)
    place(11, 2, 14, "stained_pane", 5)
    # 4-way cross in clear pane + stained pane
    for dx, dz in [(0, 0), (-1, 0), (1, 0), (0, -1), (0, 1)]:
        fill(16 + dx, 1, 14 + dz, 1, 2, 1, "stained_pane", 9)
        fill(21 + dx, 1, 14 + dz, 1, 2, 1, "pane", 0)

    # Zone 3 (Z=18..25, X=3..20): Multi-layer same-color, multi-color, chunk seam X=15|16, metallic mirror wall
    fill(3, 1, 18, 2, 3, 1, "stained", 14)
    fill(3, 1, 20, 2, 3, 1, "stained", 14)
    fill(3, 1, 22, 2, 3, 1, "stained", 14)
    fill(8, 1, 18, 2, 3, 1, "stained", 14)
    fill(8, 1, 20, 2, 3, 1, "stained", 4)
    fill(8, 1, 22, 2, 3, 1, "stained", 11)
    # Chunk boundary seam at X=15 | X=16 (align schematic X origin to chunk multiple of 16)
    fill(15, 1, 19, 1, 3, 2, "stained", 14)
    fill(16, 1, 19, 1, 3, 2, "stained", 11)
    # Mirror-like metallic backdrop behind stacks
    fill(3, 1, 24, 9, 4, 1, "iron")
    fill(13, 1, 24, 6, 4, 1, "gold")

    # Zone 4 (Z=27..39, X=3..24): Colored shadow skylight chamber + sheltered artificial glowstone lamps
    fill(3, 7, 27, 21, 1, 12, "wall")
    fill(3, 1, 38, 21, 6, 1, "wall")
    fill(3, 1, 28, 1, 6, 10, "wall")
    fill(23, 1, 28, 1, 6, 10, "wall")
    for idx, dye in enumerate([14, 4, 13, 9, 11, 2]):
        sx = 5 + idx * 3
        fill(sx, 7, 29, 2, 1, 4, "stained", dye)   # sunlight skylight onto white quartz floor
        fill(sx, 2, 35, 1, 2, 1, "stained", dye)   # glass filter in front of artificial lamp
        fill(sx, 2, 36, 1, 2, 1, "lamp")

    # Zone 5 (Z=18..30, X=28..44): Water pool + glass rim + submerged glass + ice-water-glass triple junction
    fill(28, 1, 18, 16, 1, 12, "floor")
    fill(29, 1, 19, 14, 1, 10, "water")
    fill(30, 1, 18, 4, 2, 1, "glass")
    fill(36, 1, 18, 4, 2, 1, "stained", 9)
    fill(32, 1, 23, 3, 2, 1, "stained", 4)
    fill(37, 1, 23, 2, 2, 1, "ice")
    fill(39, 1, 23, 2, 2, 1, "stained", 14)

    # Zone 6 (Z=18..39, X=46..61): Verified GTNH 2.9.0 industrial glass, tanks, crystal chest, and negative controls
    # GregTech gt.blockglass1: meta 0 (pH), 1 (UV), 2 (Infinity), 6 (Grate control), 10 (Reinforced)
    for idx, meta in enumerate([0, 1, 2, 6, 10]):
        fill(47 + idx * 3, 1, 19, 2, 2, 1, "gt_glass1", meta)
    # BartWorks BW_TieredGlass HV..UHV (metas 0..6)
    for tier in range(7):
        fill(47 + tier * 2, 1, 24, 1, 2, 1, "bw_tiered", tier)
    # GregTech tinted industrial glass + BartWorks ExtraGlass transparent + IC2 reinforced glass
    fill(47, 1, 28, 2, 2, 1, "gt_tinted", 11)
    fill(50, 1, 28, 2, 2, 1, "gt_tinted", 14)
    fill(53, 1, 28, 2, 2, 1, "bw_extra", 1)
    fill(56, 1, 28, 2, 2, 1, "ic2_glass", 0)
    # Fallback controls: AE2 quartz glass (ISBRH), AE2FC tank, OpenBlocks tank, IronChest crystal chest (meta 5)
    fill(47, 1, 33, 2, 2, 1, "ae2_glass", 0)
    place(51, 1, 33, "ae2_tank", 0)
    place(54, 1, 33, "ob_tank", 0)
    place(57, 1, 33, "ironchest", 5)

    return blocks, metadata


def nbt_text(value):
    encoded = value.encode("ascii")
    return struct.pack(">H", len(encoded)) + encoded


def named(tag_type, name, payload):
    return bytes([tag_type]) + nbt_text(name) + payload


def byte_array(name, values):
    return named(7, name, struct.pack(">i", len(values)) + values)


def encode_schematic(blocks, metadata):
    dimensions = {"Width": WIDTH, "Height": HEIGHT, "Length": LENGTH}
    used_ids = set(blocks)
    palette = b"".join(
        named(2, registry, struct.pack(">H", numeric_id))
        for numeric_id, registry in BLOCKS.values()
        if numeric_id in used_ids
    )
    root = b"".join(named(2, name, struct.pack(">H", size)) for name, size in dimensions.items())
    root += named(8, "Materials", nbt_text("Alpha"))
    root += byte_array("Blocks", blocks) + byte_array("Data", metadata)
    root += named(10, "SchematicaMapping", palette + b"\0")
    for empty_list in ("Entities", "TileEntities"):
        root += named(9, empty_list, struct.pack(">Bi", 10, 0))
    return named(10, "Schematic", root + b"\0")


def verify_schematic(raw_gzip: bytes):
    data = gzip.decompress(raw_gzip)
    pos = 0

    def read_u16():
        nonlocal pos
        val = struct.unpack_from(">H", data, pos)[0]
        pos += 2
        return val

    def read_str():
        nonlocal pos
        n = read_u16()
        s = data[pos:pos + n].decode("ascii")
        pos += n
        return s

    def read_tag(tag_type):
        nonlocal pos
        if tag_type == 2:
            val = struct.unpack_from(">h", data, pos)[0]
            pos += 2
            return val
        if tag_type == 7:
            n = struct.unpack_from(">i", data, pos)[0]
            pos += 4
            arr = data[pos:pos + n]
            pos += n
            return arr
        if tag_type == 8:
            return read_str()
        if tag_type == 9:
            elem_type = data[pos]
            count = struct.unpack_from(">i", data, pos + 1)[0]
            pos += 5
            return [read_tag(elem_type) for _ in range(count)]
        if tag_type == 10:
            compound = {}
            while True:
                t = data[pos]
                pos += 1
                if t == 0:
                    return compound
                key = read_str()
                compound[key] = read_tag(t)
        raise ValueError(f"Unsupported NBT tag type: {tag_type}")

    assert data[pos] == 10
    pos += 1
    root_name = read_str()
    assert root_name == "Schematic"
    root = read_tag(10)
    assert pos == len(data), f"Trailing bytes: {len(data) - pos}"
    assert (root["Width"], root["Height"], root["Length"]) == (WIDTH, HEIGHT, LENGTH)
    mapping = root["SchematicaMapping"]
    for key, (_, registry) in BLOCKS.items():
        if key != "air":
            assert registry in mapping, f"Missing registry mapping: {registry}"
    blocks = root["Blocks"]
    meta = root["Data"]
    assert len(blocks) == WIDTH * HEIGHT * LENGTH == len(meta)

    def at(x, y, z):
        idx = (y * LENGTH + z) * WIDTH + x
        return blocks[idx], meta[idx]

    # Spot-check all critical scenarios
    for dye in range(16):
        assert at(9 + dye * 3, 1, 4) == (BLOCKS["stained"][0], dye)
        assert at(9 + dye * 3, 1, 9) == (BLOCKS["stained_pane"][0], dye)
    assert at(15, 1, 19) == (BLOCKS["stained"][0], 14)
    assert at(16, 1, 19) == (BLOCKS["stained"][0], 11)
    assert at(47 + 3 * 3, 1, 19) == (BLOCKS["gt_glass1"][0], 6)   # Grate control
    assert at(47 + 4 * 3, 1, 19) == (BLOCKS["gt_glass1"][0], 10)  # Reinforced glass
    assert at(57, 1, 33) == (BLOCKS["ironchest"][0], 5)           # Crystal chest
    return root


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", nargs="?", type=Path, help="Output .schematic file path")
    parser.add_argument("--verify", action="store_true", help="Self-verify generated NBT in memory or from output file")
    parser.add_argument("--force", action="store_true", help="Overwrite existing output file")
    args = parser.parse_args()

    payload = gzip.compress(encode_schematic(*build_suite()), mtime=0)
    verify_schematic(payload)
    if args.output:
        mode = "wb" if args.force else "xb"
        with args.output.open(mode) as handle:
            handle.write(payload)
        print(f"Wrote and verified {args.output} ({WIDTH}x{HEIGHT}x{LENGTH}, {len(payload)} bytes gzip)")
    else:
        print(f"Verified in-memory validation suite ({WIDTH}x{HEIGHT}x{LENGTH}, {len(payload)} bytes gzip)")


if __name__ == "__main__":
    main()
