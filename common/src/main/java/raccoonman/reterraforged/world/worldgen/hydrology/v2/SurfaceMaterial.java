package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

/** Material codes describe existing solid layers and never change a height or wet interval. */
public final class SurfaceMaterial {
    /** The cardinal sides of every contact and face: north, west, east, south. */
    static final int[] SIDE_X = {0, -1, 1, 0}, SIDE_Z = {-1, 0, 0, 1};

    private SurfaceMaterial() {}

    @FunctionalInterface
    interface Lookup {
        BlockFacts.Column at(int x, int z);
        default int solidTop(int x, int z) {
            var column = at(x, z);
            return column == null ? NO_Y : column.solidTopY();
        }
    }

    /** One verified layer of the composed surface, inclusive at both vertical endpoints. */
    record Layer(Material material, long source, int bottomY, int topY) {
        Layer {
            if (material == null || material == Material.BASE || source < 0 || bottomY == NO_Y || bottomY > topY) {
                throw new IllegalArgumentException("Invalid solid material layer");
            }
        }
    }

    record Column(int solidTopY, int waterY, WetKind wet, boolean activeGorge, boolean bareBedrock) {
        Column {
            if (wet == null || solidTopY == NO_Y || (wet == WetKind.DRY ? waterY != NO_Y : waterY <= solidTopY)
                    || (wet == WetKind.WETLAND && waterY != solidTopY + 1)
                    || (bareBedrock && !activeWater(wet))) {
                throw new IllegalArgumentException("Invalid composed water or ground");
            }
        }
    }

    record Face(int side, int bottomY, int topY, Material material, long source) {}
    record Facts(Material primary, int depth, long source, boolean bareBedrock, WetKind wet,
                 int solidTopY, int waterFromY, int waterTopY, List<Face> faces, List<Layer> layers) {}

    static BlockFacts.Column description(BlockFacts.Column row) {
        // Dress only the existing bed surface. Its surveyed section has no cut or fill.
        if (!row.sectionOnly() || row.material() != Material.BASE || row.bareBedrock()) return row;
        var layer = new BlockFacts.Layer(Material.BED_GRAVEL, row.geometrySource(), row.solidTopY(), row.solidTopY());
        return new BlockFacts.Column(row.x(), row.z(), row.solidTopY(), row.waterTopY(), row.wet(),
            layer.material(), 1, layer.source(), false, row.geometrySource(), row.section(), row.faces(), List.of(layer), true);
    }

    /** Material consumes the final accepted integer columns and has no height or water write path. */
    public static List<BlockFacts.Column> finish(StoredForm form, ErosionState state, List<BlockFacts.Column> exactRows,
                                                 AdaptiveLakeShore.OwnedBase base, Round6Contracts.Quantizer quantizer,
                                                 SolveControl control) {
        return finish(form, state, exactRows, base, quantizer, control, null);
    }

