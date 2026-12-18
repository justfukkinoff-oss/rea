import { spawnSync } from "node:child_process";
import { createHash } from "node:crypto";
import {
  chmodSync,
  copyFileSync,
  existsSync,
  lstatSync,
  mkdirSync,
  readFileSync,
  readdirSync,
  readlinkSync,
  renameSync,
  rmSync,
  statSync,
  symlinkSync,
  unlinkSync,
  writeFileSync,
} from "node:fs";
import { userInfo } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const scriptDirectory = dirname(fileURLToPath(import.meta.url));
const androidDirectory = resolve(scriptDirectory, "..");
const buildDirectory = join(androidDirectory, "build-runtime");
const rootfsDirectory = join(buildDirectory, "rootfs");
const downloadsDirectory = join(buildDirectory, "workspace-downloads");
const aptDirectory = join(buildDirectory, "workspace-apt");
const packagesDirectory = join(buildDirectory, "packages");
const symlinksPath = join(buildDirectory, "rootfs-symlinks.tsv");
const licensesPath = join(buildDirectory, "rootfs-licenses.txt");
const infoPath = join(buildDirectory, "workspace-info.json");
const lockPath = join(androidDirectory, "workspace.lock.json");
const lock = JSON.parse(readFileSync(lockPath, "utf8"));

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

const download = async (url, name, expectedSha256, headers = {}) => {
  mkdirSync(downloadsDirectory, { recursive: true });
  const target = join(downloadsDirectory, name);
  if (existsSync(target)) {
    if (sha256(readFileSync(target)) === expectedSha256) return target;
    rmSync(target, { force: true });
  }
  log(`Downloading ${name}`);
  const response = await fetch(url, { redirect: "follow", headers });
  if (!response.ok)
    throw new Error(`Download failed (${response.status}): ${url}`);
  const bytes = Buffer.from(await response.arrayBuffer());
  const actual = sha256(bytes);
  if (actual !== expectedSha256)
    throw new Error(`SHA-256 mismatch for ${url}: ${actual}`);
  writeFileSync(target, bytes);
  return target;
};

const downloadBaseLayer = async () => {
  const base = lock.base;
  const tokenResponse = await fetch(
    `${base.authUrl}?service=${encodeURIComponent(base.service)}&scope=${encodeURIComponent(`repository:${base.repository}:pull`)}`,
  );
  if (!tokenResponse.ok)
    throw new Error(
      `Docker registry token request failed (${tokenResponse.status})`,
    );
  const { token } = await tokenResponse.json();
  const layerSha256 = base.layerDigest.replace(/^sha256:/u, "");
  const url = `${base.registry}/v2/${base.repository}/blobs/${base.layerDigest}`;
  return download(url, "debian-base-layer.tar.gz", layerSha256, {
    Authorization: `Bearer ${token}`,
  });
};

