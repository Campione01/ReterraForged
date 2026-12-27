package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

/** The functions with which mods change a router through Lithostitched 1.8.1, by its names and with its data. */
final class LithostitchedFunctions {
	private LithostitchedFunctions() {
	}

	/** While the registry is open. */
	static void register() {
		Registry.register(BuiltInRegistries.DENSITY_FUNCTION_TYPE, "lithostitched:cellular", Cellular.CODEC.codec());
		Registry.register(BuiltInRegistries.DENSITY_FUNCTION_TYPE, "lithostitched:shift", Shift.CODEC.codec());
		Registry.register(BuiltInRegistries.DENSITY_FUNCTION_TYPE, "lithostitched:internal/merged", Merged.CODEC.codec());
	}

	/** Stands in the place of a function that a mod has changed: {@code full} is computed, {@code original} is what it writes. */
	record Merged(DensityFunction original, DensityFunction full) implements DensityFunction {
		private static final KeyDispatchDataCodec<Merged> CODEC = KeyDispatchDataCodec.of(
			HOLDER_HELPER_CODEC.fieldOf("original").xmap(original -> new Merged(original, original), Merged::original));

		@Override
		public double compute(FunctionContext at) {
			return this.full.compute(at);
		}

		@Override
		public void fillArray(double[] values, ContextProvider places) {
			this.full.fillArray(values, places);
		}

		@Override
		public DensityFunction mapAll(Visitor visitor) {
			return this.full.mapAll(visitor);
		}

		@Override
		public double minValue() {
			return this.full.minValue();
		}

		@Override
		public double maxValue() {
			return this.full.maxValue();
		}

		@Override
		public KeyDispatchDataCodec<? extends DensityFunction> codec() {
			return CODEC;
		}
	}

	/** Asks its input at another block. */
	record Shift(DensityFunction input, DensityFunction shiftX, DensityFunction shiftY, DensityFunction shiftZ) implements DensityFunction {
		private static final KeyDispatchDataCodec<Shift> CODEC = KeyDispatchDataCodec.of(RecordCodecBuilder.mapCodec(shift -> shift.group(
			HOLDER_HELPER_CODEC.fieldOf("input").forGetter(Shift::input), HOLDER_HELPER_CODEC.fieldOf("shift_x").forGetter(Shift::shiftX),
			HOLDER_HELPER_CODEC.fieldOf("shift_y").forGetter(Shift::shiftY), HOLDER_HELPER_CODEC.fieldOf("shift_z").forGetter(Shift::shiftZ)).apply(shift, Shift::new)));

		@Override
		public double compute(FunctionContext at) {
			return this.input.compute(new SinglePointContext((int) (at.blockX() + this.shiftX.compute(at)), (int) (at.blockY() + this.shiftY.compute(at)),
				(int) (at.blockZ() + this.shiftZ.compute(at))));
		}

		@Override
		public void fillArray(double[] values, ContextProvider places) {
			places.fillAllDirectly(values, this);
		}

		@Override
		public DensityFunction mapAll(Visitor visitor) {
			return visitor.apply(new Shift(this.input.mapAll(visitor), this.shiftX.mapAll(visitor), this.shiftY.mapAll(visitor), this.shiftZ.mapAll(visitor)));
		}

		@Override
		public double minValue() {
			return this.input.minValue();
		}

		@Override
		public double maxValue() {
			return this.input.maxValue();
		}

		@Override
		public KeyDispatchDataCodec<? extends DensityFunction> codec() {
			return CODEC;
		}
	}

	/** Cells of 500 blocks, every other one with the value 1. */
	record Cellular() implements DensityFunction.SimpleFunction {
		private static final KeyDispatchDataCodec<Cellular> CODEC = KeyDispatchDataCodec.of(MapCodec.unit(new Cellular()));

		@Override
		public double compute(FunctionContext at) {
			return Math.floorDiv(at.blockX(), 500) + Math.floorDiv(at.blockZ(), 500) & 1;
		}

		@Override
		public double minValue() {
			return 0.0;
		}

		@Override
		public double maxValue() {
			return 1.0;
		}

		@Override
		public KeyDispatchDataCodec<? extends DensityFunction> codec() {
			return CODEC;
		}
	}
}
