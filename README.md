# Feener

Feener is an Android app that messages your TikTok friends once a day, in the background, to keep your streaks alive.

![The home screen at noon, the friends list in the evening and the home screen at night. The colours follow the time of day.](docs/imgs/screens.webp)

It is a fork of [TiktokStreakSaver](https://github.com/Jon2G/TiktokStreakSaver) by Jon2G. Version 5 is a complete rewrite in Kotlin.

## Install

You need Android 7.0 or newer and a TikTok account.

1. Download the APK from the [latest release](https://github.com/eulfn/tiktok-streak-saver/releases/latest).
2. Allow installs from unknown sources, then open the APK.

Updating from 4.x keeps your login, friends, settings and history. Going back to 4.x means uninstalling first, which deletes them, so export your friend list before you try that.

## Use

1. Tap **Log in to TikTok** and sign in.
2. Tap **Find my streaks**. Feener reads your chats and lists everyone you have a streak with, and how long it is. This sends nothing.
3. Switch on who should get a message. Nobody gets one before that. You can also type a name yourself.
4. Choose a time.
5. Allow what Feener asks for. Without it Android may delay or skip runs.

Runs start at the time you chose, or every 23 hours. If something fails, Feener tries again an hour later, up to three times a day.

A streak needs both of you, and Feener can only write for you. So once a day, at 20:00 unless you change it, it looks at your chats and tells you who has not written back yet. It never sends your friends an extra message for that. It also tells you when a streak has ended and until when TikTok lets you restore it.

In your list, a grey flame means that you are still waiting for them: they have not written back since your last message, or nobody has written in the group today. Feener takes a new look when you open it, if the last one is more than 15 minutes old (an hour on mobile data).

Groups are different: there, one message from anyone is enough. A group that is switched on gets a message at the evening check, and only if nobody has written all day.

## How it works

```
alarm -> foreground service -> tiktok.com/messages in a hidden WebView -> engine.js -> result -> next alarm
```

- `engine.js` is loaded once per run and goes through the chat list for all friends together.
- Chats are recognised by TikTok's conversation ID, which holds both accounts' permanent numbers. So a friend can change their username or nickname, and somebody who takes over the old one gets nothing. The name in your list changes along, also for groups, unless you gave them a name yourself. Which username belongs to which chat is read from the chat list, so only your friends' chats are opened, from the first run on. If TikTok ever takes the usernames out of the list, Feener opens chats to find out.
- The open chat is checked again right before sending, and a message counts as sent only when TikTok says so. If the outcome is unknown, Feener reports it and does not send again. The next time it reads your streaks, at the latest in the evening check, it looks into the chat and clears the warning if a message of yours from today is there.
- TikTok counts days, so with a daily time every friend gets one message per calendar day. If you already sent by hand, that day's run leaves them out, unless waiting for the next one could leave out a day. With the 23-hour cycle a friend is due again after half a cycle.
- TikTok's website does not show streaks. Feener counts them itself, from the notes TikTok puts in a chat when a streak reaches a goal, ends or is restored, plus the days since then on which you both wrote. Checked against 171 of those notes, 151 counts were exact and the others 1 to 3 days too low. A streak that has no note yet is listed without a number.
- Reading a chat this way does not mark it as read. The first look at a chat may load older messages; later ones only load what is new.
- Profile pictures of friends and groups are loaded from TikTok once, kept on the phone, and only loaded again when somebody changes theirs. They are not part of Android's backup.

TikTok can change its page at any time. When that breaks something, Feener stops with an error instead of guessing.

## Compared with 4.1.0

The daily run was measured on a real phone (realme RMX3999, Android 16) with 14 friends and about 350 chats, started in the background without sending: one run of 4.1.0, and the median of three of 5.0.0, before it also read the streaks. The rest is from an Android 14 emulator, one version right after the other, with 20 friends and 50 past runs.

| | 4.1.0 | 5.0.0 |
|---|---|---|
| Daily run | 309 s | 54 s |
| CPU time for that run | 246 s | 75 s |
| Data for that run, up and down | 13.7 MB | 3.5 MB |
| APK | 29.1 MB | 0.2 MB |
| Installed app | 59.5 MB | 0.5 MB |
| App start | 1.7 s | 0.8 s |
| Memory, home screen | 160 MB | 31 MB |
| CPU for 10 s with the app open | 0.1 s | 1.4 s |
| CPU for 10 s in the background | 0.08 s | 0 s |
| Saved settings and history | 348 KB | 16 KB |

With the app open, 5.0.0 uses more CPU than 4.1.0, because its picture moves: about 3.3 s in 10 s on the real phone, which has 8 cores. It stops as soon as the app is not in front, and it follows the phone's setting for less motion.

During a run most of the memory and CPU goes to TikTok's own page, which Feener cannot shrink. Feener also waits 3 seconds between friends on purpose, to protect your account.

Burst Mode was removed in version 5.

## Build

You need JDK 17 or newer, Gradle 9.9 and the Android SDK (platform 36).

```bash
gradle :app:testDebugUnitTest :app:assembleRelease
CHROME=chromium node bench/engine-test.mjs           # the engine against a mock TikTok page
CHROME=chromium node bench/engine-test.mjs --bench   # old and new engine side by side
```

Without a signing key in `feener.keystore` the release APK is unsigned and will not install. To try the app, build `:app:assembleDebug` instead. That one installs, but not over a released version.

`assembleBench` builds **Feener Bench**, which installs next to the real app and never presses send. `bench/run.sh` measures it on a connected phone.

| Path | What it holds |
|---|---|
| `app/src/main/assets/engine.js` | Everything that touches the TikTok page |
| `app/src/main/kotlin/com/fen/loid/StreakService.kt` | One run, from start to notification |
| `app/src/main/kotlin/com/fen/loid/Schedule.kt` | When to run and who is due |
| `app/src/main/kotlin/com/fen/loid/Store.kt` | Saved settings, in the same format as 4.x |
| `app/src/main/kotlin/com/fen/loid/MainActivity.kt` | All screens except login |
| `app/src/main/kotlin/com/fen/loid/Streak.kt` | One streak, and who still has to write today |
| `app/src/main/kotlin/com/fen/loid/Theme.kt`, `Scene.kt`, `Flame.kt` | The colours by the clock, the moving picture and the little flame |
| `.github/workflows/android-release.yml` | Tests every push to `main`, publishes only `v*` tags |

## Credits

Original project: [TiktokStreakSaver](https://github.com/Jon2G/TiktokStreakSaver) by [Jon2G](https://github.com/Jon2G). Maintained by [@eulfen](https://github.com/eulfn).

The font is [Nunito](https://github.com/googlefonts/nunito) (SIL Open Font License 1.1), the icons are [Phosphor](https://github.com/phosphor-icons/core) (MIT). The flame was drawn for Feener.

## Disclaimer

For educational purposes only. Automated messages can get a TikTok account limited or banned, at any speed. Use it in line with [TikTok's Terms of Service](https://www.tiktok.com/legal/page/global/terms-of-service/en).

## License

MIT. See [LICENSE](LICENSE).
