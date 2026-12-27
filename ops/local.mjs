// Windows launcher. The background process owns the child handles for this checkout.
import { execFileSync, fork, spawn } from "node:child_process";
import { createHash } from "node:crypto";
import { once } from "node:events";
import { closeSync, existsSync, mkdirSync, openSync, readFileSync, readdirSync, statSync } from "node:fs";
import { createConnection, createServer } from "node:net";
import { join, delimiter } from "node:path";
import { setTimeout as sleep } from "node:timers/promises";

const root = process.cwd();
const key = createHash("sha256").update(root.toLowerCase()).digest("hex").slice(0, 20);
const pipe = "\\\\.\\pipe\\code-fight-" + key;
const options = { windowsHide: true, encoding: "utf8" };
const compose = (...args) => execFileSync("docker", ["compose", ...args], options).trim();

function selectJava() {
  const folder = join(process.env.ProgramFiles, "Java");
  const homes = [process.env.JAVA_HOME, ...(existsSync(folder)
    ? readdirSync(folder).sort().reverse().map(name => join(folder, name)) : [])];
  for (const home of homes) {
    if (!home || !existsSync(join(home, "release")) || !existsSync(join(home, "bin", "javac.exe"))) continue;
    if (!/^JAVA_VERSION="21[."]/m.test(readFileSync(join(home, "release"), "utf8"))) continue;
    process.env.JAVA_HOME = home;
    process.env.PATH = join(home, "bin") + delimiter + process.env.PATH;
    return join(home, "bin", "java.exe");
  }
  throw Error("Set JAVA_HOME to a JDK 21 installation.");
}

function prepare() {
  const run = (file, args, cwd = root) => execFileSync(file, args, { ...options, cwd, stdio: "inherit" });
  const version = readFileSync("pom.xml", "utf8").match(/<artifactId>code-fight<\/artifactId>\s*<version>([^<]+)</)?.[1];
  if (!version) throw Error("Cannot find the project version in pom.xml.");
  const jar = "target/code-fight-" + version + ".jar";
  const sources = ["pom.xml", "web/app/starters.json",
    ...readdirSync("src/main", { recursive: true }).map(name => join("src/main", name))];
  const builtAt = existsSync(jar) ? statSync(jar).mtimeMs : 0;
  if (sources.some(path => statSync(path).mtimeMs > builtAt)) {
    report("Building the Java application...");
    run("cmd.exe", ["/d", "/c", "mvn.cmd", "package", "-DskipTests"]);
  }
  if (!existsSync("web/node_modules/next/dist/bin/next") || !existsSync("web/node_modules/@fontsource-variable/inter/index.css")) {
    report("Installing web dependencies...");
    run("cmd.exe", ["/d", "/c", "npm.cmd", "ci"], "web");
  }
  run(process.execPath, ["scripts/editor.mjs"], "web");
  try {
    execFileSync("docker", ["version", "--format", "{{.Server.Version}}"], { ...options, stdio: "ignore" });
  } catch {
    report("Starting Docker Desktop...");
    run("docker", ["desktop", "start", "--timeout", "120"]);
  }
  const images = ["runtime", "gcc", "javac", "jvm", "pypy"].map(name => "codefight-" + name);
  try {
    execFileSync("docker", ["image", "inspect", ...images], { ...options, stdio: "ignore" });
  } catch {
    report("Building missing runner images. This may take several minutes...");
    run("powershell.exe", ["-NoProfile", "-File", "runner/build.ps1"]);
  }
  return jar;
}

function report(message) {
  console.log(message);
  if (process.connected) process.send(message);
}

