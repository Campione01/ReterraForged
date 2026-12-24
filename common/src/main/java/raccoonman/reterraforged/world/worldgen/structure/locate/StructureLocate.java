package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import com.mojang.datafixers.util.Pair;
import com.mojang.logging.LogUtils;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import raccoonman.reterraforged.compat.roadweaver.RoadWeaverPreview;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.LocateSearches;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateCursor.Candidate;

/**
 * The search of {@code /locate structure} beside the server thread ({@link LocateSearches}): the places of
 * {@link ChunkGenerator#findNearestMapStructure} in the same order, over its whole area.
 *
 * <p>A loaded or stored chunk tells what starts in it. For any other chunk the structure's own checks run first, as in
 * {@link net.minecraft.world.level.levelgen.structure.StructureCheck}, and only where they pass the chunk system makes the starts of that
 * chunk. It is not asked where hydrology is not decided, because it would have to compute it: there the checks run on RTF's land without
 * rivers, and what they find is an answer that may still change.
 */
public final class StructureLocate implements LocateSearches.Search<StructureLocate.Answer> {
	private static final Logger LOGGER = LogUtils.getLogger();
	/** How far from its chunk a structure can read the terrain: its pieces lie within 128 blocks of the first one, which is large itself. */
	private static final int REACH_BLOCKS = 192;

	/**
	 * @param found the nearest start, or null when there is none
	 * @param unsettled whether hydrology that is not decided yet may still keep it from generating
	 * @param elapsed how long the search itself took
	 */
	public record Answer(@Nullable Pair<BlockPos, Holder<Structure>> found, boolean unsettled, Duration elapsed) { }

	private record Question(ServerLevel level, LocateCursor.Plan plan) { }

	private record Hit(Holder<Structure> structure, boolean unsettled) { }

	private final ServerLevel level;
	private final GeneratorContext context;
	private final LocateCursor.Plan plan;
	private final LocateChunkAccess chunks;
	private final @Nullable LocateChunkPresence presence;
	private final NativeStarts starts;
	private final ChunkGeneratorStructureState state;
	private final StartChecks checks;
	private final Map<ConcentricRingsStructurePlacement, CompletableFuture<List<ChunkPos>>> rings;
	/** What has failed once and was logged. Search thread. */
	private final Set<String> failures = new HashSet<>();

	/** Server thread, for a level with REALISTIC hydrology. */
	static StructureLocate of(ServerLevel level, LocateCursor.Plan plan) {
		var source = level.getChunkSource();
		GeneratorContext context = ((RTFRandomState) (Object) source.randomState()).generatorContext();
		LocateChunkPresence presence = level instanceof LocateChunkPresence.Host host ? host.reterraforged$locateChunkPresence() : null;
		return new StructureLocate(level, context, plan, (LocateChunkAccess) source, (LocateChunkAccess.Rings) source.getGeneratorState(),
			presence, RoadWeaverPreview::begin, StartChecks.OTHER_MODS_START_IN_ONE_COLUMN);
	}

	StructureLocate(ServerLevel level, GeneratorContext context, LocateCursor.Plan plan, LocateChunkAccess chunks, LocateChunkAccess.Rings rings,
			@Nullable LocateChunkPresence presence, BiFunction<ServerLevel, ChunkPos, RoadWeaverPreview.Lease> beginPreview,
			Set<String> trustedClassNames) {
		this.level = level;
		this.context = context;
		this.plan = plan;
		this.chunks = chunks;
		this.presence = presence;
		this.starts = new NativeStarts(level, chunks, beginPreview);
		this.state = level.getChunkSource().getGeneratorState();
		this.checks = new StartChecks(level, context, level.getChunkSource().getGenerator(), this.state.randomState(), plan.seed(),
			trustedClassNames);
		this.rings = rings.reterraforged$locateRings();
	}

	/** Whether a check with this generator only asks in which column the structure would start: no rule about that column applies yet. */
	public static boolean asksForColumn(ChunkGenerator generator) {
		return generator instanceof StartChecks.FlatLand;
	}

	/** What makes two searches the same, for {@link LocateSearches#ask}. */
	public Object question() {
		return new Question(this.level, this.plan);
	}

