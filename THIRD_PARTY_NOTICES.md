# Third-Party Notices

This project is distributed under the MIT License. See [LICENSE](./LICENSE).

Released artifacts may contain the following third-party components:

## Included in `Fiji_Macro_Bridge.jar`

### `org.json:json:20261213`

- Project: JSON in Java
- Upstream: https://github.com/stleary/JSON-java
- License: Public Domain
- Notes: This dependency is shaded into the plugin JAR.

## Used at build time or runtime, but not bundled in the plugin JAR

### `net.imagej:ij:1.54p`

- Project: ImageJ
- Upstream: https://github.com/imagej/ImageJ
- License: Public Domain
- Notes: Declared with Maven scope `provided`. The code runs against the ImageJ classes already shipped with Fiji and is not redistributed inside the plugin JAR.

### Python MCP server dependencies (`mcp`, `jsonschema`, `anyio`)

- Direct dependencies are declared in `server/requirements.txt`:
  - `mcp` (Model Context Protocol Python SDK): https://github.com/modelcontextprotocol/python-sdk (MIT)
  - `jsonschema`: https://github.com/python-jsonschema/jsonschema (MIT)
  - `anyio`: https://github.com/agronholm/anyio (MIT)
- Notes: Used by the Python MCP server implementation. Standalone Windows release bundles (`fiji-mcp-server.exe`) redistribute CPython, its bundled native libraries, and locked Python packages; exact versions and license texts are shipped alongside the executable in `PYTHON_BUNDLE_LICENSES.md` and `requirements-lock.txt`.
