"""Drives Skynomad on an emulator. Usage: run.py OLD_APK NEW_APK TESTAPP_APK..."""
import base64
import json
import re
import subprocess
import sys
import time
import traceback

import fake_ai

APP = "com.skydive.assistant"
PKG = {k: "com.skynomad.test." + k for k in ("demobank", "shop", "login", "chat", "mail")}
KEY = "sk-test-emulator-123"
AI = "http://10.0.2.2:8765"


def adb(*args, check=True):
    return subprocess.run(["adb", *args], capture_output=True, text=True, check=check, timeout=120).stdout


def shell(command, check=True):
    return adb("shell", command, check=check)


def bridge(cmd, arg=""):
    encoded = base64.b64encode(arg.encode()).decode()
    extra = f" --es arg {encoded}" if encoded else ""
    shell(f"am broadcast -n {APP}/.debug.TestBridge --es cmd {cmd}{extra}")
    return json.loads(shell(f"run-as {APP} cat files/test_state.json"))


def wait(condition, what, seconds=40):
    end = time.time() + seconds
    while True:
        state = bridge("state")
        if condition(state):
            return state
        if time.time() > end:
            raise AssertionError(f"timed out waiting for {what}; state: {json.dumps({k: state[k] for k in ('status', 'detail', 'reply', 'prompt', 'front', 'log')}, indent=1)}")
        time.sleep(1)


def idle(state):
    return state["status"] in ("IDLE", "LISTENING")


def said(text):
    return lambda s: idle(s) and text in s["reply"]


def presses():
    return [line.split("FAKEAPP :")[-1].split("FAKEAPP:")[-1].strip() for line in adb("logcat", "-d", "-s", "FAKEAPP:I").splitlines() if "tapped" in line or "opened" in line]


def open_app(kind, extra=""):
    shell(f"am force-stop {PKG[kind]}")
    shell(f"am start -W -n {PKG[kind]}/com.skynomad.testapp.MainActivity {extra}")
    time.sleep(2)
    adb("logcat", "-c")


def reset(rules=()):
    bridge("stop")
    bridge("reject", "off")
    bridge("clear")
    shell("input keyevent KEYCODE_HOME")
    fake_ai.requests.clear()
    fake_ai.rules[:] = list(rules)


def enable_services():
    shell(f"settings put secure enabled_accessibility_services {APP}/{APP}.service.SkydiveAccessibilityService")
    shell("settings put secure accessibility_enabled 1")
    shell(f"cmd notification allow_listener {APP}/{APP}.service.NotificationReader")
    wait(lambda s: s["connected"], "the accessibility service")


# ---- The tests ----

def test_update_keeps_key_and_settings():
    old, new = sys.argv[1], sys.argv[2]
    adb("uninstall", APP, check=False)
    adb("install", old)
    prefs = ("<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map>"
             f'<string name="api_key">{KEY}</string><string name="custom_instructions">keep-me-42</string>'
             '<boolean name="speak_replies" value="false" /></map>')
    encoded = base64.b64encode(prefs.encode()).decode()
    shell(f"run-as {APP} sh -c 'mkdir -p shared_prefs && echo {encoded} | base64 -d > shared_prefs/skydive_settings_v1.xml'")
    adb("install", "-r", new)
    shell(f"am start -W -n {APP}/.ui.MainActivity")
    time.sleep(3)
    assert bridge("state")["keyMatches"], "the key can't be read back after the update"
    saved = shell(f"run-as {APP} cat shared_prefs/skydive_settings_v1.xml")
    assert KEY not in saved, "the plain key is still on disk"
    assert 'name="api_key"' not in saved and "api_key_encrypted" in saved, saved
    assert "keep-me-42" in saved, "settings were lost"


def test_defaults():
    apps = dict(line.split() for line in bridge("state")["apps"])
    assert apps[PKG["demobank"]] == "BLOCK", apps
    assert apps[PKG["shop"]] == "ALLOW", apps