    /** Observe the inputs already read by dressing. Only the subsequent final
     * surface includes promotions and placement columns from the hybrid merge. */
    public static List<BlockFacts.Column> finish(StoredForm form, ErosionState state, List<BlockFacts.Column> exactRows,
            AdaptiveLakeShore.OwnedBase base, Round6Contracts.Quantizer quantizer, SolveControl control,
            BlockCompositionAssembly.MaterialWitness witness) {
        if (exactRows.isEmpty()) return List.of();
        Lease lease = Lease.of(base);
        var exact = BlockFacts.materialInput(exactRows, lease);
        try (var layers = new Scratch(lease);
             var reader = FluvialReader.open(form, lease);
             var rows = new DressedRows.Writer(exactRows.size(), lease)) {
            // All four contacts, including earlier rows, come from the original accepted surface.
            Lookup lookup = exact.lookup();
            var adjacent = new BlockSample();
            int[] cardinal = layers.cardinal;
            var accepted = exact.columns();
            var index = (BlockFacts.ColumnIndex) accepted;
            // A witness sees every row in its order.
            var described = witness == null ? DescribedRows.of(exact, rows, control) : null;
            for (int i = 0; i < accepted.size(); i++) {
                if (described != null) {
                    i = described.append(i);
                    if (i == accepted.size()) break;
                } else {
                    boolean placed = index.overridesPlacement(i);
                    if ((i & 1023) == 0) control.check();
                    if (!placed) {
                        if (witness != null) witness.material(accepted.get(i), Double.NaN, NO_Y, NO_Y);
                        rows.description(exact, i);
                        continue;
                    }
                }
                var row = accepted.get(i);
                int x = row.x(), z = row.z(), top = row.solidTopY();
                double raw = base.height(x, z);
                if (!Double.isFinite(raw)) throw new IllegalStateException("exact material has no placement base at " + x + "," + z);
                // A table of only surveyed beds or dry material never builds this index.
                if (layers.detail == null) layers.detail = FluvialReader.PointDetail.open(lease);
                var detail = layers.detail;
                var point = detail.point();
                reader.samplePoint(x, z, raw, point, detail, quantizer);
                if (!point.owned || !Double.isFinite(point.ground)) {
                    throw new IllegalStateException("exact material is outside its owned column at " + x + "," + z);
                }
                if (witness != null) witness.material(row, raw, point.solidTopY, point.waterY);
                var sample = detail.materialSample();
                contacts(lookup, reader, base, quantizer, adjacent, x, z, cardinal);
                layers.reset();
                for (var layer : row.layers()) layers.add(new Layer(layer.material(), layer.source(), layer.bottomY(), layer.topY()));
                if (layers.isEmpty()) addTop(layers, row.material(), row.materialSource(), top, row.materialDepth());

                double cut = Math.max(0.0, (double) point.solidTopY - top);
                double cover = Math.max(0.0, point.alluvium - cut);
                var wet = row.wet();
                long activeSource = detail.activeReach >= 0 ? detail.activeReach : row.geometrySource();
                long relict = membership(point, Round6Contracts.Membership.RELICT);
                long terrace = membership(point, Round6Contracts.Membership.TERRACE);
                boolean bare = row.bareBedrock();
                if (activeWater(wet) && (activeWater(point.wet) || wet == WetKind.OPEN_BRANCH) && activeSource >= 0) {
                    bare |= activeWater(point.wet) && cover == 0.0
                        && !layers.hasGravel();
                    addTop(layers, Material.BED_GRAVEL, wet == WetKind.OPEN_BRANCH && relict >= 0 ? relict : activeSource, top, cover);
                }
                if (wet == WetKind.WETLAND) addTop(layers, Material.WETLAND_MUD, row.geometrySource(), top, 1);
                if (wet == WetKind.OXBOW || (wet == WetKind.DRY && sample.landform == BlockSample.WETLAND)) {
                    addTop(layers, Material.OXBOW_WETLAND, relict >= 0 ? relict : row.geometrySource(), top, cover);
                }
                if (wet == WetKind.DRY && sample.landform == BlockSample.PALEOCHANNEL) {
                    addTop(layers, Material.DRY_PALEOCHANNEL, relict, top, cover);
                }
                if (wet == WetKind.DRY && sample.landform == BlockSample.TERRACE) {
                    addTop(layers, Material.TERRACE_GRAVEL, terrace, top, cover);
                }
                addSediment(state, x, z, point, detail, wet, top, cut, layers);
                boolean gorge = wet == WetKind.DRY && sample.sideCut > 0.0
                    && (sample.entrenched >= 0 || point.valley == Round6Contracts.Valley.CANYON);
                var column = new Column(top, row.waterTopY(), wet, gorge, bare);
                var output = rows.other(BlockWindow.key(x, z));
                long wall = activeSource >= 0 ? activeSource : sample.entrenched;
                if (gorge && wall >= 0) {
                    var read = form.header.read;
                    double phase = CliffBands.phase(read, x, z), share = Math.max(0.5, reader.sideHardness(x, z));
                    layers.dressGorge(output, row, column, cover, wall, phase, read.layerThickness, share, control);
                } else {
                    layers.dress(output, row, column);
                }
            }
            if (described != null) described.place();
            return rows.finish().columns();
        } finally {
            if (exact.columns() != exactRows) lease.retire("block-material-scratch", exact.columnBytes());
        }
    }

