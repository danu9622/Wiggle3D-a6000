import com.wiggle3d.app.GifDecoder;
import java.io.*;

/** java DecodeTest in.gif scale outprefix -> writes outprefix_N.ppm per frame */
public class DecodeTest {
    public static void main(String[] a) throws Exception {
        final String pre = a[2];
        GifDecoder.decode(new File(a[0]), Integer.parseInt(a[1]), 50, new GifDecoder.FrameSink() {
            public boolean frame(int[] p, int w, int h, int delay, int idx) {
                try {
                    OutputStream o = new BufferedOutputStream(new FileOutputStream(pre + "_" + idx + ".ppm"));
                    o.write(("P6\n" + w + " " + h + "\n255\n").getBytes());
                    for (int c : p) { o.write((c >> 16) & 255); o.write((c >> 8) & 255); o.write(c & 255); }
                    o.close();
                } catch (IOException e) { throw new RuntimeException(e); }
                System.out.println("frame " + idx + " " + w + "x" + h + " delay " + delay);
                return true;
            }
        });
    }
}
