import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import javax.imageio.ImageIO;

public class Icons {
    record Fold(double alpha, double... points) {}

    static final List<Fold> PIGEON = List.of(
        new Fold(.5, 4, 35, 17, 25, 24, 33),
        new Fold(.75, 13, 6, 31, 21, 17, 25),
        new Fold(1, 17, 25, 36, 19.5, 28, 41),
        new Fold(.75, 31, 21, 35, 11, 39.5, 18.5),
        new Fold(1, 35, 11, 44, 17, 39.5, 18.5));
    static final Color PAPER = new Color(0xFFF8F4), TOP = new Color(0xD9480F), BOTTOM = new Color(0xA8320A);

    static Path2D shape(Fold f) {
        var p = new Path2D.Double();
        p.moveTo(f.points[0], f.points[1]);
        for (int i = 2; i < f.points.length; i += 2) p.lineTo(f.points[i], f.points[i + 1]);
        p.closePath();
        return p;
    }

    static BufferedImage tile(int size) {
        var image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.scale(size / 1024.0, size / 1024.0);
        g.setPaint(new GradientPaint(0, 100, TOP, 0, 924, BOTTOM));
        g.fill(new RoundRectangle2D.Double(100, 100, 824, 824, 370, 370));
        g.translate(100, 100);
        pigeon(g, 824);
        g.dispose();
        return image;
    }

    static BufferedImage square(int size) {
        var image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setPaint(new GradientPaint(0, 0, TOP, 0, size, BOTTOM));
        g.fillRect(0, 0, size, size);
        pigeon(g, size);
        g.dispose();
        return image;
    }

    static void pigeon(Graphics2D g, double size) {
        g.translate(size / 2, size / 2);
        g.scale(size / 48.0 * .84, size / 48.0 * .84);
        g.translate(-24, -24);
        for (var f : PIGEON) {
            g.setColor(new Color(PAPER.getRed(), PAPER.getGreen(), PAPER.getBlue(), (int) Math.round(f.alpha * 255)));
            g.fill(shape(f));
        }
    }

    static String number(double d) {
        return String.format(Locale.ROOT, "%.2f", d).replaceAll("\\.?0+$", "");
    }

    static String vector(int size, double scale, String color, boolean solid) {
        var s = new StringBuilder("<!-- Made by scripts/Icons.java. -->\n<vector xmlns:android=\"http://schemas.android.com/apk/res/android\" android:width=\"%1$ddp\" android:height=\"%1$ddp\" android:viewportWidth=\"%1$d\" android:viewportHeight=\"%1$d\">\n".formatted(size));
        for (var f : PIGEON) {
            var d = new StringBuilder();
            for (int i = 0; i < f.points.length; i++) {
                d.append(i % 2 == 1 ? "," : i == 0 ? "M" : " L").append(number((f.points[i] - (i % 2 == 0 ? 24 : 23.5)) * scale + size / 2.0));
            }
            var alpha = solid || f.alpha == 1 ? "" : " android:fillAlpha=\"" + number(f.alpha) + "\"";
            s.append("    <path android:fillColor=\"%s\"%s android:pathData=\"%sZ\" />\n".formatted(color, alpha, d));
        }
        return s + "</vector>\n";
    }

    public static void main(String[] args) throws Exception {
        var set = Files.createTempDirectory("relay").resolve("relay.iconset");
        Files.createDirectory(set);
        for (int n : new int[] {16, 32, 128, 256, 512}) {
            ImageIO.write(tile(n), "png", set.resolve("icon_" + n + "x" + n + ".png").toFile());
            ImageIO.write(tile(n * 2), "png", set.resolve("icon_" + n + "x" + n + "@2x.png").toFile());
        }
        var made = new ProcessBuilder("iconutil", "-c", "icns", "-o", "apps/relay/desktop/icons/relay.icns", set.toString()).inheritIO().start().waitFor();
        if (made != 0) throw new IllegalStateException("iconutil failed");
        try (var files = Files.walk(set.getParent())) {
            for (var f : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(f);
        }
        ImageIO.write(tile(512), "png", Path.of("apps/relay/desktop/src/main/composeResources/drawable/icon.png").toFile());
        ImageIO.write(tile(256), "png", Path.of("docs/images/icon.png").toFile());
        ImageIO.write(square(1024), "png", Path.of("apps/relay/ios/Relay/Assets.xcassets/AppIcon.appiconset/icon.png").toFile());

        var res = Path.of("apps/relay/android/src/main/res/drawable");
        Files.writeString(res.resolve("ic_launcher_foreground.xml"), vector(108, 72 / 48.0 * .74, "#FFF8F4", false));
        Files.writeString(res.resolve("ic_launcher_monochrome.xml"), vector(108, 72 / 48.0 * .74, "#FFFFFF", false));
        Files.writeString(res.resolve("ic_notify.xml"), vector(24, 22 / 40.0, "#FFFFFF", true));
        Files.writeString(Path.of("apps/relay/desktop/src/main/composeResources/drawable/tray.xml"), vector(24, 22 / 40.0, "#FFFFFF", true));
        Files.writeString(res.resolve("ic_launcher_background.xml"), """
            <!-- Made by scripts/Icons.java. -->
            <shape xmlns:android="http://schemas.android.com/apk/res/android">
                <gradient android:angle="270" android:startColor="#%06X" android:endColor="#%06X" />
            </shape>
            """.formatted(TOP.getRGB() & 0xFFFFFF, BOTTOM.getRGB() & 0xFFFFFF));
    }
}
