package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader.OFFSET_X;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader.OFFSET_Z;

/**
 * Composes one block column of a {@link FluvialReader}, whose documentation holds the rules. All scratch lives in the
 * caller's sample. Each phase is a method of its own: water, lakes, reshaped ground and banks are rare, so they stay out of
 * the compiled code of the common dry column, and the first lake or gorge of a session discards only its own phase.
 */
final class ColumnComposer {
    /**
     * Revision 4's rules (sideReach 0): distance from a channel's wetted edge within which every segment gives a bank floor,
     * taken at its level one block upstream: a cell's projection moves at most one block between 4-neighbours, so a dry cell
     * beside a wetted one is never below that cell's water, on steep reaches as well. Revision 5a has the ring instead.
     */
    private static final double RING_BLOCKS = 1.5;

    /** Marks of a support that lead away from the plain ground, base + B(dz). RAISED nodes do so only beside the sea. */
    private static final int SHAPED = StoredForm.SUPPORT_BELT | StoredForm.TERRACE_MASK | StoredForm.DEPOSIT;
    private static final int FLOORS = StoredForm.FLOODPLAIN | StoredForm.FILLED | StoredForm.LAKE;

    // What the ground and channel phases leave in BlockSample.shape for the end of the column.
    static final int LAKE_NEAR = 1;
    private static final int TERRACE = 2;
    private static final int EXCLUSIVE_FLOOR = 4;
    private static final int DEPOSITS = 8;
    private static final int RAISED_COAST = 16;
    private static final int PALEOCHANNEL = 32;
    private static final int DRY_WETLAND = 64;
    private static final int GROOVE = PALEOCHANNEL | DRY_WETLAND;
    static final int VALLEY_SIDE = 128;
    static final int CREEK_SIDE = 256;
    static final int SURVEYED = 512;
    static final int MOVED_RIM = 1024;
    /** Soft ground that a spring has washed out. Its cover follows the slope that is left, like that of any hillside. */
    static final int WASHED = 2048;
    /** The channel search found dry reaches to consider once the height of the meadow is known. */
    private static final int RELICT_NEAR = 4096;
    /** The dry column lost height to the old lake raster, independently of any river cut. */
    static final int RASTER_SHORE_CUT = 8192;

    private ColumnComposer() {}

    // A placement miss is already resolved. Only ordinary reads still need to check a candidate base.
    enum ShoreRead { CHECK_BASE, BEFORE, MARK, RESOLVED, SIDES }

    static void sample(FluvialReader r, int x, int z, double base, BlockSample out, boolean bare, FluvialReader.ShoreTrace trace,
                       boolean withTerraces, boolean withJoins, boolean waterDistance, ShoreRead shoreRead,
                       LakeShoreRefinement.WetColumn shore) {
        sample(r, x, z, base, out, bare, trace, withTerraces, withJoins, waterDistance, shoreRead, shore, null, null, 0, FilterMark.Divide.NONE);
    }

    static void sample(FluvialReader r, int x, int z, double base, BlockSample out, boolean bare, FluvialReader.ShoreTrace trace,
                       boolean withTerraces, boolean withJoins, boolean waterDistance, ShoreRead shoreRead,
                       LakeShoreRefinement.WetColumn shore, RillPlan rills, TileChannels choices, int index,
                       FilterMark.Divides divide) {
        StoredForm.Header h = r.h;
        ReadParameters rp = r.rp;
        reset(out, base, rp.waterSearch);
        if (rp.riverTable) {
            out.edgeLevel = Double.NaN;
            out.ringSegment = -1;
        }

        double u = (x - h.originX) * r.invSpacing;
        double v0 = (z - h.originZ) * r.invSpacing;
        int iu = (int) Math.floor(u);
        int iv = (int) Math.floor(v0);
        // Only a raster miss needs the certificate of an unattached hillslope to keep its dry base.
        if (iu < 0 || iv < 0 || iu >= h.width || iv >= h.height) {
            out.owned = r.unattachedAt(x, z);
            return;
        }
        int tx = iu / StoredForm.TILE;
        int tz = iv / StoredForm.TILE;
        StoredForm.Tile t = r.tiles.tile(tx, tz);
        if (t == null) {
            out.owned = r.unattachedAt(x, z);
            return;
        }
        int ox = tx * StoredForm.TILE - StoredForm.APRON_LO;
        int oz = tz * StoredForm.TILE - StoredForm.APRON_LO;
        int nearX = (int) Math.floor(u + 0.5);
        int nearZ = (int) Math.floor(v0 + 0.5);
        int nearest = (nearZ - oz) * StoredForm.EDGE + (nearX - ox);
        if ((t.flags[nearest] & StoredForm.OWNED) == 0) {
            out.owned = r.unattachedAt(x, z);
            return;
        }
        out.owned = true;
        if (t.alluvium != null) out.alluvium = (t.alluvium[nearest] & 0xff) * StoredForm.ALLUVIUM_QUANTUM;
        var refinedShore = r.adaptiveFacts.lakeShore();
        if (shoreRead == ShoreRead.CHECK_BASE && refinedShore != null && !bare) {
            shore = refinedShore.at(x, z, base);
        }
        boolean basin = rp.lakeEnds && (shoreRead == ShoreRead.RESOLVED || shoreRead == ShoreRead.SIDES);
        if (shore != null && basin) LakeBasin.locate(r, t, x, z, rills, out);
        if (shore != null && (!basin || out.basin.lake[out.basinCell] == shore.lake() + 1)) {
            certifiedLake(r, x, z, base, shore, t, trace, out);
            return;
        }

        double fu = u - iu;
        double fv = v0 - iv;
        int firstRow = (iv - 1 - oz) * StoredForm.EDGE + (iu - 1 - ox);
        int marks = t.support2 == null ? 0 : t.support2[firstRow];
        int flags = RasterStencil.footprintFlags(t.flags, firstRow, out);
        int cell = channelCell(r.v, x, z);
        ChannelWindow picked = shoreRead == ShoreRead.MARK
            ? FilterMark.pick(r, x, z, base, t, firstRow, fu, fv, marks, flags, cell, out, choices, index) : null;
        if (out.absolute) return;
        CubicBSpline.weights(fu, out.wu);
        long zWeights = Double.doubleToRawLongBits(fv);
        if (!out.hasZWeights || out.zWeightBits != zWeights) {
            CubicBSpline.weights(fv, out.wv);
            out.zWeightBits = zWeights;
            out.hasZWeights = true;
        }
        // Placement only, under snow as well. The solver, its rills and the filter mark keep the ground that they were made for.
        // The last block above the sea keeps its cut, which is no deeper there, and so does the coast its outline.
        int thin = (shoreRead == ShoreRead.SIDES || shoreRead == ShoreRead.RESOLVED) && rp.gradedFills && rp.confinedTerrainWrites
            && base >= h.seaLevel + 1 ? ThinCuts.around(r, t, nearest, rills, out) : 0;
        // Leave out a cut, never a lift that the neighbours give the column.
        if (thin != 0 && RasterStencil.interpolate(t.dz, firstRow, out.wu, out.wv) >= 0) thin = 0;
        double support = thin == 0 ? RasterStencil.support(rp, t, nearest, u - nearX, v0 - nearZ)
            : RasterStencil.supportWithout(rp, t, nearest, u - nearX, v0 - nearZ, thin);
        if (out.pointDetail && support > 0.0 && t.landLaid != null) {
            RasterStencil.measureDeposit(t, h.width, firstRow, iu, iv, support, out);
        }
        LakeOutline line = null;
        if (basin && LakeOutline.on(rp)) {
            line = LakeOutline.at(r, t, firstRow, flags, x, z, rills, out);
            out.openShore = line != null && !line.guarded;
            if (line != null && line.guarded && (LakeBasin.near(r, t, firstRow, flags) || line.led(rp))) {
                LakeBasin.locate(r, t, x, z, rills, out);
                // The basin asks the same outline for its own columns.
                LakeOutline.at(r, t, firstRow, flags, x, z, rills, out);
                out.basin.away = line.away();
            }
        } else if (basin && out.basinCell < 0 && LakeBasin.near(r, t, firstRow, flags)) LakeBasin.locate(r, t, x, z, rills, out);
        double hgt;
        double dry;
        if (plain(marks, flags) && !bare && trace == null) {
            hgt = base + RasterStencil.change(RasterStencil.interpolate(t.dz, firstRow, out.wu, out.wv), support);
            dry = hgt;
        } else {
            hgt = shapedGround(r, x, z, base, bare, withTerraces, trace, t, firstRow, marks, flags, support, out,
                shoreRead != ShoreRead.MARK && shoreRead != ShoreRead.BEFORE);
            if (shoreRead != ShoreRead.MARK && !out.openShore && (out.shape & LAKE_NEAR) != 0
                    && lakeWater(r, x, z, base, t, firstRow, fu, fv, trace, out, divide, line)) return;
            dry = out.height;
            out.height = hgt;
        }
        if (out.openShore ? out.outline.wet(r, x, z, base, divide)
                : out.basinCell >= 0 && out.basin.beyond(out.basinCell) && out.outline.under(r, x, z, base, divide)) {
            openLake(r, x, z, base, dry, t, out);
            return;
        }
        // A ground-only read can omit the reported distance, but a dry fill needs the same projection as placement.
        if (dry != hgt) waterDistance = true;
        // Without a lake raster the distance stays at the search limit of the reset.
        if (waterDistance && t.lake != null && (shoreRead != ShoreRead.MARK || cell >= 0 && rp.riverTable)) {
            out.distanceToWater = LakeColumns.lakeDistance(r, t, u, v0, iu, iv, ox, oz, out);
        }
        double spill = hgt;
        double distance = out.distanceToWater;
        int cx = 0, cz = 0;
        if (cell >= 0) {
            cz = cell / r.v.cellsX;
            cx = cell - cz * r.v.cellsX;
            distance = channels(r, x, z, base, hgt, support, t, firstRow, nearest, u - nearX, v0 - nearZ, cell, cx, cz, withJoins,
                waterDistance, shoreRead, picked, out, choices, index);
            if (distance < 0) return;
            hgt = out.height;
        }
        // Finish inside every search, including a wet old arm's shorter apron. The bank and lake floors still win.
        if (dry != spill) {
            double run = Math.min(h.spacing, rp.waterSearch);
            if (r.v.tableIndex) run = Math.min(run, ChannelVectors.OLD_SHORE);
            double share = run > 0 ? Math.min(distance / run, 1.0) : 1.0;
            double change = dry < spill ? Math.min(0, dry - hgt) : dry - spill;
            hgt += change * share;
        }
        if ((out.shape & RELICT_NEAR) != 0) {
            out.shape &= ~RELICT_NEAR;
            hgt = relictGround(r, x, z, hgt, cell, cx, cz, out);
        }
        if (shoreRead == ShoreRead.SIDES && rills != null && rills.isRiverColumnPlan() && !rills.isEmpty()
            && hgt >= h.seaLevel && (out.shape & GROOVE) == 0) {
            hgt = CreekSides.besideRill(r, rills, x, z, hgt, support, t, nearest, u - nearX, v0 - nearZ, out);
        }
        finish(r, x, z, base, hgt, t, firstRow, nearest, (thin & ThinCuts.CENTRE) != 0, fu, fv, bare, withJoins, shoreRead, rills, out, line);
    }

