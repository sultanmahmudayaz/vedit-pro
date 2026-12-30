# AI configuration

A ChatGPT, Claude or Gemini **app subscription does not include API use**. The API is billed separately by each company; set a spending limit there.

| Provider | Where to create a key |
|---|---|
| Claude | platform.claude.com → API keys |
| OpenAI | platform.openai.com → API keys |
| Gemini | aistudio.google.com → Get API key |

1. Create a key and copy it.
2. In the app open **More → AI Providers**, choose the provider, paste the key and tap **Save and test**. The app loads your account's model list; nothing is billed for this test.
3. Under **Model, cost and address** choose a model from **your account's models**. Do this for OpenAI and Gemini in particular, because their default names may change.
4. Choose which AI answers at the top of the page. **Automatic fallback** is off at first; when on, a failed request is also sent to the other providers you set up.

Default for Claude is Claude Opus 5.6. Anthropic keeps data for 30 days for that model; an account with zero data retention must choose another. The app also turns on Anthropic's server-side fallback, so a request the model declines can be answered by another Claude model.

Costs are estimates. Prices of common Claude models are built in; for other models enter the provider's current prices.

| Message | Meaning |
|---|---|
| Key not accepted | Copy the key again, without spaces |
| Rate limit | Wait, or add credit in the provider's console |
| Model not found | Choose a model from the list |

## Direct key: how safe is it?

The key is encrypted with a key held in the Android Keystore, is excluded from backups and is never shown again or logged. It is still a real key on a phone: someone who controls an unlocked or compromised phone could use it. For personal use this is reasonable if you

- create a separate key for this app,
- set a low monthly limit, and
- delete the key in the provider's console if the phone is lost.

Do not give anyone an APK or backup containing your key. No key is built into this APK.

## Proxy: the key stays on your server

`backend/` is a small FastAPI server that holds the real keys and gives the phone only a replaceable token.

```bash
cd backend
python -c "import secrets; print(secrets.token_urlsafe(32))"   # the app token
docker build -t sultan-proxy .
docker run -p 8080:8080 -e APP_TOKENS=<token> -e ANTHROPIC_API_KEY=<key> sultan-proxy
```

Add `OPENAI_API_KEY` or `GEMINI_API_KEY` as needed, and `REQUESTS_PER_MINUTE` to change the limit of 60. Put it behind HTTPS (the app refuses plain http). In the app set **Server address** to `https://your-server/claude`, `/openai` or `/gemini`, turn on **This address is my backend proxy**, save, then enter the app token.

Requests and replies are not logged or stored by the proxy.

## Offline models

1. **More → AI Models**, choose a model and tap **Download** (Wi-Fi recommended). The file's checksum is verified.
2. Tap **Use Local AI**.

| Model | Download | Results in our test |
|---|---|---|
| Gemma 4 E2B Q4_0 | 2.8 GB | Best of the four tested; usable Bangla, Banglish and simple commands |
| Qwen 3.5 0.8B Q8_0 | 0.8 GB | Simple English commands; Bangla often wrong |

**Import** accepts any `.gguf` file that llama.cpp supports. The app warns when a model is too large for the memory that is free. With 8 GB of RAM keep to files under about 3 GB and close other apps. If the phone is slow or short of memory, choose a smaller context size.

Offline models are much weaker than the cloud ones: use them for short questions and single steps, not for long tasks across apps. They cannot read pictures.