    private static void addSediment(ErosionState state, int x, int z, Round6Contracts.PointFacts point,
                                    FluvialReader.PointDetail detail, WetKind wet, int top, double cut, List<Layer> layers) {
        var sample = detail.materialSample();
        if (sample.landform == BlockSample.FLOODPLAIN || sample.landform == BlockSample.DEPOSIT) {
            addTop(layers, Material.ALLUVIAL_PLAIN, detail.depositSource, top, Math.max(0, point.retainedDeposit - cut));
        }
        var slope = state.retainedSlopeMaterial(x, z);
        if (slope != null && wet == WetKind.DRY) {
            int source = (int) ((z - state.epochOriginZ) / state.lattice.spacing) * state.lattice.width
                + (int) ((x - state.epochOriginX) / state.lattice.spacing);
            addTop(layers, slope.material(), source, top, Math.min(point.alluvium - cut, Math.max(0, slope.thickness() - cut)));
        }
    }

    /** The winning dry landform, using the same priority as the layered surface. */
    static Material deposit(ErosionState state, int x, int z, Round6Contracts.PointFacts point, FluvialReader.PointDetail detail) {
        var sample = detail.materialSample();
        boolean plain = (sample.landform == BlockSample.FLOODPLAIN || sample.landform == BlockSample.DEPOSIT)
            && detail.depositSource >= 0 && covers(point.solidTopY, point.retainedDeposit);
        var slope = state.retainedSlopeMaterial(x, z);
        if (slope != null && (!plain || rank(slope.material()) < rank(Material.ALLUVIAL_PLAIN))
                && covers(point.solidTopY, Math.min(point.alluvium, slope.thickness()))) return slope.material();
        return plain ? Material.ALLUVIAL_PLAIN : Material.BASE;
    }

    private static boolean covers(int top, double depth) {
        return depth >= 1.0 && (long) top - (long) Math.floor(depth) + 1 > NO_Y;
    }

    /** The deposits on a dry column. Reads only its own point, so any worker may ask with its own detail. */
    static List<Layer> dryLayers(ErosionState state, int x, int z, Round6Contracts.PointFacts point, FluvialReader.PointDetail detail) {
        var layers = new ArrayList<Layer>(2);
        addSediment(state, x, z, point, detail, WetKind.DRY, point.solidTopY, 0, layers);
        return layers;
    }

    static BlockFacts.Column dryColumn(int x, int z, int top, List<Layer> layers, int[] cardinal) {
        var surface = winner(layers, top);
        if (surface == null) return null;
        var row = new BlockFacts.Column(x, z, top, NO_Y, WetKind.DRY, surface.material(), top - surface.bottomY() + 1,
            surface.source(), false, NO_KEY, null, List.of(), List.of(), false, true);
        return forColumn(row, layers, cardinal, false, false);
    }

    static void contacts(Lookup lookup, FluvialReader reader,
            AdaptiveLakeShore.OwnedBase base, Round6Contracts.Quantizer quantizer, BlockSample adjacent,
            int x, int z, int[] cardinal) {
        contacts(lookup, reader, base, quantizer, adjacent, x, z, cardinal, null, 0);
    }

    /** With the samples of a dry batch computed ahead, or null. The candidate number then has no meaning. */
    static void contacts(Lookup lookup, FluvialReader reader,
            AdaptiveLakeShore.OwnedBase base, Round6Contracts.Quantizer quantizer, BlockSample adjacent,
            int x, int z, int[] cardinal, DryAhead ahead, int candidate) {
        for (int side = 0; side < 4; side++) {
            cardinal[side] = neighbor(lookup, reader, base, quantizer, adjacent, x, z, side, ahead, candidate);
        }
    }

    static BlockFacts.Column forColumn(BlockFacts.Column row, List<Layer> layers, int[] cardinalTop,
                                       boolean activeGorge, boolean bareBedrock) {
        return row.withMaterial(compile(new Column(row.solidTopY(), row.waterTopY(), row.wet(), activeGorge, bareBedrock),
            layers, cardinalTop));
    }