    /**
     * Whether the ground of a column is its base plus the stored change alone. The arguments are the unions of support2's marks
     * and of the flags over the nodes of its support.
     */
    static boolean plain(int marks, int flags) {
        // One test for all marks: each branch of its own would discard the compiled code when a session first takes it.
        return (marks & SHAPED | flags & FLOORS | (marks & StoredForm.RAISED) * (flags & StoredForm.OCEAN)) == 0;
    }

    /** Whether floors, lakes, belts, terraces or deposits have a part in the ground of a column. The arguments as for {@link #plain}. */
    static boolean shaped(int marks, int flags) { return (marks & SHAPED | flags & FLOORS) != 0; }

    /** The answer for a column the overlay does not decide, and the scratch the phases hand on. */
    private static void reset(BlockSample out, double base, double waterSearch) {
        out.exactColumn = null;
        out.basinCell = -1;
        out.height = base;
        out.absolute = false;
        out.correction = 0.0;
        out.landform = BlockSample.NONE;
        out.water = Double.NaN;
        out.bed = Double.NaN;
        out.channelWidth = Double.NaN;
        out.stream = -1;
        out.lake = -1;
        out.resetBenchLake();
        out.relict = -1;
        out.terraceLevel = 0;
        out.entrenched = -1;
        out.cliffBand = false;
        out.floor = Double.NaN;
        out.relative = base;
        out.distanceToWater = waterSearch;
        out.sideCut = 0.0;
        out.sideWide = 0.0;
        out.sideRoof = Double.POSITIVE_INFINITY;
        out.shoulderDistance = 0;
        out.alluvium = 0.0;
        out.columnClass = 0;
        out.waterSegment = -1;
        out.bankSegment = -1;
        out.shape = 0;
        out.openShore = out.shoreNear = out.shapedFloor = false;
        out.bankFloor = Double.NEGATIVE_INFINITY;
        out.seal = Double.NEGATIVE_INFINITY;
        if (out.pointDetail) {
            out.geometrySegment = -1;
            out.geometryParameter = Double.NaN;
            out.depositSource = -1;
            out.laidThickness = 0;
        }
    }

    private static void certifiedLake(FluvialReader r, int x, int z, double base, LakeShoreRefinement.WetColumn shore,
                                      StoredForm.Tile t, FluvialReader.ShoreTrace trace, BlockSample out) {
        if (trace != null) trace.floorUsed = true;
        // A recovered shore already includes the finished fan. Only placement adds the common shelf.
        double bed = !r.rp.lakeEnds && r.rp.c4Hydraulics && r.rp.sameLakeInletBed
            ? LakeColumns.sameLakeInletBed(r, x, z, shore.lake(), shore.level(), shore.bed(), t, out) : shore.bed();
        if (out.basinCell >= 0) bed = out.basin.shelf(r, t, x, z, out.basinCell, shore.level(), bed);
        wetted(out, base, bed, shore.level(), BlockSample.LAKE);
        out.lake = shore.lake();
    }

    /**
     * Ground of a shaped column. Returns the reference for channels and leaves the dry grade in out.height.
     * The pre-filter mark and survey always see the original spill surface.
     */
    private static double shapedGround(FluvialReader r, int x, int z, double base, boolean bare, boolean withTerraces,
                                       FluvialReader.ShoreTrace trace, StoredForm.Tile t, int firstRow, int marks, int flags,
                                       double support, BlockSample out, boolean placing) {
        StoredForm.Header h = r.h;
        ReadParameters rp = r.rp;
        double[] wu = out.wu;
        double[] wv = out.wv;
        byte[] flags2 = t.flags2;
        short[] belt = (marks & StoredForm.SUPPORT_BELT) == 0 ? null : t.beltCorrection;
        boolean terrace = support > 0.0 && withTerraces && (marks & StoredForm.TERRACE_MASK) != 0;
        double strength = terrace && h.terraceDrainage != null ? h.terraceDrainage.strength(x, z) : 1.0;
        boolean partialTerrace = strength > 0.0 && strength < 1.0;
        boolean exclusiveFloor = false;
        boolean raised = (marks & StoredForm.RAISED) != 0;
        boolean deposits = support > 0.0 && !bare && (marks & StoredForm.DEPOSIT) != 0;
        int floorMask = (deposits ? StoredForm.DEPOSIT : 0) | (terrace && strength > 0.0 ? StoredForm.TERRACE_MASK : 0);
        // Revision 5b: a block whose base is at or above sea level takes no sea node's dz (its shoal): shoals build no beach.
        boolean dryBase = raised && (bare || base >= h.seaLevel);
        boolean coastal = (flags & StoredForm.OCEAN) != 0;
        double dzq = belt == null && !(dryBase && coastal) ? RasterStencil.interpolate(t.dz, firstRow, wu, wv)
            : RasterStencil.correctedRise(t, belt, dryBase, firstRow, wu, wv);
        double floorW = 0.0;
        double plainWeight = 0.0, plainHeight = 0.0;
        double lakeW = 0.0;
        boolean meadow = (flags & StoredForm.FILLED) != 0 && placing && rp.gradedFills && rp.confinedTerrainWrites
            && support > 0.0 && base >= h.seaLevel && flags2 != null;
        double fillWeight = 0.0, fillHeight = 0.0, fillRise = 0.0;
        if ((flags & FLOORS) != 0 || floorMask != 0) {
            for (int b = 0; b < 4; b++) {
                int row = firstRow + b * StoredForm.EDGE;
                for (int a = 0; a < 4; a++) {
                    int e = row + a;
                    int f = t.flags[e];
                    boolean ordinaryFloor = (f & (StoredForm.FLOODPLAIN | StoredForm.FILLED)) != 0;
                    if (ordinaryFloor || (floorMask != 0 && (flags2[e] & floorMask) != 0)) {
                        double weight = wv[b] * wu[a];
                        floorW += weight;
                        // A dry depression rejected as a lake needs a spill height for routing, not a wall up to it.
                        // A channel knot also controls dry columns beside its actual wetted strip.
                        if (meadow && dryFill(t, e)) {
                            double laid = t.landLaid == null ? 0.0 : t.landLaid[e];
                            fillWeight += weight;
                            fillHeight += weight * (t.zFinal[e] * StoredForm.Z_QUANTUM - laid);
                            fillRise += weight * Math.max(0.0, t.dz[e] * StoredForm.DZ_QUANTUM - laid);
                            continue;
                        }
                        if ((f & StoredForm.FLOODPLAIN) != 0) {
                            plainWeight += weight;
                            plainHeight += weight * t.zFinal[e];
                        }
                        if (partialTerrace && !ordinaryFloor && weight > 0.0
                            && (!deposits || (flags2[e] & StoredForm.DEPOSIT) == 0)) {
                            exclusiveFloor = true;
                        }
                    }
                    if ((f & StoredForm.LAKE) != 0) lakeW += wv[b] * wu[a];
                }
            }
        }
        double dz = RasterStencil.change(dzq, support);
        double dryW = (floorW - fillWeight) * support;
        floorW *= support;
        if (trace != null) {
            trace.tile = t;
            trace.firstRow = firstRow;
            trace.coastal = coastal;
            trace.raised = raised;
            trace.oceanExcluded = dryBase;
            trace.floorUsed = floorW > 0.0;
            trace.dz = dz;
        }
        double hgt = base + dz;
        // Subtract the same land deposit from both surfaces that the floor rule can blend.
        double laidHeight = 0.0;
        if (bare && support > 0.0 && t.landLaid != null) {
            laidHeight = RasterStencil.interpolate(t.landLaid, firstRow, wu, wv) * support;
            hgt -= laidHeight;
        }
        double dry = hgt;
        if (fillWeight > 0.0) {
            double depth = fillHeight / fillWeight - base;
            double lift = Math.min(fillRise, fillWeight * meadowLift(depth, h.spacing));
            dry -= support * (fillRise - lift);
        }
        double zf = Double.NaN;
        if (floorW > 0.0 || lakeW > 0.0) {
            zf = RasterStencil.interpolate(t.zFinal, firstRow, wu, wv) * StoredForm.Z_QUANTUM;
            if (dryBase) zf -= (coastal ? RasterStencil.shoal(t, firstRow, wu, wv) : 0.0) * StoredForm.DZ_QUANTUM + laidHeight;
        }
        if (floorW > 0.0) {
            // In a narrow spillway the full stencil also samples the high
            // sides. The floodplain's share of the reference cannot exceed
            // the contribution of its own controls. Apply one reference to
            // cuts and lifts alike, so a low point and its drainage path see
            // the same surface. Water keeps the original bed reference.
            double target = zf;
            if (rp.c4Hydraulics && plainWeight > 0) {
                double excess = plainWeight * (zf + laidHeight) - plainHeight * StoredForm.Z_QUANTUM;
                target -= Math.max(0, excess);
            }
            hgt = floor(rp, hgt, target, floorW);
            if (fillWeight == 0.0) dry = hgt;
            else if (dryW > 0.0) dry = floor(rp, dry, target, dryW);
        }
        out.shape = (lakeW > 0.0 ? LAKE_NEAR : 0) | (terrace ? TERRACE : 0) | (exclusiveFloor ? EXCLUSIVE_FLOOR : 0)
            | (deposits ? DEPOSITS : 0) | (raised && coastal && !bare ? RAISED_COAST : 0);
        out.plannedHeight = zf;
        out.terraceStrength = strength;
        out.height = dry;
        return hgt;
    }

