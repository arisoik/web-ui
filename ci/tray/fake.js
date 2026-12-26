// fake.js <port> <dir>: stands in for the local server. Answers sync/status from <dir>/status.json and
// mount/get-config from <dir>/mount.json, read on each call, and writes every call to <dir>/calls.log
const http = require('http'), fs = require('fs'), path = require('path');
const [port, dir] = process.argv.slice(2);
http.createServer((req, res) => {
    const api = req.url.replace('/peergos/v0/', '');
    if (req.method === 'GET') {
        res.writeHead(200, {'Content-Type': 'text/html'});
        res.end('<body style="font:28px sans-serif;padding:40px"><p>stand-in page</p><p id="h"></p><script>'
            + 'const show = () => document.getElementById("h").textContent = "fragment: " + decodeURIComponent(location.hash);'
            + 'addEventListener("hashchange", show); show();</script>');
        return;
    }
    fs.appendFileSync(path.join(dir, 'calls.log'), new Date().toISOString().slice(11, 19) + ' ' + api
        + ' token=' + (req.headers['x-peergos-local-token'] || '') + '\n');
    let body = '{}';
    try {
        if (api === 'sync/status') body = fs.readFileSync(path.join(dir, 'status.json'), 'utf8');
        if (api === 'mount/get-config') body = fs.readFileSync(path.join(dir, 'mount.json'), 'utf8');
    } catch (e) { res.writeHead(500); res.end(); return; }
    res.writeHead(200, {'Content-Type': 'application/json'});
    res.end(body);
}).listen(Number(port), 'localhost');