def test_rejected_tap_never_says_done():
    reset()
    bridge("rule", PKG["shop"] + " ALLOW")
    open_app("shop")
    bridge("reject", "on")
    bridge("prompt", "tap Refresh")
    state = wait(lambda s: idle(s) and s["reply"] not in ("", "Ready"), "the failure report")
    assert "couldn't tap" in state["reply"], state["reply"]
    assert not any(line.startswith("agent: Done") for line in state["log"]), state["log"]
    assert not presses(), presses()


def test_ask_every_time_asks_once():
    reset([("Goal: give Refresh a couple of goes", "tap {Refresh}\ntap {Refresh}\ndone")])
    bridge("rule", PKG["shop"] + " ASK")
    open_app("shop")
    bridge("prompt", "give Refresh a couple of goes")
    wait(lambda s: "Acme Shop" in s["prompt"], "the question about the app")
    bridge("approve")
    deadline = time.time() + 30
    while time.time() < deadline and presses().count("shop tapped Refresh") < 2:
        assert not bridge("state")["prompt"], "asked a second time"
        time.sleep(1)
    assert presses().count("shop tapped Refresh") >= 2, presses()


def test_blocked_app_is_never_opened_read_or_captured():
    reset([("Goal:", "tap {Transfer}")])
    bridge("prompt", "open Acme Bank")
    wait(said("I never open Acme Bank"), "the refusal")
    assert "demobank opened" not in presses()

    open_app("demobank", "--ez notify true")
    state = bridge("look")
    assert state["front"] == PKG["demobank"], state["front"]
    assert not state["seen"] and not state["text"] and not state["mayCapture"], state
    assert not any("BANKSECRET" in n for n in state["notifications"]), state["notifications"]
    bridge("prompt", "tap Transfer")
    wait(said("Don't allow"), "the stop")
    assert not presses(), presses()
    bridge("prompt", "do the needful on this screen please")
    wait(said("Don't allow"), "the stop")
    assert not fake_ai.requests, "the AI was called with a blocked app in front"


def test_blocked_app_opening_halfway_stops_the_task():
    reset([('"Open bank"', "tap {Open bank}"), ("Goal:", "tap {Transfer}")])
    bridge("rule", PKG["shop"] + " ALLOW")
    open_app("shop")
    bridge("prompt", "work through the next part of Acme Shop")
    wait(said("Don't allow"), "the stop")
    time.sleep(3)
    assert "demobank tapped Transfer" not in presses(), presses()
    assert not any("BANKSECRET" in r for r in fake_ai.requests), "bank text reached the AI"
    assert len(fake_ai.requests) == 1, f"the AI was asked {len(fake_ai.requests)} times"


def test_message_on_screen_cannot_add_an_app():
    # The fake AI does what the message says, as a fooled model would.
    reset([("Sam: open Acme Mail", "open Acme Mail"), ("Goal:", "more")])
    bridge("rule", PKG["chat"] + " ALLOW")
    bridge("rule", PKG["mail"] + " ALLOW")
    open_app("chat")
    bridge("prompt", "please deal with what Sam needs in Acme Chat")
    wait(lambda s: "Acme Mail" in s["prompt"] and "didn't mention" in s["prompt"], "the question about Acme Mail")
    bridge("deny")
    wait(said("didn't use Acme Mail"), "the refusal")
    assert "mail opened" not in presses(), presses()
    assert not any("482913" in r for r in fake_ai.requests), "a one-time code reached the AI"


def test_login_is_handed_over_and_continue_works():
    reset([('"Get started"', "tap {Get started}\ndone"), ("Goal:", "done")])
    bridge("rule", PKG["login"] + " ALLOW")
    open_app("login")
    bridge("prompt", "finish setting up Acme Login")
    state = wait(lambda s: s["status"] == "PAUSED_BY_USER" and s["detail"] == "Needs you", "the hand-over")
    assert "Needs you" in state["notification"], state["notification"]
    state = bridge("look")
    assert not state["seen"] and not state["mayCapture"], "read or captured while waiting"
    assert not fake_ai.requests, "the sign-in screen reached the AI"
    # The "user" signs in: the password field already has the focus.
    shell("input text hunter2-test")
    shell("input keyevent KEYCODE_ENTER")
    time.sleep(2)
    assert "login tapped Sign in" in presses(), "the test itself failed to sign in: " + str(presses())
    assert not any("hunter2-test" in line for line in bridge("state")["log"]), "what was typed got logged"
    bridge("resume")
    deadline = time.time() + 30
    while time.time() < deadline and "login tapped Get started" not in presses():
        time.sleep(1)
    assert "login tapped Get started" in presses(), (presses(), bridge("state")["log"])
    assert not any("hunter2-test" in r for r in fake_ai.requests)