    private static int neighbor(Lookup lookup, FluvialReader reader,
                                AdaptiveLakeShore.OwnedBase base,
                                Round6Contracts.Quantizer quantizer, BlockSample sample, int x, int z, int side,
                                DryAhead ahead, int candidate) {
        long nx = (long) x + SIDE_X[side], nz = (long) z + SIDE_Z[side];
        if (nx < Integer.MIN_VALUE || nx > Integer.MAX_VALUE || nz < Integer.MIN_VALUE || nz > Integer.MAX_VALUE) return NO_Y;
        int top = lookup.solidTop((int) nx, (int) nz);
        if (top != NO_Y) return top;
        double raw = base.height((int) nx, (int) nz);
        if (!Double.isFinite(raw)) return NO_Y;
        int point = DryAhead.contact(side);
        if (ahead != null && ahead.holds(candidate, point, raw)) return ahead.solidTop(candidate, point);
        reader.sample((int) nx, (int) nz, raw, sample);
        return sample.owned ? quantizer.solidTopY(sample.height) : NO_Y;
    }

    private static long membership(Round6Contracts.PointFacts point, Round6Contracts.Membership kind) {
        for (int i = 0; i < point.count(); i++) if (point.kind(i) == kind) return point.id(i);
        return NO_KEY;
    }

    private static void addTop(List<Layer> layers, Material material, long source, int top, double depth) {
        if (material == Material.BASE || source < 0 || !covers(top, depth)) return;
        long bottom = (long) top - (long) Math.floor(depth) + 1;
        layers.add(new Layer(material, source, Math.toIntExact(bottom), top));
    }

    /**
     * All neighbouring levels use the same final placement quantizer. Sides are north, west, east, south.
     * Missing neighbours do not attest to an exposed face. Water authority remains the composed input kind.
     */
    static Facts compile(Column column, List<Layer> layers, int[] neighborTop) {
        try (var scratch = new Scratch(Lease.none())) {
            scratch.addAll(layers);
            scratch.resolve(column, neighborTop);
            var ranked = new ArrayList<Layer>(scratch.segments);
            for (int i = 0; i < scratch.segments; i++) ranked.add(scratch.ranked[i]);
            var faces = new ArrayList<Face>();
            for (int side = 0; side < 4; side++) {
                int ground = neighborTop[side];
                if (ground == NO_Y || ground >= column.solidTopY) continue;
                for (Layer layer : ranked) {
                    if (ground < layer.topY) faces.add(new Face(side, Math.max(layer.bottomY, ground + 1),
                        layer.topY, layer.material, layer.source));
                }
            }
            int from = column.wet == WetKind.DRY ? NO_Y : column.solidTopY + 1;
            return new Facts(scratch.primary, scratch.depth, scratch.source, column.bareBedrock, column.wet,
                column.solidTopY, from, column.waterY, List.copyOf(faces), List.copyOf(ranked));
        }
    }

    static long nativeScratchBytes() {
        return Scratch.FIXED + Scratch.layerBytes(4) + Scratch.layerBytes(7) + Lease.array(10L * Long.BYTES);
    }

    /** A native column has at most three ordinary sources. Only arbitrary caller-supplied layers
     * can grow their partition beyond four slots. Generated hard runs never enter this array. */
    static final class Scratch extends AbstractList<Layer> implements AutoCloseable {
        private static final String PART = "block-material-scratch";
        private static final int BUFFERED = 64;
        // Scratch, packer, current and pending records, iterators, contacts and one reusable scan.
        // Native peak is FIXED (6224) plus the first partition (976), independent of height.
        private static final long CONTACTS = Lease.array(4L * Integer.BYTES);
        private static final long BUFFER = Lease.array(8L * BUFFERED);
        private static final long FIXED = 1536L + CONTACTS + layerBytes(BUFFERED);
        private final Lease lease;
        private FluvialReader.PointDetail detail;
        final int[] cardinal;
        private HardBands bands;
        private Layer[] input, ranked;
        private long[] endpoints;
        private int size, segments;
        // Only the persistent arrays earn live credit. Short-lived records and unused slots
        // stay covered by the reservation across resets without a lease call per layer.
        private long reserved = FIXED, partitionLive;
        private Material primary;
        private int depth;
        private long source;

        Scratch(Lease lease) {
            this.lease = lease;
            lease.reserveRequired(PART, FIXED);
            cardinal = new int[4];
            lease.allocated(PART, CONTACTS);
        }

        long bytes() { return reserved; }
        @Override public int size() { return size; }
        @Override public Layer get(int index) { return input[index]; }

        @Override public boolean add(Layer layer) {
            if (input == null || size == input.length) grow();
            input[size++] = layer;
            return true;
        }

