package com.dsh.apkforge;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class ProcessRunner {
    public interface LineSink { void line(String s); }

    public static class Result {
        public int code = -1;
        public boolean timedOut = false;
        public boolean cancelled = false;
    }

    public static Result run(List<String> cmd, File cwd, Map<String, String> env, File logFile,
                             LineSink sink, long timeoutMs, AtomicBoolean cancel) {
        Result res = new Result();
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            if (cwd != null) pb.directory(cwd);
            if (env != null) pb.environment().putAll(env);
            pb.redirectErrorStream(true);
            append(logFile, "$ " + join(cmd));
            p = pb.start();
            final Process proc = p;
            Thread reader = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        append(logFile, line);
                        if (sink != null) sink.line(line);
                    }
                } catch (Exception ignored) {}
            }, "proc-reader");
            reader.start();

            long deadline = System.currentTimeMillis() + timeoutMs;
            while (true) {
                if (cancel != null && cancel.get()) {
                    res.cancelled = true;
                    p.destroyForcibly();
                    break;
                }
                if (p.waitFor(200, TimeUnit.MILLISECONDS)) break;
                if (System.currentTimeMillis() > deadline) {
                    res.timedOut = true;
                    p.destroyForcibly();
                    break;
                }
            }
            reader.join(3000);
            try { res.code = p.exitValue(); } catch (Exception e) { res.code = -1; }
            append(logFile, "[exit " + res.code + (res.timedOut ? ", timeout" : "") + (res.cancelled ? ", cancelled" : "") + "]");
            return res;
        } catch (Exception e) {
            append(logFile, "! 无法执行: " + e);
            return res;
        } finally {
            if (p != null) p.destroy();
        }
    }

    private static synchronized void append(File f, String line) {
        if (f == null) return;
        try (FileWriter fw = new FileWriter(f, true); PrintWriter pw = new PrintWriter(fw)) {
            pw.println(line);
        } catch (IOException ignored) {}
    }

    private static String join(List<String> cmd) {
        StringBuilder sb = new StringBuilder();
        for (String s : cmd) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(s.contains(" ") ? "\"" + s + "\"" : s);
        }
        return sb.toString();
    }
}
