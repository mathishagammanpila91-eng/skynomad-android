<p align="center">
  <img src="docs/banner.svg" alt="Skynomad. Say it. Your phone does it." width="720">
</p>

<p align="center">
  <a href="LICENSE"><img alt="License: Apache 2.0" src="https://img.shields.io/badge/license-Apache%202.0-brightgreen"></a>
  <a href="https://github.com/mathishagammanpila91-eng/skynomad-android/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/mathishagammanpila91-eng/skynomad-android"></a>
  <img alt="Android 8 or later" src="https://img.shields.io/badge/android-8%2B-3ddc84">
  <img alt="Kotlin" src="https://img.shields.io/badge/built%20with-Kotlin-7f52ff">
</p>

# Skynomad for Android

A voice assistant that uses your phone for you. Say what you want, and Skynomad opens apps, searches, taps, types and scrolls with an on-screen cursor. It asks before sensitive steps such as sending a message, and you can stop or correct it at any time. Bring your own AI key for longer tasks.

**Download:** get the APK from the [Releases page](https://github.com/mathishagammanpila91-eng/skynomad-android/releases/latest). Updates from there install over your current version and keep your settings (1.3.0 or later).

Optional, each off until you switch it on in Settings:

- **Faster.** Common commands stay on the phone, repeat "open this app" commands skip the AI, and recordings are trimmed and compressed before upload.
- **Misheard names** are matched to your contacts and checked with you ("Did you mean Radhika?"), then remembered. You can delete any under Saved.
- **Fingerprint before sending.** Your fingerprint or screen lock before a message is sent or a call placed by Skynomad. Unlabelled icon buttons may not be recognised.
- **Teach me once.** Say "watch me work mode", press the buttons, then "done teaching". "Work mode" repeats them. Button presses only: no typing or scrolling.
- **Only respond to my voice.** Ignores other people's voice commands (needs the Whisper download plus a 30 MB voice model). It is not security: a recording of you would pass.

## New in 1.7: safety and control

- **Hearing you**: noise cancelling and speech detection run on the phone (Silero VAD and GTCRN, both MIT-licensed). The bubble shows what it heard. *Teach it how you speak* in Settings remembers your mishearings. Listen with Fish Audio, Groq, Azure or Google Cloud (your own keys; Google needs billing switched on), Whisper on the phone, or Android.
- **A woman's voice** for replies: Fish Audio or HeyGen online, Azure or Google Cloud with your own key, or Piper, built into the app for offline use.
- **English accent**: speech is always heard as English. Azure, Google and Android need an accent, which is British unless you choose American under Settings, Voice. Online, Groq and the phone's Whisper aren't told one, so both work there.
- **Ask about this screen**: tap **?** on the floating bar, or say "ask about this screen", then ask. "How should I reply?" and "what does this mean?" work too. It reads the page in front and answers; it never sends or presses anything. The same rules as for reading a screen apply, so blocked apps and sign-ins stay unread.
- **Keeps listening while it writes**: if you carry on talking while your words are being written out, the rest is added.
- **Words appear as you speak** (English), from a small model inside the app. It is a preview only and can be rough; the command still comes from your chosen engine.
- **Talk over it**: "stop" or "Hey Skynomad" cuts a reply short and opens the microphone. It doesn't approve or stop anything by itself. Echo cancelling varies between phones.
- **Built-in wake word** (off by default): uses less battery than Android's recognizer but misses more often. Either listener now pauses while the phone is face down or in your pocket.
- **Follow-ups**: "send that to Sam too", "call him". "That" and "him" come only from what you said yourself in the last five minutes.
- **"Mom", "Amma", "Dad"**: if your contact is saved under the other word, it asks once and remembers.
- **Messages by voice**: "what did Sam say?", then "tell him I'm on my way" (it asks before sending). *Read new messages aloud* is off by default, works only while unlocked, and uses the phone's own voice.
- **Routines** (under Saved): one phrase, several actions, spoken or typed in.
- **Better taps**: the first look at a screen includes a picture with each button numbered. Needs a model that accepts pictures.
- **Start it without the wake word**: a home screen widget, the Quick Settings tile, or your headset's voice button (your phone may ask which app to use).
- **Speed** (on the Usage tab): how long hearing, the AI and the actions took for recent commands. Hearing is timed for Groq, Azure, Online and On phone.
- **Your choice for every app** (Settings > Apps Skynomad may use): *Always allow*, *Ask every time* or *Don't allow*. New apps start on *Always allow*; choose *Ask every time* for any you want to be asked about. Sending, paying and deleting still ask, whatever you choose, and so does an app you didn't mention in the task.
- **Banks, wallets and password apps** start on *Don't allow*. Skynomad won't open them, touch them, read them, take pictures of them or pass their notifications to any AI, and it stops if one appears mid-task. They're recognised by name, so **check the list once** and add any it missed.
- **Bank alerts and one-time codes** in messages and notifications are never read out or sent to an AI.
- **Only the apps your words need**: "Message Kasun on WhatsApp" means WhatsApp. For any other app it asks first. Text on the screen or in a message can't add one.
- **Sign-ins and payments are yours**: at a password, code, card or final payment step it stops and waits. It reads and captures nothing until you say "continue".
- **Buttons that pay, delete or send ask first**, including Pay, Buy, Place order, Book, Subscribe, Post, Remove, Clear all data and Call. "Confirm" asks when the screen is about money, deleting or sending.
- **No false "Done"**: if the phone rejects a tap, Skynomad says so.
- **API key encrypted** with Android Keystore. An existing key is moved across for you. Unencrypted `http` works only for an AI on your own phone or home network.
- **Online voice (on by default, can be switched off)**: free models through your OpenRouter key. Fish Audio writes out what you say and reads replies; if it can't read a reply, HeyGen's free voice does, and after that the phone's own voice. Settings, Voice lets you pick Online, Groq, Azure, On phone (Whisper) or Android. Online, your voice and Skynomad's replies leave the phone. It isn't used for the wake word, sign-ins, payments or blocked apps; notification read-outs and long numbers are always spoken by the phone. OpenRouter limits free models to 50 requests a day (1,000 once you've bought $10 of credit), and speaking and listening both count. On a weak signal, Whisper does the listening if you've downloaded it. Replies are in a woman's voice: Fish copies one short sample made with HeyGen's voice the first time.
- **Usage tab**: AI requests, tokens, cost (when OpenRouter reports it) and online voice requests, by day and month.
- **Saving requests and data**: screen text goes to the AI first and a screenshot only when needed; answers to look-ups such as the weather are reused for five minutes.
- **Housekeeping**: once a week, command history older than 30 days and leftover temporary files are deleted. Daily usage totals are kept.
- **Progress chip** with a Stop button while a task runs (a live chip on phones that support it, otherwise an ordinary notification).

