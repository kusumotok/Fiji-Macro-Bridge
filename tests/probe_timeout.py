"""Bounded launch probe tests against disposable loopback listeners."""
import argparse
import asyncio
from contextlib import contextmanager
import json
import socket
import socketserver
import sys
import threading
import time
from pathlib import Path
from unittest.mock import patch

from mcp import StdioServerParameters
from mcp_client_compat import connect, is_error

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "server"))
import fiji_mcp_macro as bridge


class QuietHandler(socketserver.BaseRequestHandler):
    def handle(self):
        self.request.settimeout(0.5)
        try:
            self.request.recv(4096)
            if self.server.mode == "wrong":
                self.request.sendall(b'{"status":"success","result":"wrong"}\n')
                return
            if self.server.mode == "drip":
                while not self.server.release.wait(0.1):
                    self.request.sendall(b"x")
            else:
                self.server.release.wait(5)
        except OSError:
            pass


class Listener(socketserver.ThreadingTCPServer):
    daemon_threads = True
    allow_reuse_address = True

    def __init__(self, mode, activate=True):
        self.mode = mode
        self.release = threading.Event()
        super().__init__(("127.0.0.1", 0), QuietHandler, bind_and_activate=activate)
        if not activate:
            self.server_bind()


@contextmanager
def running(mode):
    server = Listener(mode)
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.02}, daemon=True)
    thread.start()
    try:
        yield server.server_address[1]
    finally:
        server.release.set()
        server.shutdown()
        server.server_close()
        thread.join(1)


async def check_binary(executable=None):
    # Closing this ephemeral reservation leaves a free port. On Windows the
    # refusal itself can take about 2 seconds; readiness must still launch.
    with socket.socket() as vacant:
        vacant.bind(("127.0.0.1", 0))
        port = vacant.getsockname()[1]
    params = StdioServerParameters(
        command=str(executable) if executable else sys.executable,
        args=[] if executable else [str(ROOT / "server" / "fiji_mcp_macro.py")],
        env={"FIJI_PORT": str(port), "FIJI_TIMEOUT": "1",
             "FIJI_PATH": str(ROOT / "missing-probe-test-launcher.exe")},
    )
    async with connect(params) as client:
        result = await asyncio.wait_for(client.call_tool("launch_fiji", {}), timeout=6)
        assert is_error(result) and "FIJI_PATH" in result.content[0].text, result
        print("PASS closed port proceeds to Fiji-path validation, without launching", flush=True)
    for mode in ("silent", "drip", "wrong"):
        with running(mode) as port:
            params = StdioServerParameters(
                command=str(executable) if executable else sys.executable,
                args=[] if executable else [str(ROOT / "server" / "fiji_mcp_macro.py")],
                # Never allow the test to launch the installed Fiji.
                env={"FIJI_PORT": str(port), "FIJI_TIMEOUT": "600",
                     "FIJI_PATH": str(ROOT / "missing-probe-test-launcher.exe")},
            )
            async with connect(params) as client:
                started = time.monotonic()
                result = await asyncio.wait_for(client.call_tool("launch_fiji", {}), timeout=6)
                elapsed = time.monotonic() - started
                assert is_error(result), result
                assert "Bridge port" in result.content[0].text, result
                assert elapsed < 4.5, (mode, elapsed)
                print(f"PASS occupied {mode} port rejected in {elapsed:.2f}s", flush=True)


def check_readiness_deadline():
    # Model Fiji being launched: reserve a bound but not yet listening port;
    # fake Popen activates a silent test listener without spawning a process.
    server = Listener("silent", activate=False)
    started_thread = None
    def launch(*args, **kwargs):
        nonlocal started_thread
        server.server_activate()
        started_thread = threading.Thread(target=server.serve_forever,
                                          kwargs={"poll_interval": 0.02}, daemon=True)
        started_thread.start()
        return object()
    instance = bridge.FijiMacroServer()
    instance.fiji_port = server.server_address[1]
    instance.fiji_path = sys.executable
    instance.timeout = 600
    real_probe = instance._probe
    def probe(deadline=None):
        # Windows can take longer to report connection-refused than the
        # intentionally shortened 0.15s per-attempt test budget.
        return False if deadline is None else real_probe(deadline)
    try:
        with (
            patch.object(bridge, "LAUNCH_WAIT_SEC", 0.7),
            patch.object(bridge, "RETRY_INTERVAL", 0.08),
            patch.object(bridge, "PROBE_TIMEOUT_SEC", 0.15),
            patch.object(instance, "_probe", side_effect=probe),
            patch.object(bridge.subprocess, "Popen", side_effect=launch) as proc,
        ):
            started = time.monotonic()
            try:
                instance._launch_fiji()
                raise AssertionError("expected bounded readiness timeout")
            except TimeoutError as exc:
                assert "did not become ready" in str(exc), exc
            elapsed = time.monotonic() - started
            assert proc.call_count == 1
            assert 0.60 <= elapsed < 1.3, elapsed
            print(f"PASS bounded total readiness deadline ({elapsed:.2f}s for 0.7s)", flush=True)
    finally:
        server.release.set()
        if started_thread is not None:
            server.shutdown()
            started_thread.join(1)
        server.server_close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bundle", type=Path)
    args = parser.parse_args()
    check_readiness_deadline()
    asyncio.run(check_binary((args.bundle / "fiji-mcp-server.exe").resolve(strict=True) if args.bundle else None))
