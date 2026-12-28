import peergos.server.Builder;
import peergos.shared.*;
import peergos.shared.user.*;
import peergos.shared.user.fs.*;

import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;
import java.util.zip.GZIPOutputStream;

/** CI experiment only, never for a pull request: an upload cancelled part way beside the test that runs next to it in the
 *  suite, with every request written down by the page and by the proxy. A request that takes over 15 s is looked for where it
 *  is stuck: in the page, in the proxy, or in the server.
 *  CancelTrace.java engine minutes beside(true|false) */
public class CancelTrace {
    static final int SIZE = 120 * 1024 * 1024;
    static final Map<String, Integer> counts = new TreeMap<>();
    static final Path odd = Paths.get(System.getenv().getOrDefault("ODD_DIR", "odd")).toAbsolutePath();
    static final String mozDir = System.getenv("MOZ_DIR");
    static long requests = 0, slow = 0;

    static synchronized void count(String what) { counts.merge(what, 1, Integer::sum); }

    static final String HOOK = "window.__x = []; const P = XMLHttpRequest.prototype, o = P.open, s = P.send;"
            + "P.open = function(m, u) { this.__u = m + ' ' + String(u).replace(/[?].*/, '').replace(/^.*?[/]{2}[^/]*/, ''); return o.apply(this, arguments); };"
            + "P.send = function(b) { const r = {u: this.__u, at: Date.now(), size: b ? (b.byteLength || b.length || 0) : 0, limit: this.timeout}; window.__x.push(r);"
            + "  this.addEventListener('readystatechange', () => { r['s' + this.readyState] = Date.now() - r.at; });"
            + "  this.upload.addEventListener('loadend', () => { r.up = Date.now() - r.at; });"
            + "  for (const e of ['load', 'error', 'abort', 'timeout']) this.addEventListener(e, () => { r.end = e + ' ' + this.status; r.took = Date.now() - r.at; });"
            + "  return s.apply(this, arguments); }; return 1;";

    static final String LATE = "return JSON.stringify(window.__x.filter(r => (r.took === undefined ? Date.now() - r.at : r.took) > 15000))";

    public static void main(String[] a) throws Exception {
        String engine = a[0];
        long end = System.currentTimeMillis() + (long) (Double.parseDouble(a[1]) * 60_000L);
        Files.createDirectories(odd);
        Path serverDir = Paths.get("..", "server").toAbsolutePath().normalize();
        Server own = Server.start(serverDir);
        Path source = Fixtures.patternFile("cancelled.bin", SIZE);
        try {
            Thread beside = new Thread(() -> {
                while (System.currentTimeMillis() < end)
                    try {
                        HexViewerTest.run(new String[] {engine, own.url()});
                        count("neighbour passed");
                    } catch (Throwable t) {
                        count("neighbour failed");
                        System.out.println("  neighbour: " + String.valueOf(t.getMessage()).lines().findFirst().orElse(""));
                    }
            });
            if (Boolean.parseBoolean(a[2])) beside.start();
            for (int n = 1; System.currentTimeMillis() < end; n++)
                try {
                    round(n, engine, own.url(), source);
                } catch (Throwable t) {
                    count("round ended early");
                    System.out.println("  round " + n + " ended early: " + String.valueOf(t.getMessage()).lines().findFirst().orElse("") + " " + t.getClass());
                }
            if (Boolean.parseBoolean(a[2])) beside.join();
        } finally {
            System.out.println("::notice title=Trace " + engine + (mozDir == null ? "" : " with firefox's log") + "::" + counts + "; " + requests + " requests, " + slow + " over 15 s");
            own.close();
        }
        System.exit(0);
    }

