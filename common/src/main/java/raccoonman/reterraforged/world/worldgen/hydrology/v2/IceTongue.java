package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierPlan.Valley;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierIce.*;

/** The mapped glacier ends where a wet or certified column already has a floor. */
final class IceTongue {
    /** In the plane of the distances to rock: neither ice nor rock, but water, the shaft or an open tunnel. Nothing sheds rubble there. */
    private static final byte OPEN = 101;
    private final Valley valley;
    private final GlacierPlan.Settings settings;
    private final int seed;
    private final double[] x, z, arc;
    private final double join;
    private final int side;
    private final int w, h;
    /** Blocks from the snout to the melt shaft over the tunnel, NaN without one, and its radius. */
    private double shaft = Double.NaN, opening;

    IceTongue(Valley valley, GlacierPlan.Settings settings, int seed) {
        this.valley = valley;
        this.settings = settings;
        this.seed = seed;
        w = (valley.width() - 1) * valley.step();
        h = (valley.height() - 1) * valley.step();
        int[] line = valley.axis();
        int n = line.length;
        x = new double[n];
        z = new double[n];
        arc = new double[n];
        for (int j = 0; j < n; j++) {
            int radius = Math.min(4, Math.min(j, n - j - 1));
            for (int k = -radius; k <= radius; k++) {
                double weight = (radius + 1.0 - Math.abs(k)) / ((radius + 1) * (radius + 1));
                x[j] += weight * valley.worldX(line[j + k]);
                z[j] += weight * valley.worldZ(line[j + k]);
            }
            if (j > 0) arc[j] = arc[j - 1] + Math.hypot(x[j] - x[j - 1], z[j] - z[j - 1]);
        }
        side = Integer.signum(valley.moraine());
        join = arc[Math.abs(valley.moraine())];
    }

    private static final class Station {
        double along, across;
    }

    // Bound the projection over a short row. For either sign of dx, t*dx lies between 0 and dx.
    // Subtract those same rounded endpoints from the pixel offsets to enclose every computed residual.
    // The extended last tangent always participates. Keep the original order, including distance ties.
    private int candidates(int[] chords, int first, int last, int pz) {
        double limit = Double.POSITIVE_INFINITY;
        for (int i = 1; i + 1 < x.length; i++) {
            if (arc[i] == arc[i - 1]) continue;
            double dx = x[i] - x[i - 1], dz = z[i] - z[i - 1];
            double v = pz - z[i - 1];
            double farX = Math.max(Math.abs(first - x[i - 1] - Math.max(0, dx)),
                                   Math.abs(last - x[i - 1] - Math.min(0, dx)));
            double farZ = Math.max(Math.abs(v), Math.abs(v - dz));
            limit = Math.min(limit, farX * farX + farZ * farZ);
        }
        int count = 0;
        for (int i = 1; i + 1 < x.length; i++) {
            double dx = x[i] - x[i - 1], dz = z[i] - z[i - 1];
            double v = pz - z[i - 1];
            double nearX = Math.max(0, Math.max(first - x[i - 1] - Math.max(0, dx),
                                               Math.min(0, dx) - (last - x[i - 1])));
            double nearZ = Math.max(0, Math.max(v - Math.max(0, dz), Math.min(0, dz) - v));
            if (nearX * nearX + nearZ * nearZ <= limit) chords[count++] = i;
        }
        if (x.length > 1) chords[count++] = x.length - 1;
        return count;
    }

    private void station(Station out, int px, int pz, int[] chords, int count) {
        double best = Double.POSITIVE_INFINITY;
        for (int k = 0; k < count; k++) {
            int i = chords[k];
            double dx = x[i] - x[i - 1], dz = z[i] - z[i - 1];
            double length = arc[i] - arc[i - 1];
            if (length == 0) continue;
            double u = px - x[i - 1], v = pz - z[i - 1];
            // Extend the last tangent through the front so that the tunnel comes out in daylight.
            double t = Math.clamp((u * dx + v * dz) / (length * length), 0, i + 1 == x.length ? 1 + 48 / length : 1);
            u -= t * dx;
            v -= t * dz;
            double r = u * u + v * v;
            if (r >= best) continue;
            best = r;
            out.along = arc[i - 1] + t * length;
            out.across = Math.copySign(Math.sqrt(r), v * dx - u * dz);
        }
    }

    private boolean touches(int i) {
        for (int b = -1; b <= 2; b++) for (int a = -1; a <= 2; a++) {
            int n = i + b * valley.width() + a;
            if (valley.roof()[n] > valley.bed()[n]) return true;
        }
        return false;
    }

    void survey(GlacierIce.Builder rows, GlacierBasins.Floor floor, int minY, int maxYExclusive, SolveControl control) {
        survey(rows, floor, minY, maxYExclusive, control, false);
    }

