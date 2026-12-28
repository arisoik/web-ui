import java.nio.file.*;
import java.util.*;

/** CI experiment only, never for a pull request: in fresh Firefoxes that got through the driver's check of their first
 *  processes, how often does an app's frame never come, or a markdown page stay empty after its link was followed, and
 *  what does the browser look like then?
 *  AppLoop.java minutes lanes */
public class AppLoop {
    static final List<String> APPS = List.of("probeone", "probetwo", "probethree");
    static final String FOLDER = "pages";
    static final Map<String, Integer> counts = new TreeMap<>();
    static final Map<String, List<Long>> times = new TreeMap<>();
    static int reports = 0, healthy = 0;

    static synchronized void count(String what) { counts.merge(what, 1, Integer::sum); }
    static synchronized void time(String what, long ms) { times.computeIfAbsent(what, k -> new ArrayList<>()).add(ms); }
    static synchronized boolean firstHealthy() { return healthy++ == 0; }
    static synchronized boolean mayReport() { return ++reports <= 10; }

    public static void main(String[] a) throws Exception {
        long end = System.currentTimeMillis() + (long) (Double.parseDouble(a[0]) * 60_000L);
        java.io.PrintStream real = System.out;
        System.setOut(new java.io.PrintStream(real, true, "UTF-8") {
            @Override public void println(String s) {
                String line = String.valueOf(s);
                if (line.contains("came up unusable")) count("driver replaced one at its launch");
                else if (line.contains("starting a fresh browser for it")) count("driver replaced one: first page lost");
                super.println(s);
            }
        });
        Path jar = Paths.get("..", "server").toAbsolutePath().normalize();
        Server own = Server.start(jar);
        try {
            Fixtures.Account me = Fixtures.account(own.url());
            Path files = Temp.directory("apploop-files-");
            Path page = Files.writeString(files.resolve("page.md"), "# a page\n");
            Path next = Files.writeString(files.resolve("next.md"), "# the next page\n\n[a page](page.md)\n");
            Fixtures.uploadInto(jar.resolve("Peergos.jar"), own.url(), me.name(), me.password(), FOLDER, List.of(page, next));
            Fixtures.installHtmlViewerApp(jar.resolve("Peergos.jar"), own.url(), me.name(), me.password());
            Path index = files.resolve("index.html");
            Files.writeString(index, "<!doctype html><html><head><meta charset=\"utf-8\"></head><body><pre id=\"result\">ready</pre></body></html>");
            for (String app : APPS) {
                Path manifest = Files.createDirectories(files.resolve(app)).resolve("peergos-app.json");
                Files.writeString(manifest, "{\"displayName\": \"" + app + "\", \"name\": \"" + app + "\", \"description\": \"a probe\","
                        + " \"version\": \"1.0.0\", \"author\": \"tester\", \"launchable\": true, \"folderAction\": false, \"permissions\": []}");
                Fixtures.commands(jar.resolve("Peergos.jar"), own.url(), me.name(), me.password(), "cd .apps", "mkdir " + app, "cd " + app,
                        "put " + manifest.toAbsolutePath(), "mkdir assets", "cd assets", "put " + index.toAbsolutePath());
            }
            Thread[] ts = new Thread[Integer.parseInt(a[1])];
            for (int l = 0; l < ts.length; l++) {
                ts[l] = new Thread(() -> {
                    while (System.currentTimeMillis() < end)
                        try {
                            browser(own.url(), me);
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
            System.out.println("::notice title=Apps::" + all);
            own.close();
        }
        System.exit(0);
    }

    static void browser(String url, Fixtures.Account me) throws Exception {
        WebDriver d = Browsers.launch(Browsers.engine("firefox"), Temp.directory("al-"), true);
        try {
            count("browsers");
            d.setWindowRect(1280, 900);
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 120_000);
            Page.login(d, me.name(), me.password());
            count("signed in");
            Page.gotoView(d, "Launcher", "launchAppFromUI", "__launcher");
            for (int n = 0; n < APPS.size(); n++) {
                String app = APPS.get(n);
                d.waitForScript("the app to be installed", "window.__launcher.appsList.some(a => a.name === '" + app + "')", 60_000);
                boolean up = open(d, app, 40_000);
                count("app " + (n + 1) + (up ? " came" : " NEVER CAME in 40 s"));
                if (! up) {
                    if (mayReport()) {
                        System.out.println("  [app] " + app + " never came\n    in its frame: " + outer(d) + "\n    the page says: " + toasts(d) + "\n" + ((MarionetteDriver) d).loadReport());
                        System.out.println("  [app] a process started now: " + starts((MarionetteDriver) d));
                    }
                    long s = System.currentTimeMillis();
                    boolean later = false;
                    while (! later && System.currentTimeMillis() - s < 60_000) { later = "ready".equals(inner(d)); if (! later) WebDriver.sleep(500); }
                    count("  it " + (later ? "came later, within another minute" : "didn't come in another minute"));
                    close(d);
                    count("  the same app opened again " + (open(d, app, 40_000) ? "came" : "NEVER CAME"));
                    close(d);
                    count("  another app after it " + (open(d, APPS.get((n + 1) % APPS.size()), 40_000) ? "came" : "NEVER CAME"));
                    return;
                }
                if (n == 0 && firstHealthy())
                    System.out.println("  [app] for comparison, one that came\n    in its frame: " + outer(d) + "\n" + ((MarionetteDriver) d).loadReport());
                close(d);
            }
            Page.gotoDrive(d);
            Page.openPath(d, "/" + me.name() + "/" + FOLDER, FOLDER);
            Page.waitForInDrive(d, "next.md", 60_000);
            d.script("const v = window.__drive; v.selectedFiles = v.files.filter(f => f.getName() === 'next.md'); v.openFile(); return 1;");
            if (! text(d, "the next page", 45_000)) {
                count("markdown, opened from the drive: text NEVER CAME in 45 s");
                pageReport(d, "opened from the drive");
                return;
            }
            count("markdown, opened from the drive: text came");
            for (int turn = 1; turn <= 4; turn++) {
                watch(d);
                d.switchToFrame("#md-editor");
                d.script("document.querySelector('a').click(); return 1;");
                d.switchToTop();
                boolean came = text(d, "a page", 45_000);
                Map<String, Long> t = seen(d);
                count("markdown, a link followed: text " + (came ? "came" : "NEVER CAME in 45 s"));
                Long shown = t.get("shown"), rendered = t.get("rendered");
                if (rendered != null) time("markdown rendered", rendered);
                if (shown != null) time("markdown shown", shown);
                if (shown != null && (rendered == null || rendered > shown + 50))
                    count("markdown, a link followed: shown EMPTY first");
                if (shown != null && (rendered == null || rendered > shown + 50) || ! came) {
                    System.out.println("  [md] turn " + turn + " " + t);
                    if (mayReport()) pageReport(d, "a link followed");
                }
                if (! came) return;
                d.script("history.back(); return 1;");
                if (! text(d, "the next page", 45_000)) {
                    count("markdown, Back: text NEVER CAME in 45 s");
                    pageReport(d, "Back");
                    return;
                }
            }
        } finally {
            d.close();
        }
    }

    static boolean open(WebDriver d, String app, long limit) {
        long s = System.currentTimeMillis();
        d.script("window.__launcher.launchApp('" + app + "'); return 1;");
        while (System.currentTimeMillis() - s < limit) {
            if ("ready".equals(inner(d))) {
                time("an app", System.currentTimeMillis() - s);
                return true;
            }
            WebDriver.sleep(200);
        }
        return false;
    }

    static void close(WebDriver d) {
        d.script("window.__launcher.closeAppSandbox(); return 1;");
        d.waitForScript("the app closed", "! document.querySelector('#sandboxId')", 30_000);
    }

    static String inner(WebDriver d) {
        try {
            d.switchToFrame("#sandboxId");
            d.switchToFrame("#appSandboxId");
            return String.valueOf(d.script("const r = document.getElementById('result'); return r ? r.textContent : '';"));
        } catch (RuntimeException e) {
            return "";
        } finally {
            d.switchToTop();
        }
    }

    /** How far the app's own frame got: is it there, was it told what to show, has it a page for its service worker, and an address for the app */
    static String outer(WebDriver d) {
        try {
            d.switchToFrame("#sandboxId");
            return String.valueOf(d.script("const f = document.getElementById('appSandboxId'), m = document.querySelector('iframe[hidden]');"
                    + " return JSON.stringify({url: location.href.slice(0, 120), ready: document.readyState, told: !! window.lastLoadParams, app: f ? f.src.slice(0, 160) : 'no frame',"
                    + " worker: m ? (m.contentDocument ? m.contentDocument.URL + ' ' + m.contentDocument.readyState : 'no document') : 'no frame',"
                    + " controller: navigator.serviceWorker && navigator.serviceWorker.controller ? navigator.serviceWorker.controller.state : 'none', now: Math.round(performance.now()),"
                    + " loaded: performance.getEntriesByType('resource').map(e => Math.round(e.startTime) + '+' + Math.round(e.duration) + ' ' + e.name.replace(location.origin, '').slice(0, 60))})"));
        } catch (RuntimeException e) {
            return "can't enter it: " + String.valueOf(e.getMessage()).lines().findFirst().orElse("");
        } finally {
            d.switchToTop();
        }
    }

    static String toasts(WebDriver d) {
        return String.valueOf(d.scriptQuiet("return [...document.querySelectorAll('.Vue-Toastification__toast')].map(t => t.textContent.trim()).join(' / ')"));
    }

    static String spare(MarionetteDriver d) {
        return String.valueOf(d.chromeScript("return ChromeUtils.requestProcInfo().then(i => i.children.filter(c => c.type === 'preallocated').map(c => c.childID).join());"));
    }

    static String starts(MarionetteDriver d) {
        String before = spare(d);
        d.chromeScript("gBrowser.addTab('about:blank', {triggeringPrincipal: Services.scriptSecurityManager.getSystemPrincipal(), inBackground: true, skipAnimation: true});");
        long s = System.currentTimeMillis();
        while (System.currentTimeMillis() - s < 15_000) {
            String now = spare(d);
            if (! now.isEmpty() && ! now.equals(before)) {
                count("  and it could still start a process");
                return "yes, after " + (System.currentTimeMillis() - s) + " ms (spare before: " + before + ")";
            }
            WebDriver.sleep(50);
        }
        count("  and it could NOT start another process");
        return "NO, not in 15 s (spare before: '" + before + "')";
    }

    /** Waits for the markdown page's heading in the newest frame. */
    static boolean text(WebDriver d, String heading, long limit) {
        long s = System.currentTimeMillis();
        while (System.currentTimeMillis() - s < limit) {
            try {
                d.switchToFrame("#md-editor");
                if (heading.equals(d.script("const h = document.querySelector('h1'); return h ? h.textContent : '';")))
                    return true;
            } catch (RuntimeException e) {
                // no frame yet, or replaced as we looked
            } finally {
                d.switchToTop();
            }
            WebDriver.sleep(100);
        }
        return false;
    }

    /** Notes when the next page's title, frame and messages come, and when that frame is shown. */
    static void watch(WebDriver d) {
        d.script("window.__t = {}; const t0 = performance.now(); const say = k => { if (! (k in window.__t)) window.__t[k] = Math.round(performance.now() - t0); };"
                + " if (window.__heard) window.removeEventListener('message', window.__heard);"
                + " window.__heard = e => { if (e.data && e.data.action && e.data.action !== 'navigateTo') say(e.data.action); }; window.addEventListener('message', window.__heard);"
                + " const old = document.querySelector('#md-editor'); clearInterval(window.__watch); window.__watch = setInterval(() => {"
                + " const f = document.querySelector('#md-editor'), h = document.querySelector('.pg-viewer__title'); if (h && h.textContent === 'page.md') say('title');"
                + " if (f && f !== old) { say('frame'); if (f.style.visibility !== 'hidden') { say('shown'); clearInterval(window.__watch); } } }, 10); return 1;");
    }

    static Map<String, Long> seen(WebDriver d) {
        Map<String, Long> all = new LinkedHashMap<>();
        for (String part : String.valueOf(d.script("return Object.entries(window.__t).map(e => e.join('=')).join(' ')")).split(" "))
            if (part.contains("="))
                all.put(part.split("=")[0], Long.parseLong(part.split("=")[1]));
        return all;
    }

    static void pageReport(WebDriver d, String when) {
        String in;
        try {
            d.switchToFrame("#md-editor");
            in = String.valueOf(d.script("const s = document.getElementById('sanitized'), m = window.MathJax || {};"
                    + " return JSON.stringify({url: location.href, ready: document.readyState, text: s ? s.innerHTML.length : -1, mathjax: typeof m.typesetPromise, version: m.version || '', now: Math.round(performance.now()),"
                    + " controller: navigator.serviceWorker.controller ? navigator.serviceWorker.controller.state : 'none',"
                    + " loaded: performance.getEntriesByType('resource').map(e => Math.round(e.startTime) + '+' + Math.round(e.duration) + ' ' + (e.responseStatus || '') + ' ' + e.name.replace(location.origin, '').slice(-40))})"));
        } catch (RuntimeException e) {
            in = "can't enter it: " + String.valueOf(e.getMessage()).lines().findFirst().orElse("");
        } finally {
            d.switchToTop();
        }
        System.out.println("  [md] " + when + "\n    in its frame: " + in + "\n    the page says: " + toasts(d) + "\n" + ((MarionetteDriver) d).loadReport());
    }
}
