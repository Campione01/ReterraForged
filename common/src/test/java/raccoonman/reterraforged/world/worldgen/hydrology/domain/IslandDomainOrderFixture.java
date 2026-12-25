package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;

/** Replays the old order-dependent cross-continent case without a Minecraft world or preset. */
public final class IslandDomainOrderFixture {
	static final IslandDomainFingerprint FINGERPRINT = new IslandDomainFingerprint("1".repeat(64));
	static final long A = HydrologyDomainDescriptor.pack(0, 0);
	static final long B = HydrologyDomainDescriptor.pack(1, 0);
	static final long C = HydrologyDomainDescriptor.pack(1, 1);

	static final TerrainSurfaceSampler BRIDGED = (x, z, out) -> {
		// A is physically joined to diagonal C through a fine 4-neighbour path. B shares C's RTF key but is a separate islet.
		boolean land = x == 0 && z >= 0 && z <= 128 || z == 128 && x >= 0 && x <= 128
			|| x == 128 && z >= 128 && z <= 256 || z == 256 && x >= 128 && x <= 256 || x == 256 && z == 0;
		out.set(1, land ? 1 : 0, 0.25F, 0.5F, x < 128 ? -1 : 1, 0);
	};

	private IslandDomainOrderFixture() {
	}

	public static void main(String[] args) {
		if (args.length > 1) throw new IllegalArgumentException("Usage: IslandDomainOrderFixture [old|canonical]");
		var resolver = new IslandDomainResolver(IslandDomainResolver.Config.production());
		long[] fromA = from(resolver, A).coarseLandMask();
		long[] fromC = from(resolver, C).coarseLandMask();
		System.out.println("Origin A mask: " + Arrays.toString(fromA));
		System.out.println("Origin C mask: " + Arrays.toString(fromC));
		if (args.length == 1) {
			long[] expected = switch (args[0]) {
				case "old" -> new long[] {A, B, C};
				case "canonical" -> new long[] {A, C};
				default -> throw new IllegalArgumentException("Expected old or canonical");
			};
			if (!Arrays.equals(fromA, new long[] {A, C}) || !Arrays.equals(fromC, expected)) {
				throw new AssertionError("Fixture does not match " + args[0] + " expectations");
			}
		}
	}

	static HydrologyDomainDescriptor from(IslandDomainResolver resolver, long point) {
		return resolver.resolve(IslandDomainResolver.Request.create(42, FINGERPRINT,
			256 * HydrologyDomainDescriptor.unpackX(point), 256 * HydrologyDomainDescriptor.unpackZ(point), BRIDGED));
	}
}
