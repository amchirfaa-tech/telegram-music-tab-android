// Generates short original instrumental songs for the Music tab demo: FLAC files with title, artist and album tags
// and a generated cover. Everything is synthesized here, so nothing copyrighted is involved.
// Run: java -Djava.awt.headless=true DemoSongs.java <output dir>

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Random;

public class DemoSongs {

    static final int RATE = 44100;

    record Song(String file, String title, String artist, String album, String genre, int seconds, int hue1, int hue2, long seed) {}

    static final Song[] SONGS = {
        new Song("nova_lane-neon_rivers", "Neon Rivers", "Nova Lane", "Night Drive", "synthwave", 42, 285, 330, 11),
        new Song("nova_lane-midnight_drive", "Midnight Drive", "Nova Lane", "Night Drive", "synthwave", 40, 260, 320, 12),
        new Song("nova_lane-city_lights_fade", "City Lights Fade", "Nova Lane", "Night Drive", "synthwave", 38, 300, 345, 13),
        new Song("alicia-golden_hour", "Golden Hour", "Alicia", "Golden Hour", "pop", 40, 28, 340, 21),
        new Song("alicia-sunday_light", "Sunday Light", "Alicia", "Golden Hour", "pop", 36, 40, 10, 22),
        new Song("alicia-paper_hearts", "Paper Hearts", "Alicia", "Paper Hearts", "pop", 38, 350, 205, 23),
        new Song("midnight_atlas-low_tide", "Low Tide", "Midnight Atlas", "Low Tide", "ambient", 44, 210, 178, 31),
        new Song("midnight_atlas-lighthouse", "Lighthouse", "Midnight Atlas", "Low Tide", "ambient", 40, 195, 160, 32),
        new Song("kairo-harmattan", "Harmattan", "Kairo", "Sun Rituals", "afro", 38, 22, 45, 41),
        new Song("kairo-market_day", "Market Day", "Kairo", "Sun Rituals", "afro", 36, 30, 60, 42),
        new Song("bassline_union-floor_theory", "Floor Theory", "Bassline Union", "Floor Theory", "house", 40, 265, 320, 51),
        new Song("velvet_static-static_bloom", "Static Bloom", "Velvet Static", "Signal & Noise", "pop", 36, 200, 165, 61),
    };

    public static void main(String[] args) throws Exception {
        final File dir = new File(args.length > 0 ? args[0] : "songs");
        dir.mkdirs();
        for (Song song : SONGS) {
            final short[][] pcm = render(song);
            final byte[] cover = cover(song);
            final File out = new File(dir, song.file + ".flac");
            writeFlac(out, pcm, song, cover);
            System.out.printf("%s  %.1f s  %d KB%n", out.getName(), pcm[0].length / (double) RATE, out.length() / 1024);
        }
    }

    // ------------------------------------------------------------------ synthesis

    static double midiToHz(double m) {
        return 440 * Math.pow(2, (m - 69) / 12.0);
    }

