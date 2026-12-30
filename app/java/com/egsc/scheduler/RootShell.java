package com.egsc.scheduler;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Root 命令执行器：自动探测 Magisk / KernelSU / APatch 的 su 路径，
 * 失败时给出可读的错误原因，供界面诊断展示。
 *
 * 性能优化：保留一个常驻 root shell 会话，通过标记行分隔每次命令的输出与退出码，
 * 避免每次调用都重新拉起 su 进程（每次可省 100~300ms），切换模式/应用响应明显更快。
 * 常驻会话不可用或超时时自动回退到一次性 su -c，行为与旧版一致。
 */
public final class RootShell {

    public static final class Result {
        public final int code;
        public final String output;

        public Result(int code, String output) {
            this.code = code;
            this.output = output == null ? "" : output;
        }

        public boolean ok() {
            return code == 0;
        }
    }

    private static final String[] SU_CANDIDATES = {
            "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su",
            "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su", "/vendor/bin/su",
            "/debug_ramdisk/su"
    };

    private static volatile String suBin;   // null=未探测；""=未找到
    private static volatile Boolean rooted;

    private RootShell() {}

    /** 探测可用的 su 路径（结果缓存） */
    public static synchronized String findSu() {
        if (suBin != null) return suBin.isEmpty() ? null : suBin;
        for (String c : SU_CANDIDATES) {
            String out = tryRun(c, "id -u", 3);
            if (out != null && out.trim().equals("0")) {
                suBin = c;
                return c;
            }
        }
        String out = tryRun("su", "id -u", 3);
        if (out != null && out.trim().equals("0")) {
            suBin = "su";
            return "su";
        }
        suBin = "";
        return null;
    }

