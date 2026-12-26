using System;
using System.Collections.Generic;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Reflection;
using System.Threading;
using System.Windows.Forms;

// Test only, never shipped: the Windows shell's real window class and tray icon over a stand-in server, on a Windows
// runner. For each state it saves the icon, the label and a picture of the menu as WinForms draws it, then picks every
// entry and leaves what the server was sent in calls.log for the workflow to check.
static class TrayProbe
{
    const BindingFlags ANY = BindingFlags.Instance | BindingFlags.Static | BindingFlags.Public | BindingFlags.NonPublic;
    static string dir, shots;
    static Form window;
    static Type type;
    static StreamWriter log;

    static object Field(string name) { return type.GetField(name, ANY).GetValue(window); }
    static object Call(string name, params object[] args) { return type.GetMethod(name, ANY).Invoke(window, args); }
    static T OnUi<T>(Func<T> f) { return (T) window.Invoke(f); }
    static void OnUi(Action f) { window.Invoke(f); }
    static void Say(string s) { Console.WriteLine(s); log.WriteLine(s); log.Flush(); }

    static void State(string name, string status, string mount)
    {
        File.WriteAllText(Path.Combine(dir, "status.json"), status);
        File.WriteAllText(Path.Combine(dir, "mount.json"), mount);
        OnUi(() => { Call("PollStatus"); });
        Thread.Sleep(1500);
        var tray = (NotifyIcon) Field("tray");
        var menu = tray.ContextMenuStrip;
        OnUi(() =>
        {
            using (Bitmap icon = tray.Icon.ToBitmap())
            using (var big = new Bitmap(icon.Width * 8, icon.Height * 8))
            using (Graphics g = Graphics.FromImage(big))
            {
                g.Clear(Color.FromArgb(32, 32, 32));
                g.InterpolationMode = InterpolationMode.NearestNeighbor;
                g.PixelOffsetMode = PixelOffsetMode.Half;
                g.DrawImage(icon, 0, 0, big.Width, big.Height);
                big.Save(Path.Combine(shots, name + "-icon.png"), ImageFormat.Png);
            }
            menu.Show(new Point(300, 200));
        });
        Thread.Sleep(700);
        OnUi(() =>
        {
            using (var picture = new Bitmap(menu.Width, menu.Height))
            {
                menu.DrawToBitmap(picture, new Rectangle(0, 0, menu.Width, menu.Height));
                picture.Save(Path.Combine(shots, name + "-menu.png"), ImageFormat.Png);
            }
            try
            {
                // the screen itself, where the runner has one
                using (var screen = new Bitmap(menu.Width + 80, menu.Height + 80))
                using (Graphics g = Graphics.FromImage(screen))
                {
                    g.CopyFromScreen(menu.Left - 40, menu.Top - 40, 0, 0, screen.Size);
                    screen.Save(Path.Combine(shots, name + "-screen.png"), ImageFormat.Png);
                }
            }
            catch (Exception e) { Say("  no screen picture: " + e.Message); }
            var entries = new List<string>();
            foreach (ToolStripItem item in menu.Items)
                if (item.Available)
                    entries.Add(item is ToolStripSeparator ? "---" : (item.Enabled ? "" : "(grey) ") + item.Text);
            Say(name + ": label [" + tray.Text.Replace("\n", " | ") + "] menu [" + string.Join(", ", entries) + "]");
            menu.Close();
        });
        Thread.Sleep(300);
    }

    static void Pick(string text)
    {
        OnUi(() =>
        {
            foreach (ToolStripItem item in ((NotifyIcon) Field("tray")).ContextMenuStrip.Items)
                if (item.Available && item.Text == text)
                {
                    item.PerformClick();
                    Say("picked: " + text);
                    return;
                }
            Say("NOT IN THE MENU: " + text);
        });
        Thread.Sleep(1500);
    }

