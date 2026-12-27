package raccoonman.reterraforged.compat.beard;

import static raccoonman.reterraforged.compat.beard.BeardReach.method;

import java.lang.invoke.MethodHandle;
import java.util.Optional;

import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;
import raccoonman.reterraforged.compat.hooks.OptionalHooks;

/** Moog's lends its iterators and has bands. YUNG's gives fresh iterators and keeps the adaptation in a subpackage. */
final class EnhancedBeard implements BeardReach.Reader {
	private final boolean rewind;
	private final MethodHandle pieces, junctions, box, junction, pieceAdaptation, junctionAdaptation;
	private final MethodHandle size, radius, offset, padding, paddingTop, paddingBottom, band, bandTop;

	EnhancedBeard(String root, String prefix, boolean moogs) throws ReflectiveOperationException {
		String data = root + ".beardifier.EnhancedBeardifierData";
		String piece = root + ".beardifier.EnhancedBeardifierRigid";
		String joint = root + ".beardifier.EnhancedJigsawJunction";
		String adaptation = root + (moogs ? "." : ".adaptations.") + "EnhancedTerrainAdaptation";
		String getPieces = prefix + "_getEnhancedPieceIterator";
		OptionalHooks.requireBeard(prefix, data, getPieces, "()Lit/unimi/dsi/fastutil/objects/ObjectListIterator;");
		this.rewind = moogs;
		this.pieces = method(data, getPieces);
		this.junctions = method(data, prefix + "_getEnhancedJunctionIterator");
		this.box = method(piece, "pieceBoundingBox");
		this.junction = method(joint, "jigsawJunction");
		this.pieceAdaptation = method(piece, "pieceTerrainAdaptation");
		this.junctionAdaptation = method(joint, "pieceTerrainAdaptation");
		this.size = method(adaptation, "getKernelSize");
		this.radius = method(adaptation, "getKernelRadius");
		this.offset = method(adaptation, "getBottomOffset");
		this.padding = method(adaptation, "getPadding");
		this.paddingTop = method(adaptation + "$Padding", "top");
		this.paddingBottom = method(adaptation + "$Padding", "bottom");
		this.band = moogs ? method(adaptation, "getBand") : null;
		this.bandTop = moogs ? method(adaptation + "$Band", "top") : null;
	}

	@Override
	public int endOf(Object beard, int minY, int topY) throws Throwable {
		int pieces = this.end((ObjectListIterator<?>) this.pieces.invoke(beard), true, minY, topY);
		int junctions = this.end((ObjectListIterator<?>) this.junctions.invoke(beard), false, minY, topY);
		return Math.max(pieces, junctions);
	}

	private int end(ObjectListIterator<?> entries, boolean piece, int minY, int topY) throws Throwable {
		if (entries == null) return Integer.MIN_VALUE;
		if (this.rewind) entries.back(Integer.MAX_VALUE);
		int highest = Integer.MIN_VALUE;
		try {
			while (entries.hasNext()) {
				Object entry = entries.next();
				Object adaptation = piece ? this.pieceAdaptation.invoke(entry) : this.junctionAdaptation.invoke(entry);
				Optional<?> band = this.band == null ? Optional.empty() : (Optional<?>) this.band.invoke(adaptation);
				long centre;
				if (piece) {
					var box = (BoundingBox) this.box.invoke(entry);
					if (band.isPresent()) {
						centre = (long) box.minY() + (int) this.bandTop.invoke(band.get());
					} else {
						// A negative bottom padding can raise the top when BoundingBox orders inverted ends.
						Object padding = this.padding.invoke(adaptation);
						long top = (int) this.paddingTop.invoke(padding);
						long bottom = (int) this.paddingBottom.invoke(padding);
						centre = box.maxY() + Math.max(0, top) + Math.max(0, -bottom);
					}
				} else {
					if (band.isPresent()) continue;
					centre = ((JigsawJunction) this.junction.invoke(entry)).getSourceGroundY();
				}
				// Count the whole upper half, even for a carving action and even for an odd kernel.
				long end = centre + (int) (double) this.offset.invoke(adaptation)
					+ (int) this.size.invoke(adaptation) - (int) this.radius.invoke(adaptation);
				if (end < minY || end >= topY) return topY;
				highest = Math.max(highest, (int) end);
			}
			return highest;
		} finally {
			if (this.rewind) entries.back(Integer.MAX_VALUE);
		}
	}
}
