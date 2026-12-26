# Twogether

A private, end-to-end encrypted photo and mood sharing app for two people, with a
home-screen widget. Runs entirely on Firebase's free **Spark** plan: no billing
account, no Cloud Storage, no Cloud Functions.

<table align="center">
  <tr>
    <td align="center"><img src="docs/images/widget.jpg" width="194" alt="Home screen with the Twogether widget showing a photo of a pink toy bunny, labelled sent 12:02 PM"></td>
    <td align="center"><img src="docs/images/photo.jpg" width="210" alt="The app's main screen with today's photo from your partner and a button to send one back"></td>
    <td align="center"><img src="docs/images/mood.jpg" width="278" alt="The mood pad with both partners' dots on it, and the What would help choices below"></td>
  </tr>
  <tr>
    <td align="center"><b>On your home screen</b></td>
    <td align="center"><b>Today's photos</b></td>
    <td align="center"><b>Tell your mood</b></td>
  </tr>
</table>

## Use it yourself

There's no app to download here, on purpose. Each couple runs their own private
copy, with their own free Firebase project and their own two emails, so nobody
else (including the author) ever holds your data.

**➡ [Follow the step-by-step setup guide](SETUP.md)**

You need two Android phones (Android 8 or newer), a Google account each, and a
computer with Android Studio. No coding is needed.

## What it does

- **Photos:** up to 8 a day each, from the camera or the photo picker, sent to
  your partner. Today's photos are on the home screen; earlier days stay on both
  phones as **Memories**. Tap any photo to view it full screen and zoom.
- **Widget:** your partner's latest photo today, filling the widget, with a
  "♥ sent 3:42 PM" label. It updates within seconds of a new photo (push), with
  a 15-minute background sync as backup. Tap it to send a photo back.
- **Moods:** a shared pad (left↔right = how pleasant, down↔up = energy) with
  both of your dots, a "what would help" choice (a call, a hug, some space…)
  and a short note.
- **Locations:** tap to share where you are right now, and see both of you on a
  map with the distance between you. It's sent once per tap, never tracked in
  the background, replaced by your next share, and hidden after 24 hours.
- **Pairing:** a 6-digit code, then a 40-digit safety code you compare in
  person or on a call.
- **Laptop widget (optional):** the same photo on your Linux desktop. See
  [laptop/README.md](laptop/README.md).
- Light, dark, or the phone's setting (⋮ → Theme).

## Architecture

```
 Phone A (sender)                   Firebase, Spark plan                      Phone B (receiver)
 ─────────────────                  (stores only encrypted bytes)             ──────────────────
 camera / photo picker              Auth ....... Google sign-in; the rules
   → resize 1080px, JPEG ~80%                    allow only our two accounts
   → encrypt to B's key (Tink HPKE) Firestore .. pairs, public keys, one doc
   → sign with A's key (Ed25519)                 per photo/mood/place (ENCRYPTED)
   → write the doc ───────────────►
   → push "new photo" ────────────► FCM ........ an empty ping ─────────────►  → fetch, verify, decrypt
     (push-only service account)                                               → save in private storage
                                                                               → redraw the widget
                                    Backup: WorkManager sync every ~15 min on each phone
```

- **"Today"** is Asia/Kolkata time (`AppConfig.DAY_TIME_ZONE`), checked against
  the server clock in `firestore.rules`.
- **8 a day** is enforced by the rules: photo IDs are `{day}_{uid}_{1..8}`, docs
  can't be overwritten, the day must be the server's today, and only past days
  may be deleted. A 9th photo has nowhere to go.
- **Cleanup:** once the receiving phone has saved an earlier day's photo into
  Memories, it deletes it from Firebase. Firebase ends up holding only today.
- **Laptop widget:** the laptop can't open photos sent to your phone. Instead the
  phone, after saving a new photo, locks a copy with a key it shares only with the
  laptop (AES-256-GCM; the key travels by QR code, screen to camera) and puts it at
  `laptops/{random id}`. There's one such document per linked laptop. The next
  photo replaces it, the first sync after midnight empties it, and unlinking
  deletes it.
- **Unpairing** deletes everything in the pair from Firebase (photos, moods, locations, push
  addresses) and everything on both phones. Each phone also remembers which
  pairing (code) it belongs to, so a phone that was closed during an unpair
  still wipes itself when it next sees a new pairing.