        private static long layerBytes(long count) {
            // One uncompressed reference and at most one 64-byte layer record per slot.
            return Math.addExact(Lease.array(Math.multiplyExact(8L, count)), Math.multiplyExact(64L, count));
        }

        private void grow() {
            long capacity = size == 0 ? 4 : Math.multiplyExact(2L, size);
            long twice = Math.multiplyExact(2L, capacity);
            long points = Math.addExact(twice, 2);
            if (points > Integer.MAX_VALUE - 8L) throw new IllegalArgumentException("too many material layer endpoints");
            long charge = Math.addExact(Math.addExact(layerBytes(capacity), layerBytes(twice - 1)),
                Lease.array(Math.multiplyExact(8L, points)));
            lease.reserveRequired(PART, charge);
            var nextInput = size == 0 ? new Layer[(int) capacity] : Arrays.copyOf(input, (int) capacity);
            var nextRanked = new Layer[(int) (twice - 1)];
            var nextEndpoints = new long[(int) points];
            long arrays = Lease.array(8L * nextInput.length) + Lease.array(8L * nextRanked.length)
                + Lease.array(8L * nextEndpoints.length);
            lease.allocated(PART, arrays);
            input = nextInput;
            ranked = nextRanked;
            endpoints = nextEndpoints;
            if (partitionLive != 0) release(reserved - FIXED, partitionLive);
            reserved = Math.addExact(FIXED, charge);
            partitionLive = arrays;
        }

        void reset() {
            if (size != 0) Arrays.fill(input, 0, size, null);
            if (segments != 0) Arrays.fill(ranked, 0, segments, null);
            size = segments = 0;
        }

        boolean hasGravel() {
            for (int i = 0; i < size; i++) if (input[i].material == Material.BED_GRAVEL) return true;
            return false;
        }

        private BlockFacts.Column header(BlockFacts.Column row, Column column) {
            return new BlockFacts.Column(row.x(), row.z(), column.solidTopY, column.waterY, column.wet, primary,
                depth, source, column.bareBedrock, row.geometrySource(), row.section(), List.of(), List.of());
        }

        private void dress(BlockFacts.Packer rows, BlockFacts.Column row, Column column) {
            resolve(column, cardinal);
            rows.dressed(header(row, column), ranked, segments, cardinal);
        }

        void dressGorge(BlockFacts.Packer rows, BlockFacts.Column row, Column column, double cover, long wall,
                        double phase, double thickness, double share, SolveControl control) {
            int contact = column.solidTopY;
            for (int neighbor : cardinal) if (neighbor != NO_Y) contact = Math.min(contact, neighbor);
            long covered = (long) Math.ceil(cover);
            if (covered >= (long) column.solidTopY - contact) {
                dress(rows, row, column);
                return;
            }
            // Rank is a total order. Overlaying the runs on the ordinary winners preserves every
            // comparison, including an existing wall with a smaller source id. Compute depth only
            // after the overlay, since a hard run can split an otherwise over-wide surface.
            rankLayers(column, cardinal);
            if (bands == null) {
                bands = new HardBands();
                lease.allocated(PART, BUFFER);
            }
            bands.pack(rows, row, column, contact, column.solidTopY - covered, wall, phase, thickness, share, control);
        }

        void resolve(Column column, int[] neighborTop) {
            rankLayers(column, neighborTop);
            surface(column, segments == 0 ? null : ranked[segments - 1]);
        }

        private void rankLayers(Column column, int[] neighborTop) {
            if (neighborTop.length != 4) throw new IllegalArgumentException("Cardinal ground shape");
            boolean exposed = false;
            for (int y : neighborTop) exposed |= y != NO_Y && y < column.solidTopY;
            int eligible = 0;
            for (int i = 0; i < size; i++) {
                var layer = input[i];
                if (column.bareBedrock && layer.topY >= column.solidTopY) {
                    if ((long) column.solidTopY - 1 < layer.bottomY) continue;
                    layer = new Layer(layer.material, layer.source, layer.bottomY, column.solidTopY - 1);
                }
                if (layer.bottomY <= column.solidTopY && permits(column, layer.material, exposed)) input[eligible++] = layer;
            }
            if (eligible < size) Arrays.fill(input, eligible, size, null);
            size = eligible;
            if (size == 1) {
                var layer = input[0];
                ranked[segments++] = layer.topY <= column.solidTopY ? layer
                    : new Layer(layer.material, layer.source, layer.bottomY, column.solidTopY);
            } else if (size > 1) {
                partition(column.solidTopY);
            }
        }

