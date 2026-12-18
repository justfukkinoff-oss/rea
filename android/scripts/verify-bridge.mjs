import { execFileSync, spawn } from "node:child_process";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { createServer } from "node:http";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const runtime = join(here, "..", "build-runtime", "runtime");
const workspace = mkdtempSync(join(tmpdir(), "rea-android-bridge-"));
writeFileSync(join(workspace, "hello.txt"), "REA Android bridge test file.\n");
execFileSync("zip", ["-q", join(workspace, "sample.zip"), "hello.txt"], {
  cwd: workspace,
});

let modelCalls = 0;
let toolsBeforeDiscovery = [];
let toolsAfterDiscovery = [];
let inspectedToolResult = "";
let finished = false;

const respond = (res, payload) => {
  if (!res.headersSent) {
    res.writeHead(200, {
      "Content-Type": "text/event-stream",
      "Cache-Control": "no-cache",
    });
  }
  res.write(`data: ${JSON.stringify(payload)}\n\n`);
};
const finishStream = (res) => {
  res.write("data: [DONE]\n\n");
  res.end();
};

const server = createServer((req, res) => {
  let body = "";
  req.on("data", (chunk) => {
    body += chunk;
  });
  req.on("end", () => {
    const request = JSON.parse(body);
    modelCalls += 1;
    const names = (request.tools ?? []).map((tool) => tool.function.name);
    if (modelCalls === 1) {
      toolsBeforeDiscovery = names;
      respond(res, {
        choices: [
          { delta: { reasoning_content: "Load the artifact tool first." } },
        ],
      });
      respond(res, {
        choices: [
          {
            delta: {
              tool_calls: [
                {
                  index: 0,
                  id: "call_discover",
                  type: "function",
                  function: { name: "discover_tools", arguments: '{"names":' },
                },
              ],
            },
          },
        ],
      });
      respond(res, {
        choices: [
          {
            delta: {
              tool_calls: [
                {
                  index: 0,
                  function: { arguments: '["inspect_artifact"],"load":true}' },
                },
              ],
            },
          },
        ],
      });
      respond(res, { choices: [{ delta: {}, finish_reason: "tool_calls" }] });
    } else if (modelCalls === 2) {
      toolsAfterDiscovery = names;
      respond(res, {
        choices: [
          {
            delta: {
              tool_calls: [
                {
                  index: 0,
                  id: "call_inspect",
                  type: "function",
                  function: {
                    name: "inspect_artifact",
                    arguments: JSON.stringify({
                      path: join(workspace, "sample.zip"),
                    }),
                  },
                },
              ],
            },
          },
        ],
      });
      respond(res, { choices: [{ delta: {}, finish_reason: "tool_calls" }] });
    } else {
      const toolMessage = request.messages.at(-1);
      inspectedToolResult = String(toolMessage?.content ?? "");
      respond(res, { choices: [{ delta: { content: "The file " } }] });
      respond(res, {
        choices: [{ delta: { content: "`sample.zip` is a ZIP archive." } }],
      });
      respond(res, { choices: [{ delta: {}, finish_reason: "stop" }] });
    }
    finishStream(res);
  });
});

const fail = (message) => {
  if (finished) return;
  finished = true;
  console.error(`Bridge verification failed: ${message}`);
  child?.kill();
  server.close();
  rmSync(workspace, { recursive: true, force: true });
  process.exit(1);
};

let child;
const timer = setTimeout(() => fail("timed out after 60 seconds"), 60_000);

server.listen(0, "127.0.0.1", () => {
  const port = server.address().port;
  child = spawn(
    process.execPath,
    [
      join(runtime, "bridge", "bridge.mjs"),
      "--runtime-dir",
      runtime,
      "--workspace-dir",
      workspace,
    ],
    {
      env: {
        ...process.env,
        NODE_NO_WARNINGS: "1",
        SSL_CERT_FILE: join(runtime, "certs", "cert.pem"),
        HOME: workspace,
        TMPDIR: workspace,
        XDG_CACHE_HOME: join(workspace, ".cache"),
        XDG_CONFIG_HOME: join(workspace, ".config"),
        XDG_DATA_HOME: join(workspace, ".data"),
      },
      stdio: ["pipe", "pipe", "pipe"],
    },
  );

  const events = [];
  let buffer = "";
  let stderr = "";
  child.stderr.on("data", (chunk) => {
    stderr += String(chunk).slice(0, 4000);
  });
  child.stdout.on("data", (chunk) => {
    buffer += chunk;
    let newline;
    while ((newline = buffer.indexOf("\n")) >= 0) {
      const line = buffer.slice(0, newline).trim();
      buffer = buffer.slice(newline + 1);
      if (!line) continue;
      let event;
      try {
        event = JSON.parse(line);
      } catch {
        fail(`bridge printed non-JSON output: ${line.slice(0, 200)}`);
        return;
      }
      events.push(event);
      if (event.type === "ready") {
        child.stdin.write(
          `${JSON.stringify({
            type: "configure",
            baseUrl: `http://127.0.0.1:${port}/v1`,
            model: "mock-model",
            apiKey: "test-key",
          })}\n`,
        );
        child.stdin.write(
          `${JSON.stringify({ type: "chat", text: "What is in my file?" })}\n`,
        );
      } else if (event.type === "fatal") {
        fail(`fatal event: ${event.message}`);
      } else if (event.type === "error") {
        fail(`error event: ${event.message}`);
      } else if (event.type === "done") {
        if (event.reason !== "complete" && event.reason !== "stop")
          fail(`unexpected done reason: ${event.reason}`);
        const finalText = events
          .filter((item) => item.type === "assistant_delta")
          .map((item) => item.text)
          .join("");
        const inspected = events.find(
          (item) =>
            item.type === "tool_end" && item.name === "inspect_artifact",
        );
        if (!events.some((item) => item.type === "configured"))
          fail("missing configured event");
        if (modelCalls !== 3) fail(`expected 3 model calls, got ${modelCalls}`);
        if (!toolsBeforeDiscovery.includes("discover_tools"))
          fail("missing discover_tools");
        if (!toolsAfterDiscovery.includes("inspect_artifact"))
          fail("inspect_artifact was not added after discover_tools");
        if (!inspected?.ok)
          fail(
            `inspect_artifact tool did not succeed: ${inspected?.detail ?? "no tool_end event"}`,
          );
        if (!inspectedToolResult.includes("sample.zip"))
          fail("tool result did not reach the model");
        if (!finalText.includes("sample.zip"))
          fail("final text did not stream");
        finished = true;
        clearTimeout(timer);
        child.kill();
        server.close();
        rmSync(workspace, { recursive: true, force: true });
        console.log(
          `Bridge verification passed: ${events.length} events, ${modelCalls} model calls, tool inventory ${toolsBeforeDiscovery.length} -> ${toolsAfterDiscovery.length}.`,
        );
        process.exit(0);
      }
    }
  });
  child.on("exit", (code) => {
    if (!finished)
      fail(`bridge exited with code ${code}: ${stderr.slice(-500)}`);
  });
});
