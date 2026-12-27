package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

class CourseBraidsTest {
    @Test void gravelUsesOneBroadSectionBetweenFixedEnds() {
        var valley = new CourseValley(1600, 18, 1);
        var source = valley.rivers.getFirst();
        var rows = source.rows();
        int n = rows[X].length;
        var kind = new byte[n];
        Arrays.fill(kind, (byte) RiverTypes.BRAIDED);
        var kinds = new RiverKinds(rows[PARAM], rows[X], rows[BASE_WIDTH], kind, new byte[n], kind);
        var river = new RiverCourses.River(rows, n - 1, source.held(), source.seed(), -1, -1, -1, false, source.nodes(), -1, kinds);
        var drawn = new Drawn[1];
        try (var workers = new RowParallel(1)) {
            var course = RiverCourses.draw(List.of(river), drawn, valley.rules, valley,
                (k, line, from) -> true, workers, bytes -> {}, SolveControl.NONE);
            double[] span = course.joins().rows(0)[WIDTH];
            assertEquals(18, span[0]);
            assertEquals(18, span[span.length - 1]);
            assertTrue(Arrays.stream(span).max().orElseThrow() >= 36);
            assertTrue(Arrays.stream(span).allMatch(w -> w <= 96));
        }
        assertEquals(96, CourseBraids.width(kinds, 32, 48, 54, 0.009, 1));
        assertEquals(18, CourseBraids.width(kinds, 32, 18, 18, 0.03, 1));
        assertEquals(11, CourseBraids.width(kinds, 32, 11, 11, 0.009, 1));
    }
}
