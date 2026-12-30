package com.nvidia.rtxremix.gtnh.terrain;

import com.nvidia.rtxremix.core.GtnhModLightCatalog.Kind;
import com.nvidia.rtxremix.gtnh.terrain.GtnhModTileLights.TileInspector;
import net.minecraft.tileentity.TileEntity;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GtnhModTileLightsTest {
    @Test
    void burningRailcraftStructureUsesOneLightEvenWhenEveryPartReportsBurning() {
        for (Kind kind : new Kind[] { Kind.RAILCRAFT_COKE_OVEN, Kind.RAILCRAFT_BLAST_FURNACE }) {
            var inspector = new TileInspector(kind, OvenPart.class);
            int lights = 0;
            for (int i = 0; i < 26; i++) {
                var part = new OvenPart(i == 13, true);
                if (inspector.evaluate(part, 0) != null) lights++;
            }
            assertEquals(1, lights, kind.name());
            assertNotNull(inspector.evaluate(new OvenPart(true, true), 0));
            assertNull(inspector.evaluate(new OvenPart(true, false), 0));
            assertNull(new TileInspector(kind, UnknownPart.class).evaluate(new UnknownPart(), 0));
        }
    }

    @Test
    void advancedAlchemyFurnaceMatchesItsRendererHeatThreshold() {
        var inspector = new TileInspector(Kind.TC_ALCHEMY_FURNACE, AdvancedFurnace.class);
        var tile = new AdvancedFurnace();
        tile.heat = 100;
        assertNull(inspector.evaluate(tile, 0));
        tile.heat++;
        assertNotNull(inspector.evaluate(tile, 0));
        tile.heat = 0;
        assertNull(inspector.evaluate(tile, 0));
    }

    @Test
    void ordinaryAlchemyFurnaceStillUsesBurnTimeAndMissingStateIsDark() {
        var inspector = new TileInspector(Kind.TC_ALCHEMY_FURNACE, OrdinaryFurnace.class);
        var tile = new OrdinaryFurnace();
        tile.heat = 200;
        assertNull(inspector.evaluate(tile, 0));
        tile.furnaceBurnTime = 1;
        assertNotNull(inspector.evaluate(tile, 0));
        assertNull(new TileInspector(Kind.TC_ALCHEMY_FURNACE, Part.class).evaluate(new Part(), 0));
    }

    static class Part extends TileEntity {
        @Override public int getBlockMetadata() { return 0; }
    }

    static class UnknownPart extends Part {
        public boolean isBurning() { return true; }
    }

    static final class OvenPart extends Part {
        final boolean master, burning;
        OvenPart(boolean master, boolean burning) { this.master = master; this.burning = burning; }
        public boolean isMaster() { return master; }
        public boolean isBurning() { return burning; }
    }

    static class AdvancedFurnace extends Part {
        int heat;
    }

    static final class OrdinaryFurnace extends AdvancedFurnace {
        int furnaceBurnTime;
    }
}
