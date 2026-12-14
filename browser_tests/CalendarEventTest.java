import java.nio.file.*;
import java.time.*;
import java.time.format.*;

/** Creates an event the way a person does - through the app's own dialog - and reads back what
 *  was stored for it.
 *
 *  The assertion is on the file in the store, not on the grid: the app can show an event it never
 *  managed to write, and the point of a calendar is that another client reads the same .ics. The
 *  event is then found again after a full reload, which is the only proof that what came back off
 *  disk is what went in.
 *
 *  Usage: java -cp ../server/Peergos.jar CalendarEventTest.java [engine] [url]
 */
public class CalendarEventTest {
    static Fixtures.Account me;

    static final String TITLE = "Quarterly review";
    static final String WHERE = "Room 2, upstairs";
    static final String LINK = "https://example.com/agenda_(draft)";

    public static void main(String[] args) throws Exception {
        try {
            run(args);
        } catch (AssertionError e) {
            System.out.println(e.getMessage());
            System.exit(1);
        }
    }

    public static void run(String[] args) throws Exception {
        String engine = args.length > 0 ? args[0] : "firefox";
        String given = args.length > 1 ? args[1] : null;
        boolean headless = ! "0".equals(System.getenv("HEADLESS"));
        Path serverDir = Paths.get("..", "server").toAbsolutePath().normalize();

        // Tomorrow, so the event is in the month the grid opens on and the day it lands on is
        // never yesterday by the time the assertions run.
        LocalDate day = LocalDate.now().plusDays(1);
        String date = day.format(DateTimeFormatter.ISO_LOCAL_DATE);

        Server own = given == null ? Server.start(serverDir) : null;
        String url = own != null ? own.url() : given;
        me = Fixtures.account(url);
        Path downloads = Temp.directory("peergos-calendar-");
        try (WebDriver d = Browsers.launch(Browsers.engine(engine), downloads, headless)) {
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            CalendarApp.open(d);
            System.out.println("calendar open");

            CalendarApp.newEntry(d, "add-menu-event", "event-modal-backdrop");
            CalendarApp.inFrame(d,
                    CalendarApp.setField("event-title", TITLE)
                            + CalendarApp.setField("event-location", WHERE)
                            + CalendarApp.setField("event-description", "Agenda (" + LINK + ").")
                            + CalendarApp.setField("event-start-date", date)
                            + CalendarApp.setField("event-start-time", "10:00")
                            + CalendarApp.setField("event-end-date", date)
                            + CalendarApp.setField("event-end-time", "11:00")
                            + "return 1;");
            CalendarApp.save(d, "event-save", "event-modal-backdrop");

            String calendar = CalendarApp.directoryOf(d, me.name());
            String month = calendar + "/" + day.getYear() + "/" + day.getMonthValue();
            String filename = CalendarApp.awaitFileSaying(d, month, "SUMMARY:" + TITLE);
            System.out.println("stored as " + month + "/" + filename);
            if (! filename.endsWith(".ics"))
                throw new AssertionError("Stored under a name no other client would read: " + filename);

            String ics = CalendarApp.read(d, month, filename);
            CalendarApp.assertHas(ics, "BEGIN", "VCALENDAR");
            CalendarApp.assertHas(ics, "SUMMARY", TITLE);
            // RFC 5545 escapes the comma; a client reading this back must see one location.
            CalendarApp.assertHas(ics, "LOCATION", "Room 2\\, upstairs");
            CalendarApp.assertTimeIs(ics, "DTSTART", day.atTime(10, 0));
            CalendarApp.assertTimeIs(ics, "DTEND", day.atTime(11, 0));
            CalendarApp.assertContains(ics, "END:VCALENDAR");

            // Everything above could still be a page that never let go of its own state.
            d.navigate(url + "/");
            d.waitForScript("login form", "document.querySelector('input[name=username]')", 60_000);
            Page.login(d, me.name(), me.password());
            CalendarApp.open(d);
            CalendarApp.waitInFrame(d, "the event to come back from the store",
                    "Array.from(document.querySelectorAll('[data-search-event-id]'))"
                            + ".some(e => e.textContent.indexOf(" + CalendarApp.quote(TITLE) + ") !== -1)",
                    60_000);
            System.out.println("  ok   on the grid again after a reload");

            // The frame's sandbox opens no windows, so the host opens a link in the description,
            // and says where it goes first. What it opens is read off window.open: the driver has
            // no call for another tab.
            CalendarApp.openPopover(d, TITLE);
            CalendarApp.inFrame(d, "let link = document.querySelector('#popover-description a');"
                    + "if (!link || link.textContent !== arguments[0])"
                    + "  throw new Error('no link for the address in ' + document.getElementById('popover-description').textContent);"
                    + "link.click(); return 1;", LINK);
            d.waitForScript("Peergos' question about the link", "!!document.getElementById('confirm-body-id')", 30_000);
            Object opened = d.script("let opened = [];"
                    + "window.open = function() { opened.push(Array.from(arguments).join(' ')); return null; };"
                    + "let said = document.getElementById('confirm-body-id').textContent.trim();"
                    + "Array.from(document.querySelectorAll('.pg-dialog__actions button'))"
                    + "  .find(b => b.textContent.trim() === 'Yes').click();"
                    + "return said === arguments[0] && opened.join('|') === arguments[0] + ' _blank noopener,noreferrer'"
                    + "  ? 'opened' : said + ' / ' + opened.join('|');", LINK);
            if (! "opened".equals(opened))
                throw new AssertionError("The host should name the address, then open it in a tab of its own: " + opened);
            CalendarApp.inFrame(d, "hostSend({type: 'openLink', url: 'javascript:alert(1)'});"
                    + "hostSend({type: 'openLink', url: 'file:///etc/hosts'}); return 1;");
            WebDriver.sleep(1500);
            if (! Boolean.FALSE.equals(d.script("return !!document.getElementById('confirm-header-id')")))
                throw new AssertionError("Only http and https addresses should get as far as a question");
            System.out.println("  ok   a link in the description is opened by the host, after asking");

            // "Email event" as text is a draft in the mail app, which is the host's to open as well.
            // This account has no Email app, so the app asks what to send first.
            d.script("window.__mail = []; window.__mailTab = [];"
                    + "HTMLAnchorElement.prototype.click = function() {"
                    + "  window.__mail.push(this.href); window.__mailTab.push(this.target + ' ' + this.rel); }; return 1;");
            CalendarApp.openPopover(d, TITLE);
            CalendarApp.inFrame(d, CalendarApp.click("popover-email") + "return 1;");
            CalendarApp.waitInFrame(d, "the question of what to email",
                    "document.getElementById('email-choice-modal-backdrop').classList.contains('open')", 10_000);
            CalendarApp.inFrame(d, CalendarApp.click("email-choice-confirm") + "return 1;");
            d.waitForScript("the host to open a draft", "window.__mail.length > 0", 10_000);
            Object draft = d.script("let m = window.__mail.join('|');"
                    + "return m.startsWith('mailto:?subject=' + encodeURIComponent(arguments[0]) + '&body=')"
                    + "  && m.includes(encodeURIComponent(arguments[1])) && ! m.includes('|') ? 'draft' : m;",
                    TITLE, WHERE);
            if (! "draft".equals(draft))
                throw new AssertionError("The host should open one draft, to nobody, with the entry's details: " + draft);
            // A browser that lets a web page be its mail handler would hand that page the Peergos tab,
            // so there the draft asks for a tab of its own. WebKit has no such handlers.
            Browsers.Engine browser = Browsers.engine(engine);
            boolean webHandlers = browser != Browsers.Engine.WEBKIT && browser != Browsers.Engine.SAFARI;
            Object tab = d.script("return window.__mailTab.join('|');");
            if (! (webHandlers ? "_blank noopener noreferrer" : " ").equals(tab))
                throw new AssertionError("The draft should ask for a tab of its own only where a web page can be the mail"
                        + " handler (" + webHandlers + " here): '" + tab + "'");
            // Whatever the frame sends, the draft has one line of subject, the line breaks RFC 6068 asks for
            // and a length a mail app takes, and a second one asked for straight after is not opened.
            WebDriver.sleep(2100);
            d.script("window.__mail = []; return 1;");
            CalendarApp.inFrame(d, "hostSend({type: 'openMail', subject: 'one\\r\\ntwo', body: 'a\\nb\\n' + 'x'.repeat(5000)});"
                    + "hostSend({type: 'openMail', subject: 'second', body: 'second'}); return 1;");
            d.waitForScript("the host to open a second draft", "window.__mail.length > 0", 10_000);
            WebDriver.sleep(500);
            Object bounded = d.script("let m = window.__mail.join('|');"
                    + "return m.startsWith('mailto:?subject=one%20two&body=a%0D%0Ab%0D%0Axxx') && m.endsWith('x...')"
                    + "  && m.length < 2048 && ! m.includes('|') ? 'bounded' : m.slice(0, 120) + ' (' + m.length + ')';");
            if (! "bounded".equals(bounded))
                throw new AssertionError("A draft should be bounded in what it says and how often: " + bounded);
            // The length is the address's own: Greek is six characters a letter there. A cut falls between
            // characters, and half of a surrogate pair, which no address can carry, is left out.
            WebDriver.sleep(2100);
            d.script("window.__mail = []; return 1;");
            CalendarApp.inFrame(d, "hostSend({type: 'openMail', subject: '\\u03b1'.repeat(100),"
                    + " body: '\\ud83d' + '\\u03b2 \\u03b3\\n'.repeat(2000)}); return 1;");
            d.waitForScript("the host to open a draft in Greek", "window.__mail.length > 0", 10_000);
            Object greek = d.script("let m = window.__mail.join('|'), whole = true;"
                    + "try { decodeURIComponent(m); } catch (e) { whole = false; }"
                    + "return m.startsWith('mailto:?subject=' + '%CE%B1'.repeat(50) + '...&body=' + '%CE%B2%20%CE%B3%0D%0A'.repeat(80))"
                    + "  && m.endsWith('%CE%B3...') && whole && m.length < 2048 ? 'bounded' : m.slice(0, 120) + ' (' + m.length + ')';");
            if (! "bounded".equals(greek))
                throw new AssertionError("A draft in Greek should be as long an address as any other, cut between characters: " + greek);
            System.out.println("  ok   Email event as text opens a draft through the host");

            // Android's Back is a step back in history here. It closes the "+N" list of a day that
            // holds more than its cell shows, alone and with the details of one of its entries.
            for (int i = 1; i <= 8; i++)
                CalendarApp.write(d, month, "crowd-" + i + ".ics", String.join("\r\n", "BEGIN:VCALENDAR", "VERSION:2.0",
                        "PRODID:-//browser test//EN", "BEGIN:VEVENT", "UID:crowd-" + i, "DTSTAMP:20260101T090000Z",
                        "DTSTART;VALUE=DATE:" + day.format(DateTimeFormatter.BASIC_ISO_DATE),
                        "DTEND;VALUE=DATE:" + day.plusDays(1).format(DateTimeFormatter.BASIC_ISO_DATE),
                        "SUMMARY:Crowd " + i, "END:VEVENT", "END:VCALENDAR", ""));
            CalendarEmptyTest.refresh(d);
            CalendarApp.monthView(d);
            String more = "Array.from(document.querySelectorAll('#calendar [role=\"gridcell\"] *'))"
                    + ".find(e => e.children.length === 0 && /^\\+\\d/.test(e.textContent.trim()))";
            String list = "document.querySelector('.pg-more-list:not([hidden])')";
            String details = "document.getElementById('event-popover').classList.contains('open')";
            CalendarApp.waitInFrame(d, "a day with more than it shows", more, 30_000);
            CalendarApp.inFrame(d, more + ".click(); return 1;");
            CalendarApp.waitInFrame(d, "the list of the day's entries", list, 10_000);
            CalendarApp.inFrame(d, "history.back(); return 1;");
            CalendarApp.waitInFrame(d, "Back to take the list away, with no step left to go back over",
                    "!document.querySelector('.pg-more-list') && !!(history.state && history.state.calendarRoot)", 10_000);
            CalendarApp.inFrame(d, more + ".click(); return 1;");
            CalendarApp.waitInFrame(d, "the list again", list, 10_000);
            CalendarApp.inFrame(d, "document.querySelector('.pg-more-list [data-search-event-id]').click(); return 1;");
            CalendarApp.waitInFrame(d, "the details of an entry in the list", details, 10_000);
            CalendarApp.inFrame(d, "history.back(); return 1;");
            CalendarApp.waitInFrame(d, "Back to close the details and take the list under them away",
                    "!document.querySelector('.pg-more-list') && !" + details, 10_000);
            System.out.println("  ok   Back closes the \"+N\" list, alone and under the details of one of its entries");

            // At a phone's width the + is by the right edge, and its menu opens on the screen, not off it;
            // a week number opens the phone's week, 3 days. The width is what the browser gives: Firefox
            // goes no narrower than about 500px.
            int width = ((Number) d.script("return window.outerWidth;")).intValue();
            int height = ((Number) d.script("return window.outerHeight;")).intValue();
            d.setWindowRect(400, 800);
            CalendarApp.waitInFrame(d, "the phone's toolbar",
                    "window.innerWidth <= 700 && !!document.getElementById('view-menu-button').offsetParent", 20_000);
            Object menu = CalendarApp.inFrame(d, "let add = document.getElementById('toolbar-add-button'); add.click();"
                    + "let m = document.getElementById('add-menu').getBoundingClientRect();"
                    + "let fits = m.width > 0 && m.left >= 0 && m.right <= window.innerWidth"
                    + "  && document.documentElement.scrollWidth <= window.innerWidth;"
                    + "add.click();"
                    + "return fits ? 'fits' : Math.round(m.left) + '..' + Math.round(m.right) + ' of ' + window.innerWidth;");
            if (! "fits".equals(menu))
                throw new AssertionError("The + menu should open within a phone's screen: " + menu);
            CalendarApp.inFrame(d, CalendarApp.click("view-menu-button")
                    + "document.querySelector('#view-menu [data-view=\"timeGridDay\"]').click(); return 1;");
            String weekLink = "Array.from(document.querySelectorAll('#calendar [role=\"link\"]'))"
                    + ".find(e => /^W\\s?\\d+$/.test(e.textContent.trim()))";
            CalendarApp.waitInFrame(d, "Day and its week number",
                    "document.getElementById('calendar').dataset.view === 'timeGridDay' && " + weekLink, 10_000);
            CalendarApp.inFrame(d, weekLink + ".click(); return 1;");
            CalendarApp.waitInFrame(d, "the week number to open 3 days, as the menu names it",
                    "document.getElementById('calendar').dataset.view === 'timeGrid3Day'"
                            + " && document.getElementById('view-menu-label').textContent === '3 days'", 10_000);
            d.setWindowRect(width, height);
            CalendarApp.waitInFrame(d, "the wide window again", "window.innerWidth > 700", 20_000);
            System.out.println("  ok   on a phone the + menu stays on the screen and a week number opens 3 days");

            // The host lays the frame out in its own time, and a frame that starts before it has has no
            // width at all: the app comes up as it would on a phone. Given its width, it is this wide
            // window's calendar after all: Month, every view in the toolbar, the calendar list where it fits.
            String frame = "document.querySelector('" + CalendarApp.FRAME + "')";
            d.script("let f = " + frame + "; f.style.maxWidth = '0px'; f.src = f.src; return 1;");
            CalendarApp.waitInFrame(d, "the app to start again in a frame with no width",
                    "window.innerWidth === 0 && document.getElementById('calendar').dataset.view === 'listWeek'", 60_000);
            d.script(frame + ".style.maxWidth = ''; return 1;");
            CalendarApp.waitInFrame(d, "the frame, given its width, to show the month, every view and the calendar list",
                    "window.innerWidth > 700 && document.getElementById('calendar').dataset.view === 'dayGridMonth'"
                            + " && ['Year', 'Month', 'Week', 'Day', 'Agenda'].every(name =>"
                            + "   Array.from(document.querySelectorAll('#calendar button')).some(b => b.textContent.trim() === name))"
                            + " && document.getElementById('sidebar').classList.contains('collapsed') === (window.innerWidth < 1200)",
                    20_000);
            System.out.println("  ok   a frame that starts before the host has sized it is the wide window's calendar once it has");
            System.out.println("PASS");
        } finally {
            if (own != null)
                own.close();
        }
    }
}