const downloadAptPackages = () => {
  rmSync(aptDirectory, { recursive: true, force: true });
  for (const path of [
    join(aptDirectory, "etc", "apt", "apt.conf.d"),
    join(aptDirectory, "etc", "apt", "preferences.d"),
    join(aptDirectory, "etc", "apt", "sources.list.d"),
    join(aptDirectory, "var", "lib", "apt", "lists", "partial"),
    join(aptDirectory, "var", "cache", "apt", "archives", "partial"),
  ])
    mkdirSync(path, { recursive: true });
  const sourcesPath = join(aptDirectory, "etc", "apt", "sources.list");
  writeFileSync(
    sourcesPath,
    `deb [trusted=yes] ${lock.mirror} ${lock.suite} ${lock.components.join(" ")}\n`,
  );
  const sandboxUser =
    process.env.USER ||
    (process.getuid?.() === 0 ? "root" : userInfo().username);
  const options = [
    "-o",
    `Dir=${aptDirectory}`,
    "-o",
    `Dir::Etc::sourcelist=${sourcesPath}`,
    "-o",
    "Dir::Etc::sourceparts=-",
    "-o",
    `Dir::State::status=${join(rootfsDirectory, "var", "lib", "dpkg", "status")}`,
    "-o",
    `Dir::State=${join(aptDirectory, "var", "lib", "apt")}`,
    "-o",
    `Dir::Cache=${join(aptDirectory, "var", "cache", "apt")}`,
    "-o",
    "APT::Architecture=arm64",
    "-o",
    "APT::Architectures::=arm64",
    "-o",
    "Acquire::Check-Valid-Until=false",
    "-o",
    "Acquire::Languages=none",
    "-o",
    `APT::Sandbox::User=${sandboxUser}`,
  ];
  log("Resolving Debian arm64 workspace packages");
  run("apt-get", [...options, "update"], { capture: true });
  run(
    "apt-get",
    [
      ...options,
      "--download-only",
      "--no-install-recommends",
      "-y",
      "install",
      ...lock.packages,
    ],
    { capture: true },
  );
  const archives = join(aptDirectory, "var", "cache", "apt", "archives");
  const debs = readdirSync(archives)
    .filter((name) => name.endsWith(".deb"))
    .sort();
  if (debs.length === 0) throw new Error("No Debian packages were downloaded.");
  log(`Extracting ${debs.length} Debian arm64 packages into the workspace`);
  for (const name of debs) {
    run("bash", [
      "-c",
      'set -euo pipefail; dpkg-deb --fsys-tarfile "$1" | tar -x --keep-directory-symlink --no-same-owner -C "$2"',
      "bash",
      join(archives, name),
      rootfsDirectory,
    ]);
  }
};

const collectLicenses = () => {
  const sections = [];
  const docRoot = join(rootfsDirectory, "usr", "share", "doc");
  if (existsSync(docRoot)) {
    for (const packageName of readdirSync(docRoot).sort()) {
      const copyright = join(docRoot, packageName, "copyright");
      if (!existsSync(copyright) || !statSync(copyright).isFile()) continue;
      try {
        sections.push(
          `\n\n--- Debian package ${packageName}: copyright ---\n\n`,
          readFileSync(copyright, "utf8"),
        );
      } catch {
        sections.push(
          `\n\n--- Debian package ${packageName}: copyright ---\n\nLicense text is in the Debian package metadata.\n`,
        );
      }
    }
  }
  return sections.join("");
};

const removePath = (path) => rmSync(path, { recursive: true, force: true });

