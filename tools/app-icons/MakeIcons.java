import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Makes the app's icons from the logo pictures (1254 px, a rounded square on a darker page). Run when a logo is
 * added or changed, not by the build: java MakeIcons.java <folder with the pictures as PNG> <app/src/main/res>
 *
 * Each logo: the page and the square's bright edge are cut away, the square's two-tone background is carried on
 * over the whole of Android's 108 dp layer, and the drawing is kept inside the safe circle (33 dp around the middle).
 */
public class MakeIcons {
    /** name; the square's left, top, right, bottom, corner; x + y on the line between light and dark, above and below the badge (two pieces, both at 45 degrees); how far the drawing reaches from the middle; whether its tones are even, not shaded. */
    record Logo(String name, String file, double l, double t, double r, double b, double corner, double above, double below, double reach, boolean even) {}

    static final Logo PURPLE = new Logo("purple", "icon-1", 98, 93, 1156, 1155, 245, 1143, 1060, 510, false);
    static final Logo[] LOGOS = {
        PURPLE,
        new Logo("pink", "icon-3-pink", 82, 85, 1171, 1170, 245, 1141, 1066, 520, false),
        new Logo("teal", "icon-4-teal", 99, 88, 1155, 1146, 290, 1170, 1042, 505, false),
        new Logo("green", "icon-2-green-cream", 67, 68, 1186, 1178, 240, 1166, 1068, 540, true),
    };
    static final String[] DENSITY = {"mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"};
    static final double[] SCALE = {1, 1.5, 2, 3, 4};

    public static void main(String[] a) throws Exception {
        File in = new File(a[0]), res = new File(a[1]);
        for (Logo g : LOGOS) save(g, g.name, layer(g, ImageIO.read(new File(in, g.file + ".png")), false), res);
        save(PURPLE, "yellow", layer(PURPLE, ImageIO.read(new File(in, PURPLE.file + ".png")), true), res);
        oneColour(ImageIO.read(new File(in, "mono.png")), res);
    }

    /** Picture pixels per dp. */
    static double perDp(Logo g) { return Math.max((g.r - g.l) / 68.4, g.reach / 33); }

    static double[][] layer(Logo g, BufferedImage im, boolean lemon) {
        int w = im.getWidth();
        double[][] light = fit(g, im, true), dark = fit(g, im, false);
        int size = (int) Math.round(108 * perDp(g));
        double ox = (g.l + g.r) / 2 - size / 2.0, oy = (g.t + g.b) / 2 - size / 2.0;
        double[][] out = new double[3][size * size];
        for (int j = 0; j < size; j++) for (int i = 0; i < size; i++) {
            int x = (int) Math.floor(i + ox), y = (int) Math.floor(j + oy);
            double[] bg = background(g, light, dark, x, y);
            double d = outside(g, x, y);
            double[] c = bg;
            if (lemon) c = d < -18 ? mix(Lemon.at(g, im, light, dark, x, y), Lemon.background(g, x, y), smooth(-45, -18, d)) : Lemon.background(g, x, y);
            else if (d < -18 && x >= 0 && y >= 0 && x < w && y < w) c = mix(rgb(im, x, y), bg, smooth(-45, -18, d));
            for (int k = 0; k < 3; k++) out[k][j * size + i] = c[k];
        }
        return out;
    }

    /** Where the point is from the square's edge: below 0 inside. */
    static double outside(Logo g, double x, double y) {
        double cx = (g.l + g.r) / 2, cy = (g.t + g.b) / 2;
        double qx = Math.abs(x - cx) - (g.r - g.l) / 2 + g.corner, qy = Math.abs(y - cy) - (g.b - g.t) / 2 + g.corner;
        return Math.hypot(Math.max(qx, 0), Math.max(qy, 0)) + Math.min(Math.max(qx, qy), 0) - g.corner;
    }