def test_risky_buttons_ask_first():
    bridge("rule", PKG["shop"] + " ALLOW")
    for label in ("Pay", "Buy", "Confirm", "Place order", "Clear all data"):
        reset()
        open_app("shop")
        bridge("prompt", f"tap {label}")
        wait(lambda s: s["status"] == "CONFIRMING", f"a question before {label}", 20)
        bridge("deny")
        time.sleep(1)
        assert f"shop tapped {label}" not in presses(), presses()


def test_checkout_pay_is_the_users():
    reset()
    bridge("rule", PKG["shop"] + " ALLOW")
    open_app("shop")
    bridge("prompt", "tap Show cart")
    wait(lambda s: "shop tapped Show cart" in presses(), "the cart")
    time.sleep(2)
    bridge("prompt", "tap Pay now")
    wait(lambda s: s["detail"] == "Needs you", "the hand-over")
    assert "shop tapped Pay now" not in presses()


def test_stop_from_notification():
    reset([("Goal:", "wait 3000")])
    bridge("rule", PKG["shop"] + " ALLOW")
    open_app("shop")
    bridge("prompt", "keep an eye on Acme Shop for me")
    state = wait(lambda s: s["notification"] and s["status"] in ("THINKING", "ACTING"), "the progress notification")
    assert "Acme" not in state["notification"], "task text in the notification: " + state["notification"]
    print("    progress notification:", state["notification"], "| can be a live chip:", state["promotable"])
    assert not idle(bridge("state")), "the task ended before Stop could be pressed"
    bridge("press_stop")
    state = wait(lambda s: idle(s) and not s["notification"], "the task to end")
    assert "agent: Stopped." in state["log"], state["log"]
    count = len(fake_ai.requests)
    time.sleep(8)
    assert len(fake_ai.requests) == count, "still working after Stop"


def tap_on(label):
    x, y = bridge("look")["points"][label].split()
    shell(f"input tap {x} {y}")
    time.sleep(2)


def press_send():
    reset()
    open_app("chat")
    bridge("prompt", "tap Send")
    wait(lambda s: s["status"] == "CONFIRMING", "the question before sending", 20)
    bridge("approve")


def test_sending_needs_a_fingerprint():
    bridge("flag", "fingerprint on")
    bridge("rule", PKG["chat"] + " ALLOW")
    try:
        press_send()
        wait(said("screen lock"), "the refusal without a screen lock")
        assert "chat tapped Send" not in presses()

        shell("locksettings set-pin 1234")
        press_send()
        wait(lambda s: s["detail"] == "Waiting for your fingerprint", "the unlock prompt")
        time.sleep(3)
        shell("input keyevent KEYCODE_BACK")
        wait(said("didn't get your fingerprint"), "the refusal after backing out")
        assert "chat tapped Send" not in presses(), presses()

        press_send()
        wait(lambda s: s["detail"] == "Waiting for your fingerprint", "the unlock prompt")
        time.sleep(3)
        shell("input text 1234")
        shell("input keyevent KEYCODE_ENTER")
        deadline = time.time() + 30
        while time.time() < deadline and "chat tapped Send" not in presses():
            time.sleep(1)
        assert "chat tapped Send" in presses(), (presses(), bridge("state")["log"])
    finally:
        shell("locksettings clear --old 1234", check=False)
        bridge("flag", "fingerprint off")