const configureRootfs = (apktoolJar, jadxJar) => {
  const javaHome = join(
    rootfsDirectory,
    "usr",
    "lib",
    "jvm",
    "java-17-openjdk-arm64",
  );
  if (!existsSync(join(javaHome, "bin", "java")))
    throw new Error("The OpenJDK 17 package did not provide bin/java.");
  for (const name of ["java", "javac"])
    if (existsSync(join(javaHome, "bin", name))) {
      const link = join(rootfsDirectory, "usr", "bin", name);
      rmSync(link, { force: true });
      symlinkSync(`/usr/lib/jvm/java-17-openjdk-arm64/bin/${name}`, link);
    }

  const optReaAndroid = join(rootfsDirectory, "opt", "rea", "android");
  mkdirSync(optReaAndroid, { recursive: true });
  copyFileSync(apktoolJar, join(optReaAndroid, lock.apktool.name));
  copyFileSync(jadxJar, join(optReaAndroid, lock.jadx.name));

  const localBin = join(rootfsDirectory, "usr", "local", "bin");
  mkdirSync(localBin, { recursive: true });
  const apktoolLauncher = join(localBin, "apktool");
  writeFileSync(
    apktoolLauncher,
    `#!/bin/sh\nexec /usr/bin/java -Xmx1024m -Djava.awt.headless=true -jar /opt/rea/android/${lock.apktool.name} "$@"\n`,
  );
  chmodSync(apktoolLauncher, 0o755);

  const nodeExtract = join(buildDirectory, "node-extract");
  removePath(nodeExtract);
  mkdirSync(nodeExtract, { recursive: true });
  const nodeTarball = join(downloadsDirectory, `${lock.node.sha256}.tar.xz`);
  run("tar", [
    "-xJf",
    nodeTarball,
    "-C",
    nodeExtract,
    "--strip-components=2",
    `node-v${lock.node.version}-linux-arm64/bin/node`,
  ]);
  const nodeBin = join(rootfsDirectory, "opt", "rea", "node", "bin");
  mkdirSync(nodeBin, { recursive: true });
  renameSync(join(nodeExtract, "node"), join(nodeBin, "node"));
  chmodSync(join(nodeBin, "node"), 0o755);
  removePath(nodeExtract);

  const certSource = join(
    packagesDirectory,
    "ca-certificates",
    "data",
    "data",
    "com.termux",
    "files",
    "usr",
    "etc",
    "tls",
    "cert.pem",
  );
  if (!existsSync(certSource))
    throw new Error("The Termux CA certificate bundle is missing.");
  const certTarget = join(
    rootfsDirectory,
    "etc",
    "ssl",
    "certs",
    "ca-certificates.crt",
  );
  mkdirSync(dirname(certTarget), { recursive: true });
  copyFileSync(certSource, certTarget);
  chmodSync(certTarget, 0o644);

  writeFileSync(
    join(rootfsDirectory, "etc", "hosts"),
    "127.0.0.1 localhost\n::1 localhost ip6-localhost ip6-loopback\n",
  );
  writeFileSync(
    join(rootfsDirectory, "etc", "resolv.conf"),
    "nameserver 8.8.8.8\nnameserver 1.1.1.1\n",
  );
  for (const tempPath of [
    join(rootfsDirectory, "tmp"),
    join(rootfsDirectory, "var", "tmp"),
  ]) {
    mkdirSync(tempPath, { recursive: true });
    chmodSync(tempPath, 0o1777);
  }
};

const pruneRootfs = () => {
  const javaHome = join(
    rootfsDirectory,
    "usr",
    "lib",
    "jvm",
    "java-17-openjdk-arm64",
  );
  for (const path of [
    join(javaHome, "jmods"),
    join(javaHome, "lib", "src.zip"),
    join(javaHome, "man"),
    join(javaHome, "docs"),
    join(rootfsDirectory, "usr", "share", "doc"),
    join(rootfsDirectory, "usr", "share", "man"),
    join(rootfsDirectory, "usr", "share", "locale"),
    join(rootfsDirectory, "usr", "share", "bash-completion"),
    join(rootfsDirectory, "usr", "share", "perl5"),
    join(rootfsDirectory, "usr", "lib", "apt"),
    join(rootfsDirectory, "var", "lib", "apt"),
    join(rootfsDirectory, "var", "lib", "dpkg"),
    join(rootfsDirectory, "var", "cache", "apt"),
    join(rootfsDirectory, "var", "cache", "debconf"),
  ])
    removePath(path);
};

