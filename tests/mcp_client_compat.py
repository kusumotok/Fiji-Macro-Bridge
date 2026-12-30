"""Keep regression tests runnable with either MCP wire client."""
from contextlib import asynccontextmanager

try:
    from mcp import Client
except ImportError:
    Client = None
    from mcp import ClientSession
    from mcp.client.stdio import stdio_client


@asynccontextmanager
async def connect(params):
    if Client is not None:
        # The v2 high-level client negotiates the modern protocol where supported.
        async with Client(params) as client:
            yield client
    else:
        async with stdio_client(params) as streams, ClientSession(*streams) as client:
            await client.initialize()
            yield client


def is_error(response):
    return response.is_error if hasattr(response, "is_error") else response.isError


def mime_type(content):
    return content.mime_type if hasattr(content, "mime_type") else content.mimeType


async def tool_list(client):
    result = await client.list_tools()
    return result if isinstance(result, list) else result.tools
