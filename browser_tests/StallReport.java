import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** CI experiment only, never for a pull request: what the page and firefox look like when a long wait has run out. */
public class StallReport {
    static final AtomicInteger printed = new AtomicInteger();

    static void print(WebDriver d, String what, long waited) {
        if (! (d instanceof MarionetteDriver) || waited < 60_000 || printed.incrementAndGet() > 15)
            return;
        MarionetteDriver m = (MarionetteDriver) d;
        StringBuilder out = new StringBuilder("  [stall] " + Thread.currentThread().getName() + " waited " + waited + " ms for " + what);
        try {
            m.switchToTop();
            out.append("\n    page: ").append(m.scriptQuiet("return JSON.stringify({url: location.href.split('#')[0], now: Math.round(performance.now()), ready: document.readyState,"
                    + " controller: navigator.serviceWorker && navigator.serviceWorker.controller ? navigator.serviceWorker.controller.state : 'none',"
                    + " toasts: [...document.querySelectorAll('.Vue-Toastification__toast')].map(t => t.textContent.trim().slice(0, 200)),"
                    + " frames: [...document.querySelectorAll('iframe')].map(f => (f.id || f.name || '-') + ' ' + String(f.src).replace(/\\?.*/, '').slice(0, 120) + ' ' + Math.round(f.getBoundingClientRect().width) + 'x' + Math.round(f.getBoundingClientRect().height)),"
                    + " text: document.body.innerText.replace(/\\s+/g, ' ').slice(0, 300)})"));
            for (String frame : List.of("#sandboxId", "#md-editor")) {
                try {
                    m.switchToFrame(frame);
                    out.append("\n    ").append(frame).append(": ").append(m.scriptQuiet("const f = document.getElementById('appSandboxId'), w = document.querySelector('iframe[hidden]');"
                            + " return JSON.stringify({url: location.href.slice(0, 120), ready: document.readyState, told: !! window.lastLoadParams,"
                            + " app: f ? String(f.src).slice(0, 160) + ' ' + (f.contentDocument ? f.contentDocument.URL.slice(0, 80) + ' ' + f.contentDocument.readyState + ' ' + (f.contentDocument.body ? f.contentDocument.body.innerText.slice(0, 80) : '') : 'no document') : 'no frame',"
                            + " worker: w ? (w.contentDocument ? w.contentDocument.URL + ' ' + w.contentDocument.readyState : 'no document') : 'no frame',"
                            + " controller: navigator.serviceWorker && navigator.serviceWorker.controller ? navigator.serviceWorker.controller.state : 'none', now: Math.round(performance.now()),"
                            + " loaded: performance.getEntriesByType('resource').map(e => Math.round(e.startTime) + '+' + Math.round(e.duration) + ' ' + e.name.replace(location.origin, '').slice(0, 70)).slice(-14)})"));
                } catch (RuntimeException none) {
                    out.append("\n    ").append(frame).append(": ").append(String.valueOf(none.getMessage()).lines().findFirst().orElse("").replaceAll(".*(no such element).*", "$1"));
                } finally {
                    m.switchToTop();
                }
            }
            out.append("\n").append(m.loadReport());
            out.append("\n    a process started now: ").append(starts(m));
        } catch (RuntimeException e) {
            out.append("\n    the report ended early: ").append(e.getMessage());
        }
        System.out.println(out);
        System.out.println("::warning title=Stall::" + what + " after " + waited + " ms");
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
            if (! now.isEmpty() && ! now.equals(before))
                return "yes, after " + (System.currentTimeMillis() - s) + " ms (spare before: '" + before + "')";
            WebDriver.sleep(50);
        }
        return "NO, not in 15 s (spare before: '" + before + "')";
    }
}