const assertRootfsFile = (relativePath) => {
  let current = relativePath;
  for (let depth = 0; depth < 16; depth += 1) {
    const fullPath = join(rootfsDirectory, current);
    let stat;
    try {
      stat = lstatSync(fullPath);
    } catch {
      throw new Error(`The workspace is missing ${relativePath}.`);
    }
    if (stat.isSymbolicLink()) {
      const target = readlinkSync(fullPath);
      const base = target.startsWith("/") ? "/" : `/${dirname(current)}`;
      current = resolve(base, target).replace(/^\//u, "");
      continue;
    }
    if (!stat.isFile()) throw new Error(`${relativePath} is not a file.`);
    return;
  }
  throw new Error(`The workspace symlink is too deep: ${relativePath}.`);
};

const assertWorkspace = () => {
  for (const required of [
    "opt/rea/node/bin/node",
    "opt/rea/android/jadx-headless-mcp-0.8.0-all.jar",
    "opt/rea/android/apktool_3.0.3.jar",
    "usr/local/bin/apktool",
    "usr/lib/jvm/java-17-openjdk-arm64/bin/javac",
    "usr/bin/ps",
    "usr/bin/tshark",
    "usr/bin/capinfos",
    "usr/bin/prlimit",
    "usr/bin/yara",
    "usr/bin/sigrok-cli",
    "usr/lib/aarch64-linux-gnu/libstdc++.so.6",
    "etc/ssl/certs/ca-certificates.crt",
  ])
    assertRootfsFile(required);
};

const collectSymlinks = () => {
  const entries = [];
  const walk = (directory, relativeDirectory) => {
    for (const name of readdirSync(directory).sort()) {
      const fullPath = join(directory, name);
      const relativePath = relativeDirectory
        ? `${relativeDirectory}/${name}`
        : name;
      const stat = lstatSync(fullPath);
      if (stat.isSymbolicLink()) {
        const target = readlinkSync(fullPath);
        if (
          target.length === 0 ||
          relativePath.includes("\t") ||
          relativePath.includes("\n") ||
          target.includes("\t") ||
          target.includes("\n")
        )
          throw new Error(`Unsupported symlink entry: ${relativePath}`);
        entries.push(`${relativePath}\t${target}`);
        unlinkSync(fullPath);
      } else if (stat.isDirectory()) {
        walk(fullPath, relativePath);
      }
    }
  };
  walk(rootfsDirectory, "");
  entries.sort();
  return entries;
};

export const prepareWorkspace = async () => {
  if (process.platform !== "linux")
    throw new Error("The Android Linux workspace packager must run on Linux.");
  for (const tool of ["apt-get", "dpkg-deb", "tar"])
    run("bash", ["-c", `command -v ${tool} >/dev/null`]);
  mkdirSync(buildDirectory, { recursive: true });
  rmSync(rootfsDirectory, { recursive: true, force: true });
  mkdirSync(rootfsDirectory, { recursive: true });

  const layer = await downloadBaseLayer();
  log("Extracting Debian bookworm arm64 base rootfs");
  run("tar", ["-xzf", layer, "-C", rootfsDirectory, "--no-same-owner"]);
  downloadAptPackages();

  const apktoolJar = await download(
    lock.apktool.url,
    lock.apktool.name,
    lock.apktool.sha256,
  );
  const jadxJar = await download(
    lock.jadx.url,
    lock.jadx.name,
    lock.jadx.sha256,
  );
  await download(lock.node.url, `${lock.node.sha256}.tar.xz`, lock.node.sha256);

  configureRootfs(apktoolJar, jadxJar);
  const licenses = collectLicenses();
  writeFileSync(licensesPath, licenses);
  pruneRootfs();
  assertWorkspace();
  const symlinks = collectSymlinks();
  writeFileSync(
    symlinksPath,
    symlinks.join("\n") + (symlinks.length ? "\n" : ""),
  );
  writeFileSync(
    infoPath,
    `${JSON.stringify(
      {
        distro: lock.distro,
        suite: lock.suite,
        architecture: lock.architecture,
        nodeVersion: lock.node.version,
        apktoolVersion: lock.apktool.version,
        jadxVersion: lock.jadx.version,
        packages: lock.packages,
        symlinkCount: symlinks.length,
      },
      null,
      2,
    )}\n`,
  );
  const bytes = Number(
    run("du", ["-sb", rootfsDirectory], { capture: true }).split(/\s+/u)[0],
  );
  log(
    `Prepared Linux workspace rootfs: ${(bytes / 1_048_576).toFixed(1)} MiB, ${symlinks.length} symlinks`,
  );
  return { rootfsDirectory, symlinksPath, licensesPath, infoPath };
};

export { rootfsDirectory, symlinksPath, licensesPath, infoPath };