        private void surface(Column column, Layer top) {
            if (top != null && top.topY != column.solidTopY) top = null;
            if (column.wet == WetKind.WETLAND && (top == null || top.material != Material.WETLAND_MUD)) {
                throw new IllegalStateException("A certified wetland column requires top mud evidence");
            }
            primary = column.bareBedrock || top == null ? Material.BASE : top.material;
            source = primary == Material.BASE ? NO_KEY : top.source;
            depth = primary == Material.BASE ? 0 : Math.toIntExact((long) top.topY - top.bottomY + 1);
        }

        private void partition(int solidTop) {
            int n = 0;
            for (int i = 0; i < size; i++) {
                Layer layer = input[i];
                endpoints[n++] = layer.bottomY;
                endpoints[n++] = (long) Math.min(layer.topY, solidTop) + 1;
            }
            // Original layers are ordered runs, with only a few top layers interleaved.
            // Sort in place to avoid any size-dependent library merge buffer.
            for (int i = 1; i < n; i++) {
                long value = endpoints[i];
                int pos = i;
                while (pos > 0 && endpoints[pos - 1] > value) {
                    endpoints[pos] = endpoints[pos - 1];
                    pos--;
                }
                endpoints[pos] = value;
            }
            for (int i = 1; i < n; i++) {
                if (endpoints[i] == endpoints[i - 1]) continue;
                int start = Math.toIntExact(endpoints[i - 1]);
                Layer best = winner(this, start);
                if (best == null) continue;
                int top = Math.toIntExact(endpoints[i] - 1);
                if (segments != 0) {
                    var before = ranked[segments - 1];
                    if ((long) before.topY + 1 == start && before.material == best.material && before.source == best.source) {
                        ranked[segments - 1] = new Layer(before.material, before.source, before.bottomY, top);
                        continue;
                    }
                }
                ranked[segments++] = new Layer(best.material, best.source, start, top);
            }
        }

        /** Merge each successive hard or soft interval with the ascending ordinary partition.
         * Short rows fit in the first scan. Longer rows replay the same doubles for each visible
         * side and finally for the layers, without sampling the reader or retaining more runs. */
        private final class HardBands {
            private static final int COUNT = -1, VERTICAL = 4;
            private final Layer[] buffered = new Layer[BUFFERED];
            private BlockFacts.Packer output;
            private long wall, nextY, pendingSource;
            private int side, index, count, faces, bottom, top;
            private Material pending;

            void pack(BlockFacts.Packer rows, BlockFacts.Column row, Column column, int contact, long rockTop,
                      long source, double phase, double thickness, double share, SolveControl control) {
                output = rows;
                wall = source;
                count = faces = 0;
                for (side = COUNT; side <= VERTICAL; side++) {
                    if (side >= 0 && side < VERTICAL && (cardinal[side] == NO_Y || cardinal[side] >= column.solidTopY)) continue;
                    scan(contact, rockTop, phase, thickness, share, control);
                    if (side != COUNT) continue;
                    surface(column, pending == null ? null : new Layer(pending, pendingSource, bottom, top));
                    var header = header(row, column);
                    if (count <= buffered.length) {
                        rows.dressed(header, buffered, count, cardinal);
                        return;
                    }
                    rows.begin(header, faces, count);
                }
            }

            private void scan(int contact, long rockTop, double phase, double thickness, double share, SolveControl control) {
                index = 0;
                nextY = (long) NO_Y + 1;
                pending = null;
                boolean hard = false;
                for (long y = (long) contact + 1; y <= rockTop; y++) {
                    if ((y & 255) == 0) control.check();
                    boolean current = CliffBands.hard(y, phase, thickness, share);
                    if (current != hard) {
                        through((int) (y - 1), hard);
                        hard = current;
                    }
                }
                if (hard) through((int) rockTop, true);
                through(Integer.MAX_VALUE, false);
                flush();
            }

