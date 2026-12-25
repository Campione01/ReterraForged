package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.biome.RTFClimateSampler;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CanonicalLandmassSource;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.structure.StrongholdRingLookup;

/**
 * The initial spawn of a REALISTIC world with a searched spawn, on the landmass its landscape was computed for. A world whose store
 * was seeded from the editor reads that landmass from its record (the first seeded entry); any other replays the first landmass
 * {@link PreparationDomains#discoverCanonical} picks for the same search centre ({@link SpawnLandmassRule}). The anchor is the point
 * the rule meets that landmass at ({@link SpawnLandmassRule#pointOf}). The spawn the climate search found is kept when the vanilla
 * placement (MinecraftServer.setInitialSpawn: the first dry column of an 11 x 11 chunk spiral, each chunk scanned x-major) lands
 * on that landmass; otherwise the placement starts from the anchor, or from the nearest chunk whose first dry column is on it.
 * A dry column is one whose terrain lies above the water level.
 * <p>
 * The canonical owners come from the world's own landmass source when the world has one (its stored landscape, then the topology
 * its lookups share), so the spawn resolves no landmass a second time; elsewhere from a resolver scope.
 */
public final class SpawnIsland implements RTFClimateSampler.SpawnLand {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
	static final int SPIRAL_RADIUS = 5;
	static final int FALLBACK_RADIUS = 8;

	/** The canonical owner of raw LAND at a block, as the preparation labels it. */
	@FunctionalInterface
	public interface Owners {
		/** The owner's id, {@link #NONE} when the land has no owner, or null when its owner cannot be told (a fixed limit refused it). */
		@Nullable
		String ofLand(int x, int z);

		String NONE = "";
	}

	private final TerrainSurfaceSampler sampler;
	private final BlockPos center;
	private final TerrainSurfaceSampler.Sample sample = new TerrainSurfaceSampler.Sample();
	private final java.util.function.Supplier<Owners> owners;
	private final @Nullable String seeded;
	private final @Nullable WorldLookup searchLookup;
	private Owners resolved;
	private boolean done;
	private BlockPos anchor;
	private String island;

	/** Owners from a resolver scope of its own. */
	public SpawnIsland(TerrainSurfaceSampler sampler, long seed, IslandDomainFingerprint fingerprint, BlockPos center) {
		this(null, sampler, seed, fingerprint, center);
	}

