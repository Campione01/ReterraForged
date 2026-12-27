package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import javax.imageio.ImageIO;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;

/** Geometry plates. The stored replay uses published widths and the wet classification in place of the solve's climate. */
final class CourseBranchPicture {
    private static final int SIZE = 848;
    private static final Color INK = new Color(0x1c393d);
    private static final Color WATER = new Color(0x176780);

    static void draw(String folder) throws IOException {
        var path = Path.of(folder);
        var marsh = new CourseBranches.Plain(0, 0, 8, 161, 97, 63, i -> {
            double x = i % 161, z = i / 161;
            return 81 + 1.3 * ValueNoise.at(41, x / 9, z / 9) + Math.max(0, Math.abs(z - 48) - 16) * 0.4;
        }, (x, z) -> 1.3f, y -> (int) Math.floor(y));
        plate(path.resolve("plain.png"), CourseBranchesTest.swamp(28.4), marsh, new ReadParameters(), "Wet plain   /   28.4 blocks wide   /   fixture");
        String input = System.getenv("RTF_BRANCH_SOURCE");
        if (input == null) return;
        var store = new HydrologyArtifactStore(Path.of(input), ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(),
            CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.WORLD);
        var raster = new ArtifactKey(ArtifactKind.RASTER, RasterContainer.SEMANTIC_VERSION,
            ArtifactFingerprint.parse(System.getenv("RTF_BRANCH_RASTER")));
        var vectors = new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION,
            ArtifactFingerprint.parse(System.getenv("RTF_BRANCH_VECTORS")));
        var saved = StoredFormFiles.read(store, ArtifactLimits.PREVIEW, raster, vectors);
        var h = saved.header;
        var ground = new CourseBranches.Plain(h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel,
            i -> height(saved, i), (x, z) -> 1.25f, y -> (int) Math.floor(y));
        plate(path.resolve("swamp.png"), rivers(saved.vectors), ground, h.read, "Quick 42   /   saved terrain replay   /   wet type as rain proxy");
    }

    private static double height(StoredForm f, int node) {
        int x = node % f.header.width, z = node / f.header.width;
        var t = f.tiles[z / StoredForm.TILE * f.header.tilesX + x / StoredForm.TILE];
        if (t == null || t.zFinal == null) return Double.NaN;
        int q = (z % StoredForm.TILE + StoredForm.APRON_LO) * StoredForm.EDGE + x % StoredForm.TILE + StoredForm.APRON_LO;
        int mask = StoredForm.OWNED | StoredForm.LAKE | StoredForm.OCEAN | StoredForm.WALL | StoredForm.OUTSIDE;
        if ((t.flags[q] & mask) != StoredForm.OWNED || t.flags2 != null && (t.flags2[q] & StoredForm.ENTRENCHED) != 0) return Double.NaN;
        return t.zFinal[q] * StoredForm.Z_QUANTUM;
    }

    private static ChannelNetwork rivers(ChannelVectors v) {
        var net = ChannelNetwork.loopGeometry(new ChannelNetwork.Parameters());
        var table = v.table;
        for (int k = 0; k < v.streamCount; k++) {
            var s = new ChannelNetwork.Stream();
            var reach = new ChannelNetwork.Reach();
            net.reaches.add(reach);
            net.streams.add(s);
            s.receivingStream = v.receiving[k];
            s.reaches = new int[] {k};
            int a = v.start[k], n = v.start[k + 1] - a;
            s.nodes = reach.nodes = new int[n];
            ChannelNetwork.setProfile(s, new double[7][n]);
            s.mouthVertex = n - 1;
            if (n < 2) continue;
            for (int i = 0; i < n; i++) {
                s.x[i] = v.x[a + i];
                s.z[i] = v.z[a + i];
                s.width[i] = v.width[a + i];
                s.water[i] = v.water[a + i];
                s.bed[i] = s.water[i] - v.depth[a + i];
                s.param[i] = i;
            }
            if (v.kind != null && v.kind[k] != ChannelVectors.KIND_ACTIVE) continue;
            double[] arc = ChannelNetwork.arc(ChannelNetwork.profile(s));
            byte[] kinds = new byte[n], walls = new byte[n];
            for (int i = 0; i < n; i++) {
                int row = Math.min(table.start[k + 1] - 1, table.start[k] + (int) Math.round(arc[i] / RiverTable.ROW_BLOCKS));
                int kind = table.types.type()[table.types.pieceAt(row)] & 255;
                kinds[i] = (byte) (kind & 127);
                walls[i] = (byte) (kind & RiverTypes.GORGE);
            }
            s.kinds = new RiverKinds(s.param, arc, s.width, kinds, walls, kinds);
        }
        for (var s : net.streams) {
            if (s.receivingStream < 0 || s.mouthVertex < 1) continue;
            var parent = net.streams.get(s.receivingStream);
            for (int i = 0; i < parent.x.length; i++) {
                if (parent.x[i] == s.x[s.mouthVertex] && parent.z[i] == s.z[s.mouthVertex]) s.joinStation = i;
            }
        }
        return net;
    }

    private static void plate(Path file, ChannelNetwork net, CourseBranches.Plain ground, ReadParameters read, String title) throws IOException {
        int count = net.streams.size();
        String result = CourseBranches.lay(net, ground, read, SolveControl.NONE);
        System.out.println(title + " " + result);
        if (net.streams.size() == count) return;
        var arm = net.streams.get(count);
        for (int i = count + 1; i < net.streams.size(); i++) if (net.streams.get(i).length > arm.length) arm = net.streams.get(i);
        int x = (int) Math.round((arm.x[0] + arm.x[arm.mouthVertex]) * 0.5);
        int z = (int) Math.round((arm.z[0] + arm.z[arm.mouthVertex]) * 0.5);
        int extent = 512;
        double scale = (double) SIZE / extent;
        var map = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        int[] north = new int[SIZE];
        for (int j = 0; j < SIZE; j++) {
            int west = 0;
            for (int i = 0; i < SIZE; i++) {
                double u = (x + (i - SIZE / 2) / scale - ground.x()) / ground.step();
                double v = (z + (j - SIZE / 2) / scale - ground.z()) / ground.step();
                int a = (int) Math.floor(u), b = (int) Math.floor(v);
                double h = (1 - (v - b)) * ((1 - (u - a)) * ground.height(a, b) + (u - a) * ground.height(a + 1, b))
                    + (v - b) * ((1 - (u - a)) * ground.height(a, b + 1) + (u - a) * ground.height(a + 1, b + 1));
                int contour = (int) Math.floor(h);
                boolean edge = i > 0 && west != contour || j > 0 && north[i] != contour;
                north[i] = west = contour;
                int tint = (int) Math.clamp((h - arm.water[0]) * 5, -9, 31);
                map.setRGB(i, j, !Double.isFinite(h) ? 0xf1efe5 : edge ? 0x97a885 : 0xc6d9b0 + 0x010001 * tint);
            }
        }
        var image = new BufferedImage(2 * SIZE + 60, SIZE + 160, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(0xf9f8f3));
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        g.setColor(INK);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 26));
        g.drawString(title, 20, 38);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 20));
        g.drawString("Centre  " + x + ", " + z + "     /     512 blocks     /     North up", image.getWidth() - 530, 38);
        for (int panel = 0; panel < 2; panel++) {
            int origin = 20 + (SIZE + 20) * panel;
            g.drawString(panel == 0 ? "Today" : "With a side channel", origin, 77);
            var layer = (Graphics2D) g.create(origin, 90, SIZE, SIZE);
            layer.drawImage(map, 0, 0, null);
            layer.translate(SIZE / 2, SIZE / 2);
            layer.scale(scale, scale);
            layer.translate(-x, -z);
            int limit = panel == 0 ? count : net.streams.size();
            for (int k = 0; k < limit; k++) {
                var s = net.streams.get(k);
                if (s.kinds == null) continue;
                layer.setColor(WATER);
                for (int q = 1; q < s.x.length; q++) band(layer, s, q);
            }
            layer.dispose();
            g.fillRect(origin, SIZE + 120, (int) (scale * 64), 5);
            g.drawString("64 blocks", origin + 118, SIZE + 130);
        }
        g.drawString("Channel geometry only   /   One-block contours", 270, SIZE + 130);
        g.dispose();
        ImageIO.write(image, "png", file.toFile());
    }

    private static void band(Graphics2D g, ChannelNetwork.Stream s, int q) {
        double x = s.x[q - 1], z = s.z[q - 1], dx = s.x[q] - x, dz = s.z[q] - z, len = Math.hypot(dx, dz);
        if (len == 0) return;
        double u = -dz / len, v = dx / len, a = s.width[q - 1] / 2, b = s.width[q] / 2;
        var path = new Path2D.Double();
        path.moveTo(x + a * u, z + a * v);
        path.lineTo(x + dx + b * u, z + dz + b * v);
        path.lineTo(x + dx - b * u, z + dz - b * v);
        path.lineTo(x - a * u, z - a * v);
        path.closePath();
        g.fill(path);
        g.fill(new java.awt.geom.Ellipse2D.Double(x - a, z - a, 2 * a, 2 * a));
    }
}
