# 🎵 Music Tab for Telegram Android

Telegram already carries a lot of people's music in channels, groups and Saved Messages. This patch adds a **Music** tab that turns those songs into a library, with playlists you can share, edit together and listen to in sync — with real people and real groups, on today's Telegram.

![The Music tab and a shared playlist in Telegram for Android](screenshots/music-tab.png)

## How it works

1. **Music takes the Settings tab's place** in the bottom bar, in both layouts Telegram uses: News, Chats, Music and Profile for Premium users who have the News tab, and Chats, Contacts, Music and Profile for everyone else. Settings stays complete one tap away on the Profile tab, and a one-time hint says so.
2. **The Music tab** shows All, Playlists, Artists and Albums, with search; on All, the playlists and artists sit on shelves with **Show all** beside them. **Add** brings songs in from chats and channels, songs friends shared, Saved Messages or files on the phone. Chat songs come from Telegram's own music search (`messages.search` with `inputMessagesFilterMusic`), and Music keeps a link to each original message, so nothing is uploaded again. **Shared by friends** lists every song people sent you in private chats, newest first, with who sent it (`messages.searchGlobal` with `users_only`); search finds songs by the friend's name too. Channel ads that music channels stamp into the artist tag ("Join @channel …") are not shown as artists.
3. **A playlist opens with the player on top and its songs below.** The player has a round play/pause button, seek back and forward 10 s, previous and next, and the members floating around the cover with their Telegram photos. The tracklist starts at half height: tap a song to play it, drag a song's handle to reorder.
   - **The tracklist rises over the player** when you scroll the songs, or drag or tap its header. It stops just under the player's buttons, and only goes as far as its songs need, so a short playlist stays put.
   - **While it's raised,** a small play button sits in its header.
   - **To bring the player back,** scroll back past the first song or press Back.
4. **Playback is the app's own `MediaController`**, so the music bar in chats, the notification and background playback all keep working.

<p>
  <img src="screenshots/add-music.png" width="32%" alt="The Add music sheet: chats and channels, songs shared by friends, Saved Messages or files on this phone">
  <img src="screenshots/add-from-phone.png" width="32%" alt="Picking songs to add">
  <img src="screenshots/group-chat.png" width="32%" alt="The playlist's group chat: the pinned card, the songs and a Listening Together line">
</p>

### Sharing, on real groups

Telegram has no server API for shared playlists yet, so a shared playlist lives in a **group chat**:

- **Add member** on a playlist makes a group for it (or **Share to group** uses one of your groups), and the people are added with Telegram's own add-members screen. The playlist's members are the group's members.
- **Every member can add songs and people**, as in an ordinary Telegram group, unless the owner restricts it in the group's permissions. (Supergroups made through the API forbid members to add people by default, so the app turns that on for the groups it makes.) If Telegram refuses an addition, the app says why.
- **The playlist's songs are the group's music.** Songs are forwarded into the group, so nothing is uploaded again and the source channel is credited. A song a friend sent in a private chat is forwarded without their name, so that chat stays private. Anyone can add a song from any Telegram app by forwarding it to the group.
- The Music tab keeps three kinds of small **control messages** in the group, sent once and then edited in place. Their data rides in a `tg://music` link, and `#sharedplaylist` lets the app find them with Telegram's search:
  - a **card**, pinned, that marks the group as a playlist;
  - the **order**: each member who reorders keeps one message with the whole order, and the newest wins;
  - **Listening Together**: a session has no fixed host. **Anyone in it can play, pause, seek or skip for everyone.** Whoever does keeps one message with the session clock (song, position, playing, time); the newest clock wins, everyone else follows it within about a second, and a short note says who changed the song. Listeners who have not touched the controls yet react to the session message with 🔥, so everyone sees who is listening. Whoever leaves keeps their last state, so the others carry on from it.
    - **Every phone lands on the same song:** a session plays the playlist in its own order, whatever shuffle or order is set in the app's player. The newest clock keeps deciding what plays even if its author's phone goes quiet; quiet phones only stop counting as listeners.
    - **Small differences don't take over the session.** A phone whose copy of a song ends a moment early waits for the others, instead of taking over.
    - **A session message Telegram refuses** (too many edits at once, slow mode) is sent again after the wait.
    - **Every session message says which build of the app sent it**, and the player names anyone on an older or newer build, so everyone can update.
- **Reactions** on the song playing are real Telegram reactions on its message in the group.
- Other members' copies of the app find the playlist in their groups and show it in Music. Tapping a playlist's link in the chat opens it in Music.
- People on the official app see an ordinary group: the songs, the pinned card and a readable line for each session or reorder.

