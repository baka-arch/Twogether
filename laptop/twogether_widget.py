#!/usr/bin/env python3
"""Twogether laptop widget: your partner's latest photo from today, on your desktop.

It can't open anything by itself. Your phone gives it a copy of the photo,
locked with a key that only the two of them have:

  1. Click the widget. It makes a random document id and a random 256-bit key,
     and shows both as a QR code.
  2. Your phone scans the code. The key goes from screen to camera, never
     through Firebase.
  3. Your phone keeps a locked copy of today's latest photo in Firebase at
     laptops/{id}. This program checks it every 30 seconds and unlocks it here.

The photo is kept in memory only, never saved to the laptop's disk. The key is
in ~/.config/twogether-widget/link.json, readable only by you.

app/src/main/java/app/twogether/laptop/ is the other half: change both together.
"""

import base64
import json
import math
import os
import re
import secrets
import struct
import sys
import threading
import time
import urllib.error
import urllib.request
from dataclasses import dataclass
from pathlib import Path

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

CONFIG_DIR = Path(os.environ.get("XDG_CONFIG_HOME") or Path.home() / ".config") / "twogether-widget"
POLL_SECONDS = 30
LINKING_POLL_SECONDS = 2
FIRESTORE = "https://firestore.googleapis.com"


# ── Link and crypto (no window needed; see test_widget.py) ───────────────────


class BadCopy(Exception):
    """The copy in Firebase wasn't made by the linked phone, or was damaged."""


@dataclass
class Link:
    id: str
    key: bytes
    last_at: int = 0  # an older copy than this one is refused

    @staticmethod
    def new():
        return Link(secrets.token_hex(16), secrets.token_bytes(32))

    @property
    def qr_text(self):
        key = base64.urlsafe_b64encode(self.key).decode().rstrip("=")
        return f"twogether-laptop:1:{self.id}:{key}"


@dataclass
class Photo:
    at: int
    until: int  # milliseconds; not shown after this (midnight, by the phone)
    sent_at: int
    more: int
    jpeg: bytes  # empty: no photo yet today


def unseal(sealed, key, path):
    """Unlocks what LaptopCrypto.kt locked. Raises BadCopy if anything is off."""
    try:
        aad = f"twogether/laptop/v1/{path}".encode()
        message = AESGCM(key).decrypt(sealed[:12], sealed[12:], aad)
        (size,) = struct.unpack(">I", message[:4])
        header = json.loads(message[4 : 4 + size])
        return Photo(header["at"], header["until"], header["sentAt"], header["more"], message[4 + size :])
    except (InvalidTag, ValueError, KeyError, struct.error) as e:
        raise BadCopy from e


def load_json(name):
    try:
        return json.loads((CONFIG_DIR / name).read_text())
    except (OSError, ValueError):
        return {}


def save_link(link):
    CONFIG_DIR.mkdir(parents=True, exist_ok=True)
    path = CONFIG_DIR / "link.json"
    tmp = path.with_suffix(".tmp")
    tmp.unlink(missing_ok=True)
    data = {"id": link.id, "key": base64.b64encode(link.key).decode(), "last_at": link.last_at}
    with os.fdopen(os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "w") as f:
        json.dump(data, f)
    tmp.replace(path)


def load_link():
    data = load_json("link.json")
    try:
        return Link(data["id"], base64.b64decode(data["key"]), data["last_at"])
    except (KeyError, ValueError):
        return None


def forget_link():
    (CONFIG_DIR / "link.json").unlink(missing_ok=True)


# ── Firebase ─────────────────────────────────────────────────────────────────


class NotLinked(Exception):
    """There is no copy for this laptop: not scanned yet, or unlinked."""


class Refused(Exception):
    """The published Firestore rules don't have the laptop part."""


class Firebase:
    def __init__(self, project, base=FIRESTORE):
        self.root = f"{base}/v1/projects/{project}/databases/(default)/documents"

    def _get(self, path, query=""):
        try:
            with urllib.request.urlopen(f"{self.root}/{path}{query}", timeout=20) as response:
                return json.load(response)
        except urllib.error.HTTPError as e:
            if e.code == 404:
                raise NotLinked from e
            if e.code in (401, 403):
                raise Refused from e
            raise

    def version(self, link):
        """Changes whenever the copy does. Tiny, so it's cheap to ask often."""
        return self._get(f"laptops/{link.id}", "?mask.fieldPaths=updatedAt")["updateTime"]

    def fetch(self, link):
        path = f"laptops/{link.id}"
        doc = self._get(path)
        try:
            sealed = base64.b64decode(doc["fields"]["ciphertext"]["bytesValue"])
        except (KeyError, ValueError) as e:
            raise BadCopy from e
        photo = unseal(sealed, link.key, path)
        if photo.at < link.last_at:
            raise BadCopy("older than one already seen")
        return doc["updateTime"], photo