    void survey(GlacierIce.Builder rows, GlacierBasins.Floor floor, int minY, int maxYExclusive, SolveControl control,
                boolean iceShores) {
        var surface = new GlacierSurface(valley, seed, settings.crevasses());
        var point = new GlacierSurface.Column();
        var along = new Station();
        long[] columns = new long[w * h];
        byte[] margin = new byte[w * h];
        int step = valley.step();
        for (int j = step; j < h - step; j += step) {
            control.check();
            for (int k = step; k < w - step; k += step) {
                if (!touches(j / step * valley.width() + k / step)) continue;
                for (int b = j; b < j + step; b++) for (int a = k; a < k + step; a++) {
                    if (surface.needsFloor(a, b)) margin[b * w + a] = 100;
                }
            }
        }
        // Once the floor has been read its slot holds the exact station for the debris pass.
        double[] station = new double[w * h], offset = new double[w * h];
        var survey = iceShores && floor instanceof GlacierBasins.Survey s ? s : null;
        if (survey == null) floor.read(valley.x(), valley.z(), w, margin, station);
        else survey.survey(valley.x(), valley.z(), w, margin, station, columns, null);
        // Until the stations are known the plane of their offsets holds the way to the nearest refused column.
        int firstLake = distances(station, offset, margin);
        if (firstLake >= 0) surface = new GlacierSurface(calved(offset), seed, settings.crevasses());
        if (settings.tunnels()) pierce(surface);
        int[] lakes = null;
        // One index per axis point in the existing 32-byte-per-column valley workspace.
        int[] chords = new int[x.length];
        if (survey != null && firstLake >= 0 && firstLake < margin.length) {
            IntSet owned = banks(surface, firstLake, margin, station, chords, control);
            if (!owned.isEmpty()) {
                survey.survey(valley.x(), valley.z(), w, margin, station, columns, owned);
                floor = (px, pz, width, wanted, ground) -> survey.survey(px, pz, width, wanted, ground, null, owned);
            }
        }
        int cells = 0, runs = 0;
        for (int j = step; j < h - step; ++j) {
            control.check();
            int pz = valley.z() + j;
            int last = -1, count = 0;
            for (int k = step; k < w - step; ++k) {
                int index = j * w + k;
                if (margin[index] == 0) continue;
                columns[index] = 0;
                if (margin[index] == GlacierBasins.Floor.LAKE) {
                    if (lakes == null) lakes = new int[w * h];
                    lakes[index] = (int) station[index];
                    margin[index] = OPEN;
                    continue;
                }
                margin[index] = 0;
                int px = valley.x() + k;
                double ground = station[index];
                if (!Double.isFinite(ground)) {
                    margin[index] = OPEN;
                    continue;
                }
                surface.sample(px, pz, ground, point);
                if (point.roof < ground + 1) continue;
                if (k > last) {
                    last = Math.min(k + 31, w - step - 1);
                    count = candidates(chords, px, valley.x() + last, pz);
                }
                station(along, px, pz, chords, count);
                station[index] = along.along;
                offset[index] = along.across;
                columns[index] = lay(px, pz, point, along);
                margin[index] = OPEN;
                if (columns[index] != 0) {
                    margin[index] = 100;
                    cells++;
                    if (columns[index - 1] == 0) runs++;
                } else {
                    station[index] = IceLake.OPENING;
                }
            }
        }
        for (int p = w + 1; p < columns.length - w - 1; ++p) relax(margin, p, -1);
        for (int p = columns.length - w - 2; p > w; --p) relax(margin, p, 1);
        Station spur = spur(margin, station, offset);
        for (int j = 1; j < h - 1; j++) {
            control.check();
            for (int i = j * w + 1; i < (j + 1) * w - 1; i++) {
                if (columns[i] == 0 || has(columns[i], CRACK | TUNNEL)) continue;
                int px = valley.x() + i % w, pz = valley.z() + j;
                along.along = station[i];
                along.across = offset[i];
                columns[i] = debris(columns[i], px, pz, margin[i] / 3.0, along, spur);
            }
        }
        GlacierCover.dress(valley, seed, columns, margin, control);
        if (lakes != null) {
            var lake = new IceLake(valley, seed, x, z, arc);
            if (lake.shape(columns, lakes, station, offset, margin, control, iceShores ? floor : null)) {
                cells = runs = 0;
                for (int i = w; i < columns.length - w; i++) {
                    if (columns[i] == 0) continue;
                    cells++;
                    if (columns[i - 1] == 0) runs++;
                }
            }
        }
        GlacierSupport.anchor(columns, w, margin, minY, maxYExclusive, control);
        rows.append(valley.x(), valley.z(), columns, w, cells, runs);
    }