            // Consume ordinary winners once per scan, splitting only at actual hardness changes.
            private void through(int end, boolean hard) {
                while (index < segments && ranked[index].bottomY <= end) {
                    var layer = ranked[index];
                    if (hard && nextY < layer.bottomY) append(Material.BEDROCK_GORGE_WALL, wall, (int) nextY, layer.bottomY - 1);
                    int from = (int) Math.max(nextY, layer.bottomY), to = Math.min(end, layer.topY);
                    if (hard && better(Material.BEDROCK_GORGE_WALL, wall, layer.material, layer.source)) {
                        append(Material.BEDROCK_GORGE_WALL, wall, from, to);
                    } else {
                        append(layer.material, layer.source, from, to);
                    }
                    nextY = (long) to + 1;
                    if (to < layer.topY) return;
                    index++;
                }
                if (hard && nextY <= end) append(Material.BEDROCK_GORGE_WALL, wall, (int) nextY, end);
                nextY = (long) end + 1;
            }

            private void append(Material material, long source, int from, int to) {
                if (pending == material && pendingSource == source && (long) top + 1 == from) {
                    top = to;
                    return;
                }
                flush();
                pending = material;
                pendingSource = source;
                bottom = from;
                top = to;
            }

            private void flush() {
                if (pending == null) return;
                if (side == COUNT) {
                    if (count < buffered.length) buffered[count] = new Layer(pending, pendingSource, bottom, top);
                    count = Math.incrementExact(count);
                    for (int y : cardinal) if (y != NO_Y && top > y) faces = Math.incrementExact(faces);
                } else if (side == VERTICAL) {
                    output.span(pending, pendingSource, bottom, top);
                } else if (top > cardinal[side]) {
                    output.putByte(side);
                    output.span(pending, pendingSource, Math.max(bottom, cardinal[side] + 1), top);
                }
            }
        }

        private void release(long capacity, long live) {
            lease.releaseReserved(PART, capacity - live);
            lease.retire(PART, live);
        }

        @Override public void close() {
            if (reserved == 0) return;
            try (var held = detail) {
                detail = null;
                long live = CONTACTS + partitionLive + (bands == null ? 0 : BUFFER);
                input = ranked = null;
                endpoints = null;
                bands = null;
                release(reserved, live);
                reserved = 0;
            }
        }
    }

    private static boolean permits(Column column, Material kind, boolean exposed) {
        return switch (kind) {
            case BED_GRAVEL -> activeWater(column.wet) && !column.bareBedrock;
            case BEDROCK_GORGE_WALL -> exposed && column.activeGorge;
            case WETLAND_MUD -> column.wet == WetKind.WETLAND;
            case TERRACE_GRAVEL, DRY_PALEOCHANNEL -> column.wet == WetKind.DRY;
            case OXBOW_WETLAND -> column.wet == WetKind.DRY || column.wet == WetKind.OXBOW || column.wet == WetKind.WETLAND;
            case TALUS, ALLUVIAL_PLAIN, COLLUVIAL_SLOPE -> true;
            case BASE -> false;
        };
    }

    private static boolean activeWater(WetKind wet) { return wet == WetKind.RIVER || wet == WetKind.OPEN_BRANCH; }

    private static int rank(Material kind) {
        return switch (kind) {
            case BED_GRAVEL -> 0;
            case WETLAND_MUD -> 1;
            case BEDROCK_GORGE_WALL -> 2;
            case TERRACE_GRAVEL -> 3;
            case OXBOW_WETLAND -> 4;
            case DRY_PALEOCHANNEL -> 5;
            case TALUS -> 6;
            case ALLUVIAL_PLAIN -> 7;
            case COLLUVIAL_SLOPE -> 8;
            case BASE -> 9;
        };
    }

    private static boolean better(Material material, long source, Material other, long otherSource) {
        return rank(material) < rank(other) || (material == other && source < otherSource);
    }

    private static Layer winner(List<Layer> layers, int y) {
        Layer best = null;
        for (int i = 0; i < layers.size(); i++) {
            Layer l = layers.get(i);
            if (y < l.bottomY || y > l.topY) continue;
            if (best == null || better(l.material, l.source, best.material, best.source)) best = l;
        }
        return best;
    }
}

