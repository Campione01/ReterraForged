package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompactFactsCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveCoverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.DrainageView;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

class CoveragePageCodecTest {
    private static NativeAdaptiveCoverage source(Bounds frame) {
        try (var parallel = new RowParallel(1, null, SolveControl.NONE)) {
            return new NativeAdaptiveCoverage(frame, SolveControl.NONE, 13, parallel, new NativeCensusMetrics(),
                (from, to) -> new NativeAdaptiveCoverage.EncodedBand() {
                    @Override public void encode(int z, NativeAdaptiveCoverage.RowRuns row) {
                        for (int x = frame.x0(); x < frame.x1(); x++) {
                            int end = x + 1 - frame.x0();
                            if (z == 9 && x >= 5 && x < 22) row.addUnattached(end);
                            else if (x < -128) row.add(end, Kind.GUARD);
                            else if (x >= 128 || z == 0 && x == 1) row.add(end, Kind.FOREIGN);
                            else if (x < -64 || z == 0 && x == 0) row.add(end, Kind.SEA);
                            else row.add(end, Kind.OWNED);
                        }
                    }
                    @Override public void accept(int z, int left, int right, Kind kind) {}
                    @Override public void finish() {}
                });
        }
    }

    // Fixture in the old wire order. Counts come from the actual native runs, never from a representative.
    private static void visit(Bounds parent, int step, NativeAdaptiveCoverage source, List<AdaptiveCoverage.Leaf> leaves) {
        for (int z = parent.z0() & -step; z < parent.z1(); z += step) {
            for (int x = parent.x0() & -step; x < parent.x1(); x += step) {
                var b = new Bounds(Math.max(x, parent.x0()), Math.max(z, parent.z0()),
                    Math.min(x + step, parent.x1()), Math.min(z + step, parent.z1()));
                if (step == 128 && x >= -128 && x < 128) visit(b, 32, source, leaves);
                else if (step == 32 && x >= -64 && x < 32) visit(b, 8, source, leaves);
                else if (step == 8 && x == 8 && z == 8) visit(b, 1, source, leaves);
                else {
                    int siteX = x == 0 && z == 0 ? 2 : b.x0();
                    leaves.add(new AdaptiveCoverage.Leaf(b, step, source.coverage(b), siteX, b.z0()));
                }
            }
        }
    }

