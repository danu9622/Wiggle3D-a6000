package com.wiggle3d.app;

import android.os.Environment;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;

/** Writes WIGGLE/LOG.TXT on the memory card, so problems can be reported back. */
public class Log {
    public static File dir() {
        File d = new File(Environment.getExternalStorageDirectory(), "WIGGLE");
        d.mkdirs();
        return d;
    }

    public static synchronized void i(String msg) { write("INFO ", msg); }

    public static synchronized void e(String msg, Throwable t) {
        StringBuilder sb = new StringBuilder(msg);
        if (t != null) {
            sb.append(" | ").append(t.toString());
            StackTraceElement[] st = t.getStackTrace();
            for (int k = 0; k < st.length && k < 12; k++) sb.append("\n    at ").append(st[k]);
        }
        write("ERROR", sb.toString());
    }

    private static void write(String type, String msg) {
        try {
            BufferedWriter w = new BufferedWriter(new FileWriter(new File(dir(), "LOG.TXT"), true));
            w.append(new SimpleDateFormat("HH:mm:ss.SSS").format(new Date()))
                    .append(" [").append(type).append("] ").append(msg);
            w.newLine();
            w.close();
        } catch (Throwable ignored) {
        }
    }
}