	private SpawnIsland(@Nullable WorldLookup searchLookup, TerrainSurfaceSampler sampler, long seed, IslandDomainFingerprint fingerprint, BlockPos center) {
		this(sampler, center, () -> resolving(new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(seed, fingerprint, center.getX(), center.getZ(), sampler))), null, searchLookup);
	}

	/** Owners from a resolver scope over a topology others share, such as the preparation's: whichever floods a region first, the rest reuse it. */
	public SpawnIsland(TerrainSurfaceSampler sampler, long seed, IslandDomainFingerprint fingerprint, BlockPos center, CanonicalLandmassResolver.SharedCache topology) {
		this(sampler, center, () -> resolving(new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(seed, fingerprint, center.getX(), center.getZ(), sampler), topology)));
	}

	/** Owners from a world's landmass source; the landmass is the one its store seeded first, when it has one. */
	public SpawnIsland(TerrainSurfaceSampler sampler, BlockPos center, CanonicalLandmassSource source) {
		this(sampler, center, source, source.seededSpawnLandmass());
	}

	/** Owners from a world's landmass source; the landmass is the given seeded one, or without one the preparation's choice replayed. */
	public SpawnIsland(TerrainSurfaceSampler sampler, BlockPos center, CanonicalLandmassSource source, @Nullable String seeded) {
		this(sampler, center, () -> source::landOwner, seeded);
	}

	private SpawnIsland(TerrainSurfaceSampler sampler, BlockPos center, java.util.function.Supplier<Owners> owners) {
		this(sampler, center, owners, null);
	}

	SpawnIsland(TerrainSurfaceSampler sampler, BlockPos center, java.util.function.Supplier<Owners> owners, @Nullable String seeded) {
		this(sampler, center, owners, seeded, null);
	}

	private SpawnIsland(TerrainSurfaceSampler sampler, BlockPos center, java.util.function.Supplier<Owners> owners, @Nullable String seeded, @Nullable WorldLookup searchLookup) {
		this.sampler = sampler;
		this.center = center;
		this.owners = owners;
		this.seeded = seeded;
		this.searchLookup = searchLookup;
	}

	/** For the world's generator context: its landmass source when it generates with one; nothing is resolved until the spawn is settled. */
	public static SpawnIsland of(GeneratorContext context, long seed, BlockPos center) {
		var sampler = TerrainSurfaceSampler.heightmap(context.generator.getHeightmap());
		if (context.generator.getFluvialOverlay() instanceof LazyFluvialOverlay lazy && lazy.source() instanceof CanonicalLandmassSource source) {
			return new SpawnIsland(sampler, center, () -> source::landOwner, source.seededSpawnLandmass(), context.lookup);
		}
		return new SpawnIsland(context.lookup, sampler, seed, IslandDomainFingerprint.from(context.preset), center);
	}

	static Owners resolving(CanonicalLandmassResolver.Scope scope) {
		return (x, z) -> switch (scope.resolveDetailed(x, z)) {
			case CanonicalLandmassResolver.Owned owned -> owned.descriptor().id().value();
			case CanonicalLandmassResolver.NotLand ignored -> Owners.NONE;
			case CanonicalLandmassResolver.Unowned ignored -> Owners.NONE;
			case CanonicalLandmassResolver.Incomplete ignored -> null;
		};
	}

	/** The id of the landmass the preparation computes for this centre, or null when it has none (the preparation refuses such a world). */
	@Nullable
	public String islandId() {
		this.resolve();
		return this.island;
	}

	/** The point the preparation resolved its landmass at: on owned land of {@link #islandId()}, or null without one. */
	@Nullable
	public BlockPos anchor() {
		this.resolve();
		return this.island == null ? null : this.anchor;
	}

	/**
	 * The climate search reads RTF's own terrain, not the overlay: through the overlay every landmass near a sampled point had to be
	 * computed on the server thread first, and the found spawn is settled from the terrain alone anyway.
	 */
	@Override
	public void search(Runnable search) {
		StrongholdRingLookup.fromTerrain(this.searchLookup, () -> {
			search.run();
			return null;
		});
	}

	@Override
	public BlockPos settle(BlockPos found) {
		try {
			if (this.islandId() == null) {
				return found;
			}
			for (BlockPos start : new BlockPos[] { found, this.anchor }) {
				BlockPos column = this.firstDryColumn(start, SPIRAL_RADIUS);
				if (column != null && this.onIsland(column.getX(), column.getZ())) {
					return start;
				}
			}
			BlockPos column = this.firstChunkOnIsland(this.anchor);
			if (column != null) {
				return column;
			}
			LOGGER.warn("No chunk near {} starts its dry columns on the REALISTIC spawn landmass; spawning from its anchor", this.anchor);
			return this.anchor;
		} catch (RuntimeException failure) {
			LOGGER.warn("Could not place the REALISTIC spawn on its landmass; keeping the searched spawn " + found, failure);
			return found;
		}
	}

	/** Whether the column is dry and on owned land of {@link #islandId()}. */
	public boolean onIsland(int x, int z) {
		if (this.islandId() == null || !this.dry(x, z) || !this.land(x, z)) {
			return false;
		}
		try {
			return this.island.equals(this.resolved.ofLand(x, z));
		} catch (RuntimeException otherLandmassBeyondLimits) {
			return false;
		}
	}

	/** The column the vanilla spiral from this start settles on, as far as the terrain tells; null when every column is wet. */
	@Nullable
	public BlockPos firstDryColumn(BlockPos start, int radius) {
		int cx = start.getX() >> 4, cz = start.getZ() >> 4;
		int j = 0, k = 0, l = 0, m = -1;
		int side = 2 * radius + 1;
		for (int o = 0; o < side * side; o++) {
			if (j >= -radius && j <= radius && k >= -radius && k <= radius) {
				BlockPos column = this.firstDryColumnOfChunk(cx + j, cz + k);
				if (column != null) {
					return column;
				}
			}
			if (j == k || j < 0 && j == -k || j > 0 && j == 1 - k) {
				int p = l;
				l = -m;
				m = p;
			}
			j += l;
			k += m;
		}
		return null;
	}

	private void resolve() {
		if (this.done) {
			return;
		}
		this.done = true;
		this.resolved = this.owners.get();
		// A world whose store holds its prepared landscape spawns on the landmass seeded first, at the point the rule meets it.
		if (this.seeded != null) {
			var point = SpawnLandmassRule.pointOf(this.seeded, this.center.getX(), this.center.getZ(), this.sampler, this.resolved, () -> false);
			if (point != null) {
				this.anchor = new BlockPos(point.x(), 0, point.z());
				this.island = point.id();
				return;
			}
			LOGGER.warn("The seeded REALISTIC landmass {} has no LAND within the spawn search's rings around {}; the spawn replays the preparation's choice",
				this.seeded, this.center);
		}
		BlockPos at = this.center;
		String first = this.land(at.getX(), at.getZ()) ? this.resolved.ofLand(at.getX(), at.getZ()) : Owners.NONE;
		if (Owners.NONE.equals(first)) {
			at = PreparationDomains.anchor(this.center, this.sampler, CanonicalLandmassResolver.COARSE_SPACING, 64, () -> false);
			first = at == null ? Owners.NONE : this.resolved.ofLand(at.getX(), at.getZ());
		}
		if (first == null) {
			return;
		}
		var today = Owners.NONE.equals(first) ? null : new SpawnLandmassRule.Choice(at.getX(), at.getZ(), first);
		var chosen = SpawnLandmassRule.choose(this.center.getX(), this.center.getZ(), today, this.sampler, this.resolved, () -> false);
		if (chosen != null) {
			this.anchor = new BlockPos(chosen.x(), 0, chosen.z());
			this.island = chosen.id();
		}
	}

	// The vanilla spiral lands exactly on a chunk's first dry column, so a chunk whose first dry column is on the landmass is a safe start.
	@Nullable
	private BlockPos firstChunkOnIsland(BlockPos around) {
		int cx = around.getX() >> 4, cz = around.getZ() >> 4;
		for (int ring = 0; ring <= FALLBACK_RADIUS; ring++) {
			for (int dz = -ring; dz <= ring; dz++) {
				boolean edge = Math.abs(dz) == ring;
				for (int dx = -ring; dx <= ring; dx += edge ? 1 : 2 * ring) {
					BlockPos column = this.firstDryColumnOfChunk(cx + dx, cz + dz);
					if (column != null && this.onIsland(column.getX(), column.getZ())) {
						return column;
					}
				}
			}
		}
		return null;
	}

	@Nullable
	private BlockPos firstDryColumnOfChunk(int chunkX, int chunkZ) {
		int minX = chunkX << 4, minZ = chunkZ << 4;
		for (int x = minX; x <= minX + 15; x++) {
			for (int z = minZ; z <= minZ + 15; z++) {
				if (this.dry(x, z)) {
					return new BlockPos(x, 0, z);
				}
			}
		}
		return null;
	}

	private boolean dry(int x, int z) {
		this.sampler.sample(x, z, this.sample);
		return this.sample.height() > this.sample.water();
	}

	private boolean land(int x, int z) {
		this.sampler.sample(x, z, this.sample);
		return this.sample.land();
	}
}
