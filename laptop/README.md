# Twogether on your laptop

Your partner's latest photo from today, on your Linux desktop. It's the same photo as
the widget on your phone, and it changes within about 30 seconds of your phone getting a
new one.

Made for Arch-based systems (such as CachyOS) with KDE Plasma or Hyprland.

**Ask your partner first.** Their photos will be visible to anyone who can see your
laptop's screen, and their app doesn't tell them that you linked one.

## Set it up

1. **Update Firebase and your phone.** Publish the new `firestore.rules` and install version
   1.5 or newer of the app: see "Updating from an older version" in [SETUP.md](../SETUP.md).
   Only the phone you link needs the new version.
2. **Install the packages:**

   ```
   sudo pacman -S --needed gtk3 gtk-layer-shell python-gobject python-cairo python-cryptography python-qrcode
   ```

3. **Install the widget** from the project folder:

   ```
   laptop/install.sh
   ```

   It reads your Firebase project from `app/google-services.json`. If that file isn't on this
   laptop, use `laptop/install.sh YOUR-PROJECT-ID`.
4. **Start it** with the command that the installer prints. KDE Plasma starts it by itself from
   the next login. On Hyprland, add the `exec-once` line that it prints to your config.
5. **Link your phone.** Click the widget to show a QR code. On your phone, open Twogether →
   ⋮ → **Laptop widget** → **Scan the code**. Don't share a picture of the code.

## Change it

- **Place and size:** edit `~/.config/twogether-widget/config.json`, then restart the widget.
  `corner` can be `top-left`, `top-right`, `bottom-left` or `bottom-right`.
- **Link again:** `~/.local/bin/twogether-widget --link` shows a new code.
- **Unlink:** on your phone, ⋮ → **Laptop widget** → **Unlink laptop**. The photo disappears from
  the laptop within about 30 seconds if it's online, and after midnight if it isn't.
- **Remove:** `laptop/install.sh --uninstall`, then unlink it on your phone too.

## If something goes wrong

| It says | Do this |
|---|---|
| Publish the newest Firestore rules | Step 1 above. The laptop part is at the end of `firestore.rules`. |
| Can't reach Firebase | Check the laptop's internet connection. |
| Nothing happens after scanning | Check that `project` in `config.json` is your Firebase project ID. |
| An old photo, or none | Open Twogether on your phone. The laptop only gets what the phone has. |

## For developers

`python3 -m unittest discover laptop` runs the tests. The phone's half is in
`app/src/main/java/app/twogether/laptop/`.
