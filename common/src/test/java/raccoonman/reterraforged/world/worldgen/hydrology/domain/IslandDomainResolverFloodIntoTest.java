package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.IntBinaryOperator;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver.Config;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver.Request;

class IslandDomainResolverFloodIntoTest {
	private static final int[][] NEIGHBORS_4 = {{0, -1}, {-1, 0}, {1, 0}, {0, 1}};
	private static final Config CONFIG = new Config(4, 1, 2, 10_000, 16);
	private static final IslandDomainFingerprint FINGERPRINT = new IslandDomainFingerprint("1".repeat(64));

	@Test
	void accumulatedTargetIsNeverIteratedAndDisconnectedCollisionFloodsKeepTheirOrder() throws ReflectiveOperationException {
		Set<Long> points = new HashSet<>();
		for (int z = -5; z <= -3; z++) for (int x = -5; x <= -3; x++) points.add(pack(x, z));
		for (int z = 3; z <= 5; z++) for (int x = 3; x <= 5; x++) points.add(pack(x, z));
		List<Long> seeds = new ArrayList<>(List.of(pack(-5, -5), pack(-4, -4), pack(3, 3)));
		for (int i = 8; i <= 24; i++) {
			long node = pack(i * 4, i * 4);
			assertEquals(0, Long.hashCode(node));
			points.add(node);
			seeds.add(node);
		}
		var oldLand = new TracingLand(points);
		var newLand = new TracingLand(points);
		Set<Long> expected = new HashSet<>();
		Set<Long> actual = new NonIterableTarget();
		var oldChecks = new AtomicInteger();
		var newChecks = new AtomicInteger();
		BooleanSupplier oldCancelled = () -> { oldChecks.incrementAndGet(); return false; };
		BooleanSupplier newCancelled = () -> { newChecks.incrementAndGet(); return false; };
		for (long seed : seeds) {
			if (oldLand.contains(seed) && !expected.contains(seed)) expected.addAll(oldFlood(seed, oldLand, oldCancelled));
			if (newLand.contains(seed) && !actual.contains(seed)) invokeFlood(seed, newLand, newCancelled, actual);
		}
		assertEquals(points.size(), expected.size());
		assertEquals(expected.size(), actual.size());
		for (long node : expected) assertTrue(actual.contains(node));
		assertEquals(oldLand.queries, newLand.queries, "every ordered BFS neighbor lookup");
		assertEquals(oldChecks.get(), newChecks.get(), "one cancellation check per dequeued node");

		oldLand.queries.clear();
		newLand.queries.clear();
		Set<Long> oldCandidate = oldFlood(pack(-4, -4), oldLand, oldCancelled);
		Set<Long> newCandidate = invokeFlood(pack(-4, -4), newLand, newCancelled, null);
		assertEquals(new ArrayList<>(oldCandidate), new ArrayList<>(newCandidate), "candidate HashSet iteration order");
		assertEquals(oldLand.queries, newLand.queries);
		assertEquals(oldChecks.get(), newChecks.get());
	}

	@Test
	void localClassificationAndOrderedSamplerChecksMatchTheOldImplementation() throws ReflectiveOperationException {
		List<Fixture> fixtures = fixtures();
		for (Fixture fixture : fixtures) assertParity(fixture, Integer.MAX_VALUE);
		assertEquals("CONNECTED", observe(fixtures.get(0), Integer.MAX_VALUE, false).result());
		assertEquals("SEPARATED", observe(fixtures.get(1), Integer.MAX_VALUE, false).result());
		assertEquals("AMBIGUOUS_SAME_CONTINENT", observe(adversarial(0, true), Integer.MAX_VALUE, false).result());
		assertEquals("AMBIGUOUS", observe(adversarial(3, false), Integer.MAX_VALUE, false).result());
	}

	@Test
	void firstNearbyWitnessOrderRemainsUnchangedInTranslatedMixedContinentCases() throws ReflectiveOperationException {
		// Deliberately retain the old first-witness behavior rather than canonicalizing these equivalent shapes.
		Fixture sameFirst = adversarial(0, false);
		Fixture foreignFirst = adversarial(3, false);
		assertEquals("AMBIGUOUS_SAME_CONTINENT", observe(sameFirst, Integer.MAX_VALUE, false).result());
		assertEquals("AMBIGUOUS", observe(foreignFirst, Integer.MAX_VALUE, false).result());
		assertParity(sameFirst, Integer.MAX_VALUE);
		assertParity(foreignFirst, Integer.MAX_VALUE);
	}