    private static double floor(ReadParameters rp, double hgt, double target, double weight) {
        double w = Math.min(1.0, weight * 1.5);
        double damped = hgt + w * (1.0 - rp.floorDetailKeep) * (target - hgt);
        // A planed floodplain buries hollows left by the tile filters below the solver's surface.
        if (hgt < target) damped = Math.max(damped, hgt + w * (target - rp.floorHollowDepth - hgt));
        return damped;
    }

    // The filtered ground itself ends the skirt. Meet it tangentially over the last block of depth.
    // A quarter-cell of alluvium at most: the half-cell fade to unaltered ground has twice that run.
    private static double meadowLift(double depth, double spacing) {
        if (depth <= 0.0) return 0.0;
        double rise = spacing * 0.25;
        return rise * depth * depth / ((depth + rise) * (depth + 1.0));
    }

    private static boolean dryFill(StoredForm.Tile t, int e) {
        return (t.flags[e] & ~StoredForm.CHANNEL) == (StoredForm.OWNED | StoredForm.FILLED)
            && (t.flags2[e] & ~(StoredForm.RAISED | StoredForm.DEPOSIT)) == StoredForm.WRITE_SUPPORT && t.dz[e] > 0;
    }

    /** Blocks that the floor of a dry hollow lies under its stored height, the most of the four nodes round a place. 0 elsewhere. */
    static double hollowBelow(StoredForm form, double x, double z) {
        var h = form.header;
        int i = (int) Math.floor((x - h.originX) / h.spacing), j = (int) Math.floor((z - h.originZ) / h.spacing);
        if (!h.read.confinedTerrainWrites || i < 0 || j < 0 || i + 1 >= h.width || j + 1 >= h.height) return 0.0;
        double below = 0.0;
        for (int b = j; b <= j + 1; b++) {
            for (int a = i; a <= i + 1; a++) {
                var t = form.tiles[b / StoredForm.TILE * h.tilesX + a / StoredForm.TILE];
                int e = (b % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + a % StoredForm.TILE + StoredForm.APRON_LO;
                if (t == null || t.flags2 == null || !dryFill(t, e)) continue;
                double depth = t.dz[e] * StoredForm.DZ_QUANTUM - (t.landLaid == null ? 0.0 : t.landLaid[e]);
                below = Math.max(below, depth - meadowLift(depth, h.spacing));
            }
        }
        return below;
    }

    /** True when a lake wets this column; {@code out} is then complete. */
    private static boolean lakeWater(FluvialReader r, int x, int z, double base, StoredForm.Tile t, int firstRow, double fu, double fv,
                                     FluvialReader.ShoreTrace trace, BlockSample out, FilterMark.Divides divide, LakeOutline line) {
        ReadParameters rp = r.rp;
        int wet = out.basinCell >= 0 ? out.basin.wet(r, out.basinCell, x, z, base, divide)
            : LakeColumns.lakeWet(r, t, firstRow + StoredForm.EDGE + 1, fu, fv);
        if (wet < 0) return false;
        double level = r.v.lakeLevel[wet];
        if (out.basinCell < 0 && rp.lakeStrip > 0.0 && LakeColumns.lowerChannelNear(r, x, z, level, out)) return false;
        if (trace != null) trace.floorUsed = true;
        double bed = Math.min(out.plannedHeight, level - rp.edgeDepth);
        if (out.basinCell >= 0) {
            // Only placement bound a line for this reader and column. The survey keeps its own floor.
            if (line != null) bed = Math.min(line.entered(r, x, z, wet, bed), level - rp.edgeDepth);
            bed = out.basin.shelf(out.basinCell, level, bed);
            if (line != null && line.at(x, z)) {
                bed = line.sunk(r, x, z, wet, bed, out.height - out.filtered);
                out.basin.away *= line.loose();
            }
        } else if (rp.lakeEnds) bed = LakeEnds.shelf(r, t, firstRow + StoredForm.EDGE + 1, fu, fv, wet, level, bed);
        bed = lakeBed(r, x, z, t, wet, level, bed, out);
        if (out.basinCell >= 0 && rp.softWaters && bed < level) {
            bed = out.basin.relief(r, t, x, z, out.basinCell, level, bed);
        }
        lakeSurface(out, base, bed, level, wet, rp.lakeEnds);
        return true;
    }

    // A lake clear of every other water, or a hollow beyond its line. Its floor is the ground that would
    // stand here without it, and only a fan or the mud before a river has a relief of its own.
    private static void openLake(FluvialReader r, int x, int z, double base, double ground, StoredForm.Tile t, BlockSample out) {
        LakeOutline line = out.outline;
        double level = line.level;
        if (out.basin == null) out.basin = new LakeBasin();
        out.basin.fanCover = 0;
        double bed = line.floor(r, x, z, ground, out.filtered, (out.shape & LAKE_NEAR) == 0 ? Double.NaN : out.plannedHeight);
        bed = lakeBed(r, x, z, t, line.lake, level, bed, out, out.basin);
        if (bed < level) bed = out.basin.openRelief(x, z, level, line, bed);
        lakeSurface(out, base, bed, level, line.lake, true);
    }

    private static void lakeSurface(BlockSample out, double base, double bed, double level, int lake, boolean fan) {
        if (!fan || bed < level) {
            wetted(out, base, bed, level, BlockSample.LAKE);
            out.lake = lake;
            return;
        }
        out.landform = BlockSample.BANK;
        out.height = out.relative = bed;
        out.correction = bed - base;
        out.absolute = true;
        out.floor = level;
        out.distanceToWater = 1.0;
        out.columnClass = ColumnClass.of(ColumnClass.GRAIN_FINE_SAND, ColumnClass.PLACE_BAR, ColumnClass.BAND_WET_EDGE, 4);
    }

    static double lakeBed(FluvialReader r, int x, int z, StoredForm.Tile tile, int lake, double level, double bed, BlockSample out) {
        return lakeBed(r, x, z, tile, lake, level, bed, out, out.basinCell >= 0 ? out.basin : null);
    }

    /** @param placed takes the cover of the fan, null before placement */
    private static double lakeBed(FluvialReader r, int x, int z, StoredForm.Tile tile, int lake, double level, double bed, BlockSample out,
                                  LakeBasin placed) {
        ReadParameters rp = r.rp;
        int first = rp.lakeEnds ? LakeEnds.firstAtLevel(r, level) : -1;
        if (first >= 0) bed = LakeOutletSill.bed(r, tile, x, z, lake, level, bed, first, placed != null);
        if (LakeOutline.on(rp)) {
            bed = LakeInflow.along(r, x, z, lake, level, bed, tile, out);
        } else if (rp.sameLakeInletBed) {
            bed = LakeColumns.sameLakeInletBed(r, x, z, lake, level, bed, tile, out);
        }
        return first >= 0 ? LakeEnds.deltaBed(r, tile, x, z, lake, level, bed, first, rp.softWaters ? placed : null) : bed;
    }

    /** The cell of the channel index that holds block (x, z), or -1 when no segment can reach the block. */
    static int channelCell(ChannelVectors v, int x, int z) {
        int cx = (int) Math.floor((x - v.indexOriginX) / ChannelVectors.INDEX_CELL);
        int cz = (int) Math.floor((z - v.indexOriginZ) / ChannelVectors.INDEX_CELL);
        if (cx < 0 || cz < 0 || cx >= v.cellsX || cz >= v.cellsZ) return -1;
        int c = cz * v.cellsX + cx;
        return v.cellStart[c] < v.cellStart[c + 1] ? c : -1;
    }

    /**
     * Channels: the nearest segment relative to its wetted half-width decides wetting, level and the relative bank blend.
     * Bank floors: per stream its nearest segment, plus every segment within RING_BLOCKS of its wetted edge.
     * Revision 5a (sideReach > 0): per stream the bank floor of its segment nearest by wetted edge, from the smoothed long
     * profile; the ring floor after the loop from the wetted 4-neighbours' own levels; the valley side from the nearest
     * segment and, where the width grows within reach, the wider ones within their cap, the largest lowering of all.
     * Returns -1 for a finished column. On dry ground return the distance before a strip can move the reported
     * edge to a scar or watering place. Those local offsets can end well inside the search radius.
     */
    private static double channels(FluvialReader r, int x, int z, double base, double hgt, double support, StoredForm.Tile t,
                                    int firstRow, int nearest, double offsetX, double offsetZ, int cell, int cx, int cz, boolean withJoins,
                                    boolean waterDistance, ShoreRead shoreRead, ChannelWindow picked, BlockSample out,
                                    TileChannels choices, int index) {
        boolean sides = shoreRead == ShoreRead.SIDES;
        boolean marking = shoreRead == ShoreRead.MARK;
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        int[] streamAt = r.streamAt;
        boolean[] dryAt = r.dryAt;
        boolean side = rp.sideReach > 0.0;
        boolean section = side && r.sections;
        boolean ordinarySides = !section || !dryPath(rp);
        double floorAbs = Double.NEGATIVE_INFINITY;
        int bestQ = -1;
        double bestNd = Double.POSITIVE_INFINITY;
        double bestT = 0.0;
        double bestD = 0.0;
        double bestHw = 0.0;
        int edgeQ = -1;
        double edgeE = Double.POSITIVE_INFINITY;
        double edgeT = 0.0;
        double edgeW = 0.0;
        boolean manyCandidates = false;
        double channelDistance = rp.waterSearch;
        boolean gorgeCandidates = r.gorgeCells != null && r.gorgeCells[cell];
        int source = -1;
        double sourceT = 0;
        boolean replay = !marking && choices != null && choices.known(index);
        ChannelWindow window = picked;
        if (replay && !ordinarySides && choices.empty(index)) {
            beginChannels(t, firstRow, out);
            DryBankCut.begin(out, hgt);
            if (dryAt != null) out.shape |= RELICT_NEAR;
            out.height = hgt;
            return out.distanceToWater;
        }
        if (side || rp.softWaters) {
            // A wet block needs nothing else from the channels around it, not even the lake at the head of one of them.
            double nd;
            if (replay) nd = choices.replay(index, r, x, z, out);
            else if (picked != null) nd = ChannelWindow.edges(out).choice.ratio;
            else if (side) {
                window = ChannelWindow.at(r, x, z, cell, out, sides);
                nd = window.nearestWater(r, x, z, out);
                if (marking && choices != null) choices.fixed(index, window, nd, out);
            } else nd = RiverChoice.scan(r, x, z, out, true).publish(out);
            if (rp.softWaters) {
                // Save the original projection before the ring borrows the choice. Only newly reached
                // land needs room for the swing. A lake or sea floor is already under water.
                RiverChoice owner = ChannelWindow.edges(out).choice;
                source = owner.segment;
                sourceT = owner.parameter;
                if (nd < 1 && owner.expansion() && hgt >= r.h.seaLevel && hgt < v.water[source] - 2
                        && Math.floor(hgt) < Math.floor((float) r.effectiveLevel(source, sourceT)) - 2) {
                    nd = 1;
                    out.waterSegment = -1;
                    out.channelWidth = Double.NaN;
                }
            }
            // A named dry feature still owns its ground. An old safety lift can move.
            if (nd < 1 && rp.softWaters && shoreRead != ShoreRead.BEFORE && !marking
                    && !r.adaptiveFacts.blockFacts().columns.isEmpty()) {
                boolean fixed = r.readBankSurvey(x, z, out);
                if (fixed && sides) {
                    nd = 1;
                    out.waterSegment = -1;
                    out.channelWidth = Double.NaN;
                }
            }
            if (nd < 1.0) {
                if (marking && rp.softWaters && base < r.h.seaLevel && hgt < r.h.seaLevel
                        && RiverEdges.active(r, out.waterSegment) && MouthFans.needsFloor(r, out.waterSegment, out.waterParameter)) {
                    wetChannel(r, x, z, base, hgt, out.waterSegment, out.waterParameter, nd, gorgeCandidates, out);
                } else if (marking) FilterMark.channel(r, x, z, base, hgt, out.waterSegment, out.waterParameter, nd, out);
                else wetChannel(r, x, z, base, hgt, out.waterSegment, out.waterParameter, nd, gorgeCandidates, out);
                // A dry lift on the old bank would put its crest back over the new bed.
                if (t.joins != null && withJoins && ((out.shape & MOVED_RIM) == 0 || out.landform != BlockSample.CHANNEL)) {
                    t.joins.apply(x, z, base, out);
                }
                return -1;
            }
            // Channels shape no ground below the sea, and nobody has asked how far their water is.
            if (!waterDistance && hgt < r.h.seaLevel && base < r.h.seaLevel) {
                out.height = hgt;
                return out.distanceToWater;
            }
        }
        beginChannels(t, firstRow, out);
        double original = hgt;
        if (!ordinarySides) {
            if (window == null) window = ChannelWindow.at(r, x, z, cell, out, sides);
            if (marking && window.beyondBanks(r, hgt)) {
                if (window.hasRelict()) out.shape |= RELICT_NEAR;
                out.height = hgt;
                return out.distanceToWater;
            }
            if (marking && support > 0 && (out.shape & (LAKE_NEAR | TERRACE | EXCLUSIVE_FLOOR | RAISED_COAST)) == 0
                    && window.highBank(r, x, z, hgt, nearest, offsetX, offsetZ, out)) return out.distanceToWater;
            boolean located = replay && choices.seedBank(index, r, window, out);
            if (sides && (support > 0 || rp.gradedFills) && window.withinReach()) {
                if (!located) window.locateBank(r, x, z, out);
                short cover = out.columnClass;
                window.shapeSide(r, t, x, z, hgt, out);
                // Beyond the mark a side counts once it takes a block. Less than that would only change the rules of the rim.
                if (support <= 0 && (out.shape & VALLEY_SIDE) != 0 && out.sideShare * out.sideWide < 1) {
                    out.shape &= ~(VALLEY_SIDE | CREEK_SIDE);
                    out.sideShare = Double.POSITIVE_INFINITY;
                    out.sideWide = 0;
                    out.shoulderDistance = 0;
                    out.columnClass = cover;
                }
                if (rp.headHollows) HeadHollow.shape(r, window, t.flags[nearest], x, z, hgt, out);
            }
            if ((out.shape & VALLEY_SIDE) == 0 || (out.sideShare < 1 || rp.confinedTerrainWrites) && !window.groundOnly()
                    && !(located && choices.bounds(index, hgt, out))) {
                window.measureDry(r, x, z, hgt, out, marking ? choices : null, index);
            }
            double edge = window.nearestEdge;
            if (waterDistance) out.distanceToWater = Math.min(Math.min(rp.waterSearch, edge), out.distanceToWater);
            double distance = out.distanceToWater;
            if (window.nearest >= 0) {
                if (!window.includesNearest() && nearerEdge(r, x, z, cell, cx, cz, window.nearest, edge,
                        window.nearestWidth, out)) edge = Double.POSITIVE_INFINITY;
                double ring = choices != null && rp.softWaters && rp.riverTable
                    ? choices.ring(index, r, x, z, t, window, out, marking)
                    : out.candidateCount == 0 ? Double.NEGATIVE_INFINITY : ringWater(r, x, z, t, window.crowded, out, null);
                hgt = sideBanks(r, x, z, hgt, support, t, nearest, offsetX, offsetZ, window.nearest, window.nearestT, edge,
                    window.nearestWidth, floorAbs, ring, out);
                if (rp.riverTable) hgt = DryBankCut.strip(r, x, z, window.nearest, window.nearestT,
                    edge, window.nearestWidth, original, hgt, t.flags[nearest], out);
                if (rp.riverTable && Double.isFinite(out.water)) {
                    return recess(r, x, z, base, hgt, t, withJoins, source, sourceT, shoreRead, out) ? -1 : distance;
                }
            }
            if (window.hasRelict()) out.shape |= RELICT_NEAR;
            out.height = hgt;
            return distance;
        }
        out.softBankSupport = softBank(t, nearest, support, dryPath(rp), out.shape);
        if (section) DryBankCut.begin(out, hgt);
        int streamEnd = -1;
        double nearE = Double.POSITIVE_INFINITY;
        double nearWl = 0.0;
        double nearBank = 0.0;
        double nearS = 1.0;
        double ringFloor = Double.NEGATIVE_INFINITY;
        int nearQ = -1;
        double wideW = 0.0;
        double nearT = 0.0;
        double nearW = 0.0;
        int streamFrom = v.cellStart[cell];
        for (int k = v.cellStart[cell], e = v.cellStart[cell + 1]; k < e; k++) {
            int q = v.cellSegment[k];
            if (!r.inOrdinaryCell(q, cx, cz)) continue;
            if (dryAt != null && dryAt[q]) continue;
            if (q >= streamEnd) {
                if (!side) floorAbs = Math.max(floorAbs, streamFloor(nearWl, nearBank, nearS, ringFloor));
                else if (nearQ >= 0 && ChannelBanks.sideAt(r, nearQ, nearE, nearW, wideW, hgt, gorgeCandidates)) {
                    floorAbs = Math.max(floorAbs, ChannelBanks.streamSide(r, nearQ, nearT, nearE, nearW, wideW, hgt, x, z,
                        cx, cz, streamFrom, k, gorgeCandidates, out));
                }
                streamEnd = v.start[r.streamOf(q) + 1];
                nearE = Double.POSITIVE_INFINITY;
                nearS = 1.0;
                ringFloor = Double.NEGATIVE_INFINITY;
                nearQ = -1;
                wideW = 0.0;
                streamFrom = k;
            }
            double x0 = v.x[q];
            double z0 = v.z[q];
            double ex = v.x[q + 1] - x0;
            double ez = v.z[q + 1] - z0;
            double len2 = ex * ex + ez * ez;
            double tt = projectionT(x - x0, z - z0, ex, ez, len2);
            double px = x0 + tt * ex - x;
            double pz = z0 + tt * ez - z;
            double d = Math.sqrt(px * px + pz * pz);
            double w = RiverSection.width(v, q, tt);
            double hw = RiverSection.halfWidth(w, rp.minHalfWidth);
            if (d - hw > ChannelVectors.OLD_SHORE && RiverSection.oldChannel(r, q)) continue;
            double edgeDist = rp.softWaters ? RiverEdges.outside(r, q, tt, x, z, d, w, out) : d - hw;
            // The older bank blend also needs the dry winner.
            if (!side) {
                double nd = rp.softWaters ? 1 + edgeDist / hw : d / hw;
                if (nd < bestNd) {
                    bestNd = nd;
                    bestQ = q;
                    bestT = tt;
                    bestD = rp.softWaters ? hw + edgeDist : d;
                    bestHw = hw;
                    if (nd < 1.0) out.channelWidth = w;
                }
            }
            if (waterDistance && edgeDist < channelDistance) channelDistance = Math.max(0.0, edgeDist);
            if (side && d < RiverEdges.ring(r, q, rp.riverTable)) {
                if (out.candidateCount < out.candidates.length) out.candidates[out.candidateCount++] = q;
                else manyCandidates = true;
            }
            if (edgeDist >= 0) {
                if (side) {
                    // Revision 5a: a segment further than its own cap takes no part, so a stream's nearest segment is the
                    // same in every index cell (the index lists a segment for all blocks within that cap).
                    double cap = RiverSection.sideReach(r, q, w);
                    if (edgeDist < cap) {
                        if (section) DryBankCut.include(r, x, z, q, tt, edgeDist, hgt, cap, out);
                        if (w > wideW) wideW = w;
                        if (edgeDist < nearE) {
                            nearE = edgeDist;
                            nearQ = q;
                            nearT = tt;
                            nearW = w;
                        }
                    }
                } else {
                    double s = edgeDist / blendZone(r, q, w);
                    if (edgeDist < nearE) {
                        nearE = edgeDist;
                        nearS = s;
                        nearWl = v.water[q] + tt * (v.water[q + 1] - v.water[q]);
                        nearBank = RiverSection.sealRise(r, q, tt, x, z, hgt - nearWl);
                    }
                    if (edgeDist < RING_BLOCKS && s < 1.0) {
                        double up = len2 > 0.0 ? Math.max(0.0, tt - 1.01 / Math.sqrt(len2)) : 0.0;
                        double wl = v.water[q] + up * (v.water[q + 1] - v.water[q]);
                        double bank = RiverSection.sealRise(r, q, tt, x, z, hgt - wl);
                        ringFloor = Math.max(ringFloor, wl + bank * (1.0 - s));
                    }
                }
                if (edgeDist < edgeE) {
                    edgeE = edgeDist;
                    edgeQ = q;
                    edgeT = tt;
                    edgeW = w;
                }
            }
        }
        if (bestQ >= 0 && bestNd < 1.0) {
            if (marking) FilterMark.channel(r, x, z, base, hgt, bestQ, bestT, bestNd, out);
            else wetChannel(r, x, z, base, hgt, bestQ, bestT, bestNd, gorgeCandidates, out);
            if (t.joins != null && withJoins) t.joins.apply(x, z, base, out);
            return -1;
        }
        if (waterDistance) out.distanceToWater = Math.min(channelDistance, out.distanceToWater);
        double distance = out.distanceToWater;
        if (!side) {
            if (!rp.c4Hydraulics) out.bankFloor = Math.max(floorAbs, streamFloor(nearWl, nearBank, nearS, ringFloor));
            if (bestQ >= 0) hgt = bankBlend(r, x, z, hgt, support, bestQ, bestT, bestD - bestHw, out);
        } else if (edgeQ >= 0) {
            if (nearQ >= 0 && ChannelBanks.sideAt(r, nearQ, nearE, nearW, wideW, hgt, gorgeCandidates)) {
                floorAbs = Math.max(floorAbs, ChannelBanks.streamSide(r, nearQ, nearT, nearE, nearW, wideW, hgt, x, z,
                    cx, cz, streamFrom, v.cellStart[cell + 1], gorgeCandidates, out));
            }
            double ring = out.candidateCount > 0 ? ringWater(r, x, z, t, manyCandidates, out, null) : Double.NEGATIVE_INFINITY;
            hgt = sideBanks(r, x, z, hgt, support, t, nearest, offsetX, offsetZ, edgeQ, edgeT, edgeE, edgeW, floorAbs, ring, out);
        }
        if (rp.riverTable) hgt = DryBankCut.strip(r, x, z, edgeQ, edgeT, edgeE, edgeW, original, hgt, t.flags[nearest], out);
        if (rp.riverTable && Double.isFinite(out.water)) {
            return recess(r, x, z, base, hgt, t, withJoins, source, sourceT, shoreRead, out) ? -1 : distance;
        }
        if (dryAt != null) out.shape |= RELICT_NEAR;
        out.height = hgt;
        return distance;
    }

    private static boolean recess(FluvialReader r, int x, int z, double base, double bed, StoredForm.Tile tile,
                                  boolean withJoins, int source, double sourceT, ShoreRead shoreRead, BlockSample out) {
        if (r.rp.softWaters) {
            // A cut outside the voted outline needs a wet face in the existing ring.
            if (r.rp.sideReach > 0 && !Double.isFinite(out.seal)) {
                out.height = out.water;
                out.water = Double.NaN;
                out.waterSegment = -1;
                out.sideCut = Math.max(0, out.sideCut - 1);
                out.landform = BlockSample.BANK;
                return false;
            }
            if (shoreRead != ShoreRead.BEFORE && shoreRead != ShoreRead.MARK && (out.shape & SURVEYED) == 0
                    && !r.adaptiveFacts.blockFacts().columns.isEmpty()) {
                r.readBankSurvey(x, z, out);
            }
            // The bank it was a moment ago can have been a shelf.
            out.columnClass &= ~ColumnClass.RUN;
            out.water = recessLevel(r, x, z, source, sourceT, out);
            bed = ColumnClass.running(out.columnClass) ? Riffle.shallow(out.water) : out.water - 1;
        }
        wetted(out, base, bed, out.water, BlockSample.CHANNEL);
        chosenGeometry(out, out.waterSegment, out.waterParameter);
        if (tile.joins != null && withJoins && (out.shape & MOVED_RIM) == 0) tile.joins.apply(x, z, base, out);
        return true;
    }

    // The strip picks a bank by edge distance. On a bend that can be an earlier chord.
    // The lake divide and the placed cut need the same falling front at the winning station.
    static double recessLevel(FluvialReader r, int x, int z, int source, double sourceT, BlockSample out) {
        int stream = r.streamOf(out.waterSegment);
        if (source > out.waterSegment && r.streamOf(source) == stream) {
            out.waterSegment = source;
            out.waterParameter = sourceT;
        }
        int q = out.waterSegment;
        double t = out.waterParameter;
        double row = RiverSection.row(r.v, r.arcAt, stream, q, t);
        double across = RiverSection.offset(r.v, q, t, x, z);
        if (!RiverSill.notch(r, stream, row, across, out) && r.rp.riffleFronts
                && RiffleFront.move(r, stream, row, across, x, z, out) == Riffle.RUN) {
            out.columnClass = ColumnClass.run(ColumnClass.GRAIN_COARSE_GRAVEL, 0);
        }
        return r.effectiveLevel(out.waterSegment, out.waterParameter);
    }

    private static void beginChannels(StoredForm.Tile t, int firstRow, BlockSample out) {
        out.candidateCount = 0;
        out.sideMost = 0.0;
        out.sideShare = Double.POSITIVE_INFINITY;
        out.floorTop = Double.NEGATIVE_INFINITY;
        out.floorE = 0.0;
        out.floorStream = -1;
        if (out.rockTile != t) out.supportCenter = -1;
        out.rockTile = t;
        out.rockRow = firstRow;
        out.rockHard = t.rock == null ? 0.0 : -1.0;
    }

    /**
     * Whether dry ground beside water is cut by the sections of all rivers around it. Both modes do so in a landmass with a river table;
     * without one only the full mode does.
     */
    private static boolean dryPath(ReadParameters rp) {
        return rp.c4Hydraulics || rp.riverTable;
    }

    /** Whether a valley side at this column lies in the soft ground of a floodplain: read by the sides of the segments only. */
    private static boolean softBank(StoredForm.Tile t, int nearest, double support, boolean dryPath, int shape) {
        return support > 0.0 && dryPath && (shape & LAKE_NEAR) == 0
            && (t.flags[nearest] & (StoredForm.FLOODPLAIN | StoredForm.FILLED | StoredForm.WALL)) == StoredForm.FLOODPLAIN
            && (t.flags2 == null || (t.flags2[nearest] & (StoredForm.TERRACE_MASK | StoredForm.ENTRENCHED)) == 0);
    }

    /** The bed and level of a block that segment q wets, {@code nd} half-widths from its line at parameter {@code t}. */
    private static void wetChannel(FluvialReader r, int x, int z, double base, double hgt, int q, double t, double nd, boolean gorgeCandidates,
                                   BlockSample out) {
        ChannelVectors v = r.v;
        // Revision 4: within a bend run the level is the run's downstream one; near a vertex a block on the inner side
        // projects behind its downstream neighbour, and a sloped level there would rise from one block to the next.
        double wl = r.effectiveLevel(q, t);
        byte kind = r.kindAt == null ? ChannelVectors.KIND_ACTIVE : r.kindAt[q];
        int stream = r.streamOf(q);
        out.stream = stream;
        double at = 0, across = 0, bed;
        if (v.table != null && kind == ChannelVectors.KIND_ACTIVE) {
            // A notch can move the water station. The pool follows the original section.
            at = RiverSection.row(v, r.arcAt, stream, q, t);
            across = RiverSection.offset(v, q, t, x, z);
            RiverEdges banks = r.rp.softWaters ? ChannelWindow.edges(out).choice.banks(r) : null;
            if (RiverSection.classify(r, q, t, x, z, base, hgt, wl, nd, at, across, out, banks)) {
                // A dry spur has its own gravel even when the submerged row is sand or mud.
                if (r.rp.softWaters && ColumnClass.place(out.columnClass) == ColumnClass.PLACE_RIFFLE
                        && !ColumnClass.raisedBoulder(out.columnClass)) out.columnClass = ColumnClass.shoal(out.columnClass);
                if (r.rp.softWaters && base < wl && hgt < wl) MouthFans.bank(r, x, z, base, hgt, q, t, wl, out);
                return;
            }
            wl = out.water;
            bed = out.bed;
        } else bed = RiverSection.bed(r, q, t, wl, nd * nd);
        // Revision 4: where the composed ground lies below the water (a mouth over a deeper sea or lake floor), the bed
        // follows that ground instead of raising it.
        if (hgt < wl) bed = Math.min(bed, hgt);
        if (v.table != null) {
            if (ColumnClass.place(out.columnClass) == ColumnClass.PLACE_BAR) bed = Math.max(bed, wl - 1.0);
            else {
                bed = RiverSill.floor(bed, wl, out.columnClass);
                if (r.rp.poolLips && kind == ChannelVectors.KIND_ACTIVE) {
                    double shift = r.rp.softWaters ? ChannelWindow.edges(out).bedShift : 0;
                    bed = PoolLips.bed(r, stream, at, shift, across, out.channelWidth, wl, bed);
                }
                bed = RiverJoin.bed(r, stream, q, t, x, z, nd, wl, bed, out);
            }
        }
        if (r.rp.softWaters) bed = EndPools.bed(r, stream, q, t, x, z, nd, wl, bed);
        bed = LakeEnds.arrival(r, q, t, nd * nd, wl, bed, (out.shape & LAKE_NEAR) == 0 ? Double.NaN : out.plannedHeight, x, z, out);
        if (hgt < bed && r.rp.softWaters && kind == ChannelVectors.KIND_ACTIVE) {
            bed = MouthFans.submerged(r, stream, q, t, x, z, wl, hgt, bed);
        }
        if (v.table != null && ColumnClass.running(out.columnClass)) bed = Riffle.shallow(wl);
        wetted(out, base, bed, wl, kind == ChannelVectors.KIND_ACTIVE ? BlockSample.CHANNEL
            : kind == ChannelVectors.KIND_OXBOW ? BlockSample.OXBOW
            : kind == ChannelVectors.KIND_WETLAND ? BlockSample.WETLAND : BlockSample.OPEN_BRANCH);
        if (out.pointDetail) {
            if (v.table != null && kind == ChannelVectors.KIND_ACTIVE) chosenGeometry(out, out.waterSegment, out.waterParameter);
            else chosenGeometry(out, q, t);
        }
        // A detailed query needs the composed ground before the bed replaced it.
        if (out.pointDetail && v.table != null && kind == ChannelVectors.KIND_ACTIVE) {
            out.bankFloor = RiverSection.bankTop(r, q, t, x, z, wl, hgt);
        }
        if (gorgeCandidates) out.entrenched = ChannelBanks.gorge(v, q) ? out.stream : -1;
        out.cliffBand = false;
        if (kind != ChannelVectors.KIND_ACTIVE) out.relict = out.stream;
        if (r.rp.riverSurface && (kind == ChannelVectors.KIND_OXBOW || kind == ChannelVectors.KIND_WETLAND)) {
            LoopSilt.place(r, x, z, base, hgt, q, t, nd, out);
        }
    }

    private static double blendZone(FluvialReader r, int q, double width) {
        double zone = RiverSection.bankZone(r.rp, width);
        return RiverSection.oldChannel(r, q) ? Math.min(zone, ChannelVectors.OLD_SHORE) : zone;
    }

    /** Revision 4 (sideReach 0): the ground within the bank zone of segment q blends toward its bank top. */
    private static double bankBlend(FluvialReader r, int x, int z, double hgt, double support, int q, double t, double edge, BlockSample out) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        double w = RiverSection.width(v, q, t);
        double s = edge / blendZone(r, q, w);
        if (!(support > 0.0 && s < 1.0 && hgt >= r.h.seaLevel)) return hgt;
        double smooth = s * s * (3.0 - 2.0 * s);
        double level = v.water[q] + t * (v.water[q + 1] - v.water[q]);
        double top = RiverSection.bankTop(r, q, t, x, z, level, hgt);
        double blended = top + (hgt - top) * smooth;
        if (dryPath(rp)) blended = Math.min(blended, hgt);
        out.landform = BlockSample.BANK;
        out.channelWidth = w;
        out.stream = v.streamOf(q);
        chosenGeometry(out, q, t);
        return support == 1.0 ? blended : hgt + support * (blended - hgt);
    }

