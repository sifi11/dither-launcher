// What an agent's account has used, for agents with no command that says so. Usage.kt reads the
// answers, which are printed as they came, one JSON object a line. Nothing here calls a model.
//
//   node usage.mjs copilot|grok|cursor|pi
import { spawn, spawnSync } from "node:child_process";
import { createReadStream, existsSync, readFileSync, readdirSync, statSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";
import { createInterface } from "node:readline";

const print = (value) => console.log(JSON.stringify(value));
const json = (text) => {
  try {
    return JSON.parse(text);
  } catch {
    return null;
  }
};

/** Runs an agent as a JSON-RPC server, sends it requests, and resolves with the answer to the last one. */
function ask(command, args, requests, framed) {
  return new Promise((resolve) => {
    const child = spawn(command, args, { stdio: ["pipe", "pipe", "ignore"] });
    const last = requests.at(-1).id;
    const finish = (answer) => {
      clearTimeout(timer);
      child.kill();
      resolve(answer);
    };
    const timer = setTimeout(() => finish(null), 60_000);
    child.on("error", () => finish(null));
    child.on("exit", () => finish(null));
    child.stdin.on("error", () => {});
    const heard = (text) => {
      const message = json(text);
      if (message?.id === last && !message.method) finish(message);
    };
    let buffer = Buffer.alloc(0);
    child.stdout.on("data", (chunk) => {
      buffer = Buffer.concat([buffer, chunk]);
      while (true) {
        if (framed) {
          const head = buffer.indexOf("\r\n\r\n");
          const length = head < 0 ? NaN : Number(/content-length: *(\d+)/i.exec(buffer.subarray(0, head))?.[1]);
          if (!(buffer.length >= head + 4 + length)) return;
          heard(buffer.subarray(head + 4, head + 4 + length).toString());
          buffer = buffer.subarray(head + 4 + length);
        } else {
          const end = buffer.indexOf("\n");
          if (end < 0) return;
          heard(buffer.subarray(0, end).toString());
          buffer = buffer.subarray(end + 1);
        }
      }
    });
    for (const request of requests) {
      const text = JSON.stringify({ jsonrpc: "2.0", ...request });
      child.stdin.write(framed ? `Content-Length: ${Buffer.byteLength(text)}\r\n\r\n${text}` : text + "\n");
    }
  });
}

/** The server mode the Copilot SDK talks to. */
async function copilot() {
  const answer = await ask("copilot", ["--headless", "--stdio", "--no-auto-update"], [{ id: 1, method: "account.getQuota", params: {} }], true);
  if (answer?.result) print(answer.result);
}

/** What /usage asks inside Grok. Versions that run a background service answer `grok usage` instead. */
async function grok() {
  const answer = await ask("grok", ["agent", "stdio"], [
    { id: 1, method: "initialize", params: { protocolVersion: 1, clientCapabilities: {} } },
    { id: 2, method: "_x.ai/billing", params: {} },
  ], false);
  if (answer?.result) print(answer.result);
  else spawnSync("grok", ["usage", "--json"], { stdio: ["ignore", "inherit", "ignore"], timeout: 20_000 });
}

/** What /usage asks inside Cursor, with Cursor's own sign-in and from Cursor's own server. */
async function cursor() {
  const file = join(process.env.XDG_CONFIG_HOME || join(homedir(), ".config"), "cursor", "auth.json");
  const token = existsSync(file) ? json(readFileSync(file, "utf8"))?.accessToken : null;
  if (!token) return;
  const call = async (method) => {
    const response = await fetch(`${process.env.CURSOR_API_BASE_URL || "https://api2.cursor.sh"}/aiserver.v1.DashboardService/${method}`, {
      method: "POST",
      headers: { authorization: `Bearer ${token}`, "content-type": "application/json", "connect-protocol-version": "1" },
      body: "{}",
      redirect: "error",
      signal: AbortSignal.timeout(20_000),
    });
    return response.ok ? response.json() : null;
  };
  const [usage, plan] = await Promise.all([call("GetCurrentPeriodUsage"), call("GetPlanInfo").catch(() => null)]);
  if (usage) print({ usage, plan });
}

/** Adds up the cost Pi writes beside each answer in its sessions. A subscription's answers have a price too, but nobody pays it. */
async function pi() {
  const home = join(homedir(), ".pi", "agent");
  const auth = existsSync(join(home, "auth.json")) ? json(readFileSync(join(home, "auth.json"), "utf8")) : null;
  const subscriptions = new Set(Object.entries(auth ?? {}).filter(([, login]) => login?.type === "oauth").map(([provider]) => provider));
  const now = new Date();
  const day = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
  const month = new Date(now.getFullYear(), now.getMonth(), 1).getTime();
  // Forking a session copies its entries, so each is counted once.
  const seen = new Set();
  const spent = { today: 0, month: 0 };
  const sessions = join(home, "sessions");
  const files = existsSync(sessions) ? readdirSync(sessions, { recursive: true }).filter((f) => f.endsWith(".jsonl")).map((f) => join(sessions, f)) : [];
  for (const path of files) {
    if (statSync(path).mtimeMs < month) continue;
    for await (const line of createInterface({ input: createReadStream(path), crlfDelay: Infinity })) {
      if (!line.includes('"cost"')) continue;
      const entry = json(line);
      const cost = (entry?.usage ?? entry?.message?.usage)?.cost?.total;
      const at = Date.parse(entry?.timestamp);
      const id = `${entry?.id} ${entry?.timestamp}`;
      if (!(cost > 0) || !(at >= month) || seen.has(id)) continue;
      seen.add(id);
      if (subscriptions.has(entry.provider ?? entry.message?.provider)) continue;
      spent.month += cost;
      if (at >= day) spent.today += cost;
    }
  }
  if (files.length || auth && Object.keys(auth).length) print({ ...spent, subscription: subscriptions.size > 0 });
}

await { copilot, grok, cursor, pi }[process.argv[2]]?.();
process.exit(0);
