package com.dsh.apkforge;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public class ZipUtil {
    public static void unzip(File zip, File dest) throws IOException {
        try (ZipInputStream zin = new ZipInputStream(new BufferedInputStream(new FileInputStream(zip)))) {
            unzip(zin, dest);
        }
    }

    public static void unzip(InputStream in, File dest) throws IOException {
        try (ZipInputStream zin = new ZipInputStream(new BufferedInputStream(in))) {
            unzip(zin, dest);
        }
    }

    private static void unzip(ZipInputStream zin, File dest) throws IOException {
        if (!dest.exists() && !dest.mkdirs()) throw new IOException("无法创建目录: " + dest);
        String base = dest.getCanonicalPath() + File.separator;
        byte[] buf = new byte[64 * 1024];
        ZipEntry e;
        while ((e = zin.getNextEntry()) != null) {
            String name = e.getName();
            File out = new File(dest, name);
            String canon = out.getCanonicalPath();
            if (!canon.equals(dest.getCanonicalPath()) && !canon.startsWith(base)) {
                throw new IOException("非法压缩包路径: " + name);
            }
            if (e.isDirectory()) {
                out.mkdirs();
            } else {
                File parent = out.getParentFile();
                if (parent != null) parent.mkdirs();
                try (OutputStream os = new BufferedOutputStream(new FileOutputStream(out))) {
                    int n;
                    while ((n = zin.read(buf)) > 0) os.write(buf, 0, n);
                }
            }
            zin.closeEntry();
        }
    }

    public static void copy(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            if (!dst.exists() && !dst.mkdirs()) throw new IOException("mkdir " + dst);
            File[] list = src.listFiles();
            if (list != null) for (File f : list) copy(f, new File(dst, f.getName()));
        } else {
            File parent = dst.getParentFile();
            if (parent != null) parent.mkdirs();
            try (InputStream in = new BufferedInputStream(new FileInputStream(src));
                 OutputStream out = new BufferedOutputStream(new FileOutputStream(dst))) {
                byte[] b = new byte[64 * 1024];
                int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
            }
        }
    }

    public static void delete(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] list = f.listFiles();
            if (list != null) for (File x : list) delete(x);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    public static void addToApk(File base, File out, List<File> dexFiles, File jniDir) throws IOException {
        Set<String> written = new HashSet<>();
        CountingOutputStream counter = new CountingOutputStream(new BufferedOutputStream(new FileOutputStream(out)));
        try (ZipFile zf = new ZipFile(base);
             ZipOutputStream zos = new ZipOutputStream(counter)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            byte[] buf = new byte[64 * 1024];
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.getName().equals("classes.dex")) continue;
                boolean store = "resources.arsc".equals(e.getName());
                ZipEntry ne = new ZipEntry(e.getName());
                ne.setTime(e.getTime());
                if (store) {
                    byte[] nameBytes = e.getName().getBytes(StandardCharsets.UTF_8);
                    int pad = (int) ((4 - ((counter.count + 30 + nameBytes.length + 4) % 4)) % 4);
                    byte[] extra = new byte[4 + pad];
                    extra[0] = (byte) 0xFE; extra[1] = (byte) 0xCA;
                    extra[2] = (byte) pad; extra[3] = 0;
                    ne.setExtra(extra);
                    ne.setMethod(ZipOutputStream.STORED);
                    ne.setSize(e.getSize());
                    ne.setCompressedSize(e.getSize());
                    ne.setCrc(e.getCrc());
                }
                zos.putNextEntry(ne);
                try (InputStream in = zf.getInputStream(e)) {
                    int n;
                    while ((n = in.read(buf)) > 0) zos.write(buf, 0, n);
                }
                zos.closeEntry();
                written.add(e.getName());
            }
            int i = 0;
            for (File dex : dexFiles) {
                String name = i == 0 ? "classes.dex" : "classes" + (i + 1) + ".dex";
                i++;
                if (written.contains(name)) continue;
                ZipEntry ne = new ZipEntry(name);
                ne.setTime(System.currentTimeMillis());
                zos.putNextEntry(ne);
                try (InputStream in = new BufferedInputStream(new FileInputStream(dex))) {
                    int n;
                    while ((n = in.read(buf)) > 0) zos.write(buf, 0, n);
                }
                zos.closeEntry();
                written.add(name);
            }
            if (jniDir != null && jniDir.isDirectory()) {
                File[] abis = jniDir.listFiles();
                if (abis != null) for (File abi : abis) {
                    if (!abi.isDirectory()) continue;
                    File[] libs = abi.listFiles();
                    if (libs == null) continue;
                    for (File lib : libs) {
                        if (!lib.isFile()) continue;
                        String name = "lib/" + abi.getName() + "/" + lib.getName();
                        if (written.contains(name)) continue;
                        ZipEntry ne = new ZipEntry(name);
                        ne.setTime(lib.lastModified());
                        zos.putNextEntry(ne);
                        try (InputStream in = new BufferedInputStream(new FileInputStream(lib))) {
                            int n;
                            while ((n = in.read(buf)) > 0) zos.write(buf, 0, n);
                        }
                        zos.closeEntry();
                        written.add(name);
                    }
                }
            }
        } finally {
            try { counter.close(); } catch (Exception ignored) {}
        }
    }

    static class CountingOutputStream extends java.io.FilterOutputStream {
        long count;
        CountingOutputStream(java.io.OutputStream out) { super(out); }
        @Override public void write(int b) throws IOException { out.write(b); count++; }
        @Override public void write(byte[] b, int off, int len) throws IOException { out.write(b, off, len); count += len; }
    }

    public static void extractAar(File aar, File classesJar, File resDir, File assetsDir, File jniDir) throws IOException {
        try (ZipInputStream zin = new ZipInputStream(new BufferedInputStream(new FileInputStream(aar)))) {
            ZipEntry e;
            byte[] buf = new byte[64 * 1024];
            while ((e = zin.getNextEntry()) != null) {
                String n = e.getName();
                if (e.isDirectory()) continue;
                File target = null;
                if (n.equals("classes.jar")) target = classesJar;
                else if (n.startsWith("res/")) target = new File(resDir, n.substring(4));
                else if (n.startsWith("assets/")) target = new File(assetsDir, n.substring(7));
                else if (n.startsWith("jni/")) target = new File(jniDir, n.substring(4));
                if (target == null) continue;
                File p = target.getParentFile();
                if (p != null) p.mkdirs();
                try (OutputStream os = new BufferedOutputStream(new FileOutputStream(target))) {
                    int c;
                    while ((c = zin.read(buf)) > 0) os.write(buf, 0, c);
                }
                zin.closeEntry();
            }
        }
    }

    public static String tail(File f, int lines) {
        if (f == null || !f.isFile()) return "";
        try (FileInputStream in = new FileInputStream(f)) {
            long len = f.length();
            int max = 512 * 1024;
            long start = Math.max(0, len - max);
            in.skip(start);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] b = new byte[64 * 1024];
            int n;
            while ((n = in.read(b)) > 0) bos.write(b, 0, n);
            String all = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            String[] arr = all.split("\n", -1);
            int from = Math.max(0, arr.length - Math.max(1, lines));
            StringBuilder sb = new StringBuilder();
            for (int i = from; i < arr.length; i++) sb.append(arr[i]).append('\n');
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public static List<File> listFiles(File dir, String suffix) {
        List<File> out = new ArrayList<>();
        if (dir == null || !dir.isDirectory()) return out;
        File[] list = dir.listFiles();
        if (list == null) return out;
        for (File f : list) {
            if (f.isDirectory()) out.addAll(listFiles(f, suffix));
            else if (suffix == null || f.getName().endsWith(suffix)) out.add(f);
        }
        return out;
    }
}