    private static AdaptiveFacts legacy(Bounds frame, NativeAdaptiveCoverage source) throws IOException {
        var leaves = new ArrayList<AdaptiveCoverage.Leaf>();
        visit(frame, 128, source, leaves);
        var buffer = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(buffer)) {
            out.writeInt(1);
            out.writeInt(0);
            out.writeInt(1);
            out.writeInt(leaves.size());
            out.writeInt(frame.x0()); out.writeInt(frame.z0());
            out.writeInt(frame.x1()); out.writeInt(frame.z1());
            out.writeInt(128); out.writeInt(32); out.writeInt(8); out.writeInt(leaves.size() + 20);
            int from = -1, to = -1;
            for (int i = 0; i < leaves.size(); i++) {
                var l = leaves.get(i);
                var b = l.bounds();
                if (l.x() == 2 && l.z() == 0) from = i;
                if (l.x() == 8 && l.z() == 0) to = i;
                out.writeInt(b.x0()); out.writeInt(b.z0()); out.writeInt(b.x1()); out.writeInt(b.z1());
                out.writeInt(l.spacing());
                for (var kind : Kind.values()) out.writeInt(Math.toIntExact(l.coverage().area(kind)));
                out.writeInt(l.x()); out.writeInt(l.z());
            }
            out.writeLong(0); out.writeLong(from); out.writeLong(to);
            out.writeInt(0); out.writeInt(2);
            for (int i : new int[]{from, to}) {
                out.writeDouble(leaves.get(i).x()); out.writeDouble(leaves.get(i).z());
                out.writeDouble(70); out.writeDouble(72); out.writeDouble(4);
                out.writeDouble(i == from ? 0 : 1);
            }
            out.writeDouble(leaves.get(from).coverage().owned());
        }
        return AdaptiveFacts.decode(buffer.toByteArray());
    }

    @Test void exactRunsRetainPublishedOrdinalsAndDetectAnAreaPreservingSwap() throws IOException {
        var frame = new Bounds(-135, -11, 147, 41);
        var census = source(frame);
        var header = new StoredForm.Header(StoredForm.VERSION, -160, -32, 4, 96, 24, 63, new ReadParameters());
        var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0],
            new float[0], new int[0], new int[0], new byte[0], new float[0], new int[0], -160, -32, 13, 4, new int[53], new int[0]);
        var core = new StoredForm(header, new StoredForm.Tile[1], vectors);
        var row = new BlockFacts.Column(-1, 0, 82, Round6Contracts.NO_Y, Round6Contracts.WetKind.DRY,
            Round6Contracts.Material.BASE, 0, Round6Contracts.NO_KEY, false, Round6Contracts.NO_KEY, null, List.of());
        var old = core.withDecodedFacts(legacy(frame, census))
            .withBlockFacts(census.withUnattachedRuns(BlockFacts.of(List.of(row))));
        var identity = new ChangeSet.Identity(ChangeSet.Arm.G_CANDIDATE,
            new ChangeSet.Terrain(42, "overworld", "terrain", "noise", "coast", "sampler", Double.doubleToRawLongBits(256)),
            "input", "settings", 0, StoredFormFiles.PROD_ALGORITHM_VERSION, AdaptiveFacts.VERSION, StoredForm.VERSION);
        var section = CompactFactsCodec.prepare(old, identity, List.of(), census);
        var out = new ByteArrayOutputStream();
        section.write(out);
        byte[] bytes = out.toByteArray();
        assertEquals(section.encodedBytes(), bytes.length);
        var in = new ByteArrayInputStream(Arrays.copyOf(bytes, bytes.length + 1));
        var decoded = CompactFactsCodec.read(in, bytes.length, core, identity);
        assertEquals(1, in.available());
        StoredForm restored = decoded.form();
        assertArrayEquals(old.adaptiveFacts().encode(), restored.adaptiveFacts().encode());
        assertEquals(ContentHash.of(old), ContentHash.of(restored));
        assertArrayEquals(ContentHash.canonical(old, identity, List.of()), decoded.section().canonicalHash());
        var original = old.adaptiveFacts().coverage();
        var result = restored.adaptiveFacts().coverage();
        assertTrue(result.size() > 64);
        assertSame(decoded.section().pages(), result.exactColumns());
        for (int i = result.size() - 1; i >= 0; i--) {
            var key = DrainageView.publishedSupport(original, i);
            assertEquals(key, DrainageView.publishedSupport(result, i));
            assertEquals(original.leaf(i), result.leaf(i));
            assertEquals(original.leaf(i).coverage().owned(), DrainageView.ownedAtAnchor(result, i, key.siteX(), key.siteZ()));
        }
        try (var reader = new FluvialReader(restored)) {
            for (int z = frame.z0(); z < frame.z1(); z++) {
                for (int x = frame.x0(); x < frame.x1(); x++) {
                    assertEquals(census.kindAt(x, z), result.exactColumns().kindAt(x, z));
                    assertEquals(census.unattachedAt(x, z), result.exactColumns().unattachedAt(x, z));
                    assertEquals(census.unattachedAt(x, z), reader.unattachedAt(x, z));
                }
            }
        }
        var again = CompactFactsCodec.prepare(restored, identity, List.of());
        out.reset();
        again.write(out);
        assertArrayEquals(bytes, out.toByteArray());
        assertArrayEquals(section.exactCoverageHash(), again.exactCoverageHash());
        System.out.println("Coverage support leaves=" + result.size() + " bytes=" + result.supportBytes()
            + " columns=" + frame.area() + " pages=" + section.pages().pageCount()
            + " pageBytes=" + section.pages().encodedBytes() + " mixedPages=" + section.pages().mixedPages()
            + " mixedColumns=" + section.pages().mixedColumns() + " frameBytes=" + bytes.length);
        // Swap SEA and FOREIGN in the first mixed cell at (0,0). Same tag, areas, leaf and anchor.
        int at = Math.toIntExact(section.coverageOffset() + section.pages().encodedBytes() - 24 * section.pages().mixedPages());
        assertEquals(2 | 3 << 3, bytes[at] & 63);
        bytes[at] ^= 1 | 1 << 3;
        var bad = assertThrows(IOException.class,
            () -> CompactFactsCodec.read(new ByteArrayInputStream(bytes), bytes.length, core, identity));
        assertEquals("Exact coverage digest mismatch", bad.getMessage());
    }
}
