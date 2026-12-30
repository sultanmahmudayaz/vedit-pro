"""Small authenticating proxy: the phone holds an app token, the server holds the real API keys.

Only the calls the app makes are forwarded; request and response bodies are never logged or stored.
"""
import hmac
import os
import time
from collections import defaultdict, deque
from contextlib import asynccontextmanager

import httpx
from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import StreamingResponse

MAX_BODY = 20 * 1024 * 1024
PROVIDERS = {
    "claude": ("https://api.anthropic.com", "ANTHROPIC_API_KEY", lambda k: {"x-api-key": k}),
    "openai": ("https://api.openai.com", "OPENAI_API_KEY", lambda k: {"authorization": f"Bearer {k}"}),
    "gemini": ("https://generativelanguage.googleapis.com", "GEMINI_API_KEY", lambda k: {"x-goog-api-key": k}),
}
FORWARD = {"content-type", "accept", "anthropic-version", "anthropic-beta"}
RETURN = {"content-type", "retry-after", "request-id", "x-request-id"}


def allowed(provider: str, method: str, path: str) -> bool:
    if provider == "claude":
        return (method, path) in {("GET", "v1/models"), ("POST", "v1/messages")}
    if provider == "openai":
        return (method, path) in {("GET", "v1/models"), ("POST", "v1/responses")}
    if method == "GET":
        return path == "v1beta/models"
    prefix, suffix = "v1beta/models/", ":streamGenerateContent"
    model = path[len(prefix):-len(suffix)]
    return path.startswith(prefix) and path.endswith(suffix) and model.replace("-", "").replace(".", "").isalnum()


def create_app(transport: httpx.AsyncBaseTransport | None = None) -> FastAPI:
    # Several tokens, separated by commas, make it possible to replace one without downtime.
    tokens = [t.strip().encode() for t in os.environ.get("APP_TOKENS", "").split(",") if t.strip()]
    if not tokens or any(len(t) < 32 for t in tokens):
        raise RuntimeError("Set APP_TOKENS to one or more random tokens of at least 32 characters")
    per_minute = int(os.environ.get("REQUESTS_PER_MINUTE", "60"))
    recent: dict[bytes, deque] = defaultdict(deque)

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        async with httpx.AsyncClient(transport=transport, timeout=httpx.Timeout(600, connect=15), follow_redirects=False) as client:
            app.state.client = client
            yield

    app = FastAPI(lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)

    def authenticate(request: Request) -> None:
        given = request.headers.get("authorization", "").removeprefix("Bearer ").encode()
        token = next((t for t in tokens if hmac.compare_digest(t, given)), None)
        if token is None:
            raise HTTPException(401, "Invalid app token")
        calls, now = recent[token], time.monotonic()
        while calls and now - calls[0] > 60:
            calls.popleft()
        if len(calls) >= per_minute:
            raise HTTPException(429, "Too many requests", {"retry-after": str(int(60 - (now - calls[0])) + 1)})
        calls.append(now)

    @app.get("/health")
    async def health():
        return {"ok": True}

    @app.api_route("/{provider}/{path:path}", methods=["GET", "POST"])
    async def forward(provider: str, path: str, request: Request):
        authenticate(request)
        if provider not in PROVIDERS or not allowed(provider, request.method, path):
            raise HTTPException(404, "Not available through this proxy")
        base, variable, auth = PROVIDERS[provider]
        key = os.environ.get(variable)
        if not key:
            raise HTTPException(503, f"{variable} is not set on the server")
        body = bytearray()
        async for chunk in request.stream():
            body += chunk
            if len(body) > MAX_BODY:
                raise HTTPException(413, "Request too large")
        headers = {k: v for k, v in request.headers.items() if k in FORWARD} | auth(key)
        client: httpx.AsyncClient = request.app.state.client
        query = {k: v for k, v in request.query_params.items() if k in {"limit", "pageSize", "alt"}}
        try:
            upstream = await client.send(
                client.build_request(request.method, f"{base}/{path}", params=query, headers=headers, content=bytes(body) or None), stream=True)
        except httpx.HTTPError as e:
            raise HTTPException(502, "The AI provider cannot be reached") from e

        async def relay():
            try:
                async for chunk in upstream.aiter_bytes():
                    yield chunk
            finally:  # also when the phone disconnects, which stops the provider's generation
                await upstream.aclose()

        return StreamingResponse(relay(), upstream.status_code, {k: v for k, v in upstream.headers.items() if k in RETURN})

    return app
