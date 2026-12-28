import peergos.server.Builder;
import peergos.shared.Crypto;
import peergos.shared.NetworkAccess;
import peergos.shared.user.UserContext;

import java.net.URI;
import java.util.*;
import java.util.concurrent.*;

/** CI experiment only, never for a pull request: a sign-in is kept, the page is opened again, and that kept sign-in
 *  sometimes never opens in Firefox on Windows. How often, and what the page is waiting for then.
 *  KeptLoop.java minutes lanes [engine] */
public class KeptLoop {
    static final Map<String, Integer> counts = new TreeMap<>();
    static final List<Long> times = new ArrayList<>();
    static int reports = 0;

    static synchronized void count(String what) { counts.merge(what, 1, Integer::sum); }
    static synchronized void time(long ms) { times.add(ms); }

    public static void main(String[] a) throws Exception {
        long end = System.currentTimeMillis() + (long) (Double.parseDouble(a[0]) * 60_000L);
        String engine = a.length > 2 ? a[2] : "firefox";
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
        Server own = Server.start(java.nio.file.Paths.get("..", "server").toAbsolutePath().normalize());
        try {
            Thread[] ts = new Thread[Integer.parseInt(a[1])];
            for (int l = 0; l < ts.length; l++) {
                int lane = l;
                ts[l] = new Thread(() -> {
                    for (int n = 0; System.currentTimeMillis() < end; n++)
                        try {
                            one(own.url(), engine, "p" + lane + "x" + n + "x" + (System.currentTimeMillis() % 100000));
                        } catch (Throwable t) {
                            count("ended early");
                            System.out.println("  ended early: " + String.valueOf(t.getMessage()).lines().findFirst().orElse("") + " " + t.getClass());
                        }
                });
                ts[l].start();
            }
            for (Thread t : ts) t.join();
        } finally {
            StringBuilder all = new StringBuilder();
            counts.forEach((k, v) -> all.append(k).append(" = ").append(v).append("; "));
            Collections.sort(times);
            int n = times.size();
            if (n > 0)
                all.append("opened after: median ").append(times.get(n / 2)).append(" ms, 95% within ").append(times.get(n * 95 / 100)).append(" ms, most ").append(times.get(n - 1)).append(" ms; ");
            System.out.println("::notice title=Kept::" + all);
            own.close();
        }
        System.exit(0);
    }

    static void one(String server, String engine, String me) throws Exception {
        KeptProxy proxy = new KeptProxy(0, URI.create(server));
        proxy.start();
        String url = "http://localhost:" + proxy.port();
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("kept-"), true)) {
            Crypto crypto = Builder.initCrypto();
            NetworkAccess network = Builder.buildJavaNetworkAccess(URI.create(url).toURL(), false, Optional.empty(), Optional.empty()).join();
            UserContext.signUp(me, PasswordChangeSignOutTest.PASSWORD, "", network.clear(), crypto).join();
            d.setWindowRect(1280, 900);
            PasswordChangeSignOutTest.keepSignIn(d, url, me, PasswordChangeSignOutTest.PASSWORD);
            for (int turn = 1; turn <= 3; turn++) {
                proxy.mark();
                long s = System.currentTimeMillis();
                d.navigate(url + "/");
                long there = System.currentTimeMillis() - s;
                boolean open = false;
                while (! open && System.currentTimeMillis() - s < 45_000) {
                    open = Boolean.TRUE.equals(d.scriptQuiet("return /upgrade/i.test(document.body.innerText)"));
                    if (! open) WebDriver.sleep(200);
                }
                count("opening " + turn + ": " + (open ? "opened" : "NOT OPENED in 45 s"));
                if (open) {
                    time(System.currentTimeMillis() - s);
                    continue;
                }
                report(d, proxy, "turn " + turn + ", the page itself came after " + there + " ms");
                for (int i = 0; i < 90 && ! open; i++) {
                    WebDriver.sleep(1000);
                    open = Boolean.TRUE.equals(d.scriptQuiet("return /upgrade/i.test(document.body.innerText)"));
                }
                count("  and later: " + (open ? "it opened after all" : "never"));
                if (! open)
                    System.out.println("  [kept] still not open after " + (System.currentTimeMillis() - s) / 1000 + " s; waiting for: " + proxy.waiting());
                return;
            }
        } finally {
            proxy.stop();
        }
    }

    static void report(WebDriver d, KeptProxy proxy, String when) {
        synchronized (KeptLoop.class) {
            if (++reports > 12) return;
        }
        StringBuilder r = new StringBuilder("  [kept] " + when);
        r.append("\n    page: ").append(d.scriptQuiet("return document.readyState + ' ' + location.href + ' | ' + document.body.innerText.replace(/\\s+/g, ' ').slice(0, 300)"));
        r.append("\n    sign-in: ").append(d.scriptQuiet("const all = []; for (const e of document.querySelectorAll('*')) { const v = e.__vue__; if (v && v.$data && 'autoLoggingIn' in v.$data) all.push(JSON.stringify({auto: v.autoLoggingIn, logging: v.isLoggingIn, network: !!v.network})); } return all.join(' ')"));
        r.append("\n    service worker: ").append(d.scriptQuiet("return navigator.serviceWorker ? 'controller ' + (navigator.serviceWorker.controller ? navigator.serviceWorker.controller.state : 'none') : 'no service workers'"));
        r.append("\n    asked of the server: ").append(proxy.seen());
        r.append("\n    no answer yet: ").append(proxy.waiting());
        r.append("\n    last things loaded: ").append(d.scriptQuiet("return performance.getEntriesByType('resource').slice(-14).map(e => Math.round(e.startTime) + '+' + Math.round(e.duration) + ' ' + e.name.replace(location.origin, '').slice(0, 90)).join('\\n        ')"));
        // the browser's own database, asked again now
        d.scriptQuiet("window.__db = []; const say = (n, s) => window.__db.push(n + ': ' + s + ' at ' + Math.round(performance.now()));"
                + " for (const name of ['IsPBMode', 'rootKey', 'account']) { say(name, 'asked'); const o = indexedDB.open(name); o.onsuccess = () => { say(name, 'open'); o.result.close(); }; o.onerror = () => say(name, 'error ' + o.error); o.onblocked = () => say(name, 'blocked'); }"
                + " fetch('/index.html?again').then(x => say('a fetch', x.status), e => say('a fetch', e)); navigator.serviceWorker && navigator.serviceWorker.getRegistrations().then(l => say('service workers', l.map(x => [x.installing, x.waiting, x.active].map(w => w ? w.state : '-').join('/')).join()));"
                + " return 1;");
        WebDriver.sleep(6000);
        r.append("\n    asked again now: ").append(d.scriptQuiet("return window.__db.join('; ')"));
        if (d instanceof MarionetteDriver)
            try {
                r.append("\n    processes: ").append(((MarionetteDriver) d).chromeScript("return ChromeUtils.requestProcInfo().then(i => i.children.map(c => c.type + (c.origin ? ' ' + c.origin : '')).sort().join(', '));"));
            } catch (RuntimeException e) {
                r.append("\n    processes: ").append(e.getMessage());
            }
        System.out.println(r);
    }
}
