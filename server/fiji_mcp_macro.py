import asyncio
import json
import os
import socket
import subprocess
import sys
import time
from typing import Any, Dict, List

from jsonschema import Draft202012Validator
from mcp.server import Server
from mcp.types import CallToolResult, ImageContent, TextContent, Tool, ListToolsResult

DEFAULT_HOST = "127.0.0.1"
DEFAULT_PORT = 5048
DEFAULT_TIMEOUT = 600
MAX_WAIT_MS = 50_000
LAUNCH_WAIT_SEC = 30
RETRY_INTERVAL = 2
PROBE_TIMEOUT_SEC = 3.0


class FijiMacroServer:
    def __init__(self) -> None:
        self.fiji_host = DEFAULT_HOST
        self.fiji_port = int(os.getenv("FIJI_PORT", DEFAULT_PORT))
        self.fiji_path = os.getenv("FIJI_PATH", "")
        self.timeout = int(os.getenv("FIJI_TIMEOUT", DEFAULT_TIMEOUT))
        self.tools = {tool.name: tool for tool in self._tools()}
        self.validators = {name: Draft202012Validator(tool.input_schema) for name, tool in self.tools.items()}
        self.app = Server("fiji-macro", on_list_tools=self._list_tools, on_call_tool=self._call_tool)

    def _send_command(self, command: str, args: Dict[str, Any] | None = None, *, deadline: float | None = None) -> Any:
        if command in ("run_macro", "wait_macro"):
            args = dict(args or {})
            wait_ms = args.get("wait_ms", MAX_WAIT_MS)
            if type(wait_ms) is not int or not 0 <= wait_ms <= MAX_WAIT_MS:
                raise ValueError(f"wait_ms must be an integer between 0 and {MAX_WAIT_MS}")
            args["wait_ms"] = min(wait_ms, max(0, self.timeout * 1000 - 1000))
            if command == "run_macro" and "pause_id" in args:
                # An older plugin must not silently run a stale helper as a new macro.
                command = "run_helper"
            if command == "wait_macro" and (args.get("resume") or args.get("cancel")):
                if args.get("resume") and args.get("cancel"):
                    raise ValueError("Choose either resume or cancel")
                if not args.get("pause_id"):
                    raise ValueError("Use the current pause_id from waiting_for_user")
        request = {"command": command, "args": args or {}}
        try:
            with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
                def remaining_timeout() -> float:
                    if deadline is None:
                        return self.timeout
                    left = deadline - time.monotonic()
                    if left <= 0:
                        raise socket.timeout("control request deadline exceeded")
                    return left

                sock.settimeout(remaining_timeout())
                sock.connect((self.fiji_host, self.fiji_port))
                sock.settimeout(remaining_timeout())
                sock.sendall((json.dumps(request) + "\n").encode("utf-8"))

                if deadline is None:
                    # One JSON line per connection. Buffer large images and tables
                    # without re-copying and re-scanning every preceding chunk.
                    with sock.makefile("rb") as stream:
                        response_data = stream.readline()
                else:
                    # A wrong service may trickle bytes; a per-recv timeout alone
                    # would not enforce the total deadline. Control replies are small.
                    buffer = bytearray()
                    while True:
                        sock.settimeout(remaining_timeout())
                        chunk = sock.recv(1024)
                        if not chunk:
                            raise ConnectionError("Fiji closed the connection before a complete control response.")
                        buffer.extend(chunk)
                        if b"\n" in chunk:
                            response_data = bytes(buffer).split(b"\n", 1)[0]
                            break
                        if len(buffer) >= 8192:
                            raise ConnectionError("Control response exceeded the expected size.")
            if not response_data:
                raise ConnectionError("Fiji closed the connection without a response.")
            response = json.loads(response_data)
        except ConnectionRefusedError as exc:
            raise ConnectionError("Fiji is not running. Use launch_fiji first.") from exc
        except socket.timeout as exc:
            raise TimeoutError("Fiji control request timed out." if deadline is not None else f"Request to Fiji timed out after {self.timeout}s") from exc

        if response.get("status") == "error":
            raise RuntimeError(response.get("error", "Unknown error from Fiji"))
        return response.get("result")

    def _probe(self, deadline: float | None = None) -> bool:
        try:
            result = self._send_command("ping", deadline=self._control_deadline(deadline))
        except ConnectionError as exc:
            if isinstance(exc.__cause__, ConnectionRefusedError):
                return False
            raise ConnectionError("Bridge port is open but did not return a valid Fiji response.") from exc
        except (TimeoutError, ValueError, RuntimeError) as exc:
            # Do not start or toggle Fiji when another service accepts the port.
            raise ConnectionError("Bridge port is open or unavailable but did not return a valid Fiji ping.") from exc
        if result != "pong":
            raise ConnectionError("Bridge port returned an unexpected response.")
        return True

    def _control_deadline(self, deadline: float | None = None) -> float:
        short = time.monotonic() + PROBE_TIMEOUT_SEC
        return short if deadline is None else min(short, deadline)

    def _startup_message(self, message: str, deadline: float | None = None) -> str:
        try:
            note = self._send_command("startup_check", deadline=self._control_deadline(deadline))
        except RuntimeError as exc:
            if "Unknown command: startup_check" in str(exc):
                return message  # Older bridge with ping only.
            raise
        except TimeoutError:
            return f"{message}\nUpdater check timed out; Fiji is connected but the notification status is unconfirmed."
        return f"{message}\n{note}" if note else message

    def _launch_fiji(self) -> str:
        if self._probe():
            return self._startup_message("Already connected")
        if not self.fiji_path or not os.path.exists(self.fiji_path):
            raise FileNotFoundError("FIJI_PATH is not configured or does not exist.")

        kwargs: Dict[str, Any] = {}
        if sys.platform == "win32":
            kwargs["creationflags"] = (
                subprocess.CREATE_NEW_PROCESS_GROUP | subprocess.DETACHED_PROCESS
            )
        else:
            kwargs["start_new_session"] = True

        subprocess.Popen(
            [self.fiji_path, "-eval", f"run('Fiji Macro Bridge', '{self.fiji_port}');"],
            **kwargs,
        )

        deadline = time.monotonic() + LAUNCH_WAIT_SEC
        while time.monotonic() < deadline:
            try:
                if self._probe(deadline):
                    return self._startup_message("Fiji launched and bridge connected.", deadline)
            except (ConnectionError, OSError):
                # Startup may temporarily accept connections before responding.
                # The pre-launch probe already ruled out an occupied wrong service.
                pass
            remaining = deadline - time.monotonic()
            if remaining > 0:
                time.sleep(min(RETRY_INTERVAL, remaining))

        raise TimeoutError(
            "Fiji was launched, but the bridge did not become ready within "
            f"{LAUNCH_WAIT_SEC}s."
        )

    def _tools(self) -> List[Tool]:
        wait_schema = {
            "type": "integer", "minimum": 0, "maximum": MAX_WAIT_MS,
            "description": "Milliseconds to wait for a reply (default 50000). Zero polls immediately.",
        }
        pause_schema = {
            "type": "string", "minLength": 1,
            "description": "Exact pause_id from the current waiting_for_user prompt.",
        }
        return [
            Tool(
                name="launch_fiji",
                description="Launch Fiji and start the Fiji Macro Bridge plugin.",
                input_schema={"type": "object", "properties": {}},
            ),
            Tool(
                name="run_macro",
                description=(
                    "Execute an ImageJ macro (IJ1 macro language). Returns JSON with the "
                    "macro result string, added/total Fiji log lines, any newly opened "
                    "images, and the current Results Table row count. If state is running, "
                    "use wait_macro with the returned job_id. Do not resubmit the macro. "
                    "At waiting_for_user, inspect the message. Only for a requested helper "
                    "(e.g. makeRectangle), pass pause_id. Helpers share the active image, "
                    "cannot nest prompts or run in batch mode, and do not resume the parent."
                ),
                input_schema={
                    "type": "object",
                    "properties": {
                        "macro": {
                            "type": "string",
                            "description": "ImageJ macro code",
                        },
                        "wait_ms": wait_schema,
                        "pause_id": pause_schema,
                    },
                    "required": ["macro"],
                    "additionalProperties": False,
                },
            ),
            Tool(
                name="wait_macro",
                description=(
                    "Wait for a macro without executing it again. Returns running or done "
                    "with the final result. Without job_id, selects the latest parent or idle. "
                    "At waiting_for_user, allow manual action in Fiji or use the current "
                    "pause_id with resume=true (OK) or cancel=true (Cancel). "
                    "Only respond after the requested action is complete or cancellation is intended."
                ),
                input_schema={
                    "type": "object",
                    "properties": {
                        "job_id": {"type": "string", "description": "ID from run_macro"},
                        "log_from": {
                            "type": "integer", "minimum": 0, "maximum": 2147483647,
                            "description": "Previous log_total_lines to receive only newer log lines.",
                        },
                        "wait_ms": wait_schema,
                        "pause_id": pause_schema,
                        "resume": {"type": "boolean", "description": "Confirm this waitForUser prompt."},
                        "cancel": {"type": "boolean", "description": "Cancel this paused macro."},
                    },
                    "additionalProperties": False,
                },
            ),
            Tool(
                name="get_results",
                description=(
                    "Read a page of the shared Fiji Results Table. Returns columns, "
                    "rows (2D array), total, offset and next_offset if more rows exist. "
                    "Numbers use the table's displayed precision. Default 100 rows; "
                    "repeat with next_offset. Pages reflect the live table, not a snapshot."
                ),
                input_schema={
                    "type": "object",
                    "properties": {
                        "offset": {"type": "integer", "minimum": 0, "maximum": 2147483647, "default": 0},
                        "limit": {"type": "integer", "minimum": 1, "maximum": 10000, "default": 100},
                    },
                    "additionalProperties": False,
                },
            ),
            Tool(
                name="get_image_content",
                description=(
                    "View an open Fiji image as a PNG plus compact source-coordinate metadata, "
                    "without changing the image or GUI. Defaults to the active view, downsampled "
                    "to a longest side of at most 1568 px. Use region (zero-based source pixels) "
                    "to inspect details at native resolution; C/Z/T indices are one-based."
                ),
                input_schema={
                    "type": "object",
                    "properties": {
                        "image": {"anyOf": [{"type": "integer"}, {"type": "string"}],
                                  "description": "Image ID or exact unique title; defaults to active."},
                        "region": {
                            "type": "object", "additionalProperties": False,
                            "required": ["x", "y", "width", "height"],
                            "properties": {
                                "x": {"type": "integer", "minimum": 0},
                                "y": {"type": "integer", "minimum": 0},
                                "width": {"type": "integer", "minimum": 1},
                                "height": {"type": "integer", "minimum": 1},
                            },
                        },
                        "max_size": {"type": "integer", "minimum": 1, "maximum": 4096, "default": 1568,
                                     "description": "Max output long edge; never upscales."},
                        "channels": {"type": "array", "items": {"type": "integer", "minimum": 1},
                                     "minItems": 1, "uniqueItems": True},
                        "slice": {"type": "integer", "minimum": 1},
                        "frame": {"type": "integer", "minimum": 1},
                        "mode": {"type": "string", "enum": ["composite", "color", "grayscale"],
                                 "description": "color/grayscale require one channel."},
                        "display": {"type": "object", "additionalProperties": False,
                                    "required": ["min", "max"],
                                    "properties": {"min": {"type": "number"}, "max": {"type": "number"}},
                                    "description": "Temporary display min/max for selected channels."},
                        "lut": {"type": "string", "enum": ["grays", "red", "green", "blue", "cyan",
                                                              "magenta", "yellow", "fire", "ice", "spectrum"],
                                "description": "Temporary LUT, one scalar channel only."},
                    },
                    "additionalProperties": False,
                },
            ),
        ]


    async def _list_tools(self, ctx, params):
        return ListToolsResult(tools=list(self.tools.values()))

    async def _call_tool(self, ctx, params):
        name, arguments = params.name, params.arguments or {}
        try:
            if name not in self.validators:
                raise ValueError(f"Unknown tool: {name}")
            self.validators[name].validate(arguments)
            if name == "launch_fiji":
                result = await asyncio.to_thread(self._launch_fiji)
                return CallToolResult(content=[TextContent(type="text", text=result)])

            if name == "get_image_content":
                result = await asyncio.to_thread(
                    self._send_command, "get_image_content", arguments
                )
                if not isinstance(result, dict) or not isinstance(result.get("png"), str) or not isinstance(result.get("metadata"), dict):
                    raise RuntimeError("Update the Fiji Macro Bridge JAR to match this server.")
                return CallToolResult(content=[
                    ImageContent(type="image", data=result["png"], mime_type="image/png"),
                    TextContent(type="text", text=json.dumps(result["metadata"], ensure_ascii=False, separators=(",", ":"))),
                ])

            result = await asyncio.to_thread(self._send_command, name, arguments)
            if name == "get_results" and not isinstance(result, dict):
                raise RuntimeError("Update the Fiji Macro Bridge JAR to match this server.")
            if name in ("run_macro", "wait_macro", "get_results"):
                text = json.dumps(result, ensure_ascii=False, separators=(",", ":"))
            else:
                text = str(result)
            return CallToolResult(content=[TextContent(type="text", text=text)])
        except Exception as exc:
            return CallToolResult(
                content=[TextContent(type="text", text=f"Error: {exc}")],
                is_error=True,
            )

    async def run(self) -> None:
        from mcp.server.stdio import stdio_server

        # SDK v2 owns private stdio descriptors and isolates subprocess stdout.
        async with stdio_server() as streams:
            await self.app.run(
                streams[0], streams[1], self.app.create_initialization_options()
            )


def main() -> None:
    try:
        asyncio.run(FijiMacroServer().run())
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
