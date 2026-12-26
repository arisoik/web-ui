// check.js <dir>: what the probe saw and what the stand-in server was sent, against the agreed menu
const fs = require('fs'), path = require('path');
const dir = process.argv[2];
const probe = fs.readFileSync(path.join(dir, 'probe.log'), 'utf8').split(/\r?\n/);
const calls = fs.readFileSync(path.join(dir, 'calls.log'), 'utf8').split(/\r?\n/).filter(l => l.length > 0);
let failed = 0;
const check = (ok, what) => {
    console.log((ok ? '  ok   ' : '  FAILED ') + what);
    if (! ok) { failed++; console.log('::error::' + what); }
};
const line = start => probe.find(l => l.startsWith(start)) || '';

const pause = 'Pause for 1 hour, Pause until tomorrow, Pause until I resume';
const states = {
    'none': ['Peergos | No folders are being synced', '(grey) No folders are being synced, ---, Open Peergos, ---, Quit Peergos'],
    'synced': ['Peergos | Everything is up to date', '(grey) Everything is up to date, ---, Open Peergos, ---, Sync now, ' + pause + ', ---, Quit Peergos'],
    'syncing': ['Peergos | Syncing 1 folder, 105 of 300 files', '(grey) Syncing 1 folder, 105 of 300 files, ---, Open Peergos, ---, ' + pause + ', ---, Quit Peergos'],
    'pending': ['Peergos | Waiting to sync', '(grey) Waiting to sync, ---, Open Peergos, ---, ' + pause + ', ---, Quit Peergos'],
    'paused': ['Peergos | Syncing is paused until 18:30', '(grey) Syncing is paused until 18:30, ---, Open Peergos, ---, Resume sync, ---, Quit Peergos'],
    'error': ['Peergos | 1 folder needs attention', '1 folder needs attention, ---, Open Peergos, ---, Sync now, ' + pause + ', ---, Quit Peergos'],
    // two lines leave no room for the name in the 63 characters Windows gives a label
    'error-paused': ['Syncing is paused until tomorrow | 12 folders need attention', '(grey) Syncing is paused until tomorrow, 12 folders need attention, ---, Open Peergos, ---, Resume sync, ---, Quit Peergos'],
    'mounted': ['Peergos | Everything is up to date', '(grey) Everything is up to date, ---, Open Peergos, Open drive folder, ---, Sync now, ' + pause + ', ---, Quit Peergos'],
};
for (const [name, [label, menu]] of Object.entries(states)) {
    const got = line(name + ': label ');
    check(got === name + ': label [' + label + '] menu [' + menu + ']', name + ': ' + (got || 'not reported'));
    for (const kind of ['icon', 'menu'])
        check(fs.existsSync(path.join(dir, 'shots', name + '-' + kind + '.png')), name + ': picture of the ' + kind);
}
check(! probe.some(l => l.startsWith('FAILED') || l.startsWith('NOT IN THE MENU')), 'every step ran and every entry was in the menu');

// every call carries the token, and each entry sent what it says
check(calls.every(l => l.endsWith(' token=probe-token')), 'every call carries the local token');
const sent = calls.map(l => l.split(' ')[1]).filter(a => a !== 'sync/status' && a !== 'mount/get-config' && a !== 'webauthn/host');
console.log('sent, apart from the polls: ' + sent.join(', '));
const times = /^now (\d+), next midnight here (\d+)/.exec(line('now '));
check(times != null, 'the probe gave its clock');
if (times != null) {
    const now = Number(times[1]), midnight = times[2];
    check(sent.length === 6, 'six calls for six entries');
    check(sent[0] === 'sync/sync-now', 'Sync now: ' + sent[0]);
    const hour = /^sync\/pause\?until=(\d+)$/.exec(sent[1] || '');
    check(hour != null && Math.abs(Number(hour[1]) - now - 3600000) < 120000, 'Pause for 1 hour: ' + sent[1] + ', an hour from ' + now);
    check(sent[2] === 'sync/pause?until=' + midnight, 'Pause until tomorrow: ' + sent[2] + ', the next midnight here');
    check(sent[3] === 'sync/pause', 'Pause until I resume: ' + sent[3]);
    check(sent[4] === 'mount/open', 'Open drive folder: ' + sent[4]);
    check(sent[5] === 'sync/sync-now', 'Resume sync: ' + sent[5]);
}
const after = line('after the pick: ');
check(/window shown True/.test(after) && /#.*sync/i.test(after), 'the attention entry opens the window on the Sync page: ' + after);
check(/window shown True/.test(line('after Open Peergos: ')), 'Open Peergos shows the window: ' + line('after Open Peergos: '));
for (const tone of ['ok', 'busy', 'paused', 'pending', 'error'])
    for (const size of [16, 20, 24, 32])
        if (! fs.existsSync(path.join(dir, 'shots', 'sign-' + tone + '-' + size + '.png')))
            check(false, 'sign ' + tone + ' at ' + size);
console.log(failed === 0 ? 'ALL OK' : failed + ' FAILED');
process.exit(failed === 0 ? 0 : 1);
