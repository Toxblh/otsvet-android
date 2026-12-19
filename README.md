# Otsvet for Android

**The phone's side of Otsvet: your calls on your Linux computer.** The computer sees who rings, answers, dials from
your contacts, and with Bluetooth carries the voice.

[Website](https://toxblh.github.io/otsvet/) · [Русский](README.ru.md) · [Linux app](https://github.com/Toxblh/otsvet-linux) · [Protocol](PROTOCOL.md)

<p align="center">
  <img src="https://raw.githubusercontent.com/Toxblh/otsvet/main/img/android-main.png" width="300" alt="Otsvet on the phone">
  <img src="https://raw.githubusercontent.com/Toxblh/otsvet/main/img/en-call-dark.png" width="440" alt="The call on the computer">
</p>

Otsvet is a companion for your phone, in the spirit of KDE Connect; its first job is calls. This app runs on the
phone; on the computer runs [otsvet-linux](https://github.com/Toxblh/otsvet-linux) (`otsvetd`, the call window, the
GNOME extension).

> Otsvet is young (0.1). It works and is tested on real phones; expect rough edges.

## What it does

- **Available to computers**: the phone announces itself on the local network (mDNS `_otsvet._tcp`, TLS on port
  47820). No cloud, no account.
- **Pairing by a code**: a computer that wants in gets a six-digit code shown on the phone (a notification with Deny,
  or a dialog with the app open). Both ends pin each other's certificate; everything is TLS.
- **Per computer, your choice**: nothing, a notification about calls, or the calls themselves: ring, answer,
  decline, hang up, dial, tones, mute.
- **Show who is calling** is a switch of its own: off, a computer hears of "a call", never a number or a name.
- **Contacts and recent calls** go to a computer set to calls, for its dialer, kept there readable only by you.
- **Pair Bluetooth** from one button: the computer becomes the phone's hands-free, and the call's voice plays there.
- Starts with the phone, runs as a foreground service while available.

## Two variants

| | Store | Full |
|---|---|---|
| Calls: ring, answer, decline, dial, tones, mute | ✓ | ✓ |
| The voice over Bluetooth | ✓ | ✓ |
| Caller's name and recent calls from the phone | — (asks for no contacts or call log permission, as store rules want) | ✓ |
| Voice over Wi-Fi through [Shizuku](https://shizuku.rikka.app/) | — | ✓ experimental |

Voice over Wi-Fi takes the call's audio with Android's call audio interception, which needs shell-level access
(Shizuku) and a phone whose modem allows it (Android 13+). It is experimental and off by default; Bluetooth stays the
way the voice goes.

## Install

There is no store release yet. Build it (below) or take an APK from the
[releases](https://github.com/Toxblh/otsvet-android/releases) once there are some. Android 8.0 or newer.

1. Open Otsvet and allow what it asks: phone, call log and contacts (for the caller's number and name),
   notifications (pairing codes), nearby devices (Bluetooth).
2. Switch on **Available to computers**.
3. On the computer: `otsvetctl pair` and type the code the phone shows.
4. Choose **Calls** for that computer, then **Pair Bluetooth** for the voice.

## Building

```sh
./gradlew testStoreDebugUnitTest testFullDebugUnitTest   # the JVM tests of both variants
./gradlew assembleFullDebug                               # a debug APK: ru.toxblh.otsvet.dev, beside a release
./gradlew assembleStoreRelease bundleStoreRelease assembleFullRelease
```

JDK 17 (Gradle fetches one when there is none). The debug build is `ru.toxblh.otsvet.dev` with its own key and
pairings, so it lives beside a release on the same phone.

The protocol is in [PROTOCOL.md](PROTOCOL.md); `protocol/` holds the JSON schemas and examples that both this app's
tests and otsvet-linux's check their messages against.

## Privacy

Numbers and names travel only on a paired TLS connection and never go into a log (a call is logged by its id and
state, a number by its count of digits). Calls, numbers and contacts never leave your network.

The one exception is anonymous error reports, which are on by default. When something fails (a crash, the voice
that did not start), the release builds send the developers' GlitchTip the following: the app version and variant,
Android and the model, the state of calls and the voice, the stack, and the last 200 log lines. Numbers, names, ids
and addresses are taken out of them first. Turn them off on the main screen ("Send anonymous error reports"); a
build without `OTSVET_DSN` sends nothing.

## License

GPL-3.0-or-later.
