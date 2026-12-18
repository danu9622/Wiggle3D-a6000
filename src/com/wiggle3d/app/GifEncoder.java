package com.wiggle3d.app;

import java.io.IOException;
import java.io.OutputStream;

/**
 * Minimal animated GIF writer. Pure Java so it can be tested on a PC.
 * One shared 256-colour palette (median cut) for all frames, so the wiggle
 * doesn't flicker; no dithering for the same reason.
 */
public class GifEncoder {

    /**
     * Writes a looping GIF. frames are RGB555 images of srcW width; frame k of the
     * animation is frames[order[k]] cropped at (offX[i], offY[i]) with size w x h.
     * delayCs = delay in 1/100 s. Uses one output row of memory per frame.
     */
    public static void write(OutputStream out, short[][] frames, int srcW, int[] offX, int[] offY,
                             int w, int h, int[] order, int delayCs) throws IOException {
        int[] palette = buildPalette(frames, srcW, offX, offY, w, h);
        short[] lut = new short[32768];
        for (int i = 0; i < lut.length; i++) lut[i] = -1;

        writeAscii(out, "GIF89a");
        writeShort(out, w);
        writeShort(out, h);
        out.write(0xF7);            // global colour table, 8 bits, 256 entries
        out.write(0);               // background colour
        out.write(0);               // aspect
        for (int i = 0; i < 256; i++) {
            int c = palette[i];
            out.write((c >> 16) & 255);
            out.write((c >> 8) & 255);
            out.write(c & 255);
        }
        // loop forever (NETSCAPE2.0)
        out.write(0x21); out.write(0xFF); out.write(11);
        writeAscii(out, "NETSCAPE2.0");
        out.write(3); out.write(1); writeShort(out, 0); out.write(0);

        byte[] idx = new byte[w * h];
        int lastFrame = -1;
        for (int k = 0; k < order.length; k++) {
            int fi = order[k];
            if (fi != lastFrame) {
                short[] src = frames[fi];
                int p = 0;
                for (int y = 0; y < h; y++) {
                    int o = (offY[fi] + y) * srcW + offX[fi];
                    for (int x = 0; x < w; x++) {
                        int key = src[o + x] & 0x7FFF;
                        int pi = lut[key];
                        if (pi < 0) { pi = nearest(palette, key); lut[key] = (short) pi; }
                        idx[p++] = (byte) pi;
                    }
                }
                lastFrame = fi;
            }
            // graphic control extension
            out.write(0x21); out.write(0xF9); out.write(4);
            out.write(0x04);        // dispose: do not dispose, no transparency
            writeShort(out, delayCs);
            out.write(0); out.write(0);
            // image descriptor
            out.write(0x2C);
            writeShort(out, 0); writeShort(out, 0);
            writeShort(out, w); writeShort(out, h);
            out.write(0);
            lzw(out, idx);
        }
        out.write(0x3B);
        out.flush();
    }

    // ---------------- palette (median cut on a 5-5-5 histogram) ----------------

