"""Seismo capture for pytest (F10, D42).

Loaded by ``seismo run`` with ``pytest -p seismo_pytest`` and active only when SEISMO_CAPTURE_DIR is set. It records,
in the same ``seismo.observation/v1`` records as the Java capture:

- every HTTP exchange that a test makes through Starlette/FastAPI's ``TestClient`` or httpx's ``ASGITransport``
  (the app is wrapped in a recording ASGI layer; the project's code and tests are not changed);
- the app's routes (``http.mappings``), once per app object;
- the outcome of every test (``test.outcome``).

No network, no dependency beyond the standard library and pytest. Values of credential headers and of
secret-looking parameter names are written as ``<redacted>`` and never reach disk.
"""

import hashlib
import json
import os
import re
import threading
from urllib.parse import parse_qsl

SCHEMA = "seismo.observation/v1"
REDACTED = "<redacted>"
REDACTED_HEADERS = {"authorization", "proxy-authorization", "cookie", "set-cookie"}
SECRET_PARAM = re.compile(r"(?i).*(pass|secret|token|apikey|api_key|credential|otp).*")

_lock = threading.Lock()
_state = {
    "dir": None,
    "file": None,
    "seq": 0,
    "test": None,
    "calls": {},
    "mapped": set(),
    "parallel": False,
    "max_body": 65536,
    "outcomes": {},
}


# ---------------------------------------------------------------- writing


def _write(kind, test_id, key, value):
    if _state["dir"] is None:
        return
    with _lock:
        _state["seq"] += 1
        record = {"schema": SCHEMA, "kind": kind, "seq": _state["seq"], "testId": test_id, "key": key,
                  "value": value}
        line = json.dumps(record, ensure_ascii=False, separators=(",", ":"))
        if _state["file"] is None:
            os.makedirs(_state["dir"], exist_ok=True)
            path = os.path.join(_state["dir"], "observations-py-%d.jsonl" % os.getpid())
            _state["file"] = open(path, "a", encoding="utf-8", newline="\n")
        _state["file"].write(line + "\n")
        _state["file"].flush()


def _sha256(data):
    return hashlib.sha256(data).hexdigest()


def _body(data, content_type):
    b = {"contentType": content_type, "size": len(data), "sha256": _sha256(data)}
    is_json = content_type is not None and "json" in content_type.lower()
    b["json"] = is_json
    if is_json and data:
        if len(data) <= _state["max_body"]:
            b["text"] = data.decode("utf-8", errors="replace")
        else:
            b["truncated"] = True
            b["preview"] = data[:512].decode("utf-8", errors="replace")
    return b


def _headers(raw):
    out = {}
    for name, value in raw or []:
        n = name.decode("latin-1") if isinstance(name, (bytes, bytearray)) else str(name)
        v = value.decode("latin-1") if isinstance(value, (bytes, bytearray)) else str(value)
        out.setdefault(n, []).append(REDACTED if n.lower() in REDACTED_HEADERS else v)
    return out


def _params(query, body, content_type):
    pairs = parse_qsl(query, keep_blank_values=True) if query else []
    if body and content_type and "application/x-www-form-urlencoded" in content_type.lower():
        pairs += parse_qsl(body.decode("utf-8", errors="replace"), keep_blank_values=True)
    out = {}
    for k, v in pairs:
        out.setdefault(k, []).append(REDACTED if SECRET_PARAM.match(k) else v)
    return out


# ---------------------------------------------------------------- routes


def _route_entries(routes, prefix, out):
    for route in routes or []:
        sub = getattr(route, "routes", None)
        path = getattr(route, "path_format", None) or getattr(route, "path", None)
        methods = getattr(route, "methods", None)
        if methods:
            methods = set(methods)
            if "GET" in methods:
                methods.discard("HEAD")  # Starlette adds HEAD to every GET route
            endpoint = getattr(route, "endpoint", None)
            handler = None
            if endpoint is not None:
                handler = "%s#%s" % (getattr(endpoint, "__module__", "?"),
                                     getattr(endpoint, "__qualname__", getattr(endpoint, "__name__", "?")))
            out.append((sorted(methods), prefix + (path or ""), handler))
        elif sub is not None and path is not None:  # Mount, Host-less sub-application or router
            _route_entries(sub, prefix + path, out)