async function serve() {
  const children = [];
  const control = createServer();
  let databases = [], stopping = false, ready = false;
  const stopped = Promise.withResolvers();
  function stop() {
    ready = false;
    stopping = true;
    stopped.resolve();
  }
  control.on("connection", socket => {
    socket.on("error", () => {});
    socket.once("data", command => {
      if (command.toString() !== "stop") return socket.end(ready ? "ready" : "busy");
      stop();
      control.once("finished", result => socket.end(result));
    });
  });
  control.listen(pipe);
  await once(control, "listening");

  function launch(name, file, args, cwd = root) {
    report("Starting " + name + "...");
    const fd = openSync(".local/" + name + ".log", "w");
    const child = spawn(file, args, { cwd, windowsHide: true, stdio: ["pipe", fd, fd] });
    closeSync(fd);
    child.on("error", err => { console.error(err); stop(); });
    child.once("exit", () => {
      if (!stopping) {
        report(name + " exited unexpectedly. See .local/" + name + ".log");
        process.exitCode = 1;
        stop();
      }
    });
    children.push({ name, child });
  }

  async function waitFor(name, check) {
    const deadline = Date.now() + 120000;
    while (!stopping && Date.now() < deadline) {
      if (await check() && !stopping) return;
      await sleep(750);
    }
    throw Error(name + " did not start. See .local/" + name + ".log");
  }
  const responds = url => fetch(url, { signal: AbortSignal.timeout(5000) })
    .then(response => { response.body?.cancel(); return response.ok; }, () => false);

  try {
    for (const port of [8080, 3000]) {
      const probe = createServer();
      probe.listen(port, port === 8080 ? "127.0.0.1" : "localhost");
      await once(probe, "listening");
      probe.close();
    }
    const java = selectJava();
    const jar = prepare();
    report("Starting PostgreSQL and Redis...");
    const running = compose("ps", "--services", "--status", "running").split(/\s+/);
    databases = ["postgres", "redis"].filter(name => !running.includes(name));
    compose("up", "-d", "--no-recreate", "--wait", "--wait-timeout", "90");
    const boot = ["-Xmx384m", "-cp", jar, "ops/LocalService.java"];
    launch("api", java, [...boot, "--spring.profiles.active=local"]);
    await waitFor("api", () => responds("http://127.0.0.1:8080/actuator/health"));
    launch("judge", java, [...boot, "judge"]);
    await waitFor("judge", () => readFileSync(".local/judge.log", "utf8").includes("passed preflight")
      && compose("exec", "-T", "redis", "redis-cli", "EXISTS", "judge:online") === "1");
    launch("web", process.execPath, ["node_modules/next/dist/bin/next", "dev",
      "--hostname", "localhost", "--port", "3000"], "web");
    await waitFor("web", () => responds("http://localhost:3000/"));
    ready = true;
    report("Code Fight is ready at http://localhost:3000");
    if (process.connected) process.disconnect();
    await stopped.promise;
  } finally {
    stop();
    for (const { name, child } of children.reverse()) {
      if (!child.pid || child.exitCode !== null || child.signalCode !== null) continue;
      try {
        if (name === "web") {
          // Next dev forks a compiler. Target only our live process tree.
          execFileSync("taskkill.exe", ["/PID", String(child.pid), "/T", "/F"], options);
        } else {
          child.stdin.end();
          await once(child, "exit", { signal: AbortSignal.timeout(45000) });
        }
      } catch (err) {
        console.error(name, err.message);
        process.exitCode = 1;
      }
    }
    if (databases.length) {
      try { compose("stop", ...databases); }
      catch (err) { console.error(err.message); process.exitCode = 1; }
    }
    control.close();
    control.emit("finished", process.exitCode ? "error" : "stopped");
  }
}

async function request(action) {
  const socket = createConnection(pipe);
  try { await once(socket, "connect"); }
  catch (err) { if (err.code === "ENOENT") return "absent"; throw err; }
  socket.write(action);
  const [data] = await once(socket, "data");
  socket.end();
  return data.toString();
}

async function main(action) {
  if (action === "serve") return serve();
  const result = await request(action);
  if (action === "stop") {
    if (result === "error") throw Error("Shutdown failed.");
    return console.log(result === "absent" ? "Code Fight is already stopped." : "Code Fight stopped.");
  }
  if (result === "ready") {
    // Next dev reloads new UI features while the running JVM still serves its old jar.
    // Probe route support without creating a match, submitting code or interrupting a game.
    const route = await fetch("http://127.0.0.1:8080/api/matches/00000000-0000-0000-0000-000000000000/runs", {
      method: "OPTIONS", signal: AbortSignal.timeout(5000),
      headers: { Origin: process.env.ARENA_ORIGIN || "http://localhost:3000", "X-Code-Fight": "1" }
    });
    await route.body?.cancel();
    if (route.status === 404 || (route.ok && !route.headers.get("Allow")?.includes("POST")))
      throw Error("The running API lacks Run code. Finish active games, then run stop.bat followed by start.bat.");
    if (!route.ok) throw Error("Could not verify the running API (HTTP " + route.status + "). See .local/api.log.");
    const groups = await fetch("http://127.0.0.1:8080/api/groups", { signal: AbortSignal.timeout(5000) });
    await groups.body?.cancel();
    if (groups.status === 404)
      throw Error("The running API predates practice and chat. Finish active games, then run stop.bat followed by start.bat.");
    if (!groups.ok) throw Error("Could not verify practice support (HTTP " + groups.status + "). See .local/api.log.");
    return console.log("Code Fight is already running.");
  }
  if (result !== "absent") throw Error("Code Fight is already starting or stopping.");
  mkdirSync(".local", { recursive: true });
  const log = openSync(".local/launcher.log", "a");
  const manager = fork(import.meta.filename, ["serve"], {
    detached: true, windowsHide: true, stdio: ["ignore", log, log, "ipc"]
  });
  closeSync(log);
  manager.on("message", message => console.log(message));
  await once(manager, "disconnect");
  manager.unref();
  if (await request("status") !== "ready") throw Error("Startup failed. See .local/launcher.log");
}

main(process.argv[2]).catch(err => {
  console.error(err.message);
  process.exitCode = 1;
});
