package com.wiggle3d.app;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Small animated GIF reader for the gallery. Pure Java so it can be tested on a PC.
 * Hands out each frame already shrunk by an integer factor, so only one full-size
 * index buffer (1 byte per pixel) is kept in memory.
 */
public class GifDecoder {

    public interface FrameSink {
        /** argb is reused between calls: copy it if you keep it. Return false to stop. */
        boolean frame(int[] argb, int w, int h, int delayCs, int index);
    }

    /** Reads the logical screen size without decoding. Returns {w, h} or null. */
    public static int[] size(File f) {
        InputStream in = null;
        try {
            in = new BufferedInputStream(new FileInputStream(f), 64);
            byte[] hdr = new byte[10];
            readFully(in, hdr);
            if (hdr[0] != 'G' || hdr[1] != 'I' || hdr[2] != 'F') return null;
            return new int[] { (hdr[6] & 255) | ((hdr[7] & 255) << 8), (hdr[8] & 255) | ((hdr[9] & 255) << 8) };
        } catch (IOException e) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) { }
        }
    }

    /** Decodes up to maxFrames frames, each shrunk by 'scale' (1, 2, 3, ...). */
    public static void decode(File f, int scale, int maxFrames, FrameSink sink) throws IOException {
        InputStream in = new BufferedInputStream(new FileInputStream(f), 16384);
        try {
            decode(in, scale, maxFrames, sink);
        } finally {
            in.close();
        }
    }

    public static void decode(InputStream in, int scale, int maxFrames, FrameSink sink) throws IOException {
        byte[] hdr = new byte[13];
        readFully(in, hdr);
        if (hdr[0] != 'G' || hdr[1] != 'I' || hdr[2] != 'F') throw new IOException("not a GIF");
        int sw = (hdr[6] & 255) | ((hdr[7] & 255) << 8);
        int sh = (hdr[8] & 255) | ((hdr[9] & 255) << 8);
        int flags = hdr[10] & 255;
        int bgIndex = hdr[11] & 255;
        int[] globalPal = null;
        if ((flags & 0x80) != 0) globalPal = readPalette(in, 2 << (flags & 7));

        byte[] canvas = new byte[sw * sh];          // palette index per pixel (screen)
        int[] screen = null;                         // used only if a local palette shows up
        java.util.Arrays.fill(canvas, (byte) bgIndex);

        int ow = Math.max(1, sw / scale), oh = Math.max(1, sh / scale);
        int[] out = new int[ow * oh];

        int delay = 10, transparent = -1, disposal = 0, frameNo = 0;
        while (frameNo < maxFrames) {
            int b = in.read();
            if (b < 0 || b == 0x3B) break;
            if (b == 0x21) {                          // extension
                int label = read(in);
                if (label == 0xF9) {
                    int len = read(in);
                    byte[] gce = new byte[len];
                    readFully(in, gce);
                    if (len >= 4) {
                        int pf = gce[0] & 255;
                        disposal = (pf >> 2) & 7;
                        delay = (gce[1] & 255) | ((gce[2] & 255) << 8);
                        transparent = (pf & 1) != 0 ? (gce[3] & 255) : -1;
                    }
                    skipBlocks(in);
                } else {
                    skipBlocks(in);
                }
            } else if (b == 0x2C) {                   // image
                byte[] d = new byte[9];
                readFully(in, d);
                int fx = (d[0] & 255) | ((d[1] & 255) << 8), fy = (d[2] & 255) | ((d[3] & 255) << 8);
                int fw = (d[4] & 255) | ((d[5] & 255) << 8), fh = (d[6] & 255) | ((d[7] & 255) << 8);
                int pf = d[8] & 255;
                int[] pal = globalPal;
                if ((pf & 0x80) != 0) pal = readPalette(in, 2 << (pf & 7));
                if (pal == null) throw new IOException("no palette");
                boolean interlaced = (pf & 0x40) != 0;

                if (pal != globalPal && screen == null) {
                    // switch to an ARGB screen so frames with different palettes compose correctly
                    screen = new int[sw * sh];
                    for (int i = 0; i < screen.length; i++) screen[i] = globalPal != null ? globalPal[canvas[i] & 255] : 0xFF000000;
                }

                byte[] pix = lzwDecode(in, fw * fh);
                int[] rowMap = interlaced ? interlaceRows(fh) : null;
                for (int y = 0; y < fh; y++) {
                    int ty = fy + (rowMap != null ? rowMap[y] : y);
                    if (ty >= sh) continue;
                    for (int x = 0; x < fw; x++) {
                        int tx = fx + x;
                        if (tx >= sw) continue;
                        int v = pix[y * fw + x] & 255;
                        if (v == transparent) continue;
                        if (screen != null) screen[ty * sw + tx] = pal[v];
                        else canvas[ty * sw + tx] = (byte) v;
                    }
                }

                // shrink: take the top-left pixel of each scale x scale block
                for (int y = 0; y < oh; y++) {
                    int so = y * scale * sw, oo = y * ow;
                    for (int x = 0; x < ow; x++) {
                        int si = so + x * scale;
                        out[oo + x] = screen != null ? screen[si] : globalPal[canvas[si] & 255];
                    }
                }
                if (!sink.frame(out, ow, oh, delay, frameNo)) return;
                frameNo++;

                if (disposal == 2) {                  // restore to background
                    for (int y = fy; y < Math.min(sh, fy + fh); y++)
                        for (int x = fx; x < Math.min(sw, fx + fw); x++) {
                            if (screen != null) screen[y * sw + x] = 0xFF000000;
                            else canvas[y * sw + x] = (byte) bgIndex;
                        }
                }
                delay = 10; transparent = -1; disposal = 0;
            } else {
                break;                                // unknown block: stop
            }
        }
    }

    private static int[] interlaceRows(int h) {
        int[] map = new int[h];
        int k = 0;
        int[][] passes = { { 0, 8 }, { 4, 8 }, { 2, 4 }, { 1, 2 } };
        for (int[] p : passes) for (int y = p[0]; y < h; y += p[1]) map[k++] = y;
        return map;
    }

    private static int[] readPalette(InputStream in, int n) throws IOException {
        byte[] raw = new byte[n * 3];
        readFully(in, raw);
        int[] pal = new int[256];
        for (int i = 0; i < 256; i++) pal[i] = 0xFF000000;
        for (int i = 0; i < n; i++)
            pal[i] = 0xFF000000 | ((raw[i * 3] & 255) << 16) | ((raw[i * 3 + 1] & 255) << 8) | (raw[i * 3 + 2] & 255);
        return pal;
    }

    /** Standard GIF LZW decoder; returns exactly n index bytes (padded with 0 if data is short). */
    private static byte[] lzwDecode(InputStream in, int n) throws IOException {
        int minCode = read(in);
        if (minCode < 2 || minCode > 8) throw new IOException("bad LZW size " + minCode);
        byte[] out = new byte[n];
        int clear = 1 << minCode, eoi = clear + 1;
        short[] prefix = new short[4096];
        byte[] suffix = new byte[4096];
        byte[] stack = new byte[4097];
        for (int i = 0; i < clear; i++) { prefix[i] = -1; suffix[i] = (byte) i; }

        int codeSize = minCode + 1, codeMask = (1 << codeSize) - 1, next = eoi + 1;
        int old = -1, first = 0, op = 0;
        int acc = 0, bits = 0, blockLeft = 0;
        boolean done = false;

        while (!done && op < n) {
            while (bits < codeSize) {
                if (blockLeft == 0) {
                    blockLeft = read(in);
                    if (blockLeft == 0) { done = true; break; }
                }
                acc |= read(in) << bits;
                bits += 8;
                blockLeft--;
            }
            if (done) break;
            int code = acc & codeMask;
            acc >>>= codeSize;
            bits -= codeSize;

            if (code == clear) {
                codeSize = minCode + 1; codeMask = (1 << codeSize) - 1; next = eoi + 1; old = -1;
                continue;
            }
            if (code == eoi) break;
            if (old == -1) {
                if (code >= clear) throw new IOException("bad first code");
                out[op++] = suffix[code];
                old = code; first = code;
                continue;
            }
            int in_code = code, sp = 0;
            if (code >= next) {                        // KwKwK case
                stack[sp++] = (byte) first;
                code = old;
            }
            while (code >= clear) {
                stack[sp++] = suffix[code];
                code = prefix[code];
            }
            first = suffix[code] & 255;
            stack[sp++] = (byte) first;
            if (next < 4096) {
                prefix[next] = (short) old;
                suffix[next] = (byte) first;
                next++;
                if ((next & codeMask) == 0 && next < 4096) { codeSize++; codeMask = (1 << codeSize) - 1; }
            }
            old = in_code;
            while (sp > 0 && op < n) out[op++] = stack[--sp];
        }
        // skip the rest of this image's data blocks
        if (!done) {
            while (blockLeft > 0) { read(in); blockLeft--; }
            skipBlocks(in);
        }
        return out;
    }

    private static void skipBlocks(InputStream in) throws IOException {
        int len;
        while ((len = read(in)) > 0) {
            long left = len;
            while (left > 0) {
                long s = in.skip(left);
                if (s <= 0) { read(in); s = 1; }
                left -= s;
            }
        }
    }

    private static int read(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) throw new EOFException();
        return b;
    }

    private static void readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int r = in.read(buf, off, buf.length - off);
            if (r < 0) throw new EOFException();
            off += r;
        }
    }
}
