import java.util.*;

/** What the driver of a browser sends for a key held with another. */
public class SafariKeysProbe {
    public static void main(String[] args) throws Exception {
        Server own = Server.start(java.nio.file.Paths.get("..", "server").toAbsolutePath().normalize());
        try (WebDriver d = Browsers.launch(Browsers.engine(args[0]), Temp.directory("keys-"), false)) {
            d.navigate(own.url() + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            d.script("document.activeElement.blur(); window.__k = []; for (const t of ['keydown', 'keyup']) addEventListener(t, e => __k.push(t[3] + ':' + (e.shiftKey ? 'Shift+' : '')"
                    + " + (e.altKey ? 'Alt+' : '') + (e.metaKey ? 'Meta+' : '') + e.key + '/' + e.code + '/' + e.keyCode), true); return 1;");
            String shift = DriveSelectionTest.SHIFT, alt = DriveSelectionTest.ALT, meta = DriveSelectionTest.META;
            for (String[] each : new String[][] {{"Down", null, DriveSelectionTest.DOWN}, {"Shift+Down", shift, DriveSelectionTest.DOWN}, {"Shift+Up", shift, DriveSelectionTest.UP},
                    {"Shift+End", shift, DriveSelectionTest.END}, {"Shift+Home", shift, DriveSelectionTest.HOME}, {"Shift+Space", shift, " "}, {"Shift+a", shift, "a"},
                    {"Alt+Up", alt, DriveSelectionTest.UP}, {"Meta+Up", meta, DriveSelectionTest.UP}, {"Meta+a", meta, "a"}}) {
                d.script("__k.length = 0; return 1;");
                if (each[1] == null)
                    SidebarEditTest.keys(d, each[2]);
                else
                    SidebarEditTest.keys(d, "+" + each[1], each[2], "-" + each[1]);
                WebDriver.sleep(300);
                System.out.println("KEYS " + each[0] + " -> " + d.script("return __k.join('  ');"));
            }
        } finally {
            own.close();
        }
    }
}