    /** How far on the dark side of the line between the two tones. */
    static double side(Logo g, double x, double y) {
        return (x + y - (x > y ? g.above : g.below)) / Math.sqrt(2);
    }

    static double[] terms(double x, double y) {
        double u = Math.max(-1, Math.min(1, (x - 627) / 580)), v = Math.max(-1, Math.min(1, (y - 627) / 580));
        return new double[]{1, u, v, u * u, u * v, v * v};
    }

    /** The background of one half as a smooth curve, from the bare strip along the square's edge. */
    static double[][] fit(Logo g, BufferedImage im, boolean light) {
        double[][] m = new double[6][9];
        for (int y = (int) g.t; y < g.b; y += 2) for (int x = (int) g.l; x < g.r; x += 2) {
            double d = outside(g, x, y), s = side(g, x, y);
            if (d > -20 || d < -50 || (light ? s > -8 : s < 8)) continue;
            double[] t = terms(x, y), c = rgb(im, x, y);
            for (int i = 0; i < 6; i++) {
                for (int j = 0; j < 6; j++) m[i][j] += t[i] * t[j];
                for (int k = 0; k < 3; k++) m[i][6 + k] += t[i] * c[k];
            }
        }
        for (int i = 1; i < 6; i++) m[i][i] += (g.even ? 1e6 : 1e-3) * m[0][0];
        for (int i = 0; i < 6; i++) {
            double p = m[i][i];
            for (int j = 0; j < 9; j++) m[i][j] /= p;
            for (int r = 0; r < 6; r++) if (r != i) {
                double f = m[r][i];
                for (int j = 0; j < 9; j++) m[r][j] -= f * m[i][j];
            }
        }
        double[][] coef = new double[3][6];
        for (int k = 0; k < 3; k++) for (int i = 0; i < 6; i++) coef[k][i] = m[i][6 + k];
        return coef;
    }

    static double[] background(Logo g, double[][] light, double[][] dark, double x, double y) {
        double[] t = terms(x, y), a = new double[3], b = new double[3];
        for (int k = 0; k < 3; k++) for (int i = 0; i < 6; i++) { a[k] += light[k][i] * t[i]; b[k] += dark[k][i] * t[i]; }
        return mix(a, b, smooth(-1.2, 1.2, side(g, x, y)));
    }

    /** The purple picture in the mock's Lemon colours: bright yellow, dark badge and pen. */
    static class Lemon {
        static final double CX = 471, CY = 488.5, RX = 253.5, RY = 250;
        static final double[] PAGE = hex(0xffffff), LINE = hex(0xffe98c), PEN = hex(0x2a2208), TILDE = hex(0xffd60a);

        static double[] background(Logo g, double x, double y) {
            double[] a = mix(hex(0xffe34d), hex(0xffd60a), clamp((x * 250 + y * 780 - 131100) / 671000));
            double[] b = mix(hex(0xf6c700), hex(0xecbb00), clamp((x * 450 + y * 650 - 640000) / 625000));
            return mix(a, b, smooth(-1.2, 1.2, side(g, x, y)));
        }

        static double[] at(Logo g, BufferedImage im, double[][] light, double[][] dark, int x, int y) {
            double q = Math.hypot((x - CX) / RX, (y - CY) / RY), edge = (q - 1) * RX;
            double[] out = edge < -3 ? null : around(g, im, light, dark, x, y, edge);
            double[] in = edge > 3 ? null : badge(im, x, y, q);
            return in == null ? out : out == null ? in : mix(in, out, smooth(-1.3, 1.3, edge));
        }

        static double[] badge(BufferedImage im, double x, double y, double q) {
            if (q > 0.97) { x = CX + (x - CX) * 0.97 / q; y = CY + (y - CY) * 0.97 / q; }
            // The line between the badge's tones, measured like the square's.
            double s = (x + y - 962) / Math.sqrt(2);
            double[] base = mix(mix(hex(0x55471a), hex(0x43370f), clamp((x + y - 540) / 420)), mix(hex(0x2a2208), hex(0x1f1804), clamp((x + y - 960) / 460)), smooth(-1.2, 1.2, s));
            double green = rgb(im, (int) x, (int) y)[1];
            boolean mark = x > 335 && x < 627 && y > 440 && y < 545;
            return mark ? mix(base, TILDE, clamp((green - 90) / 160)) : base;
        }

