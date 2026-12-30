"""Run from the repo root after mvn package. Needs Windows, a display, JDK, Python 3.11+ and MCP.

python tests/fiji_gui.py path/to/Fiji [--long] [--bundle release/windows-x64]

Launches a disposable copy of Fiji. Does not connect to a user's running Fiji.
"""
import argparse
import asyncio
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import time
from zipfile import ZipFile

from mcp_client_compat import connect, is_error, mime_type, tool_list

import macro_jobs
import wait_for_user
import read_views


def prepare(source, root, home, plugin, updater):
    for name in ("config", "jars", "plugins", "images", "lib", "luts", "macros", "scripts"):
        if (source / name).is_dir():
            shutil.copytree(source / name, root / name)
    launcher = root / "fiji-windows-x64.exe"
    shutil.copy2(source / launcher.name, launcher)
    for name in ("db.xml.gz", ".checksums"):
        if (source / name).is_file():
            shutil.copy2(source / name, root / name)
    shutil.copy2(plugin, root / "plugins")
    patterns = ["ij-1.*.jar"]
    fixtures = ["PromptButtons", "ViewFixture"]
    if updater:
        patterns.extend(["imagej-legacy-*.jar", "scijava-common-*.jar"])
        fixtures.append("StartupPrompt")
    cp = os.pathsep.join(str(next((root / "jars").glob(pattern))) for pattern in patterns)
    subprocess.run([
        "javac", "-proc:none", "--release", "8", "-Xlint:-options", "-cp", cp,
        "-d", str(home), *[f"tests/{name}.java" for name in fixtures],
    ], check=True)
    with ZipFile(root / "jars" / "test-prompt-buttons.jar", "w") as jar:
        for name in fixtures:
            jar.write(home / f"{name}.class", f"{name}.class")
    return launcher


def wait_until_ready(process, port):
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        if process.poll() is not None:
            raise RuntimeError("Test Fiji exited during startup")
        try:
            with socket.create_connection(("127.0.0.1", port), timeout=0.3) as sock:
                sock.settimeout(2)
                sock.sendall(b'{"command":"ping"}\n')
                if b'"pong"' in sock.makefile("rb").readline():
                    return
        except OSError:
            pass
        time.sleep(0.2)
    raise TimeoutError(f"Fiji did not respond on port {port}")


async def check_updater(port, executable, home, mode):
    async def signal(name):
        for _ in range(250):
            if (home / "error").exists():
                raise AssertionError((home / "error").read_text())
            if (home / name).exists():
                return
            await asyncio.sleep(0.025)
        raise TimeoutError(name)

    params = macro_jobs.server_params(port, executable)
    async with connect(params) as client:
        await signal("other" if mode == "late" else "prompt")
        response = await client.call_tool("launch_fiji", {})
        assert not is_error(response), response
        if mode == "late":
            assert response.content[0].text == "Already connected", response
            await asyncio.sleep(0.45)
            (home / "release-other").touch()
            await signal("ready")
            job = await client.call_tool("run_macro", {"macro": 'wait(1800); return "ready";', "wait_ms": 0})
            assert not is_error(job), job
            (home / "trigger").touch()
            response = await client.call_tool("wait_macro", {})
            assert not is_error(response), response
            result = json.loads(response.content[0].text)
            assert result["result"] == "ready", result
            assert "note" not in json.loads((await client.call_tool("wait_macro", {})).content[0].text)
        assert "dismissed without updating" in response.content[0].text, response
        await signal("canceled")
        assert (await client.call_tool("launch_fiji", {})).content[0].text == "Already connected"
        print("PASS native Fiji updater", mode, flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("fiji", type=Path)
    parser.add_argument("--long", action="store_true", help="include the 70-second macro")
    parser.add_argument("--bundle", type=Path, help="test this directory's packaged exe and jar")
    parser.add_argument("--updater", choices=["early", "late"], help="test only the named startup prompt case")
    args = parser.parse_args()
    source = args.fiji.resolve(strict=True)
    executable = (args.bundle / "fiji-mcp-server.exe").resolve(strict=True) if args.bundle else None
    if executable:
        shutdown = subprocess.run([executable], input=b"", capture_output=True, timeout=20, check=True)
        assert not shutdown.stdout and not shutdown.stderr, shutdown
        print("PASS packaged server clean EOF", flush=True)
    plugin = (args.bundle or Path("plugin/target")) / "Fiji_Macro_Bridge.jar"
    java = sorted((source / "java" / "win64").glob("*/bin/java.exe"))[-1].parents[1]
    with tempfile.TemporaryDirectory(prefix="fiji-test-", dir="plugin/target") as temp:
        root = Path(temp).resolve() / "Fiji"
        home = root.parent / "home"
        home.mkdir()
        launcher = prepare(source, root, home, plugin, args.updater)
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = sock.getsockname()[1]
        command = [
            str(launcher), "--allow-multiple", "--no-splash", "--heap=1g", f"--java-home={java}",
            f"-Duser.home={home}", f"-Djava.io.tmpdir={home}", "-Dimagej.updater.disableAutocheck=true",
            "--", "-eval", f"run('Fiji Macro Bridge', '{port}');",
        ]
        if args.updater:
            command[-1] += f" call('StartupPrompt.arm', '{args.updater}');"
        env = os.environ.copy()
        env.pop("FIJI_PORT", None)  # Exercise IJM run(command, options).
        with subprocess.Popen(command, cwd=root, env=env, creationflags=subprocess.CREATE_NO_WINDOW) as process:
            try:
                wait_until_ready(process, port)
                print(f"Test Fiji ready on port {port}", flush=True)
                if args.updater:
                    asyncio.run(asyncio.wait_for(check_updater(port, executable, home, args.updater), 25))
                    return
                asyncio.run(asyncio.wait_for(macro_jobs.check(port, executable, args.long), 100))
                asyncio.run(asyncio.wait_for(wait_for_user.check(port, home, executable), 60))
                asyncio.run(asyncio.wait_for(read_views.check(port, executable), 60))
            finally:
                process.kill()


if __name__ == "__main__":
    main()
