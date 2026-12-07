"""Loopback integration fixture. Check synthetic credentials without saving or displaying traffic."""
import asyncio
from contextlib import contextmanager
import gzip
import json
import hmac
import os
from pathlib import Path
import secrets
import re
import subprocess
import zlib

ROOT = Path(__file__).resolve().parents[3]
RUN = ROOT / "run"
PHASE = os.environ.get("SECURELOGIN_FIXTURE_PHASE", "phase4")
if PHASE not in ("phase4", "phase5", "phase6", "compat", "recovery", "reset", "chat", "store", "unblock", "quick"):
    raise ValueError("Unknown test phase")
PORT = {"phase4":38991,"phase5":39091,"phase6":39191,"compat":39291,"recovery":39491,"reset":39591,"chat":39691,"store":39791,"unblock":39891,"quick":39991}[PHASE]
REPORT = RUN / (PHASE + "-wire")
CHUNK = 65536


@contextmanager
def exclusive_run(directory):
    # OS locks release on process exit. Keep the file so all starters lock the same inode.
    with (directory / "harness.lock").open("a+b") as handle:
        if os.name == "nt":
            import msvcrt
            handle.seek(0)
            try:
                msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
            except OSError:
                raise RuntimeError("Wire harness already active or lock unavailable") from None
        else:
            import fcntl
            try:
                fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except OSError:
                raise RuntimeError("Wire harness already active or lock unavailable") from None
        yield


def inspect_logs(run, report, markers):
    folders = [report]
    for role in ("packaged", "holder", "candidate"):
        base = run / (PHASE + "-" + role)
        folders.extend([base / "logs", base / "evidence"])
    paths = sorted({p for folder in folders for p in folder.rglob("*")
                    if p.is_file() and p.name.endswith((".log", ".log.gz"))})
    overlap = max(map(len, markers)) - 1
    checked = unreadable = 0
    found = False
    for path in paths:
        opener = gzip.open if path.name.endswith(".gz") else open
        try:
            with opener(path, "rb") as stream:
                tail = b""
                while block := stream.read(CHUNK):
                    data = tail + block
                    found |= any(marker in data for marker in markers)
                    tail = data[-overlap:] if overlap else b""
            checked += 1
        except (OSError, EOFError, zlib.error):
            # A gzip exception can include raw input. Report counts only.
            unreadable += 1
    return {"logs_checked": checked, "logs_unreadable": unreadable, "sensitive_marker_in_log": found}


async def relay(reader, writer, counters, markers):
    upstream = None
    tasks = []
    overlap = max(map(len, markers)) - 1

    async def forward(source, target, client_side):
        tail = b""
        first = True
        while data := await source.read(CHUNK):
            if first and client_side and data[0] == 22:
                counters["tls_client_hellos"] += 1
            first = False
            counters["bytes"] += len(data)
            window = tail + data
            counters["sensitive_marker_visible"] |= any(marker in window for marker in markers)
            tail = window[-overlap:] if overlap else b""
            target.write(data)
            await target.drain()

    try:
        peer, upstream = await asyncio.wait_for(asyncio.open_connection("127.0.0.1", PORT+1), 5)
        counters["connections"] += 1
        tasks = [asyncio.create_task(forward(reader, upstream, True)),
                 asyncio.create_task(forward(peer, writer, False))]
        await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
    except (OSError, asyncio.TimeoutError):
        counters["connection_errors"] += 1
    finally:
        for task in tasks:
            task.cancel()
        ends = [writer] if upstream is None else [upstream, writer]
        for end in ends:
            end.close()
        outcomes = await asyncio.gather(*tasks, return_exceptions=True)
        if any(isinstance(error, Exception) for error in outcomes):
            counters["connection_errors"] += 1
        for end in ends:
            try:
                await asyncio.wait_for(end.wait_closed(), 2)
            except (OSError, asyncio.TimeoutError):
                end.transport.abort()