        static double[] around(Logo g, BufferedImage im, double[][] light, double[][] dark, int x, int y, double edge) {
            // Right at the badge's edge the picture is half badge: read it a little further out.
            int px = x, py = y;
            if (edge < 4) { double f = (RX + 4) / (RX + edge); px = (int) Math.round(CX + (x - CX) * f); py = (int) Math.round(CY + (y - CY) * f); }
            double[] p = rgb(im, px, py), m = MakeIcons.background(g, light, dark, px, py);
            double qx = Math.abs(px - 663) - 260, qy = Math.abs(py - 716.5) - 220;
            boolean page = Math.hypot(Math.max(qx, 0), Math.max(qy, 0)) + Math.min(Math.max(qx, qy), 0) < 77;
            double pen = side2(px, py), along = along(px, py);
            double half = along > 410 ? Math.hypot(pen, along - 410) : Math.abs(pen);
            if (half < Math.min(47, 12 + along / 2) && along > -8) return mix(PEN, PAGE, clamp((p[1] - 20) / 215));
            if (page) {
                // A line (green 176 in the picture) or bare paper, also where the badge's shadow lies on them.
                boolean line = line(px, py);
                double white = line ? clamp((p[1] - 178) / 72) : 1;
                double shade = line ? 1 : 1 - (1 - clamp(p[1] / 251)) * 0.8;
                double[] c = mix(LINE, PAGE, white);
                return new double[]{c[0] * shade, c[1] * shade, c[2] * shade};
            }
            double white = clamp((p[1] - 75) / 165);
            if (!(px > 316 && px < 1104 && py > 410 && py < 1022)) white = 0;
            double was = m[0] + m[1] + m[2], now = p[0] + p[1] + p[2];
            double shade = white > 0 ? 1 : 1 - (1 - Math.min(1, now / was)) * 0.55;
            double[] b = background(g, x, y);
            return mix(new double[]{b[0] * shade, b[1] * Math.pow(shade, 1.15), b[2] * Math.pow(shade, 1.3)}, PAGE, white);
        }

        static boolean line(double x, double y) {
            return y > 511 && y < 575 && x < 923 || y > 630 && y < 697 && x < 910 || y > 761 && y < 826 && x > 407 && x < 838 || y > 868 && y < 933 && x > 407 && x < 778;
        }

        // Across and along the pen, from its tip.
        static final double A = Math.toRadians(-57);
        static double side2(double x, double y) { return -(x - 815) * Math.sin(A) + (y - 988) * Math.cos(A); }
        static double along(double x, double y) { return (x - 815) * Math.cos(A) + (y - 988) * Math.sin(A); }
    }

    static void save(Logo g, String name, double[][] big, File res) throws Exception {
        int n = (int) Math.sqrt(big[0].length);
        for (int i = 0; i < DENSITY.length; i++) {
            int size = (int) Math.round(108 * SCALE[i]);
            write(shrink(big, n, 0, 0, n, size, null), new File(res, "mipmap-" + DENSITY[i] + "/ic_launcher_" + name + "_layer.png"));
        }
        // The logo inside the app: what a phone shows of the icon (the middle 72 dp), with corners of 23%.
        double from = n * 18 / 108.0, width = n * 72 / 108.0;
        write(shrink(big, n, from, from, width, 600, 0.23), new File(res, "drawable-xxxhdpi/logo_" + name + ".png"));
    }