## What the server can and cannot see

"The server" means Firebase (Google) and anyone with access to the Firebase
project, including you as the project owner.

**It cannot see:**
- **Your photos.** Each one is encrypted on the sender's phone with the other
  phone's public key before upload. Only the receiving phone's private key can
  open it, and that key is created on the phone, protected by the Android
  Keystore, and never leaves it.
- **Your moods.** The point on the pad, the "what would help" choices and the
  note are encrypted the same way.
- **Your locations.** Encrypted the same way, and always the same size.
- **Anything in a push.** Pushes carry only `{"type":"new_photo"}`: no image, no
  text, no names.
- **Fakes.** It can't sneak in a photo or mood that looks like it came from your
  partner. Everything is signed by the sender's phone and checked against the
  key you confirmed with the safety code, and anything that fails is never
  shown. If someone swapped the keys at pairing time, your safety codes wouldn't
  match.

**It can see:**
- Your two Google accounts (email, name) and that you are paired.
- **When** each photo was sent, by whom, and its slot number (1–8), plus its
  rough size (up to ~1 MB of scrambled bytes).
- **When** each of you last updated your mood, but not what it is.
- Each phone's push address (FCM token), and when pushes are sent.
- Your public keys (they're meant to be public).
- If you link a laptop: that you did, when its copy changes, and the copy's rough
  size, but not the photo or the key. The laptop doesn't sign in, so anyone who
  knew the copy's random 32-character id could download it, still locked.

- **When** each of you last shared a location, or stopped, but not where.

**The map server can see:** the map comes from [OpenFreeMap](https://openfreemap.org)
(free, no account), a separate service from Firebase. Opening the map downloads
the area around your pins, so that server can tell roughly which area this phone
is looking at. It is never sent the pins, your names or your accounts. Nothing is
downloaded until you open the map with a location on it. "Open in Maps" hands
your partner's location to the maps app you pick.

**On the phones:** decrypted photos live only in the app's private, no-backup
storage. Other apps can't read it, it isn't backed up to the cloud, and the
release build isn't debuggable over USB. Screenshots and screen recording are
blocked inside the app, and it shows blank in the Recent apps view. There are
no analytics, no crash reporting, and no logging of photo or mood content.

**On a linked laptop:** the photo is kept in memory and never saved to disk, but it's
on your desktop for anyone looking at the screen, and screenshots aren't blocked.
The key is in a file only your user account can read. Your partner's app doesn't
show that you linked a laptop, so ask them first.

**The honest limits:** the push key is built into the app. Someone who got the
APK could pull it out and send pushes, with any text they like, to a phone whose
push address they know. If you made the key as [SETUP.md](SETUP.md) step 6 says,
it can't read anything. Firebase's own "admin" key would give full access to the
project, so never use that one. Keep the APK private (App Distribution does
that). And of course, anyone holding an unlocked phone with the app open can see what's on it.

## Sharing the app (Firebase App Distribution)

1. Build: Android Studio → **Build → Generate App Bundles or APKs → Generate APKs**
   with the **release** variant. The file is
   `app/build/outputs/apk/release/app-release.apk`.
2. Firebase console → **App Distribution** → drag in the APK → add both testers'
   emails → **Distribute**.
3. Each person opens the invite email on their phone and follows the steps to
   install.

**Updates:** raise `versionCode` by 1 in `app/build.gradle.kts`, build the release
APK again, and upload it to App Distribution. Your partner gets an email and
installs it over the old one. Photos, Memories and pairing are kept.

## Secrets (all git-ignored, never commit or share)

Git ignores these, but GitHub's "upload files" web page does not. Never drag the
project folder onto it.

- `app/google-services.json`: Firebase project config.
- `fcm-sender.json`: the push-only service account key.
- `firestore.private.rules`: optional, your own copy of the rules with your real
  emails in it. The public `firestore.rules` only has example addresses.
- `twogether-release.jks` + `keystore.properties`: the release signing key and
  its password. **Back both up somewhere private.** Without them you can't
  publish an update that installs over the current app.

## Cost

Auth, Firestore, Cloud Messaging and App Distribution are all on the free Spark
plan, and usage is tiny (≤16 photos a day, deleted daily, against 50k reads a
day and 1 GiB stored). Spark has no billing account, so nothing can be charged.

## Licence

[MIT](LICENSE): use, change and share it freely, with no warranty.
