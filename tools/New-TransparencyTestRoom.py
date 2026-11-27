"""Generate the GTNH 1.7.10 Schematica transparency test room."""

import argparse
import gzip
from pathlib import Path
import struct


WIDTH, HEIGHT, LENGTH = 52, 8, 30
BLOCKS = {
    "air": (0, "minecraft:air"),
    "water": (9, "minecraft:water"),
    "glass": (20, "minecraft:glass"),
    "metal": (42, "minecraft:iron_block"),
    "wall": (49, "minecraft:obsidian"),
    "ice": (79, "minecraft:ice"),
    "lamp": (89, "minecraft:glowstone"),
    "stained": (95, "minecraft:stained_glass"),
    "pane": (102, "minecraft:glass_pane"),
    "floor": (155, "minecraft:quartz_block"),
    "stained_pane": (160, "minecraft:stained_glass_pane"),
    # These are local schematic IDs. The reader resolves them by registry name.
    "reinforced": (240, "gregtech:gt.blockglass1"),
    "borosilicate": (241, "bartworks:BW_TieredGlass"),
    "tank": (242, "ae2fc:certus_quartz_tank"),
}


def build_room():
    blocks = bytearray(WIDTH * HEIGHT * LENGTH)
    metadata = bytearray(len(blocks))

    def place(x, y, z, material, meta=0):
        if not (0 <= x < WIDTH and 0 <= y < HEIGHT and 0 <= z < LENGTH and 0 <= meta < 16):
            raise ValueError((x, y, z, material, meta))
        index = (y * LENGTH + z) * WIDTH + x
        blocks[index] = BLOCKS[material][0]
        metadata[index] = meta

    def fill(x, y, z, width, height, length, material, meta=0):
        for row in range(z, z + length):
            for level in range(y, y + height):
                for column in range(x, x + width):
                    place(column, level, row, material, meta)

    fill(0, 0, 0, WIDTH, 1, LENGTH, "floor")
    fill(0, 1, 0, WIDTH, 3, 1, "wall")
    fill(0, 1, LENGTH - 1, WIDTH, 3, 1, "wall")
    fill(0, 1, 1, 1, 3, LENGTH - 2, "wall")
    fill(WIDTH - 1, 1, 1, 1, 3, LENGTH - 2, "wall")
    fill(24, 1, 0, 4, 3, 1, "air")

    # Freestanding reference samples with the same background for both palettes.
    for dye in range(16):
        x = 3 + dye * 3
        fill(x, 1, 5, 1, 2, 1, "stained", dye)
        fill(x, 1, 11, 2, 2, 1, "stained_pane", dye)
    fill(1, 1, 5, 1, 2, 1, "glass")
    fill(1, 1, 11, 1, 2, 1, "pane")
    fill(50, 1, 5, 1, 2, 1, "ice")

    # Look south from z=15. The paired surfaces at x=15 and x=16 cross a chunk edge.
    fill(3, 1, 17, 2, 2, 1, "stained", 14)
    fill(3, 1, 20, 2, 2, 1, "stained", 14)
    fill(8, 1, 17, 2, 2, 1, "stained", 14)
    fill(8, 1, 20, 2, 2, 1, "stained", 11)
    fill(15, 1, 17, 1, 2, 1, "stained", 14)
    fill(16, 1, 17, 1, 2, 1, "stained", 11)
    fill(3, 1, 22, 7, 3, 1, "metal")

    # A roof with three coloured skylights and three sheltered artificial lights.
    fill(15, 6, 21, 11, 1, 8, "wall")
    fill(15, 1, 28, 11, 5, 1, "wall")
    fill(15, 1, 22, 1, 5, 6, "wall")
    fill(25, 1, 22, 1, 5, 6, "wall")
    for x, dye in [(17, 14), (20, 13), (23, 11)]:
        fill(x, 6, 22, 2, 1, 3, "stained", dye)
        fill(x, 2, 26, 1, 2, 1, "stained", dye)
        fill(x, 2, 27, 1, 2, 1, "lamp")

    fill(29, 1, 16, 13, 1, 12, "floor")
    fill(30, 1, 17, 11, 1, 10, "water")
    fill(31, 1, 16, 3, 2, 1, "stained", 9)
    fill(35, 1, 21, 3, 2, 1, "stained", 4)
    fill(38, 1, 27, 2, 2, 1, "glass")
    fill(43, 1, 19, 2, 2, 1, "reinforced")
    fill(46, 1, 19, 2, 2, 1, "borosilicate")
    place(48, 1, 25, "tank")
    return blocks, metadata


def nbt_text(value):
    encoded = value.encode("ascii")
    return struct.pack(">H", len(encoded)) + encoded


def named(tag_type, name, payload):
    return bytes([tag_type]) + nbt_text(name) + payload


def byte_array(name, values):
    return named(7, name, struct.pack(">i", len(values)) + values)


def schematic(blocks, metadata):
    dimensions = {"Width": WIDTH, "Height": HEIGHT, "Length": LENGTH}
    used_ids = set(blocks)
    palette = b"".join(named(2, registry, struct.pack(">H", numeric_id))
                       for numeric_id, registry in BLOCKS.values() if numeric_id in used_ids)
    root = b"".join(named(2, name, struct.pack(">H", size)) for name, size in dimensions.items())
    root += named(8, "Materials", nbt_text("Alpha"))
    root += byte_array("Blocks", blocks) + byte_array("Data", metadata)
    root += named(10, "SchematicaMapping", palette + b"\0")
    for empty_list in ("Entities", "TileEntities"):
        root += named(9, empty_list, struct.pack(">Bi", 10, 0))
    return named(10, "Schematic", root + b"\0")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="Path to the output .schematic file")
    args = parser.parse_args()
    data = gzip.compress(schematic(*build_room()), mtime=0)
    # Prevent accidentally replacing another schematic.
    with args.output.open("xb") as output:
        output.write(data)
    print(f"{args.output} ({WIDTH} × {HEIGHT} × {LENGTH})")


if __name__ == "__main__":
    main()
