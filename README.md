# 🎵 Music Tab for Telegram Android

Telegram already carries a lot of people's music in channels, groups and Saved Messages. This patch adds a **Music** tab that turns those songs into a library, with playlists you can share, edit together and listen to in sync — with real people and real groups, on today's Telegram.

![The Music tab, a shared playlist with four people listening together, and the same playlist in the dark theme](screenshots/music-tab.png)

*The songs and people in the pictures are invented; the group chat further down is a real one.*

## How it works

1. **Music takes the Settings tab's place** in the bottom bar, in both layouts Telegram uses: News, Chats, Music and Profile for Premium users who have the News tab, and Chats, Contacts, Music and Profile for everyone else. Settings stays complete one tap away on the Profile tab, and a one-time hint says so.
2. **The Music tab** shows All, Playlists, Artists and Albums, with search; on All, the playlists and artists sit on shelves with **Show all** beside them. **Add** brings songs in from chats and channels, songs friends shared, Saved Messages or files on the phone. Chat songs come from Telegram's own music search (`messages.search` with `inputMessagesFilterMusic`), and Music keeps a link to each original message, so nothing is uploaded again. **Shared by friends** lists every song people sent you in private chats, newest first, with who sent it (`messages.searchGlobal` with `users_only`); search finds songs by the friend's name too. Channel ads that music channels stamp into the artist tag ("Join @channel …") are not shown as artists.
3. **A playlist opens with the song's cover across the top half** and its songs below. The cover runs behind the header and melts into its own colour towards the controls, the way Telegram opens a profile photo wide. The title, the seek bar and five round controls (back 10 s, previous, play/pause, next, forward 10 s) sit on it. The members float over it with their Telegram photos, and a green ring means that they're listening. The tracklist starts at half height: tap a song to play it, drag a song's handle to reorder.
   - **Words stay readable on any cover.** The app works out from the picture how much to darken it, so white text keeps a contrast of at least 4.5:1, and a dark cover keeps its colours. Behind the header the cover is soft, so writing on it doesn't mix with the playlist's name.
   - **Every song has a picture of its own.** Songs without a cover get a drawn one, made from their title and artist, the same on every phone. So do songs that all carry their channel's logo instead of a cover.
   - **Sideways,** the player and the songs stand next to each other.
   - **The tracklist rises over the player** when you scroll the songs, or drag or tap its header. It stops just under the player's buttons, and only goes as far as its songs need, so a short playlist stays put.
   - **While it's raised,** a small play button sits in its header.
   - **To bring the player back,** scroll back past the first song or press Back.

   <p>
     <img src="screenshots/playlist-before.png" width="32%" alt="A shared playlist before playing: its members float around its emoji, and three of them are listening">
     <img src="screenshots/playlist-raised.png" width="32%" alt="The tracklist raised over the player, with a small pause button in its header">
     <br>
     <img src="screenshots/playlist-sideways.png" width="65%" alt="The phone held sideways: the player on the left, the songs on the right, in the dark theme">
   </p>

4. **Playback is the app's own `MediaController`**, so the music bar in chats, the notification and background playback all keep working.

<p>
  <img src="screenshots/add-music.png" width="32%" alt="The Add music sheet: chats and channels, songs shared by friends, Saved Messages or files on this phone">
  <img src="screenshots/add-from-phone.png" width="32%" alt="Picking songs from the phone; songs that are in Music already are marked">
  <img src="screenshots/group-chat.png" width="32%" alt="The playlist's group chat: the pinned card, the songs and a Listening Together line">
</p>

### Sharing, on real groups

Telegram has no server API for shared playlists yet, so a shared playlist lives in a **group chat**:

- **Add member** on a playlist makes a group for it (or **Share to group** uses one of your groups), and the people are added with Telegram's own add-members screen. The playlist's members are the group's members.
- **Every member can add songs and people**, as in an ordinary Telegram group, unless the owner restricts it in the group's permissions. (Supergroups made through the API forbid members to add people by default, so the app turns that on for the groups it makes.) If Telegram refuses an addition, the app says why.
- **The playlist's songs are the group's music.** Songs are forwarded into the group, so nothing is uploaded again and the source channel is credited. A song a friend sent in a private chat is forwarded without their name, so that chat stays private. Anyone can add a song from any Telegram app by forwarding it to the group.
  - **Files from the phone** are uploaded once, by Telegram's own sending queue.
  - **No song gets lost or posted twice on the way,** also when the connection drops or the app is closed in the middle: what's left is posted when Telegram starts again. A song that the group or its own chat doesn't let through stays in the playlist on that phone, marked as such, and can be posted again from its menu. A channel that forbids forwarding is respected.
  - **Deleting or leaving the group** happens in its chat, as for any group. Songs the group never got stay in a playlist on your phone.
