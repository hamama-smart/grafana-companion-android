#!/usr/bin/env python3
"""Uses the installed app on a phone or emulator like a person would.

  pip install uiautomator2
  e2e/server.sh <mock-provider.mjs>
  adb reverse tcp:3000 tcp:3000
  python3 e2e/device_test.py shots [--native-only]

Works on any build, also a minified one: it only sees what is on the screen.
Every step leaves a screenshot in the given folder. A failed step doesn't stop
the later ones, except when it leaves no way into the app; the exit code says
whether everything passed. --native-only leaves out Grafana's own pages, which the
WebView of old Android versions can't show, and what only newer versions have.
"""
import pathlib
import re
import subprocess
import sys
import time

import uiautomator2 as u2

APP = "io.github.yogevm15.grafana"
SERVER = "http://127.0.0.1:3000"
# The two ways to go back, as Android names them.
GESTURES, BUTTONS = "com.android.internal.systemui.navbar.gestural", "com.android.internal.systemui.navbar.threebutton"
# What a panel says when it can't do its work.
PROBLEMS = ["Couldn't load the data", "No data", "only shows on Grafana's page"]
USER, PASSWORD = "admin", "admin-dev"

shots = pathlib.Path(sys.argv[1])
shots.mkdir(parents=True, exist_ok=True)
d = u2.connect()
results = []


def sh(*args):
    return subprocess.run(["adb", "shell", *args], capture_output=True, text=True, timeout=60).stdout


def shot(name):
    d.screenshot(str(shots / f"{name}.png"))


def on_screen(text=None, desc=None, contains=False):
    # Reads the whole screen: the faster selectors miss things while a web page loads.
    name, value = ("@text", text) if text else ("@content-desc", desc)
    return d.xpath(f'//*[contains({name}, "{value}")]' if contains else f'//*[{name}="{value}"]')


def see(text=None, desc=None, contains=False, timeout=20):
    element = on_screen(text, desc, contains)
    assert element.wait(timeout=timeout), f"not on the screen: {text or desc}"
    return element


def gone(text=None, desc=None, contains=False, timeout=20):
    assert on_screen(text, desc, contains).wait_gone(timeout=timeout), f"still on the screen: {text or desc}"


def wait(ready, problem, timeout=15):
    end = time.time() + timeout
    while not ready():
        assert time.time() < end, problem
        time.sleep(0.3)


def tap(text=None, desc=None, contains=False, timeout=20):
    see(text, desc, contains, timeout).click()


def field():
    return d.xpath("//android.widget.EditText")


def clear(target):
    target.click()
    sh("input", "keyevent", "KEYCODE_MOVE_END", *["KEYCODE_DEL"] * 40)
    time.sleep(1)


def write(target, text):
    try:
        target.click()
    except Exception:  # noqa: BLE001
        # The screen changed in between.
        time.sleep(2)
        target.click()
    time.sleep(1)
    sh("input", "text", text.replace(" ", "%s").replace("'", ""))
    time.sleep(0.5)


def password_field():
    # Told apart by what it is, not by its label, which moves when there is text.
    return d.xpath('//android.widget.EditText[@password="true"]')


def user_field():
    return d.xpath('//android.widget.EditText[@password="false"]')


def sign_in_form(timeout=60):
    """The app's own form. It comes once the server has said how one signs in there."""
    see("Sign in", timeout=timeout)
    assert password_field().wait(timeout=timeout), "no sign-in form"
    assert not web_page().exists, "the sign-in is a web page"


def keyboard():
    return "mInputShown=true" in sh("dumpsys", "input_method")


def ask(question):
    if not on_screen(desc="Send").exists:
        tab("Assistant")
    write(field(), question)
    tap(desc="Send")


def hide_keyboard():
    if keyboard():
        d.press("back")
        time.sleep(1)