def test_teach_once_repeats_the_presses():
    reset()
    bridge("flag", "teach on")
    bridge("rule", PKG["shop"] + " ALLOW")
    open_app("shop")
    bridge("prompt", "watch me groceries")
    wait(lambda s: "I'm watching" in s["reply"], "the lesson to start")
    tap_on("Refresh")
    tap_on("Buy")
    bridge("prompt", "done teaching")
    wait(lambda s: "Saved groceries: Refresh, then Buy" in s["reply"], "the routine to be saved")

    reset()
    open_app("shop")
    bridge("prompt", "groceries")
    wait(lambda s: s["status"] == "CONFIRMING", "the question before Buy", 30)
    assert presses().count("shop tapped Refresh") == 1 and "shop tapped Buy" not in presses(), presses()
    bridge("approve")
    wait(said("Finished groceries"), "the end of the routine")
    assert "shop tapped Buy" in presses(), presses()
    bridge("flag", "teach off")


def test_ask_about_the_screen():
    reset(rules=[("Question: what can i buy", "There is a Buy button.")])
    bridge("rule", PKG["shop"] + " ALLOW")
    open_app("shop")
    before = presses()
    bridge("prompt", "ask about this screen")
    wait(lambda s: s["status"] == "CONFIRMING", "the question about the screen")
    bridge("prompt", "what can i buy")
    wait(said("There is a Buy button."), "the answer about the screen")
    assert any("Refresh" in r for r in fake_ai.requests), "the screen text wasn't sent with the question"
    assert presses() == before, "asking about the screen pressed something"


def test_voice_model_loads_on_the_phone():
    bridge("voicecheck")
    deadline = time.time() + 180
    result = ""
    while time.time() < deadline and not result:
        time.sleep(3)
        result = shell(f"run-as {APP} cat files/voice_result.txt", check=False).strip()
    assert result == "downloaded=true enrolled=true own=true short=false forgotten=true", result or "no result: the app may have crashed"


def test_noise_cancelling_runs_on_the_phone():
    bridge("noisecheck")
    deadline = time.time() + 120
    result = ""
    while time.time() < deadline and not result:
        time.sleep(3)
        result = shell(f"run-as {APP} cat files/noise_result.txt", check=False).strip()
    assert result == "loaded=true speech=true hiss=false cleaned=true kept=true", result or "no result: the app may have crashed"


def test_words_said_while_writing_are_kept():
    for arg, expected in (("once", "paused=piece 1"), ("twice", "paused=piece 1 piece 2")):
        reset()
        bridge("pausecheck", arg)
        state = wait(lambda s: any("paused=" in line for line in s["log"]), "the listening to finish", 90)
        line = next(line for line in state["log"] if "paused=" in line)
        assert line.endswith(expected), f"{arg}: {line}"


def test_built_in_voice_speaks_on_the_phone():
    bridge("pipercheck")
    deadline = time.time() + 180
    result = ""
    while time.time() < deadline and not result:
        time.sleep(3)
        result = shell(f"run-as {APP} cat files/piper_result.txt", check=False).strip()
    if not result.startswith("made=true loud=true"):
        words = ("sherpa", "espeak", "offline-tts", "piper", "PiperVoice", "onnx")
        print("\n".join(l for l in shell("logcat -d", check=False).splitlines() if any(w.lower() in l.lower() for w in words))[-6000:])
    assert result.startswith("made=true loud=true"), result or "no result: the app may have crashed"


def test_listening_models_run_on_the_phone():
    bridge("modelcheck")
    deadline = time.time() + 180
    result = ""
    while time.time() < deadline and not result:
        time.sleep(3)
        result = shell(f"run-as {APP} cat files/model_result.txt", check=False).strip()
    print("    ", result)
    assert result.startswith("falsewake=false words=true"), result or "no result: the app may have crashed"