- The Music tab keeps three kinds of small **control messages** in the group, sent once and then edited in place. Their data rides in a `tg://music` link, and `#sharedplaylist` lets the app find them with Telegram's search:
  - a **card**, pinned, that marks the group as a playlist;
  - the **order**: each member who reorders keeps one message with the whole order, and the newest wins;
  - **Listening Together**: a session has no fixed host. **Anyone in it can play, pause, seek or skip for everyone.** Whoever does keeps one message with the session clock (song, position, playing, time); the newest clock wins, everyone else follows it, and a short note says who changed the song. Listeners who have not touched the controls yet react to the session message with 🔥, so everyone sees who is listening. Whoever leaves keeps their last state, so the others carry on from it.
    - **Every phone lands on the same point.** The phones go by Telegram's clock, not their own, and measure how long their own player takes to start or jump. One that's a moment behind or ahead plays 3% faster or slower until it's back, so nobody hears a jump. Songs start at their beginning in a session, long recordings too: Telegram otherwise resumes those where each phone last stopped them.
    - **One person's call doesn't stop the music for the others.** A call, unplugged headphones or another app's sound pauses only that phone. The others go on, and the phone joins them where they are when it's over.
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

The APK is `TMessagesProj_App/build/intermediates/apk/afat/debug/app.apk`. Its package is `org.telegram.messenger.beta`, so it installs next to the official app instead of replacing it: copy it to the phone and open it, or use `adb install -r app.apk`. The first build compiles Telegram's native code, about 25 minutes per ABI on an 8-core laptop; later builds take about 5 minutes.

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

Tested on the emulator with a real group, made by the app for this and deleted afterwards:
- Songs from a channel and files from the phone, posted once and in the playlist's order.
- Songs added offline and posted when the connection came back.
- The app closed by force at the worst moments of posting: nothing was lost, and nothing was posted twice.
- A song missing from its channel, which stays on the phone, marked.
- Removing (with undo), reordering, renaming, and a short Listening Together, also one that ended because the app was closed.
- Deleting the group itself.

Tested on the emulator only, with a simulated second person, for the latest changes:
- A phone that joins, follows or leads stays within about 0.1 s of the session, also 10 minutes in and across song changes.
- A call and unplugged headphones pause only that phone, and it comes back to the same point as the others.
- The playlist screen upright, sideways, on a tablet, in a low split-screen window, and in light and dark mode.

## What the patch changes

| File | Lines | Change |
| --- | --- | --- |
| `ui/MainTabsActivity.java` | +75 −13 | Music in the Settings tab's place in both tab layouts, using Telegram's existing Music tab icon; the "Settings moved to Profile" hint; songs still waiting to be posted go on when the app starts |
| `ui/LaunchActivity.java` | +11 | `tg://music` links in chats open the playlist in Music, joining a session |
| `messenger/MediaController.java` | +240 −17 | A list played in its own order, whatever the player's shuffle and order settings, that follows reordering without restarting the song; exact starts and a slightly faster or slower pace for Listening Together; telling a pause by a call or unplugged headphones from the user's own |
| `MusicPlayerReceiver`, `MusicPlayerService`, `VoIPService`, `AudioPlayerAlert`, `FragmentContextView`, `VideoPlayer` | +17 −6 | Small hooks for that: which pauses are interruptions, no speed setting while listening together |
| `res/values/strings.xml` | +157 | The feature's English strings |
| `TMessagesProj/build.gradle`, `TMessagesProj_App/build.gradle` | +5 −3 | `-PeverydayBuild`: a build for daily use, not debuggable and without logs |
| `messenger/music/` (8 new files) | 6,236 | `MusicCloud` (sharing on groups: control messages, discovery, sessions, member rights), `MusicPosting` (songs on their way to the group), `MusicLibrary` (library and playlists), `MusicPlayer` and `MusicPace` (playback, and keeping phones on the same point), `MusicSync`, `MusicRanks`, `MusicSearch` |
| `ui/Music/` (17 new files) | 7,399 | The Music tab, the playlist screen with its stage, member bubbles and rising tracklist, covers (drawn, cleaned and soft ones), the song picker (chats, friends, Saved Messages, the phone), the Add sheet, the new playlist dialog, artist and album pages |
| `src/test/.../` (7 new files) | 1,062 | 53 JUnit tests: ranks, sync and pace, search, the library, posting, the control messages (including damaged or hostile ones) and readable text on covers. Run them with `./gradlew :TMessagesProj:testDebugUnitTest --tests "org.telegram.messenger.music.*" --tests "org.telegram.ui.Music.*"` |

In all, 44 files and about 15,200 lines. The changed and new Java files are also included under [`TMessagesProj/`](TMessagesProj) for browsing; the strings and Gradle changes are in the patch.

## Limits

- A shared playlist needs a group, and the control messages show in it as short lines. A server API would hide them, keep presence without reactions and allow playlists without a group.
- On a slow connection a phone needs longer to load a song, and catches up once it has. A phone that has a session message refreshes it every 4 minutes; a session message left alone for 12 minutes no longer counts.
- Some earbuds send "pause" when they're taken out. That looks like the user's own pause, so it pauses the music for everyone.
- Two people pressing at the same moment: the later press wins and the earlier one is undone.
- Everyone in a session needs the same build of the app; earlier builds can pick a different next song. Builds before the build marker show as older.
- Members can edit a control message for 48 hours; after that the app posts a new one.
- If you turned on the Calls tab, it keeps the third place and Music is hidden, as Settings was.
- The strings are English only.

## License

Source code and patch are available under [GPL-2.0-or-later](LICENSE), like Telegram for Android. Telegram and its existing artwork are credited to their respective owners.
