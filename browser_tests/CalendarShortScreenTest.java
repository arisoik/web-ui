import java.nio.file.*;
import java.util.*;

/** The calendar on a screen too short to hold its bars and a grid at once, as a phone on its side
 *  is. Fitted to that height, Week has about 30px for its hours and Month's weeks lie over each
 *  other.
 *
 *  So there the view takes the height of the screen, Month what its six weeks need, and the page
 *  scrolls the bars away above it. A pull down then refreshes only from the top of the page.
 *
 *  Usage: java -cp ../server/Peergos.jar CalendarShortScreenTest.java [engine] [url]
 */
public class CalendarShortScreenTest {

    public static void main(String[] args) throws Exception {
        try {
            run(args);
        } catch (AssertionError e) {
            System.out.println(e.getMessage());
            System.exit(1);
        }
    }

    /** Picks a view from the toolbar, scrolls the page to its end, and says what is on screen. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> shown(WebDriver d, String view, String type) {
        CalendarApp.inFrame(d, "Array.from(document.querySelectorAll('#calendar [role=\"tab\"]'))"
                + ".find(t => t.textContent.trim() === arguments[0]).click(); return 1;", view);
        CalendarApp.waitInFrame(d, view + " to be drawn",
                "document.querySelector('#calendar[data-view=\"" + type + "\"] [role=\"columnheader\"]')", 20_000);
        return (Map<String, Object>) CalendarApp.inFrame(d, "const column = document.getElementById('main-column');"
                + "column.scrollTop = column.scrollHeight;"
                + "const view = document.querySelector('#calendar > :last-child').getBoundingClientRect();"
                + "const weeks = [...document.querySelectorAll('#calendar [role=\"gridcell\"][data-date]')]"
                + "    .map(c => c.getBoundingClientRect().height);"
                + "return {screen: innerHeight, top: Math.round(view.top), bottom: Math.round(view.bottom),"
                + "    names: Math.round(document.querySelector('#calendar [role=\"columnheader\"]').getBoundingClientRect().top),"
                + "    week: Math.round(Math.min(...weeks))};");
    }

    static long n(Map<String, Object> shown, String key) {
        return ((Number) shown.get(key)).longValue();
    }

    public static void run(String[] args) throws Exception {
        String engine = args.length > 0 ? args[0] : "firefox";
        String given = args.length > 1 ? args[1] : null;
        boolean headless = ! "0".equals(System.getenv("HEADLESS"));
        Path serverDir = Paths.get("..", "server").toAbsolutePath().normalize();
        Server own = given == null ? Server.start(serverDir) : null;
        String url = own != null ? own.url() : given;
        String user = "sideways" + (System.currentTimeMillis() % 100000);
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), Temp.directory("peergos-calendar-short-"), headless)) {
            Fixtures.signUp(url, user, CalendarLiveShareTest.PASSWORD);
            CalendarLiveShareTest.signIn(d, url, user);
            d.setWindowRect(900, 400);
            CalendarApp.open(d);

            Map<String, Object> week = shown(d, "Week", "timeGridWeek");
            long screen = n(week, "screen");
            // shorter than Month's six weeks, so that what keeps them apart below is their own rule
            if (screen >= 350)
                throw new IllegalStateException("The window should have left the calendar a short screen: " + week);
            // the view from the top of the screen to its foot, its day names included
            if (n(week, "top") < 0 || n(week, "names") < 0 || n(week, "bottom") > screen || n(week, "bottom") - n(week, "top") < screen - 16)
                throw new AssertionError("Scrolled to, Week should fill a short screen, day names and all: " + week);
            System.out.println("  ok   Week fills a short screen, under bars that scroll away: " + week);

            Map<String, Object> month = shown(d, "Month", "dayGridMonth");
            // six weeks' worth, however short the screen
            if (n(month, "week") < 45 || n(month, "bottom") - n(month, "top") < 350)
                throw new AssertionError("A week of Month needs room for a date and what is under it: " + month);
            System.out.println("  ok   Month keeps its weeks tall enough to read: " + month);

            // A drag down from the top of everything refreshes. With the page scrolled, as it is now,
            // the same drag is the way back up to the bars. Touches the browser lets a script make.
            String drag = GridSelectionTest.touchHelpers()
                    + "const cell = document.querySelector('#calendar [role=\"gridcell\"][data-date]'), p = at(cell);"
                    + "touch(cell, 'touchstart', p[0], p[1]); touch(cell, 'touchmove', p[0], p[1] + 100);"
                    + "return ! document.getElementById('pull-hint').hidden;";
            if (! Boolean.TRUE.equals(CalendarApp.inFrame(d, GridSelectionTest.canSynthesiseTouch()))) {
                System.out.println("  note: no touch events in this browser, pull to refresh not tried");
            } else {
                if (! Boolean.FALSE.equals(CalendarApp.inFrame(d, drag)))
                    throw new AssertionError("A drag down with the page scrolled should scroll it back, not offer a refresh");
                if (! Boolean.TRUE.equals(CalendarApp.inFrame(d, "document.getElementById('main-column').scrollTop = 0;" + drag)))
                    throw new AssertionError("A drag down from the top of the page should offer a refresh");
                System.out.println("  ok   a pull refreshes from the top of the page only");
            }
            System.out.println("PASS");
        } finally {
            if (own != null)
                own.close();
        }
    }
}