	@Override
	public Answer run(BooleanSupplier cancelled) {
		long start = System.nanoTime();
		try (var scope = HydrologySearch.openStructureLocate(this.level, this.context.fluvialOverlay(), cancelled)) {
			Map<ConcentricRingsStructurePlacement, List<ChunkPos>> positions = this.ringPositions();
			Map<StructureLocateService.Target, Hit> hits = new IdentityHashMap<>();
			StructureLocateService.Target nearest = this.nearest(positions, hits);
			// Another mod can change the rule that is known here. That may cost a second look, but must not end in a "not found".
			if (nearest == null && this.checks.trustNoOtherMod()) nearest = this.nearest(positions, hits);
			Hit hit = hits.get(nearest);
			return new Answer(hit == null ? null : Pair.of(nearest.position(), hit.structure()), hit != null && hit.unsettled(),
				Duration.ofNanos(System.nanoTime() - start));
		}
	}

	@Override
	public void tick() {
		this.starts.tick();
	}

	@Override
	public void release() {
		this.starts.close();
	}

	private @Nullable StructureLocateService.Target nearest(Map<ConcentricRingsStructurePlacement, List<ChunkPos>> positions,
			Map<StructureLocateService.Target, Hit> hits) {
		var cursor = new LocateCursor(this.plan);
		var selection = new LocateCursor.Selection(this.plan.origin());
		for (Candidate place; (place = cursor.next(positions::get)) != null && selection.enter(place); ) {
			HydrologySearch.checkTime();
			Hit hit = selection.needs(place) ? this.look(place) : null;
			if (hit == null) continue;
			var target = new StructureLocateService.Target(hit.structure().unwrapKey().orElse(null), place.chunk(),
				place.placement().rule().getLocatePos(place.chunk()));
			hits.put(target, hit);
			selection.hit(place, target);
		}
		return selection.finish();
	}

	/** The level works its rings out once, in the background. Only after that also the distance that other structures keep from them is known. */
	private Map<ConcentricRingsStructurePlacement, List<ChunkPos>> ringPositions() {
		Map<ConcentricRingsStructurePlacement, List<ChunkPos>> positions = new HashMap<>();
		for (LocateCursor.Placement ring : this.plan.rings()) positions.put((ConcentricRingsStructurePlacement) ring.rule(), List.of());
		this.rings.forEach((ring, made) -> {
			try {
				positions.put(ring, HydrologySearch.await(made));
			} catch (CompletionException failed) {
				LOGGER.warn("/locate finds nothing in the rings of one structure placement: the level could not work them out", failed);
			}
		});
		return positions;
	}

	/** What starts at the place, if it is one of the structures looked for. */
	private @Nullable Hit look(Candidate place) {
		ChunkPos chunk = place.chunk();
		List<Holder<Structure>> wanted = place.placement().structures();
		Predicate<Holder<Structure>> known = this.knownStarts(chunk);
		if (known != null) return first(wanted, known);
		if (!this.passes(place.placement().rule().getClass().getName(), chunk,
				() -> place.placement().rule().isStructureChunk(this.state, chunk.x, chunk.z))) {
			return null;
		}
		Map<Holder<Structure>, Boolean> checked = new HashMap<>();
		Predicate<Holder<Structure>> canStart = structure -> checked.computeIfAbsent(structure, key -> this.canStart(key, chunk));
		if (wanted.stream().noneMatch(canStart)) return null;
		try {
			ChunkAccess made = this.makeStarts(chunk);
			if (made != null) return first(wanted, startsIn(made));
		} catch (CompletionException failed) {
			this.warnOnce("making the structure starts", chunk, failed);
			return null;
		}
		Holder<Structure> likely = this.likely(place, canStart);
		return likely == null ? null : new Hit(likely, true);
	}

	private static @Nullable Hit first(List<Holder<Structure>> wanted, Predicate<Holder<Structure>> starts) {
		for (Holder<Structure> structure : wanted) if (starts.test(structure)) return new Hit(structure, false);
		return null;
	}

	/** Null for a chunk that has no starts yet. */
	private @Nullable Predicate<Holder<Structure>> knownStarts(ChunkPos chunk) {
		ChunkAccess loaded = this.chunks.reterraforged$readyLocateStarts(chunk);
		if (loaded != null) return startsIn(loaded);
		// Reading a chunk that is not stored would make a file for its region.
		if (this.presence != null && this.presence.isAbsent(chunk)) return null;
		try {
			Set<ResourceLocation> stored = StoredStarts.read(this.level.getChunkSource().chunkScanner(), chunk);
			return stored == null ? null : structure -> structure.unwrapKey().filter(key -> stored.contains(key.location())).isPresent();
		} catch (CompletionException unreadable) {
			this.warnOnce("reading the stored structure starts", chunk, unreadable);
			return null;
		}
	}