These are rules in the app's code, not instructions to the AI. They have limits: a bank's *website* in a browser isn't recognised as a bank app, icon-only buttons have no words to check, and pictures you already saved are ordinary pictures.

## New in 1.6

- **Faster steps**: the online AI is told to think less, and Gemma is used only with no internet or no key.
- **Model strength**: with OpenRouter, Auto picks a light or strong model for each task. Choose "My model" to keep your own.
- **Better voice**: uses your contact and app names, and answers short commands sooner.
- **Whisper**: an optional on-phone speech model, downloaded once from Settings (about 375 MB).
- **Fixes**: tapping the selected provider no longer resets the model name.

## New in 1.5

Skynomad now tries three things in order: its own rules on the phone, then a Gemma model on the phone, then the online AI.

- **Model on this phone**: in Settings, choose a `.litertlm` Gemma file you downloaded (for example from huggingface.co/litert-community). Works on 64-bit ARM phones.
- **Faster online steps**: the AI writes one short command per line and each runs as it arrives. It gets a short list of the screen first, can ask for the full list or a close-up, and sees a faint grid on screenshots. Taps that aren't near a button are refused.
- **Numbers**: "Show numbers", then "tap 7". No AI needed.
- **Again / a little more**: repeats the last scroll, volume or brightness change for 15 seconds.
- **Turbo**: "Turn on turbo" presses without moving the cursor first.
- **"Is it done?" / "Is this risky?"**: answered on the phone.
- **New skills**: "Create a file called shopping with milk and eggs", "Read the file shopping", "Create a Python script called report", "Sketch a flowchart of wake up, eat, then work", "Look up Sigiriya" (sends those words to Wikipedia).

## New in 1.4

Say it in your own words. Anything that reaches another person (messages, calls, texts, emails, photos) is read back and waits for your "yes", and you can correct it first: "change it to 10 minutes late".

- **WhatsApp**: "Go to WhatsApp, search for Kasun's chat and tell him I'll be late", "Tell Amma and Nimal that dinner is at 8", "Send my last photo to Amma", "Video call Amma on WhatsApp"
- **Calls, texts, email**: "Call Amma", "Text Nimal I'm on my way", "Email Kasun about the report saying it is ready"
- **Notifications**: "Read my notifications", "Reply to Kasun saying ok"
- **Time**: "Wake me at 6:30", "Set a timer for 10 minutes", "Remind me to pay the bill at 5", "Add a meeting tomorrow at 3"
- **Phone**: "Take me to Kandy", "Pause the music", "Next song", "Turn on the torch", "Turn on do not disturb", "Take a screenshot", "Turn on battery saver"
- **Moving around apps**: "Open Settings, go to Battery, turn on battery saver"
- **Excel and PowerPoint files**: "Create a spreadsheet for my monthly expenses", "Put 500 in B4", "Add a total under this column", "Create a presentation about healthy food", "Add a slide about pricing", "Change this slide's title to Our Plan", "Undo". Skynomad edits the file itself, so save and close it in the other app first. New files are filled in by your AI; without one they start nearly empty.
- **Files**: "Open the PDF I downloaded yesterday"
- **Notes, nicknames, shortcuts**: "Take a note: ...", "My boss is Nimal Perera", "When I say work mode, turn on do not disturb and open Slack", "Do that again". See and delete them in the **Saved** tab, with a history of what Skynomad did
- **Screen**: "Summarise this chat", "Translate this to French" (AI needed)
- **"Hey Skynomad"** hands-free listening while the floating bar is open. Off by default; pauses at 15% battery or less unless charging; uses more battery
- **Setup check, backup and update alerts**: "Check my setup", Settings > Backup (never includes your API key), and a notification when a new version is out

Each optional permission is asked for only when a command needs it. Skynomad never presses Android's own permission or install boxes.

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
- Asks for approval before sending, deleting or paying, and hands sign-ins and payments to you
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

Unit tests: `gradle testDebugUnitTest`. Emulator tests (`emulator/run.py`, run by the *Emulator tests* workflow) use made-up bank, shop, login, chat and mail apps and a scripted stand-in for the AI.

## Licence

[Apache 2.0](LICENSE) © 2026 Mathisha Gammanpila. Contributions are welcome under the same licence.

Skynomad is an independent project. It is not affiliated with or endorsed by OpenAI, Google, WhatsApp or any other company mentioned here.
