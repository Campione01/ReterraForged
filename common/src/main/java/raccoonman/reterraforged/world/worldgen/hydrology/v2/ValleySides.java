package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** One dry section from the sealed edge of the water to the shoulder of the valley. */
final class ValleySides {
    private ValleySides() {}

    static void shape(FluvialReader r, ChannelWindow window, StoredForm.Tile tile, int x, int z,
                      double surface, BlockSample out) {
        int q = window.nearest;
        double edge = window.nearestEdge, width = window.nearestWidth;
        if (q < 0 || surface <= r.h.seaLevel || window.remaining <= 0
                || !SideField.water(r, q) || ChannelBanks.gorge(r.v, q)) return;

        SideField f = out.sides;
        if (f == null) out.sides = f = new SideField(SideSteps.rowSize(out));
        f.sample(r, x, z);
        if (f.allow <= 0) return;
        // Follow the local plane at the water. Farther up the bank the common profile
        // spreads a plunge or a short, high spring across the neighbouring sections.
        double level = f.level;
        double plane = level;
        if (edge < 8) {
            plane = r.sectionLevel(q, window.nearestT);
            double slack = 1.75 + 0.7 * edge;
            double local = Math.clamp(level, plane - slack, plane + slack);
            level = local + Planform.smooth((edge - 1) / 7) * (level - local);
        }
        double relief = surface - level;
        double creek = Planform.smooth((8 - f.width) * 0.5);
        double tall = Planform.smooth((relief - 8) / 8);
        double energetic = 1 - (1 - f.rapid) * (1 - f.steep);
        double broad = Math.max(f.outlet, Planform.smooth((f.width - 12) / 8));
        double bank = broad * Planform.smooth((relief - 3) / 3);
        double active = 1 - (1 - energetic) * (1 - tall) * (1 - creek) * (1 - bank);
        if (active <= 0) return;
        // A nearer, narrower tributary does not end the wider valley. Both the closest
        // distance and the remaining run vary continuously across the handoff.
        double reach = edge + window.remaining;
        double protectedLand = protection(tile, out);
        double strength = active * f.allow * (1 - protectedLand * Planform.smooth(edge / Math.max(12, relief)));
        if (strength <= 0) return;
        if (r.v.table != null && edge < 3 && surface <= plane + 3) {
            double row = RiverSection.row(r.v, r.arcAt, r.streamAt[q], q, window.nearestT);
            if (RiverSection.motion(r.v.table, r.streamAt[q], row, width * 0.5,
                    RiverSection.right(r.v, q, x, z)) > edge) return;
        }

        double rock = tile.rock == null ? 0 : RasterStencil.hardness(tile, out.rockRow, out.wu, out.wv);
        double hard = f.hard + (1 - f.hard) * rock;
        double strip = 2 + Planform.smooth((f.width - 10) / 16);
        strip += (CreekSides.REACH - strip) * creek;
        double crest = 1 + (1 - creek) * 2 * Math.max(0, f.face);
        double grade = 0.35 + 0.15 * f.face;
        grade += creek * (CreekSides.grade(x, z) - grade);
        double toe = level + crest + grade * strip;
        double d = edge - strip, run = reach - strip;
        double apron = f.apron;
        double target = level + crest + grade * edge;
        if (d > 0) {
            double slope = 1.2 + 0.2 * f.face + hard * (0.9 + 0.1 * f.face);
            double rise = rise(d, apron, slope);
            if (hard > 0 && d > apron) {
                double drift = ValueNoise.at(617, x / 42.0, z / 42.0);
                double shelf = ledge(out, d, run, toe, surface - toe, apron, slope, rise, drift);
                rise += hard * (shelf - rise);
                if (hard < 0.5) out.columnClass &= ~ColumnClass.LEDGE;
            }
            if (relief > 20 && edge > 10 && apron + strip > 10) {
                double cut = SideGullies.cut(r.streamAt[q], f.along, edge, apron + strip, rise, relief) * (1 - hard);
                if (cut > 0) {
                    rise -= cut;
                    out.columnClass |= ColumnClass.GULLY;
                }
            }
            if (d <= apron && rise <= 0.7 * d) {
                out.columnClass |= ColumnClass.of(ColumnClass.GRAIN_LEAVE, ColumnClass.PLACE_SCREE, 0, 0);
            }
            target = toe + rise;
        }
        // The hillside has a grade of its own. Both the incision and its derivative
        // vanish at the rim so the section meets that grade.
        double cut = taper(surface - target, edge, reach);
        if (r.rp.looseBanks && hard < 0.5 && edge < 20 && width >= 8) {
            double hill = surface - strength * cut;
            double loose = LooseBank.target(r, q, window.nearestT, x, z, width, edge, plane, hill, strength);
            if (loose < hill) {
                cut = Math.max(surface - hill, taper(surface - loose, edge, reach));
                strength = 1;
            }
        }
        out.sideShare = Math.min(1, strength);
        out.sideWide = cut;
        // The remaining reach includes the bank zone of every overlapping stream.
        // Do not lose the wider bank where a tributary becomes the nearer channel.
        if (edge > SideSteps.BANK && window.remaining < r.rp.sideReach) {
            out.shoulderDistance = (int) Math.ceil(edge);
        }
        out.rockHard = hard;
        out.shape |= ColumnComposer.VALLEY_SIDE;
        if (creek > 0.5 && edge <= CreekSides.REACH) out.shape |= ColumnComposer.CREEK_SIDE;
    }

