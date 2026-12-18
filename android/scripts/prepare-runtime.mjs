#!/usr/bin/env node

import { spawnSync } from "node:child_process";
import { createHash } from "node:crypto";
import {
  chmodSync,
  copyFileSync,
  cpSync,
  existsSync,
  lstatSync,
  mkdirSync,
  readFileSync,
  readdirSync,
  rmSync,
  statSync,
  writeFileSync,
} from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import {
  infoPath as workspaceInfoPath,
  licensesPath as rootfsLicensesPath,
  prepareWorkspace,
  rootfsDirectory,
  symlinksPath as rootfsSymlinksPath,
} from "./prepare-workspace.mjs";

const scriptDirectory = dirname(fileURLToPath(import.meta.url));
const androidDirectory = resolve(scriptDirectory, "..");
const root = resolve(androidDirectory, "..");
const buildDirectory = join(androidDirectory, "build-runtime");
const downloadsDirectory = join(buildDirectory, "downloads");
const packagesDirectory = join(buildDirectory, "packages");
const prodDirectory = join(buildDirectory, "prod-deps");
const runtimeStage = join(buildDirectory, "runtime");
const assetsDirectory = join(androidDirectory, "app", "src", "main", "assets");
const jniDirectory = join(
  androidDirectory,
  "app",
  "src",
  "main",
  "jniLibs",
  "arm64-v8a",
);
const lock = JSON.parse(
  readFileSync(join(androidDirectory, "runtime.lock.json"), "utf8"),
);
const workspaceLock = JSON.parse(
  readFileSync(join(androidDirectory, "workspace.lock.json"), "utf8"),
);
const patchelf = process.env.PATCHELF || "patchelf";
const systemLibraries = new Set([
  "libc.so",
  "libm.so",
  "libdl.so",
  "liblog.so",
  "libandroid.so",
]);

const log = (message) => process.stdout.write(`${message}\n`);

const run = (command, args, options = {}) => {
  const result = spawnSync(command, args, {
    encoding: "utf8",
    stdio: options.capture ? "pipe" : "inherit",
    ...options,
  });
  if (result.error) throw result.error;
  if (result.status !== 0) {
    const detail = options.capture
      ? `\n${result.stderr || result.stdout || ""}`
      : "";
    throw new Error(
      `Command failed (${result.status}): ${command} ${args.join(" ")}${detail}`,
    );
  }
  return options.capture ? result.stdout : "";
};

const sha256 = (value) => createHash("sha256").update(value).digest("hex");

const fetchBuffer = async (url) => {
  const response = await fetch(url, { redirect: "follow" });
  if (!response.ok)
    throw new Error(`Download failed (${response.status}): ${url}`);
  return Buffer.from(await response.arrayBuffer());
};

const readArMember = (buffer, wanted) => {
  if (buffer.subarray(0, 8).toString("latin1") !== "!<arch>\n")
    throw new Error("Not an ar archive");
  let offset = 8;
  while (offset + 60 <= buffer.length) {
    const name = buffer
      .subarray(offset, offset + 16)
      .toString("latin1")
      .trim()
      .replace(/\/$/u, "");
    const size = Number.parseInt(
      buffer
        .subarray(offset + 48, offset + 58)
        .toString("latin1")
        .trim(),
      10,
    );
    const start = offset + 60;
    if (name === wanted) return buffer.subarray(start, start + size);
    offset = start + size + (size % 2);
  }
  throw new Error(`Missing ar member: ${wanted}`);
};

const downloadPackages = async () => {
  mkdirSync(downloadsDirectory, { recursive: true });
  mkdirSync(packagesDirectory, { recursive: true });
  for (const pkg of lock.packages) {
    const debPath = join(downloadsDirectory, `${pkg.sha256}.deb`);
    if (!existsSync(debPath)) {
      log(`Downloading ${pkg.name} ${pkg.version}`);
      writeFileSync(debPath, await fetchBuffer(pkg.url));
    }
    const actual = sha256(readFileSync(debPath));
    if (actual !== pkg.sha256)
      throw new Error(`SHA-256 mismatch for ${pkg.url}: ${actual}`);
    const pkgRoot = join(packagesDirectory, pkg.name);
    rmSync(pkgRoot, { recursive: true, force: true });
    mkdirSync(pkgRoot, { recursive: true });
    const deb = readFileSync(debPath);
    const members = [];
    let offset = 8;
    while (offset + 60 <= deb.length) {
      const name = deb
        .subarray(offset, offset + 16)
        .toString("latin1")
        .trim()
        .replace(/\/$/u, "");
      const size = Number.parseInt(
        deb
          .subarray(offset + 48, offset + 58)
          .toString("latin1")
          .trim(),
        10,
      );
      members.push(name);
      offset += 60 + size + (size % 2);
    }
    const dataMember = members.find((name) => name.startsWith("data.tar"));
    if (dataMember === undefined)
      throw new Error(`No data archive in ${pkg.name}`);
    const archivePath = join(pkgRoot, dataMember);
    writeFileSync(archivePath, readArMember(deb, dataMember));
    if (dataMember.endsWith(".zst"))
      run("tar", ["--zstd", "-xf", dataMember], { cwd: pkgRoot });
    else run("tar", ["-xf", dataMember], { cwd: pkgRoot });
    rmSync(archivePath, { force: true });
  }
};