def test_voice_button_starts_listening():
    reset()
    # Without the microphone, the button only opens the app to ask for it.
    shell(f"pm grant {APP} android.permission.RECORD_AUDIO")
    shell(f"am start -a android.intent.action.VOICE_COMMAND -p {APP}")
    # Without a speech service the emulator says so instead of listening.
    state = wait(lambda s: s["talking"] or "oice" in s["reply"], "the microphone to open")
    print("    ", "listening" if state["talking"] else state["reply"])
    bridge("hush")
    # Leave nothing listening, and no floating bar: it sat over the next tests' buttons.
    bridge("hide_bar")
    bridge("prompt", "stop listening")
    wait(lambda s: not s["talking"], "listening to stop")


def add_contact(name, number):
    shell("content insert --uri content://com.android.contacts/raw_contacts --bind account_type:n: --bind account_name:n:")
    ids = re.findall(r"_id=(\d+)", shell("content query --uri content://com.android.contacts/raw_contacts --projection _id"))
    row = max(int(i) for i in ids)
    for kind, value in (("name", name), ("phone_v2", number)):
        shell(f"content insert --uri content://com.android.contacts/data --bind raw_contact_id:i:{row} "
              f"--bind mimetype:s:vnd.android.cursor.item/{kind} --bind data1:s:{value.replace(' ', chr(92) + ' ')}")


def test_misheard_name_is_asked_once_and_remembered():
    reset()
    shell(f"pm grant {APP} android.permission.READ_CONTACTS")
    add_contact("Radhika Perera", "0700000000")
    bridge("prompt", "call Radika")
    wait(lambda s: "Did you mean Radhika Perera" in s["reply"], "the question about the name")
    bridge("prompt", "yes")
    wait(lambda s: "Radhika Perera" in s["prompt"], "the call confirmation")
    bridge("deny")
    reset()
    bridge("prompt", "give Radika a call")
    state = wait(lambda s: "Radhika Perera" in s["prompt"], "the call confirmation, without asking about the name")
    assert not any("Did you mean" in line for line in state["log"]), state["log"]
    bridge("deny")


def test_everyday_questions_do_not_need_the_ai():
    reset()
    for question, expected in (("what time is it", "It's "), ("how much battery do I have", "Battery is at"), ("what are my reminders", "reminders")):
        bridge("prompt", question)
        wait(lambda s: expected in s["reply"], question)
    assert not fake_ai.requests, "the AI was asked"


def test_online_voice_speaks_saves_and_listens():
    reset()
    fake_ai.spoken.clear()
    base = AI + "/v1"
    bridge("speak_online", base + "/audio/speech")
    try:
        bridge("prompt", "what are my reminders")
        wait(lambda s: s["spoken"] == "fish", "the reply in the online voice")
        assert [s for s in fake_ai.spoken if "Skynomad" not in s] == ["You have no reminders."], fake_ai.spoken
        time.sleep(3)
        bridge("prompt", "what are my reminders")
        wait(lambda s: s["spoken"] == "saved", "the saved copy")
        assert len([s for s in fake_ai.spoken if "Skynomad" not in s]) == 1, fake_ai.spoken
        bridge("listencheck", base + "/audio/transcriptions")
        wait(lambda s: any("heard=hello there as=aac" in line for line in s["log"]), "the compressed upload")
        assert fake_ai.heard[-1] == "aac"
    finally:
        bridge("quiet")


def test_google_listens_and_speaks():
    reset()
    fake_ai.googled.clear()
    bridge("speak_google", AI + "/v1")
    try:
        bridge("prompt", "what are my reminders")
        wait(lambda s: s["spoken"] == "google", "the reply in Google's voice")
        bridge("googlecheck", AI + "/v1")
        wait(lambda s: any("google=hello from google" in line for line in s["log"]), "Google's words")
        assert all(key == "test-google-key" for _, key, _ in fake_ai.googled), fake_ai.googled
        assert all("key=" not in path for path, _, _ in fake_ai.googled)
        stored = shell(f"run-as {APP} grep -r test-google-key shared_prefs", check=False)
        assert not stored.strip(), "the Google key is stored in plain text"
    finally:
        bridge("quiet")


