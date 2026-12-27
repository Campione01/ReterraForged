package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Line2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;

import javax.imageio.ImageIO;

import static raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseLine.*;

/** One block per pixel. The two panels of each width use the same ground and the same river. */
public final class CourseBendsPicture {
    private static final int LENGTH = 6000, PAD = 90;
    private static final Color INK = new Color(0x193942), WATER = new Color(0x11618b);
    private static final Color POOL = new Color(0x2b9498), MARSH = new Color(0x6d915d);

    private CourseBendsPicture() {}

    public static void main(String[] args) throws IOException {
        int[] widths = {6, 16, 40};
        int height = 70;
        for (int width : widths) height += 4 * radius(width) + 12;
        var image = new BufferedImage(LENGTH + 2 * PAD, height, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(INK);
        g.fillRect(0, 0, image.getWidth(), height);
        int top = 4;
        for (int width : widths) {
            var valley = new CourseValley(LENGTH, width, 1, 1.5);
            var before = valley.draw(1, false)[0];
            var after = valley.draw(1, true)[0];
            var pools = valley.channels(after);
            for (var line : new Drawn[] {before, after}) {
                int radius = radius(width), middle = top + radius;
                for (int z = -radius; z < radius; z++) {
                    double t = Math.abs(z) / (double) radius;
                    int shade = (int) (37 * t * t);
                    g.setColor(new Color(228 - shade, 229 - shade, 192 - shade));
                    g.fillRect(PAD, middle + z, LENGTH + 1, 1);
                }
                number(g, width, 20, middle - 12);
                if (line == after) for (var pool : pools) {
                    draw(g, middle, pool.x, pool.z, pool.width, pool.kind == Planform.OXBOW ? POOL : MARSH);
                }
                draw(g, middle, line.rows()[X], line.rows()[Z], line.rows()[WIDTH], WATER);
                top += 2 * radius + 2;
            }
            System.out.println("RTF_BENDS_PICTURE W" + width + " loops=" + after.trace().cuts().size()
                + " reaches=" + pools.size() + after.trace().log().summary());
            top += 8;
        }
        g.setColor(Color.WHITE);
        g.fillRect(PAD, top + 23, 100, 4);
        for (int x = 0; x <= 100; x += 25) g.fillRect(PAD + x, top + 16, 2, 11);
        number(g, 100, PAD + 120, top + 10);
        g.dispose();
        ImageIO.write(image, "png", new File(args[0]));
    }

    private static int radius(int width) { return 10 * width + 20; }

    private static void draw(Graphics2D g, int middle, double[] x, double[] z, double[] width, Color colour) {
        g.setColor(colour);
        for (int q = 1; q < x.length; q++) {
            float span = (float) Math.max(1.5, 0.5 * (width[q] + width[q - 1]));
            g.setStroke(new BasicStroke(span, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(new Line2D.Double(PAD + x[q - 1], middle + z[q - 1], PAD + x[q], middle + z[q]));
        }
    }

    private static void number(Graphics2D g, int value, int x, int y) {
        int[] bars = {0x3f, 0x06, 0x5b, 0x4f, 0x66, 0x6d, 0x7d, 0x07, 0x7f, 0x6f};
        int[] dx = {0, 12, 12, 0, 0, 0, 0}, dy = {0, 0, 12, 24, 12, 0, 12};
        g.setColor(Color.WHITE);
        for (char digit : Integer.toString(value).toCharArray()) {
            for (int i = 0; i < 7; i++) {
                if ((bars[digit - '0'] & (1 << i)) == 0) continue;
                boolean horizontal = i % 3 == 0;
                g.fillRect(x + dx[i], y + dy[i], horizontal ? 15 : 3, horizontal ? 3 : 15);
            }
            x += 21;
        }
    }
}