    static short[][] render(Song s) {
        final Random rnd = new Random(s.seed);
        final int bpm = switch (s.genre) {
            case "house" -> 122;
            case "synthwave" -> 100 + rnd.nextInt(10);
            case "ambient" -> 72;
            case "afro" -> 104 + rnd.nextInt(8);
            default -> 96 + rnd.nextInt(16);
        };
        final int root = 45 + rnd.nextInt(7); // A2..D#3
        final boolean minor = !s.genre.equals("pop") || rnd.nextBoolean();
        final int[] scale = minor ? new int[]{0, 2, 3, 5, 7, 8, 10} : new int[]{0, 2, 4, 5, 7, 9, 11};
        final int[][] progressions = minor
            ? new int[][]{{0, 5, 2, 6}, {0, 3, 4, 0}, {0, 6, 5, 4}, {0, 5, 3, 4}}
            : new int[][]{{0, 4, 5, 3}, {0, 5, 3, 4}, {3, 4, 0, 5}, {0, 3, 4, 4}};
        final int[] prog = progressions[rnd.nextInt(progressions.length)];

        final int total = s.seconds * RATE;
        final double[] left = new double[total];
        final double[] right = new double[total];
        final double beat = 60.0 / bpm;
        final double bar = beat * 4;
        final int bars = (int) Math.ceil(s.seconds / bar);

        // melody: a pentatonic-ish phrase repeated with variation
        final int[] melody = new int[16];
        for (int i = 0; i < melody.length; i++) {
            melody[i] = rnd.nextInt(10) < 7 ? scale[rnd.nextInt(5) % scale.length] + (rnd.nextBoolean() ? 12 : 0) : -1;
        }

        for (int b = 0; b < bars; b++) {
            final int degree = prog[b % prog.length];
            final int chordRoot = root + scale[degree % 7];
            final int third = root + scale[(degree + 2) % 7] + ((degree + 2) >= 7 ? 12 : 0);
            final int fifth = root + scale[(degree + 4) % 7] + ((degree + 4) >= 7 ? 12 : 0);
            final double barStart = b * bar;
            final boolean intro = b < 2;
            final boolean outro = b >= bars - 2;

            // pad: three detuned voices, an octave up
            for (int note : new int[]{chordRoot + 12, third + 12, fifth + 12}) {
                addPad(left, right, barStart, bar, midiToHz(note), s.genre.equals("ambient") ? 0.11 : 0.07, rnd.nextDouble());
            }
            if (intro && !s.genre.equals("ambient")) {
                continue;
            }
            // bass
            final int bassHits = s.genre.equals("house") ? 8 : s.genre.equals("ambient") ? 1 : 4;
            for (int k = 0; k < bassHits; k++) {
                final double t0 = barStart + k * bar / bassHits + (s.genre.equals("house") ? bar / bassHits / 2 : 0);
                addBass(left, right, t0, bar / bassHits * 0.9, midiToHz(chordRoot - 12), s.genre.equals("ambient") ? 0.18 : 0.26);
            }
            // drums
            if (!s.genre.equals("ambient") && !outro) {
                for (int step = 0; step < 16; step++) {
                    final double t0 = barStart + step * beat / 4;
                    final boolean kick = s.genre.equals("house") ? step % 4 == 0 : s.genre.equals("afro") ? (step == 0 || step == 6 || step == 10) : (step == 0 || step == 8 || step == 11);
                    final boolean snare = s.genre.equals("house") ? (step == 4 || step == 12) : s.genre.equals("afro") ? (step == 4 || step == 12 || step == 14) : (step == 4 || step == 12);
                    final boolean hat = s.genre.equals("afro") ? step % 2 == 1 || step == 3 : step % 2 == 0;
                    if (kick) addKick(left, right, t0, 0.55);
                    if (snare) addNoise(left, right, t0, 0.16, 0.20, 1200, rnd);
                    if (hat) addNoise(left, right, t0, 0.04, step % 4 == 2 ? 0.07 : 0.045, 7000, rnd);
                }
            }
            // melody
            if (b >= 2 && !outro) {
                for (int step = 0; step < 8; step++) {
                    final int m = melody[(b % 2) * 8 + step];
                    if (m < 0) continue;
                    final double t0 = barStart + step * beat / 2;
                    addLead(left, right, t0, beat / 2 * 0.85, midiToHz(root + 12 + m), s.genre.equals("ambient") ? 0.06 : 0.09, step % 2 == 0 ? -0.3 : 0.3);
                }
            }
        }

        // fades and normalization
        final int fade = RATE * 2;
        double peak = 1e-9;
        for (int i = 0; i < total; i++) {
            double g = 1;
            if (i < fade / 2) g = i / (double) (fade / 2);
            if (i > total - fade) g = (total - i) / (double) fade;
            left[i] *= g;
            right[i] *= g;
            peak = Math.max(peak, Math.max(Math.abs(left[i]), Math.abs(right[i])));
        }
        final double norm = 0.89 / peak;
        final short[][] out = new short[2][total];
        for (int i = 0; i < total; i++) {
            out[0][i] = (short) Math.round(Math.tanh(left[i] * norm) * 32000);
            out[1][i] = (short) Math.round(Math.tanh(right[i] * norm) * 32000);
        }
        return out;
    }

