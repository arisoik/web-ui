import java.io.*;
import java.net.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.*;

/** Test only: the desktop app with its own window, started as the package starts it, while another program wants its port */
public class AppWindow {
    static final boolean WIN = System.getProperty("os.name").startsWith("Windows");
    static Path out, run, jar;
    static String server;
    static int shots = 0;

    static void say(String s) { System.out.println("## " + s); }

    static Process app(String tag) throws IOException {
        ProcessBuilder pb = new ProcessBuilder("java", "--enable-native-access=ALL-UNNAMED", "-jar", jar.toString(),
                "-peergos-url", server, "PEERGOS_PATH", run.resolve("pp").toString(), "-log-to-console", "true")
                .redirectErrorStream(true).redirectOutput(out.resolve("app-" + tag + ".log").toFile());
        pb.environment().put("WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS", "--remote-debugging-port=9347");
        pb.environment().remove("JAVA_TOOL_OPTIONS");
        return pb.start();
    }

    /** Another program on this computer. It notes what it is asked for, and whether the app's token came with it */
    static class Other implements Closeable {
        final ServerSocket socket = new ServerSocket();
        final List<String> asked = new CopyOnWriteArrayList<>();
        Other(String address, int port) throws IOException {
            socket.bind(new InetSocketAddress(address, port));
            Thread t = new Thread(() -> {
                while (! socket.isClosed())
                    try (Socket s = socket.accept()) {
                        s.setSoTimeout(3000);
                        BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.ISO_8859_1));
                        String first = in.readLine(), line;
                        boolean token = false;
                        while ((line = in.readLine()) != null && ! line.isEmpty())
                            token |= line.toLowerCase().startsWith("x-peergos-local-token");
                        if (first != null)
                            asked.add(first.replaceAll("(nonce|local-auth)=\\w+", "$1=...") + (token ? " WITH THE TOKEN" : ""));
                        byte[] page = "<title>other</title><h1>This page is another program's</h1>".getBytes();
                        s.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nConnection: close\r\nContent-Length: " + page.length + "\r\n\r\n").getBytes());
                        s.getOutputStream().write(page);
                    } catch (IOException e) {}
            });
            t.setDaemon(true);
            t.start();
        }
        public void close() throws IOException { socket.close(); }
        String summary() {
            return asked.size() + " request(s), " + asked.stream().filter(a -> a.endsWith("TOKEN")).count() + " with the token "
                    + asked.stream().distinct().limit(6).collect(Collectors.toList());
        }
    }

    static boolean open(String host, int port) {
        try (Socket s = new Socket()) { s.connect(new InetSocketAddress(InetAddress.getByName(host), port), 700); return true; }
        catch (IOException e) { return false; }
    }

    static String ports() {
        return Stream.of(7777, 7007).map(p -> p + ": 127.0.0.1 " + (open("127.0.0.1", p) ? "open" : "-") + ", ::1 " + (open("::1", p) ? "open" : "-"))
                .collect(Collectors.joining(" | "));
    }

    static String read(String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String s = new String(p.getInputStream().readAllBytes());
        p.waitFor();
        return s;
    }

    /** The connections the window itself has */
    static String connections() throws Exception {
        return read("netstat", "-an").lines().filter(l -> l.matches(".*[.:](7777|7007)\\b.*") && l.contains("ESTABLISHED"))
                .map(l -> l.trim().split("\\s+")).map(c -> c[c.length - 2]).filter(r -> r.matches(".*[.:](7777|7007)"))
                .collect(Collectors.groupingBy(x -> x, TreeMap::new, Collectors.counting())).toString();
    }

    /** What the window shows: only WebView2 can be asked, on a Mac the picture has to tell */
    static String page() throws Exception {
        if (! WIN)
            return "(see the picture)";
        String last = "";
        for (int i = 0; i < 40; i++) {
            last = read("node", "text.mjs").trim();
            if (last.startsWith("http")) return last;
            Thread.sleep(700);
        }
        return "not readable: " + last;
    }

    /** Takes a picture once the page is drawn: more than a few colours in the middle of the screen */
    static void shot(String name) throws Exception {
        long begin = System.currentTimeMillis();
        while (true) {
            String file = picture(name);
            Set<Integer> colours = new HashSet<>();
            java.awt.image.BufferedImage i = javax.imageio.ImageIO.read(new File(file));
            for (int x = i.getWidth() / 3; x < i.getWidth() * 2 / 3; x += 2)
                for (int y = i.getHeight() / 5; y < i.getHeight() * 2 / 3; y += 2)
                    colours.add(i.getRGB(x, y));
            long s = (System.currentTimeMillis() - begin) / 1000;
            if (colours.size() > 20 || s > 60) {
                say("   " + new File(file).getName() + (colours.size() > 20 ? " drawn" : " STILL EMPTY") + " after " + s + " more s; connected to " + connections());
                return;
            }
            shots--;
            Thread.sleep(2000);
        }
    }

    static String picture(String name) throws Exception {
        String file = out.resolve(++shots + "-" + name + ".png").toAbsolutePath().toString();
        if (WIN)
            read("powershell", "-NoProfile", "-Command", "Add-Type -AssemblyName System.Windows.Forms,System.Drawing; $b=[System.Windows.Forms.SystemInformation]::VirtualScreen;"
                    + "$i=New-Object System.Drawing.Bitmap $b.Width,$b.Height; [System.Drawing.Graphics]::FromImage($i).CopyFromScreen($b.Left,$b.Top,0,0,$i.Size); $i.Save('" + file + "')");
        else
            read("screencapture", "-x", file);
        return file;
    }

    /** Waits until the app has started its window, or has ended */
    static String started(Process app, String tag) throws Exception {
        long begin = System.currentTimeMillis();
        while (System.currentTimeMillis() - begin < 90_000 && app.isAlive()) {
            if (app.descendants().anyMatch(h -> h.info().command().orElse("").contains("PeergosWebView"))) {
                Thread.sleep(6000);
                return "window after " + (System.currentTimeMillis() - begin - 6000) / 1000 + " s";
            }
            Thread.sleep(300);
        }
        List<String> log = Files.readAllLines(out.resolve("app-" + tag + ".log"), StandardCharsets.ISO_8859_1);
        return (app.isAlive() ? "no window in 90 s" : "ended with " + app.exitValue()) + ": "
                + log.stream().filter(l -> l.contains("Exception") || l.contains("Ports ")).limit(4).collect(Collectors.toList());
    }

    static long windows() {
        return ProcessHandle.allProcesses().filter(h -> h.info().command().orElse("").contains("PeergosWebView")).count();
    }

    static void end(Process... ps) throws Exception {
        for (Process p : ps) {
            List<ProcessHandle> family = p.descendants().collect(Collectors.toList());
            p.destroyForcibly().waitFor();
            for (ProcessHandle h : family) h.destroyForcibly();
        }
    }

    interface Step { void run() throws Exception; }
    static void step(String name, Step s) {
        say("");
        say(name);
        try { s.run(); } catch (Throwable t) { say("   FAILED " + t); t.printStackTrace(System.out); }
    }

    public static void main(String[] a) throws Exception {
        out = Paths.get(a[0]).toAbsolutePath(); run = Files.createTempDirectory("app-window");
        Files.createDirectories(out); Files.createDirectories(run.resolve("pp"));
        Path serverDir = Paths.get("..", "server").toAbsolutePath().normalize();
        jar = serverDir.resolve("Peergos.jar");
        try (Server own = Server.start(serverDir)) {
            server = own.url();
            step("1. the app alone", () -> {
                Process app = app("1");
                say("   " + started(app, "1") + "; " + ports());
                say("   the window shows " + page() + "; it is connected to " + connections());
                shot("alone");
                String got;
                Other other = null;
                try { other = new Other("::1", 7777); got = "it has it"; } catch (IOException e) { got = "refused, " + e; }
                say("2. another program asks for [::1]:7777: " + got);
                Thread.sleep(21_000);
                if (other != null) { say("   sent to it in 21 s: " + other.summary()); other.close(); }
                Process again = app("1b");
                for (int i = 0; i < 40 && again.isAlive(); i++) Thread.sleep(500);
                say("3. started a second time: " + (again.isAlive() ? "still there after 20 s" : "ended with " + again.exitValue()) + ", windows " + windows() + "; " + ports());
                shot("second-launch");
                end(again, app);
                Process next = app("1c");
                say("4. killed and started again at once: " + started(next, "1c") + "; " + ports());
                say("   the window shows " + page() + "; it is connected to " + connections());
                shot("restarted");
                end(next);
                Thread.sleep(2000);
            });
            for (String address : new String[] {"::1", "127.0.0.1", "0.0.0.0"}) {
                step("5. another program already has " + address + " 7777", () -> {
                    try (Other other = new Other(address, 7777)) {
                        Process app = app("5-" + address.replaceAll("\\W", ""));
                        say("   " + started(app, "5-" + address.replaceAll("\\W", "")) + "; " + ports());
                        say("   the window shows " + page() + "; it is connected to " + connections());
                        Thread.sleep(12_000);
                        say("   sent to the other program: " + other.summary());
                        shot("other-first-" + address.replaceAll("\\W", ""));
                        end(app);
                    }
                    Thread.sleep(2000);
                });
            }
            step("6. other programs have [::1] of both ports", () -> {
                try (Other one = new Other("::1", 7777); Other two = new Other("::1", 7007)) {
                    Process app = app("6");
                    say("   " + started(app, "6"));
                    end(app);
                }
            });
            if (WIN)
                step("7. Windows itself has reserved 7777, as for Docker or Hyper-V", () -> {
                    for (String f : new String[] {"ipv4", "ipv6"})
                        read("netsh", "int", f, "set", "dynamicport", "tcp", "start=7700", "num=300");
                    for (String s : new String[] {"docker", "hns", "winnat"}) read("net", "stop", s, "/y");
                    for (String s : new String[] {"winnat", "hns", "docker"}) read("net", "start", s);
                    Thread.sleep(3000);
                    say("   reserved: " + read("netsh", "int", "ipv4", "show", "excludedportrange", "protocol=tcp").lines().filter(l -> l.matches("\\s+7\\d{3}\\s.*")).map(String::trim).collect(Collectors.toList()));
                    Process app = app("7");
                    say("   " + started(app, "7") + "; " + ports());
                    say("   the window shows " + page() + "; it is connected to " + connections());
                    shot("reserved");
                    end(app);
                    for (String f : new String[] {"ipv4", "ipv6"}) // as it was, for the run after this one
                        read("netsh", "int", f, "set", "dynamicport", "tcp", "start=49152", "num=16384");
                    for (String x : new String[] {"docker", "hns", "winnat"}) read("net", "stop", x, "/y");
                    for (String x : new String[] {"winnat", "hns", "docker"}) read("net", "start", x);
                });
        }
        System.exit(0);
    }
}
