"""Single-use PID 1 inside the job's namespaces. The trusted worker owns the outer deadline."""
import base64
import ctypes
import fcntl
import io
import json
import os
from pathlib import Path
import re
import selectors
import signal
import subprocess
import sys
import tempfile
import time
import zipfile

CG = Path("/sys/fs/cgroup")
WORK = Path("/work")
MAX_FILE = 2 * 1024 * 1024
MAX_OUT = 256 * 1024
phase, lang, memory, cpu_ms, wall_ms = sys.argv[1:]
build = phase == "build"


def counters(name):
    return {k: int(v) for k, v in (line.split() for line in (CG / name).read_text().splitlines())}


def check_isolation():
    status = dict(line.split(":", 1) for line in Path("/proc/self/status").read_text().splitlines())
    quota, period = (CG / "cpu.max").read_text().split()
    if not (os.getuid() == 65532 and os.getpid() == 1
            and int(status["Seccomp"]) == 2 and int(status["NoNewPrivs"]) == 1
            and int(status["CapEff"], 16) == 0 and int(quota) == int(period)
            and int((CG / "memory.max").read_text()) == int(memory) * 1024 * 1024
            and int((CG / "memory.swap.max").read_text()) == 0
            and int((CG / "pids.max").read_text()) == 64
            and os.statvfs("/").f_flag & os.ST_RDONLY
            and set(os.listdir("/sys/class/net")) == {"lo"}):
        raise RuntimeError("isolation preflight failed")
    # Protect the monitor's descriptors from same-UID child processes.
    if ctypes.CDLL(None).prctl(4, 0, 0, 0, 0) != 0:
        raise RuntimeError("cannot protect supervisor")


def command(payload):
    if build:
        cpp = lang == "cpp20"
        name = "main.cpp" if cpp else "main.c"
        Path(name).write_bytes(payload)
        return ["g++" if cpp else "gcc", "-std=c++20" if cpp else "-std=c17",
                "-O2", "-fmax-errors=5", name, "-o", "program"], ()
    if lang in ("python3", "pypy3"):
        Path("main.py").write_bytes(payload)
        return ["/usr/bin/" + lang, "-I", "-B", "main.py"], ()
    if lang == "java21":
        Path("program.jar").write_bytes(payload)
        return ["/opt/java/bin/java", "-Xms16m", "-Xmx256m", "-Xss512k",
                "-XX:MaxMetaspaceSize=64m", "-XX:MaxDirectMemorySize=32m",
                "-XX:ReservedCodeCacheSize=48m", "-XX:ActiveProcessorCount=1",
                "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-XX:+ExitOnOutOfMemoryError",
                "-cp", "/work/program.jar", "Main"], ()
    # Keep all writable mounts noexec. Run one sealed anonymous executable.
    fd = os.memfd_create("program", os.MFD_ALLOW_SEALING)
    if os.write(fd, payload) != len(payload):
        raise RuntimeError("short write")
    fcntl.fcntl(fd, fcntl.F_ADD_SEALS, fcntl.F_SEAL_WRITE | fcntl.F_SEAL_GROW |
                fcntl.F_SEAL_SHRINK | fcntl.F_SEAL_SEAL)
    return ["/proc/self/fd/" + str(fd)], (fd,)


def artifact():
    if lang != "java21":
        path = WORK / "program"
        if not path.is_file() or path.is_symlink() or path.stat().st_size > MAX_FILE:
            raise ValueError()
        return path.read_bytes()
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as jar:
        for path in WORK.glob("*.class"):
            if (not re.fullmatch(r"[\w$]+\.class", path.name) or path.is_symlink()
                    or not path.is_file() or path.stat().st_size + buf.tell() > MAX_FILE):
                raise ValueError()
            jar.writestr(path.name, path.read_bytes())
        if "Main.class" not in jar.namelist():
            raise ValueError()
    return buf.getvalue()


def emit(status, data=b"", diagnostic="", cpu=0):
    peak = int((CG / "memory.peak").read_text())
    print(json.dumps(dict(status=status, data=base64.b64encode(data).decode(),
                          diagnostic=diagnostic[:4096], cpu=cpu, peak=peak)), flush=True)


def run():
    check_isolation()
    env = {"PATH":"/usr/bin:/bin", "HOME":"/tmp", "LANG":"C.UTF-8"}
    compiler = None
    if build and lang == "java21":
        compiler = subprocess.Popen(["/opt/java/bin/java", "-Xmx384m", "-XX:ActiveProcessorCount=1",
                                     "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1",
                                     "-cp", "/opt/preheat", "Compile"], stdin=subprocess.PIPE,
                                    stdout=subprocess.PIPE, stderr=subprocess.PIPE, env=env)
        if compiler.stdout.readline() != b"READY\n":
            raise RuntimeError("Java compiler preflight failed")
    print("READY", flush=True)
    line = sys.stdin.buffer.readline(4 * 1024 * 1024)
    if not line:
        return
    job = json.loads(line)
    payload = base64.b64decode(job["data"], validate=True)
    if compiler:
        Path("Main.java").write_bytes(payload)
    else:
        cmd, keep = command(payload)
    source = tempfile.TemporaryFile()
    source.write(job["input"].encode())
    source.seek(0)
    start_cpu = counters("cpu.stat")["usage_usec"]
    deadline = time.monotonic() + int(wall_ms) / 1000
    if compiler:
        proc = compiler
        compiler.stdin.write(b"\x01")
        compiler.stdin.close()
    else:
        proc = subprocess.Popen(cmd, stdin=source, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                pass_fds=keep, env=env)
    sel = selectors.DefaultSelector()
    out, err = bytearray(), bytearray()
    sel.register(proc.stdout, selectors.EVENT_READ, out)
    sel.register(proc.stderr, selectors.EVENT_READ, err)
    sent = 0
    next_update = time.monotonic() + .2
    while True:
        usage = counters("cpu.stat")["usage_usec"] - start_cpu
        if counters("memory.events")["oom_kill"] > 0:
            return emit("MLE", cpu=usage)
        if usage >= int(cpu_ms) * 1000 or time.monotonic() >= deadline:
            return emit("TLE", cpu=usage)
        if len(out) > MAX_OUT or len(err) > 16384:
            return emit("OLE", cpu=usage)
        if not sel.get_map() and proc.poll() is not None:
            break
        for key, _ in sel.select(.01):
            chunk = os.read(key.fd, 16384)
            if chunk:
                key.data.extend(chunk)
            else:
                sel.unregister(key.fd)
        if not build and time.monotonic() >= next_update and len(out) <= 4096:
            end = out.rfind(b"\n") + 1
            if end > sent:
                emit("PROGRESS", out[:end], cpu=usage)
                sent, next_update = end, time.monotonic() + .2
    if proc.returncode:
        if build:
            return emit("CE", diagnostic=err.decode("utf-8", "replace"), cpu=usage)
        if lang in ("python3", "pypy3") and b"SyntaxError:" in err:
            return emit("CE", cpu=usage)
        return emit("RE", cpu=usage)
    if build:
        try:
            data = artifact()
            if len(data) > MAX_FILE:
                raise ValueError()
        except (ValueError, OSError):
            return emit("CE", diagnostic="Missing or oversized build artifact. Java requires class Main.", cpu=usage)
        return emit("BUILT", data, cpu=usage)
    emit("OUTPUT", out, cpu=usage)


signal.signal(signal.SIGALRM, lambda *_: os._exit(124))
signal.alarm(600)
run()
# Exiting PID 1 destroys the remaining processes even if the guest detached.
os._exit(0)
