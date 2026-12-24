package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import java.util.function.LongConsumer;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;

/** A computed REALISTIC result as the editor holds it. The coordinator owns it from the moment the computation hands it over. */
public interface FluvialResult {
	FluvialResultIdentity identity();

	/** Only a result read back and verified independently of both preview frames can be used without them. */
	default boolean verifiedForPublication() { return false; }

	/** Whether island 0 of this result owns the block: a moved spawn anchor keeps the result current only while this holds. */
	boolean ownsAnchor(int x, int z);

	/** The production result may distinguish automatic spawn rules from a player's exact selected point. */
	default boolean acceptsSpawn(FluvialDraft draft) {
		return this.ownsAnchor(draft.anchorX(), draft.anchorZ());
	}

	/** A successful editor preflight selected this canonical primary for the new automatic spawn rule. */
	default void confirmAutomaticSpawn(FluvialDraft draft, String primary) {}

	/** The overlay previews generate with; it must keep answering after its contexts release it. */
	@Nullable
	FluvialOverlay overlay();

	/**
	 * Whether a channel or lake of this result reaches the square of blocks [minX, maxX] x [minZ, maxZ], for preview pixels that
	 * cover many blocks, where a sample at one point would miss narrow rivers.
	 */
	default boolean waterInFootprint(int minX, int minZ, int maxX, int maxZ) {
		return false;
	}

	/** Per-frame water query with caller-owned work accounting and cancellation. Stored results use world block samples at close zoom. */
	default PreviewWater previewWater(Runnable checkCurrent, LongConsumer spend) {
		return (step, minX, minZ, maxX, maxZ) -> {
			checkCurrent.run();
			spend.accept(1);
			return this.waterInFootprint(minX, minZ, maxX, maxZ);
		};
	}

	@Nullable
	default PreviewProjection.Frame previewFacts(PreviewProjection.Identity identity, BooleanSupplier current) {
		return null;
	}

	@FunctionalInterface
	interface PreviewWater {
		boolean water(float step, int minX, int minZ, int maxX, int maxZ);

		/** How much of the water colour the pixel gets, from 0 to 1; a query that only knows water or not gives 0 or 1. */
		default float shade(float step, int minX, int minZ, int maxX, int maxZ) {
			return this.water(step, minX, minZ, maxX, maxZ) ? 1.0F : 0.0F;
		}
	}

	/** The owned box of island 0 (minX, minZ, maxX, maxZ), for fitting the preview to it; null when unknown. */
	@Nullable
	default int[] primaryIslandBox() {
		return null;
	}

	/**
	 * The sampling bounds of island 0 (minX, minZ, maxX, maxZ): its whole computed lattice, the shore and guard band around the
	 * owned land included. Fit Island frames this; null when unknown.
	 */
	@Nullable
	default int[] primarySamplingBox() {
		return null;
	}

	/** The files the datapack carries for this result. */
	FluvialBundle bundle();

	/** Called once, when the result is replaced, discarded or the screen closes. */
	void release();
}
