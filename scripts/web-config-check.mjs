#!/usr/bin/env node
// The two web images' standalone servers, as `npm run build` leaves them and as their images run
// them, take their addresses from the environment at start; web-check runs this after the build.
// For the AIsolate UI, then the chat: two environments whose every value differs give two
// /api/config answers, so nothing was frozen at build; a malformed required URL stops the server
// at start with exit 1, naming the variable and quoting nothing of the value. One PASS or FAIL
// line a case; the first FAIL exits 1. Node alone, no dependency: CI's node image runs it as it
// is. No server outlives the script, whichever way it ends.
import { spawn } from "node:child_process";
import { existsSync } from "node:fs";
import { createServer } from "node:net";
import { dirname, join, relative } from "node:path";
import { fileURLToPath } from "node:url";
import { isDeepStrictEqual } from "node:util";

const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const serverJs = (dir) => join(root, "apps", dir, ".next/standalone/apps", dir, "server.js");
const WAIT_MS = 30_000;
// Refused for its scheme; the password and the host must not reach the log all the same.
const BAD_URL = "ftp://user:hunter2@bad.example.com";

const images = [
  {
    name: "the AIsolate UI",
    dir: "frontend",
    required: "AISOLATE_UI_BACKEND_URL",
    a: {
      env: {
        AISOLATE_UI_BACKEND_URL: "https://backend-a.example.com",
        AISOLATE_UI_OIDC_AUTHORITY: "https://idp-a.example.com/realms/a",
        AISOLATE_UI_OIDC_CLIENT_ID: "ui-a",
        AISOLATE_UI_TRACE_URL: "https://trace-a.example.com/trace/{trace_id}",
        AISOLATE_UI_CHAT_URL: "https://chat-a.example.com",
        AISOLATE_UI_DOCS_URL: "https://docs-a.example.com/docs",
        AISOLATE_UI_SOURCE_URL: "https://source-a.example.com/aisolate",
        AISOLATE_UI_ALLOW_HTTP: "false",
      },
      expected: {
        backendUrl: "https://backend-a.example.com",
        oidcAuthority: "https://idp-a.example.com/realms/a",
        oidcClientId: "ui-a",
        traceUrl: "https://trace-a.example.com/trace/{trace_id}",
        chatUrl: "https://chat-a.example.com",
        docsUrl: "https://docs-a.example.com/docs",
        sourceUrl: "https://source-a.example.com/aisolate",
      },
    },
    // http: throughout, which only the flag admits: B's flag is read at start too.
    b: {
      env: {
        AISOLATE_UI_BACKEND_URL: "http://backend-b.example.com:8080",
        AISOLATE_UI_OIDC_AUTHORITY: "http://idp-b.example.com:8081/realms/b",
        AISOLATE_UI_OIDC_CLIENT_ID: "ui-b",
        AISOLATE_UI_TRACE_URL: "http://trace-b.example.com:16686/trace/{trace_id}",
        AISOLATE_UI_CHAT_URL: "http://chat-b.example.com:3002",
        AISOLATE_UI_DOCS_URL: "http://docs-b.example.com:8082/help",
        AISOLATE_UI_SOURCE_URL: "http://source-b.example.com:8083/fork",
        AISOLATE_UI_ALLOW_HTTP: "true",
      },
      expected: {
        backendUrl: "http://backend-b.example.com:8080",
        oidcAuthority: "http://idp-b.example.com:8081/realms/b",
        oidcClientId: "ui-b",
        traceUrl: "http://trace-b.example.com:16686/trace/{trace_id}",
        chatUrl: "http://chat-b.example.com:3002",
        docsUrl: "http://docs-b.example.com:8082/help",
        sourceUrl: "http://source-b.example.com:8083/fork",
      },
    },
  },
  {
    name: "the chat",
    dir: "chat",
    required: "AISOLATE_CHAT_RELEASE_URL",
    a: {
      env: {
        AISOLATE_CHAT_RELEASE_URL: "https://release-a.example.com",
        AISOLATE_CHAT_AIRLOCK_ID: "airlock-a",
        AISOLATE_CHAT_ALLOW_HTTP: "false",
      },
      expected: { releaseUrl: "https://release-a.example.com", airlockId: "airlock-a" },
    },
    b: {
      env: {
        AISOLATE_CHAT_RELEASE_URL: "http://release-b.example.com:8080",
        AISOLATE_CHAT_AIRLOCK_ID: "airlock-b",
        AISOLATE_CHAT_ALLOW_HTTP: "true",
      },
      expected: { releaseUrl: "http://release-b.example.com:8080", airlockId: "airlock-b" },
    },
  },
];