def _framework():
    try:
        from importlib.metadata import version
    except ImportError:  # pragma: no cover
        return None
    for dist in ("fastapi", "starlette"):
        try:
            return "%s %s" % (dist, version(dist))
        except Exception:
            continue
    return None


def _mappings(app):
    """One http.mappings record per app object (like one per Spring context)."""
    inner = app
    for _ in range(10):  # unwrap middleware stacks that keep the routed app in .app
        if getattr(inner, "routes", None) is not None:
            break
        inner = getattr(inner, "app", None)
        if inner is None:
            return
    if id(inner) in _state["mapped"]:
        return
    _state["mapped"].add(id(inner))
    entries = []
    _route_entries(getattr(inner, "routes", None), "", entries)
    skip = set()
    for attr in ("openapi_url", "docs_url", "redoc_url", "swagger_ui_oauth2_redirect_url"):
        v = getattr(inner, attr, None)
        if isinstance(v, str):
            skip.add(v)  # FastAPI's own documentation routes, like Spring's /error
    endpoints = []
    mappings = []
    for methods, path, handler in entries:
        if path in skip:
            continue
        for m in methods:
            endpoints.append("%s %s" % (m, path))
        mappings.append({"mapping": "asgi", "methods": methods, "patterns": [path], "handler": handler})
    _write("http.mappings", None, "http.mappings", {
        "springVersion": None,
        "bootVersion": None,
        "framework": _framework(),
        "endpoints": sorted(set(endpoints)),
        "mappings": mappings,
    })


def _pattern(scope, app):
    """The matched route's path template: FastAPI puts the route in the scope; plain Starlette is matched again."""
    route = scope.get("route")
    path = getattr(route, "path_format", None) or getattr(route, "path", None)
    if path is not None:
        return (scope.get("root_path") or "") + path
    try:
        from starlette.routing import Match
    except Exception:
        return None
    inner = app
    for _ in range(10):
        if getattr(inner, "routes", None) is not None:
            break
        inner = getattr(inner, "app", None)
        if inner is None:
            return None
    probe = dict(scope)
    probe["root_path"] = ""
    return _match(getattr(inner, "routes", None), probe, "", Match)


def _match(routes, scope, prefix, Match):
    for route in routes or []:
        try:
            match, child = route.matches(scope)
        except Exception:
            continue
        if match != Match.FULL:
            continue
        path = getattr(route, "path_format", None) or getattr(route, "path", "")
        sub = getattr(route, "routes", None)
        if sub is not None and not getattr(route, "methods", None):
            inner = dict(scope)
            inner.update(child)
            found = _match(sub, inner, prefix + path, Match)
            if found is not None:
                return found
            continue
        return prefix + path
    return None


# ---------------------------------------------------------------- ASGI layer


class SeismoASGI:
    """Wraps an ASGI app; records each HTTP exchange and passes everything else through unchanged."""

    def __init__(self, app):
        self.__dict__["_seismo_app"] = app

    def __getattr__(self, name):  # app.state, app.dependency_overrides, ... stay reachable through the client
        return getattr(self.__dict__["_seismo_app"], name)

    def __setattr__(self, name, value):
        setattr(self.__dict__["_seismo_app"], name, value)

    async def __call__(self, scope, receive, send):
        app = self.__dict__["_seismo_app"]
        if scope.get("type") != "http" or _state["dir"] is None:
            return await app(scope, receive, send)
        try:
            _mappings(app)
        except Exception:
            pass  # never break the test because of the capture
        chunks = []
        response = {"status": None, "headers": [], "body": []}

        async def rcv():
            message = await receive()
            if message.get("type") == "http.request":
                chunks.append(message.get("body", b"") or b"")
            return message

        async def snd(message):
            if message.get("type") == "http.response.start":
                response["status"] = message.get("status")
                response["headers"] = list(message.get("headers") or [])
            elif message.get("type") == "http.response.body":
                response["body"].append(message.get("body", b"") or b"")
            await send(message)

        failure = None
        try:
            await app(scope, rcv, snd)
        except BaseException as e:  # recorded, then raised as before
            failure = e
            raise
        finally:
            try:
                _record(scope, app, b"".join(chunks), response, failure)
            except Exception:
                pass