const termuxPrefix = (name) =>
  join(packagesDirectory, name, "data", "data", "com.termux", "files", "usr");

const findLibrary = (soname) => {
  for (const pkg of lock.packages) {
    const candidate = join(termuxPrefix(pkg.name), "lib", soname);
    if (existsSync(candidate)) return candidate;
  }
  return undefined;
};

const printNeeded = (file) =>
  run(patchelf, ["--print-needed", file], { capture: true })
    .split("\n")
    .map((line) => line.trim())
    .filter(Boolean);

const androidLibraryName = (soname) => {
  if (/^lib[^/]+\.so$/u.test(soname)) return soname;
  const match = /^(lib.+)\.so\.([0-9.]+)$/u.exec(soname);
  if (match === null)
    throw new Error(`Cannot map shared library name to Android: ${soname}`);
  return `${match[1]}${match[2].replaceAll(".", "_")}.so`;
};

const loadAlignments = (buffer) => {
  const phoff = Number(buffer.readBigUInt64LE(32));
  const phentsize = buffer.readUInt16LE(54);
  const phnum = buffer.readUInt16LE(56);
  const alignments = [];
  for (let index = 0; index < phnum; index += 1) {
    const offset = phoff + index * phentsize;
    if (buffer.readUInt32LE(offset) === 1)
      alignments.push(Number(buffer.readBigUInt64LE(offset + 48)));
  }
  return alignments;
};

const installElf = (source, destination, renames, soname) => {
  copyFileSync(source, destination);
  chmodSync(destination, 0o755);
  const args = [];
  for (const needed of printNeeded(destination)) {
    const renamed = renames.get(needed);
    if (renamed !== undefined && renamed !== needed)
      args.push("--replace-needed", needed, renamed);
  }
  if (soname !== undefined) args.push("--set-soname", soname);
  args.push("--set-rpath", "$ORIGIN", destination);
  run(patchelf, args, { capture: true });
};

const stageProotRuntime = () => {
  const prootBinary = join(termuxPrefix(lock.prootPackage), "bin", "proot");
  const loaderSource = join(
    termuxPrefix(lock.prootPackage),
    "libexec",
    "proot",
    "loader",
  );
  if (!existsSync(prootBinary))
    throw new Error(`PRoot binary missing from ${lock.prootPackage}`);
  if (!existsSync(loaderSource))
    throw new Error(`PRoot loader missing from ${lock.prootPackage}`);
  const libraries = new Map();
  const queue = [prootBinary];
  while (queue.length > 0) {
    const file = queue.shift();
    for (const needed of printNeeded(file)) {
      if (systemLibraries.has(needed) || libraries.has(needed)) continue;
      const candidate = findLibrary(needed);
      if (candidate === undefined)
        throw new Error(
          `Missing PRoot runtime library: ${needed} (needed by ${file})`,
        );
      libraries.set(needed, candidate);
      queue.push(candidate);
    }
  }
  const renames = new Map(
    [...libraries.keys()].map((name) => [name, androidLibraryName(name)]),
  );
  rmSync(jniDirectory, { recursive: true, force: true });
  mkdirSync(jniDirectory, { recursive: true });
  installElf(prootBinary, join(jniDirectory, "libproot.so"), renames);
  for (const [name, source] of libraries) {
    const targetName = renames.get(name);
    installElf(source, join(jniDirectory, targetName), renames, targetName);
  }
  const loaderTarget = join(jniDirectory, "libproot-loader.so");
  copyFileSync(loaderSource, loaderTarget);
  chmodSync(loaderTarget, 0o755);
  const allowed = new Set([...renames.values(), ...systemLibraries]);
  for (const file of readdirSync(jniDirectory).sort()) {
    if (!file.endsWith(".so")) continue;
    const fullPath = join(jniDirectory, file);
    const alignments = loadAlignments(readFileSync(fullPath));
    if (alignments.length === 0 || Math.min(...alignments) < 16_384)
      throw new Error(`${file} is not aligned for 16 KB Android pages`);
    if (file === "libproot-loader.so") continue;
    for (const needed of printNeeded(fullPath))
      if (!allowed.has(needed))
        throw new Error(`${file} still needs unpackaged library ${needed}`);
  }
  log(
    `Staged PRoot runtime libraries: ${[
      "libproot.so",
      "libproot-loader.so",
      ...renames.values(),
    ]
      .sort()
      .join(", ")}`,
  );
  return { renames, libraries };
};

