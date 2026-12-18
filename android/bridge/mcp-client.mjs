import { spawn } from "node:child_process";

const MAX_STDERR_LINES = 30;
const PROTOCOL_VERSION = "2025-06-18";

export const abortError = () => {
  const error = new Error("Cancelled");
  error.name = "AbortError";
  return error;
};

export class McpClient {
  constructor({ nodePath, entryPath, cwd, env, onToolsChanged, onExit }) {
    this.nodePath = nodePath;
    this.entryPath = entryPath;
    this.cwd = cwd;
    this.env = env;
    this.onToolsChanged = onToolsChanged;
    this.onExit = onExit;
    this.child = undefined;
    this.nextId = 1;
    this.pending = new Map();
    this.buffer = "";
    this.stderrTail = [];
    this.closing = false;
    this.toolsDirty = false;
    this.serverInfo = { name: "rea", version: "unknown" };
    this.instructions = "";
  }

  async start() {
    this.child = spawn(this.nodePath, [this.entryPath, "mcp"], {
      cwd: this.cwd,
      env: this.env,
      stdio: ["pipe", "pipe", "pipe"],
    });
    this.child.stdout.setEncoding("utf8");
    this.child.stderr.setEncoding("utf8");
    this.child.stdout.on("data", (chunk) => this.handleStdout(chunk));
    this.child.stderr.on("data", (chunk) => this.handleStderr(chunk));
    this.child.stdin.on("error", () => undefined);
    this.child.on("error", (error) => this.handleExit(null, error));
    this.child.on("exit", (code, signal) => this.handleExit(code, signal));

    const init = await this.request("initialize", {
      protocolVersion: PROTOCOL_VERSION,
      capabilities: {},
      clientInfo: { name: "rea-android", version: "0.1.0" },
    });
    this.serverInfo = init?.serverInfo ?? this.serverInfo;
    this.instructions =
      typeof init?.instructions === "string" ? init.instructions : "";
    this.notify("notifications/initialized", {});
    return init;
  }

  handleStdout(chunk) {
    this.buffer += chunk;
    let newline = this.buffer.indexOf("\n");
    while (newline >= 0) {
      const line = this.buffer.slice(0, newline).trim();
      this.buffer = this.buffer.slice(newline + 1);
      if (line.length > 0) this.handleMessage(line);
      newline = this.buffer.indexOf("\n");
    }
  }

  handleStderr(chunk) {
    for (const rawLine of chunk.split("\n")) {
      const line = rawLine.trim();
      if (line.length === 0) continue;
      this.stderrTail.push(line);
      while (this.stderrTail.length > MAX_STDERR_LINES) this.stderrTail.shift();
    }
  }

  handleMessage(line) {
    let message;
    try {
      message = JSON.parse(line);
    } catch {
      return;
    }
    if (message.id !== undefined && message.method !== undefined) {
      this.handleServerRequest(message);
      return;
    }
    if (message.id !== undefined && this.pending.has(message.id)) {
      const entry = this.pending.get(message.id);
      this.pending.delete(message.id);
      entry.cleanup();
      if (message.error !== undefined) {
        const error = new Error(message.error.message ?? "MCP request failed");
        error.code = message.error.code;
        entry.reject(error);
      } else {
        entry.resolve(message.result);
      }
      return;
    }
    if (message.method === "notifications/tools/list_changed") {
      this.toolsDirty = true;
      this.onToolsChanged?.();
    }
  }

  handleServerRequest(message) {
    if (message.method === "ping") {
      this.write({ jsonrpc: "2.0", id: message.id, result: {} });
      return;
    }
    if (message.method === "roots/list") {
      this.write({ jsonrpc: "2.0", id: message.id, result: { roots: [] } });
      return;
    }
    this.write({
      jsonrpc: "2.0",
      id: message.id,
      error: {
        code: -32601,
        message: `Unsupported client method: ${message.method}`,
      },
    });
  }

  handleExit(code, detail) {
    if (this.exited) return;
    this.exited = true;
    const reason =
      detail instanceof Error ? detail.message : String(detail ?? "exit");
    const tail = this.stderrTail.join("\n").slice(-2000);
    const error = new Error(
      `REA engine process stopped (code ${String(code)}, ${reason})${tail ? `\n${tail}` : ""}`,
    );
    for (const entry of this.pending.values()) {
      entry.cleanup();
      entry.reject(error);
    }
    this.pending.clear();
    if (!this.closing) this.onExit?.(error);
  }

  write(message) {
    if (!this.child?.stdin || this.child.stdin.destroyed) return false;
    this.child.stdin.write(`${JSON.stringify(message)}\n`);
    return true;
  }

  notify(method, params) {
    this.write({ jsonrpc: "2.0", method, params });
  }

  request(method, params, signal) {
    const id = this.nextId;
    this.nextId += 1;
    return new Promise((resolve, reject) => {
      if (!this.child || this.exited) {
        reject(new Error("REA engine is not running."));
        return;
      }
      const onAbort = () => {
        if (!this.pending.has(id)) return;
        this.pending.delete(id);
        cleanup();
        this.notify("notifications/cancelled", {
          requestId: id,
          reason: "Cancelled by the user",
        });
        reject(abortError());
      };
      const cleanup = () => {
        if (signal) signal.removeEventListener("abort", onAbort);
      };
      this.pending.set(id, { resolve, reject, cleanup });
      if (signal) {
        if (signal.aborted) {
          onAbort();
          return;
        }
        signal.addEventListener("abort", onAbort, { once: true });
      }
      this.write({ jsonrpc: "2.0", id, method, params });
    });
  }

  async listTools() {
    const tools = [];
    let cursor;
    for (let page = 0; page < 50; page += 1) {
      const result = await this.request(
        "tools/list",
        cursor === undefined ? {} : { cursor },
      );
      if (Array.isArray(result?.tools)) tools.push(...result.tools);
      cursor = result?.nextCursor;
      if (typeof cursor !== "string" || cursor.length === 0) break;
    }
    this.toolsDirty = false;
    return tools;
  }

  callTool(name, args, signal) {
    return this.request("tools/call", { name, arguments: args }, signal);
  }

  close() {
    if (this.closing) return;
    this.closing = true;
    if (!this.child || this.exited) return;
    this.child.kill("SIGTERM");
    const timer = setTimeout(() => {
      if (!this.exited) this.child?.kill("SIGKILL");
    }, 1000);
    timer.unref();
  }
}