// Killed however the script ends (a FAIL, a throw, a signal), so no server is left listening.
const running = new Set();
process.on("exit", () => running.forEach((child) => child.kill("SIGKILL")));
for (const signal of ["SIGINT", "SIGTERM", "SIGHUP"]) process.on(signal, () => process.exit(1));

function freePort() {
  return new Promise((resolve, reject) => {
    const probe = createServer();
    probe.on("error", reject);
    probe.listen(0, "127.0.0.1", () => {
      const { port } = probe.address();
      probe.close(() => resolve(port));
    });
  });
}

async function start(dir, values) {
  const port = await freePort();
  // Only the case's values beside what the server needs: a variable of the shell running the
  // script cannot change an answer.
  const env = { PATH: process.env.PATH, HOSTNAME: "127.0.0.1", PORT: String(port), ...values };
  const child = spawn(process.execPath, [serverJs(dir)], {
    env,
    stdio: ["ignore", "pipe", "pipe"],
  });
  running.add(child);
  const server = { url: `http://127.0.0.1:${port}`, stdout: "", stderr: "", exit: null };
  child.stdout.setEncoding("utf8").on("data", (chunk) => (server.stdout += chunk));
  child.stderr.setEncoding("utf8").on("data", (chunk) => (server.stderr += chunk));
  // On close, not exit: the output is complete only once the pipes are.
  const closed = new Promise((resolve) =>
    child.on("close", (code, signal) => {
      running.delete(child);
      server.exit = { code, signal };
      resolve();
    }),
  );
  server.stop = () => {
    child.kill("SIGKILL");
    return closed;
  };
  return server;
}

/** The first answer `accept` takes, or null once the server has exited or WAIT_MS has passed. */
async function poll(server, path, accept) {
  const deadline = Date.now() + WAIT_MS;
  while (server.exit === null && Date.now() < deadline) {
    try {
      const response = await fetch(server.url + path, { signal: AbortSignal.timeout(2_000) });
      if (accept(response)) return response;
      await response.body?.cancel();
    } catch {
      // Not listening yet, or gone: the loop's condition tells which.
    }
    await new Promise((resolve) => setTimeout(resolve, 200));
  }
  return null;
}

const exited = (server) =>
  server.exit === null
    ? ""
    : `; it exited with ${server.exit.code ?? server.exit.signal}: ${server.stderr.trim()}`;

async function answers(image, { env, expected }) {
  const server = await start(image.dir, env);
  try {
    const response = await poll(server, "/api/config", (r) => r.status === 200);
    if (!response) throw new Error(`no 200 from /api/config within 30 s${exited(server)}`);
    const body = await response.json();
    if (!isDeepStrictEqual(body, expected)) {
      throw new Error(`answered ${JSON.stringify(body)}, expected ${JSON.stringify(expected)}`);
    }
    const cacheControl = response.headers.get("cache-control");
    if (cacheControl !== "no-store") throw new Error(`Cache-Control is ${cacheControl}`);
  } finally {
    await server.stop();
  }
}

async function refuses(image) {
  const server = await start(image.dir, { ...image.a.env, [image.required]: BAD_URL });
  try {
    // Requests too, as a server that checked only on its first request would need one; either
    // way only an exit passes.
    await poll(server, "/", () => false);
    if (server.exit === null) throw new Error("still serving after 30 s: nothing stopped it");
    if (server.exit.code !== 1) {
      throw new Error(`exited with ${server.exit.code ?? server.exit.signal}, not 1`);
    }
    if (!server.stderr.includes(`AIsolate: ${image.required} `)) {
      throw new Error(`stderr does not name ${image.required}: ${server.stderr.trim()}`);
    }
    for (const secret of ["hunter2", "bad.example.com"]) {
      if ((server.stdout + server.stderr).includes(secret)) {
        throw new Error(`its output quotes ${secret}`);
      }
    }
  } finally {
    await server.stop();
  }
}

async function check(title, run) {
  try {
    await run();
  } catch (e) {
    console.log(`FAIL ${title}: ${e.message}`);
    process.exit(1);
  }
  console.log(`PASS ${title}`);
}

for (const image of images) {
  if (!existsSync(serverJs(image.dir))) {
    console.log(`FAIL ${relative(root, serverJs(image.dir))} is missing: run npm run build first`);
    process.exit(1);
  }
}
for (const image of images) {
  await check(`${image.name} answers environment A at /api/config, no-store`, () =>
    answers(image, image.a),
  );
  await check(
    `${image.name} answers environment B with B's values: nothing was frozen at build`,
    () => answers(image, image.b),
  );
  await check(
    `${image.name} exits 1 at start on a malformed ${image.required}, quoting none of it`,
    () => refuses(image),
  );
}