const stageProdDependencies = () => {
  mkdirSync(prodDirectory, { recursive: true });
  const lockSource = join(root, "package-lock.json");
  const packageSource = join(root, "package.json");
  const stampPath = join(prodDirectory, ".lock.sha256");
  const lockHash = sha256(
    `${sha256(readFileSync(lockSource))}:${sha256(readFileSync(packageSource))}`,
  );
  if (
    existsSync(stampPath) &&
    readFileSync(stampPath, "utf8").trim() === lockHash &&
    existsSync(join(prodDirectory, "node_modules"))
  ) {
    log("Reusing staged production dependencies");
  } else {
    log("Installing production dependencies for the Android runtime");
    rmSync(prodDirectory, { recursive: true, force: true });
    mkdirSync(prodDirectory, { recursive: true });
    copyFileSync(packageSource, join(prodDirectory, "package.json"));
    copyFileSync(lockSource, join(prodDirectory, "package-lock.json"));
    run(
      process.platform === "win32" ? "npm.cmd" : "npm",
      ["ci", "--omit=dev", "--ignore-scripts", "--no-audit", "--no-fund"],
      { cwd: prodDirectory },
    );
    writeFileSync(stampPath, `${lockHash}\n`);
  }
  const modules = join(prodDirectory, "node_modules");
  const lydellDirectory = join(modules, "@lydell");
  if (existsSync(lydellDirectory)) {
    for (const entry of readdirSync(lydellDirectory, { withFileTypes: true }))
      if (entry.isDirectory() && entry.name !== "node-pty")
        rmSync(join(lydellDirectory, entry.name), {
          recursive: true,
          force: true,
        });
  }
  const lzmaOptional = join(modules, "@napi-rs", "lzma", "node_modules");
  if (existsSync(lzmaOptional)) {
    for (const entry of readdirSync(lzmaOptional, { withFileTypes: true }))
      if (entry.isDirectory())
        rmSync(join(lzmaOptional, entry.name), {
          recursive: true,
          force: true,
        });
  }
};

const assertRootfsPackagedWithoutSymlinks = () => {
  const walk = (directory) => {
    for (const name of readdirSync(directory)) {
      const fullPath = join(directory, name);
      const stat = lstatSync(fullPath);
      if (stat.isSymbolicLink())
        throw new Error(
          `Workspace rootfs still contains a symlink: ${fullPath}`,
        );
      if (stat.isDirectory()) walk(fullPath);
    }
  };
  walk(rootfsDirectory);
};

const stageJavaScriptRuntime = (workspaceInfo) => {
  const required = [
    "dist/mcp/main.js",
    "dist/cli-runtime/cli.js",
    "scripts/rea.mjs",
    "package.json",
  ];
  for (const relativePath of required)
    if (!existsSync(join(root, relativePath)))
      throw new Error(
        `Missing ${relativePath}. Run "npm run build:direct" before preparing the Android runtime.`,
      );
  assertRootfsPackagedWithoutSymlinks();
  rmSync(runtimeStage, { recursive: true, force: true });
  mkdirSync(runtimeStage, { recursive: true });
  cpSync(join(root, "dist"), join(runtimeStage, "dist"), { recursive: true });
  mkdirSync(join(runtimeStage, "scripts", "lib"), { recursive: true });
  copyFileSync(
    join(root, "scripts", "rea.mjs"),
    join(runtimeStage, "scripts", "rea.mjs"),
  );
  for (const file of [
    "cli-compiled-runtime.mjs",
    "cli-process-environment.mjs",
    "runtime-admission.mjs",
  ])
    copyFileSync(
      join(root, "scripts", "lib", file),
      join(runtimeStage, "scripts", "lib", file),
    );
  copyFileSync(join(root, "package.json"), join(runtimeStage, "package.json"));
  cpSync(join(androidDirectory, "bridge"), join(runtimeStage, "bridge"), {
    recursive: true,
  });
  mkdirSync(join(runtimeStage, "bridge", "android"), { recursive: true });
  copyFileSync(
    join(root, "bridge", "android", "ReaJadxBridge.java"),
    join(runtimeStage, "bridge", "android", "ReaJadxBridge.java"),
  );
  copyFileSync(
    join(root, "scripts", "rea-android-workspace-guardian.mjs"),
    join(runtimeStage, "scripts", "rea-android-workspace-guardian.mjs"),
  );
  cpSync(
    join(prodDirectory, "node_modules"),
    join(runtimeStage, "node_modules"),
    { recursive: true },
  );
  mkdirSync(join(runtimeStage, "certs"), { recursive: true });
  copyFileSync(
    join(termuxPrefix("ca-certificates"), "etc", "tls", "cert.pem"),
    join(runtimeStage, "certs", "cert.pem"),
  );
  cpSync(rootfsDirectory, join(runtimeStage, "rootfs"), { recursive: true });
  copyFileSync(rootfsSymlinksPath, join(runtimeStage, "rootfs-symlinks.tsv"));
  const rootPackage = JSON.parse(
    readFileSync(join(root, "package.json"), "utf8"),
  );
  writeFileSync(
    join(runtimeStage, "runtime.json"),
    `${JSON.stringify(
      {
        schema: 2,
        androidAbi: lock.androidAbi,
        reaVersion: rootPackage.version,
        prootVersion: lock.prootVersion,
        workspace: workspaceInfo,
      },
      null,
      2,
    )}\n`,
  );
  mkdirSync(assetsDirectory, { recursive: true });
  const zipPath = join(assetsDirectory, "rea-runtime.zip");
  rmSync(zipPath, { force: true });
  log("Packing runtime asset with Linux workspace rootfs");
  run("zip", ["-q", "-r", "-X", "-9", zipPath, "."], { cwd: runtimeStage });
  const size = statSync(zipPath).size;
  log(`Packed Android runtime asset: ${(size / 1_048_576).toFixed(1)} MiB`);
};