async def run_check():
    password = secrets.token_urlsafe(32)
    env = {**os.environ, "SECURELOGIN_FIXTURE_PASSWORD": password}
    markers = [password.encode()]
    if PHASE not in ("compat","recovery","reset","chat","store","unblock","quick"):
        invites = (RUN / (PHASE+"-packaged") / "config/securelogin/private-invites").glob("*.txt")
        token = max(invites, key=lambda file: file.stat().st_mtime).read_text().strip()
        env["SECURELOGIN_FIXTURE_INVITE"] = token
        markers.append(token.encode())
    if min(map(len, markers)) < 24:
        raise ValueError("Invalid fixture credentials")
    counters = {"connections": 0, "connection_errors": 0, "tls_client_hellos": 0, "bytes": 0,
                "sensitive_marker_visible": False}
    active = {}

    # Separate authenticated, loopback-only test channel simulating a player storing and retyping
    # the codes. The actual game connection never uses this channel. No codes go to disk.
    handoff_key = secrets.token_hex(32)
    recovery = []
    authenticator = None
    qr_confirmed = False
    binding_code = None
    env["SECURELOGIN_FIXTURE_PORT"] = str(PORT)
    async def handoff(reader, writer):
        nonlocal authenticator, qr_confirmed, binding_code
        try:
            message = (await asyncio.wait_for(reader.readline(), 5)).strip().split(b" ")
            if len(message) < 3 or not hmac.compare_digest(message[0], handoff_key.encode()):
                return
            if message[1] == b"save" and not recovery and len(message) == 12:
                if all(re.fullmatch(rb"[A-Za-z0-9_-]{22}", code) for code in message[2:]) and len(set(message[2:])) == 10:
                    recovery.extend(message[2:])
                    markers.extend(recovery)
                    writer.write(b"ok\n")
            elif message[1] == b"scan" and PHASE in ("phase5","recovery","reset") and len(message) == 5:
                import base64
                import pyotp
                import zxingcpp
                from PIL import Image
                width, height = int(message[2]), int(message[3])
                if not (100 <= width <= 4096 and 100 <= height <= 2160):
                    raise ValueError("Invalid test image size")
                frame = Image.frombytes("1", (width, height), base64.b64decode(message[4], validate=True))
                decoded = zxingcpp.read_barcode(frame.convert("L"))
                if decoded and decoded.text.startswith("otpauth://totp/"):
                    auth = pyotp.parse_uri(decoded.text)
                    if auth.name == "GatePlayer" and auth.issuer == "SecureLogin" and auth.interval == 30 and auth.digits == 6:
                        authenticator = auth
                        markers.append(auth.secret.encode())
                        qr_confirmed = True
                        binding_code = auth.now().encode()
                        writer.write(binding_code + b"\n")
            elif message[1] == b"otp" and authenticator:
                writer.write((binding_code if message[2] == b"binding" else authenticator.now().encode()) + b"\n")
            elif message[1:]==[b"admin",b"recovery"] and PHASE=="phase6":
                files=list((RUN/"phase6-packaged/config/securelogin/private-recovery").glob("*.txt"))
                if len(files)==1:
                    grant=files[0].read_bytes().strip()
                    if re.fullmatch(rb"[A-Za-z0-9_-]{22}",grant):
                        markers.append(grant)
                        writer.write(grant+b"\n")
            elif message[1] == b"read" and message[2] in (b"0", b"1") and recovery:
                writer.write(recovery[int(message[2])] + b"\n")
            await writer.drain()
        except (OSError, ValueError, asyncio.TimeoutError):
            pass
        finally:
            writer.close()

    def connected(reader, writer):
        task = asyncio.create_task(relay(reader, writer, counters, markers))
        active[task] = writer
        task.add_done_callback(active.pop)

    clients = {}
    stop = REPORT / "stop"
    result = REPORT / "result.json"
    # Bind before clearing markers, including when an older harness without the lock is running.
    listener = await asyncio.start_server(connected, "127.0.0.1", PORT, start_serving=False)
    helper = await asyncio.start_server(handoff, "127.0.0.1", 0, limit=2*1024*1024)
    env["SECURELOGIN_FIXTURE_HANDOFF_KEY"] = handoff_key
    env["SECURELOGIN_FIXTURE_HANDOFF_PORT"] = str(helper.sockets[0].getsockname()[1])
    try:
        async with helper, listener:
            stop.unlink(missing_ok=True)
            result.unlink(missing_ok=True)
            await listener.start_serving()
            while not stop.exists():
                for role in ("holder", "candidate"):
                    trigger = REPORT / ("launch-" + role)
                    if trigger.exists() and (role not in clients or clients[role].poll() is not None):
                        profile = trigger.read_text(encoding="ascii").strip()
                        if profile and profile not in ("holder", "candidate"):
                            raise ValueError("Unknown fixture user")
                        user_args = ["-PfixtureProfile=" + PHASE + "-" + profile] if profile else []
                        trigger.unlink()
                        with (REPORT / (role + ".log")).open("ab") as log:
                            clients[role] = subprocess.Popen(
                                ["cmd", "/d", "/c", "gradlew.bat", "-P"+PHASE+"Integration=" + role, *user_args, "runClient",
                                 "--offline", "-x", "downloadAssets", "--console=plain"],
                                cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT,
                                creationflags=subprocess.CREATE_NO_WINDOW)
                await asyncio.sleep(0.25)
    finally:
        remaining = list(active)
        for task in remaining:
            # A cancelled just-created task may never enter relay's finally block.
            active[task].close()
            task.cancel()
        await asyncio.gather(*remaining, return_exceptions=True)
    counters["authenticator_qr_decoded"] = qr_confirmed
    counters.update(inspect_logs(RUN, REPORT, markers))
    counters["recovery_markers_checked"] = len(recovery)
    pending = result.with_suffix(".tmp")
    pending.write_text(json.dumps(counters, indent=2), encoding="utf-8")
    pending.replace(result)
    if counters["sensitive_marker_visible"] or counters["sensitive_marker_in_log"] or counters["logs_unreadable"]:
        raise RuntimeError("Wire or log checks did not pass")


def main():
    REPORT.mkdir(parents=True, exist_ok=True)
    with exclusive_run(REPORT):
        asyncio.run(run_check())


if __name__ == "__main__":
    main()
