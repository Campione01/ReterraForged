package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The same mouth reach for sediment, feature disks and the water-side climate. */
public final class RiverCoast {
    private static final int PLUME = 25;
    static final int WATER_MARGIN = 4, WIDE = 12;
    public static final int NEAR = 1, WIDE_WATER = 2;
    private static final int SHAPE = RiverDeposit.AXIS | RiverDeposit.MEDIUM | RiverDeposit.LARGE;
    private static final int SHAPE_SHIFT = 2, ORIENTED = 128, RIM = 256, RUNNEL = 512, BEACH = 1024;
    // Wet mouth columns have no bank side. Use its three bits for the thinning plume.
    private static final int FADE_SHIFT = 12, FADE_STEPS = 6, MARGIN_ONLY = 7, FADE_MASK = 7 << FADE_SHIFT;

    private RiverCoast() {}

    // A tile can straddle landmasses. The identity token owns no reader or raster.
    static final class Square {
        static final long BYTES = 56 + AdaptiveLeaves.arrayBytes(2L * DeltaColumns.CELL);
        private final short[] water = new short[DeltaColumns.CELL];
        private Object reader;
        private int left, top, cell, mouth, chord;
        private boolean plume;

        private void select(FluvialReader r, int x, int z) {
            int x0 = x & -16, z0 = z & -16;
            if (reader == r.identity && left == x0 && top == z0) return;
            left = x0;
            top = z0;
            DeltaColumns d = r.v.deltas;
            cell = d == null ? -1 : d.coast(x0, z0, water);
            mouth = cell < 0 || d.cellMouths() == null ? -1 : d.cellMouths()[cell];
            chord = mouth < 0 ? -1 : crossing(r, d.mouths()[2 * mouth], d.mouths()[2 * mouth + 1]);
            plume = hasPlume(r, x0, z0);
            reader = r.identity;
        }
    }

    // Scan the union of the cell ranges. Keep the point scan's exact order
    // and tie breaking wherever a terminal chord can reach the square.
    private static boolean hasPlume(FluvialReader r, int x, int z) {
        ChannelVectors v = r.v;
        double extra = Math.max(0, PLUME - r.rp.waterSearch);
        int x0 = Math.max(0, (int) Math.floor((x - extra - v.indexOriginX) / ChannelVectors.INDEX_CELL));
        int z0 = Math.max(0, (int) Math.floor((z - extra - v.indexOriginZ) / ChannelVectors.INDEX_CELL));
        int x1 = Math.min(v.cellsX - 1, (int) Math.floor((x + 15 + extra - v.indexOriginX) / ChannelVectors.INDEX_CELL));
        int z1 = Math.min(v.cellsZ - 1, (int) Math.floor((z + 15 + extra - v.indexOriginZ) / ChannelVectors.INDEX_CELL));
        for (int j = z0; j <= z1; j++) {
            for (int i = x0; i <= x1; i++) {
                int cell = j * v.cellsX + i;
                for (int k = v.cellStart[cell]; k < v.cellStart[cell + 1]; k++) {
                    int q = v.cellSegment[k];
                    if (v.water[q + 1] > r.h.seaLevel + DeltaColumns.RIVER_ABOVE_SEA) continue;
                    double u = v.x[q + 1], w = v.z[q + 1];
                    if (u < x - (double) PLUME || u > x + 15.0 + PLUME || w < z - (double) PLUME || w > z + 15.0 + PLUME) continue;
                    int s = r.streamOf(q);
                    if (q + 2 == v.start[s + 1] && v.end[s] == ChannelVectors.END_OCEAN && !v.isDry(s)) return true;
                }
            }
        }
        return false;
    }

    public static boolean wide(FluvialReader reader, int x, int z) {
        return (zone(reader, x, z, false, null) & WIDE_WATER) != 0;
    }

    /** Whether a feature disk at these block coordinates would touch the mouth. */
    public static boolean near(FluvialReader reader, int x, int z) {
        return zone(reader, x, z, false, null) != 0;
    }

    /** Mouth flags for the block at x, z, including sediment only inside the common reach. */
    public static int zone(FluvialReader reader, int x, int z) {
        return zone(reader, x, z, true, null);
    }