    static BufferedImage shrink(double[][] big, int n, double x0, double y0, double width, int size, Double corner) {
        BufferedImage o = new BufferedImage(size, size, corner == null ? BufferedImage.TYPE_INT_RGB : BufferedImage.TYPE_INT_ARGB);
        double f = width / size;
        for (int j = 0; j < size; j++) for (int i = 0; i < size; i++) {
            double xa = x0 + i * f, ya = y0 + j * f, sum = 0;
            double[] c = new double[3];
            for (int y = (int) ya; y < ya + f && y < n; y++) for (int x = (int) xa; x < xa + f && x < n; x++) {
                double w = (Math.min(x + 1, xa + f) - Math.max(x, xa)) * (Math.min(y + 1, ya + f) - Math.max(y, ya));
                if (w <= 0) continue;
                sum += w;
                for (int k = 0; k < 3; k++) c[k] += w * big[k][y * n + x];
            }
            int alpha = 255;
            if (corner != null) {
                double r = corner * size, h = size / 2.0, qx = Math.abs(i + .5 - h) - h + r, qy = Math.abs(j + .5 - h) - h + r;
                double d = Math.hypot(Math.max(qx, 0), Math.max(qy, 0)) + Math.min(Math.max(qx, qy), 0) - r;
                alpha = (int) Math.round(255 * clamp(0.5 - d));
            }
            int v = alpha;
            for (int k = 0; k < 3; k++) v = v << 8 | (int) Math.round(Math.max(0, Math.min(255, c[k] / sum)));
            o.setRGB(i, j, v);
        }
        return o;
    }

    /** The one-colour drawing (432 px, 108 dp): the themed icon's layer, and cut close for the notification bar (24 dp). */
    static void oneColour(BufferedImage m, File res) throws Exception {
        int l = 999, t = 999, r = 0, b = 0;
        for (int y = 0; y < 432; y++) for (int x = 0; x < 432; x++) if ((m.getRGB(x, y) >>> 24) > 60) { l = Math.min(l, x); r = Math.max(r, x + 1); t = Math.min(t, y); b = Math.max(b, y + 1); }
        double side = Math.max(r - l, b - t) * 24 / 22.0;
        for (int i = 0; i < DENSITY.length; i++) {
            write(alpha(m, 0, 0, 432, (int) Math.round(108 * SCALE[i])), new File(res, "mipmap-" + DENSITY[i] + "/ic_launcher_one_colour.png"));
            write(alpha(m, (l + r - side) / 2, (t + b - side) / 2, side, (int) Math.round(24 * SCALE[i])), new File(res, "drawable-" + DENSITY[i] + "/ic_notification.png"));
        }
    }

    static BufferedImage alpha(BufferedImage m, double x0, double y0, double width, int size) {
        BufferedImage o = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        double f = width / size;
        int steps = 8;
        for (int j = 0; j < size; j++) for (int i = 0; i < size; i++) {
            double s = 0;
            for (int v = 0; v < steps; v++) for (int u = 0; u < steps; u++) {
                int x = (int) Math.floor(x0 + (i + (u + .5) / steps) * f), y = (int) Math.floor(y0 + (j + (v + .5) / steps) * f);
                if (x >= 0 && y >= 0 && x < 432 && y < 432) s += m.getRGB(x, y) >>> 24;
            }
            o.setRGB(i, j, (int) Math.round(s / steps / steps) << 24 | 0xffffff);
        }
        return o;
    }

    static void write(BufferedImage o, File f) throws Exception {
        f.getParentFile().mkdirs();
        ImageIO.write(o, "png", f);
    }

    static double[] rgb(BufferedImage im, int x, int y) { return hex(im.getRGB(x, y)); }
    static double[] hex(int p) { return new double[]{p >> 16 & 255, p >> 8 & 255, p & 255}; }
    static double clamp(double v) { return Math.max(0, Math.min(1, v)); }
    static double smooth(double a, double b, double v) { double t = clamp((v - a) / (b - a)); return t * t * (3 - 2 * t); }
    static double[] mix(double[] a, double[] b, double t) { return new double[]{a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t}; }
}
