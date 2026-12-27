package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.Arrays;
import java.util.BitSet;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

class CourseBroadTest {
    @Test void theOpenSideOfABroadBendMovesFasterOnlyWhereItHasRoom() {
        var rows = CourseMotionTest.straight(601, 4, 28);
        var land = new CourseLand(CourseMotionTest.rules(), rows, ChannelNetwork.normals(rows), rows[BASE_WIDTH],
            new BitSet(), null, 0, 0);
        Arrays.fill(land.left, 140);
        Arrays.fill(land.right, 56);
        Arrays.fill(land.freeLeft, 140);
        Arrays.fill(land.freeRight, 56);
        Arrays.fill(land.rock, 1);
        Arrays.fill(land.freeLeft, 0, 200, 56);
        Arrays.fill(land.left, 400, 601, 56);
        var stream = new PlanformStream(land, 0, 42, rows, new PlanformGeometry.MeshBuffer());
        assertTrue(stream.prepare());
        assertEquals(1, stream.act[120], 1e-9);
        assertTrue(stream.act[300] > stream.act[120]);
        assertEquals(1, stream.act[480], 1e-9);
        assertEquals(480, stream.iterations);
    }
}
