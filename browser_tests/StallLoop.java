import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** CI experiment only, never for a pull request. A fresh Firefox opens the app's page; then: does it have a spare
 *  ("preallocated") process, and does leaving for about:blank arrive? The counts say whether a browser without a spare
 *  process is the one that hangs, and the first few hung ones are looked at from outside, thread by thread.
 *  StallLoop.java minutes dumps */
public class StallLoop {
    static final Map<String, Integer> counts = new TreeMap<>();
    static final Map<String, List<Long>> times = new TreeMap<>();
    static final AtomicInteger dumps = new AtomicInteger();
    static int maxDumps;
    static final Path OUT = Paths.get("..", "stall-dumps").toAbsolutePath().normalize();

    static synchronized void count(String what) { counts.merge(what, 1, Integer::sum); }
    static synchronized void time(String what, long ms) { times.computeIfAbsent(what, k -> new ArrayList<>()).add(ms); }

    public static void main(String[] a) throws Exception {
        int minutes = Integer.parseInt(a[0]);
        maxDumps = Integer.parseInt(a[1]);
        int lanes = a.length > 2 ? Integer.parseInt(a[2]) : 2;
        Files.createDirectories(OUT);
        Server own = Server.start(Paths.get("..", "server").toAbsolutePath().normalize());
        long end = System.currentTimeMillis() + minutes * 60_000L;
        try {
            if (maxDumps > 0)
                healthy(own.url());
            Thread[] ts = new Thread[lanes];
            for (int l = 0; l < lanes; l++) {
                int lane = l;
                ts[l] = new Thread(() -> {
                    while (System.currentTimeMillis() < end)
                        try {
                            browser(lane, own.url(), end);
                        } catch (Throwable t) {
                            count("a browser ended early");
                            System.out.println("  lane " + lane + " ended early: " + String.valueOf(t.getMessage()).lines().findFirst().orElse("") + " " + t.getClass());
                        }
                });
                ts[l].start();
            }
            for (Thread t : ts) t.join();
        } finally {
            StringBuilder all = new StringBuilder();
            counts.forEach((k, v) -> all.append(k).append(" = ").append(v).append("; "));
            times.forEach((k, v) -> { Collections.sort(v); all.append(k).append(": median ").append(v.get(v.size() / 2)).append(" ms, most ").append(v.get(v.size() - 1)).append(" ms; "); });
            System.out.println("::notice title=Stalls::" + all);
            own.close();
        }
        System.exit(0);
    }

    /** One healthy browser's threads, to hold a hung one's against. It also fetches the symbols, which takes a while. */
    static void healthy(String url) throws Exception {
        MarionetteDriver d = (MarionetteDriver) Browsers.launch(Browsers.engine("firefox"), Temp.directory("stall-"), true);
        try {
            d.navigate(url + "/");
            WebDriver.sleep(5_000);
            look(pid(d), "healthy");
        } finally {
            d.close();
        }
    }

    static long pid(MarionetteDriver d) {
        return ((Number) d.chromeScript("return Services.appinfo.processID;")).longValue();
    }

    static String kinds(MarionetteDriver d) {
        return String.valueOf(d.chromeScript("return ChromeUtils.requestProcInfo().then(i => i.children.map(c => c.type).sort().join(' '));"));
    }

    static void browser(int lane, String url, long end) throws Exception {
        MarionetteDriver d = (MarionetteDriver) Browsers.launch(Browsers.engine("firefox"), Temp.directory("stall-"), true);
        boolean gone = false;
        try {
            long pid = pid(d);
            count("browsers");
            // the driver starts another browser for a lost first load after a minute: this looks before that
            if (! within(50_000, () -> d.navigate(url + "/"))) {
                count("first load HUNG");
                look(pid, "first-load-lane" + lane);
                gone = kill(pid);
                return;
            }
            for (int turn = 0; turn < 5; turn++) {
                d.waitForScript("login form", "document.querySelector('input[name=username]')", 120_000);
                long s = System.currentTimeMillis();
                String kinds = "";
                boolean spare = false;
                while (! spare && System.currentTimeMillis() - s < 12_000) {
                    kinds = kinds(d);
                    spare = kinds.contains("preallocated");
                    if (! spare) WebDriver.sleep(200);
                }
                String state = (turn == 0 ? "fresh" : "used") + (spare ? " with a spare process" : " WITHOUT a spare process") + (kinds.contains("web") ? " (and one for the web)" : "");
                if (spare) time("spare process after", System.currentTimeMillis() - s);
                else {
                    System.out.println("  lane " + lane + ", turn " + turn + ": no spare process in 12 s, only " + kinds);
                    look(pid, "no-spare-lane" + lane + "-turn" + turn);
                }
                long t = System.currentTimeMillis();
                boolean left = within(40_000, () -> d.navigate("about:blank"));
                count("leaving, " + state + ": " + (left ? "arrived" : "HUNG"));
                if (! left) {
                    System.out.println("  lane " + lane + ", turn " + turn + ": about:blank not there after 40 s, " + state + ": " + kinds);
                    look(pid, "leaving-lane" + lane + "-turn" + turn);
                    gone = kill(pid);
                    return;
                }
                time("leaving", System.currentTimeMillis() - t);
                if (turn == 4 || System.currentTimeMillis() > end)
                    return;
                if (! within(50_000, () -> d.navigate(url + "/"))) {
                    count("coming back, " + state + ": HUNG");
                    look(pid, "back-lane" + lane + "-turn" + turn);
                    gone = kill(pid);
                    return;
                }
                count("coming back: arrived");
            }
        } finally {
            if (! gone)
                d.close();
        }
    }