class Watcher(threading.Thread):
    """Checks Firebase in the background and reports to the window.

    on_change(photo, linked, problem) and on_linked() are called on THIS thread.
    """

    def __init__(self, firebase, on_change, on_linked):
        super().__init__(daemon=True)
        self.firebase = firebase
        self.on_change = on_change
        self.on_linked = on_linked
        self.link = load_link()
        self.pending = None  # a link whose QR code is on screen
        self.pending_until = math.inf
        self.version = None
        self.photo = None
        self.lock = threading.Lock()
        self.wake = threading.Event()

    def start_linking(self):
        with self.lock:
            self.pending = Link.new()
            self.pending_until = math.inf
            pending = self.pending
        self.wake.set()
        return pending

    def stop_linking(self):
        # A few seconds' grace, in case the phone scanned it just now.
        with self.lock:
            self.pending_until = time.monotonic() + 6

    def run(self):
        while True:
            self.wake.clear()
            problem = self.check()
            self.on_change(self.photo, self.link is not None, problem)
            self.wake.wait(LINKING_POLL_SECONDS if self.pending else POLL_SECONDS)

    def check(self):
        """One round. Returns what went wrong, in words, or None."""
        try:
            self.check_pending()
            self.check_photo()
            return None
        except Refused:
            return "Publish the newest Firestore rules"
        except BadCopy:
            return "A photo failed the security check"
        except Exception:  # offline, or Firebase is having a bad day
            return "Can't reach Firebase"

    def check_pending(self):
        with self.lock:
            if self.pending and time.monotonic() > self.pending_until:
                self.pending = None
            pending = self.pending
        if not pending:
            return
        try:
            version, photo = self.firebase.fetch(pending)
        except NotLinked:
            return  # not scanned yet
        with self.lock:
            if self.pending is not pending:
                return  # a newer code is on screen
            self.pending = None
        self.link = pending
        self.keep(version, photo)
        self.on_linked()

    def check_photo(self):
        if not self.link:
            return
        try:
            version = self.firebase.version(self.link)
            if version != self.version:
                self.keep(*self.firebase.fetch(self.link))
        except NotLinked:
            forget_link()
            self.link = self.photo = self.version = None

    def keep(self, version, photo):
        self.link.last_at = photo.at
        save_link(self.link)
        self.version, self.photo = version, photo


# ── The widget on the desktop ────────────────────────────────────────────────

HEART = (  # the app's heart, on a 24x24 grid
    ("M", 12, 21.35), ("L", 10.55, 20.03), ("C", 5.4, 15.36, 2, 12.28, 2, 8.5),
    ("C", 2, 5.42, 4.42, 3, 7.5, 3), ("C", 9.24, 3, 10.91, 3.81, 12, 5.09),
    ("C", 13.09, 3.81, 14.76, 3, 16.5, 3), ("C", 19.58, 3, 22, 5.42, 22, 8.5),
    ("C", 22, 12.28, 18.6, 15.36, 13.45, 20.04),
)  # fmt: skip

LIGHT = {"from": "#FFF3EE", "to": "#FFE2E8", "text": "#3B2A2E", "muted": "#6E5458", "accent": "#B84A6E"}
DARK = {"from": "#2A2022", "to": "#3A2630", "text": "#F2DEE1", "muted": "#D8BFC4", "accent": "#FFB0C8"}


def rgb(colour):
    return tuple(int(colour[i : i + 2], 16) / 255 for i in (1, 3, 5))


def clock(millis):
    t = time.localtime(millis / 1000)
    return f"{t.tm_hour % 12 or 12}:{t.tm_min:02d} {'AM' if t.tm_hour < 12 else 'PM'}"