    private static int[] buildPalette(short[][] frames, int srcW, int[] offX, int[] offY, int w, int h) {
        int[] hist = new int[32768];
        for (int i = 0; i < frames.length; i++) {
            short[] f = frames[i];
            for (int y = 0; y < h; y += 2) {
                int o = (offY[i] + y) * srcW + offX[i];
                for (int x = 0; x < w; x += 2) hist[f[o + x] & 0x7FFF]++;
            }
        }
        int used = 0;
        for (int v : hist) if (v > 0) used++;
        int[] colors = new int[used];
        int k = 0;
        for (int i = 0; i < hist.length; i++) if (hist[i] > 0) colors[k++] = i;

        int[] palette = new int[256];
        if (used <= 256) {
            for (int i = 0; i < used; i++) palette[i] = binToRgb(colors[i]);
            return palette;
        }
        // boxes: start/end into colors[]
        int[] bs = new int[256], be = new int[256];
        int boxes = 1; bs[0] = 0; be[0] = used;
        while (boxes < 256) {
            // split the box with the most pixels that has >1 colour
            int pick = -1; long bestCount = -1;
            for (int b = 0; b < boxes; b++) {
                if (be[b] - bs[b] < 2) continue;
                long cnt = 0;
                for (int i = bs[b]; i < be[b]; i++) cnt += hist[colors[i]];
                // weight by range so big flat areas don't hog all colours
                cnt = cnt * (range(colors, bs[b], be[b]) + 1);
                if (cnt > bestCount) { bestCount = cnt; pick = b; }
            }
            if (pick < 0) break;
            int ch = widestChannel(colors, bs[pick], be[pick]);
            sortByChannel(colors, bs[pick], be[pick], ch);
            long total = 0;
            for (int i = bs[pick]; i < be[pick]; i++) total += hist[colors[i]];
            long acc = 0; int split = bs[pick] + 1;
            for (int i = bs[pick]; i < be[pick] - 1; i++) {
                acc += hist[colors[i]];
                if (acc * 2 >= total) { split = i + 1; break; }
                split = i + 2;
            }
            if (split >= be[pick]) split = be[pick] - 1;
            bs[boxes] = split; be[boxes] = be[pick];
            be[pick] = split;
            boxes++;
        }
        for (int b = 0; b < boxes; b++) {
            long r = 0, g = 0, bl = 0, n = 0;
            for (int i = bs[b]; i < be[b]; i++) {
                int c = colors[i], wgt = hist[c];
                r += ((c >> 10) & 31) * wgt; g += ((c >> 5) & 31) * wgt; bl += (c & 31) * wgt; n += wgt;
            }
            int rr = (int) ((r * 255 + n * 15) / (n * 31));
            int gg = (int) ((g * 255 + n * 15) / (n * 31));
            int bb = (int) ((bl * 255 + n * 15) / (n * 31));
            palette[b] = (Math.min(255, rr) << 16) | (Math.min(255, gg) << 8) | Math.min(255, bb);
        }
        return palette;
    }

    private static int binToRgb(int c) {
        int r = ((c >> 10) & 31) * 255 / 31, g = ((c >> 5) & 31) * 255 / 31, b = (c & 31) * 255 / 31;
        return (r << 16) | (g << 8) | b;
    }

    private static int range(int[] colors, int s, int e) {
        int[] mn = { 31, 31, 31 }, mx = { 0, 0, 0 };
        for (int i = s; i < e; i++) {
            int c = colors[i];
            int r = (c >> 10) & 31, g = (c >> 5) & 31, b = c & 31;
            if (r < mn[0]) mn[0] = r; if (r > mx[0]) mx[0] = r;
            if (g < mn[1]) mn[1] = g; if (g > mx[1]) mx[1] = g;
            if (b < mn[2]) mn[2] = b; if (b > mx[2]) mx[2] = b;
        }
        return Math.max(mx[0] - mn[0], Math.max(mx[1] - mn[1], mx[2] - mn[2]));
    }

    private static int widestChannel(int[] colors, int s, int e) {
        int[] mn = { 31, 31, 31 }, mx = { 0, 0, 0 };
        for (int i = s; i < e; i++) {
            int c = colors[i];
            for (int ch = 0; ch < 3; ch++) {
                int v = (c >> (10 - ch * 5)) & 31;
                if (v < mn[ch]) mn[ch] = v;
                if (v > mx[ch]) mx[ch] = v;
            }
        }
        int best = 0;
        for (int ch = 1; ch < 3; ch++) if (mx[ch] - mn[ch] > mx[best] - mn[best]) best = ch;
        return best;
    }

    private static void sortByChannel(int[] colors, int s, int e, int ch) {
        // counting sort on 5-bit channel value, stable
        int shift = 10 - ch * 5;
        int[] count = new int[33];
        for (int i = s; i < e; i++) count[((colors[i] >> shift) & 31) + 1]++;
        for (int i = 1; i < 33; i++) count[i] += count[i - 1];
        int[] tmp = new int[e - s];
        for (int i = s; i < e; i++) tmp[count[(colors[i] >> shift) & 31]++] = colors[i];
        System.arraycopy(tmp, 0, colors, s, tmp.length);
    }