    static void addPad(double[] l, double[] r, double start, double length, double hz, double amp, double phase) {
        final int a = (int) (start * RATE);
        final int n = (int) (length * RATE);
        for (int i = 0; i < n && a + i < l.length; i++) {
            final double t = i / (double) RATE;
            final double env = Math.min(1, t / 0.35) * Math.min(1, (length - t) / 0.4);
            double v = 0;
            for (int d = -1; d <= 1; d++) {
                final double f = hz * (1 + d * 0.004);
                final double x = (t * f + phase + d * 0.13) % 1.0;
                v += (2 * x - 1) * 0.5 + Math.sin(2 * Math.PI * f * t) * 0.6; // soft saw plus sine
            }
            v *= amp * env / 3;
            l[a + i] += v * 0.9;
            r[a + i] += v * 1.1;
        }
    }

    static void addBass(double[] l, double[] r, double start, double length, double hz, double amp) {
        final int a = (int) (start * RATE);
        final int n = (int) (length * RATE);
        for (int i = 0; i < n && a + i < l.length; i++) {
            final double t = i / (double) RATE;
            final double env = Math.min(1, t / 0.01) * Math.exp(-t * 2.2);
            final double v = (Math.sin(2 * Math.PI * hz * t) + 0.3 * Math.sin(4 * Math.PI * hz * t)) * amp * env;
            l[a + i] += v;
            r[a + i] += v;
        }
    }

    static void addKick(double[] l, double[] r, double start, double amp) {
        final int a = (int) (start * RATE);
        double phase = 0;
        for (int i = 0; i < RATE * 0.35 && a + i < l.length; i++) {
            final double t = i / (double) RATE;
            final double f = 45 + 110 * Math.exp(-t * 28);
            phase += 2 * Math.PI * f / RATE;
            final double v = Math.sin(phase) * Math.exp(-t * 9) * amp;
            l[a + i] += v;
            r[a + i] += v;
        }
    }

    static void addNoise(double[] l, double[] r, double start, double length, double amp, double brightness, Random rnd) {
        final int a = (int) (start * RATE);
        double prev = 0;
        final double k = Math.min(0.99, brightness / RATE * 2 * Math.PI);
        for (int i = 0; i < length * RATE && a + i < l.length; i++) {
            final double t = i / (double) RATE;
            final double white = rnd.nextDouble() * 2 - 1;
            final double hp = white - prev; // crude high-pass
            prev += k * (white - prev);
            final double v = (brightness > 3000 ? hp : white * 0.6 + hp * 0.4) * Math.exp(-t / length * 4) * amp;
            l[a + i] += v * 0.95;
            r[a + i] += v * 1.05;
        }
    }

    static void addLead(double[] l, double[] r, double start, double length, double hz, double amp, double pan) {
        final int a = (int) (start * RATE);
        final int n = (int) (length * RATE);
        for (int i = 0; i < n && a + i < l.length; i++) {
            final double t = i / (double) RATE;
            final double env = Math.min(1, t / 0.012) * Math.exp(-t * 3.5);
            final double vib = 1 + 0.003 * Math.sin(2 * Math.PI * 5.5 * t);
            final double x = Math.sin(2 * Math.PI * hz * vib * t);
            final double v = (x + 0.25 * Math.signum(x) * Math.abs(x)) * amp * env;
            l[a + i] += v * (1 - pan);
            r[a + i] += v * (1 + pan);
        }
    }

    // ------------------------------------------------------------------ cover

