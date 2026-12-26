"""Run with: python3 -m unittest discover laptop"""

import base64
import math
import os
import stat
import struct
import tempfile
import time
import unittest
from pathlib import Path

import twogether_widget as w
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

# The same values are in LaptopCryptoTest.kt, so the phone and laptop can't drift apart.
KEY = bytes(range(32))
ID = "00112233445566778899aabbccddeeff"
PATH = f"laptops/{ID}"
SEALED = base64.b64decode("ZGVmZ2hpamtsbW5vSBveSALLN+ocWG7Y6lVG3zescmPnTslAl+GcZNnQwCbgqDTidiurNNHRFVCPJ+j1KSb2iFRqM02bncCvz+CF4HjpvD05oDXwJy4y/w64h6hfPJY=")


def sealed(at=1, until=2, jpeg=b"jpeg", key=KEY, path=PATH):
    header = b'{"at":%d,"until":%d,"sentAt":5,"more":0}' % (at, until)
    message = struct.pack(">I", len(header)) + header + jpeg
    return bytes(12) + AESGCM(key).encrypt(bytes(12), message, f"twogether/laptop/v1/{path}".encode())


class FakeFirebase(w.Firebase):
    """Real decoding, pretend network."""

    def __init__(self):
        self.docs = {}
        self.fetches = 0

    def put(self, link, version, **kwargs):
        copy = sealed(key=link.key, path=f"laptops/{link.id}", **kwargs)
        self.docs[f"laptops/{link.id}"] = (version, base64.b64encode(copy).decode())

    def _get(self, path, query=""):
        if path not in self.docs:
            raise w.NotLinked
        version, data = self.docs[path]
        self.fetches += not query
        return {"updateTime": version, "fields": {} if query else {"ciphertext": {"bytesValue": data}}}


class Crypto(unittest.TestCase):
    def test_opens_what_the_phone_locked(self):
        photo = w.unseal(SEALED, KEY, PATH)
        self.assertEqual((photo.at, photo.until, photo.sent_at, photo.more), (1000, 2000, 900, 2))
        self.assertEqual(photo.jpeg, b"not really a jpeg")

    def test_refuses_another_key_place_or_a_changed_byte(self):
        changed = SEALED[:-1] + bytes([SEALED[-1] ^ 1])
        for args in ((SEALED, bytes(32), PATH), (SEALED, KEY, PATH + "x"), (changed, KEY, PATH), (b"", KEY, PATH)):
            with self.assertRaises(w.BadCopy):
                w.unseal(*args)

    def test_qr_text(self):
        self.assertEqual(
            w.Link(ID, KEY).qr_text, f"twogether-laptop:1:{ID}:AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"
        )


class Watching(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        w.CONFIG_DIR = Path(folder.name) / "twogether-widget"
        self.firebase = FakeFirebase()
        self.linked = 0

    def watcher(self):
        def on_linked():
            self.linked += 1

        return w.Watcher(self.firebase, on_change=None, on_linked=on_linked)

    def link(self):
        watcher = self.watcher()
        pending = watcher.start_linking()
        self.assertIsNone(watcher.check())
        self.assertIsNone(watcher.link)  # shown, not scanned yet
        self.firebase.put(pending, "v1", at=10, jpeg=b"one")
        self.assertIsNone(watcher.check())
        return watcher

    def test_linking(self):
        watcher = self.link()
        self.assertEqual((self.linked, watcher.photo.jpeg, watcher.pending), (1, b"one", None))
        file = w.CONFIG_DIR / "link.json"
        self.assertEqual(stat.S_IMODE(os.stat(file).st_mode), 0o600)
        self.assertEqual(self.watcher().link, watcher.link)  # remembered after a restart

    def test_downloads_only_when_something_changed(self):
        watcher = self.link()
        before = self.firebase.fetches
        watcher.check()
        self.assertEqual(self.firebase.fetches, before)
        self.firebase.put(watcher.link, "v2", at=11, jpeg=b"two")
        watcher.check()
        self.assertEqual(watcher.photo.jpeg, b"two")

    def test_refuses_an_older_copy_even_after_a_restart(self):
        self.link()
        watcher = self.watcher()
        self.firebase.put(watcher.link, "v2", at=9, jpeg=b"old")
        self.assertIn("security", watcher.check())
        self.assertIsNone(watcher.photo)

    def test_unlinked_from_the_phone(self):
        watcher = self.link()
        self.firebase.docs.clear()
        self.assertIsNone(watcher.check())
        self.assertIsNone(watcher.photo)
        self.assertIsNone(self.watcher().link)

    def test_offline_keeps_the_photo(self):
        watcher = self.link()
        self.firebase.version = lambda link: (_ for _ in ()).throw(OSError())
        self.assertIn("reach", watcher.check())
        self.assertEqual(watcher.photo.jpeg, b"one")

    def test_closing_the_code_gives_a_short_grace_then_drops_it(self):
        watcher = self.watcher()
        pending = watcher.start_linking()
        self.assertEqual(watcher.pending_until, math.inf)
        watcher.stop_linking()
        watcher.pending_until = time.monotonic() - 1
        self.firebase.put(pending, "v1")
        watcher.check()
        self.assertIsNone(watcher.link)


if __name__ == "__main__":
    unittest.main()
