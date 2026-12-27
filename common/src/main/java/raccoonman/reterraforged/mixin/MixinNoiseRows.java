package raccoonman.reterraforged.mixin;

import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.core.QuartPos;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.densityfunction.AirProof;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.NoiseRows;
import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker;

@Mixin(NoiseChunk.class)
abstract class MixinNoiseRows implements NoiseRows.Host, WorldGenTracker.Fill {
	@Unique private WorldGenTracker reterraforged$tracker;
	@Unique private long reterraforged$fillStart;

	@Override
	public void reterraforged$beginFill(WorldGenTracker tracker) {
		this.reterraforged$tracker = tracker;
		this.reterraforged$fillStart = tracker.begin();
	}

	@Override
	public void reterraforged$failFill() {
		this.reterraforged$tracker.failed();
		this.reterraforged$tracker = null;
		this.reterraforged$fillStart = 0;
	}

	@Override
	public long reterraforged$fillStart() {
		return this.reterraforged$fillStart;
	}

	@Shadow
	@Final
	@Mutable
	int cellCountY;
	@Shadow
	@Final
	int cellNoiseMinY;
	@Shadow
	@Final
	int cellHeight;
	@Shadow
	@Final
	int firstNoiseX;
	@Shadow
	@Final
	int firstNoiseZ;
	@Shadow
	@Final
	private Aquifer aquifer;
	@Shadow
	@Final
	private Blender blender;
	@Shadow
	@Final
	private DensityFunctions.BeardifierOrMarker beardifier;
	@Unique
	private int reterraforged$allRows;
	/** One column of cell corners up to the last row that is filled, null while all rows are. */
	@Unique
	@Nullable
	private double[] reterraforged$corners;
	@Unique
	private boolean reterraforged$asked, reterraforged$cornersFilled, reterraforged$ended;

	@Shadow
	protected abstract DensityFunction wrap(DensityFunction function);

	@Override
	public int reterraforged$rowsToFill(RandomState randomState, int rows) {
		this.reterraforged$asked = true;
		if (this.blender != Blender.empty() || !((Object) randomState instanceof RTFRandomState rtfRandomState)) {
			return rows;
		}
		GeneratorContext context = rtfRandomState.generatorContext();
		AirProof proof = rtfRandomState.airProof();
		if (context == null || proof == null) {
			return rows;
		}
		if (rows != this.cellCountY) {
			proof.reportFullHeight(rows + " rows to fill in a noise chunk of " + this.cellCountY);
			return rows;
		}
		if (this.aquifer.getClass() != Aquifer.NoiseBasedAquifer.class) {
			proof.reportFullHeight("unknown aquifer " + this.aquifer.getClass().getName());
			return rows;
		}
		DensityFunction ground = this.wrap(new CellSampler(() -> context.lookup, CellSampler.Field.HEIGHT));
		int filled = NoiseRows.toFill(proof, ground, this.beardifier, ((NoiseBasedAquiferAccessor) this.aquifer).reterraforged$getFluidPicker(),
			QuartPos.toBlock(this.firstNoiseX), QuartPos.toBlock(this.firstNoiseZ), this.cellNoiseMinY * this.cellHeight, rows, this.cellHeight);
		if (filled < rows) {
			this.reterraforged$allRows = rows;
			this.reterraforged$corners = new double[filled + 1];
			this.cellCountY = filled;
		}
		return filled;
	}

	/** Functions fill the array to its end and take the heights from cellCountY, so both end at the same row. */
	@WrapOperation(
		method = "fillSlice",
		at = @At(
			value = "INVOKE",
			target = "Lnet/minecraft/world/level/levelgen/NoiseChunk$NoiseInterpolator;fillArray([DLnet/minecraft/world/level/levelgen/DensityFunction$ContextProvider;)V"
		),
		require = 0
	)
	private void reterraforged$fillCorners(NoiseChunk.NoiseInterpolator interpolator, double[] slice, DensityFunction.ContextProvider heights,
			Operation<Void> original) {
		double[] corners = this.reterraforged$corners;
		if (corners == null) {
			original.call(interpolator, slice, heights);
			return;
		}
		this.reterraforged$cornersFilled = true;
		original.call(interpolator, corners, heights);
		System.arraycopy(corners, 0, slice, 0, corners.length);
	}

	@Inject(
		method = "stopInterpolation",
		at = @At("TAIL")
	)
	private void reterraforged$countAllRows(CallbackInfo callback) {
		if (this.reterraforged$tracker != null) {
			this.reterraforged$tracker.end(WorldGenTracker.Stage.NOISE, this.reterraforged$fillStart, null);
			this.reterraforged$tracker = null;
		}
		this.reterraforged$ended = true;
		if (this.reterraforged$corners != null) {
			this.reterraforged$corners = null;
			this.cellCountY = this.reterraforged$allRows;
		}
	}

	@Override
	@Nullable
	public String reterraforged$missingHook() {
		if (!this.reterraforged$ended) {
			return null;
		}
		if (!this.reterraforged$asked) {
			return "NoiseBasedChunkGenerator.doFill";
		}
		return this.reterraforged$allRows > 0 && !this.reterraforged$cornersFilled ? "NoiseChunk.fillSlice" : null;
	}
}