    static int zone(FluvialReader reader, int x, int z, boolean sediment, Square square) {
        if (!reader.rp.riverSurface) return 0;
        ChannelVectors v = reader.v;
        DeltaColumns d = v.deltas;
        if (square != null) square.select(reader, x, z);
        short column = d == null ? 0 : square == null ? d.at(x, z) : d.column(square.cell, x, z);
        int result = column == 0 ? 0 : NEAR;
        if (d != null && (square == null ? kindWide(d, column, x, z) : (square.water[z & 15] & 1 << (x & 15)) != 0)) {
            result |= NEAR | WIDE_WATER;
            if (!sediment) return result;
        }
        if (square != null && !square.plume) {
            if (!sediment || result == 0) return result;
            if (column == 0) return result | MARGIN_ONLY << FADE_SHIFT;
            return result | delta(reader, d, column, x, z, true, square);
        }
        int end = -1;
        double nearest = Double.POSITIVE_INFINITY;
        // The ordinary cell index already reaches at least seventeen blocks beyond the water.
        double extra = Math.max(0, PLUME - reader.rp.waterSearch);
        int fromX = Math.max(0, (int) Math.floor((x - extra - v.indexOriginX) / ChannelVectors.INDEX_CELL));
        int fromZ = Math.max(0, (int) Math.floor((z - extra - v.indexOriginZ) / ChannelVectors.INDEX_CELL));
        int toX = Math.min(v.cellsX - 1, (int) Math.floor((x + extra - v.indexOriginX) / ChannelVectors.INDEX_CELL));
        int toZ = Math.min(v.cellsZ - 1, (int) Math.floor((z + extra - v.indexOriginZ) / ChannelVectors.INDEX_CELL));
        for (int j = fromZ; j <= toZ; j++) {
            for (int i = fromX; i <= toX; i++) {
                int cell = j * v.cellsX + i;
                for (int k = v.cellStart[cell]; k < v.cellStart[cell + 1]; k++) {
                    int q = v.cellSegment[k];
                    if (v.water[q + 1] > reader.h.seaLevel + DeltaColumns.RIVER_ABOVE_SEA) continue;
                    int s = reader.streamOf(q);
                    // The last flat stretch can be kilometres long. Only the actual end supplies a plume.
                    if (q + 2 != v.start[s + 1] || v.end[s] != ChannelVectors.END_OCEAN || v.isDry(s)) continue;
                    double u = x - (double) v.x[q + 1], w = z - (double) v.z[q + 1];
                    double distance = u * u + w * w;
                    if (distance > PLUME * PLUME) continue;
                    result |= NEAR;
                    if (v.width[q + 1] >= WIDE) {
                        result |= WIDE_WATER;
                        if (!sediment) return result;
                    }
                    if (distance < nearest) {
                        nearest = distance;
                        end = q;
                    }
                }
            }
        }
        if (!sediment || result == 0) return result;
        if (column != 0) result |= delta(reader, d, column, x, z, end < 0, square);
        if (end >= 0) {
            result |= plume(v, end, x, z, Math.sqrt(nearest), (result & ORIENTED) == 0);
        } else if (column == 0) {
            // Keep the tree and ice margin from painting a second outline in the sea.
            return result | MARGIN_ONLY << FADE_SHIFT;
        }
        return result;
    }

