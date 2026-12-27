# Skydive for Android

An Android app recreating the **ChatGPT Skydive** real-time voice/text computer-use experience—complete with a draggable floating overlay HUD, animated AI mouse cursor, Teach/Guide screen annotations, mid-task steering, safety confirmations, and BYOK multimodal AI support.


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

## ChatGPT Skydive Research Summary (Dec 2026)

OpenAI launched **Skydive** in the ChatGPT desktop app on **December 14, 2026** (macOS 26+) and **December 18, 2026** (Windows 10/11). Key traits studied and brought to Android:

| ChatGPT Skydive Feature | Android Implementation |
|---|---|
| Top-center draggable floating pill HUD | `FloatingHudView` with live waveform, drag handle, minimize-to-orb, Stop & Clear controls |
| Live animated voice waveform + Voice↔Typing toggle | `VoiceController` streaming RMS amplitude & partial transcripts + dynamic `FLAG_NOT_FOCUSABLE` text input |
| Dedicated AI mouse cursor at adjustable speed | `SkydiveCursorView` hardware-accelerated pointer with arc motion, ribbon trail, click ripples, swipe traces, state badges & `Deliberate` / `Balanced` / `Fast` speeds |
| On-screen Guide annotations (circles, arrows, notes with upper-left `✕`) | `AnnotationOverlayView` (100% click-through canvas) + individual dismissible note chips |
| Customizable reply background & text colors (accessibility) | Settings customizer with live preview bubble + Obsidian / High Contrast Yellow / Light / Ocean themes |
| Instant user takeover & mid-task steering | `SkydiveAccessibilityService` detects human taps/scrolls outside agent gestures and pauses with a `Resume` bar; new prompts cancel & steer immediately |
| Pause before sensitive actions (send/delete/pay) | `SafetyGuard` + amber countdown confirmation bar (`Approve` / `Cancel`) |
| Ephemeral screen/audio privacy | Frames & audio stay strictly in memory—never saved to disk |
| `Settings → Integrations → Skydive` | Speed, cursor size, mode (`Act` / `Guide` / `Smart`), custom instructions, BYOK model, memory reset |
| Quick launch from any app | Android **Quick Settings Tile** (`SkydiveTileService`) + foreground notification actions |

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
- **Act: Bar Chart** — mirrors OpenAI's slide demo (*"Turn this into a bar chart and put legend below"*).
- **Safety: Send Demo** — triggers the amber review countdown before tapping `Send`.

## Build & Install

```bash
cd /home/antigravity/SkydiveAndroid
gradle assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Requires **Android 8.0+ (API 26+)**; tested compiling against **API 35**.
