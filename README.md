# Skynomad for Android

A voice assistant that uses your phone for you. Say what you want, and Skynomad opens apps, searches, taps, types and scrolls with an on-screen cursor. It asks before sensitive steps such as sending a message, and you can stop or correct it at any time. Bring your own AI key for longer tasks.

**Download:** get the APK from the [Releases page](https://github.com/mathishagammanpila91-eng/skynomad-android/releases/latest). Updates from there install over your current version and keep your settings (1.3.0 or later).

## New in 1.3.1

- **Pauses no longer cut you off**: phrases split by a pause are joined into one command. It waits longest when the sentence is clearly unfinished ("... a video called").
- **Better YouTube searches**: "go into YouTube and search a video from Rihanna called Umbrella" searches for "Umbrella Rihanna".

## New in 1.3

- **Voice stays on** during tasks and recovers from network or microphone errors. Say "stop", "continue", or "actually, ..." at any time. Listening waits while music or video is playing: tap the waveform to talk.
- **Long commands**: anything not fully understood locally goes to the AI (API key needed), up to 40 checked steps with retries.
- **WhatsApp**: "Go to WhatsApp, open Kasun's chat and send hi". It asks which contact if unsure, and asks yes/no before sending.
- **YouTube**: "Play Shape of You on YouTube", "Go to YouTube and search for ...".
- **Brightness and volume**: "Reduce brightness", "Set ringtone volume to 50%". Brightness needs the *Modify system settings* permission.
- **Signing**: releases use one permanent key. Keep the `.jks` file and its password backed up: without them no update can be installed over an existing copy.

## Features

- Draggable floating bar with a live voice waveform, typing mode, and minimise-to-orb
- Animated AI cursor with adjustable speed and size
- Guide mode: circles, arrows and dismissible notes that show you where to tap
- Pauses as soon as you touch the screen, with a Resume button
- Asks for approval before sending, deleting or paying
- Never saves screen images or audio to disk. Your phone's speech service handles voice, and if you add an AI key, screen content is sent to the provider you choose
- Quick Settings tile to start it from any app
- Customisable reply colours, including high contrast

## Intelligence Modes

1. **Zero-Latency Local Router (`FastLocalRouter`)** — works instantly with **no API key**:
   - Open installed apps (`Open Chrome`, `Open Settings`, `Open YouTube`)
   - Navigate globally (`Back`, `Home`, `Recents`, `Notifications`, `Quick Settings`)
   - Scroll & swipe (`Scroll down`, `Scroll up`, `Swipe left/right`)
   - Tap or Guide/Circle any visible UI element via Accessibility tree (`Where is Dark mode?`, `Tap Send`)
   - Clear overlays (`Clear annotations`)
   - Built-in demos (`Demo cursor tour`)
2. **BYOK Multimodal Vision/Action Agent (`VisionAgentClient`)** — configure in **Settings**:
   - **OpenAI** (`gpt-4.1-mini` or any vision model)
   - **Google Gemini** (OpenAI-compatible endpoint, e.g. `gemini-2.5-flash`)
   - **OpenRouter / Custom** OpenAI-compatible endpoints
   - **Local Ollama** (`llama3.2-vision`, etc.)
   - Sends compact Set-of-Marks accessibility tree + optional ephemeral JPEG screen capture (`AccessibilityService.takeScreenshot()` on Android 11+ or `MediaProjection`).

## Built-in Interactive Playground

Open the **Playground** tab to immediately experience the real overlay and mouse cursor with no API key:
- **Guide: Dark Mode** — draws a pulsing circle + curved arrow pointing to the Dark Mode toggle with a dismissible `✕` note.
- **Act: Flip Switch** — glides the AI cursor onto the exact toggle coordinates and flips it.
- **Act: Bar Chart** — turns a table on a sample slide into a bar chart.
- **Safety: Send Demo** — triggers the amber review countdown before tapping `Send`.

## Build & Install

```bash
gradle assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Requires **Android 8.0+ (API 26+)**; tested compiling against **API 35**.

## Licence

[MIT](LICENSE) © 2026 Mathisha Gammanpila

Skynomad is an independent project. It is not affiliated with or endorsed by OpenAI, Google, WhatsApp or any other company mentioned here.