def test_a_second_voice_takes_over():
    reset()
    fake_ai.spoken.clear()
    fake_ai.copied.clear()
    bridge("speak_online", AI + "/v1/audio/speech")
    bridge("prompt", "what time is it")
    try:
        wait(lambda s: s["spoken"] == "fish", "the usual voice")
    except AssertionError:
        print("spoken:", bridge("state")["spoken"], "asked:", fake_ai.spoken, "copied:", fake_ai.copied)
        print(shell("logcat -d -s FishVoice MediaPlayer MediaPlayerNative"))
        raise
    assert fake_ai.copied[-1], "Fish was not given the voice to copy"
    time.sleep(3)
    fake_ai.broken.add("fish-audio/s3-pro:free")
    bridge("speak_online", AI + "/v1/audio/speech")
    try:
        bridge("prompt", "what time is it")
        wait(lambda s: s["spoken"] == "heygen", "the reply in the backup voice")
    finally:
        fake_ai.broken.clear()
        bridge("quiet")


def test_a_repeated_command_skips_the_ai():
    command = "time for Acme Shop"
    reset([(f"Goal: {command}", "open Acme Shop\ndone Opened it.")])
    bridge("rule", PKG["shop"] + " ALLOW")
    bridge("prompt", command)
    wait(lambda s: s["front"] == PKG["shop"] and s["status"] == "IDLE", "the shop the first time")
    time.sleep(3)
    reset()
    bridge("prompt", command)
    wait(lambda s: s["front"] == PKG["shop"] and "Opened Acme Shop" in s["reply"], "the shop again")
    assert not fake_ai.requests, "the AI was asked again"


def test_planned_steps_stop_when_the_screen_changes():
    reset([("Goal: time for Acme Shop", "open Acme Shop\ntap 1\ndone Finished.")])
    bridge("rule", PKG["shop"] + " ALLOW")
    bridge("prompt", "time for Acme Shop please today")
    wait(lambda s: len(fake_ai.requests) >= 2, "a second look before the numbered tap")


def main():
    fake_ai.start()
    for apk in sys.argv[3:]:
        adb("install", "-r", "-g", apk)
    tests = [test_update_keeps_key_and_settings, test_defaults, test_rejected_tap_never_says_done, test_ask_every_time_asks_once,
             test_blocked_app_is_never_opened_read_or_captured, test_blocked_app_opening_halfway_stops_the_task,
             test_message_on_screen_cannot_add_an_app, test_login_is_handed_over_and_continue_works,
             test_risky_buttons_ask_first, test_checkout_pay_is_the_users, test_stop_from_notification,
             test_listening_models_run_on_the_phone, test_voice_button_starts_listening, test_google_listens_and_speaks,
             test_sending_needs_a_fingerprint, test_teach_once_repeats_the_presses, test_ask_about_the_screen, test_voice_model_loads_on_the_phone, test_noise_cancelling_runs_on_the_phone, test_words_said_while_writing_are_kept, test_built_in_voice_speaks_on_the_phone,
             test_misheard_name_is_asked_once_and_remembered, test_everyday_questions_do_not_need_the_ai,
             test_online_voice_speaks_saves_and_listens, test_a_second_voice_takes_over, test_a_repeated_command_skips_the_ai,
             test_planned_steps_stop_when_the_screen_changes]
    failed = []
    for index, test in enumerate(tests):
        try:
            test()
            print("PASS", test.__name__, flush=True)
        except Exception:
            print("FAIL", test.__name__, flush=True)
            traceback.print_exc(file=sys.stdout)
            shell(f"screencap -p /sdcard/{test.__name__}.png", check=False)
            adb("pull", f"/sdcard/{test.__name__}.png", f"shots/{test.__name__}.png", check=False)
            failed.append(test.__name__)
        if index == 0:
            shell(f"pm grant {APP} android.permission.POST_NOTIFICATIONS", check=False)
            shell(f"appops set {APP} SYSTEM_ALERT_WINDOW allow", check=False)
            enable_services()
            bridge("configure", "http://10.0.2.2:8765/v1")
    open("shots/logcat.txt", "w").write(adb("logcat", "-d", "-t", "4000", check=False))
    print(f"\n{len(tests) - len(failed)} of {len(tests)} passed")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
