import java.nio.file.*;
import java.util.*;

/** The way tests leave the app's page, over and over: about:blank against a plain page of the same server, by turns.
 *  How often does each never arrive?  LeaveLoop.java engine rounds */
public class LeaveLoop {
    public static void main(String[] a) throws Exception {
        String engine = a[0];
        int rounds = Integer.parseInt(a[1]);
        Server own = Server.start(Paths.get("..", "server").toAbsolutePath().normalize());
        int[] tried = new int[2], hung = new int[2];
        long[] took = new long[2];
        String[] names = {"about:blank", "a page of the server"};
        long end = System.currentTimeMillis() + 45 * 60_000L;
        try {
            int lanes = 2;
            Thread[] ts = new Thread[lanes];
            for (int l = 0; l < lanes; l++) {
                int lane = l;
                ts[l] = new Thread(() -> {
                    try { lane(engine, rounds, lane, own.url(), names, tried, hung, took, end); }
                    catch (Throwable t) { System.out.println("::warning::lane " + lane + " ended early: " + t); t.printStackTrace(); }
                });
                ts[l].start();
            }
            for (Thread t : ts) t.join();
        } finally {
            for (int i = 0; i < 2; i++)
                System.out.println("::notice title=" + names[i] + "::tried " + tried[i] + ", never arrived " + hung[i] + ", " + (tried[i] == 0 ? 0 : took[i] / Math.max(1, tried[i] - hung[i])) + " ms on average");
            own.close();
        }
        System.exit(0);
    }

    static void lane(String engine, int rounds, int lane, String url, String[] names, int[] tried, int[] hung, long[] took, long end) throws Exception {
        WebDriver d = null;
        int used = 0;
        for (int i = 0; i < rounds && System.currentTimeMillis() < end; i++) {
            // a test's browser is a young one: a new one every few rounds
            if (d == null || used >= 4) {
                if (d != null) try { d.close(); } catch (RuntimeException e) {}
                d = Browsers.launch(Browsers.engine(engine), Temp.directory("leave-"), true);
                used = 0;
            }
            used++;
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 120_000);
            int way = (i + lane) % 2;
            WebDriver b = d;
            Thread go = new Thread(() -> { try { b.navigate(way == 0 ? "about:blank" : url + "/privacy.html"); } catch (RuntimeException e) {} });
            go.setDaemon(true);
            long s = System.currentTimeMillis();
            go.start();
            go.join(60_000);
            boolean lost = go.isAlive();
            synchronized (tried) { tried[way]++; if (lost) hung[way]++; else took[way] += System.currentTimeMillis() - s; }
            if (lost) {
                System.out.println("  lane " + lane + ", round " + i + ": " + names[way] + " had not arrived after a minute");
                // this browser is done for: its close waits for the load, so it is left to the end
                Thread bye = new Thread(() -> { try { b.close(); } catch (RuntimeException e) {} });
                bye.setDaemon(true); bye.start(); bye.join(20_000);
                d = null;
            } else if (i % 20 == 0)
                System.out.println("  lane " + lane + ", round " + i + ": " + names[way] + " in " + (System.currentTimeMillis() - s) + " ms");
        }
        if (d != null) d.close();
    }
}