	@Test
	void cancellationRetainsEveryFloodAndAmbiguityCheckpoint() throws ReflectiveOperationException {
		for (Fixture fixture : List.of(fixtures().get(0), adversarial(0, false), adversarial(3, false))) {
			Observation complete = observe(fixture, Integer.MAX_VALUE, false);
			for (int stop : new int[] {1, 2, 312}) assertParity(fixture, stop);
			// The 25-by-25 window has 625 checks; cover every following target/candidate BFS and ambiguity check.
			for (int stop = 625; stop <= complete.checks() + 1; stop++) assertParity(fixture, stop);
		}
	}

	private static List<Fixture> fixtures() {
		Set<Long> targets = Set.of(pack(-2, 0), pack(2, 2));
		Fixture connected = fixture(0, targets, (x, z) -> z == 0 && x >= -8 && x <= 0 || x == 8 && z == 8, (x, z) -> 0);
		Fixture separated = fixture(0, targets, (x, z) -> z == 0 && (x == -8 || x == 0) || x == 8 && z == 8, (x, z) -> x);
		Fixture missingCandidate = fixture(0, targets, (x, z) -> x == -8 && z == 0, (x, z) -> 0);
		Fixture noTargets = fixture(0, Set.of(), (x, z) -> z == 0 && x >= -1 && x <= 1, (x, z) -> 0);
		Fixture collisions = fixture(0, Set.of(pack(-2, -2), pack(-1, -1), pack(1, 1), pack(2, 2)),
			(x, z) -> x == z && x >= -12 && x <= 12, (x, z) -> 0);
		return List.of(connected, separated, missingCandidate, noTargets, collisions, adversarial(0, true), adversarial(3, false));
	}

	private static Fixture adversarial(int candidateGridX, boolean allSameContinent) {
		int center = candidateGridX * CONFIG.coarseSpacing();
		return fixture(candidateGridX, Set.of(pack(candidateGridX - 1, 0), pack(candidateGridX + 2, 0)),
			(x, z) -> z == 0 && (x == center - 3 || x >= center - 1 && x <= center + 4 || x == center + 6),
			(x, z) -> !allSameContinent && x == center + 6 ? 1 : 0);
	}

	private static Fixture fixture(int candidateGridX, Set<Long> coarseLand, LandTest land, IntBinaryOperator continent) {
		return new Fixture(new HashSet<>(coarseLand), pack(candidateGridX, 0), (x, z, output) ->
			output.set(1, land.test(x, z) ? 1 : 0, 0.25F, 0.5F, continent.applyAsInt(x, z), -7));
	}

	private static void assertParity(Fixture fixture, int cancelAt) throws ReflectiveOperationException {
		assertEquals(observe(fixture, cancelAt, false), observe(fixture, cancelAt, true));
	}

	private static Observation observe(Fixture fixture, int cancelAt, boolean proposed) throws ReflectiveOperationException {
		var trace = new Trace(fixture.source(), cancelAt);
		var request = new Request(42, FINGERPRINT, 0, 0, trace, trace, progress -> {
			throw new AssertionError("Local classification must not publish progress");
		});
		var scratch = new TerrainSurfaceSampler.Sample();
		String result = null;
		String failureClass = null;
		String failureMessage = null;
		try {
			if (proposed) {
				Method method = IslandDomainResolver.class.getDeclaredMethod("classifyLocalConnection",
					Request.class, TerrainSurfaceSampler.Sample.class, Set.class, long.class, int.class);
				method.setAccessible(true);
				result = invoke(method, new IslandDomainResolver(CONFIG, 0), request, scratch, fixture.coarseLand(), fixture.candidate(), 1).toString();
			} else {
				result = oldClassify(CONFIG, request, scratch, fixture.coarseLand(), fixture.candidate(), 1);
			}
		} catch (RuntimeException failure) {
			failureClass = failure.getClass().getName();
			failureMessage = failure.getMessage();
		}
		return new Observation(result, failureClass, failureMessage, trace.checks, List.copyOf(trace.events));
	}

