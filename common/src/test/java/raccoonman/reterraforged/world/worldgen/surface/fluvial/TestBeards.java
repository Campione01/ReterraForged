package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.Optional;

import com.finndog.moogs_structures.world.structures.terrainadaptation.EnhancedTerrainAdaptation;
import com.finndog.moogs_structures.world.structures.terrainadaptation.EnhancedTerrainAdaptation.Band;
import com.finndog.moogs_structures.world.structures.terrainadaptation.EnhancedTerrainAdaptation.Padding;
import com.finndog.moogs_structures.world.structures.terrainadaptation.beardifier.EnhancedBeardifierRigid;
import com.finndog.moogs_structures.world.structures.terrainadaptation.beardifier.EnhancedJigsawJunction;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunction.FunctionContext;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.shiroha233.roadweaver.worldgen.road.RoadChunkPlan;
import net.shiroha233.roadweaver.worldgen.road.RoadDensityStamp;
import raccoonman.reterraforged.world.worldgen.densityfunction.MutableFunctionContext;

/** One fixture at a time in the woven game. Write a solid block at the known last height, independently of the readers. */
public final class TestBeards {
	public static ObjectListIterator<EnhancedBeardifierRigid> moogPieces;
	public static ObjectListIterator<EnhancedJigsawJunction> moogJunctions;
	public static final ObjectArrayList<com.yungnickyoung.minecraft.yungsapi.world.structure.terrainadaptation.beardifier.EnhancedBeardifierRigid> yungPieces = new ObjectArrayList<>();
	public static final ObjectArrayList<com.yungnickyoung.minecraft.yungsapi.world.structure.terrainadaptation.beardifier.EnhancedJigsawJunction> yungJunctions = new ObjectArrayList<>();
	public static RoadChunkPlan road;
	/** The list that The Twilight Forest hangs on a beard, null without one. */
	static ObjectArrayList<DensityFunction> forest;
	static int questions;
	private static int lastPiece, lastJunction, lastYung;
	private static boolean higher;

	private TestBeards() {}

	static void reset() {
		questions = 0;
		moogPieces = null;
		moogJunctions = null;
		yungPieces.clear();
		yungJunctions.clear();
		road = null;
		forest = null;
		higher = false;
	}

	static void forest(int... heights) {
		forest = new ObjectArrayList<>();
		for (int y : heights) forest.add(new Block(y));
	}

	private record Block(int y) implements DensityFunction.SimpleFunction {
		@Override public double compute(FunctionContext at) { return block(at, this.y); }
		@Override public double minValue() { return 0; }
		@Override public double maxValue() { return 1.0E6; }
		@Override public KeyDispatchDataCodec<? extends DensityFunction> codec() { throw new UnsupportedOperationException(); }
	}

	private static JigsawJunction at(int y) {
		return new JigsawJunction(0, y, 0, 0, StructureTemplatePool.Projection.RIGID);
	}

	static void moogPiece(int y, boolean band) {
		var shape = new EnhancedTerrainAdaptation(9, -3.75, new Padding(4, 0), band ? Optional.of(new Band(20)) : Optional.empty());
		moogPieces = ObjectArrayList.of(new EnhancedBeardifierRigid(new BoundingBox(0, y, 0, 3, y + 6, 3), shape)).iterator();
		lastPiece = y + (band ? 21 : 11);
		if (band) moogJunctions = ObjectArrayList.of(new EnhancedJigsawJunction(at(y + 60), shape)).iterator();
	}

	static void moogJoint(int y) {
		var shape = new EnhancedTerrainAdaptation(8, -2.5, new Padding(11, 0), Optional.empty());
		moogJunctions = ObjectArrayList.of(new EnhancedJigsawJunction(at(y), shape)).iterator();
		lastJunction = y + 1;
	}

	static void yung(int y, boolean piece) {
		var shape = new com.yungnickyoung.minecraft.yungsapi.world.structure.terrainadaptation.adaptations.EnhancedTerrainAdaptation(
			12, 2.5, new com.yungnickyoung.minecraft.yungsapi.world.structure.terrainadaptation.adaptations.EnhancedTerrainAdaptation.Padding(3, 0));
		if (piece) {
			yungPieces.add(new com.yungnickyoung.minecraft.yungsapi.world.structure.terrainadaptation.beardifier.EnhancedBeardifierRigid(
				new BoundingBox(0, y, 0, 3, y + 5, 3), shape));
			lastYung = y + 15;
		} else {
			yungJunctions.add(new com.yungnickyoung.minecraft.yungsapi.world.structure.terrainadaptation.beardifier.EnhancedJigsawJunction(at(y), shape));
			lastYung = y + 7;
		}
	}

	static void invertedPadding(int y) {
		var shape = new com.yungnickyoung.minecraft.yungsapi.world.structure.terrainadaptation.adaptations.EnhancedTerrainAdaptation(
			8, 0, new com.yungnickyoung.minecraft.yungsapi.world.structure.terrainadaptation.adaptations.EnhancedTerrainAdaptation.Padding(-16, -16));
		yungPieces.add(new com.yungnickyoung.minecraft.yungsapi.world.structure.terrainadaptation.beardifier.EnhancedBeardifierRigid(
			new BoundingBox(0, y, 0, 3, y + 3, 3), shape));
		lastYung = y;
	}

	static void road(int target, boolean changed) {
		road = new RoadChunkPlan(new RoadDensityStamp(target));
		higher = changed;
	}

	private static double block(FunctionContext at, int y) {
		return at.blockY() == y && (at.blockX() & 15) == 15 && (at.blockZ() & 15) == 15 ? 1.0E6 : 0.0;
	}

	public static double moog(FunctionContext at) {
		if (at instanceof MutableFunctionContext) questions++;
		double value = 0;
		if (moogPieces != null && moogPieces.hasNext()) {
			moogPieces.next();
			value += block(at, lastPiece);
			moogPieces.back(Integer.MAX_VALUE);
		}
		if (moogJunctions != null && moogJunctions.hasNext()) {
			if (moogJunctions.next().pieceTerrainAdaptation().getBand().isEmpty()) value += block(at, lastJunction);
			moogJunctions.back(Integer.MAX_VALUE);
		}
		return value;
	}

	public static double yung(FunctionContext at) {
		return yungPieces.isEmpty() && yungJunctions.isEmpty() ? 0 : block(at, lastYung);
	}

	public static double road(FunctionContext at) {
		if (road == null || road.densityStamp().isEmpty()) return 0;
		int target = road.densityStamp().targetY(at.blockX() & 15, at.blockZ() & 15);
		if (higher && at.blockY() == target) return 1.0E6;
		return at.blockY() < target && at.blockY() >= target - 7 ? 1.0E6 : 0;
	}
}
