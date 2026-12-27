package raccoonman.reterraforged.world.worldgen.surface.rule;

import java.util.ArrayList;
import java.util.List;

import com.mojang.serialization.MapCodec;
import org.jetbrains.annotations.Nullable;

import com.google.common.collect.ImmutableList;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceRules.Context;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.tags.RTFBlockTags;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.surface.RTFSurfaceSystem;
import raccoonman.reterraforged.world.worldgen.surface.RockBeds;
import raccoonman.reterraforged.world.worldgen.surface.StrataBiomeContext;
import raccoonman.reterraforged.world.worldgen.surface.StrataBiomeExclusions;

public record StrataRule(ResourceLocation name, Holder<Noise> selector, List<Strata> strata, int iterations) implements SurfaceRules.RuleSource {
	public static final MapCodec<StrataRule> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		ResourceLocation.CODEC.fieldOf("name").forGetter(StrataRule::name),
		Noise.CODEC.fieldOf("selector").forGetter(StrataRule::selector),
		Strata.CODEC.listOf().fieldOf("strata").forGetter(StrataRule::strata),
		Codec.INT.fieldOf("iterations").forGetter(StrataRule::iterations)
	).apply(instance, StrataRule::new));
	
	public StrataRule {
		strata = ImmutableList.copyOf(strata);
	}
	
	/** Whether the ground of a world with this preset, never null, has layers. Only a new world can be without them. */
	public static boolean isOn(Preset preset) {
		return preset.miscellaneous().strataDecorator || preset.rulesVersion() < WorldRules.SURFACE_SETTINGS;
	}

	@Override
	public SurfaceRules.SurfaceRule apply(Context ctx) {
		if(ctx.system instanceof RTFSurfaceSystem rtfSurfaceSystem && (Object) ctx.randomState instanceof RTFRandomState rtfRandomState
				&& rtfRandomState.generatorContext() instanceof GeneratorContext world && isOn(world.preset)) {
			var exclusions = (Object) ctx instanceof StrataBiomeContext biomes ? biomes.reterraforged$strataExclusions() : StrataBiomeExclusions.EXACT;
			Noise selector = rtfRandomState.seed(this.selector.value());
			RockBeds beds = world.rockBeds();
			return beds == null ? new Source(ctx, selector, rtfSurfaceSystem.getOrCreateStrata(this.name, this::generateStrata), exclusions)
				: new BedSource(ctx, selector, rtfSurfaceSystem.getOrCreateStrata(this.name, this::generateSoils), exclusions, beds);
		} else {
			return (x, y, z) -> null;
		}
	}

	@Override
	public KeyDispatchDataCodec<StrataRule> codec() {
		return new KeyDispatchDataCodec<>(CODEC);
	}
	
	private List<List<Layer>> generateStrata(RandomSource random) {
        List<List<Layer>> layers = new ArrayList<>();
		for(int i = 0; i < this.iterations; i++) {
			List<Layer> layer = new ArrayList<>();
			for(Strata strata : this.strata) {
				layer.addAll(strata.generateLayers(random));
			}
			layers.add(layer);
		}
        return layers;
	}

	/** The same piles without their rock. The depth of a layer is its share of the height of the ground, as thick as it was above the rock. */
	private List<List<Layer>> generateSoils(RandomSource random) {
		List<List<Layer>> soils = new ArrayList<>();
		for (int i = 0; i < this.iterations; i++) {
			List<Draw> pile = new ArrayList<>();
			for (Strata strata : this.strata) {
				pile.addAll(strata.draw(random));
			}
			float sum = 0.0F;
			for (Draw draw : pile) {
				sum += draw.depth();
			}
			List<Layer> soil = new ArrayList<>();
			for (Draw draw : pile) {
				if (!draw.material().is(RTFBlockTags.ROCK)) {
					soil.add(new Layer(draw.material(), Noises.constant(draw.depth() / sum), 0));
				}
			}
			soils.add(soil);
		}
		return soils;
	}

	/** A layer as it was drawn, before it has a noise. */
	private record Draw(BlockState material, float depth, int depthSeed, int seed) {
	}

	public record Strata(TagKey<Block> materials, Holder<Noise> noise, int attempts, int minLayers, int maxLayers, float minDepth, float maxDepth) {
		public static final Codec<Strata> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			TagKey.hashedCodec(Registries.BLOCK).fieldOf("materials").forGetter(Strata::materials),
			Noise.CODEC.fieldOf("noise").forGetter(Strata::noise),
			Codec.INT.fieldOf("attempts").forGetter(Strata::attempts),
			Codec.INT.fieldOf("min_layers").forGetter(Strata::minLayers),
			Codec.INT.fieldOf("max_layers").forGetter(Strata::maxLayers),
			Codec.FLOAT.fieldOf("min_depth").forGetter(Strata::minDepth),
			Codec.FLOAT.fieldOf("max_depth").forGetter(Strata::maxDepth)			
		).apply(instance, Strata::new));
		
		public List<Layer> generateLayers(RandomSource random) {
	        List<Layer> result = new ArrayList<>();
	        for (Draw draw : this.draw(random)) {
	            result.add(new Layer(draw.material(), Noises.shiftSeed(Noises.mul(this.noise.value(), draw.depth()), draw.depthSeed()), draw.seed()));
	        }
	        return result;
		}

		private List<Draw> draw(RandomSource random) {
			int lastIndex = -1;
	        int layers = this.minLayers + NoiseUtil.round(random.nextFloat() * (this.maxLayers - this.minLayers));
	        List<Draw> result = new ArrayList<>();
	        List<Holder<Block>> materials = ImmutableList.copyOf(BuiltInRegistries.BLOCK.getTagOrEmpty(this.materials));
	        
	        int seed = random.nextInt();
	        for (int i = 0; i < layers; i++) {
	            int attempts = this.attempts;
	            int index = random.nextInt(materials.size());
	            while (--attempts >= 0 && index == lastIndex) {
	                index = random.nextInt(materials.size());
	            }
	            if (index != lastIndex) {
	                lastIndex = index;
	                BlockState material = materials.get(index).value().defaultBlockState();
	                float depth = this.minDepth + random.nextFloat() * (this.maxDepth - this.minDepth);
	                result.add(new Draw(material, depth, random.nextInt(), seed));
	            }
	        }
	        return result;
		}
	}
	
	// this has to be public so that SurfaceSystemExtension can access it
	// should be private otherwise
	public record Layer(BlockState material, Noise depth, int seed) {
	
		public float computeDepth(float x, float z) {
			return this.depth.compute(x, z, this.seed);
		}
	}
	
	private class Source implements SurfaceRules.SurfaceRule {
		private Context surfaceContext;
		private Noise selector;
		private List<List<Layer>> strata;
		private List<Layer> layers;
		private float[] depthBuffer;
		private long lastUpdateXZ;
		private final @Nullable StrataBiomeExclusions exclusions;
		private int exclusionQuartY = Integer.MIN_VALUE;
		private boolean mightExclude;
		/** The search for the last block of the column ended at this layer. */
		private int layer;
		private int layerY = Integer.MIN_VALUE;

		public Source(Context surfaceContext, Noise selector, List<List<Layer>> strata, @Nullable StrataBiomeExclusions exclusions) {
			this.surfaceContext = surfaceContext;
			this.selector = selector;
			this.strata = strata;
			this.lastUpdateXZ = Long.MIN_VALUE;
			this.exclusions = exclusions;
		}
		
        @Nullable
		@Override
		public BlockState tryApply(int x, int y, int z) {
        	if(this.lastUpdateXZ != this.surfaceContext.lastUpdateXZ) {
        		this.initBuffer(x, z);
        		this.lastUpdateXZ = this.surfaceContext.lastUpdateXZ;
				if (this.exclusions != null) this.exclusionQuartY = Integer.MIN_VALUE;
        	}
			if (this.exclusions != null && y <= StrataBiomeExclusions.MAX_YIELD_Y) {
				int quartY = StrataBiomeExclusions.quart(y);
				if (this.exclusionQuartY != quartY) {
					this.exclusionQuartY = quartY;
					this.mightExclude = this.exclusions.mightExclude(x, y, z);
				}
				if (this.mightExclude && this.surfaceContext.biome.get().is(StrataBiomeExclusions.TAG)) {
					return null;
				}
			}
			return this.material(y);
		}

		BlockState material(int y) {
			// The surface step goes down a column: no layer above the one of a higher block can hold this one.
			int layerCount = this.layers.size();
			int layer = y <= this.layerY ? this.layer : 0;
			while(layer < layerCount && y <= this.depthBuffer[layer]) {
				layer++;
			}
			this.layer = layer;
			this.layerY = y;
			return layerCount == 0 ? null : this.layers.get(Math.min(layer, layerCount - 1)).material();
		}
		
		// Far-view mods wrap the one question for the height in here: no subclass may ask for it anywhere else.
		private void initBuffer(int x, int z) {
            int localX = this.surfaceContext.blockX & 0xF;
            int localZ = this.surfaceContext.blockZ & 0xF;
            this.beginColumn(x, z, this.surfaceContext.chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, localX, localZ));
		}

		void beginColumn(int x, int z, int height) {
        	this.layers = this.selectLayers(x, z);
			this.layerY = Integer.MIN_VALUE;
			int layerCount = this.layers.size();
			
	        if (this.depthBuffer == null || this.depthBuffer.length < layerCount) {
	            this.depthBuffer = new float[layerCount];
	        }
	        
            float sum = 0.0F;
            for(int i = 0; i < layerCount; i++) {
            	Layer layer = this.layers.get(i);
            	float depth = layer.computeDepth(x, z);
            	sum += depth;
            	this.depthBuffer[i] = depth;
            }
            
            int y = height;
            for(int i = 0; i < layerCount; i++) {
            	this.depthBuffer[i] = y -= Math.round((this.depthBuffer[i] / sum) * height);
            }
		}
		
		List<Layer> selectLayers(int x, int z) {
			float selector = this.selector.compute(x, z, 0);
	        int index = (int) (selector * this.strata.size());
	        index = Math.min(this.strata.size() - 1, index);
	        return this.strata.get(index);
	    }
	}

	/** The soil hangs from the ground as in {@link Source}; what is below it lies in the beds of the world. */
	private class BedSource extends Source {
		private final RockBeds beds;
		private List<Layer> soil;
		/** The first height below each layer of the soil; it may be longer than the soil. */
		private int[] soilBottoms = new int[0];
		private int rockTop;
		private int shift;

		BedSource(Context surfaceContext, Noise selector, List<List<Layer>> soils, @Nullable StrataBiomeExclusions exclusions, RockBeds beds) {
			super(surfaceContext, selector, soils, exclusions);
			this.beds = beds;
		}

		@Override
		void beginColumn(int x, int z, int height) {
			this.soil = this.selectLayers(x, z);
			if (this.soilBottoms.length < this.soil.size()) {
				this.soilBottoms = new int[this.soil.size()];
			}
			int y = height;
			for (int i = 0; i < this.soil.size(); i++) {
				this.soilBottoms[i] = y -= Math.round(this.soil.get(i).computeDepth(x, z) * Math.max(height, 0));
			}
			this.rockTop = y;
			this.shift = this.beds.shift(x, z);
		}

		@Override
		BlockState material(int y) {
			if (y > this.rockTop) {
				for (int i = 0; i < this.soil.size(); i++) {
					if (y > this.soilBottoms[i]) {
						return this.soil.get(i).material();
					}
				}
			}
			return this.beds.at(this.shift + y);
		}
	}
}