	private static Predicate<Holder<Structure>> startsIn(ChunkAccess chunk) {
		return structure -> {
			StructureStart start = chunk.getStartForStructure(structure.value());
			return start != null && start.isValid();
		};
	}

	/** On the terrain that is decided, or else on the land. */
	private boolean canStart(Holder<Structure> structure, ChunkPos chunk) {
		return this.passes(structure.getRegisteredName(), chunk, () -> {
			try {
				return this.checks.pass(structure.value(), chunk);
			} catch (HydrologySearch.Unavailable undecided) {
				try (var land = HydrologySearch.readLand()) {
					return this.checks.pass(structure.value(), chunk);
				}
			}
		});
	}

	/** A check that can belong to another mod. Where it fails, nothing starts for this search. */
	private boolean passes(String check, ChunkPos chunk, BooleanSupplier test) {
		try {
			return test.getAsBoolean();
		} catch (HydrologySearch.Limit ended) {
			throw ended;
		} catch (RuntimeException | LinkageError | StackOverflowError failure) {
			this.warnOnce("the check of " + check, chunk, failure);
			return false;
		}
	}

	/** A search can meet the same failure in thousands of chunks. */
	private void warnOnce(String what, ChunkPos chunk, Throwable failure) {
		if (this.failures.add(what)) LOGGER.warn("/locate: {} has failed in chunk {}; the search goes on and logs this only once", what, chunk, failure);
	}

	/** Null when it must not be made now: hydrology is not decided everywhere that the starts of the chunk can read. */
	private @Nullable ChunkAccess makeStarts(ChunkPos chunk) {
		var tiles = this.context.cache;
		var lower = this.context.generator.hydrologyFootprint(tiles.chunkToTile(SectionPos.blockToSectionCoord(chunk.getMinBlockX() - REACH_BLOCKS)),
			tiles.chunkToTile(SectionPos.blockToSectionCoord(chunk.getMinBlockZ() - REACH_BLOCKS)));
		var upper = this.context.generator.hydrologyFootprint(tiles.chunkToTile(SectionPos.blockToSectionCoord(chunk.getMaxBlockX() + REACH_BLOCKS)),
			tiles.chunkToTile(SectionPos.blockToSectionCoord(chunk.getMaxBlockZ() + REACH_BLOCKS)));
		FluvialOverlay overlay = this.context.fluvialOverlay();
		var lease = overlay.retainRange(lower.minX(), lower.minZ(), upper.maxX(), upper.maxZ());
		boolean handedOver = false;
		try {
			var status = overlay.classifyRange(lower.minX(), lower.minZ(), upper.maxX(), upper.maxZ());
			if (status == FluvialOverlay.RangeStatus.NEEDS_PREPARATION) return null;
			handedOver = true;
			return this.starts.get(chunk, lease);
		} finally {
			if (!handedOver) lease.close();
		}
	}

	/** Which structure looked for the place gets when no chunk can tell: a set gives a place to one of its structures, by lot. */
	private @Nullable Holder<Structure> likely(Candidate place, Predicate<Holder<Structure>> canStart) {
		List<Holder<Structure>> wanted = place.placement().structures();
		boolean inSet = false;
		for (Holder<StructureSet> set : this.state.possibleStructureSets()) {
			if (set.value().placement() != place.placement().rule()) continue;
			inSet = true;
			Holder<Structure> drawn = this.draw(set.value().structures(), place.chunk(), canStart);
			if (drawn != null && wanted.contains(drawn)) return drawn;
		}
		return inSet ? null : wanted.stream().filter(canStart).findFirst().orElse(null);
	}

	/** The lot of {@link ChunkGenerator#createStructures}: by weight, and again without the structure that cannot start. */
	private @Nullable Holder<Structure> draw(List<StructureSet.StructureSelectionEntry> set, ChunkPos chunk, Predicate<Holder<Structure>> canStart) {
		List<StructureSet.StructureSelectionEntry> left = new ArrayList<>(set);
		int weights = left.stream().mapToInt(StructureSet.StructureSelectionEntry::weight).sum();
		var random = new WorldgenRandom(new LegacyRandomSource(0L));
		random.setLargeFeatureSeed(this.plan.seed(), chunk.x, chunk.z);
		while (!left.isEmpty()) {
			int index = 0;
			for (int lot = random.nextInt(weights) - left.getFirst().weight(); lot >= 0; lot -= left.get(index).weight()) index++;
			var drawn = left.remove(index);
			if (canStart.test(drawn.structure())) return drawn.structure();
			weights -= drawn.weight();
		}
		return null;
	}
}