	@SuppressWarnings("unchecked")
	private static Set<Long> invokeFlood(long start, Set<Long> localLand, BooleanSupplier cancelled, Set<Long> target)
		throws ReflectiveOperationException {
		if (target == null) {
			Method method = IslandDomainResolver.class.getDeclaredMethod("floodLocalComponent", long.class, Set.class, BooleanSupplier.class);
			method.setAccessible(true);
			return (Set<Long>) invoke(method, null, start, localLand, cancelled);
		}
		Method method = IslandDomainResolver.class.getDeclaredMethod("floodLocalComponent", long.class, Set.class, BooleanSupplier.class, Set.class);
		method.setAccessible(true);
		invoke(method, null, start, localLand, cancelled, target);
		return target;
	}

	private static Object invoke(Method method, Object receiver, Object... arguments) throws ReflectiveOperationException {
		try {
			return method.invoke(receiver, arguments);
		} catch (InvocationTargetException wrapped) {
			if (wrapped.getCause() instanceof RuntimeException failure) throw failure;
			if (wrapped.getCause() instanceof Error failure) throw failure;
			throw wrapped;
		}
	}

	private static final class Trace implements TerrainSurfaceSampler, BooleanSupplier {
		private final TerrainSurfaceSampler source;
		private final int cancelAt;
		private final List<Event> events = new ArrayList<>();
		private int checks;

		private Trace(TerrainSurfaceSampler source, int cancelAt) {
			this.source = source;
			this.cancelAt = cancelAt;
		}

		@Override
		public void sample(int x, int z, Sample output) {
			this.events.add(new Event("sample", pack(x, z)));
			this.source.sample(x, z, output);
		}

		@Override
		public boolean getAsBoolean() {
			this.events.add(new Event("cancel", ++this.checks));
			return this.checks == this.cancelAt;
		}
	}

	private static final class TracingLand extends HashSet<Long> {
		private static final long serialVersionUID = 1L;
		private final List<Long> queries = new ArrayList<>();

		private TracingLand(Set<Long> values) {
			addAll(values);
		}

		@Override
		public boolean contains(Object value) {
			this.queries.add((Long) value);
			return super.contains(value);
		}
	}

	private static final class NonIterableTarget extends HashSet<Long> {
		private static final long serialVersionUID = 1L;

		@Override
		public Iterator<Long> iterator() {
			throw new AssertionError("Accumulated target components must not be iterated");
		}
	}

	private record Fixture(Set<Long> coarseLand, long candidate, TerrainSurfaceSampler source) {
	}

	private record Event(String kind, long value) {
	}

	private record Observation(String result, String failureClass, String failureMessage, int checks, List<Event> events) {
	}

	@FunctionalInterface
	private interface LandTest {
		boolean test(int x, int z);
	}

