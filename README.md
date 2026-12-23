# Feener

Feener is an Android app that messages your TikTok friends once a day, in the background, to keep your streaks alive.

It is a fork of [TiktokStreakSaver](https://github.com/Jon2G/TiktokStreakSaver) by Jon2G. Version 5 is a complete rewrite in Kotlin.

## Install

You need Android 7.0 or newer and a TikTok account.

1. Download the APK from the [latest release](https://github.com/eulfn/tiktok-streak-saver/releases/latest).
2. Allow installs from unknown sources, then open the APK.

Updating from 4.x keeps your login, friends, settings and history. Going back to 4.x means uninstalling first, which deletes them, so export your friend list before you try that.

## Use

1. Tap **Log in to TikTok** and sign in.
2. On **Friends**, add TikTok usernames, or exact group names.
3. On **Home**, set the message.
4. On **Profile**, turn on **Run automatically**.
5. Allow the permissions Feener asks for on **Home**. Without them Android may delay or skip runs.

Runs start every 23 hours, or at a fixed time each day. If something fails, Feener tries again an hour later, up to three times a day.

## How it works

```
alarm -> foreground service -> tiktok.com/messages in a hidden WebView -> engine.js -> result -> next alarm
```

- `engine.js` is loaded once per run and goes through the chat list for all friends together.
- Chats are recognised by TikTok's conversation ID, not by nickname. The first run opens chats to learn which ID belongs to which username. Later runs go straight to the right ones, even while TikTok is still loading the list.
- The open chat is checked again right before sending, and a message counts as sent only when TikTok says so. If the outcome is unknown, Feener reports it and does not send again.
- A friend is due based on the hours since their last message, not on the calendar date.

TikTok can change its page at any time. When that breaks something, Feener stops with an error instead of guessing.

## Compared with 4.1.0

The daily run was measured on a real phone (realme RMX3999, Android 16) with 14 friends and about 350 chats, started in the background without sending: one run of 4.1.0, and the median of three of 5.0.0. The rest is from an Android 14 emulator with 20 friends and 50 past runs.

| | 4.1.0 | 5.0.0 |
|---|---|---|
| Daily run | 309 s | 54 s |
| CPU time for that run | 246 s | 75 s |
| Data for that run, up and down | 13.7 MB | 3.5 MB |
| APK | 29.1 MB | 68 KB |
| Installed app | 59.5 MB | 0.2 MB |
| App start | 3.6 s | 1.4 s |
| Memory, home screen | 161 MB | 23 MB |
| CPU while the home screen is idle, 20 s | 350 ms | 0 ms |
| Saved settings and history | 348 KB | 16 KB |

During a run most of the memory and CPU goes to TikTok's own page, which Feener cannot shrink. Feener also waits 3 seconds between friends on purpose, to protect your account.

Burst Mode was removed in version 5.

## Build

You need JDK 17 or newer, Gradle 9.9 and the Android SDK (platform 36).

```bash
gradle :app:testDebugUnitTest :app:assembleRelease
CHROME=chromium node bench/engine-test.mjs           # the engine against a mock TikTok page
CHROME=chromium node bench/engine-test.mjs --bench   # old and new engine side by side
```

`assembleBench` builds **Feener Bench**, which installs next to the real app and never presses send. `bench/run.sh` measures it on a connected phone.

| Path | What it holds |
|---|---|
| `app/src/main/assets/engine.js` | Everything that touches the TikTok page |
| `app/src/main/kotlin/com/fen/loid/StreakService.kt` | One run, from start to notification |
| `app/src/main/kotlin/com/fen/loid/Schedule.kt` | When to run and who is due |
| `app/src/main/kotlin/com/fen/loid/Store.kt` | Saved settings, in the same format as 4.x |
| `app/src/main/kotlin/com/fen/loid/MainActivity.kt` | All screens except login |
| `.github/workflows/android-release.yml` | Tests every push, publishes only `v*` tags |

## Credits

Original project: [TiktokStreakSaver](https://github.com/Jon2G/TiktokStreakSaver) by [Jon2G](https://github.com/Jon2G). Maintained by [@eulfen](https://github.com/eulfn).

## Disclaimer

For educational purposes only. Automated messages can get a TikTok account limited or banned, at any speed. Use it in line with [TikTok's Terms of Service](https://www.tiktok.com/legal/page/global/terms-of-service/en).

## License

MIT. See [LICENSE](LICENSE).