    /** Melt water breaks through to the tunnel where its roof is stretched most. An even roof stays whole. */
    private void pierce(GlacierSurface surface) {
        double end = arc[arc.length - 1], most = 0.3;
        int i = arc.length - 1;
        for (double away = 20; away <= 140 && away < end; away += 4) {
            while (arc[i - 1] > end - away) --i;
            double t = (end - away - arc[i - 1]) / (arc[i] - arc[i - 1]);
            double tension = surface.tension(x[i - 1] + t * (x[i] - x[i - 1]), z[i - 1] + t * (z[i] - z[i - 1]));
            if (tension <= most) continue;
            most = tension;
            shaft = away;
        }
        opening = 1.4 + 2.4 * most;
    }

    // Only the wet faces decide ownership. Use the same laid ice and station as the final shore pass.
    private IntSet banks(GlacierSurface surface, int first, byte[] margin, double[] ground, int[] chords, SolveControl control) {
        var banks = new IntOpenHashSet();
        var fronts = new IntOpenHashSet();
        var point = new GlacierSurface.Column();
        var along = new Station();
        int[] faces = {-1, 1, -w, w};
        for (int i = first; i < margin.length; i++) {
            if (margin[i] != GlacierBasins.Floor.LAKE) continue;
            int lake = ((int) ground[i] & 65535) - 1;
            if (fronts.contains(lake)) continue;
            control.check();
            for (int face : faces) {
                int p = i + face;
                if (margin[p] <= 0 || !Double.isFinite(ground[p])) continue;
                int px = valley.x() + p % w, pz = valley.z() + p / w;
                surface.sample(px, pz, ground[p], point);
                if (point.roof < ground[p] + 1) continue;
                station(along, px, pz, chords, candidates(chords, px, px, pz));
                long col = lay(px, pz, point, along);
                if (col == 0) continue;
                if (IceLake.front(col, arc[arc.length - 1] - along.along, along.across)) {
                    fronts.add(lake);
                    banks.remove(lake);
                    break;
                }
                banks.add(lake);
            }
        }
        return banks;
    }

    /** Distance to refused ground. Return the first lake index, the plane length without lakes, or -1 without refusals. */
    private int distances(double[] ground, double[] away, byte[] margin) {
        boolean any = false;
        int first = ground.length;
        for (int i = 0; i < ground.length; ++i) {
            if (margin[i] == GlacierBasins.Floor.LAKE && i < first) first = i;
            boolean refused = Double.isNaN(ground[i]) || margin[i] == GlacierBasins.Floor.LAKE;
            any |= refused;
            away[i] = refused ? 0 : Double.POSITIVE_INFINITY;
        }
        if (!any) return -1;
        // The unsurveyed ring stays at infinity on all four sides.
        for (int j = 1; j < h - 1; ++j) {
            for (int i = 1; i < w - 1; ++i) approach(away, j * w + i, -1);
        }
        for (int j = h - 2; j > 0; --j) {
            for (int i = w - 2; i > 0; --i) approach(away, j * w + i, 1);
        }
        return first;
    }

    private void approach(double[] away, int i, int dir) {
        int side = i + dir * w;
        double straight = Math.min(away[i + dir], away[side]) + 1;
        double diagonal = Math.min(away[side - 1], away[side + 1]) + Math.sqrt(2);
        away[i] = Math.min(away[i], Math.min(straight, diagonal));
    }

    /** Ice at water stands in one front and rises behind it like ice that yields under its own weight.
     * Only the nodes come down. Taken for each column, the distance would rule every tooth of the shore into the slope. */
    private Valley calved(double[] away) {
        float[] roof = valley.roof().clone();
        for (int p = 0; p < roof.length; ++p) {
            int i = p % valley.width(), j = p / valley.width();
            if (i == valley.width() - 1 || j == valley.height() - 1) continue;
            int x = valley.worldX(p), z = valley.worldZ(p);
            double front = ValleyIce.FRONT + 5 * ShoreCurve.noise(seed + 164, x, z, 71);
            double climb = 42 + 14 * ShoreCurve.noise(seed + 165, x, z, 130);
            double most = Math.sqrt(front * front + climb * away[(j * w + i) * valley.step()]);
            roof[p] = (float) Math.min(roof[p], valley.bed()[p] + most);
        }
        return new Valley(valley.x(), valley.z(), valley.width(), valley.height(), valley.step(), valley.rock(), valley.bed(), roof,
            valley.axis(), valley.branches(), valley.supply(), valley.moraine());
    }

    private void relax(byte[] margin, int i, int dir) {
        if (margin[i] == OPEN) return;
        int side = i + dir * w;
        int d = Math.min(margin[i + dir], margin[side]) + 3;
        int diagonal = Math.min(margin[side - 1], margin[side + 1]) + 4;
        margin[i] = (byte) Math.min(margin[i], Math.min(d, diagonal));
    }