    static boolean within(long ms, Runnable r) throws InterruptedException {
        Thread go = new Thread(() -> { try { r.run(); } catch (RuntimeException e) { /* the caller looks at the time */ } });
        go.setDaemon(true);
        go.start();
        go.join(ms);
        return ! go.isAlive();
    }

    static boolean kill(long pid) {
        ProcessHandle.of(pid).ifPresent(h -> {
            List<ProcessHandle> under = new ArrayList<>(h.descendants().toList());
            h.parent().filter(p -> p.info().command().orElse("").toLowerCase().contains("firefox")).ifPresent(under::add);
            h.destroyForcibly();
            under.forEach(ProcessHandle::destroyForcibly);
        });
        return true;
    }

    /** What the browser's processes are doing, seen from outside: their list, and every thread's stack. */
    static synchronized void look(long pid, String what) {
        String cdb = System.getenv("CDB");
        if (dumps.get() >= maxDumps && ! what.equals("healthy"))
            return;
        if (! what.equals("healthy"))
            dumps.incrementAndGet();
        String name = OUT.resolve(what + "-" + pid).toString();
        run(60, name + "-processes.txt", "powershell", "-NoProfile", "-Command",
                "Get-CimInstance Win32_Process | Where-Object { $_.ProcessId -eq " + pid + " -or $_.ParentProcessId -eq " + pid + " } | "
                        + "Select-Object ProcessId,ParentProcessId,CreationDate,Priority,ThreadCount,HandleCount,KernelModeTime,UserModeTime,Name,CommandLine | Format-List | Out-String -Width 400");
        if (cdb == null || cdb.isBlank())
            return;
        List<Long> all = new ArrayList<>(List.of(pid));
        ProcessHandle.of(pid).ifPresent(h -> h.descendants().forEach(c -> all.add(c.pid())));
        for (long p : all)
            run(p == pid ? 600 : 120, name + "-threads-" + p + ".txt", cdb, "-pv", "-p", "" + p, "-y",
                    "srv*D:\\sym*https://symbols.mozilla.org/;srv*D:\\sym*https://msdl.microsoft.com/download/symbols", "-c", "~*kc 45;q");
        String log = System.getenv("MOZ_LOG_FILE");
        if (log != null && ! log.isBlank())
            try (var files = Files.list(Paths.get(log).getParent())) {
                for (Path f : files.filter(f -> f.getFileName().toString().contains("." + pid + ".")).toList())
                    Files.copy(f, Paths.get(name + "-" + f.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                System.out.println("  no log: " + e);
            }
        // what the launching thread is at, here in the job's own log as well
        try {
            String threads = Files.readString(Paths.get(name + "-threads-" + pid + ".txt"), StandardCharsets.ISO_8859_1);
            for (String t : threads.split("\\R\\R|(?=\\R\\s*\\.?\\s*\\d+\\s+Id: )"))
                if (t.contains("Launch") || t.contains("CreateProcess"))
                    System.out.println("  [" + what + "] " + t.trim().replaceAll("\\R", " | "));
        } catch (IOException e) {
            System.out.println("  no threads: " + e);
        }
    }

    static void run(int seconds, String out, String... cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(new File(out)).start();
            p.getOutputStream().close();
            if (! p.waitFor(seconds, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                System.out.println("  cut off after " + seconds + " s: " + out);
            }
        } catch (Exception e) {
            System.out.println("  could not run " + cmd[0] + ": " + e);
        }
    }
}
