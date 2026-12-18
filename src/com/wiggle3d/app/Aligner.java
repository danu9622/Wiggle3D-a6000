package com.wiggle3d.app;

/**
 * Lines up wiggle frames on the subject in the middle of the picture.
 * Pure Java (no Android classes) so it runs on the camera and on a PC for testing.
 *
 * Frames are RGB555 shorts (5 bits per channel), all the same size, to keep
 * memory low on the camera. No full-size copies are made here.
 */
public class Aligner {
    /** Size of the subject box, as a fraction of the frame. */
    public static final float BOX_W = 0.30f;
    public static final float BOX_H = 0.30f;

    /** How far the subject may move between frames. */
    private static final float MAX_SHIFT_X = 0.22f;
    private static final float MAX_SHIFT_Y = 0.08f;

    /** Target width of the coarse search image. */
    private static final int COARSE_W = 200;

    /** RGB555 -> gray (0..255). */
    private static final int[] GRAY = new int[32768];
    static {
        for (int c = 0; c < 32768; c++) {
            int r = ((c >> 10) & 31) * 255 / 31, g = ((c >> 5) & 31) * 255 / 31, b = (c & 31) * 255 / 31;
            GRAY[c] = (r * 77 + g * 150 + b * 29) >> 8;
        }
    }

    public static class Result {
        public int[] dx, dy;                     // subject offset of each frame vs. the reference frame
        public int cropX, cropY, cropW, cropH;   // crop window in reference coordinates
        public int refIndex;

        /** Top-left corner of the crop window inside frame i. */
        public int offX(int i) { return cropX + dx[i]; }
        public int offY(int i) { return cropY + dy[i]; }
    }

    /** Packs ARGB into RGB555. */
    public static short pack(int argb) {
        return (short) (((argb >> 9) & 0x7C00) | ((argb >> 6) & 0x3E0) | ((argb >> 3) & 0x1F));
    }

    /** Unpacks RGB555 into opaque ARGB. */
    public static int unpack(int c) {
        int r = (c >> 10) & 31, g = (c >> 5) & 31, b = c & 31;
        return 0xFF000000 | (((r << 3) | (r >> 2)) << 16) | (((g << 3) | (g >> 2)) << 8) | ((b << 3) | (b >> 2));
    }

    public static Result align(short[][] frames, int w, int h) {
        int n = frames.length;
        Result r = new Result();
        r.dx = new int[n];
        r.dy = new int[n];
        r.refIndex = (n - 1) / 2;

        int f = Math.max(1, (w + COARSE_W - 1) / COARSE_W);
        int sw = w / f, sh = h / f;

        int[] refS = downsampleGray(frames[r.refIndex], w, sw, sh, f);
        int tw = Math.max(8, (int) (sw * BOX_W)), th = Math.max(8, (int) (sh * BOX_H));
        int tx = (sw - tw) / 2, ty = (sh - th) / 2;
        int mx = (int) (sw * MAX_SHIFT_X), my = (int) (sh * MAX_SHIFT_Y);

        int ftw = Math.max(8, (int) (w * BOX_W)), fth = Math.max(8, (int) (h * BOX_H));
        int ftx = (w - ftw) / 2, fty = (h - fth) / 2;
        // full-res template (gray) from the reference frame, sampled every 2nd pixel
        int[] refT = new int[((fth + 1) / 2) * ((ftw + 1) / 2)];
        int k = 0;
        for (int y = 0; y < fth; y += 2)
            for (int x = 0; x < ftw; x += 2) refT[k++] = GRAY[frames[r.refIndex][(fty + y) * w + ftx + x] & 0x7FFF];

        for (int i = 0; i < n; i++) {
            if (i == r.refIndex) continue;
            int[] small = downsampleGray(frames[i], w, sw, sh, f);
            int[] best = coarse(refS, small, sw, sh, tx, ty, tw, th, mx, my);
            small = null;
            int[] fine = refine(refT, frames[i], w, h, ftx, fty, ftw, fth, best[0] * f, best[1] * f, f);
            r.dx[i] = fine[0];
            r.dy[i] = fine[1];
        }

        int minDx = 0, maxDx = 0, minDy = 0, maxDy = 0;
        for (int i = 0; i < n; i++) {
            minDx = Math.min(minDx, r.dx[i]); maxDx = Math.max(maxDx, r.dx[i]);
            minDy = Math.min(minDy, r.dy[i]); maxDy = Math.max(maxDy, r.dy[i]);
        }
        r.cropX = -minDx;
        r.cropY = -minDy;
        r.cropW = w - (maxDx - minDx);
        r.cropH = h - (maxDy - minDy);
        return r;
    }

