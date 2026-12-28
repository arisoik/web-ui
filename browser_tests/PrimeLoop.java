import java.nio.file.*;
import java.util.*;

/** CI experiment only, never for a pull request: a fresh Firefox is made to start processes one after another before any
 *  page is asked of it. At which of them does one get lost, and does a browser that got through still hang on a page later?
 *  PrimeLoop.java minutes lanes starts */
public class PrimeLoop {
    static final Map<String, Integer> counts = new TreeMap<>();
    static final Map<String, List<Long>> times = new TreeMap<>();

    static synchronized void count(String what) { counts.merge(what, 1, Integer::sum); }
    static synchronized void time(String what, long ms) { times.computeIfAbsent(what, k -> new ArrayList<>()).add(ms); }

    public static void main(String[] a) throws Exception {
        long end = System.currentTimeMillis() + (long) (Double.parseDouble(a[0]) * 60_000L);
        int starts = Integer.parseInt(a[2]);
        java.io.PrintStream real = System.out;
        System.setOut(new java.io.PrintStream(real, true, "UTF-8") {
            @Override public void println(String s) {
                String line = String.valueOf(s);
                if (line.contains("has no spare process")) count("driver replaced one: no spare process after its first page");
                else if (line.contains("starting a fresh browser for it")) count("driver replaced one: first page lost");
                else if (line.contains("came up with no window")) count("driver replaced one: no window");
                super.println(s);
            }
        });
        Server own = Server.start(Paths.get("..", "server").toAbsolutePath().normalize());
        try {
            Thread[] ts = new Thread[Integer.parseInt(a[1])];
            for (int l = 0; l < ts.length; l++) {
                ts[l] = new Thread(() -> {
                    while (System.currentTimeMillis() < end)
                        try {
                            browser(own.url(), starts);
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
            times.forEach((k, v) -> { Collections.sort(v); all.append(k).append(": median ").append(v.get(v.size() / 2)).append(" ms, 95% within ").append(v.get(v.size() * 95 / 100)).append(" ms, most ").append(v.get(v.size() - 1)).append(" ms; "); });
            System.out.println("::notice title=Prime::" + all);
            own.close();
        }
        System.exit(0);
    }

    static String kinds(MarionetteDriver d) {
        return String.valueOf(d.chromeScript("return ChromeUtils.requestProcInfo().then(i => i.children.map(c => c.type).sort().join(' '));"));
    }

    /** The child id of the spare process, or "" while there is none. */
    static String spare(MarionetteDriver d) {
        return String.valueOf(d.chromeScript("return ChromeUtils.requestProcInfo().then(i => i.children.filter(c => c.type === 'preallocated').map(c => c.childID).join());"));
    }

    static void browser(String url, int starts) throws Exception {
        MarionetteDriver d = (MarionetteDriver) Browsers.launch(Browsers.engine("firefox"), Temp.directory("prime-"), true);
        boolean stuck = false;
        try {
            count("browsers");
            long s = System.currentTimeMillis();
            String last = "";
            for (int n = 1; n <= starts; n++) {
                long t = System.currentTimeMillis();
                String now = spare(d);
                while ((now.isEmpty() || now.equals(last)) && System.currentTimeMillis() - t < 20_000) {
                    WebDriver.sleep(20);
                    now = spare(d);
                }
                if (now.isEmpty() || now.equals(last)) {
                    String kinds = kinds(d);
                    count("start " + n + ": NO new spare process in 20 s" + (now.isEmpty() ? "" : ", the old one is still there"));
                    System.out.println("  start " + n + ", no new spare process, only " + kinds);
                    // is it the kind of browser that never loads its first page, or its next?
                    stuck = ! within(40_000, () -> d.navigate(url + "/?after"));
                    count("  start " + n + " had no spare, then the page " + (stuck ? "HUNG" : "came"));
                    if (! stuck) {
                        stuck = ! within(40_000, () -> d.navigate("about:blank"));
                        count("  start " + n + " had no spare, then leaving " + (stuck ? "HUNG" : "arrived"));
                    }
                    return;
                }
                time("spare " + n, System.currentTimeMillis() - t);
                last = now;
                // a tab of its own takes it, and the browser is due to start the next
                d.chromeScript("gBrowser.addTab('about:blank', {triggeringPrincipal: Services.scriptSecurityManager.getSystemPrincipal(), inBackground: true, skipAnimation: true});");
            }
            d.chromeScript("for (const t of [...gBrowser.tabs]) if (t !== gBrowser.selectedTab) gBrowser.removeTab(t, {animate: false});");
            time("all " + starts + " starts", System.currentTimeMillis() - s);
            count("got through " + starts + " starts");
            stuck = ! within(50_000, () -> d.navigate(url + "/"));
            count("then the first page " + (stuck ? "HUNG" : "came"));
            for (int turn = 1; turn <= 3 && ! stuck; turn++) {
                d.waitForScript("login form", "document.querySelector('input[name=username]')", 120_000);
                stuck = ! within(40_000, () -> d.navigate("about:blank"));
                count("then leaving " + turn + " " + (stuck ? "HUNG" : "arrived"));
                if (stuck) return;
                stuck = ! within(50_000, () -> d.navigate(url + "/"));
                count("then coming back " + turn + " " + (stuck ? "HUNG" : "arrived"));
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
                .filter(h -> h.info().startInstant().map(x -> now - x.toEpochMilli() > 300_000).orElse(false))
                .forEach(ProcessHandle::destroyForcibly);
    }
}