def scroll_up(text):
    """Scrolls up until the text shows."""
    width, height = d.window_size()
    for _ in range(8):
        if on_screen(text, contains=True).exists:
            return
        d.swipe(width // 2, height * 0.3, width // 2, height * 0.7, 0.2)
        time.sleep(0.7)
    see(text, contains=True, timeout=2)


def tab(name):
    # The tab's label, not a title further up with the same text.
    height = d.info["displayHeight"]
    see(name)
    labels = [e for e in on_screen(name).all() if e.bounds[1] > height * 0.8]
    assert labels, f"no tab {name}"
    labels[-1].click()
    time.sleep(1)


def in_app():
    return d.app_current()["package"] == APP


def step(function):
    name = function.__name__.replace("_", " ")
    number = f"{len(results) + 1:02d}"
    started = time.time()
    broken = False
    try:
        function()
        error = None
    except Exception as e:  # noqa: BLE001 - any failure is a result
        error = f"{type(e).__name__}: {e}"
        (shots / f"{number}-failed.xml").write_text(d.dump_hierarchy())
        broken = True
    try:
        shot(f"{number}-{name.replace(' ', '-')}")
    except Exception as e:  # noqa: BLE001
        error = error or f"no screenshot: {e}"
    results.append((name, error))
    if broken:
        # The next step starts from a known place.
        d.orientation = "n"
        d.app_start(APP, stop=True)
        time.sleep(3)
    print(f"{'FAIL' if error else 'ok  '} {number} {name} ({time.time() - started:.0f} s) {error or ''}", flush=True)


# --- The steps, in order -------------------------------------------------


def start():
    d.app_start(APP, stop=True)
    see("Connect to Grafana", timeout=60)
    time.sleep(2)


def refuse_plain_http_on_the_internet():
    write(field(), "http://example.com")
    tap("Connect")
    see("needs https://", contains=True)
    clear(field())


def connect():
    clear(field())
    write(field(), SERVER)
    tap("Connect")
    sign_in_form()
    see("127.0.0.1:3000")


def wrong_password():
    write(user_field(), USER)
    write(password_field(), "wrong")
    sh("input", "keyevent", "KEYCODE_ENTER")
    see("Wrong username or password", contains=True)
    assert "wrong" not in d.dump_hierarchy().replace("Wrong", ""), "the password can be read on the screen"


def sign_in():
    sign_in_form()
    if USER not in user_field().get().text:
        write(user_field(), USER)
    clear(password_field())
    write(password_field(), PASSWORD)
    sh("input", "keyevent", "KEYCODE_ENTER")
    see("Hi, admin", timeout=60)


def home():
    see("Disk almost full", timeout=40)
    see("Server health")


def browse_and_search():
    tab("Browse")
    see("Ops")
    write(field(), "health")
    see("Server health")
    gone("Ops", timeout=10)


def open_dashboard():
    see("Server health").click()
    see("Last 15 minutes", timeout=40)
    see("Memory", contains=True, timeout=60)
    see("Goroutines", contains=True)
    # The legend is there once the data is.
    see("prometheus", contains=True)
    assert not web_page().exists, "the dashboard is a web page"
    time.sleep(3)


def web_page():
    return d.xpath("//android.webkit.WebView")


def one_panel_in_full_screen():
    tap("Goroutines")
    gone("Memory")
    time.sleep(2)
    shot("panel")
    d.press("back")
    see("Memory")


def grafanas_own_page():
    tap(desc="More options")
    tap("Open Grafana's page")
    assert web_page().wait(timeout=60), "no web page"
    time.sleep(8)
    shot("web-page")
    # The page has its own steps back before it closes.
    wait(lambda: not web_page().exists or d.press("back"), "the web page doesn't close", timeout=30)
    see("Goroutines", contains=True, timeout=30)


def turn_a_panel():
    tap("Goroutines")
    gone("Memory")
    d.orientation = "l"
    time.sleep(3)
    assert not on_screen("Memory").exists, "turning the phone closed the panel"
    see("Goroutines", contains=True)
    shot("panel-sideways")
    d.orientation = "n"
    time.sleep(3)
    d.press("back")
    see("Memory")


def give_up_a_back_gesture():
    """Starts to go back from a panel, but returns to the edge. The panel stays, and nothing invisible is left over the page."""
    had_gestures = sh("settings", "get", "secure", "navigation_mode").strip() == "2"
    if not had_gestures:
        sh("cmd", "overlay", "enable-exclusive", "--category", GESTURES)
        time.sleep(5)
    try:
        width, height = d.window_size()
        for hold in 0.1, 0.8:
            tap("Goroutines")
            gone("Memory")
            time.sleep(2)
            d.touch.down(1, height // 2)
            for x in 40, 120, 220:
                d.touch.move(x, height // 2)
                time.sleep(0.05)
            time.sleep(hold)
            for x in 120, 40, 1:
                d.touch.move(x, height // 2)
                time.sleep(0.05)
            d.touch.up(1, height // 2)
            time.sleep(1.5)
            assert not on_screen("Memory").exists, "a back gesture that was given up closed the panel"
            shot(f"gesture-given-up-{hold}")
            d.press("back")
            see("Memory")
            # Taps have to arrive again.
            tap("Last 15 minutes")
            see("Time range")
            d.press("back")
            gone("Time range")
    finally:
        if not had_gestures:
            sh("cmd", "overlay", "enable-exclusive", "--category", BUTTONS)
            time.sleep(5)


def change_the_time_range():
    tap("Last 15 minutes")
    see("Time range")
    tap("1 h")
    gone("Time range")
    see("Last hour")


def back_from_dashboard():
    d.press("back")
    see(desc="Clear search")
    see("health")


def one_of_each_panel():
    if not on_screen(desc="Clear search").exists:
        tab("Browse")
    clear(field())
    write(field(), "one of each")
    hide_keyboard()
    see("One of each").click()
    see("Last 6 hours", timeout=40)
    width, height = d.window_size()
    for page in range(40):
        time.sleep(2)
        shot(f"each-{page:02d}")
        assert not web_page().exists, "a panel is a web page"
        for problem in PROBLEMS:
            assert not on_screen(problem, contains=True).exists, f"a panel says: {problem}"
        if on_screen("The last panel", contains=True).exists:
            break
        # Slowly and beside the panels, so that it neither flies past them nor touches what is in them.
        d.swipe(width - 8, height * 0.7, width - 8, height * 0.35, 0.5)
    see("The last panel", contains=True, timeout=5)
    d.press("back")
    tap(desc="Clear search")
    hide_keyboard()


def assistant_welcome():
    hide_keyboard()
    tab("Assistant")
    see("What do you want to know?", timeout=40)


def keyboard_does_not_cover_the_message_box():
    if not on_screen(desc="Send").exists:
        tab("Assistant")
    field().click()
    time.sleep(2)
    assert keyboard(), "no keyboard"
    top = re.search(r"mFrame=\[0,(\d+)\]", sh("dumpsys", "window", "InputMethod"))
    send = see(desc="Send").get().bounds
    if top and int(top[1]) > d.info["displayHeight"] * 0.3:
        assert send[3] <= int(top[1]), f"the keyboard starts at {top[1]}, Send ends at {send[3]}"
    see(desc="Chats")


def ask_for_a_chart():
    ask("Show me a chart of Prometheus memory")
    see("levels off", contains=True, timeout=60)
    hide_keyboard()


def steps_of_the_answer():
    scroll_up("Drew chart")


def enlarge_the_chart():
    tap(desc="Enlarge chart")
    see(desc="Close")
    time.sleep(1)
    shot("chart-enlarged")
    d.press("back")
    see(desc="Chats")


def ask_with_real_data():
    ask("How much memory does Prometheus use")
    see("no sign of a leak", contains=True, timeout=60)
    hide_keyboard()
    scroll_up("Queried metrics")


def turn_the_phone():
    d.orientation = "l"
    time.sleep(3)
    see(desc="Send")
    shot("sideways")
    d.orientation = "n"
    time.sleep(2)
    see(desc="Send")


def pick_a_model():
    tap(desc="Model and mode", contains=True)
    see("Answer options")
    tap("Mock Large")
    write(see("Search models"), "Small")
    tap("Mock Small")
    time.sleep(1)
    shot("model-picked")
    while not on_screen(desc="Chats").exists and in_app():
        d.press("back")
        time.sleep(1)
    see(desc="Model and mode: Mock Small", contains=True)


def answer_while_in_the_background():
    ask("Give me a slow answer")
    see("word word", contains=True, timeout=30)
    if on_screen("Notify me").exists:
        tap("Notify me")
        allow = d(textMatches="(?i)allow")
        allow.wait(timeout=10) and allow.click()
    else:
        sh("pm", "grant", APP, "android.permission.POST_NOTIFICATIONS")
    d.press("home")
    # A slow phone takes seconds to put the app away; only then is the service needed.
    wait(lambda: "AnswerService" in sh("dumpsys", "activity", "services", APP), "nothing keeps the answer going")
    d.open_notification()
    time.sleep(1)
    shot("answering-notification")
    see("Answer ready", timeout=120)
    time.sleep(1)
    shot("ready-notification")
    tap("Answer ready")
    see(desc="Chats", timeout=20)
    assert not on_screen("This answer was interrupted.").exists


def stop_an_answer():
    ask("Another slow answer")
    wait(lambda: not keyboard(), "the keyboard covers the answer")
    see("word word", contains=True, timeout=30)
    tap(desc="Stop")
    see("You stopped this answer.", timeout=10)


def error_from_the_provider():
    tap(desc="New chat")
    ask("Give me error 402")
    see("out of credit (402)", contains=True)
    see("Try again")


def chats_after_a_restart():
    d.app_stop(APP)
    d.app_start(APP)
    see("Hi, admin", timeout=40)
    time.sleep(1)
    shot("reopened")
    tab("Assistant")
    tap(desc="Chats")
    see("chart of Prometheus memory", contains=True)
    tap("chart of Prometheus memory", contains=True)
    gone("Search chats")
    see(desc="Chats")


def hebrew():
    sh("cmd", "locale", "set-app-locales", APP, "--locales", "iw")
    time.sleep(3)
    d.app_start(APP)
    see(desc="שליחה")
    write(field(), "hebrew")
    tap(desc="שליחה")
    see("אין סימן לדליפה", contains=True, timeout=30)
    shot("hebrew-answer")
    sh("cmd", "locale", "set-app-locales", APP, "--locales", "en")
    time.sleep(3)
    see(desc="Send")


def dark():
    sh("cmd", "uimode", "night", "yes")
    time.sleep(3)
    see(desc="Send")
    shot("dark-assistant")
    hide_keyboard()
    d.press("back")
    see("Hi, admin")
    see("Server health").click()
    see("Goroutines", contains=True, timeout=60)
    time.sleep(3)
    shot("dark-dashboard")
    d.press("back")
    see("Hi, admin")
    sh("cmd", "uimode", "night", "no")
    time.sleep(2)


def ask_about_an_alert():
    tap(desc="Ask why Disk almost full is firing", contains=True)
    see("Disk almost full", contains=True, timeout=30)
    see("You said", contains=True, timeout=40)
    hide_keyboard()
    d.press("back")
    see("Hi, admin")


def alert_rules():
    tap("See all rules")
    see("Needs attention", timeout=30)
    see("Firing", contains=True)
    see("Less than 5% left", contains=True)
    shot("alert-rules")
    write(field(), "folder:Ops state:normal")
    gone("Disk almost full")
    hide_keyboard()
    tap(desc="Clear search")
    see("Disk almost full").click()
    gone("Needs attention")
    see("Disk almost full", contains=True)
    see("Firing", contains=True)
    shot("alert-rule")
    d.press("back")
    see("Needs attention")
    d.press("back")
    see("Hi, admin")


def back_leaves_the_app():
    hide_keyboard()
    if not on_screen("Hi, admin").exists:
        tab("Home")
        see("Hi, admin")
    d.press("back")
    time.sleep(2)
    assert not in_app(), "still in the app"
    d.app_start(APP)
    see("Hi, admin", timeout=30)


def sign_out():
    tab("Settings")
    tap("Sign out")
    see("Sign out?")
    tap("Also delete", contains=True)
    on_screen("Sign out").all()[-1].click()
    sign_in_form()


def random_taps():
    """Whatever someone does with it. The same every time, so that a crash can be looked into."""
    sign_in()
    # Its swipes from the top would reach the phone's own switches, such as the one for airplane mode.
    sh("cmd", "statusbar", "send-disable-flag", "statusbar-expansion")
    try:
        for seed in 1, 2, 3:
            d.app_start(APP, stop=True)
            time.sleep(5)
            done = subprocess.run(
                ["adb", "shell", "monkey", "-v", "-p", APP, "-s", str(seed), "--throttle", "60", "--pct-touch", "55", "--pct-motion", "25", "--pct-nav", "0", "--pct-majornav", "0",
                 # Another app that is slow to answer ends it otherwise; no_crash looks at this one.
                 "--ignore-timeouts", "--pct-syskeys", "0", "--pct-appswitch", "2", "--pct-rotation", "3", "--pct-anyevent", "0", "--pct-trackball", "0", "--pct-pinchzoom", "15", "1200"],
                capture_output=True, text=True, timeout=300,
            )
            shot(f"random-{seed}")
            assert "Monkey finished" in done.stdout, f"after the random taps {seed}: {(done.stdout + done.stderr)[-600:]}"
    finally:
        sh("cmd", "statusbar", "send-disable-flag", "none")
        d.orientation = "n"


def no_crash():
    log = sh("logcat", "-d", "-b", "crash")
    (shots / "crash.log").write_text(log)
    assert APP not in log, "the app crashed, see crash.log"
    assert f"ANR in {APP}" not in sh("logcat", "-d", "-b", "main,system"), "the app stopped answering"


sh("logcat", "-c")
sh("settings", "put", "secure", "show_ime_with_hard_keyboard", "1")
# Its offer to save the password would cover the app.
sh("settings", "put", "secure", "autofill_service", "null")
d.implicitly_wait(3)
if "--native-only" in sys.argv:
    STEPS = [
        start, refuse_plain_http_on_the_internet, connect, wrong_password, sign_in, home, browse_and_search, open_dashboard, one_panel_in_full_screen, turn_a_panel,
        change_the_time_range, back_from_dashboard, one_of_each_panel, back_leaves_the_app, sign_out, random_taps, no_crash,
    ]
else:
    STEPS = [
        start, refuse_plain_http_on_the_internet, connect, wrong_password, sign_in, home, browse_and_search, open_dashboard,
        one_panel_in_full_screen, turn_a_panel, give_up_a_back_gesture, change_the_time_range, grafanas_own_page, back_from_dashboard, one_of_each_panel,
        assistant_welcome, keyboard_does_not_cover_the_message_box,
        ask_for_a_chart, steps_of_the_answer, enlarge_the_chart, ask_with_real_data, turn_the_phone, pick_a_model,
        answer_while_in_the_background, stop_an_answer, error_from_the_provider, chats_after_a_restart, hebrew, dark,
        ask_about_an_alert, alert_rules, back_leaves_the_app, sign_out, random_taps, no_crash,
    ]
for s in STEPS:
    step(s)
    if results[-1][1] and s in (start, connect, sign_in):
        step(no_crash)
        break
failed = [name for name, error in results if error]
(shots / "app.log").write_text("\n".join(
    line for line in sh("logcat", "-d").splitlines() if APP in line or "AndroidRuntime" in line or "Assistant" in line))
print(f"{len(results) - len(failed)} of {len(results)} steps passed")
sys.exit(1 if failed else 0)
