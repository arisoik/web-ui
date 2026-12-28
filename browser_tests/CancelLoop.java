import peergos.server.Builder;
import peergos.shared.*;
import peergos.shared.user.*;
import peergos.shared.user.fs.*;

import java.net.URI;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;

/** CI experiment only, never for a pull request: an upload cancelled part way, as CancelUploadTest cancels it, beside the
 *  test that runs next to it in the suite. How long until the upload has cleared up after itself, what did that end with,
 *  and is anything left of it?
 *  CancelLoop.java engine minutes beside(true|false) */
public class CancelLoop {
    static final int SIZE = 120 * 1024 * 1024;
    static final Map<String, Integer> counts = new TreeMap<>();
    static final List<Long> took = new ArrayList<>();

    static synchronized void count(String what) { counts.merge(what, 1, Integer::sum); }

    public static void main(String[] a) throws Exception {
        String engine = a[0];
        long end = System.currentTimeMillis() + (long) (Double.parseDouble(a[1]) * 60_000L);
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
            Collections.sort(took);
            System.out.println("::notice title=Cancel " + engine + "::" + counts + (took.isEmpty() ? "" : "; cleared up after a median of " + took.get(took.size() / 2)
                    + " ms, 95% within " + took.get(took.size() * 95 / 100) + " ms, most " + took.get(took.size() - 1) + " ms"));
            own.close();
        }
        System.exit(0);
    }

    static void round(int n, String engine, String upstream, Path source) throws Exception {
        Fixtures.Account me = Fixtures.account(upstream);
        Proxy proxy = new Proxy(0, URI.create(upstream));
        proxy.start();
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("cl-"), ! "0".equals(System.getenv("HEADLESS")))) {
            d.navigate("http://localhost:" + proxy.port() + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 120_000);
            Page.login(d, me.name(), me.password());
            Page.gotoDrive(d);
            // what the upload ends with: the page says nothing of a clean-up that fails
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
            WebDriver.sleep(ThreadLocalRandomDelay());
            String at = String.valueOf(d.script("window.__clicked = Date.now(); return document.querySelector('.progress__bar span').style.width"));
            d.click(d.find(".progress__cancel"));
            d.waitForScript("the cancelled message",
                    "[...document.querySelectorAll('.Vue-Toastification__toast')].some(t => t.innerText.includes('Upload cancelled'))", 30_000);
            proxy.configure(0, 0, 0);
            String ended = null;
            for (long s = System.currentTimeMillis(); ended == null && System.currentTimeMillis() - s < 240_000; WebDriver.sleep(200)) {
                Object e = d.scriptQuiet("return window.__ended ? (window.__ended.at - window.__clicked) + ' ' + window.__ended.as : null");
                ended = e == null ? null : String.valueOf(e);
            }
            List<String> open = open(upstream, me);
            String line = "  [cancel] " + n + " at " + at + ": " + (ended == null ? "NOT ENDED in 240 s" : ended.replaceFirst(" ", " ms, ")) + "; left open " + open;
            if (! open.isEmpty()) {
                // a leftover, or only not there yet?
                WebDriver.sleep(30_000);
                line += "; 30 s later " + open(upstream, me);
            }
            System.out.println(line);
            if (ended != null) synchronized (CancelLoop.class) { took.add(Long.parseLong(ended.split(" ")[0])); }
            count(ended == null ? "never ended" : ended.contains("Upload cancelled!") ? "ended as it should" : "ENDED OTHERWISE");
            count(open.isEmpty() ? "nothing left" : "LEFT OPEN");
        } finally {
            proxy.stop();
        }
    }

    static long ThreadLocalRandomDelay() { return java.util.concurrent.ThreadLocalRandom.current().nextLong(0, 4_000); }

    static List<String> open(String url, Fixtures.Account me) throws Exception {
        Crypto crypto = Builder.initCrypto();
        NetworkAccess network = Builder.buildJavaNetworkAccess(URI.create(url).toURL(), false, Optional.empty(), Optional.empty()).join();
        UserContext c = UserContext.signIn(me.name(), me.password(), mfa -> null, network, crypto).join();
        Set<FileWrapper> children = c.getByPath("/" + me.name() + "/.transactions").join().get().getChildren(crypto.hasher, network).join();
        return children.stream().map(FileWrapper::getName).collect(Collectors.toList());
    }
}
