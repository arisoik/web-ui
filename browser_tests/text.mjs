// what the desktop window shows: its address without the port's own noise, and the first words on the page
let page;
try { page = (await (await fetch('http://127.0.0.1:9347/json')).json()).find(p => p.type === 'page' && /^http:\/\/localhost:/.test(p.url)); } catch (e) {}
if (!page) { console.log('no page yet'); process.exit(2); }
const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((ok, fail) => { ws.onopen = ok; ws.onerror = fail; });
const text = await new Promise(ok => { ws.onmessage = m => ok(JSON.parse(m.data).result.result.value); ws.send(JSON.stringify({id: 1, method: 'Runtime.evaluate', params: {expression: 'document.body.innerText.trim().replace(/\\s+/g, " ").slice(0, 110)', returnByValue: true}})); });
ws.close();
if (!text || text.length < 12) { console.log('page still empty'); process.exit(3); }
console.log(page.url.replace(/local-auth=[0-9a-f]+/, 'local-auth=...') + ' "' + text + '"');
process.exit(0);