	// Exact old local classification and flood control flow from the authorized 10abc5a baseline.
	private static String oldClassify(Config config, Request request, TerrainSurfaceSampler.Sample scratch,
		Set<Long> coarseLand, long candidate, int spacing) {
		int coarse = config.coarseSpacing();
		int candidateX = Math.multiplyExact(HydrologyDomainDescriptor.unpackX(candidate), coarse);
		int candidateZ = Math.multiplyExact(HydrologyDomainDescriptor.unpackZ(candidate), coarse);
		int radius = Math.multiplyExact(coarse, config.oceanGuardCells() + 1);
		int minX = Math.floorDiv(candidateX - radius, spacing);
		int minZ = Math.floorDiv(candidateZ - radius, spacing);
		int maxX = Math.floorDiv(candidateX + radius, spacing);
		int maxZ = Math.floorDiv(candidateZ + radius, spacing);
		Set<Long> localLand = new HashSet<>();
		Set<Long> targetSeeds = new HashSet<>();
		for (int gridZ = minZ; gridZ <= maxZ; gridZ++) {
			for (int gridX = minX; gridX <= maxX; gridX++) {
				checkCancelled(request.cancelled());
				long node = HydrologyDomainDescriptor.pack(gridX, gridZ);
				if (!land(request.sampler(), node, scratch, spacing)) continue;
				localLand.add(node);
				int blockX = Math.multiplyExact(gridX, spacing);
				int blockZ = Math.multiplyExact(gridZ, spacing);
				int coarseGridX = Math.floorDiv(blockX + coarse / 2, coarse);
				int coarseGridZ = Math.floorDiv(blockZ + coarse / 2, coarse);
				if (coarseLand.contains(HydrologyDomainDescriptor.pack(coarseGridX, coarseGridZ))) targetSeeds.add(node);
			}
		}
		if (localLand.size() > config.maxClassifiedNodes()) {
			throw new IllegalStateException("Island domain exceeds configured safety budget of " + config.maxClassifiedNodes() + " coarse nodes");
		}
		long candidateNode = HydrologyDomainDescriptor.pack(Math.floorDiv(candidateX, spacing), Math.floorDiv(candidateZ, spacing));
		if (!localLand.contains(candidateNode)) return "SEPARATED";
		Set<Long> targetComponent = new HashSet<>();
		for (long seed : targetSeeds) {
			if (localLand.contains(seed) && !targetComponent.contains(seed)) targetComponent.addAll(oldFlood(seed, localLand, request.cancelled()));
		}
		Set<Long> candidateComponent = oldFlood(candidateNode, localLand, request.cancelled());
		for (long node : candidateComponent) {
			if (targetComponent.contains(node)) return "CONNECTED";
		}
		int requiredOceanCells = config.oceanGuardCells();
		for (long node : candidateComponent) {
			checkCancelled(request.cancelled());
			int x = HydrologyDomainDescriptor.unpackX(node);
			int z = HydrologyDomainDescriptor.unpackZ(node);
			long candidateContinent = continentCell(request.sampler(), node, scratch, spacing);
			for (int dz = -requiredOceanCells; dz <= requiredOceanCells; dz++) {
				for (int dx = -requiredOceanCells; dx <= requiredOceanCells; dx++) {
					long target = HydrologyDomainDescriptor.pack(x + dx, z + dz);
					if (targetComponent.contains(target)) {
						long targetContinent = continentCell(request.sampler(), target, scratch, spacing);
						return candidateContinent == targetContinent ? "AMBIGUOUS_SAME_CONTINENT" : "AMBIGUOUS";
					}
				}
			}
		}
		return "SEPARATED";
	}

	private static Set<Long> oldFlood(long start, Set<Long> localLand, BooleanSupplier cancelled) {
		Set<Long> component = new HashSet<>();
		ArrayDeque<Long> queue = new ArrayDeque<>();
		component.add(start);
		queue.add(start);
		while (!queue.isEmpty()) {
			checkCancelled(cancelled);
			long current = queue.removeFirst();
			int x = HydrologyDomainDescriptor.unpackX(current);
			int z = HydrologyDomainDescriptor.unpackZ(current);
			for (int[] offset : NEIGHBORS_4) {
				long neighbor = HydrologyDomainDescriptor.pack(x + offset[0], z + offset[1]);
				if (localLand.contains(neighbor) && component.add(neighbor)) queue.addLast(neighbor);
			}
		}
		return component;
	}

	private static long continentCell(TerrainSurfaceSampler sampler, long node, TerrainSurfaceSampler.Sample scratch, int spacing) {
		int x = Math.multiplyExact(HydrologyDomainDescriptor.unpackX(node), spacing);
		int z = Math.multiplyExact(HydrologyDomainDescriptor.unpackZ(node), spacing);
		sampler.sample(x, z, scratch);
		return HydrologyDomainDescriptor.pack(scratch.continentCellX(), scratch.continentCellZ());
	}

	private static boolean land(TerrainSurfaceSampler sampler, long node, TerrainSurfaceSampler.Sample scratch, int spacing) {
		int x = Math.multiplyExact(HydrologyDomainDescriptor.unpackX(node), spacing);
		int z = Math.multiplyExact(HydrologyDomainDescriptor.unpackZ(node), spacing);
		sampler.sample(x, z, scratch);
		return scratch.land();
	}

	private static void checkCancelled(BooleanSupplier cancelled) {
		if (cancelled.getAsBoolean()) throw new CancellationException("Island domain discovery was cancelled");
	}

	private static long pack(int x, int z) {
		return HydrologyDomainDescriptor.pack(x, z);
	}
}
