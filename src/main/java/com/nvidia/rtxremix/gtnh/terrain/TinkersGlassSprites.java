package com.nvidia.rtxremix.gtnh.terrain;

import net.minecraft.block.Block;
import net.minecraft.util.IIcon;

import java.lang.reflect.Field;
import java.util.List;

/** The pinned TConstruct renderers choose sprites from the dye's own table, including the pane caps. */
final class TinkersGlassSprites {
    private static final String CUBE = "tconstruct.smeltery.blocks.GlassBlockConnectedMeta";
    private static final String PANE = "tconstruct.smeltery.blocks.GlassPaneConnectedMeta";
    private static final ClassValue<Fields> SPRITES = new ClassValue<>() {
        @Override protected Fields computeValue(Class<?> block) {
            try {
                if (block.getName().equals(CUBE)) return new Fields(block.getField("icons"), null, null);
                if (!isPane(block)) return null;
                return new Fields(declared(block, "icons"), declared(block, "topIcons"), declared(block, "bottomIcons"));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                return null;
            }
        }
    };

    private TinkersGlassSprites() {}

    static boolean isPane(Block block) { return block != null && isPane(block.getClass()); }

    private static boolean isPane(Class<?> block) { return block.getName().equals(PANE); }

    static void append(Block block, int meta, List<IIcon> sprites) {
        try {
            var fields = SPRITES.get(block.getClass());
            if (fields == null || !(fields.connected().get(block) instanceof IIcon[][] table)
                    || meta < 0 || meta >= table.length || table[meta] == null) return;
            for (var icon : table[meta]) if (icon != null) sprites.add(icon);
            if (fields.top() == null) return;
            appendCap(fields.top(), block, meta, sprites);
            appendCap(fields.bottom(), block, meta, sprites);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // Capture validates each quad. Unattested sprites stay on the host path.
        }
    }

    private static void appendCap(Field field, Block block, int meta, List<IIcon> sprites)
            throws IllegalAccessException {
        if (field.get(block) instanceof IIcon[] table && meta < table.length && table[meta] != null) {
            sprites.add(table[meta]);
        }
    }

    private static Field declared(Class<?> type, String name) throws ReflectiveOperationException {
        var field = type.getDeclaredField(name);
        if (!field.trySetAccessible()) throw new IllegalAccessException(name);
        return field;
    }

    private record Fields(Field connected, Field top, Field bottom) {}
}