    [STAThread]
    static int Main(string[] args)
    {
        dir = args[0];
        shots = Path.Combine(dir, "shots");
        Directory.CreateDirectory(shots);
        log = new StreamWriter(Path.Combine(dir, "probe.log"));
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);
        Assembly shell = Assembly.LoadFrom(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "PeergosWebView.exe"));
        type = shell.GetType("PeergosWindow");
        window = (Form) Activator.CreateInstance(type, new object[] { args[1], true });
        var steps = new Thread(() =>
        {
            try { Steps(); }
            catch (Exception e) { Say("FAILED: " + e); }
            OnUi(() => { Call("Quit"); });
        });
        steps.IsBackground = true;
        steps.Start();
        Application.Run(window);
        log.Close();
        return 0;
    }

    static void Steps()
    {
        Thread.Sleep(6000);
        string ok = "\"state\":\"SYNCED\",\"msg\":\"x\",\"paused\":false";
        string none = "{\"mountPoint\":\"\"}", drive = "{\"mountPoint\":\"P:\\\\\"}";
        State("none", "{\"state\":\"NONE\",\"msg\":\"\",\"paused\":false,\"summary\":\"No folders are being synced\",\"tone\":\"none\",\"pairs\":[]}", none);
        State("synced", "{" + ok + ",\"summary\":\"Everything is up to date\",\"tone\":\"ok\"}", none);
        State("syncing", "{" + ok + ",\"summary\":\"Syncing 1 folder, 105 of 300 files\",\"tone\":\"busy\"}", none);
        State("pending", "{" + ok + ",\"summary\":\"Waiting to sync\",\"tone\":\"pending\"}", none);
        State("paused", "{\"state\":\"PAUSED\",\"msg\":\"x\",\"paused\":true,\"pausedUntil\":1,\"summary\":\"Syncing is paused until 18:30\",\"tone\":\"paused\"}", none);
        State("error", "{" + ok + ",\"summary\":\"1 folder needs attention\",\"attention\":\"1 folder needs attention\",\"tone\":\"error\"}", none);
        State("error-paused", "{\"state\":\"PAUSED\",\"msg\":\"x\",\"paused\":true,\"summary\":\"Syncing is paused until tomorrow\",\"attention\":\"12 folders need attention\",\"tone\":\"paused\"}", none);
        State("mounted", "{" + ok + ",\"summary\":\"Everything is up to date\",\"tone\":\"ok\"}", drive);

        // every entry, picked
        Say("now " + DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + ", next midnight here " + new DateTimeOffset(DateTime.Today.AddDays(1)).ToUnixTimeMilliseconds());
        Pick("Sync now");
        Pick("Pause for 1 hour");
        Pick("Pause until tomorrow");
        Pick("Pause until I resume");
        Pick("Open drive folder");
        State("paused-plain", "{\"state\":\"PAUSED\",\"msg\":\"x\",\"paused\":true,\"summary\":\"Syncing is paused\",\"tone\":\"paused\"}", none);
        Pick("Resume sync");
        State("error-again", "{" + ok + ",\"summary\":\"1 folder needs attention\",\"attention\":\"1 folder needs attention\",\"tone\":\"error\"}", none);
        Say("before the pick: window shown " + OnUi(() => window.Visible) + ", address " + OnUi(() => Address()));
        Pick("1 folder needs attention");
        Thread.Sleep(2000);
        Say("after the pick: window shown " + OnUi(() => window.Visible) + ", address " + OnUi(() => Address()));
        OnUi(() => window.Hide());
        Pick("Open Peergos");
        Say("after Open Peergos: window shown " + OnUi(() => window.Visible));

        // the sign alone at the sizes of larger screen scales, drawn by the shell's own code
        foreach (int size in new[] { 16, 20, 24, 32 })
            foreach (string tone in new[] { "ok", "busy", "paused", "pending", "error" })
                using (var picture = new Bitmap(size, size))
                using (Graphics g = Graphics.FromImage(picture))
                using (var white = new SolidBrush(Color.White))
                using (var fill = new SolidBrush(Color.FromArgb(40, 60, 80)))
                {
                    g.SmoothingMode = SmoothingMode.AntiAlias;
                    g.PixelOffsetMode = PixelOffsetMode.Half;
                    float ring = size / 16f, across = size * 9 / 16f, left = size - across - ring, top = size - across - ring;
                    g.FillEllipse(fill, left, top, across, across);
                    type.GetMethod("DrawSign", ANY).Invoke(null, new object[] { g, white, tone, left, top, across });
                    using (var big = new Bitmap(picture, size * 8, size * 8))
                        big.Save(Path.Combine(shots, "sign-" + tone + "-" + size + ".png"), ImageFormat.Png);
                }
    }

    static string Address()
    {
        object view = Field("webView");
        object source = view.GetType().GetProperty("Source").GetValue(view);
        return source == null ? "none" : source.ToString();
    }
}