    static Color hsl(float h, float s, float l) {
        final float c = (1 - Math.abs(2 * l - 1)) * s;
        final float hp = ((h % 360) + 360) % 360 / 60f;
        final float x = c * (1 - Math.abs(hp % 2 - 1));
        float r = 0, g = 0, b = 0;
        if (hp < 1) { r = c; g = x; } else if (hp < 2) { r = x; g = c; } else if (hp < 3) { g = c; b = x; }
        else if (hp < 4) { g = x; b = c; } else if (hp < 5) { r = x; b = c; } else { r = c; b = x; }
        final float m = l - c / 2;
        return new Color(clamp(r + m), clamp(g + m), clamp(b + m));
    }

    static float clamp(float v) {
        return Math.max(0, Math.min(1, v));
    }

    static byte[] cover(Song s) throws Exception {
        final int size = 512;
        final BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        final Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setPaint(new GradientPaint(0, 0, hsl(s.hue1, 0.62f, 0.55f), size, size, hsl(s.hue2, 0.66f, 0.38f)));
        g.fillRect(0, 0, size, size);
        final Random rnd = new Random(s.seed * 7);
        for (int i = 0; i < 6; i++) {
            final int r = 80 + rnd.nextInt(180);
            g.setColor(new Color(255, 255, 255, 18 + rnd.nextInt(30)));
            g.fillOval(rnd.nextInt(size) - r / 2, rnd.nextInt(size) - r / 2, r, r);
        }
        g.setStroke(new BasicStroke(6f));
        g.setColor(new Color(255, 255, 255, 120));
        for (int i = 0; i < 5; i++) {
            final int y = 330 + i * 26;
            g.drawLine(48, y, 48 + 60 + rnd.nextInt(360), y);
        }
        g.setColor(Color.WHITE);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 46));
        g.drawString(s.album, 48, 110);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 30));
        g.drawString(s.artist, 50, 156);
        g.dispose();
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ FLAC (verbatim subframes)

    static final class Bits {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        long acc;
        int n;

        void put(long value, int bits) {
            for (int i = bits - 1; i >= 0; i--) {
                acc = (acc << 1) | ((value >> i) & 1);
                if (++n == 8) {
                    out.write((int) acc);
                    acc = 0;
                    n = 0;
                }
            }
        }

        byte[] bytes() {
            return out.toByteArray();
        }
    }

    static int crc8(byte[] data, int len) {
        int crc = 0;
        for (int i = 0; i < len; i++) {
            crc ^= data[i] & 0xFF;
            for (int k = 0; k < 8; k++) {
                crc = (crc & 0x80) != 0 ? ((crc << 1) ^ 0x07) & 0xFF : (crc << 1) & 0xFF;
            }
        }
        return crc;
    }

    static int crc16(byte[] data, int len) {
        int crc = 0;
        for (int i = 0; i < len; i++) {
            crc ^= (data[i] & 0xFF) << 8;
            for (int k = 0; k < 8; k++) {
                crc = (crc & 0x8000) != 0 ? ((crc << 1) ^ 0x8005) & 0xFFFF : (crc << 1) & 0xFFFF;
            }
        }
        return crc;
    }

    static void le32(ByteArrayOutputStream o, int v) {
        o.write(v & 0xFF);
        o.write((v >> 8) & 0xFF);
        o.write((v >> 16) & 0xFF);
        o.write((v >> 24) & 0xFF);
    }

    static void be32(ByteArrayOutputStream o, int v) {
        o.write((v >> 24) & 0xFF);
        o.write((v >> 16) & 0xFF);
        o.write((v >> 8) & 0xFF);
        o.write(v & 0xFF);
    }

    static void blockHeader(ByteArrayOutputStream o, boolean last, int type, int length) {
        o.write((last ? 0x80 : 0) | type);
        o.write((length >> 16) & 0xFF);
        o.write((length >> 8) & 0xFF);
        o.write(length & 0xFF);
    }

    static void writeFlac(File file, short[][] pcm, Song s, byte[] jpeg) throws Exception {
        final int samples = pcm[0].length;
        final int block = 4096;
        final ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write("fLaC".getBytes(StandardCharsets.US_ASCII));

        // STREAMINFO
        final Bits si = new Bits();
        si.put(block, 16);
        si.put(block, 16);
        si.put(0, 24);
        si.put(0, 24);
        si.put(RATE, 20);
        si.put(1, 3); // 2 channels
        si.put(15, 5); // 16 bits
        si.put(samples, 36);
        for (int i = 0; i < 16; i++) si.put(0, 8); // MD5 unknown
        blockHeader(o, false, 0, 34);
        o.write(si.bytes());

        // VORBIS_COMMENT
        final ByteArrayOutputStream vc = new ByteArrayOutputStream();
        final byte[] vendor = "music-tab-demo".getBytes(StandardCharsets.UTF_8);
        le32(vc, vendor.length);
        vc.write(vendor);
        final String[] comments = {"TITLE=" + s.title, "ARTIST=" + s.artist, "ALBUM=" + s.album, "GENRE=" + s.genre, "DATE=2026", "COMMENT=Generated for the Music tab demo"};
        le32(vc, comments.length);
        for (String c : comments) {
            final byte[] b = c.getBytes(StandardCharsets.UTF_8);
            le32(vc, b.length);
            vc.write(b);
        }
        blockHeader(o, false, 4, vc.size());
        o.write(vc.toByteArray());

        // PICTURE (front cover)
        final ByteArrayOutputStream pic = new ByteArrayOutputStream();
        be32(pic, 3);
        final byte[] mime = "image/jpeg".getBytes(StandardCharsets.US_ASCII);
        be32(pic, mime.length);
        pic.write(mime);
        be32(pic, 0);
        be32(pic, 512);
        be32(pic, 512);
        be32(pic, 24);
        be32(pic, 0);
        be32(pic, jpeg.length);
        pic.write(jpeg);
        blockHeader(o, true, 6, pic.size());
        o.write(pic.toByteArray());

        // frames
        int frame = 0;
        for (int offset = 0; offset < samples; offset += block, frame++) {
            final int n = Math.min(block, samples - offset);
            final Bits h = new Bits();
            h.put(0xFFF8, 16); // sync, reserved, fixed block size
            h.put(n == block ? 0b1100 : 0b0111, 4);
            h.put(0b1001, 4); // 44.1 kHz
            h.put(0b0001, 4); // left, right
            h.put(0b100, 3); // 16 bits
            h.put(0, 1);
            // frame number, UTF-8 coded
            if (frame < 0x80) {
                h.put(frame, 8);
            } else if (frame < 0x800) {
                h.put(0xC0 | (frame >> 6), 8);
                h.put(0x80 | (frame & 0x3F), 8);
            } else {
                h.put(0xE0 | (frame >> 12), 8);
                h.put(0x80 | ((frame >> 6) & 0x3F), 8);
                h.put(0x80 | (frame & 0x3F), 8);
            }
            if (n != block) {
                h.put(n - 1, 16);
            }
            final byte[] header = h.bytes();
            final ByteArrayOutputStream f = new ByteArrayOutputStream();
            f.write(header);
            f.write(crc8(header, header.length));
            for (int ch = 0; ch < 2; ch++) {
                f.write(0x02); // verbatim subframe, no wasted bits
                for (int i = 0; i < n; i++) {
                    final short v = pcm[ch][offset + i];
                    f.write((v >> 8) & 0xFF);
                    f.write(v & 0xFF);
                }
            }
            final byte[] body = f.toByteArray();
            final int crc = crc16(body, body.length);
            o.write(body);
            o.write((crc >> 8) & 0xFF);
            o.write(crc & 0xFF);
        }
        try (FileOutputStream out = new FileOutputStream(file)) {
            o.writeTo(out);
        }
    }
}