def run_app(config):
    import cairo
    import gi

    gi.require_version("Gtk", "3.0")
    gi.require_version("Gdk", "3.0")
    gi.require_version("PangoCairo", "1.0")
    from gi.repository import Gdk, GdkPixbuf, Gio, GLib, Gtk, Pango, PangoCairo

    try:
        gi.require_version("GtkLayerShell", "0.1")
        from gi.repository import GtkLayerShell
    except (ImportError, ValueError):
        GtkLayerShell = None
    import qrcode

    width, height = int(config.get("width", 260)), int(config.get("height", 340))
    margin = int(config.get("margin", 40))
    corner = config.get("corner", "top-right")

    class App(Gtk.Application):
        def __init__(self):
            super().__init__(
                application_id="app.twogether.LaptopWidget",
                flags=Gio.ApplicationFlags.HANDLES_COMMAND_LINE,
            )
            self.window = self.link_window = self.photo = self.picture = self.problem = None
            self.linked = load_link() is not None

        def do_startup(self):
            Gtk.Application.do_startup(self)
            self.window = self.make_window()
            self.watcher = Watcher(
                Firebase(config["project"], config.get("firestore", FIRESTORE)),
                on_change=lambda *a: GLib.idle_add(self.changed, *a),
                on_linked=lambda: GLib.idle_add(self.just_linked),
            )
            self.watcher.start()
            # Midnight, and waking from sleep: a photo past its day must go.
            GLib.timeout_add_seconds(10, self.tick)

        def do_command_line(self, command):
            if "--link" in command.get_arguments():
                self.show_link_window()
            return 0

        # The window: part of the desktop, below everything else.
        def make_window(self):
            window = Gtk.ApplicationWindow(application=self, title="Twogether")
            window.set_default_size(width, height)
            window.set_resizable(False)
            window.set_decorated(False)
            window.set_app_paintable(True)
            visual = window.get_screen().get_rgba_visual()
            if visual:
                window.set_visual(visual)
            if GtkLayerShell and GtkLayerShell.is_supported():
                GtkLayerShell.init_for_window(window)
                GtkLayerShell.set_namespace(window, "twogether-widget")
                GtkLayerShell.set_layer(window, GtkLayerShell.Layer.BOTTOM)
                vertical, horizontal = corner.split("-")
                for edge in (vertical, horizontal):
                    edge = getattr(GtkLayerShell.Edge, edge.upper())
                    GtkLayerShell.set_anchor(window, edge, True)
                    GtkLayerShell.set_margin(window, edge, margin)
            else:  # X11: an ordinary window that stays at the back
                window.set_type_hint(Gdk.WindowTypeHint.UTILITY)
                window.set_keep_below(True)
                window.set_skip_taskbar_hint(True)
                window.set_skip_pager_hint(True)
                window.stick()
                area = Gdk.Display.get_default().get_monitor(0).get_workarea()
                window.move(
                    area.x + (margin if "left" in corner else area.width - width - margin),
                    area.y + (margin if "top" in corner else area.height - height - margin),
                )
            canvas = Gtk.DrawingArea()
            canvas.set_size_request(width, height)
            canvas.add_events(Gdk.EventMask.BUTTON_PRESS_MASK)
            canvas.connect("draw", self.draw)
            canvas.connect("button-press-event", self.clicked)
            window.add(canvas)
            window.show_all()
            return window

        def clicked(self, *_):
            if not self.linked:
                self.show_link_window()

        def changed(self, photo, linked, problem):
            if photo is not self.photo:
                self.picture = None
                if photo and photo.jpeg:
                    try:
                        loader = GdkPixbuf.PixbufLoader()
                        loader.write(photo.jpeg)
                        loader.close()
                        self.picture = loader.get_pixbuf()
                    except GLib.Error:
                        problem = problem or "Couldn't read the photo"
            self.photo, self.linked, self.problem = photo, linked, problem
            self.window.queue_draw()

        def tick(self):
            if self.picture and time.time() * 1000 >= self.photo.until:
                self.picture = None
                self.window.queue_draw()
            return True

        # Drawing: the same look as the phone's widget.
        def draw(self, _widget, cr):
            dark = Gtk.Settings.get_default()
            dark = dark.props.gtk_application_prefer_dark_theme or "dark" in dark.props.gtk_theme_name.lower()
            theme = DARK if dark else LIGHT
            cr.set_operator(cairo.OPERATOR_SOURCE)
            cr.set_source_rgba(0, 0, 0, 0)
            cr.paint()
            cr.set_operator(cairo.OPERATOR_OVER)

            r = 24
            cr.new_sub_path()
            for x, y, quarter in ((width - r, r, -1), (width - r, height - r, 0), (r, height - r, 1), (r, r, 2)):
                cr.arc(x, y, r, quarter * math.pi / 2, (quarter + 1) * math.pi / 2)
            cr.close_path()
            cr.clip()

            if self.picture and time.time() * 1000 < self.photo.until:
                self.draw_photo(cr)
            else:
                self.draw_empty(cr, theme)

        def draw_photo(self, cr):
            w, h = self.picture.get_width(), self.picture.get_height()
            scale = max(width / w, height / h)  # fill the widget, cropping the edges
            cr.save()
            cr.translate((width - w * scale) / 2, (height - h * scale) / 2)
            cr.scale(scale, scale)
            Gdk.cairo_set_source_pixbuf(cr, self.picture, 0, 0)
            cr.get_source().set_filter(cairo.FILTER_BEST)
            cr.paint()
            cr.restore()

            shade = cairo.LinearGradient(0, height - 90, 0, height)
            shade.add_color_stop_rgba(0, 0, 0, 0, 0)
            shade.add_color_stop_rgba(1, 0, 0, 0, 0.55)
            cr.set_source(shade)
            cr.rectangle(0, height - 90, width, 90)
            cr.fill()

            self.heart(cr, 18, height - 35, 16, (1, 1, 1))
            self.text(cr, f"sent {clock(self.photo.sent_at)}", 40, height - 37, 11, (1, 1, 1), bold=True)
            if self.photo.more > 0:
                self.text(cr, f"+{self.photo.more} more today", 40, height - 56, 9, (1, 1, 1))

        def draw_empty(self, cr, theme):
            fill = cairo.LinearGradient(0, 0, width, height)
            fill.add_color_stop_rgb(0, *rgb(theme["from"]))
            fill.add_color_stop_rgb(1, *rgb(theme["to"]))
            cr.set_source(fill)
            cr.paint()
            middle = height / 2
            self.heart(cr, width / 2 - 24, middle - 62, 48, rgb(theme["accent"]))
            title, subtitle = (
                ("No photos yet today", "It'll appear here when one arrives")
                if self.linked
                else ("Link your phone", "Click here to start")
            )
            self.text(cr, title, None, middle + 4, 13, rgb(theme["text"]), bold=True)
            self.text(cr, self.problem or subtitle, None, middle + 30, 10, rgb(theme["muted"]))

        def heart(self, cr, x, y, size, colour):
            cr.save()
            cr.translate(x, y)
            cr.scale(size / 24, size / 24)
            for op, *points in HEART:
                {"M": cr.move_to, "L": cr.line_to, "C": cr.curve_to}[op](*points)
            cr.close_path()
            cr.set_source_rgb(*colour)
            cr.fill()
            cr.restore()

        def text(self, cr, words, x, y, size, colour, bold=False):
            """x=None: centred, wrapped to the widget."""
            layout = PangoCairo.create_layout(cr)
            layout.set_font_description(Pango.FontDescription(f"Sans {'Bold ' if bold else ''}{size}"))
            layout.set_text(words, -1)
            if x is None:
                x = 16
                layout.set_width((width - 32) * Pango.SCALE)
                layout.set_alignment(Pango.Alignment.CENTER)
            cr.set_source_rgb(*colour)
            cr.move_to(x, y)
            PangoCairo.show_layout(cr, layout)

        # Linking.
        def show_link_window(self):
            if self.link_window:
                self.link_window.present()
                return
            code = qrcode.QRCode(border=4, error_correction=qrcode.constants.ERROR_CORRECT_L)
            code.add_data(self.watcher.start_linking().qr_text)
            code.make()
            cells = code.get_matrix()
            cell = 8
            side = len(cells) * cell

            def draw_code(_widget, cr):
                cr.set_source_rgb(1, 1, 1)
                cr.paint()
                cr.set_source_rgb(0, 0, 0)
                for y, row in enumerate(cells):
                    for x, black in enumerate(row):
                        if black:
                            cr.rectangle(x * cell, y * cell, cell, cell)
                cr.fill()

            window = Gtk.Window(title="Link your phone to Twogether")
            window.set_resizable(False)
            window.set_position(Gtk.WindowPosition.CENTER)
            box = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=16, margin=24)
            canvas = Gtk.DrawingArea(halign=Gtk.Align.CENTER)
            canvas.set_size_request(side, side)
            canvas.connect("draw", draw_code)
            steps = Gtk.Label(
                label="On your phone, open Twogether and go to ⋮ → Laptop widget → Scan the code.\n\n"
                "Don't share a picture of this code. Whoever has it could see the photos.",
                wrap=True,
                max_width_chars=44,
                justify=Gtk.Justification.CENTER,
            )
            box.pack_start(canvas, False, False, 0)
            box.pack_start(steps, False, False, 0)
            window.add(box)
            window.connect("destroy", self.link_window_closed)
            window.show_all()
            self.link_window = window

        def link_window_closed(self, *_):
            self.link_window = None
            self.watcher.stop_linking()

        def just_linked(self):
            if self.link_window:
                self.link_window.destroy()

    return App().run(sys.argv)


def main():
    config = load_json("config.json")
    if not re.fullmatch(r"[a-z][a-z0-9-]{4,29}", str(config.get("project", ""))):
        sys.exit(f"No Firebase project in {CONFIG_DIR / 'config.json'}. Run laptop/install.sh first.")
    if not re.fullmatch(r"(top|bottom)-(left|right)", config.get("corner", "top-right")):
        sys.exit('"corner" in config.json must be top-left, top-right, bottom-left or bottom-right.')
    sys.exit(run_app(config))


if __name__ == "__main__":
    main()
