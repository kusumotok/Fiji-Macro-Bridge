# Fiji Macro Bridge

[日本語版 README](./README.ja.md)

An MCP bridge that allows AI agents such as Claude Code and Codex to control a running **Fiji (ImageJ)** instance through ImageJ macros.

- **Only four MCP tools.** Instead of exposing a separate tool for every Fiji command, the bridge relies on the AI model's ability to write ImageJ macros, reducing context overhead.
- **Inspectable and reproducible workflows.** Image processing takes place within Fiji using standard ImageJ macros that can be inspected, modified, and rerun without the AI agent.
- **Designed for iterative debugging.** The bridge provides execution results, error messages, and visual feedback. Blocking modal dialogs are automatically dismissed where possible, and their contents are returned as errors.
- **Localhost only.** The Fiji plugin listens exclusively on the loopback interface.

Tested on Windows. Other operating systems have not yet been tested.

## Quick Install (Windows)

1. Download `fiji-macro-bridge-windows-x64.zip` from [GitHub Releases](https://github.com/kusumotok/Fiji-Macro-Bridge/releases) and extract it.
2. Run `install.bat`. The installer installs the Fiji plugin and MCP server, and can configure Claude Desktop, the Codex app, or a custom JSON-based MCP configuration.
3. Restart your MCP client.
4. Call `launch_fiji` to establish or verify the connection.

No separate Python installation is required when using the prebuilt Windows release package.

For detailed installation instructions, see [docs/install-windows.md](./docs/install-windows.md).

To uninstall, run `%LOCALAPPDATA%\FijiMacroBridge\uninstall.bat`.

## Manual Installation

The bridge can also be installed without the Windows installer or building from source.

**Requirements:** Fiji and Python 3.10 or later.

1. Download `Fiji_Macro_Bridge.jar` from [GitHub Releases](https://github.com/kusumotok/Fiji-Macro-Bridge/releases) and place it in Fiji's `plugins/` directory.
2. Obtain the `server/` directory from this repository.
3. Install the Python dependencies:

   ```bash
   python -m pip install -r server/requirements.txt
   ```

4. Configure your MCP client to run the Python server.

A minimal JSON configuration:

```json
{
  "mcpServers": {
    "fiji-macro": {
      "command": "python",
      "args": ["/path/to/server/fiji_mcp_macro.py"],
      "env": {
        "FIJI_PATH": "/path/to/Fiji/executable",
        "FIJI_PORT": "5048"
      }
    }
  }
}
```

Adjust the paths, Python command, and configuration format for your environment.

5. Restart your MCP client and call `launch_fiji`.

The bridge plugin can also be started manually from `Plugins > Macro Bridge > Fiji Macro Bridge` in Fiji.

This installation method has been tested on Windows, but not on other operating systems.

## Verification

All four MCP tools can be tested without an external image file.

1. Call `launch_fiji`. A successful launch message or `Already connected` indicates that the connection is working.
2. Call `run_macro` with the following ImageJ macro:

   ```
   newImage("bridge-test", "8-bit ramp", 256, 256, 1);
   run("Measure");
   return getTitle();
   ```

3. Call `get_results` to verify that a new measurement has been recorded.
4. Call `get_image_content` to verify that the generated image is returned.

This test creates a new image and adds a measurement to the shared Results Table. Do not clear existing measurements without the user's permission.

## MCP Tools

| Tool | Description |
|---|---|
| `launch_fiji` | Launches Fiji with the bridge plugin. Returns `Already connected` if a connection is already established. |
| `run_macro` | Executes an ImageJ macro (IJ1). Returns JSON containing the macro's result, added and total log line counts, newly opened images, and the Results Table row count. Returns an error message on failure. |
| `get_results` | Returns the entire shared Results Table as compact JSON. |
| `get_image_content` | Returns the active image as a PNG with ROIs and overlays rendered into the output. |

Other operations, including opening files, listing images, reading logs, performing measurements, and batch processing, are performed through ImageJ macros passed to `run_macro`.

Examples:

| Operation | ImageJ macro |
|---|---|
| Open an image | `open(path)` |
| List open images | `getList("image.titles")` |
| Read the Log window | `getInfo("log")` |
| Perform measurements | `run("Measure")` |

## Limitations

- Fiji must run with a GUI.
- `run_macro` supports only the ImageJ macro language (IJ1), not JavaScript, Groovy, or other scripting languages.
- Macros that require user input, such as those using `waitForUser` or `Dialog.create`, are not supported.
- The default timeout is 600 seconds. A macro may continue running after a timeout, and restarting Fiji may be necessary.
- `get_results` returns the entire shared Results Table. To retrieve only subsequent measurements, clear the table beforehand using `run("Clear Results");` if appropriate.
- `get_image_content` returns the active image, not a screenshot of the entire Fiji window.
- Only one Fiji instance can be controlled at a time.

## Build from Source

Building from source is intended primarily for contributors and advanced users. General users should use the prebuilt release packages.

```bash
python -m pip install -r server/requirements.txt
cd plugin
mvn package
```

Copy the generated `plugin/target/Fiji_Macro_Bridge.jar` into Fiji's `plugins/` directory and configure the MCP server as described under Manual Installation.

For Windows release packaging instructions, see [docs/build-windows-release.md](./docs/build-windows-release.md).

For the detailed technical specification, see [SPEC.md](./SPEC.md) (in Japanese).

## Background

This project is a rewrite of the archived [fiji-mcp-bridge](https://github.com/kusumotok/fiji-mcp-bridge), which provided approximately 40 MCP tools.

In my experience with Claude and Codex, reducing the tool set to four did not noticeably reduce their ability to operate Fiji, while substantially reducing context overhead. This may not apply to smaller or local models.

Tools from the previous implementation, such as `check_connection`, `list_open_images`, `get_log`, `run_script`, `open_image`, and `get_window_screenshot`, are therefore no longer available.

See [fiji/fiji-llm#22](https://github.com/fiji/fiji-llm/issues/22) for further discussion.

## Issues

If you encounter installation or runtime problems, please report them on [GitHub Issues](https://github.com/kusumotok/Fiji-Macro-Bridge/issues).

## License

MIT
