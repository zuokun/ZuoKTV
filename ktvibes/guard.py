"""Keeps other websites from controlling the server through a visitor's browser.

There is no login: anyone on the home network may use the remote. But a web page opened on a phone or PC there can
also send requests to this server, so two things are checked:
- Origin: a browser names the site a change or a WebSocket comes from, and it must be this server's own page. The
  Android TV app and command-line tools send none.
- Host: a site can point its own domain at this server's address (DNS rebinding) to look like the same site. Phones
  use an IP address or a home-network name; a public domain is accepted only when KTVIBES_REMOTE_URL names it.
"""
import ipaddress
import os
from urllib.parse import urlsplit

from starlette.responses import JSONResponse

HOME_NAMES = (".local", ".localhost", ".lan", ".home", ".home.arpa", ".internal", ".localdomain")  # never public domains
SAFE = ("GET", "HEAD", "OPTIONS")

def address(text: str) -> tuple[str, int | None] | None:
    """(name, port) of "host:port" or a URL, lower-case and with the scheme's usual port left out; None if malformed."""
    try:
        parts = urlsplit(text if "://" in text else f"//{text}")
        name, port = (parts.hostname or "").rstrip("."), parts.port
    except ValueError:
        return None
    return (name, None if port == {"http": 80, "https": 443}.get(parts.scheme) else port) if name else None

def own() -> tuple[str, int | None] | None:
    return address(os.environ.get("KTVIBES_REMOTE_URL", ""))

def host_allowed(host: str) -> bool:
    found = address(host)
    if not found:
        return False
    name = found[0]
    try:
        ipaddress.ip_address(name)
        return True
    except ValueError:
        # A name without a dot is a computer on this network ("localhost", "desktop-pc").
        return "." not in name or name.endswith(HOME_NAMES) or bool(own()) and name == own()[0]

def origin_allowed(origin: str, host: str) -> bool:
    found = address(origin) if "://" in origin else None  # a sandboxed page sends "null"
    if not found:
        return False
    here = address(f"{urlsplit(origin).scheme}://{host}")
    return found in (here, own())

class Guard:
    """ASGI middleware, so it covers the WebSocket as well as every page and API call."""
    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        if scope["type"] not in ("http", "websocket"):
            return await self.app(scope, receive, send)
        headers = {k.lower(): v.decode("latin-1") for k, v in scope["headers"]}
        host, origin = headers.get(b"host", ""), headers.get(b"origin")
        problem = None
        if host and not host_allowed(host):
            problem = f"ZuoKTV doesn't answer to {host}. Use the PC's IP address, or set KTVIBES_REMOTE_URL to this address."
        elif origin is not None and (scope["type"] == "websocket" or scope["method"] not in SAFE) and not origin_allowed(origin, host):
            problem = "This request came from another website, so ZuoKTV refused it."
        if not problem:
            return await self.app(scope, receive, send)
        if scope["type"] == "websocket":
            await receive()  # the connect message; closing before accepting answers 403
            return await send({"type": "websocket.close", "code": 1008, "reason": ""})
        await JSONResponse({"detail": problem}, status_code=403)(scope, receive, send)