    private static int plume(ChannelVectors v, int q, int x, int z, double radius, boolean orient) {
        double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length > 0) {
            double u = x - (double) v.x[q + 1], w = z - (double) v.z[q + 1];
            double along = (u * dx + w * dz) / length;
            double across = (w * dx - u * dz) / length;
            // The suspended load thins first at the sides of the outflow.
            double bank = Math.max(0, radius + Math.min(0, along));
            double axis = Math.max(0, along);
            double fan = Math.sqrt(axis * axis + 2.25 * across * across);
            radius = bank + Planform.smooth(1 + along / 12) * (fan - bank);
        }
        double t = Math.min(1, radius / PLUME);
        // Bend the contours between the centre and the outer limit without shifting either one.
        if (t > 0 && t < 1) {
            int seed = 31 * (int) v.x[q + 1] + (int) v.z[q + 1];
            t += t * (1 - t) * (ValueNoise.at(seed, x / 9.0, z / 9.0) - 0.5);
        }
        int shape = orient ? ORIENTED | RiverDeposit.shape(v.width[q + 1], dx, dz) << SHAPE_SHIFT : 0;
        return shape | (int) Math.round(t * FADE_STEPS) << FADE_SHIFT;
    }

    private static boolean kindWide(DeltaColumns d, short column, int x, int z) {
        return DeltaColumns.kind(column) == DeltaColumns.OPEN || d.wideWater(x, z, WATER_MARGIN, WIDE);
    }

    private static int delta(FluvialReader reader, DeltaColumns d, short column, int x, int z, boolean beyond, Square square) {
        int kind = DeltaColumns.kind(column);
        int result = kind == DeltaColumns.ARM && DeltaColumns.aboveSea(column) >= -2 ? RUNNEL : 0;
        int mouth = square == null ? d.mouthAt(x, z) : square.mouth;
        if (mouth < 0) return result;
        int mx = d.mouths()[2 * mouth], mz = d.mouths()[2 * mouth + 1];
        int q = square == null ? crossing(reader, mx, mz) : square.chord;
        if (q < 0) return result;
        ChannelVectors v = reader.v;
        double dx = (double) v.x[q + 1] - v.x[q], dz = (double) v.z[q + 1] - v.z[q];
        double width = RiverSection.width(v, q, ChannelBanks.parameterOn(v, q, mx, mz));
        result |= ORIENTED | RiverDeposit.shape(width, dx, dz) << SHAPE_SHIFT;
        // The graded floor can extend well past the sediment plume. Leave the
        // offshore part under the same cover as the sea on either side of it.
        if (beyond && (kind == DeltaColumns.OPEN || kind == DeltaColumns.LAND && DeltaColumns.aboveSea(column) < 0)) {
            int end = v.start[reader.streamOf(q) + 1] - 1;
            if ((x - v.x[end]) * (v.x[end] - v.x[end - 1]) + (z - v.z[end]) * (v.z[end] - v.z[end - 1]) >= 0) {
                result |= FADE_STEPS << FADE_SHIFT;
            }
        }
        if (FrontSand.dry(column)) {
            double length = Math.sqrt(dx * dx + dz * dz);
            if (length > 0) result |= Beach.edge(reader, mouth, x, z, dx / length, dz / length);
        }
        return result;
    }

    private static final class Beach {
        private static final int FETCH = 8;

        static int edge(FluvialReader reader, int mouth, int x, int z, double dx, double dz) {
            DeltaColumns d = reader.v.deltas;
            int mx = d.mouths()[2 * mouth], mz = d.mouths()[2 * mouth + 1];
            if ((x - (double) mx) * dx + (z - (double) mz) * dz < -WATER_MARGIN) return 0;
            short ahead = d.at(x + (int) Math.round(WATER_MARGIN * dx), z + (int) Math.round(WATER_MARGIN * dz));
            if (FrontSand.dry(ahead) || DeltaColumns.kind(ahead) == DeltaColumns.ARM) return 0;
            if (!exposed(reader, mouth, x, z, dx, dz)) return RIM;

            // Paint the union of complete two-by-two footprints, even across a cell boundary.
            boolean west = exposed(reader, mouth, x - 1, z, dx, dz);
            boolean east = exposed(reader, mouth, x + 1, z, dx, dz);
            if (!west && !east) return RIM;
            for (int side = -1; side <= 1; side += 2) {
                if (!exposed(reader, mouth, x, z + side, dx, dz)) continue;
                if (west && exposed(reader, mouth, x - 1, z + side, dx, dz)
                        || east && exposed(reader, mouth, x + 1, z + side, dx, dz)) return RIM | BEACH;
            }
            return RIM;
        }

        private static boolean exposed(FluvialReader reader, int mouth, int x, int z, double dx, double dz) {
            DeltaColumns d = reader.v.deltas;
            int mx = d.mouths()[2 * mouth], mz = d.mouths()[2 * mouth + 1];
            double u = x - (double) mx, v = z - (double) mz, along = u * dx + v * dz;
            if (along < -WATER_MARGIN || !FrontSand.dry(d.at(x, z)) || d.mouthAt(x, z) != mouth) return false;
            double across = v * dx - u * dz;
            int depth;
            if (reader.rp.softWaters) {
                FrontSand ridges = d.sand(mouth);
                if (ridges == null) {
                    ridges = FrontSand.of(d, mouth, dx, dz, (i, j) -> faces(reader, i, j, dx, dz, 1));
                    d.sand(mouth, ridges);
                }
                depth = ridges.depth(along, across);
            } else depth = patch(mx * 31 + mz, across, dx, dz);
            return depth > 0 && faces(reader, x, z, dx, dz, depth);
        }

        /** Before producer 34 a front had a patch in each stretch of fourteen blocks. */
        private static int patch(int seed, double across, double dx, double dz) {
            double slot = Math.floor(across / 14 + 0.5);
            double centre = 14 * slot + 4.5 * (ValueNoise.at(seed, slot, 0) - 0.5);
            double half = (2.3 + 1.6 * ValueNoise.at(seed, slot, 1)) * Math.max(Math.abs(dx), Math.abs(dz));
            double t = (across - centre) / half;
            return Math.abs(t) >= 1 ? 0 : 2 + (int) ((1 - t * t) * (1.5 + 1.4 * ValueNoise.at(seed, slot, 2)));
        }

        /** Whether the sea begins less than so many blocks before this dry column. */
        private static boolean faces(FluvialReader reader, int x, int z, double dx, double dz, int depth) {
            DeltaColumns d = reader.v.deltas;
            // A gap in the flat can be untouched land, or a hole followed by another tongue of mud.
            boolean gap = false, sea = false;
            for (int n = 1; n <= FETCH; n++) {
                short next = d.at(x + (int) Math.round(n * dx), z + (int) Math.round(n * dz));
                int kind = DeltaColumns.kind(next);
                if (kind == DeltaColumns.ARM) return false;
                if (FrontSand.dry(next)) {
                    if (gap || n >= depth) return false;
                } else {
                    gap = true;
                    if (kind != DeltaColumns.NONE) sea = true;
                }
            }
            return sea || ocean(reader, x + FETCH * dx, z + FETCH * dz);
        }

        private static boolean ocean(FluvialReader reader, double x, double z) {
            int i = (int) Math.floor((x - reader.h.originX) * reader.invSpacing + 0.5);
            int j = (int) Math.floor((z - reader.h.originZ) * reader.invSpacing + 0.5);
            if (i < 0 || j < 0 || i >= reader.h.width || j >= reader.h.height) return false;
            var tile = reader.tiles.tile(i / StoredForm.TILE, j / StoredForm.TILE);
            if (tile == null) return false;
            int at = (j % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + i % StoredForm.TILE + StoredForm.APRON_LO;
            return (tile.flags[at] & StoredForm.OCEAN) != 0;
        }
    }

    // The old coast lies on a stored ocean-bound chord. Use that same chord for a flat and all of its runnels.
    static int crossing(FluvialReader reader, int x, int z) {
        ChannelVectors v = reader.v;
        int cx = (int) Math.floor((x - v.indexOriginX) / ChannelVectors.INDEX_CELL);
        int cz = (int) Math.floor((z - v.indexOriginZ) / ChannelVectors.INDEX_CELL);
        if (cx < 0 || cz < 0 || cx >= v.cellsX || cz >= v.cellsZ) return -1;
        int cell = cz * v.cellsX + cx, best = -1;
        double nearest = Double.POSITIVE_INFINITY;
        for (int k = v.cellStart[cell]; k < v.cellStart[cell + 1]; k++) {
            int q = v.cellSegment[k];
            double t = ChannelBanks.parameterOn(v, q, x, z);
            double dx = x - (double) v.x[q] - t * ((double) v.x[q + 1] - v.x[q]);
            double dz = z - (double) v.z[q] - t * ((double) v.z[q + 1] - v.z[q]);
            double distance = dx * dx + dz * dz;
            if (distance >= nearest) continue;
            int s = reader.streamOf(q);
            if (v.end[s] != ChannelVectors.END_OCEAN || v.isDry(s)) continue;
            nearest = distance;
            best = q;
        }
        return best;
    }

    /** Decorate a wet channel or sea column, or a dry flat, with the corresponding zone at the same block. */
    public static short reach(short current, int zone, boolean wet) {
        if ((zone & NEAR) == 0) return current;
        int reach = current | RiverDeposit.COAST;
        if ((zone & ORIENTED) != 0) reach = (reach & ~SHAPE) | (zone >>> SHAPE_SHIFT & SHAPE);
        if (wet) {
            reach = (reach & ~FADE_MASK) | (zone & FADE_MASK);
            if ((zone & RUNNEL) != 0) reach |= RiverDeposit.SWAMP;
        } else {
            // A flat has replaced the bank, including its old bar or spit.
            reach &= ~(RiverDeposit.LOW | FADE_MASK);
            if ((zone & RIM) != 0) {
                reach |= RiverDeposit.LOW;
                if ((zone & BEACH) != 0) reach &= ~RiverDeposit.SWAMP;
                else reach |= RiverDeposit.SWAMP;
            }
        }
        return (short) reach;
    }

    /** Only for a dry delta flat. A low sheltered margin still carries mud. */
    public static boolean beach(short reach) {
        return (reach & (RiverDeposit.COAST | RiverDeposit.LOW | RiverDeposit.SWAMP)) == (RiverDeposit.COAST | RiverDeposit.LOW);
    }

    /** Whether to leave both layers to the local sea floor, using the patch's independent unsigned byte. */
    public static boolean seaBed(short reach, boolean sea, int patch) {
        int fade = (reach & FADE_MASK) >>> FADE_SHIFT;
        return fade == MARGIN_ONLY ? sea : patch * FADE_STEPS < fade * 256;
    }
}
