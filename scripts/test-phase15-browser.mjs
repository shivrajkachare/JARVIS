// Run from the repository root after a current production build, with Edge installed.
import assert from "node:assert/strict";
import { spawn, execFileSync } from "node:child_process";
import { once } from "node:events";
import { readFile, mkdir, mkdtemp } from "node:fs/promises";
import { createServer } from "node:http";
import { createRequire } from "node:module";
import path from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import { parseSnapshot } from "../frontend/src/lib/observability-snapshot.mjs";

const root = fileURLToPath(new URL("../", import.meta.url));
const web = path.join(root, "frontend");
const edge = path.join(process.env["ProgramFiles(x86)"], "Microsoft/Edge/Application/msedge.exe");
const require = createRequire(path.join(web, "package.json"));
process.env.NODE_ENV = "production";
process.env.NEXT_TELEMETRY_DISABLED = "1";
process.env.JARVIS_FRONTEND_MODE = "backend";
const snapshot = execFileSync("powershell.exe", ["-NoProfile", "-ExecutionPolicy", "RemoteSigned",
  "-File", path.join(root, "scripts/Get-JarvisObservability.ps1")], { encoding: "utf8", timeout: 20000 });
const measured = parseSnapshot(snapshot);
const app = require("next")({ dir: web, dev: false, hostname: "127.0.0.1" });
const server = createServer(app.getRequestHandler());
let browser, socket;
async function waitFor(action, description) {
  const until = Date.now() + 15000;
  do {
    const result = await action();
    if (result) return result;
    await delay(150);
  } while (Date.now() < until);
  throw new Error(description);
}

try {
  await app.prepare();
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  const origin = "http://127.0.0.1:" + server.address().port;
  const api = await fetch(origin + "/api/v1/conversations", { redirect: "error", signal: AbortSignal.timeout(5000) });
  assert.equal(api.status, 503);
  assert.match(api.headers.get("content-type"), /application\/problem\+json/);
  await api.arrayBuffer();
  const tmp = path.join(root, "tmp", "phase15");
  await mkdir(tmp, { recursive: true });
  const profile = await mkdtemp(path.join(tmp, "edge-"));
  browser = spawn(edge, ["--headless", "--no-first-run", "--disable-extensions", "--disable-sync",
    "--disable-background-networking", "--disable-component-update", "--disable-gpu",
    "--remote-debugging-address=127.0.0.1", "--remote-debugging-port=0", "--user-data-dir=" + profile,
    "about:blank"], { windowsHide: true, stdio: "ignore" });
  await once(browser, "spawn");
  const portFile = await waitFor(async () => {
    if (browser.exitCode !== null) throw new Error("Isolated Edge exited before startup");
    try { return await readFile(path.join(profile, "DevToolsActivePort"), "utf8"); }
    catch (error) { if (error.code !== "ENOENT") throw error; }
  }, "Timed out waiting for isolated Edge");
  const port = Number(portFile.split(/\r?\n/)[0]);
  assert.ok(Number.isInteger(port) && port > 0 && port <= 65535);
  const pages = await (await fetch("http://127.0.0.1:" + port + "/json/list", {signal: AbortSignal.timeout(5000)})).json();
  const target = new URL(pages.find(page => page.type === "page" && page.url === "about:blank").webSocketDebuggerUrl);
  assert.equal(target.origin, "ws://127.0.0.1:" + port);
  socket = new WebSocket(target);
  await once(socket, "open", {signal: AbortSignal.timeout(5000)});
  let seq = 0;
  const pending = new Map();
  socket.addEventListener("message", event => {
    const reply = JSON.parse(event.data);
    pending.get(reply.id)?.(reply);
  });
  async function command(method, params = {}) {
    const id = ++seq;
    let timer;
    try {
      const reply = await new Promise((resolve, reject) => {
        timer = setTimeout(() => reject(new Error("Browser command timed out: " + method)), 5000);
        pending.set(id, resolve);
        socket.send(JSON.stringify({ id, method, params }));
      });
      assert.ok(!reply.error, method);
      return reply.result;
    } finally { clearTimeout(timer); pending.delete(id); }
  }
  async function evaluate(expression) {
    const r = await command("Runtime.evaluate", { expression, returnByValue: true });
    assert.ok(!r.exceptionDetails, "Browser interaction failed");
    return r.result.value;
  }
  const nav = name => "Array.from(document.querySelectorAll('nav button')).find(b => b.textContent === " + JSON.stringify(name) + ")";
  const click = label => evaluate("Array.from(document.querySelectorAll('button')).find(b => b.textContent === " + JSON.stringify(label) + ").click()");
  async function input(value) {
    await evaluate("(() => {const e=document.querySelector('#diagnostic-snapshot'); Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value').set.call(e," + JSON.stringify(value) + ");e.dispatchEvent(new Event('input',{bubbles:true}));})()");
    await waitFor(() => evaluate("Array.from(document.querySelectorAll('button')).some(b => b.textContent === 'Load snapshot' && !b.disabled)"), "Paste did not enable import");
  }
  await command("Page.navigate", { url: origin });
  await waitFor(() => evaluate("document.querySelectorAll('nav button').length === 7"), "Missing navigation");
  for (const name of ["Tasks","Memory","Voice","Desktop","Jobs","Settings","Chat","Settings"]) {
    await waitFor(async () => {
      await evaluate(nav(name) + ".click()");
      return evaluate(nav(name) + ".getAttribute('aria-current') === 'page'");
    }, "Navigation failed: " + name);
  }
  await input(snapshot);
  await click("Load snapshot");
  await waitFor(() => evaluate("document.body.innerText.includes(" + JSON.stringify(measured.timestamp) + ")"), "Real import failed");
  assert.equal(await evaluate("document.querySelectorAll('[aria-live=polite] li').length"), 10);
  await click("Clear snapshot");
  await input("invalid synthetic observation");
  await click("Load snapshot");
  await waitFor(() => evaluate("!!document.querySelector('[role=alert]')"), "Invalid input had no feedback");
  await input(snapshot);
  await click("Load snapshot");
  await evaluate(nav("Chat") + ".click()");
  await waitFor(() => evaluate("!document.querySelector('#diagnostic-snapshot')"), "Settings did not unmount");
  await evaluate(nav("Settings") + ".click()");
  await waitFor(() => evaluate("!!document.querySelector('#diagnostic-snapshot')"), "Settings did not reopen");
  assert.equal(await evaluate("document.body.innerText.includes(" + JSON.stringify(measured.timestamp) + ")"), false);
  await command("Emulation.setDeviceMetricsOverride", { width: 390, height: 844, deviceScaleFactor: 1, mobile: true });
  assert.ok(await evaluate("document.documentElement.scrollWidth <= window.innerWidth"), "Narrow layout overflows");
  console.log("PASS production 503, seven sections, real snapshot, invalid input, clear, navigation reset and narrow layout");
  await command("Browser.close");
} finally {
  socket?.close();
  if (browser?.pid && browser.exitCode === null) {
    try { await once(browser, "exit", {signal: AbortSignal.timeout(3500)}); }
    catch { if (browser.exitCode === null) browser.kill(); }
  }
  if (server.listening) { server.closeAllConnections(); await new Promise(resolve => server.close(resolve)); }
  await app.close();
}