    /** 一次性执行 <su> -c <cmd>（探测 / 兜底用），成功返回输出，失败返回 null */
    private static String tryRun(String su, String cmd, int timeoutSec) {
        Process p = null;
        try {
            p = new ProcessBuilder(su, "-c", cmd).redirectErrorStream(true).start();
            final StringBuilder sb = new StringBuilder();
            final Process fp = p;
            Thread rd = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(fp.getInputStream()))) {
                        String l;
                        while ((l = br.readLine()) != null) sb.append(l).append('\n');
                    } catch (Exception ignored) {
                    }
                }
            }, "su-probe");
            rd.start();
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            rd.join(1000);
            if (p.exitValue() != 0) return null;
            return sb.toString().trim();
        } catch (Exception e) {
            if (p != null) p.destroyForcibly();
            return null;
        }
    }

    public static boolean isRoot() {
        if (rooted != null) return rooted;
        // findSu 内部已用 id -u 验证过，能返回非空即表示有 Root
        rooted = findSu() != null;
        return rooted;
    }

    /** 强制重新探测（用户重新授权后调用） */
    public static synchronized void reset() {
        suBin = null;
        rooted = null;
        synchronized (SESSION_LOCK) {
            closeSessionLocked();
        }
    }

    public static Result exec(String command) {
        return exec(command, 30);
    }

    public static Result exec(String command, int timeoutSec) {
        String su = findSu();
        if (su == null) {
            return new Result(-1, "无 Root：未检测到可用的 su（请确认已 Root 并已在本 App 内授权）");
        }
        synchronized (SESSION_LOCK) {
            Result r = execInSessionLocked(su, command, timeoutSec);
            if (r != null) return r;
            // 常驻会话不可用：回退到一次性 su -c，保证功能不受影响
            return execOnce(su, command, timeoutSec);
        }
    }

    /** 原有的一次性执行实现（兜底） */
    private static Result execOnce(String su, String command, int timeoutSec) {
        Process p = null;
        final StringBuilder sb = new StringBuilder();
        try {
            p = new ProcessBuilder(su, "-c", command).redirectErrorStream(true).start();
            final Process fp = p;
            Thread rd = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(fp.getInputStream()))) {
                        String l;
                        while ((l = br.readLine()) != null) sb.append(l).append('\n');
                    } catch (Exception ignored) {
                    }
                }
            }, "su-reader");
            rd.start();
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                rd.join(1000);
                return new Result(-2, sb.toString().trim() + "\n[命令超时]");
            }
            rd.join(1500);
            return new Result(p.exitValue(), sb.toString().trim());
        } catch (Exception e) {
            if (p != null) p.destroyForcibly();
            return new Result(-1, String.valueOf(e));
        }
    }

    // ==================== 常驻 root 会话 ====================

    private static final Object SESSION_LOCK = new Object();
    private static final String EOF_LINE = "\u0000__EGSC_EOF__";
    private static Session session;
    private static int seq = 0;

    private static final class Session {
        final Process proc;
        final BufferedWriter out;
        final BlockingQueue<String> queue = new LinkedBlockingQueue<>();

        Session(Process p) {
            proc = p;
            out = new BufferedWriter(new OutputStreamWriter(p.getOutputStream()));
            Thread rd = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(proc.getInputStream()))) {
                        String line;
                        while ((line = br.readLine()) != null) queue.offer(line);
                    } catch (Exception ignored) {
                    }
                    queue.offer(EOF_LINE);
                }
            }, "egsc-su-session");
            rd.setDaemon(true);
            rd.start();
        }

        boolean warmup(long timeoutMs) {
            try {
                out.write("echo __EGSC_READY__\n");
                out.flush();
            } catch (Exception e) {
                return false;
            }
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (true) {
                long rem = deadline - System.currentTimeMillis();
                if (rem <= 0) return false;
                try {
                    String l = queue.poll(rem, TimeUnit.MILLISECONDS);
                    if (l == null || EOF_LINE.equals(l)) return false;
                    if (l.contains("__EGSC_READY__")) return true;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }

        void close() {
            try {
                proc.destroyForcibly();
            } catch (Exception ignored) {
            }
            try {
                out.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static void closeSessionLocked() {
        if (session != null) {
            session.close();
            session = null;
        }
    }

    /** 建立常驻会话：优先直接 su（进入交互 shell），失败再试 su -c sh */
    private static Session openSessionLocked(String su) {
        Session s = null;
        try {
            Process p = new ProcessBuilder(su).redirectErrorStream(true).start();
            s = new Session(p);
            if (s.warmup(1800)) return s;
            s.close();
        } catch (Exception ignored) {
        }
        try {
            Process p = new ProcessBuilder(su, "-c", "sh").redirectErrorStream(true).start();
            s = new Session(p);
            if (s.warmup(1800)) return s;
            s.close();
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * 在常驻会话里执行命令；返回 null 表示会话不可用（调用方回退一次性执行）。
     * 命令包在子 shell 里，命令内部的 exit 只会退出子 shell，不会杀死常驻会话。
     */
    private static Result execInSessionLocked(String su, String command, int timeoutSec) {
        if (session == null) session = openSessionLocked(su);
        if (session == null) return null;

        int id = ++seq;
        String marker = "__EGSC_DONE_" + id + "__";
        long deadline = System.currentTimeMillis() + timeoutSec * 1000L;
        try {
            StringBuilder cmd = new StringBuilder();
            cmd.append("(\n").append(command).append("\n) 2>&1; ")
                    .append("rc=$?; printf '\\n%s:%s\\n' '").append(marker).append("' \"$rc\"\n");
            session.out.write(cmd.toString());
            session.out.flush();
        } catch (Exception e) {
            closeSessionLocked();
            return null;
        }

        StringBuilder outBuf = new StringBuilder();
        while (true) {
            long rem = deadline - System.currentTimeMillis();
            if (rem <= 0) {
                closeSessionLocked();
                return new Result(-2, outBuf.toString().trim() + "\n[命令超时]");
            }
            String line;
            try {
                line = session.queue.poll(rem, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                closeSessionLocked();
                return new Result(-1, "interrupted");
            }
            if (line == null) {
                closeSessionLocked();
                return new Result(-2, outBuf.toString().trim() + "\n[命令超时]");
            }
            if (EOF_LINE.equals(line)) {
                // 会话进程退出：回退一次性执行
                closeSessionLocked();
                return null;
            }
            int at = line.indexOf(marker + ":");
            if (at >= 0) {
                int code;
                try {
                    code = Integer.parseInt(line.substring(at + marker.length() + 1).trim());
                } catch (Exception e) {
                    code = -1;
                }
                return new Result(code, outBuf.toString().trim());
            }
            if (outBuf.length() > 0) outBuf.append('\n');
            outBuf.append(line);
        }
    }
}