def _record(scope, app, req_body, response, failure):
    test_id = _state["test"]
    method = scope.get("method", "GET")
    pattern = _pattern(scope, app)
    path = (scope.get("root_path") or "") + scope.get("path", "")
    endpoint = "%s %s" % (method, pattern if pattern is not None else "UNMATCHED " + path)
    key = None
    if test_id is not None:
        k = (test_id, endpoint)
        n = _state["calls"].get(k, 0)
        _state["calls"][k] = n + 1
        key = "%s | %s | %d" % (test_id, endpoint, n)
    req_headers = _headers(scope.get("headers"))
    req_type = next((v[0] for n, v in req_headers.items() if n.lower() == "content-type"), None)
    res_headers = _headers(response["headers"])
    res_type = next((v[0] for n, v in res_headers.items() if n.lower() == "content-type"), None)
    query = scope.get("query_string", b"")
    query = query.decode("latin-1") if isinstance(query, (bytes, bytearray)) else str(query or "")
    value = {
        "method": method,
        "pathPattern": pattern,
        "endpoint": endpoint,
        "dispatch": "REQUEST",
        "uri": path,
        "query": query or None,
        "transport": "asgi",
        "attribution": "TEST" if test_id is not None else "NONE",
        "capture": "pytest",
        "parallelConfigured": _state["parallel"],
        "status": response["status"] if response["status"] is not None else 500,
        "exception": None if failure is None else "%s.%s" % (type(failure).__module__, type(failure).__qualname__),
        "requestHeaders": req_headers,
        "requestBody": _body(req_body, req_type),
    }
    params = _params(query, req_body, req_type)
    if params:
        value["requestParams"] = params
    value["responseHeaders"] = res_headers
    value["responseBody"] = _body(b"".join(response["body"]), res_type)
    _write("http.exchange", test_id, key, value)


def _wrap(cls, arg="app"):
    """Wrap the app passed to cls.__init__ (positionally first, or as a keyword)."""
    original = cls.__init__
    if getattr(original, "_seismo", False):
        return

    def init(self, *args, **kwargs):
        if args and not isinstance(args[0], SeismoASGI):
            args = (SeismoASGI(args[0]),) + tuple(args[1:])
        elif arg in kwargs and not isinstance(kwargs[arg], SeismoASGI):
            kwargs[arg] = SeismoASGI(kwargs[arg])
        original(self, *args, **kwargs)

    init._seismo = True
    cls.__init__ = init


def _install():
    try:
        from starlette.testclient import TestClient
        _wrap(TestClient)
    except Exception:
        pass
    try:
        from httpx import ASGITransport
        _wrap(ASGITransport)
    except Exception:
        pass


# ---------------------------------------------------------------- pytest hooks


def pytest_configure(config):
    d = os.environ.get("SEISMO_CAPTURE_DIR")
    if not d:
        return
    _state["dir"] = d
    try:
        _state["max_body"] = int(os.environ.get("SEISMO_CAPTURE_MAX_BODY_BYTES", "65536"))
    except ValueError:
        pass
    workers = getattr(config.option, "numprocesses", None)
    _state["parallel"] = bool(workers) or bool(os.environ.get("PYTEST_XDIST_WORKER"))
    _install()


def _test_name(nodeid):
    return nodeid.split("::")[-1]


def pytest_runtest_logstart(nodeid, location):
    _state["test"] = nodeid


def pytest_runtest_logreport(report):
    if _state["dir"] is None:
        return
    o = _state["outcomes"].setdefault(report.nodeid, {"status": "SUCCESSFUL", "throwable": None})
    if report.failed:
        o["status"] = "FAILED"
        if o["throwable"] is None:
            crash = getattr(getattr(report, "longrepr", None), "reprcrash", None)
            o["throwable"] = getattr(crash, "message", None) and str(crash.message).split("\n")[0][:200]
    elif report.skipped and o["status"] != "FAILED":
        o["status"] = "ABORTED"


def pytest_runtest_logfinish(nodeid, location):
    if _state["dir"] is not None:
        o = _state["outcomes"].pop(nodeid, {"status": "SUCCESSFUL", "throwable": None})
        name = _test_name(nodeid)
        _write("test.outcome", nodeid, nodeid, {
            "status": o["status"],
            "displayName": name,
            "legacyName": name,
            "throwable": o["throwable"],
            "parallelConfigured": _state["parallel"],
            "container": False,
        })
    _state["test"] = None


def pytest_unconfigure(config):
    with _lock:
        if _state["file"] is not None:
            _state["file"].close()
            _state["file"] = None