const writeLicenses = () => {
  const sections = [
    "REA: Reverse Engineer Anything\nMIT License\n\n",
    readFileSync(join(root, "LICENSE"), "utf8"),
    "\n\nTermux PRoot runtime libraries\n",
    "Bundled from Termux packages built for Android arm64.\n",
  ];
  for (const pkg of lock.packages) {
    const docRoot = join(termuxPrefix(pkg.name), "share", "doc");
    if (!existsSync(docRoot)) continue;
    for (const directory of readdirSync(docRoot, { withFileTypes: true })) {
      if (!directory.isDirectory()) continue;
      const packageDoc = join(docRoot, directory.name);
      for (const file of readdirSync(packageDoc)) {
        if (!/^(copyright|license)/iu.test(file)) continue;
        try {
          const text = readFileSync(join(packageDoc, file), "utf8");
          sections.push(
            `\n\n--- ${pkg.name} ${pkg.version}: ${file} ---\n\n`,
            text,
          );
        } catch {
          sections.push(
            `\n\n--- ${pkg.name} ${pkg.version}: ${file} ---\n\nLicense text is linked from the upstream Termux package.\n`,
          );
        }
      }
    }
  }
  sections.push(
    `\n\nDebian ${workspaceLock.suite} ${workspaceLock.architecture} Linux workspace\n`,
    "Bundled Debian packages: ",
    workspaceLock.packages.join(", "),
    ". Copyright notices follow.\n",
  );
  if (existsSync(rootfsLicensesPath))
    sections.push(readFileSync(rootfsLicensesPath, "utf8"));
  sections.push(
    `\n\n--- Node.js ${workspaceLock.node.version} ---\n\nNode.js is licensed under the MIT License. https://github.com/nodejs/node/blob/main/LICENSE\n`,
    `\n\n--- Apktool ${workspaceLock.apktool.version} ---\n\nApktool is licensed under the Apache License 2.0. https://www.apache.org/licenses/LICENSE-2.0\n`,
    `\n\n--- jadx-headless-mcp ${workspaceLock.jadx.version} and JADX ---\n\njadx-headless-mcp follows its upstream repository license. JADX is licensed under the Apache License 2.0. https://www.apache.org/licenses/LICENSE-2.0\n`,
  );
  mkdirSync(assetsDirectory, { recursive: true });
  writeFileSync(join(assetsDirectory, "licenses.txt"), sections.join(""));
};

const main = async () => {
  if (process.platform !== "linux")
    throw new Error("The Android runtime packager must run on Linux.");
  run(patchelf, ["--version"], { capture: true });
  mkdirSync(buildDirectory, { recursive: true });
  await downloadPackages();
  stageProotRuntime();
  stageProdDependencies();
  const workspace = await prepareWorkspace();
  const workspaceInfo = JSON.parse(readFileSync(workspaceInfoPath, "utf8"));
  stageJavaScriptRuntime(workspaceInfo);
  writeLicenses();
  log("Android runtime is ready.");
};

main().catch((error) => {
  process.stderr.write(`${error instanceof Error ? error.stack : error}\n`);
  process.exitCode = 1;
});
