# Dristi

**An assistant that doesn't just answer — it acts.**
**Unleash the full power of Sarvam's indigenous models — on your phone.**

Dristi is a bring-your-own-key (BYOK) Android assistant built on Sarvam AI.
You give it a key. It gives you a phone that listens.

> **Status: early preview.** The APK in this repo is a test build. Live voice chat is coming.

## What is Dristi?

- **Bring your own key.** Your Sarvam API key lives on your phone, in your settings.
- **It acts, not just answers.** The model can call a tool layer on your device: alarms, timers,
  notifications, volume, Do Not Disturb, contacts, call log, SMS, system settings.
- **You decide what it may do.** Fine-grained permissions, and nothing runs without your consent.
- **A thinking assistant.** You can watch it reason, and see every tool call it makes.

## What's coming

- [ ] **Live chat** — talk to it, it talks back *(next)*
- [ ] **Lively** — camera and mic
- [ ] **Scheduled tasks** — runs on its own
- [ ] **Offline tasks** — no network needed
- [ ] **Documents** — read, extract, answer
- [ ] **Isolated shell container** — maybe

We'll leave the rest as a surprise.

## Screenshots

| Permissions | Chat with tools |
|---|---|
| ![Permissions](docs/screenshots/permissions.png) | ![Chat with tools](docs/screenshots/chat-tools.png) |

| Reasoning + answer | The tool list |
|---|---|
| ![Reasoning](docs/screenshots/chat-thought.png) | ![Tool list](docs/screenshots/chat-tool-list.png) |

## Try the test APK

The current test build is at [`android/buildcache/app-debug.apk`](android/buildcache/app-debug.apk).

1. Download the APK to an Android phone (Android 10 or newer).
2. Install it (allow "install unknown apps" for your browser / file manager).
3. Open Dristi → **Settings → Profile → API key** and paste your Sarvam API key.
4. Open **Permissions** and switch on the tool permissions you want the assistant to use.
   Turn on the matching Android permission when prompted.
5. Start chatting.

Notes:

- It is a debug build. Expect rough edges.
- The key is stored on the device only. `allowBackup=false`. It is sent to Sarvam only, in the request header.
- Tools only run when their tool permission is on.

## How it's built

- Kotlin + Jetpack Compose (Material 3), single `:app` module
- Room (chat history, documents, notes, scheduled tasks) · DataStore (settings, tool permissions) · Ktor / OkHttp
- No backend. Your key talks to Sarvam directly.

## Sarvam AI Products Used

- **Sarvam 105B** — chat & Lively reasoning/tool-calling
- **Token Factory** (`gemma4`, `glm5.3-flash`) — Lively Vision (camera, screen, photo)
- **Saaras** (`saaras:v4`) — realtime streaming STT & chat dictation
- **Bulbul** (`bulbul:v4-flash`, `bulbul:v3`) — streaming multilingual TTS
- **Document AI** — parse, extract, classify, split, and **translate** (6-step async pipeline)
- **Prism** (`sarvam-prism`, `/v2/systemone`) — fast intent router (filters tool schemas per turn; defaults ON)
- **Dictate** (`/v2/dictate`) — 4th dictation engine in chat mic picker & Notes
- **Mayura / Sarvam-Translate** (`mayura:v1`, `sarvam-translate:v1`) — chat message translate, Lively Roman transliteration, Notes & document translation, `translate_text` tool
- **Content Studio** — audio/video dubbing (`editor_flow: false`), `ACTION_SEND` media share routing, `dub_media` tool, and Instant Voice Cloning (*"My voice"*)
- **Voice Agents** (`apps.sarvam.ai`, `X-API-Key`) — outbound `"Call me"` tasks (`TaskType.CALL`) & `call_me` tool *(requires user telephony & deployed agent config in Settings)*
- **Cowork / Managed Agents** (`chat.sarvamclaw.sarvam.ai`, `Authorization: Bearer` + `X-Panja-Origin: managed_agents`) — deep research tasks (`TaskType.WORK`) & `deep_research` tool *(saves findings to Notes; requires Managed Agent ID in Settings)*

## Privacy

- No account, no server of ours, no analytics.
- Your API key and your chats stay on your device — and go to Sarvam, of course, when you ask it something.
- All new Phase F service tool permissions (`translate.text`, `content.dub`, `voice_agents.call`, `work.research`) live under **Permissions → Services** and default **OFF**. None of the network tools are included in `OfflineToolAllowlist`.
