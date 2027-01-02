package raccoonman.reterraforged.world.worldgen.structure;

import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.function.IntBinaryOperator;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.StructureTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationContext;
import net.minecraft.world.level.levelgen.structure.pools.EmptyPoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasLookup;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocate;
import raccoonman.reterraforged.world.worldgen.surface.VolcanoCaldera;

/** The game's alias lookup travels with one start through deferred assembly, including every child socket. */
public final class VillageSupport implements PoolAliasLookup {
	private static final int HANGING_BLOCKS = 3;
	private static final Pattern PROTECTED = Pattern.compile(
		"(?:^|[/_-])(?:bridges?|roads?|streets?|paths?|meeting|centers?|centres?|farms?|pens?|stables?|accessor(?:y|ies))(?:[/_-]|$)");
	private static final Pattern HOME = Pattern.compile("(?:^|[_-])(?:house|cottage)(?:[_-]|$)");
	private static final Pattern WORKPLACE = Pattern.compile(
		"(?:^|[_-])(?:armorer|butchers?_shop|cartographer|fisher|library|mason|shepherd|tannery|temple|tool_?smith|weapon_?smith)(?:[_-][0-9]+)?$");
	private final PoolAliasLookup aliases;
	private final IntBinaryOperator drySurface;
	private final @Nullable FluvialOverlay overlay;
	private final boolean water;
	private final boolean ice;
	private final Predicate<BoundingBox> caldera;
	private final @Nullable CellPopulator incoming;
	private Cell sample;
	private Object scratch;
	private final Candidates candidates = new Candidates();
	private StructurePoolElement first;
	private Rotation orientation;
	private StructureBlockInfo entrance;
	private RandomSource trials;

	public interface Template {
		@Nullable ResourceLocation reterraforged$villageTemplate();
	}

	public static PoolAliasLookup forStart(Structure structure, GenerationContext context, PoolAliasLookup aliases) {
		var generator = PresetStructurePlacement.active(context.randomState());
		if (generator == null || !generator.preset.fitVillageSlope() || StructureLocate.asksForColumn(context.chunkGenerator())
				|| StructureProbe.searching() || !context.registryAccess().registry(Registries.STRUCTURE)
					.map(registry -> registry.wrapAsHolder(structure).is(StructureTags.VILLAGE)).orElse(false)) return aliases;
		boolean water = FluvialStructureFootprint.checksWater(structure);
		boolean ice = generator.preset.glaciersEnabled() && FluvialStructureFootprint.checksIce(structure);
		var map = generator.generator.getHeightmap();
		var height = context.heightAccessor();
		return new VillageSupport(aliases, new PresetStructurePlacement.Ground(generator)::drySurface,
			water || ice ? generator.fluvialOverlay() : null, water, ice, box -> VolcanoCaldera.intersects(map, height, box), map::applyTerrain);
	}

	public VillageSupport(PoolAliasLookup aliases, IntBinaryOperator drySurface) {
		this(aliases, drySurface, null);
	}

	/** One start's dry ground heights in blocks and the overlay used for its final water check, or null if exempt. */
	public VillageSupport(PoolAliasLookup aliases, IntBinaryOperator drySurface, @Nullable FluvialOverlay overlay) {
		this(aliases, drySurface, overlay, true, true, box -> false);
	}

	public VillageSupport(PoolAliasLookup aliases, IntBinaryOperator drySurface, @Nullable FluvialOverlay overlay,
			boolean water, boolean ice, Predicate<BoundingBox> caldera) {
		this(aliases, drySurface, overlay, water, ice, caldera, null);
	}

	public VillageSupport(PoolAliasLookup aliases, IntBinaryOperator drySurface, @Nullable FluvialOverlay overlay,
			boolean water, boolean ice, Predicate<BoundingBox> caldera, @Nullable CellPopulator incoming) {
		this.aliases = aliases;
		this.drySurface = drySurface;
		this.overlay = overlay;
		this.water = water;
		this.ice = ice;
		this.caldera = caldera;
		this.incoming = incoming;
	}

	@Override
	public ResourceKey<StructureTemplatePool> lookup(ResourceKey<StructureTemplatePool> key) {
		return this.aliases.lookup(key);
	}

	public Iterator<StructurePoolElement> candidates(Iterator<StructurePoolElement> shuffled) {
		this.first = null;
		this.candidates.shuffled = shuffled;
		this.candidates.replay = false;
		return this.candidates;
	}

	// Additional rotations and connector shuffles must leave the next socket's draws alone.
	public RandomSource trialOrder(RandomSource original) {
		return this.first == null ? original : this.trials;
	}

	public boolean defer(BoundingBox box, Rotation rotation, StructureBlockInfo connector) {
		if (this.candidates.replay) return rotation != this.orientation || !connector.equals(this.entrance);
		if (!house(this.candidates.current)) return false;
		if (supported(box, this.drySurface) && !this.caldera.test(box)) {
			// A channel or ice between the nine probes can invalidate the whole start.
			if (this.overlay == null) return false;
			if (this.water && this.sample == null) {
				this.sample = new Cell();
				this.scratch = this.overlay.newScratch();
			}
			if (!FluvialStructureFootprint.overlaps(this.overlay, box, this.sample, this.scratch, this.ice, this.incoming)) return false;
		}
		if (this.first == null) {
			this.first = this.candidates.current;
			this.orientation = rotation;
			this.entrance = connector;
			if (this.trials == null) this.trials = RandomSource.create(box.getCenter().asLong());
		}
		return true;
	}

	// A houses pool can also contain meeting points, pens, farms and decorations. Leave unfamiliar elements alone.
	public static boolean house(StructurePoolElement element) {
		if (!(element instanceof Template template) || element.getProjection() != StructureTemplatePool.Projection.RIGID) return false;
		ResourceLocation id = template.reterraforged$villageTemplate();
		if (id == null) return false;
		String path = id.getPath();
		if (PROTECTED.matcher(path).find()) return false;
		String name = path.substring(path.lastIndexOf('/') + 1);
		return HOME.matcher(name).find() || (path.startsWith("houses/") || path.contains("/houses/")) && WORKPLACE.matcher(name).find();
	}

	static boolean supported(BoundingBox box, IntBinaryOperator surface) {
		// Both the bottom foundation block and the top solid block are inclusive. Wet columns have no dry floor.
		long limit = (long) box.minY() - HANGING_BLOCKS;
		int middle = box.minZ() + box.getZSpan() / 2;
		for (int i = 0; i < 3; i++) {
			int x = i == 0 ? box.minX() : i == 1 ? box.minX() + box.getXSpan() / 2 : box.maxX();
			if (surface.applyAsInt(x, box.minZ()) <= limit || surface.applyAsInt(x, middle) <= limit
					|| surface.applyAsInt(x, box.maxZ()) <= limit) return false;
		}
		return true;
	}

	private final class Candidates implements Iterator<StructurePoolElement> {
		private Iterator<StructurePoolElement> shuffled;
		private StructurePoolElement current;
		private boolean replay;

		@Override
		public boolean hasNext() {
			return !this.replay && (first != null || this.shuffled.hasNext());
		}

		@Override
		public StructurePoolElement next() {
			if (this.replay) throw new NoSuchElementException();
			if (first == null) return this.current = this.shuffled.next();
			while (this.shuffled.hasNext()) {
				StructurePoolElement choice = this.shuffled.next();
				if (choice == EmptyPoolElement.INSTANCE) break;
				if (choice != first && house(choice)) return this.current = choice;
			}
			// Vanilla tries the same rotation and connector again with the same free space and parent.
			this.replay = true;
			return this.current = first;
		}
	}
}
