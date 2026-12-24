package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicationProgress.Step;

class PublicationProgressTest {
    private record Event(Step step, int completed, int total) {}

    private static final class Trace implements SolveControl, PublicationProgress {
        final List<Event> events = new ArrayList<>();

        @Override public boolean cancelled() { return false; }
        @Override public void progress(String stage, double fraction) {}
        @Override public void publication(Step step, int completed, int total) {
            events.add(new Event(step, completed, total));
        }
    }

    @Test
    void joinCertificationReportsBothBuildAndRecoveryForEachPanel() {
        var trace = new Trace();
        var before = GateFixtures.flatForm(0, null, 0, 0);
        // The new lake straddles x = 512. Limit the supplied base to these two panels.
        var after = GateFixtures.flatForm(0, new int[] {63, 31, 65, 33}, 72, 80);
        var base = new TerraceDrainage.BlockBase(0, 0,
            (x, z) -> x >= 384 && x <= 640 && z >= 128 && z <= 384 ? 96f : Float.NaN);
        var h = before.header;
        var ground = new float[h.width * h.height];
        var land = new byte[ground.length];
        Arrays.fill(ground, 96f);
        Arrays.fill(land, HydrologyInput.LAND);
        var input = new HydrologyInput(h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel,
            ground, land, land, ground, ground, ErosionParameters.builder().set("threads", "1").build(),
            new ChannelNetwork.Parameters(), h.read, trace).withBlockBase(base);

        DrainageJoins.certify(before, after, input);

        assertEquals(List.of(new Event(Step.JOIN_BUILD, 1, 2), new Event(Step.JOIN_BUILD, 2, 2),
            new Event(Step.JOIN_RECOVER, 1, 2), new Event(Step.JOIN_RECOVER, 2, 2)), trace.events);
    }

    @Test
    void shoreRecoveryReportsEachInteriorRow() {
        var trace = new Trace();
        var lake = GateFixtures.flatForm(0, new int[] {64, 64, 64, 64}, 72, 80);
        var h = lake.header;
        var lattice = new Lattice(h.width, h.height, h.spacing);
        var ground = new float[lattice.size];
        var land = new byte[lattice.size];
        Arrays.fill(ground, 96f);
        Arrays.fill(land, HydrologyInput.LAND);
        var state = new ErosionState(lattice, ground, land, ground, ground, h.seaLevel);
        state.lakeId.set(64 * h.width + 64, state.addLake(80, -1));

        AdaptiveLakeShore.recover(new FluvialReader(lake), state, (x, z) -> 96, 1024, trace);

        int rows = h.height - 2;
        assertEquals(rows, trace.events.size());
        for (int row = 1; row <= rows; row++) {
            assertEquals(new Event(Step.SHORE, row, rows), trace.events.get(row - 1));
        }
    }

    @Test
    void exactProfileReportsTheNextStationBatchDuringResolution() {
        var trace = new Trace();
        var flat = GateFixtures.flatForm(0, null, 0, 0, "c4Hydraulics", "1", "sideReach", "0", "freeboard", "2");
        // Nine disjoint 960-block streams cross the 8192-station checkpoint on a single flat tile.
        var streams = new GateFixtures.Drawn[9];
        for (int i = 0; i < streams.length; i++) {
            int z = 64 + 100 * i;
            streams[i] = new GateFixtures.Drawn().at(32, z, 80, 4).to(992, z, 80, 4, 64);
        }
        var vectors = GateFixtures.drawnVectors(flat, streams);
        var active = new ArrayList<LandformFacts.ActivePiece>();
        for (int i = 0; i < streams.length; i++) {
            for (int q = vectors.start[i]; q + 1 < vectors.start[i + 1]; q++) {
                active.add(new LandformFacts.ActivePiece(i, i, i, i, q, 0, 1, vectors.x[q] - 32, vectors.x[q + 1] - 32));
            }
        }
        var form = new StoredForm(flat.header, flat.tiles, vectors)
            .withLandformFacts(LandformFacts.of(List.of(), List.of(), List.of(), active));
        var result = ExactProfileAssembly.compile(form, (x, z) -> 96, new Round6Contracts.Quantizer() {
            @Override public int solidTopY(double ground) { return (int) Math.floor(ground); }
            @Override public int waterTopY(double water) { return (int) Math.floor(water); }
        }, trace);

        assertTrue(result.surveyedColumns() > 8192);
        assertEquals(List.of(new Event(Step.RESOLVE, 0, 8640), new Event(Step.RESOLVE, 8192, 8640)), trace.events);
    }
}