The logic a server would also need is in plain, tested Java: the session clock math, drift correction, and conflict-free ordering with fractional ranks, ported from the [web prototype](https://github.com/amchirfaa-tech/telegram-music-feature). Its [`docs/music-api.tl`](https://github.com/amchirfaa-tech/telegram-music-feature/blob/main/docs/music-api.tl) proposes the MTProto API that would replace the control messages.

This is an unofficial concept for Telegram's [@designers](https://t.me/designers) channel.

## Try it

Apply [`music-tab.patch`](music-tab.patch) to [Telegram-Android](https://github.com/TelegramMessenger/Telegram-Android) at the base commit `4a0740dc` (version 13.4.6), then follow the [upstream build requirements](https://github.com/TelegramMessenger/Telegram-Android#compilation-guide): Android Studio 2025.1.4 or newer, SDK 36, NDK 27.2.12479018 and CMake 3.22.1.

```sh
git clone --recursive --shallow-submodules https://github.com/TelegramMessenger/Telegram-Android.git
cd Telegram-Android
git fetch --depth 1 origin 4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7
git checkout 4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7
git submodule update --init --recursive --depth 1
git apply /path/to/music-tab.patch
```

Put your own `api_id` and `api_hash` from [my.telegram.org](https://my.telegram.org) in `TMessagesProj/src/main/java/org/telegram/messenger/BuildVars.java`, as the upstream guide says. Then build for one ABI: `arm64-v8a` for a phone, `x86_64` for an emulator.

```sh
./gradlew :TMessagesProj_App:assembleAfatDebug -Pandroid.injected.build.abi=arm64-v8a -Pandroid.injected.testOnly=false
```

The APK is `TMessagesProj_App/build/intermediates/apk/afat/debug/app.apk`. Its package is `org.telegram.messenger.beta`, so it installs next to the official app instead of replacing it: copy it to the phone and open it, or use `adb install -r app.apk`. The first build compiles Telegram's native code, about 25 minutes per ABI on an 8-core laptop; later builds take 2 to 4 minutes.

**For everyday use,** add `-PeverydayBuild`:
- The app isn't debuggable, so a computer on USB can't read its data, the login included.
- Telegram's debug mode and logs are off, and logs left by an earlier test build are deleted.
- It keeps the same package and test signing key as the test build, so it installs over it and keeps you signed in.

**On Windows**, upstream ships no `gradlew.bat`, so run the wrapper with Java directly. If the clone's path contains a space, map it to a drive letter first:

```powershell
subst T: "C:\path\to\Telegram-Android"
cd T:\
java -classpath gradle\wrapper\gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :TMessagesProj_App:assembleAfatDebug -Pandroid.injected.build.abi=arm64-v8a -Pandroid.injected.testOnly=false
```

**Signing in.** Sign in with your normal account. Debug builds also offer Telegram's [test servers](https://core.telegram.org/api/auth#test-accounts), but when this was tested in December 2026 they rejected the documented login codes. To try Listening Together, sign in on two phones (or add your second account in the app's account switcher), share a playlist with that account, and tap **Listen together** on one phone and **Join** on the other. Either phone then controls the music for both.

Tested with real accounts on an Android 14 emulator and an Android phone:
- songs from Saved Messages and a public music channel;
- a playlist shared with a second account, and found again from its group alone;
- reordering and reactions;
- a session started on the emulator and joined from the phone. The phone skipped a song and the emulator followed, and the other way round.
- The second account, a plain member, added a third person to the group from the phone.
- Every Music screen in light and dark mode, including a 29-song playlist, with no crash logged.
- A three-person session on three phones: once everyone ran this build, all three stayed on the same song and point.
- Songs shared by friends, found from private chats with the sender's name, and found by search on that name.

## What the patch changes

| File | Lines | Change |
| --- | --- | --- |
| `ui/MainTabsActivity.java` | +65 −13 | Music in the Settings tab's place in both tab layouts, using Telegram's existing Music tab icon; the "Settings moved to Profile" hint |
| `ui/LaunchActivity.java` | +11 | `tg://music` links in chats open the playlist in Music, joining a session |
| `messenger/MediaController.java` | +76 −6 | `setPlaylistInOrder` and `updatePlaylistInOrder`: play a list in its own order, whatever the player's shuffle and order settings, and follow reordering without restarting the song |
| `res/values/strings.xml` | +151 | The feature's English strings |
| `TMessagesProj/build.gradle`, `TMessagesProj_App/build.gradle` | +5 −3 | `-PeverydayBuild`: a build for daily use, not debuggable and without logs |
| `messenger/music/` (6 new files) | 4,396 | `MusicCloud` (sharing on groups: control messages, discovery, sessions, member rights), `MusicLibrary` (library and playlists), `MusicPlayer` (playback and shared control of a session), `MusicRanks`, `MusicSync`, `MusicSearch` |
| `ui/Music/` (13 new files) | 5,971 | The Music tab, the playlist screen with its stage, member bubbles and rising tracklist, the song picker (chats, friends, Saved Messages, the phone), the Add sheet, the new playlist dialog, artist and album pages |
| `src/test/.../music/` (4 new files) | 488 | 28 JUnit tests: ranks, sync (including the session's state when its author goes quiet), search, the control messages (including damaged or hostile ones) and artist cleanup. Run them with `./gradlew :TMessagesProj:testDebugUnitTest --tests "org.telegram.messenger.music.*"` |

In all, 29 files and about 11,200 lines. The changed and new Java files are also included under [`TMessagesProj/`](TMessagesProj) for browsing; the strings and Gradle changes are in the patch.

## Limits

- A shared playlist needs a group, and the control messages show in it as short lines. A server API would hide them, keep presence without reactions and allow playlists without a group.
- Listening Together keeps members within about a second, using the phones' network clocks. A phone that has a session message refreshes it every 4 minutes; a session message left alone for 12 minutes no longer counts.
- Two people pressing at the same moment: the later press wins and the earlier one is undone.
- Everyone in a session needs the same build of the app; earlier builds can pick a different next song. Builds before the build marker show as older.
- Members can edit a control message for 48 hours; after that the app posts a new one.
- If you turned on the Calls tab, it keeps the third place and Music is hidden, as Settings was.
- The strings are English only.

## License

Source code and patch are available under [GPL-2.0-or-later](LICENSE), like Telegram for Android. Telegram and its existing artwork are credited to their respective owners.