    /** Coarse search on small gray images. */
    private static int[] coarse(int[] ref, int[] img, int w, int h, int tx, int ty, int tw, int th, int mx, int my) {
        int x0 = Math.max(-mx, -tx), x1 = Math.min(mx, w - tw - tx);
        int y0 = Math.max(-my, -ty), y1 = Math.min(my, h - th - ty);
        int cnt = tw * th;
        long refSum = 0;
        for (int y = 0; y < th; y++) for (int x = 0; x < tw; x++) refSum += ref[(ty + y) * w + tx + x];
        int refMean = (int) (refSum / cnt);

        long bestScore = Long.MAX_VALUE;
        int bx = 0, by = 0;
        for (int dy = y0; dy <= y1; dy++) {
            for (int dx = x0; dx <= x1; dx++) {
                long sum = 0;
                for (int y = 0; y < th; y++) {
                    int io = (ty + y + dy) * w + tx + dx;
                    for (int x = 0; x < tw; x++) sum += img[io + x];
                }
                int off = (int) (sum / cnt) - refMean;
                long score = (long) (Math.abs(dx) + Math.abs(dy)) * cnt / 64; // prefer small shifts
                for (int y = 0; y < th && score < bestScore; y++) {
                    int ro = (ty + y) * w + tx, io = (ty + y + dy) * w + tx + dx;
                    for (int x = 0; x < tw; x++) {
                        int d = img[io + x] - off - ref[ro + x];
                        score += d < 0 ? -d : d;
                    }
                }
                if (score < bestScore) { bestScore = score; bx = dx; by = dy; }
            }
        }
        return new int[] { bx, by };
    }

    /** Fine search on the full frame, +-f pixels around (cx, cy), template sampled every 2nd pixel. */
    private static int[] refine(int[] refT, short[] img, int w, int h, int tx, int ty, int tw, int th,
                                int cx, int cy, int f) {
        int x0 = Math.max(cx - f, -tx), x1 = Math.min(cx + f, w - tw - tx);
        int y0 = Math.max(cy - f, -ty), y1 = Math.min(cy + f, h - th - ty);
        int cnt = refT.length;
        long refSum = 0;
        for (int v : refT) refSum += v;
        int refMean = (int) (refSum / cnt);

        long bestScore = Long.MAX_VALUE;
        int bx = cx, by = cy;
        for (int dy = y0; dy <= y1; dy++) {
            for (int dx = x0; dx <= x1; dx++) {
                long sum = 0;
                for (int y = 0; y < th; y += 2) {
                    int io = (ty + y + dy) * w + tx + dx;
                    for (int x = 0; x < tw; x += 2) sum += GRAY[img[io + x] & 0x7FFF];
                }
                int off = (int) (sum / cnt) - refMean;
                long score = 0;
                int k = 0;
                for (int y = 0; y < th && score < bestScore; y += 2) {
                    int io = (ty + y + dy) * w + tx + dx;
                    k = (y / 2) * ((tw + 1) / 2);
                    for (int x = 0; x < tw; x += 2) {
                        int d = GRAY[img[io + x] & 0x7FFF] - off - refT[k++];
                        score += d < 0 ? -d : d;
                    }
                }
                if (score < bestScore) { bestScore = score; bx = dx; by = dy; }
            }
        }
        return new int[] { bx, by };
    }

    private static int[] downsampleGray(short[] px, int w, int sw, int sh, int f) {
        int[] g = new int[sw * sh];
        int ff = f * f;
        for (int y = 0; y < sh; y++)
            for (int x = 0; x < sw; x++) {
                int s = 0;
                for (int yy = 0; yy < f; yy++) {
                    int o = (y * f + yy) * w + x * f;
                    for (int xx = 0; xx < f; xx++) s += GRAY[px[o + xx] & 0x7FFF];
                }
                g[y * sw + x] = s / ff;
            }
        return g;
    }
}
