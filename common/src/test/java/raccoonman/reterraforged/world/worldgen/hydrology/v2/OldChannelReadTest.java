package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import static org.junit.jupiter.api.Assertions.*;

class OldChannelReadTest {
    @ExtendWith(RiverLine.class)
    @Test void aCrescentCrossesAnIndexBoundaryAndEndsInWetland() {
        var net = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
        var parent = new ChannelNetwork.Stream();
        parent.x = new double[] {8, 116};
        parent.z = new double[] {12, 12};
        parent.water = new double[] {96, 90};
        parent.bed = new double[] {93, 87};
        parent.width = new double[] {8, 8};
        parent.reaches = new int[] {0};
        net.reaches.add(new ChannelNetwork.Reach());
        net.streams.add(parent);
        var loop = new Planform.Relict();
        loop.kind = Planform.OXBOW;
        loop.x = new double[] {20, 42, 82, 102};
        loop.z = new double[] {70, 78, 78, 70};
        loop.width = new double[] {3, 8, 8, 3};
        loop.depth = new double[] {1, 3, 3, 1};
        loop.level = 73;
        net.relicts.add(loop);
        var end = new Planform.Relict();
        end.kind = Planform.WETLAND;
        end.x = new double[] {102, 112};
        end.z = new double[] {70, 62};
        end.width = new double[] {3, 0};
        end.depth = new double[] {1, 1};
        end.level = loop.level;
        net.relicts.add(end);

        var grid = new Lattice(128, 128, 1);
        var empty = new float[grid.size];
        var state = new ErosionState(grid, empty, new byte[grid.size], empty, empty, 40);
        var read = new ReadParameters();
        read.c4Hydraulics = true;
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 1, 128, 128, 40, read);
        byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
        var plain = ChannelVectors.build(net, state, read, 0, 0);
        var marked = new ReadParameters();
        marked.riverTable = true;
        var v = ChannelVectors.build(net, state, marked, 0, 0);
        assertTrue(indexed(plain, 64, 96));
        assertFalse(indexed(v, 64, 96));
        assertTrue(indexed(v, 64, 63));
        var form = new StoredForm(header, new StoredForm.Tile[] {tile}, v);
        var finalForm = form.withRiverTable(RiverTable.neutral(v, 1));
        var base = new TerraceDrainage.BlockBase(0, 0, (x, z) -> 180);
        assertEquals(0, DrainageFootprint.select(form, finalForm, base).vectorFrames());
        // Identical cell lists alone cannot establish that the two readers use the same reach.
        var other = ChannelVectors.of(v.start, v.x, v.z, v.water, v.depth, v.width, v.order, v.receiving, v.end,
            v.kind, v.parent, v.age, v.lakeLevel, v.lakeNodes, v.indexOriginX, v.indexOriginZ,
            v.cellsX, v.cellsZ, v.cellStart, v.cellSegment);
        var historical = new StoredForm(header, form.tiles, other);
        assertTrue(DrainageFootprint.select(historical, finalForm, base).vectorFrames() > 0);
        try (var reader = new FluvialReader(finalForm); var reference = new FluvialReader(form);
             var legacy = new FluvialReader(new StoredForm(header, form.tiles, plain))) {
            var out = new BlockSample();
            for (int x : new int[] {63, 64}) {
                reader.sample(x, 78, 120, out);
                assertEquals(BlockSample.OXBOW, out.landform);
                assertEquals(73, out.water);
                assertEquals(70, out.bed);
                assertEquals(0, out.columnClass);
                assertEquals(0, RiverCurrent.at(reader, x, 78, out));
                reader.sample(x, 74, 74, out);
                assertEquals(74, out.height);
                assertEquals(0, out.columnClass);
                reader.sample(x, 63, 180, out);
                assertTrue(out.height < 180);
                double cut = out.height;
                reference.sample(x, 63, 180, out);
                assertEquals(cut, out.height);
                legacy.sample(x, 63, 180, out);
                assertTrue(out.height < cut);
                reference.sample(x, 96, 180, out);
                assertEquals(180, out.height);
                legacy.sample(x, 96, 180, out);
                assertTrue(out.height < 180);
                reader.sample(x, 62, 180, out);
                assertEquals(180, out.height);
            }
            reader.sample(112, 62, 120, out);
            assertEquals(BlockSample.WETLAND, out.landform);
            assertEquals(73, out.water);
            assertEquals(72, out.bed);
            assertEquals(0, out.columnClass);
            assertEquals(0, RiverCurrent.at(reader, 112, 62, out));
        }
    }

    private static boolean indexed(ChannelVectors v, int x, int z) {
        int c = ColumnComposer.channelCell(v, x, z);
        if (c < 0) return false;
        for (int i = v.cellStart[c]; i < v.cellStart[c + 1]; i++) if (v.cellSegment[i] == v.start[1] + 1) return true;
        return false;
    }
}