    /**
     * Revision 5a: dry ground hgt beside the channels, the nearest by wetted edge being segment edgeQ at parameter edgeT,
     * distance edgeE and width edgeW. Returns the ground after the valley side; out.bankFloor takes the floor.
     */
    private static double sideBanks(FluvialReader r, int x, int z, double hgt, double support, StoredForm.Tile t, int nearest,
                                    double offsetX, double offsetZ, int edgeQ, double edgeT, double edgeE, double edgeW,
                                    double floorAbs, double ring, BlockSample out) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        double zone = RiverSection.bankZone(rp, edgeW);
        out.seal = ring;
        boolean ringed = ring > Double.NEGATIVE_INFINITY;
        double ringT = ringed ? ChannelBanks.parameterOn(v, out.ringSegment, x, z) : 0.0;
        double ringBank = ringed ? RiverSection.sealRise(r, out.ringSegment, rp.riverTable ? ringT : out.ringParameter, x, z, hgt - ring) : 0.0;
        double ringTop = ring + ringBank;
        boolean lowBank = ringed && rp.shortRims && hgt - ring < RiverTable.CREST_RISE;
        double ringFloor = Double.NEGATIVE_INFINITY;
        double ringLimit = Double.POSITIVE_INFINITY;
        // Beside a step of the water the bank does not step with it: it is at least the smoothed level of that reach.
        if (ringed) {
            double reference = r.referenceLevel(out.ringSegment, ringT, 0.0);
            double distance = edgeE, span = zone;
            if (v.tableIndex) {
                // Keep the dry point's projection until the ground takes the seal.
                out.ringParameter = ringT;
                double width = RiverSection.width(v, out.ringSegment, ringT);
                distance = RiverEdges.outside(r, out.ringSegment, ringT, x, z,
                    Math.abs(RiverSection.offset(v, out.ringSegment, ringT, x, z)), width, out);
                span = RiverSection.bankZone(rp, width);
            }
            ringFloor = Math.max(ring, reference) + ringBank * (1.0 - Math.min(1.0, distance / span));
            // A low bank already beside its own water needs only its height or the bounded valley-side floor.
            if (rp.localBankFreeboard && ringFloor > ringTop && hgt >= ring && hgt <= ringTop
                    && (out.shape & LAKE_NEAR) == 0 && !ChannelBanks.gorge(v, edgeQ)) {
                ringLimit = ringTop;
            }
        }
        boolean activeSide = r.sections ? out.highSegment >= 0 || (out.shape & VALLEY_SIDE) != 0 : out.sideShare < 1.0;
        if ((support > 0.0 || ringed || r.sections) && activeSide && hgt >= r.h.seaLevel) {
            // The valley side: the lowest of the sides of the streams around (a ring block is then held by its ring
            // floor). Ground below the profile is left as it is.
            if (r.sections) {
                if (out.creekSide()) CreekSides.spring(r, edgeQ, edgeT, x, z, edgeE, ring, hgt, out);
                hgt = sectionSide(r, x, z, hgt, support, ringTop, t, nearest, offsetX, offsetZ, out);
            } else if (out.sideMost > 0.0) {
                out.sideCut = rp.cut(v) == DryBankCut.OFF
                    ? 0.0 : out.sideMost * support;
                hgt -= out.sideCut;
            }
            if (edgeE < zone) {
                out.landform = BlockSample.BANK;
                out.channelWidth = edgeW;
                out.stream = v.streamOf(edgeQ);
                chosenGeometry(out, edgeQ, edgeT);
            }
        }
        if (floorAbs > (ringed ? ringLimit : hgt)) floorAbs = cappedFloor(r, x, z, floorAbs, edgeQ, edgeT, edgeE < zone, out);
        if (dryPath(rp)) {
            // Optional bank crowns require a paid exact row. Keep the seal of the actual cardinal water.
            floorAbs = ringed ? Math.min(ringFloor, ringTop) : Double.NEGATIVE_INFINITY;
            // A fixed valley toe would put back a continuous step even between the raised rows.
            if (lowBank && ringBank == 0 && support > 0 && hgt < ring + RiverTable.CREST_RISE
                    && (hgt > ring || (out.shape & VALLEY_SIDE) != 0)
                    && (out.shape & (LAKE_NEAR | TERRACE | GROOVE)) == 0 && !out.creekSide()
                    && out.entrenched < 0 && !out.cliffBand && (t.flags[nearest] & StoredForm.WALL) == 0
                    && RiverSection.rimGap(r, out.ringSegment, ringT)) {
                double cut = Math.clamp(hgt - ring, 0, 1);
                out.sideCut += cut;
                hgt -= cut;
            } else if (ringed && (out.shape & VALLEY_SIDE) != 0 && !out.creekSide()) {
                floorAbs = Math.max(floorAbs, ring + 1);
            }
        } else if (ringed) {
            floorAbs = ringFloor > ringLimit ? Math.min(ringFloor, Math.max(ringLimit, floorAbs)) : ringFloor;
        } else if (support < 1.0) {
            floorAbs = support == 0.0 || floorAbs <= hgt ? Double.NEGATIVE_INFINITY : hgt + support * (floorAbs - hgt);
        }
        out.bankFloor = floorAbs;
        return hgt;
    }

    /**
     * The ring: a dry block beside channel water takes that water, at the wetted 4-neighbours' own levels, as its
     * reference and its floor; the bank floors of other reaches and streams do not reach into it. -infinity without such water.
     */
    static double ringWater(FluvialReader r, int x, int z, StoredForm.Tile t, boolean manyCandidates, BlockSample out,
                            ChannelWindow window) {
        boolean lakeNear = (out.shape & LAKE_NEAR) != 0;
        double ring = Double.NEGATIVE_INFINITY;
        for (int k = 0; k < 4; k++) {
            int nx = x + OFFSET_X[k];
            int nz = z + OFFSET_Z[k];
            double wl = window == null || manyCandidates ? ChannelBanks.channelWater(r, nx, nz, out, manyCandidates)
                : adjacent(r, nx, nz, window, out);
            if (wl > ring && !(lakeNear && LakeColumns.lakeAt(r, nx, nz, t) >= 0)) {
                ring = wl;
                out.ringSegment = out.waterSegment;
                out.ringParameter = out.waterParameter;
            }
        }
        return ring;
    }

    // Inside the same index square, the wet list covers the whole vote.
    // Without a possible recess a losing bank cannot contribute a seal.
    private static double adjacent(FluvialReader r, int x, int z, ChannelWindow window, BlockSample out) {
        SealVotes votes = window.seals(x, z);
        if (votes == null) return ChannelBanks.channelWater(r, x, z, out, false);
        if (window.cuts() || votes.remembered(x, z)) return votes.neighbor(r, x, z, out);
        RiverChoice choice = votes.adjacent(r, x, z, out, window);
        double level = Double.NEGATIVE_INFINITY;
        if (choice.ratio < 1) {
            level = choice.neighbor(r, x, z, out, false);
        }
        votes.remember(x, z, Double.isFinite(level) ? out.waterSegment : -1, out.waterParameter);
        return level;
    }

    /** @param ringTop top of the bank of the channel water beside the block, or -infinity */
    private static double sectionSide(FluvialReader r, int x, int z, double hgt, double support, double ringTop, StoredForm.Tile t,
                                      int nearest, double offsetX, double offsetZ, BlockSample out) {
        StoredForm.Header h = r.h;
        ReadParameters rp = r.rp;
        out.sideCut = DryBankCut.section(out, rp, hgt, support, ringTop, t, nearest, offsetX, offsetZ, h.spacing, h, r.tiles);
        if (dryPath(rp) && rp.confinedTerrainWrites && out.sideCut < out.sideMost && (out.shape & VALLEY_SIDE) == 0) {
            out.sideCut = Math.max(out.sideCut, DryBankCut.toe(out, hgt, ringTop));
        }
        out.sideMost = 0;
        if (out.sideCut > 0 && (out.shape & VALLEY_SIDE) == 0) {
            out.softBankSupport = softBank(t, nearest, support, dryPath(rp), out.shape);
            ChannelBanks.sectionMaterial(r, hgt, ringTop, x, z, out);
        }
        return hgt - out.sideCut;
    }

    private static double cappedFloor(FluvialReader r, int x, int z, double floor, int edgeQ, double edgeT, boolean inZone, BlockSample out) {
        ChannelVectors v = r.v;
        out.edgeStream = r.streamAt[edgeQ];
        out.edgeLevel = inZone ? r.effectiveLevel(edgeQ, edgeT) : Double.NEGATIVE_INFINITY;
        out.edgeDx = v.x[edgeQ] + edgeT * ((double) v.x[edgeQ + 1] - v.x[edgeQ]) - x;
        out.edgeDz = v.z[edgeQ] + edgeT * ((double) v.z[edgeQ + 1] - v.z[edgeQ]) - z;
        return Math.min(floor, ChannelBanks.floorCap(r, x, z, out));
    }

    /**
     * Revision 5c: inside the band of a dry reach. A paleochannel and a dry river are a groove in the dry ground, its depth at the
     * centre falling to nothing at the band's edge, cut before the floors and the land guard (a bank or shore floor
     * still raises the block, land stays land); a dry wetland keeps the ground and gives the surface class. Such a reach is
     * no water: it gives no level, floor or side, only its band.
     */
    private static double relictGround(FluvialReader r, int x, int z, double hgt, int cell, int cx, int cz, BlockSample out) {
        ChannelVectors v = r.v;
        int grooveQ = -1;
        double grooveNd = Double.POSITIVE_INFINITY;
        double grooveT = 0.0;
        for (int k = v.cellStart[cell], e = v.cellStart[cell + 1]; k < e; k++) {
            int q = v.cellSegment[k];
            if (!r.dryAt[q] || !r.inOrdinaryCell(q, cx, cz)) continue;
            double x0 = v.x[q];
            double z0 = v.z[q];
            double ex = v.x[q + 1] - x0;
            double ez = v.z[q + 1] - z0;
            double t = projectionT(x - x0, z - z0, ex, ez, ex * ex + ez * ez);
            double px = x0 + t * ex - x;
            double pz = z0 + t * ez - z;
            double nd = Math.sqrt(px * px + pz * pz) / RiverSection.halfWidth(RiverSection.width(v, q, t), r.rp.minHalfWidth);
            if (nd < grooveNd) {
                grooveNd = nd;
                grooveQ = q;
                grooveT = t;
            }
        }
        if (grooveQ < 0 || !(grooveNd < 1.0) || !(hgt >= r.h.seaLevel)) return hgt;
        if (r.rp.softWaters && r.kindAt[grooveQ] == ChannelVectors.KIND_DRY_RIVER) {
            grooveNd = EndPools.groove(r, grooveQ, grooveT, x, z, grooveNd);
            if (grooveNd >= 1) {
                // Keep the whole sill, but outside the groove it is covered by the bank's soil.
                short bank = out.columnClass;
                hgt = DryRivers.bed(r, grooveQ, grooveT, x, z, hgt, out);
                out.columnClass = bank;
                return hgt;
            }
        }
        if (r.kindAt[grooveQ] != ChannelVectors.KIND_WETLAND) {
            double r2 = 1.0 - grooveNd * grooveNd;
            hgt -= RiverSection.depth(v, grooveQ, grooveT) * r2 * r2;
            out.shape |= PALEOCHANNEL;
        } else {
            out.shape |= DRY_WETLAND;
        }
        out.relict = v.streamOf(grooveQ);
        if (r.rp.riverSurface && r.kindAt[grooveQ] == ChannelVectors.KIND_DRY_RIVER) out.bankSegment = grooveQ;
        if (out.pointDetail && out.geometrySegment < 0) chosenGeometry(out, grooveQ, grooveT);
        if (r.kindAt[grooveQ] == ChannelVectors.KIND_DRY_RIVER) return DryRivers.bed(r, grooveQ, grooveT, x, z, hgt, out);
        return hgt;
    }

    /**
     * Floors, the guards of land and sea, and the surface class of a dry column whose ground is hgt.
     *
     * @param uncut the cut of the nearest node was left out, so its marks say nothing about this ground
     */
    private static void finish(FluvialReader r, int x, int z, double base, double hgt, StoredForm.Tile t, int firstRow, int nearest,
                               boolean uncut, double fu, double fv, boolean bare, boolean withJoins, ShoreRead shoreRead,
                               RillPlan rills, BlockSample out, LakeOutline line) {
        StoredForm.Header h = r.h;
        ReadParameters rp = r.rp;
        // A neighbour may have supplied the bank floor, never the current of this column.
        out.waterSegment = -1;
        out.relative = hgt;
        // Land stays land: a dry block whose base is at or above sea level is not lowered below it (the solver never puts land
        // below sea level; only block-scale detail and the B-spline near ocean nodes can); it is set to sea level + landAboveSea.
        boolean land = rp.landAboveSea != 0.0 && base >= h.seaLevel;
        double riverFloor = out.bankFloor;
        boolean contour = rp.iceShores && line != null && line.at(x, z);
        if (contour && hgt > h.seaLevel) {
            double cut = line.bankCut(r, t, firstRow, fu, fv, hgt, out);
            if (cut > 0) {
                hgt -= cut;
                out.sideCut += cut;
                out.relative = hgt;
            }
        }
        if (out.openShore) hgt = openBank(hgt, land, h.seaLevel, rp, out, contour);
        else if ((out.shape & LAKE_NEAR) != 0) hgt = lakeShore(r, x, z, hgt, land, t, firstRow, out, contour);
        double floorAbs = out.bankFloor;
        if ((hgt >= h.seaLevel || land) && floorAbs > Double.NEGATIVE_INFINITY) {
            out.floor = floorAbs;
            if (floorAbs > hgt) {
                hgt = floorAbs;
                out.absolute = true;
                out.landform = BlockSample.BANK;
                if (rp.riverTable && out.ringSegment >= 0 && floorAbs == riverFloor) {
                    out.stream = r.streamOf(out.ringSegment);
                    out.channelWidth = RiverSection.width(r.v, out.ringSegment, out.ringParameter);
                    chosenGeometry(out, out.ringSegment, out.ringParameter);
                }
            }
        }
        if (land && hgt < h.seaLevel) {
            hgt = h.seaLevel + rp.landAboveSea;
            out.absolute = true;
        }
        if ((out.shape & RAISED_COAST) != 0 && base < h.seaLevel) hgt = seaStaysSea(r, x, z, base, hgt, out);
        out.height = hgt;
        out.correction = hgt - base;
        if (hgt < h.seaLevel) {
            out.landform = BlockSample.SEA;
            out.water = h.seaLevel;
            out.bed = hgt;
            out.distanceToWater = 0.0;
            return;
        }
        if ((out.shape & (TERRACE | EXCLUSIVE_FLOOR | GROOVE)) != 0) {
            terraceOrGroove(r, x, z, base, t, firstRow, fu, fv, bare, shoreRead, out);
        }
        if (rp.waterfalls && shoreRead != ShoreRead.MARK) {
            double cap = !bare && rp.gradedFills && shoreRead != ShoreRead.BEFORE
                ? ValleyBench.ceiling(rp, t, firstRow, base, nearest, out) : base;
            if (out.height < cap) ValleyBench.limit(r, rills, x, z, base, t, out, cap);
        }
        if (out.landform == BlockSample.NONE && !uncut) {
            int nearFlags = t.flags[nearest];
            if ((out.shape & DEPOSITS) != 0 && (t.flags2[nearest] & StoredForm.DEPOSIT) != 0) out.landform = BlockSample.DEPOSIT;
            else if ((nearFlags & StoredForm.FLOODPLAIN) != 0) out.landform = BlockSample.FLOODPLAIN;
            else if ((nearFlags & StoredForm.FILLED) != 0) out.landform = BlockSample.FILLED;
            else if ((nearFlags & StoredForm.WALL) != 0) out.landform = BlockSample.WALL;
        }
        if (t.joins != null && withJoins) t.joins.apply(x, z, base, out);
        if (shoreRead == ShoreRead.MARK) return;
        if (rp.riverTable && t.support2 != null && (t.support2[firstRow] & StoredForm.CORRIDOR) != 0) {
            out.columnClass = groundClass(t, firstRow, out, rp.riverSurface ? h.spacing : 0);
        }
        if (rp.riverTable && Double.isFinite(out.edgeLevel)) RiverBand.apply(out);
        if (out.sideCut > 0 && (out.shape & (VALLEY_SIDE | CREEK_SIDE)) != 0 && out.relict < 0
                && out.terraceLevel == 0 && out.entrenched < 0 && !Double.isFinite(out.water)
                && ((out.shape & WASHED) == 0 || out.rockHard >= 0.5)) {
            out.columnClass |= ColumnClass.SIDE;
            if ((out.shape & VALLEY_SIDE) != 0 && out.rockHard >= 0.5) out.columnClass |= ColumnClass.HARD_SIDE;
        }
    }

    /** Back swamp or fan by the marks of the nodes, where those with a mark have at least half the weight of the support. */
    private static short groundClass(StoredForm.Tile t, int firstRow, BlockSample out, double spacing) {
        double swamp = 0.0, fan = 0.0;
        for (int b = 0; b < 4; b++) {
            for (int a = 0; a < 4; a++) {
                int e = firstRow + b * StoredForm.EDGE + a;
                if ((t.flags2[e] & StoredForm.CORRIDOR) == 0) continue;
                double weight = out.wv[b] * out.wu[a];
                if ((t.flags[e] & StoredForm.FLOODPLAIN) != 0) swamp += weight;
                else fan += weight;
            }
        }
        if (swamp + fan < 0.5) return out.columnClass;
        if (swamp < fan) return ColumnClass.of(ColumnClass.GRAIN_LEAVE, ColumnClass.PLACE_FAN, ColumnClass.BAND_NONE, 0);
        // Across a straight edge the cubic weight rises by 0.75 per lattice interval at halfway.
        double inset = Math.min(swamp + fan - 0.5, (swamp - fan) * 0.5) * spacing / 0.75;
        double rise = out.height - out.edgeLevel;
        int damp = Double.isFinite(rise) && rise > 0.5 ? 0 : (int) Math.round(7 * Math.min(1, inset / 10));
        return ColumnClass.of(ColumnClass.GRAIN_LEAVE, ColumnClass.PLACE_BACK_SWAMP, ColumnClass.BAND_NONE, damp);
    }

    /** As {@link #lakeShore} by the outline of the column: ground cut back from water that had to stay, or raised to hold it. */
    private static double openBank(double hgt, boolean land, double seaLevel, ReadParameters rp, BlockSample out, boolean contour) {
        LakeOutline line = out.outline;
        if (!contour && hgt > Math.max(seaLevel, line.level)) {
            double cut = line.cut(hgt, rp);
            if (cut > 0) {
                hgt -= cut;
                out.sideCut += cut;
                out.relative = hgt;
            }
        }
        if ((hgt >= seaLevel || land) && line.level >= hgt) {
            double floor = line.bank(rp);
            if (floor > Double.NEGATIVE_INFINITY) {
                out.bankFloor = Math.max(out.bankFloor, floor);
                out.lake = line.lake;
            }
        }
        return hgt;
    }

    /** The shore of a lake in the support: its cut of higher ground, then its floor, which out.bankFloor takes. */
    private static double lakeShore(FluvialReader r, int x, int z, double hgt, boolean land, StoredForm.Tile t, int firstRow,
                                    BlockSample out, boolean contour) {
        ReadParameters rp = r.rp;
        double seaLevel = r.h.seaLevel;
        double maxLevel = LakeColumns.maxLakeLevel(r, t, firstRow);
        if (!contour && (rp.lakeEnds || rp.sideReach > 0.0 && r.sections && dryPath(rp)) && maxLevel > Double.NEGATIVE_INFINITY
            && hgt > Math.max(seaLevel, rp.lakeEnds ? maxLevel : maxLevel + rp.freeboard)) {
            double cut = LakeColumns.shoreCut(r, x, z, hgt, t, out);
            if (cut > 0) {
                out.shape |= RASTER_SHORE_CUT;
                hgt -= cut;
                out.sideCut += cut;
                out.relative = hgt;
            }
        }
        if ((hgt >= seaLevel || land) && (maxLevel > hgt || rp.lakeEnds && maxLevel == hgt)) {
            out.bankFloor = Math.max(out.bankFloor, LakeColumns.shoreFloor(r, x, z, hgt, maxLevel, t, out));
        }
        return hgt;
    }

    /**
     * Revision 5b, sea stays sea: next to sediment (a shoal, a fan at the coast) a block whose base lies below sea level is
     * not raised above sea level - edgeDepth (nor above its base, where that is higher): deposits build no new land at sea.
     * Land that the reading without the sediment already has (a floor at a mouth) stays land, and so does every block with
     * no sea node in its support (a hollow below sea level inland is not the sea).
     */
    private static double seaStaysSea(FluvialReader r, int x, int z, double base, double hgt, BlockSample out) {
        double seaLevel = r.h.seaLevel;
        double cap = Math.max(Math.min(base, hgt), seaLevel - r.rp.edgeDepth);
        if (!(hgt > cap) || !(hgt < seaLevel || bareSea(r, x, z, base, out))) return hgt;
        out.absolute = true;
        return cap;
    }

    private static void terraceOrGroove(FluvialReader r, int x, int z, double base, StoredForm.Tile t, int firstRow, double fu, double fv,
                                        boolean bare, ShoreRead shoreRead, BlockSample out) {
        int shape = out.shape;
        boolean groove = (shape & GROOVE) != 0;
        boolean exclusiveFloor = (shape & EXCLUSIVE_FLOOR) != 0;
        double strength = out.terraceStrength;
        if ((shape & TERRACE) != 0 && !groove && out.landform != BlockSample.BANK) {
            TerraceRiser.apply(t, firstRow + StoredForm.EDGE + 1, fu, fv, r.invSpacing, r.rp.riserWidth, bare, base,
                exclusiveFloor ? 1.0 : strength, out);
        }
        if (exclusiveFloor) limitTerraceFloor(r, x, z, base, bare, strength, out, shoreRead);
        if (groove && out.landform != BlockSample.BANK) {
            out.landform = (shape & PALEOCHANNEL) != 0 ? BlockSample.PALEOCHANNEL : BlockSample.WETLAND;
        }
    }

    /** The certificate limits the whole added dry lift when a terrace alone supplies part of the floor. */
    private static void limitTerraceFloor(FluvialReader r, int x, int z, double base, boolean bare, double strength, BlockSample out, ShoreRead shoreRead) {
        BlockSample reference = out.withoutTerraces;
        if (reference == null) out.withoutTerraces = reference = new BlockSample();
        // A hit returned above. Reuse the miss for this same-coordinate reference, except when
        // pre-filter marking skipped the outer lookup and the reference still needs its original check.
        sample(r, x, z, base, reference, bare, null, false, false, false,
            shoreRead == ShoreRead.BEFORE || shoreRead == ShoreRead.MARK ? ShoreRead.CHECK_BASE : ShoreRead.RESOLVED, null);
        if (Double.isNaN(reference.water) && out.height > reference.height) {
            out.height = TerraceDrainage.blend(reference.height, out.height, strength);
            out.relative = TerraceDrainage.blend(reference.relative, out.relative, strength);
            out.correction = out.height - base;
            out.absolute |= reference.absolute;
        }
    }

    private static void chosenGeometry(BlockSample out, int segment, double parameter) {
        if (out.pointDetail) {
            out.geometrySegment = segment;
            out.geometryParameter = parameter;
        }
    }

    /** The old clamped quotient, with the two finite-length endpoint cases decided before division. */
    static double projectionT(double x, double z, double ex, double ez, double length2) {
        if (!(length2 > 0.0)) return 0.0;
        double dot = x * ex + z * ez;
        if (dot > 0.0 && dot < length2) return dot / length2;
        if (length2 < Double.POSITIVE_INFINITY) {
            if (dot <= 0.0) return 0.0;
            if (dot >= length2) return 1.0;
        }
        return Math.max(0.0, Math.min(1.0, dot / length2));
    }

    private static boolean bareSea(FluvialReader r, int x, int z, double base, BlockSample out) {
        BlockSample s = out.bare;
        if (s == null) out.bare = s = new BlockSample();
        r.sampleBare(x, z, base, s);
        return s.landform == BlockSample.SEA;
    }

    /** Bank floor of one stream: its nearest segment's when the cell is in that segment's bank zone, and the ring floors. */
    private static double streamFloor(double nearWl, double nearBank, double nearS, double ringFloor) {
        return nearS < 1.0 ? Math.max(ringFloor, nearWl + nearBank * (1.0 - nearS)) : ringFloor;
    }

    private static void wetted(BlockSample out, double base, double bed, double level, byte landform) {
        out.height = bed;
        out.absolute = true;
        out.correction = bed - base;
        out.water = level;
        out.bed = bed;
        out.relative = Double.NaN;
        out.landform = landform;
        out.distanceToWater = 0.0;
    }

    /**
     * Whether a channel outside the window has its water nearer to the dry block than the one found, segment edgeQ at distance
     * edge. It shapes nothing here, but it takes the block out of the bank zone of the wider river behind it.
     */
    private static boolean nearerEdge(FluvialReader r, int x, int z, int cell, int cx, int cz, int edgeQ, double edge,
                                      double edgeW, BlockSample out) {
        ChannelVectors v = r.v;
        ReadParameters rp = r.rp;
        if (edge < rp.sideReach + rp.minBankBlocks || edge >= RiverSection.bankZone(rp, edgeW)) return false;
        for (int k = v.cellStart[cell], e = v.cellStart[cell + 1]; k < e; k++) {
            int q = v.cellSegment[k];
            if (!r.inOrdinaryCell(q, cx, cz) || r.dryAt != null && r.dryAt[q]) continue;
            double ex = (double) v.x[q + 1] - v.x[q], ez = (double) v.z[q + 1] - v.z[q];
            double t = projectionT(x - (double) v.x[q], z - (double) v.z[q], ex, ez, ex * ex + ez * ez);
            double dx = v.x[q] + t * ex - x, dz = v.z[q] + t * ez - z;
            double other = RiverEdges.dry(r, q, t, x, z, Math.sqrt(dx * dx + dz * dz), RiverSection.width(v, q, t), out);
            if (other > ChannelVectors.OLD_SHORE && RiverSection.oldChannel(r, q)) continue;
            if (other < edge || other == edge && q < edgeQ) return true;
        }
        return false;
    }
}
