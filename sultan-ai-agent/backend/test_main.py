import httpx
import pytest
from fastapi.testclient import TestClient

from main import create_app

TOKEN = "t" * 40
AUTH = {"Authorization": f"Bearer {TOKEN}"}


@pytest.fixture
def proxy(monkeypatch):
    monkeypatch.setenv("APP_TOKENS", f"{'o' * 40},{TOKEN}")
    monkeypatch.setenv("REQUESTS_PER_MINUTE", "5")
    for name in ("ANTHROPIC_API_KEY", "OPENAI_API_KEY", "GEMINI_API_KEY"):
        monkeypatch.setenv(name, f"real-{name}")
    seen = []

    def upstream(request: httpx.Request):
        seen.append(request)
        return httpx.Response(200, headers={"content-type": "text/event-stream", "set-cookie": "a=b"}, content=b"data: {}\n\n")

    with TestClient(create_app(httpx.MockTransport(upstream))) as client:
        client.seen = seen
        yield client


@pytest.mark.parametrize("path,host,header", [
    ("claude/v1/messages", "api.anthropic.com", ("x-api-key", "real-ANTHROPIC_API_KEY")),
    ("openai/v1/responses", "api.openai.com", ("authorization", "Bearer real-OPENAI_API_KEY")),
    ("gemini/v1beta/models/gemini-flash-latest:streamGenerateContent?alt=sse", "generativelanguage.googleapis.com", ("x-goog-api-key", "real-GEMINI_API_KEY")),
])
def test_replaces_app_token_with_real_key(proxy, path, host, header):
    r = proxy.post(f"/{path}", headers=AUTH | {"anthropic-version": "v", "cookie": "secret=1"}, json={"a": 1})
    assert r.status_code == 200 and r.content == b"data: {}\n\n" and "set-cookie" not in r.headers
    sent = proxy.seen[0]
    assert sent.url.host == host and sent.headers[header[0]] == header[1] and sent.content == b'{"a":1}'
    assert TOKEN not in str(sent.headers.raw) and "cookie" not in sent.headers and sent.headers["anthropic-version"] == "v"


@pytest.mark.parametrize("headers", [{}, {"Authorization": "Bearer wrong"}, {"Authorization": ""}, {"Authorization": "Bearer é".encode()}])
def test_rejects_unknown_tokens(proxy, headers):
    assert proxy.get("/claude/v1/models", headers=headers).status_code == 401
    assert not proxy.seen


@pytest.mark.parametrize("method,path", [
    ("GET", "claude/v1/files"), ("POST", "openai/v1/files"), ("POST", "gemini/v1beta/models/../files:streamGenerateContent"),
    ("POST", "gemini/v1beta/models/a%2Fb:streamGenerateContent"), ("GET", "other/v1/models"), ("POST", "gemini/v1beta/models/x:deleteModel"),
])
def test_forwards_only_known_calls(proxy, method, path):
    assert proxy.request(method, f"/{path}", headers=AUTH).status_code == 404
    assert not proxy.seen


def test_limits_requests_and_size(proxy, monkeypatch):
    monkeypatch.setattr("main.MAX_BODY", 10)
    assert proxy.post("/claude/v1/messages", headers=AUTH, content=b"x" * 11).status_code == 413
    codes = [proxy.get("/claude/v1/models", headers=AUTH).status_code for _ in range(6)]
    assert codes == [200] * 4 + [429] * 2


def test_refuses_weak_configuration(monkeypatch):
    monkeypatch.setenv("APP_TOKENS", "short")
    with pytest.raises(RuntimeError):
        create_app()
