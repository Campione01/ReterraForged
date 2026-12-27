package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;

/** Fine sediment accumulates just inside the two abandoned ends, away from the active shortcut. */
final class CoursePlugs {
    private record Plug(double x, double z, double radius) {}
    private final ArrayList<Plug> plugs = new ArrayList<>();

    void leave(Planform.Cutoff cut) {
        int last = cut.loopX.length - 1;
        place(cut, 0, 1);
        place(cut, last, last - 1);
    }

    private void place(Planform.Cutoff cut, int neck, int end) {
        double dx = cut.loopX[end] - cut.loopX[neck], dz = cut.loopZ[end] - cut.loopZ[neck];
        double span = Math.hypot(dx, dz);
        if (span == 0) return;
        double t = Math.min(1, cut.width / span);
        plugs.add(new Plug(cut.loopX[neck] + t * dx, cut.loopZ[neck] + t * dz, 1.25 * cut.width));
    }

    double softness(double x, double z) {
        double share = 1;
        for (int i = 0; i < plugs.size(); i++) {
            Plug plug = plugs.get(i);
            double dx = x - plug.x, dz = z - plug.z;
            double r2 = (dx * dx + dz * dz) / (plug.radius * plug.radius);
            if (r2 < 1) share = Math.min(share, 0.03 + 0.97 * Planform.smooth(r2));
        }
        return share;
    }
}
