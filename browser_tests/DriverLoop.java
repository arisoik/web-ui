import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/** CI experiment only, never for a pull request: with the driver that replaces a browser without a spare process,
 *  does a page still hang after the first one? DriverLoop.java minutes lanes */
public class DriverLoop {
    static final Map<String, Integer> counts = new TreeMap<>();
    static final List<Long> spare = new ArrayList<>();
    static final Pattern FOUND = Pattern.compile("SPARE true after (\\d+) ms");

    static synchronized void count(String what) { counts.merge(what, 1, Integer::sum); }

    /** What the driver prints, counted on its way out. */
    static synchronized void said(String line) {
        Matcher m = FOUND.matcher(line);
        if (m.find()) spare.add(Long.parseLong(m.group(1)));
        else if (line.contains("has no spare process")) count("replaced: no spare process");
        else if (line.contains("starting a fresh browser for it")) count("replaced: first page lost");
        else if (line.contains("came up with no window")) count("replaced: no window");
    }

    public static void main(String[] a) throws Exception {
        long end = System.currentTimeMillis() + Integer.parseInt(a[0]) * 60_000L;
        PrintStream real = System.out;
        System.setOut(new PrintStream(real, true, "UTF-8") {
            @Override public void println(String s) { said(String.valueOf(s)); super.println(s); }
        });
        Server own = Server.start(Paths.get("..", "server").toAbsolutePath().normalize());
        try {
            Thread[] ts = new Thread[Integer.parseInt(a[1])];
            for (int l = 0; l < ts.length; l++) {
                ts[l] = new Thread(() -> {
                    while (System.currentTimeMillis() < end)
                        try {
                            browser(own.url());
                        } catch (Throwable t) {
                            count("a browser ended early");
                            System.out.println("  ended early: " + String.valueOf(t.getMessage()).lines().findFirst().orElse("") + " " + t.getClass());
                        }
                });
                ts[l].start();
            }
            for (Thread t : ts) t.join();
        } finally {
            StringBuilder all = new StringBuilder();
            counts.forEach((k, v) -> all.append(k).append(" = ").append(v).append("; "));
            Collections.sort(spare);
            int n = spare.size();
            if (n > 0)
                all.append("spare process after: median ").append(spare.get(n / 2)).append(" ms, 95% within ").append(spare.get(n * 95 / 100))
                        .append(" ms, 99% within ").append(spare.get(n * 99 / 100)).append(" ms, most ").append(spare.get(n - 1)).append(" ms; ");
            System.out.println("::notice title=Stalls::" + all);
            own.close();
        }
        System.exit(0);
    }

    static void browser(String url) throws Exception {
        MarionetteDriver d = (MarionetteDriver) Browsers.launch(Browsers.engine("firefox"), Temp.directory("stall-"), true);
        boolean stuck = false;
        try {
            count("browsers");
            d.navigate(url + "/");
            for (int turn = 1; turn <= 2; turn++) {
                d.waitForScript("login form", "document.querySelector('input[name=username]')", 120_000);
                stuck = ! within(40_000, () -> d.navigate("about:blank"));
                count("leaving " + turn + ": " + (stuck ? "HUNG" : "arrived"));
                if (stuck) return;
                stuck = ! within(50_000, () -> d.navigate(url + "/"));
                count("coming back " + turn + ": " + (stuck ? "HUNG" : "arrived"));
                if (stuck) return;
            }
        } finally {
            if (! stuck)
                d.close();
            else
                kill();
        }
    }

    static boolean within(long ms, Runnable r) throws InterruptedException {
        Thread go = new Thread(() -> { try { r.run(); } catch (RuntimeException e) { /* the caller looks at the time */ } });
        go.setDaemon(true);
        go.start();
        go.join(ms);
        return ! go.isAlive();
    }

    /** A hung browser's driver is still waiting on it, so it can't be closed: all of this run's old ones are ended. */
    static void kill() {
        long now = System.currentTimeMillis();
        ProcessHandle.allProcesses().filter(h -> h.info().command().orElse("").toLowerCase().contains("firefox"))
                .filter(h -> h.info().startInstant().map(s -> now - s.toEpochMilli() > 300_000).orElse(false))
                .forEach(ProcessHandle::destroyForcibly);
    }
}
