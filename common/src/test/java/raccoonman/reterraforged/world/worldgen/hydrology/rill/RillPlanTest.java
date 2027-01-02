package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import java.io.IOException;
import java.util.ArrayList;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RillPlanTest {
	@Test void indexedRowsReadTheStoredColumnsInSignedOrder() throws IOException {
		var rows = new ArrayList<RillPlan.Column>();
		for (int x : new int[]{-129, -128}) {
			int z = -13;
			for (var role : RillPlan.Role.values()) {
				if (role == RillPlan.Role.DRY_GULLY) rows.add(new RillPlan.Column(x, z++, -2, -2, role));
				else for (int depth = 1; depth <= 5; depth++) rows.add(new RillPlan.Column(x, z++, -7, -7 + depth, role));
			}
		}
		var plan = RillPlan.readOrdered(rows.size(), true, true, rows::get);
		var visited = new ArrayList<RillPlan.Column>();
		plan.visitIndexed(-129, -13, -128, 12, (source, i) -> {
			var expected = rows.get(visited.size());
			assertEquals(expected.x(), source.xAt(i));
			assertEquals(expected.z(), source.zAt(i));
			assertEquals(expected.isWet(), source.wetAt(i));
			assertEquals(expected.waterY(), source.waterAt(i));
			assertEquals(expected.role(), source.roleAt(i));
			assertEquals(expected.isWet(), source.mayWet(expected.x(), expected.z(), expected.x(), expected.z()));
			visited.add(source.columns().get(i));
		});
		assertEquals(rows, visited);
		visited.clear();
		plan.visit(-129, -1, -128, 0, visited::add);
		assertEquals(rows.stream().filter(c -> c.z() == -1 || c.z() == 0).toList(), visited);
		RillPlan.EMPTY.visitIndexed(-129, -1, -128, 0, (source, i) -> fail("empty plan returned a column"));
	}
}
