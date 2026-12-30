"""Run from the repo root with Python 3.11+, server requirements and a JDK 11+.

python tests/macro_jobs.py path/to/Fiji/jars/ij-1.54p.jar [--long]
"""
import asyncio
import json
import os
import socket
import subprocess
import sys

from mcp import StdioServerParameters
from mcp_client_compat import connect, is_error, mime_type, tool_list


def server_params(port, executable=None):
    return StdioServerParameters(
        command=str(executable) if executable else sys.executable,
        args=[] if executable else ["server/fiji_mcp_macro.py"],
        env={"FIJI_PORT": str(port)},
    )


async def check(port, executable=None, long_run=False):
    params = server_params(port, executable)
    async with connect(params) as client:
        tools = await tool_list(client)
        assert "wait_macro" in {tool.name for tool in tools}

        async def call(tool, **args):
            response = await client.call_tool(tool, args)
            assert not is_error(response), response.content
            return json.loads(response.content[0].text)

        assert await call("wait_macro") == {"state": "idle"}
        delay = 70000 if long_run else 2500
        options = {} if delay == 70000 else {"wait_ms": 100}
        job = await call("run_macro", macro=f'print("working"); wait({delay}); return "first";', **options)
        assert job["state"] == "running", job
        key = job["job_id"]
        async with asyncio.timeout(2):
            waiter = asyncio.create_task(call("wait_macro", job_id=key))
            await asyncio.sleep(0.1)
            probe = await client.call_tool("launch_fiji", {})
            assert probe.content[0].text == "Already connected"
            for tool, args in [("run_macro", {"macro": "wait(1);"}),
                               ("get_results", {}), ("get_image_content", {})]:
                busy = await client.call_tool(tool, args)
                assert is_error(busy) and key in busy.content[0].text, busy
            progress = await call("wait_macro", wait_ms=0)
            assert progress["state"] == "running" and progress["log"] == ["working"], progress
        done = await waiter
        assert done["result"] == "first" and done["state"] == "done", done
        assert done["job_id"] == key and "new_images_opened" in done
        assert (await call("run_macro", macro='return "second";'))["result"] == "second"
        assert await call("wait_macro", job_id=key) == done
        assert is_error((await client.call_tool("wait_macro", {"job_id": "missing"})))
        assert is_error((await client.call_tool("wait_macro", {"cancel": True})))
        assert is_error((await client.call_tool("run_macro", {"macro": "wait(1);", "wait_ms": -1})))
        assert is_error((await client.call_tool("run_macro", {"macro": "undefinedFunction();"})))
        assert is_error((await client.call_tool("wait_macro", {})))
        assert (await call("run_macro", macro='return "ok";'))["result"] == "ok"
        for _ in range(5):
            await call("run_macro", macro='return "new";')
        assert is_error((await client.call_tool("wait_macro", {"job_id": key})))
        print("PASS", delay, "ms")


if __name__ == "__main__":
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    cp = os.pathsep.join([sys.argv[1], "plugin/target/Fiji_Macro_Bridge.jar"])
    with subprocess.Popen(
        ["java", "-cp", cp, "tests/TestBridge.java", str(port)],
        stdin=subprocess.PIPE, stdout=subprocess.PIPE,
    ) as bridge:
        try:
            assert bridge.stdout.readline().strip() == b"ready"
            asyncio.run(asyncio.wait_for(check(port, long_run="--long" in sys.argv), 90))
        finally:
            bridge.kill()
