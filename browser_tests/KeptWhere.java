import peergos.server.Builder;
import peergos.shared.Crypto;
import peergos.shared.NetworkAccess;
import peergos.shared.user.UserContext;

import java.net.URI;
import java.util.*;

/** CI experiment only, never for a pull request: a sign-in is kept in a fresh browser and the page opened again. Where did the
 *  account's data go, and had the page's test of the browser's database answered by then?
 *  KeptWhere.java minutes lanes [engine] */
public class KeptWhere {
    static final Map<String, Integer> counts = new TreeMap<>();
    static final Map<String, List<Long>> times = new TreeMap<>();

    static final java.util.concurrent.atomic.AtomicInteger shown = new java.util.concurrent.atomic.AtomicInteger();

    static synchronized void count(String what) { counts.merge(what, 1, Integer::sum); }
    static synchronized void time(String what, long ms) { times.computeIfAbsent(what, k -> new ArrayList<>()).add(ms); }

    public static void main(String[] a) throws Exception {
        long end = System.currentTimeMillis() + (long) (Double.parseDouble(a[0]) * 60_000L);
        String engine = a.length > 2 ? a[2] : "firefox";
        Server own = Server.start(java.nio.file.Paths.get("..", "server").toAbsolutePath().normalize());
        try {
            Thread[] ts = new Thread[Integer.parseInt(a[1])];
            for (int l = 0; l < ts.length; l++) {
                int lane = l;
                ts[l] = new Thread(() -> {
                    String me = "w" + lane + "x" + (System.currentTimeMillis() % 100000);
                    try {
                        Crypto crypto = Builder.initCrypto();
                        NetworkAccess network = Builder.buildJavaNetworkAccess(URI.create(own.url()).toURL(), false, Optional.empty(), Optional.empty()).join();
                        UserContext.signUp(me, PasswordChangeSignOutTest.PASSWORD, "", network.clear(), crypto).join();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                    while (System.currentTimeMillis() < end)
                        try {
                            one(own.url(), engine, me);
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
            times.forEach((k, v) -> { Collections.sort(v); all.append(k).append(": median ").append(v.get(v.size() / 2)).append(" ms, 95% within ").append(v.get(v.size() * 95 / 100)).append(" ms, most ").append(v.get(v.size() - 1)).append(" ms; "); });
            System.out.println("::notice title=Where::" + all);
            own.close();
        }
        System.exit(0);
    }

    /** Noted in the page, every 5 ms: when the database test had answered, and when the account's data went to localStorage. */
    static final String WATCH = "window.__w = {watching: Math.round(performance.now())}; setInterval(() => {"
            + " if (! window.__w.answered && accountStoreCache && accountStoreCache.isCachingEnabled) window.__w.answered = Math.round(performance.now());"
            + " if (! window.__w.elsewhere && Object.keys(localStorage).some(k => k.startsWith('logindata-'))) window.__w.elsewhere = Math.round(performance.now()); }, 5); return 1;";

    static String where(WebDriver d, String me) {
        d.script("window.__at = null; const s = createStoreIDBKV('account', 'keyval'); getIDBKV('" + me + "', s).then(v => window.__at = v == null ? 'not in the database' : 'in the database', e => window.__at = 'error ' + e); return 1;");
        d.waitForScript("the account's database", "window.__at != null", 20_000);
        return d.script("return window.__at + (Object.keys(localStorage).some(k => k === 'logindata-" + me + "') ? ', in localStorage' : '')") + "";
    }

    static void one(String url, String engine, String me) throws Exception {
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("where-"), true)) {
            d.setWindowRect(1280, 900);
            d.navigate(url + "/");
            d.waitForScript("the sign in form", "!!document.querySelector('input[name=stayLoggedIn]')", 60_000);
            d.script(WATCH);
            d.script("const box = document.querySelector('input[name=stayLoggedIn]'); if (! box.checked) box.click(); return 1;");
            Page.login(d, me, PasswordChangeSignOutTest.PASSWORD);
            long s = System.currentTimeMillis();
            d.script("window.__saved = null; return 1;");
            d.waitForScript("the sign-in to be kept with its salt", "(getRootKeyEntryFromCacheProm()"
                    + ".thenApply(k => window.__saved = k != null && !!k.salt), window.__saved === true)", 60_000);
            String times = String.valueOf(d.script("return JSON.stringify(window.__w)")).replace(String.valueOf((char) 92), "");
            String before = where(d, me);
            d.navigate(url + "/");
            String said = d.waitUntil("the kept sign-in to open or to be refused", () -> {
                Object o = d.scriptQuiet("const t = document.body.innerText; return /upgrade/i.test(t) ? 'opened' : /Couldn.t stay logged in/.test(t) ? 'REFUSED' : null");
                return o == null ? null : String.valueOf(o);
            }, 90_000);
            count(said + ", kept " + before);
            String answered = times.replaceAll(".*\"answered\":(\\d+).*", "$1"), watching = times.replaceAll(".*\"watching\":(\\d+).*", "$1");
            if (answered.matches("\\d+"))
                time(said + ": the database test had answered by", Long.parseLong(answered));
            else
                count(said + ": the database test had not answered when the sign-in was done");
            if (said.equals("REFUSED") || shown.incrementAndGet() <= 3)
                System.out.println("  [where] " + said + ", kept " + before + ", " + times);
        }
    }
}