    private static double taper(double depth, double edge, double reach) {
        if (depth <= 0) return 0;
        double u = edge / reach, left = 1 - u;
        // Shallow cuts can follow the entire profile. Ease out that allowance too
        // when returning to the original slope.
        double free = 0.45 * reach * left * left;
        if (depth <= free) return depth;
        return free + (depth - free) * left * left * (1 + u);
    }

    private static double protection(StoredForm.Tile tile, BlockSample out) {
        double share = 0;
        for (int b = 0; b < 4; b++) {
            int row = out.rockRow + b * StoredForm.EDGE;
            for (int a = 0; a < 4; a++) {
                int i = row + a;
                int flags = tile.flags[i];
                int extra = tile.flags2 == null ? 0 : tile.flags2[i];
                double hold = (flags & (StoredForm.LAKE | StoredForm.FILLED)) != 0
                    || (extra & (StoredForm.ENTRENCHED | StoredForm.TERRACE_MASK | StoredForm.CORRIDOR)) != 0
                    ? 1 : (flags & StoredForm.FLOODPLAIN) != 0 ? 0.75 : 0;
                share += hold * out.wu[a] * out.wv[b];
            }
        }
        return Math.min(1, share);
    }

    // The wall can keep a shelf only when the upper slope can meet the shoulder again.
    static double ledge(BlockSample out, double d, double run, double toe, double relief,
                        double apron, double slope, double target) {
        return ledge(out, d, run, toe, relief, apron, slope, target, 0.5);
    }

    private static double ledge(BlockSample out, double d, double run, double toe, double relief,
                               double apron, double slope, double target, double drift) {
        double start = Math.max(3, apron + (0.18 + 0.2 * drift) * (run - apron));
        double span = Math.min(3 + 2 * drift, (run - apron) * 0.24);
        double end = start + span;
        if (span <= 1 || d < start) return target;
        // Resume the same grade above a bench, without catching up the lost rise in a short step.
        double bench = 0.6 * apron + slope * (start - apron);
        if (span >= 2 && d <= end && bench < relief && shoulder(end, run, relief) <= bench) {
            out.columnClass = ColumnClass.LEDGE;
        }
        double shelf = Math.min(target, bench + slope * Math.max(0, d - end));
        return target + Planform.smooth(span - 1) * (shelf - target);
    }

    /** Positive exposure is the outside of the turn. The long alternating reaches matter only near zero curvature. */
    static double exposure(double bank, double along, int seed, boolean right) {
        double bend = Math.clamp(bank * 4, -1, 1);
        double phase = along / (320 + (seed & 127)) + ((seed >>> 8) & 255) / 256.0;
        double straight = Math.clamp(12 * Math.abs(phase - Math.floor(phase) - 0.5) - 3, -1, 1);
        double share = Planform.smooth(Math.abs(bend));
        return bend * share + (right ? straight : -straight) * (1 - share);
    }

    static double apron(double width, double face, double along, int seed) {
        double phase = along / (54 + (seed & 15)) + ((seed >>> 16) & 255) / 256.0;
        double drift = Planform.smooth(Math.abs(2 * (phase - Math.floor(phase)) - 1));
        double mild = 8 + 10 * drift, steep = 6 * drift;
        return (mild + (steep - mild) * (0.5 + 0.5 * face)) * (width < 8 ? 0.5 : 1);
    }

    private static double rise(double d, double apron, double slope) {
        return d < apron ? d * (0.5 + 0.1 * d / apron) : 0.6 * apron + slope * (d - apron);
    }

    static double wall(double d, double run, double relief, double apron, double slope) {
        return Math.min(relief, Math.max(rise(d, apron, slope), shoulder(d, run, relief)));
    }

    // Return to the uncut ground without forcing the remaining rise into the last few blocks.
    private static double shoulder(double d, double run, double relief) {
        return relief - 2.7 * (run - d);
    }
}