    private static int nearest(int[] palette, int key) {
        int r = ((key >> 10) & 31) * 255 / 31, g = ((key >> 5) & 31) * 255 / 31, b = (key & 31) * 255 / 31;
        int best = 0, bestD = Integer.MAX_VALUE;
        for (int i = 0; i < 256; i++) {
            int c = palette[i];
            int dr = ((c >> 16) & 255) - r, dg = ((c >> 8) & 255) - g, db = (c & 255) - b;
            int d = dr * dr * 3 + dg * dg * 4 + db * db * 2;
            if (d < bestD) { bestD = d; best = i; }
        }
        return best;
    }

    // ---------------- LZW ----------------

    private static void lzw(OutputStream out, byte[] data) throws IOException {
        final int minCode = 8;
        out.write(minCode);
        final int clear = 1 << minCode, eoi = clear + 1;
        final int HSIZE = 5003;
        int[] htab = new int[HSIZE];
        int[] ctab = new int[HSIZE];
        BitWriter bw = new BitWriter(out);

        int codeSize = minCode + 1;
        int next = eoi + 1;
        for (int i = 0; i < HSIZE; i++) htab[i] = -1;
        bw.write(clear, codeSize);

        int prefix = data[0] & 255;
        for (int p = 1; p < data.length; p++) {
            int c = data[p] & 255;
            int key = (c << 12) | prefix;
            int h = ((c << 4) ^ prefix) % HSIZE;
            if (h < 0) h += HSIZE;
            boolean found = false;
            while (htab[h] != -1) {
                if (htab[h] == key) { prefix = ctab[h]; found = true; break; }
                h = (h + 1) % HSIZE;
            }
            if (found) continue;
            bw.write(prefix, codeSize);
            if (next < 4096) {
                htab[h] = key;
                ctab[h] = next;
                // same rule as classic compress: grow once the next free code no longer fits
                if (next == (1 << codeSize) && codeSize < 12) codeSize++;
                next++;
            } else {
                bw.write(clear, codeSize);
                for (int i = 0; i < HSIZE; i++) htab[i] = -1;
                codeSize = minCode + 1;
                next = eoi + 1;
            }
            prefix = c;
        }
        bw.write(prefix, codeSize);
        if (next == (1 << codeSize) && codeSize < 12) codeSize++;
        bw.write(eoi, codeSize);
        bw.flush();
        out.write(0); // block terminator
    }

    /** Packs codes LSB-first into 255-byte sub-blocks. */
    private static class BitWriter {
        private final OutputStream out;
        private final byte[] block = new byte[255];
        private int blockLen = 0, acc = 0, bits = 0;

        BitWriter(OutputStream out) { this.out = out; }

        void write(int code, int size) throws IOException {
            acc |= code << bits;
            bits += size;
            while (bits >= 8) {
                put(acc & 255);
                acc >>>= 8;
                bits -= 8;
            }
        }

        private void put(int b) throws IOException {
            block[blockLen++] = (byte) b;
            if (blockLen == 255) {
                out.write(255);
                out.write(block, 0, 255);
                blockLen = 0;
            }
        }

        void flush() throws IOException {
            if (bits > 0) { put(acc & 255); acc = 0; bits = 0; }
            if (blockLen > 0) {
                out.write(blockLen);
                out.write(block, 0, blockLen);
                blockLen = 0;
            }
        }
    }

    private static void writeShort(OutputStream out, int v) throws IOException {
        out.write(v & 255);
        out.write((v >> 8) & 255);
    }

    private static void writeAscii(OutputStream out, String s) throws IOException {
        for (int i = 0; i < s.length(); i++) out.write(s.charAt(i));
    }
}
