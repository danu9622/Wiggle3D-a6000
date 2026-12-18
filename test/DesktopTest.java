import com.wiggle3d.app.*;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;

/** Runs Aligner + GifEncoder on PC: java DesktopTest out.gif img1 img2 ... */
public class DesktopTest {
    public static void main(String[] a) throws Exception {
        int n = a.length - 1;
        short[][] fr = new short[n][];
        int w = 0, h = 0;
        for (int i = 0; i < n; i++) {
            BufferedImage im = ImageIO.read(new File(a[i + 1]));
            w = im.getWidth(); h = im.getHeight();
            int[] row = new int[w];
            fr[i] = new short[w * h];
            for (int y = 0; y < h; y++) {
                im.getRGB(0, y, w, 1, row, 0, w);
                for (int x = 0; x < w; x++) fr[i][y * w + x] = Aligner.pack(row[x]);
            }
        }
        long t = System.currentTimeMillis();
        Aligner.Result r = Aligner.align(fr, w, h);
        for (int i = 0; i < n; i++) System.out.println("frame " + i + " dx=" + r.dx[i] + " dy=" + r.dy[i]);
        System.out.println("crop " + r.cropX + "," + r.cropY + " " + r.cropW + "x" + r.cropH + " align ms=" + (System.currentTimeMillis() - t));
        int len = n > 2 ? 2 * n - 2 : n;
        int[] order = new int[len];
        for (int i = 0; i < len; i++) order[i] = i < n ? i : 2 * n - 2 - i;
        int[] ox = new int[n], oy = new int[n];
        for (int i = 0; i < n; i++) { ox[i] = r.offX(i); oy[i] = r.offY(i); }
        t = System.currentTimeMillis();
        OutputStream os = new BufferedOutputStream(new FileOutputStream(a[0]));
        GifEncoder.write(os, fr, w, ox, oy, r.cropW, r.cropH, order, 12);
        os.close();
        System.out.println("gif ms=" + (System.currentTimeMillis() - t));
    }
}
