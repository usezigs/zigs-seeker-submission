#!/usr/bin/env python3
"""Exercise the Android private approval verifier on two designated test installations."""
import argparse
import concurrent.futures
import json
import re
import secrets
import socket
import subprocess
from contextlib import ExitStack
from pathlib import Path

RUNNER = "app.zigs.seeker.demo.test/androidx.test.runner.AndroidJUnitRunner"
CASE = "app.zigs.android.seeker.ThresholdApprovalTest#approveAcrossTwoAndroidInstallations"

def adb(target, *arguments, timeout=90):
    result = subprocess.run(["adb", *target, *arguments], capture_output=True, timeout=timeout)
    if result.returncode:
        raise RuntimeError("ADB could not complete the operation on a designated test installation.")
    return result.stdout.decode("utf8", errors="replace")

def run(first, second, output):
    targets = [first, second]
    if adb(first, "get-serialno").strip() == adb(second, "get-serialno").strip():
        raise ValueError("Select two different Android installations.")
    for target in targets:
        if RUNNER not in adb(target, "shell", "pm", "list", "instrumentation"):
            raise ValueError("Install the isolated judge APK and matching instrumentation APK on both devices.")
    token = secrets.token_hex(16)
    with ExitStack() as stack:
        listener = stack.enter_context(socket.socket())
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
        listener.listen(2)
        listener.settimeout(45)
        for target in targets:
            adb(target, "reverse", "--no-rebind", f"tcp:{port}", f"tcp:{port}")
            stack.callback(adb, target, "reverse", "--remove", f"tcp:{port}")
        pool = stack.enter_context(concurrent.futures.ThreadPoolExecutor(2))
        tests = [pool.submit(adb, target, "shell", "am", "instrument", "-w", "-e", "class", CASE,
            "-e", "judgePeerPort", str(port), "-e", "judgeSeat", str(seat), "-e", "judgeRunToken", token,
            RUNNER) for seat, target in zip((1, 3), targets)]
        peers, commits, digests = {}, {}, set()
        def receive(stream):
            frame = stream.readline(4097)
            if not frame.endswith(b"\n") or len(frame) > 4096:
                raise ValueError("Invalid fixture message.")
            return json.loads(frame)
        def field(message, name, size):
            value = message.get(name)
            if not isinstance(value, str) or not re.fullmatch(f"[0-9a-f]{{{size}}}", value):
                raise ValueError("Invalid public field in fixture message.")
            return value
        def broadcast(data):
            for peer in peers.values():
                peer.write(json.dumps(data).encode() + b"\n")
        for _ in targets:
            sock, _ = listener.accept()
            stack.enter_context(sock)
            sock.settimeout(45)
            stream = stack.enter_context(sock.makefile("rwb", buffering=0))
            hello = receive(stream)
            seat = str(hello.get("seat"))
            if hello.get("token") != token or seat not in ("1", "3") or seat in peers:
                raise ValueError("Unexpected peer.")
            peers[seat] = stream
            commits[seat] = field(hello, "commitment", len(hello["commitment"]))
            if not 128 <= len(commits[seat]) <= 256:
                raise ValueError("Invalid commitment length.")
            digests.add(field(hello, "digest", 64))
        if len(digests) != 1:
            raise ValueError("The Android installations disagree on the proposal.")
        broadcast(commits)
        broadcast({seat: field(receive(peer), "share", 64) for seat, peer in peers.items()})
        receipts = [receive(peer) for peer in peers.values()]
        for result in tests:
            if "OK (1 test)" not in result.result():
                raise RuntimeError("A device did not finish its native approval checks.")
        if receipts[0] != receipts[1] or receipts[0].get("digest") not in digests:
            raise ValueError("The installations disagree on the group signature.")
        receipt = {"signature": field(receipts[0], "signature", 128), "digest": digests.pop()}
        if output:
            Path(output).write_text(json.dumps(receipt, indent=2) + "\n")
        print("Two Android installations reviewed the same private 0.2 SOL fixture. Each refused one share.")
        print("Both verified the same combined signature. No chain transaction was submitted.")

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--first", required=True, help="ADB serial of the first test installation, or 'usb'")
    parser.add_argument("--second", required=True, help="ADB serial of the second test installation, or 'usb'")
    parser.add_argument("--public-sample", help="Optional output containing only the digest and public signature")
    args = parser.parse_args()
    def target(value):
        return ["-d"] if value == "usb" else ["-s", value]
    run(target(args.first), target(args.second), args.public_sample)
