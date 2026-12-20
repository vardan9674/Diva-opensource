# Dive

A Skydive-style agent for Android. You talk (or type), and it reads your screen and taps, types, scrolls and plans for you. It uses your own Claude or Gemini API key and runs entirely on the phone. It's sideloaded and meant for personal use.

## Get the APK

**Option A: GitHub (no Android Studio needed)**
1. Create a private repo and push this folder.
2. The **Actions** tab builds it automatically. Open the latest run and download **Dive-apk**.

**Option B: Android Studio on your Mac**
Open the folder, wait for the Gradle sync, then go to **Build → Build APK(s)**.

## Install on the phone
1. Copy `app-debug.apk` to the phone and install it. Allow installs from your file manager when asked.
2. Open **Dive** and tap **Open App info**. Then tap **⋮ → Allow restricted settings**. Android blocks accessibility for sideloaded apps until you do this.
3. Tap **Open Accessibility settings** and go to **Installed apps → Dive → On**.
4. Tap **Grant microphone + calendar**.
5. Paste your API key(s), pick a provider, then tap **Save**.

A floating bar appears: 🎤 listen · ⌨ type · ■ stop · – collapse. You can drag the status text to move the bar.
Turning on the accessibility shortcut (the floating button or the side-key shortcut) also toggles listening.

## Try
- "Plan a drive from Denver to Dallas tomorrow. When should I leave to avoid traffic? Remind me 30 minutes before."
- "Open Spotify and play lo-fi beats"
- "Turn on dark mode"
- "Text Vaish on WhatsApp that I'm 10 minutes away" (it asks before tapping Send)
- Say "stop" at any time. You can also add instructions while it works ("actually make it the fastest route").

## Why it's fast
- **The screen is read as text.** It uses the accessibility tree instead of screenshots, and only sends a screenshot when the screen has no readable text (maps, images).
- **Every action returns the new screen.** That saves a model round-trip per step.
- **Simple commands skip the AI.** Commands like "open X", "go back", "scroll down", "set alarm for 7 am" and "timer 5 minutes" run instantly with no API call.
- **Direct intents for common jobs.** Maps directions, alarms, timers and calendar reminders each take one call instead of 10 taps.
- **Small requests.** Old screens are dropped from the context, Claude prompt caching covers the tools and system prompt, and Gemini runs with low thinking.
- **Stop cancels immediately.** Pressing Stop also aborts the in-flight HTTP request.

## Safety
- **Protected apps:** banking, trading (Robinhood), payments and password managers are off-limits, and Dive stops the moment one comes to the front. You can edit the keyword list in the app.
- **Asks first:** before any tap on a send, pay, buy, delete, post, book or confirm button, you answer Allow or Deny, or say "yes"/"no".
- It never types passwords, card numbers or one-time codes.
- **Privacy:** screen text and screenshots go to the provider you pick, but only while a task runs.

## Files
| File | What it does |
|---|---|
| `AgentService.kt` | Accessibility service: gestures, taps, typing, screenshots |
| `ScreenReader.kt` | Turns the UI tree into a numbered element list |
| `Agent.kt` | The command → model → tools loop, confirmations, pruning |
| `Llm.kt` | Claude and Gemini clients (tool calling) |
| `Tools.kt` | Tool schemas and the system prompt |
| `FastPath.kt` | No-AI instant commands |
| `Actions.kt` | App launch, Maps, alarms, timers, calendar |
| `Voice.kt` | Continuous speech-to-text and text-to-speech |
| `Overlay.kt` | Floating bar |
| `Safety.kt` | Protected apps and risky-tap rules |

## Next upgrades
- Gemini Live (streaming audio) for true talk-over voice
- A wake word
- Per-app skills, such as saved recipes for WhatsApp or Uber