    static void round(int n, String engine, String upstream, Path source) throws Exception {
        Fixtures.Account me = Fixtures.account(upstream);
        Proxy proxy = new Proxy(0, URI.create(upstream));
        proxy.start();
        Proxy.trace.clear();
        boolean strange = false;
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("cl-"), true)) {
            d.navigate("http://localhost:" + proxy.port() + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 120_000);
            d.script(HOOK);
            Page.login(d, me.name(), me.password());
            Page.gotoDrive(d);
            d.script("const p = Object.getPrototypeOf(window.__drive.currentDir), own = p.uploadSubtree;"
                    + "p.uploadSubtree = function() { const f = own.apply(this, arguments);"
                    + "  f.thenApply(r => { window.__ended = {at: Date.now(), as: 'DONE'}; return r; });"
                    + "  f.exceptionally(t => { window.__ended = {at: Date.now(), as: String(t && t.getMessage ? t.getMessage() : t)}; return null; });"
                    + "  return f; }; return 1;");
            proxy.configure(150, 0, 0);
            CancelUploadTest.upload(d, engine, source, "cancelled.bin", SIZE);
            d.waitForScript("the upload to be part way",
                    "(() => { const bar = document.querySelector('.Vue-Toastification__toast .progress__bar span');"
                            + " return bar != null && parseFloat(bar.style.width) >= 10 && !!document.querySelector('.progress__cancel'); })()", 300_000);
            WebDriver.sleep(ThreadLocalRandom.current().nextLong(0, 4_000));
            String at = String.valueOf(d.script("window.__clicked = Date.now(); return document.querySelector('.progress__bar span').style.width"));
            d.click(d.find(".progress__cancel"));
            d.waitForScript("the cancelled message",
                    "[...document.querySelectorAll('.Vue-Toastification__toast')].some(t => t.innerText.includes('Upload cancelled'))", 30_000);
            proxy.configure(0, 0, 0);
            String ended = null, late = "[]";
            for (long s = System.currentTimeMillis(); ended == null && System.currentTimeMillis() - s < 240_000; WebDriver.sleep(200)) {
                Object e = d.scriptQuiet("return window.__ended ? (window.__ended.at - window.__clicked) + ' ' + window.__ended.as : null");
                ended = e == null ? null : String.valueOf(e);
                if (! strange) {
                    late = String.valueOf(d.scriptQuiet(LATE));
                    if (! late.equals("[]") && ! late.equals("null")) {
                        strange = true;
                        System.out.println("  [late] round " + n + ", clicked " + d.scriptQuiet("return window.__clicked") + ": " + late);
                        where(n, proxy.port(), upstream);
                    }
                }
            }
            List<String> open = open(upstream, me);
            String line = "  [cancel] " + n + " at " + at + ": " + (ended == null ? "NOT ENDED in 240 s" : ended.replaceFirst(" ", " ms, ")) + "; left open " + open;
            if (! open.isEmpty()) {
                WebDriver.sleep(30_000);
                line += "; 30 s later " + open(upstream, me);
            }
            System.out.println(line);
            Object all = d.scriptQuiet("return window.__x.length");
            requests += all == null ? 0 : Long.parseLong(String.valueOf(all).replaceAll("[.].*", ""));
            late = String.valueOf(d.scriptQuiet(LATE));
            if (! late.equals("[]") && ! late.equals("null")) {
                slow += late.split("\"at\"|\\\\\"at").length - 1;
                strange = true;
                System.out.println("  [slow] round " + n + ": " + late);
                Files.writeString(odd.resolve(n + "-page.json"), String.valueOf(d.scriptQuiet("return JSON.stringify({clicked: window.__clicked, ended: window.__ended, x: window.__x})")));
                Files.write(odd.resolve(n + "-proxy.txt"), new ArrayList<>(Proxy.trace));
                unanswered();
            }
            count(ended == null ? "never ended" : ended.contains("Upload cancelled!") ? "ended as it should" : "ENDED OTHERWISE");
            count(open.isEmpty() ? "nothing left" : "LEFT OPEN");
        } finally {
            proxy.stop();
            browserLogs(n, proxy.port(), strange);
        }
    }

    /** What the proxy got and hasn't answered, or took over 10 s for. */
    static void unanswered() {
        Map<String, List<String>> by = new LinkedHashMap<>();
        for (String t : Proxy.trace) by.computeIfAbsent(t.split(" ")[1], k -> new ArrayList<>()).add(t);
        for (List<String> r : by.values()) {
            long first = Long.parseLong(r.get(0).split(" ")[0]), last = Long.parseLong(r.get(r.size() - 1).split(" ")[0]);
            boolean done = r.get(r.size() - 1).contains(" done");
            if (! done || last - first > 10_000) System.out.println("  [proxy] " + (done ? "" : "NOT ANSWERED ") + r);
        }
    }

    static void where(int n, int proxyPort, String upstream) throws Exception {
        unanswered();
        List<String> own = new ArrayList<>();
        Thread.getAllStackTraces().forEach((t, s) -> {
            String all = Arrays.stream(s).map(e -> "    " + e).collect(Collectors.joining("\n"));
            if (all.contains("Proxy.") || all.contains("jdk.internal.net.http") || all.contains("httpserver"))
                own.add(t.getName() + " " + t.getState() + "\n" + all);
        });
        Files.write(odd.resolve(n + "-own-threads.txt"), own);
        for (ProcessHandle p : ProcessHandle.current().children().filter(h -> h.info().command().orElse("").contains("java")).toList()) {
            String dump = run(Paths.get(System.getProperty("java.home"), "bin", "jstack").toString(), String.valueOf(p.pid()));
            Files.writeString(odd.resolve(n + "-jstack-" + p.pid() + ".txt"), dump);
            String busy = Arrays.stream(dump.split("\r?\n\r?\n")).filter(b -> b.contains("at peergos.")).limit(25)
                    .map(b -> b.lines().limit(14).map(l -> "      " + l.trim()).collect(Collectors.joining("\n"))).collect(Collectors.joining("\n"));
            System.out.println("  [server threads in peergos code, pid " + p.pid() + "]\n" + busy);
        }
        String net = run("netstat", "-ano");
        Files.writeString(odd.resolve(n + "-netstat.txt"), net);
        net.lines().filter(l -> l.contains(":" + proxyPort + " ")).limit(40).forEach(l -> System.out.println("  [net] " + l.trim()));
    }

    static String run(String... cmd) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes());
            p.waitFor(20, TimeUnit.SECONDS);
            return out;
        } catch (Exception e) {
            return "couldn't run " + cmd[0] + ": " + e;
        }
    }

    /** Firefox's own log of this round's requests: kept with a strange round, else deleted. */
    static void browserLogs(int n, int port, boolean keep) {
        if (mozDir == null) return;
        try (Stream<Path> files = Files.list(Paths.get(mozDir))) {
            for (Path f : files.toList()) {
                boolean ours = false;
                try (BufferedReader r = new BufferedReader(new InputStreamReader(Files.newInputStream(f), "ISO-8859-1"))) {
                    for (String l; ! ours && (l = r.readLine()) != null; ) ours = l.contains("localhost:" + port);
                } catch (IOException e) { continue; }
                if (ours && keep)
                    try (InputStream in = Files.newInputStream(f); OutputStream out = new GZIPOutputStream(Files.newOutputStream(odd.resolve(n + "-" + f.getFileName() + ".gz")))) {
                        in.transferTo(out);
                    }
                if (ours || System.currentTimeMillis() - Files.getLastModifiedTime(f).toMillis() > 120_000)
                    try { Files.delete(f); } catch (IOException e) { /* still written to */ }
            }
        } catch (IOException e) {
            System.out.println("  logs: " + e);
        }
    }

    static List<String> open(String url, Fixtures.Account me) throws Exception {
        Crypto crypto = Builder.initCrypto();
        NetworkAccess network = Builder.buildJavaNetworkAccess(URI.create(url).toURL(), false, Optional.empty(), Optional.empty()).join();
        UserContext c = UserContext.signIn(me.name(), me.password(), mfa -> null, network, crypto).join();
        Set<FileWrapper> children = c.getByPath("/" + me.name() + "/.transactions").join().get().getChildren(crypto.hasher, network).join();
        return children.stream().map(FileWrapper::getName).collect(Collectors.toList());
    }
}