    private long lay(int px, int pz, GlacierSurface.Column c, Station s) {
        int rock = (int) Math.floor(c.bed);
        int bottom = rock + 1;
        int roof = (int) Math.floor(c.roof);
        double distance = arc[arc.length - 1] - s.along;
        int flags = c.fracture > 0.8 ? CRACK : 0;
        double slow = ShoreCurve.noise(seed + 110, px, pz, 49);
        double fine = ShoreCurve.noise(seed + 111, px, pz, 8);
        // A steep, irregular snout where the confined ice breaks off above the portal.
        double advance = ShoreCurve.fade(distance - 68, 55);
        double front = advance * ShoreCurve.fade(Math.abs(s.across) - 54 - 9 * slow, 32);
        if (front > 0) {
            double calving = ShoreCurve.fade(distance - 7 - 8 * slow, 22);
            double cliff = Math.min(12, Math.max(0, 23 + 5 * slow - (roof - rock)));
            roof += (int) Math.round(front * calving * cliff * Math.min(1, (roof - rock) / 9.0));
        }
        if (settings.tunnels() && distance < 152) {
            double bend = 3.8 * ShoreCurve.noise(seed + 158, distance, 0, 39);
            double throat = s.across - bend;
            double half = 5.8 + 1.4 * slow - distance * 0.022;
            double arch = 1 - throat * throat / (half * half);
            if (arch > 0) {
                int gap = (int) Math.round((7.5 + 1.2 * fine) * Math.sqrt(arch) * ShoreCurve.fade(distance - 152, 28));
                if (gap > 0) {
                    bottom += gap;
                    if (bottom + 3 > roof) return 0;
                    flags |= TUNNEL;
                    if (Math.hypot(throat, distance - shaft) < opening + fine) return 0;
                }
            }
        }
        if (c.fracture > 4 && bottom == rock + 1 && roof >= bottom + BRIDGE_FLOOR_DEPTH && slow + fine * 0.35 > 0.23) {
            roof += (int) c.fracture;
            flags |= BRIDGE;
        }
        return pack(rock, bottom, roof, PACKED, flags);
    }

    /** The central moraine starts at the last exposed rock between the two tributaries. */
    private Station spur(byte[] margin, double[] station, double[] offset) {
        if (side == 0) return null;
        Station s = new Station(), source = null;
        double best = Double.POSITIVE_INFINITY;
        for (int p = w; p < margin.length - w; ++p) {
            if (margin[p] != 3) continue;
            s.along = station[p];
            s.across = offset[p];
            if (side * s.across < 6 || s.along > join + 45 || s.along < join - 195) continue;
            double score = Math.abs(s.along - join) * 0.6 + Math.abs(s.across);
            if (score < best) {
                best = score;
                if (source == null) source = new Station();
                source.along = s.along;
                source.across = s.across;
            }
        }
        return source;
    }

    private long debris(long col, int px, int pz, double away, Station s, Station spur) {
        double flow = s.along / arc[arc.length - 1];
        double stones = ShoreCurve.noise(seed + 162, px, pz, 4);
        double bank = ShoreCurve.noise(seed + 161, px, pz, 21);
        if (away <= 25) {
            double supply = ShoreCurve.noise(seed + 160, px, pz, 87);
            double bias = Math.copySign(4.5, s.across) * ((seed & 1) == 0 ? 1 : -1);
            double width = Math.clamp(15 * flow - 3 + bias + 23 * supply + 6 * bank + 2 * stones, 0, 25);
            double bench = width - away;
            if (bench > 0) {
                int rise = (int) Math.clamp(0.22 * bench + stones + 0.8 * bank, 0, 5);
                int top = stones + 0.47 * bank > -0.12 ? GRAVEL : ANDESITE;
                return pack(rock(col), base(col), roof(col) + rise, top, flags(col) | DEBRIS);
            }
        }
        if (spur == null || s.along < spur.along) return col;
        double age = s.along - spur.along;
        double mix = 1 - Math.exp(-age / 174);
        double drift = ShoreCurve.noise(seed + 163, s.along, 0, 66);
        double centre = spur.across + (side * 10 + 10 * drift - spur.across) * mix;
        double r = Math.abs(s.across - centre) / (1.7 + mix * (13 + 5 * bank));
        if (r >= 1) return col;
        double load = 1.35 - mix - 0.61 * r + 0.52 * stones + 0.42 * bank;
        if (load <= 0) return col;
        int top = load > 0.71 ? ANDESITE : load > 0.28 ? GRAVEL : GRIT;
        return pack(rock(col), base(col), roof(col) + (load > 1.1 ? 1 : 0), top, flags(col) | DEBRIS);
    }
}
