package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterColumnType;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterPlan;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockWindow.key;

class SettledPlacementTest {
    private record Span(int bed, int top) {
        boolean overlaps(Span other) { return Math.max(bed, other.bed) < Math.min(top, other.top); }
    }

    private static final class Placement {
        final Map<Long, Span> columns;
        final Map<Long, WaterPlan> chunks = new HashMap<>();
        final Levels levels = new Levels(256, 63);
        final Cell cell = new Cell();

        Placement(Map<Long, Span> columns) { this.columns = columns; }

        WaterPlan plan(long at) {
            int x = BlockWindow.x(at) & ~15, z = BlockWindow.z(at) & ~15;
            return chunks.computeIfAbsent(key(x, z), chunk -> FluvialWaterPlanner.plan(levels, this::sample, x, z));
        }

        private Cell sample(int x, int z) {
            cell.reset();
            Span span = columns.get(key(x, z));
            if (span != null) {
                cell.height = levels.scale(span.bed);
                cell.fluvialWaterLevel = levels.scale(span.top);
                cell.fluvialLandform = FluvialLandform.CHANNEL;
            }
            return cell;
        }

        int column(long at) { return WaterPlan.column(BlockWindow.x(at) & 15, BlockWindow.z(at) & 15); }

        boolean contact(long a, long b) {
            return plan(a).hasWater(column(a)) && plan(b).hasWater(column(b)) && wet(a).overlaps(wet(b));
        }

        Span wet(long at) {
            WaterPlan plan = plan(at);
            int i = column(at);
            assertTrue(plan.hasWater(i), () -> "dry column at " + BlockWindow.x(at) + "," + BlockWindow.z(at));
            return new Span(plan.bed(i), plan.waterTop(i));
        }
    }

    @Test
    void settledWaterIsReadAgainAfterTheJointBedEdit() {
        // S6P/R3 source intervals at 42/173 and 29/99, followed by the two-block fall
        // at 42/23. Supply each lip from one upstream still column in this bounded fixture.
        checkPlacement(3205, 11550, 0, 1, new Span(310, 311), new Span(308, 310), WaterColumnType.EDGE);
        checkPlacement(16300, 3198, 1, 0, new Span(235, 236), new Span(234, 235), WaterColumnType.EDGE);
        checkPlacement(32673, 94, 1, 0, new Span(90, 92), new Span(89, 90), WaterColumnType.WATERFALL);
    }

    private static void checkPlacement(int x, int z, int dx, int dz, Span high, Span low, WaterColumnType type) {
        long source = key(x - dx, z - dz), lip = key(x, z), pool = key(x + dx, z + dz);
        assertFalse(high.overlaps(low));
        var base = new JointBlockComposition.Ground() {
            @Override public double at(long column) { return column == pool ? low.bed - 1 : high.bed; }
            @Override public boolean writeAllowed(long column) { return column == pool; }
        };
        // The second funded lift fills the pool to its top. Reusing the first plan
        // would incorrectly retain the connection after this edit.
        for (int target : new int[]{low.bed, low.top}) {
            var group = new JointBlockComposition.Group(JointBlockComposition.Phase.DEPOSIT, 1,
                List.of(new JointBlockComposition.Lift(pool, 2, target)));
            try (var transaction = JointBlockComposition.compile(base, List.of(new JointBlockComposition.Allowance(2, 4)), List.of(group),
                    plan -> assertEquals(target, plan.at(pool, base)), SolveControl.NONE)) {
                var edited = new Span((int) transaction.at(pool, base), low.top);
                var placed = new Placement(Map.of(source, high, lip, high, pool, edited));
                assertEquals(target != low.top, placed.contact(lip, pool), "settled contact after joint composition");
                if (target == low.top) {
                    assertFalse(placed.plan(pool).hasWater(placed.column(pool)), "the completed lift dried the pool");
                    assertEquals(WaterColumnType.STILL, placed.plan(lip).type(placed.column(lip)));
                } else {
                    assertEquals(type, placed.plan(lip).type(placed.column(lip)));
                    assertEquals(low.top, placed.plan(pool).surface(placed.column(pool)));
                    assertEquals(new Span(low.bed, high.top), placed.wet(pool));
                }
            }
        }
    }

    @Test
    void adjoiningLakeOrSeaRequiresAnExplicitRegistration() {
        var window = new BlockWindow(0, 0, 3, 3);
        var station = new int[9];
        var solid = new int[9];
        var contact = new ActiveBankFrontier.Contact[9];
        Arrays.fill(station, -1);
        Arrays.fill(solid, 81);
        Arrays.fill(contact, ActiveBankFrontier.Contact.DRY);
        station[4] = 0;
        solid[4] = solid[5] = 78;
        contact[4] = ActiveBankFrontier.Contact.ACTIVE;
        for (var body : List.of(ActiveBankFrontier.Contact.LAKE, ActiveBankFrontier.Contact.SEA)) {
            contact[5] = body;
            var geometry = new ActiveBankFrontier.Geometry(window, station, solid, contact, 1);
            assertArrayEquals(new int[]{81}, ActiveBankFrontier.banks(geometry, (a, b) -> a == 4 && b == 5));
            assertThrows(IllegalStateException.class, () -> ActiveBankFrontier.banks(geometry, (a, b) -> false));
        }
    }
}
