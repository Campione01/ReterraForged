package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.reflect.Field;
import java.util.AbstractList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeShoreRefinement.WetColumn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class CertifiedShorePlacementTest {
    // Test-only probe installed on an idle fixture. Count actual candidate row reads, not elapsed time.
    public static final class RowReads extends AbstractList<WetColumn> implements AutoCloseable {
        private final LakeShoreRefinement shore;
        private final Field field;
        private final List<WetColumn> rows;
        private int reads;

        public RowReads(LakeShoreRefinement shore) throws ReflectiveOperationException {
            this.shore = shore;
            rows = shore.columns();
            field = LakeShoreRefinement.class.getDeclaredField("columns");
            field.setAccessible(true);
            field.set(shore, this);
        }

        @Override public int size() { return rows.size(); }
        @Override public WetColumn get(int index) { reads++; return rows.get(index); }
        @Override public void close() throws IllegalAccessException { field.set(shore, rows); }

        public int take() {
            int result = reads;
            reads = 0;
            return result;
        }
    }

    private static StoredForm form(WetColumn wet) {
        var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 4, 5, 5, 62, new ReadParameters());
        byte[] flags = new byte[25];
        Arrays.fill(flags, (byte) StoredForm.OWNED);
        flags[2] = 0; // (8,0) shares a page and initial hash slot with (8,8), but is not owned.
        var tiles = StoredForm.buildTiles(header, new float[25], new float[25], flags, new short[25], new byte[25]);
        var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0],
            new float[0], new int[0], new int[0], new byte[0], new float[]{100}, new int[]{1}, 0, 0, 1, 1,
            new int[]{0, 0}, new int[0]);
        var facts = AdaptiveFacts.of(new LakeShoreRefinement(List.of(wet)), List.of(), null);
        return new StoredForm(header, tiles, vectors, null, facts);
    }

    @Test
    void unownedRasterNodeDoesNotProbeTheShoreIndex() throws Exception {
        var form = form(new WetColumn(8, 8, 98.5, 98, 100, 0));
        var shore = form.adaptiveFacts().lakeShore();
        try (var reader = new FluvialReader(form); var calls = new RowReads(shore)) {
            var out = new BlockSample();
            assertNull(shore.at(8, 0, 102));
            assertTrue(calls.take() > 0, "a premature query must be observable at the unowned node");
            reader.sample(8, 0, 102, out);
            assertFalse(out.owned);
            assertEquals(0, calls.take(), "ordinary lookup must wait for raster ownership");

            assertNull(shore.at(8, 4));
            int miss = calls.take();
            assertTrue(miss > 0);
            reader.sampleForPlacement(8, 4, 102, out);
            assertTrue(out.owned);
            assertEquals(miss, calls.take(), "a placement miss must not repeat the query");
            assertNull(shore.at(520, 0));
            assertEquals(0, calls.take(), "a page known to be empty skips the hash chain");
        }
    }

    @Test
    void publishedShoreUsesItsCertifiedBaseEvenWhenTheCallerHasDryTerrain() {
        var wet = new WetColumn(8, 8, 98.5, 98, 100, 0);
        var form = form(wet);
        try (var reader = new FluvialReader(form)) {
            var out = new BlockSample();
            reader.sampleBeforeShore(8, 8, 102, out);
            assertTrue(Double.isNaN(out.water), "filter marking must still see the dry baseline");
            for (double terrain : new double[]{wet.base(), Math.nextUp(wet.base()), 102}) {
                double used = reader.sampleForPlacement(8, 8, terrain, out);
                assertEquals(BlockSample.LAKE, out.landform, "terrain base " + terrain);
                assertEquals(wet.lake(), out.lake);
                assertEquals(wet.bed(), out.height);
                assertEquals(wet.bed(), out.bed);
                assertEquals(wet.level(), out.water);
                assertEquals(wet.base(), used);
                assertEquals(wet.bed() - wet.base(), out.correction);
            }
        }
    }
}
