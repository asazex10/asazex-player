# NS. Player

A free, open-source Android video gallery and player — browse the videos on your
phone by folder, and play them with gestures, playback-speed control, audio and
subtitle track selection, resume, and Picture-in-Picture.

Built with Kotlin, Android Views/RecyclerView, and Media3 ExoPlayer.
Original name, design, and icon; not affiliated with any other player app.

## Features

- **Gallery** — all device videos from MediaStore, grouped by folder, plus
  "All Videos" and "Recently played" views
- **Thumbnails** loaded asynchronously with an in-memory cache
- **Search** by file name, **sort** by date / name / size, **grid ⇄ list** toggle
- **Player** (Media3 ExoPlayer) with the standard controller and next/previous
  across the current list
- **Gestures** — horizontal swipe to seek, left-side vertical swipe for
  brightness, right-side vertical swipe for volume, double-tap left/right for
  −10s / +10s
- **Playback speed** — 0.5× to 2×
- **Audio & subtitle tracks** — pick embedded tracks when the file has them
- **Resume** — remembers where you stopped in each video
- **Picture-in-Picture** — keep watching in a floating window
- **Dark theme** throughout

## Changelog

- **v5.1** — smoothness + polish: seek always resumes after dragging/tapping
  (end-of-video clamp, escalating seek watchdog), smoother lists/search/
  selection, cleaner player buttons/chips with pressed states. Design and
  layout unchanged.

- **v4.8** — ভিডিওর ভেতরে কথা খোঁজা (search dialogue inside
  videos), design unchanged. Home menu and player More gain
  "কথা খোঁজো": type a Bengali or English line and every match
  is listed with thumbnail, timestamp and the matched words
  highlighted; tapping opens the player at that exact time.
  Dialogue comes from sidecar .srt/.vtt files next to the video
  and embedded text subtitle tracks, indexed in the background
  with progress and cached in app storage ("আবার সূচি বানাও"
  rescans). Honest scope, stated on screen: no AI
  transcription — a video without subtitle text is found by
  title only, and Privacy videos are never indexed.
- **v4.7** — নিজের মতো সাজানো (personalization), opt-in only:
  the default look is identical to v4.6. Settings gains
  "পিছনের ছবি" (pick a gallery photo shown behind the home
  lists under a dark readability overlay, copied into app-private
  storage, removable) and "রঙ বদলাও" (accent colour নীল default /
  সবুজ / লাল / বেগুনি / কমলা for chips, buttons, badges, NEW
  labels, switches and highlights; layout unchanged). Long-press
  a video or photo folder for "ফোল্ডারের ছবি বসাও" (own cover
  picture per folder path, removable). Rename is fixed for
  video/photo/audio (and Privacy): Bengali validation, the
  original extension is always kept, Android 11+ write consent,
  MediaStore update verified by read-back, direct file rename +
  rescan as fallback, and the real final name is reported.
- **v4.6** — Sleep guard + Kids Lock Plus, existing
  design/interface unchanged. "ঘুম পাহারা" (player More list and
  Settings > Player): no camera and no eye detection — the
  proximity sensor (screen covered) and accelerometer (phone
  face-down) pause + dim playback after 5 covered seconds, and
  uncovering resumes automatically or asks first (setting). The
  sleep timer is unchanged. "বাচ্চা লক প্লাস" (Settings, under
  Kids Lock and as a top-level row): the parent sets a separate
  4-digit PIN (salted hash, never exported/synced) and ticks the
  allowed videos and/or whole folders; locked mode lists only
  those, plays only within that list, blocks back and the player
  More menu, hides system bars and requests Android screen
  pinning where available. Exit is a long-press on the top-end
  corner plus the parent PIN (5 wrong tries wait a minute).
  Honest limit: without device-owner control the Home button
  cannot be fully blocked.
- **v4.5** — GIF maker + honest audio extraction, existing
  design/interface unchanged. "GIF বানাও" in the video menu
  (and Privacy item menu, with an outside-Privacy warning)
  opens a Clip-style screen: start slider with frame preview,
  length 2–10 seconds, width 320/480, save + share. The GIF is
  encoded on the phone by a pure-Kotlin GIF89a encoder
  (median-cut palette, LZW, looping, 8 fps, no new library)
  into Pictures/NS Player GIFs. "Convert to MP3" is renamed
  honestly to "MP3 / শব্দ বের করো" with an explanation dialog:
  Android has no MP3 encoder and a reliable pure-Kotlin MP3
  encoder is not feasible, so nothing is faked — a track that
  already is MP3 is saved as a real .mp3, AAC is remuxed
  losslessly as .m4a at original quality, other codecs are
  refused with a plain message.

- **v4.4** — Bengali voice control ("ভয়েস দিয়ে চালাও"),
  existing design/interface unchanged. Entry points: a mic tool
  in the player's existing tool row (also in the player More
  list) and "ভয়েস দিয়ে চালাও" in the home long-press menu.
  Microphone permission is asked only when tapped. Uses
  Android's built-in SpeechRecognizer (free, no paid API),
  asking for bn-BD, then bn, then the phone default, with
  partial results shown in a listening dialog in the existing
  dark style; the player pauses while listening and resumes
  after unless the command says pause/close. Player commands in
  Bengali or common English: চালাও/play, থামাও/pause,
  পরের/next, আগের/previous, শব্দ বাড়াও/কমাও, চুপ/mute,
  জোরে/আস্তে (speed), ১০ সেকেন্ড আগে/পিছে (seek, any number),
  পুরো পর্দা (fullscreen), বন্ধ/close. On the home screen, saying
  a video title searches by that title and saying a folder name
  (e.g. "Camera ফোল্ডার খোলো") opens that folder. Honest
  limits: recognition depends on the phone's speech service —
  on many phones Bengali needs internet and Google's voice
  service, and some phones have no Bengali voice at all; the
  app then shows a plain Bengali message instead of crashing.
  Commands are single spoken phrases, not a conversation.

- **v4.3** — Two videos at once ("দুই ভিডিও একসাথে"), existing
  design/interface unchanged. Entry points: the video menu row
  after "ক্লিপ কাটো" (this video first, then a picker in the
  existing video-row design chooses the second; the same video
  may be picked again), the selection overflow menu when exactly
  two videos are selected (opens split directly), and the player
  More list. Split screen in the same dark shell: portrait
  top/bottom, landscape left/right; each pane has its own
  play/pause, seek bar with time, and speaker button; only one
  soundtrack is audible at a time — tapping a pane brings the
  sound to it and the other pane shows the mute icon; swap
  button trades places keeping positions; close/back stops both.
  Honest limits: two big videos (4K + 4K) can lag or one pane
  can fail on a weak phone because both decode at once (a failed
  pane shows a message, the other keeps playing); the second
  video comes from the gallery list, so a Privacy video can be
  first (from the player) but not picked as second.

- **v4.2** — Video clip cutting ("ক্লিপ কাটো"), existing
  design/interface unchanged. Entry points: the video menu row
  that used to open the typed-time Cut dialog, the player grid
  menu Cut cell (previously saved a frame), and the Privacy item
  menu for videos. Clip screen in the same dark shell: preview
  player, start/end sliders with times, play-the-selection,
  clip duration, blue save button with progress, share after
  save. Saving remuxes with MediaExtractor/MediaMuxer (no
  re-encode, fast, free) into Movies/NS Player Clips as a new
  MP4; the original is untouched. Honest limits: the real start
  snaps to the keyframe at or before the chosen start, so a clip
  can begin a little earlier; codecs the MP4 muxer cannot hold
  (some MKV/AVI tracks) fail and save nothing; a clip cut from
  Privacy is saved in the gallery, outside Privacy, and the
  screen warns before saving.

- **v4.1** — Two added tools, existing design/interface unchanged:
  "একই ফাইল দুইবার" (duplicate finder: same-size MediaStore
  candidates across videos/photos/audio are sample-hashed then
  fully hashed, identical files listed in groups with thumbnails,
  size, paths and total wasted space; nothing pre-checked, newest
  copy suggested as keeper, a group can never be fully selected,
  delete only after confirm + system delete consent) and
  "জায়গা কত বাকি" (storage view: phone total/free/used bar and
  per-folder media sizes biggest first, tap a folder to open it).
  Entry points: home long-press menu and Settings rows.

- **v4.0** — Camera glyph only on the real Camera folder (DCIM and
  others plain). Red folder badge is unseen-only: recent/resume
  history is merged into the watched set on every start (not just
  the first v3.3 run), watching stores id + path keys and persists
  immediately, next/prev counts as recent. Long-press a folder or
  Settings > List > "সব ভিডিও দেখা হয়েছে ধরো" marks videos watched
  and clears NEW labels / red badges.

- **v3.9** — Reference-video system: selection mode with top bar
  (X, "1 / 26 Selected", play, info, 3-dot with Select all / Invert /
  Share / Properties) and bottom toolbar (select-all, Move, Copy,
  Add to Playlist, Lock in Private / Restore in Privacy, Rename,
  Delete); selected rows highlighted blue-grey with a check circle
  on the thumbnail and a cyan title. Move/Copy open a destination
  screen (Move/Copy title, "1 item selected" strip, Phone Storage
  breadcrumb into sub-folders, folder rows with sub-folder counts,
  "No Folders" empty state, CREATE new folder, blue MOVE HERE /
  COPY HERE button, Privacy as a top-level entry) with a "Moving
  items" progress dialog (green bar, %, Cancel) and "1 Item Moved."
  toast; verified copy and CUT-source rules unchanged. Mini audio
  bar at the bottom while music plays in the background (artwork,
  "Title - Artist", play/pause, playlist queue, tap opens the
  player, swipe/✕ stops). Folder-picker list cached for speed.
- **v3.8** — Copy / Cut / Paste everywhere (video folders + list,
  Photos, Music, Privacy): long-press multi-select with checkmarks,
  Select All and a count bar, single-file Copy/Cut in each item's
  menu, paste bar + destination folder picker (gallery + Privacy
  folders + new folder), progress with n-of-total and Cancel, name
  conflict dialog (rename "name (1)" / skip / replace), every copy
  verified by size + SHA-256, CUT deletes the source only after
  verification (system delete consent on Android 11+; declining
  keeps both copies and says so in Bengali). Dedicated music screen
  for audio (album art, title/artist/album, seek, prev/next,
  shuffle, repeat off/all/one, speed, sleep timer, background +
  lock-screen controls). Speed pass: no per-file disk stat in
  gallery/photo lists, MediaStore-generation list cache, thumbnail
  disk cache, precomputed folder badges, one settings instance,
  preloaded resume map, Privacy outside-check cache + single folder
  scan, DiffUtil in Privacy, deferred admin sync.
- **v3.7** — Video fills the whole screen by default (no empty band on
  top); Privacy move removes the leftover blank entry outside (picker
  document URIs resolve to their MediaStore row, orphan rows are
  cleaned, broken rows are never listed, lists reload when media
  changes); Restore verifies the file is really visible in the gallery
  before removing the vault copy and explains failures in Bengali;
  speed pass (one vault scan per refresh, search debounce, thumbnail
  failure cache, reload only when MediaStore generation changes).
- **v3.6** — Privacy gets the home interface (folder rows with red
  unseen badges, Videos/Photos/Music/Files chips, search, sort, video
  rows with duration/NEW/3-dot menu, photo grid, play FAB). True-move
  now verifies the original is really gone after deletion and offers
  "delete again" in Bengali instead of silently leaving a copy; old
  copy-hidden files whose original is still in the gallery are flagged
  with a "বাইরের কপি মুছো" cleanup. Player spacing matched to the
  reference screenshot (2-line title, HW, tool row, elapsed/seek/
  remaining, lock/prev/play/next/resize/PiP).

- **v3.5** — Home rows compacted to the preview proportions (60dp rows,
  58x44dp folders, 20dp badge, 38dp chips, 56dp FAB) so about 10 folders
  fit like the reference; seek fix: dragging the seek bar (or swipe /
  double-tap seek) now restores playing afterwards, with a watchdog that
  re-prepares once if a seek leaves the player buffering.
- **v3.4** — Home design fix matched to the reference screenshot:
  spaced top-bar icons, folder silhouette with a clear tab, chip glyphs,
  denser folder rows (~9-10 on screen), badge straddling the folder.

- **v3.3** — NEW means unseen: a video keeps its pink NEW label and counts
  into its folder's red badge until watched once (3s of playback), then
  both drop; recent/resume videos migrate as watched. White video titles,
  last-played folder name cyan, clear person+gear profile icon, home
  proportions matched to the reference screenshots.

- **v3.2** — Screenshot-matched design (original icons, Share not MXShare):
  home chips Music / Privacy / Share / Video Playlist / Photos, slate
  View/Sort dialog, cyan video titles, profile cards; Private Folder
  optional 4-digit PIN unlock (salted hash, password fallback).

- **v3.1** — Interface aligned to the owner's reference video (original
  design/icons, Share not MXShare): home chips Music / Photos / Privacy /
  Share / Video Playlist, flat grey folder rows with red new badges and
  cyan last-played folder, pink NEW labels in video lists, View/Sort
  dialog (view mode, layout, 10 sort modes, oldest/newest, fields,
  advanced), profile page (File Transfer, Private Folder, Video
  Playlists, Network Stream URL playback, Media Manager, WhatsApp
  Status Saver, App Theme, Settings, Legal, Help; Local Network and
  Cloud Drive show an honest not-available message), Settings reorganised
  into List / Player / Decoder / Audio / Subtitle / General /
  Development / App Language pages, player top bar (back, title, HW,
  3-dot), collapsed/expanded labelled tool row, 3-dot icon grid with
  More page (Tools/Delete/Rename/Lock/Settings/Help/FAQ/updates/bug
  report/about), decoder radio dialog, lock showing only a small lock
  icon, big centre resize/zoom labels, PiP permission dialog.

- **v3.0** — Privacy Vault is now a true move: hiding a photo, video or
  any file copies it into the vault, verifies the copy (size + SHA-256),
  then deletes the original from MediaStore (permanent delete with the
  system consent dialog on Android 11+), so no other gallery or player
  can see it. Declining deletion rolls the vault copy back and says so
  in Bengali; keeping the original is an explicit copy choice. Restore
  writes the file back (original folder when possible) and verifies it
  before removing the vault copy. The vault picker accepts any file type.

- **v2.9** — Settings screen (gear/profile menu → Settings), structured
  like MX Player's with NS. Player's own design; nothing existing changed
  and every default is the old behaviour. Sections: List (floating Play
  button on/off, 'New' badge period 3/7/14/30 days, default List/Grid,
  hide a folder by long-press and unhide it here), Player (Resume
  ask/always/never, Background Play, Picture-in-Picture on/off, default
  orientation and aspect ratio, brightness/volume/seek/double-tap
  gestures on/off, fast-seek 5/10/15/30s, Kids Lock with long-press
  unlock), Decoder (default HW/HW+/SW), Audio (Volume Boost up to 200%
  via LoudnessEnhancer, preferred audio language, fade on seeking),
  Subtitle (on/off by default, text size/colour/background, preferred
  language), General (theme dark navy/black/blue, Quit button in the
  home menu, Export/Import settings as a JSON file, Admin Panel and
  About links)

- **v2.8** — Real icons: coloured tile icons for Music / Photos /
  Privacy / Share / Videos chips, a layered amber folder with paper
  peeking out, a detailed camera badge on the Camera/DCIM folder,
  avatar + gear profile icon, and polished search / view-toggle /
  play / pause / previous / next / more icons. No feature changes.


- **v2.7** — Home interface redesigned to the owner's reference:
  very dark navy background, large bold "Folders" title with search /
  view-toggle / profile-settings icons, scrollable pill chips
  (Music, Photos, Privacy, Share, Videos), flat grey folder rows with
  name + "N videos" count and camera glyph on the Camera folder, and a
  big blue circular play button. Photos folders match the same style.

- **v2.6** — Photos section: a separate **Photos** chip opens a section
  showing only photos — photo folders (cover, name, count) plus
  **All Photos**, then a fast thumbnail grid. Full-screen viewer with
  swipe left/right, pinch zoom + pan, double-tap zoom, share, lock in
  Private Folder, set as wallpaper, properties and delete; GIFs animate
  on Android 9+. Photo permission (READ_MEDIA_IMAGES) is asked only when
  Photos is opened; denying it leaves videos working. Admin sync now
  also includes photo folder/file names and counts (metadata only).

- **v2.5** — Admin Sync ready to use: owner's Firebase project
  (`ns-player-admin`) baked into app + web panel, no per-phone setup
  typing. Install v2.5, create admin account on main phone, send Admin
  UID to finish Firestore rules, accept consent on each phone.
  Metadata only; never file contents, never any password/hash.

- **v2.4** — Admin Panel / admin registry (opt-in): each phone keeps its own
  Privacy Gmail; after accepting a clear Bengali consent notice on that
  phone, it registers its metadata (model, vault Gmail, folder/file names,
  counts, sizes, dates — never file contents, never any password/hash) in
  the owner's Firebase registry. Only the admin account (main phone or the
  web panel `docs/NS-Player-Admin-Panel.html`) can list all phones and
  browse a phone's synced folders/files. Needs a one-time free Firebase
  setup (`docs/ADMIN-SETUP-BN.md`, rules in `docs/firestore.rules`); until
  configured, the app works fully offline as before. Adds the INTERNET
  permission, used only for this opt-in sync.

- **v2.3** — plays every resolution (240p–4K, no size/bitrate cap; decoder
  fallback plus a one-time software-decoder retry when the hardware decoder
  rejects a file — smooth 4K still depends on the phone). More containers
  (mkv/webm/ts/mov/avi/flv/wmv) now appear in the gallery. Privacy Vault:
  first time Gmail + password twice, after that password only; create
  folders inside the vault and organize hidden files in them (move, rename,
  delete folder keeping or deleting its files). Existing vault accounts and
  hidden files keep working.
- **v2.2** — pinch to zoom the playing video (50%–400%, centered on your
  fingers) with a percentage indicator; drag to pan while zoomed; the
  resize button or a new video resets zoom to fit.
- **v2.1** — startup/install hardening: background-play media controls can
  never crash the app; they degrade gracefully if unavailable.
- **v2.0** — smoother seeking (keyframe-tolerant) and lock-screen media
  controls (seek bar, close/previous/play-pause/next) with Background Play.
- **v1.9** — clean outline icons, thin seek bar, speed improvements.

## Download the APK

No Play Store needed — the APK is built for free by GitHub Actions.

**Option 1: Releases (easiest)**

1. Open the **Releases** section of this repository.
2. Download `app-debug.apk` from the latest release.

**Option 2: Actions artifact (latest build from `main`)**

1. Open the **Actions** tab of this repository.
2. Open the most recent successful **Build APK** run.
3. Download the `ns-player-debug-apk` artifact (a zip containing the APK)
   and unzip it.

## Install

1. Copy/open the APK on your Android phone (Android 8.0 / API 26 or newer).
2. Tap the APK. Android will ask to allow installs from your browser/file
   manager — allow it ("Install unknown apps"), then tap **Install**.
3. Open **NS. Player** and grant the video permission when asked.

## Permissions

| Permission | Why |
|---|---|
| `READ_MEDIA_VIDEO` (Android 13+) / `READ_EXTERNAL_STORAGE` (Android 12 and below) | List and play the videos stored on your device |
| `WAKE_LOCK` | Keep the CPU awake while a video is playing |

The app has no internet permission, no ads, and no tracking. Your videos never
leave your phone.

## Building from source

Requirements: JDK 17 and the Android SDK (platform 35). This project
intentionally ships without a Gradle wrapper jar; use any Gradle 8.9+ install:

```bash
gradle assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Every push to `main` also builds the APK in GitHub Actions, and pushing a
`v*` tag (for example `v1.0`) publishes the APK to a GitHub Release.

## Limitations

- Playback uses Android/Media3 codecs, so a few formats or audio codecs
  (some MKV/HEVC/DTS files, for example) may not play on every device.
- External `.srt`/`.vtt` subtitles can be attached from the Subtitle panel
  while a video is playing; they are not auto-loaded from the folder yet.
- The APK from Actions/Releases is a debug build signed with the debug key —
  fine for personal use and sharing, not for the Play Store.

## বাংলা সংক্ষেপে

**NS. Player** হলো ফোনের ভিডিও দেখার জন্য একটি ফ্রি Android অ্যাপ।
ফোল্ডার অনুযায়ী ভিডিও দেখা, সার্চ, সর্ট, জেসচার দিয়ে ভলিউম/ব্রাইটনেস/সিক
কন্ট্রোল, প্লেব্যাক স্পিড, অডিও ও সাবটাইটেল ট্র্যাক বাছাই, যেখানে থামিয়েছিলেন
সেখান থেকে আবার চালু করা এবং Picture-in-Picture — সবই আছে।

**ডাউনলোড:** এই repository-র **Releases** অংশ থেকে `app-debug.apk` ডাউনলোড
করুন, অথবা **Actions** ট্যাবের সর্বশেষ সফল "Build APK" রান থেকে
`ns-player-debug-apk` artifact ডাউনলোড করুন। তারপর ফোনে APK-টি খুলে
Install করুন (Android "unknown apps" অনুমতি চাইলে Allow করুন)। অ্যাপ খুলে
ভিডিও দেখার অনুমতি দিলেই আপনার গ্যালারির সব ভিডিও দেখা যাবে।

## License

Free to use and modify for personal projects. Add your preferred open-source
license file if you redistribute it.

## Changelog

- **v3.5** — Home rows compacted to the preview proportions (60dp rows,
  58x44dp folders, 20dp badge, 38dp chips, 56dp FAB) so about 10 folders
  fit like the reference; seek fix: dragging the seek bar (or swipe /
  double-tap seek) now restores playing afterwards, with a watchdog that
  re-prepares once if a seek leaves the player buffering.
- **v3.4** — Home design fix matched to the reference screenshot:
  spaced top-bar icons, folder silhouette with a clear tab, chip glyphs,
  denser folder rows (~9-10 on screen), badge straddling the folder.

- **v3.0** — Privacy Vault is now a true move: hiding a photo, video or
  any file copies it into the vault, verifies the copy (size + SHA-256),
  then deletes the original from MediaStore (permanent delete with the
  system consent dialog on Android 11+), so no other gallery or player
  can see it. Declining deletion rolls the vault copy back and says so
  in Bengali; keeping the original is an explicit copy choice. Restore
  writes the file back (original folder when possible) and verifies it
  before removing the vault copy. The vault picker accepts any file type.

### v2.0
- Seek no longer stalls after a small drag: seeks land on the closest
  keyframe within 4 seconds of the target instead of decoding to the
  exact frame, tiny drags inside 0.75s do not seek at all, dragging
  previews only and seeks once on release, and rebuffering resumes
  faster. Trade-off: playback may resume up to 4 seconds from the exact
  dragged point on sparse-keyframe files.
- Background Play now has proper lock-screen controls: a foreground
  media service with an active media session shows thumbnail, title, a
  draggable seek bar with elapsed/total times, and
  close/previous/play-pause/next buttons while the screen is off.
  Privacy Vault items show a generic title and no artwork there.
- About (settings menu) now shows the real installed version.

### v1.9
- Player design refresh: clean outline icons everywhere (no more filled
  blue circles — active tools show a blue tint + small dot), thin 3dp seek
  bar with a small round thumb, and 00:21-style time labels.
- Performance: video query no longer stats the disk twice per file for the
  SRT badge (one MediaStore query instead), list rows use precomputed
  strings, thumbnails decode at exact size, returning from the player
  rebinds only visible rows, the player opens without a MediaStore title
  query, progress updates skip while controls are hidden, video renders
  on a SurfaceView (screenshot now uses PixelCopy), and ExoPlayer buffers
  are tuned for local files so playback starts and seeks faster.

### v1.8
- Video list 3-dot menu is now a bottom sheet like the reference system:
  File Transfer, Lock in Private Folder, Convert to MP3, Share, Rename,
  Cut, Search Subtitle, Properties, Add To Playlist, Delete — every item
  works. Convert extracts the audio to Music/NSPlayer as .m4a (Android has
  no MP3 encoder; same quality, and the app says so). Cut trims a clip to
  Movies/NSPlayer starting at the nearest keyframe. Search Subtitle looks
  for subtitle files already on the phone (no online search — the app has
  no internet permission) and attaches the chosen one in the player.
  Playlists are local; open them from the settings menu or by long-pressing
  the blue play button.
- Player touch system from v1.7 unchanged (tap shows/hides all controls,
  every button works, brightness/volume/seek gestures, PiP, resume pill).

### v1.7
- Fixed dead buttons: v1.6's manual touch hit-testing misclassified button
  taps as gestures, so no button (and not even the phone back button flow)
  responded. Player touches now use a transparent touch layer below the
  controls overlay — Android's own dispatch delivers button/seekbar/tool
  touches, and only empty-area touches reach the gesture engine (tap to
  show/hide, double-tap seek, brightness/volume/seek drags). Phone back
  button unlocks first if locked, otherwise exits the player

### v1.6
- Player touch handling rebuilt and unit-tested: touches are now intercepted
  at the activity level before any child view can swallow them. Single tap
  anywhere reliably shows/hides ALL controls, double-tap left/right seeks
  -10s/+10s, vertical drag adjusts brightness (left) / volume (right),
  horizontal drag seeks, and the seek bar has a larger drag target.
  Controls hide instantly (no fading overlay eating taps) and only
  auto-hide while playing with no panel/dialog open

### v1.5
- Fixed tap-to-show-controls: while watching, a single tap anywhere now
  reliably brings back ALL buttons (back, tools, seek bar, bottom controls)
  immediately, and another tap hides them. Previously taps on empty areas
  were swallowed, so once the buttons auto-hid they would not come back.
  Double-tap on the left/right still seeks −10s/+10s without toggling the
  controls. Controls fade in/out smoothly and no longer auto-hide while
  paused, scrubbing, or while a panel/dialog is open
- Smoother and faster: list screens reuse their layout manager/adapter
  (no rebuild on every resume or keystroke), DiffUtil + stable ids for
  folder/video/audio lists, thumbnails decoded at display size with a
  placeholder and merged duplicate requests, cached folder grouping,
  debounced search, no item animations, larger recycled-view pool
- Design polish: gradient scrims behind the player top/bottom bars for
  readability, thicker seek bar with a ringed thumb, text shadows,
  48dp touch targets, two-tone folder icons, subtle chip outlines,
  hardware acceleration enabled

### v1.4
- Player screen closer to the reference system: tool row starts collapsed
  (Equalizer, Speed, Screenshot, Background Play, Screen Rotation) with a
  ">" button that expands the full labeled tool row
- "Continue from where you stopped." pill with START OVER when resuming
- Resize button cycles FIT TO SCREEN → CROP → 100% → STRETCH with a big
  centered label; Screen Rotation toggles portrait/landscape while playing
- Audio Track side panel: track radio list, Disable, "Use SW audio decoder"
  preference, Open external audio file (merged with the video), Stereo mode
  toggle, and AV sync offset steppers (offset is saved as a preference)
- HW label opens Select decoder (HW / HW+ / SW); the choice is remembered
  and applied to the renderer factory when the player next starts. Note:
  no software decoder libraries are bundled, so SW/HW+ may behave like HW
  on many devices
- Subtitle side panel: embedded track selection, Open external .srt/.vtt
  subtitle (attached via Media3), Synchronization offset (saved preference),
  Speed, Panel toggle, and Customization (text size/color). Online subtitles
  and AI Subtitle Translation are placeholders that report they need internet
  (the app has no internet permission)
- 3-dot button opens a grid panel: Aspect ratio, Speed, Display Settings,
  Playlists (tap to jump), Information, Share, Cut Out (saves the current
  frame; clip cutting is not supported yet), Bookmark (saved per video),
  Tutorial, More, plus "Video as play" and "Shortcuts" toggles
- Gesture feedback: side slider with icon/percent for brightness and volume,
  seek time bubble while swipe-seeking/scrubbing, positioned −10s/+10s
  double-tap indicators
- Existing compact folders, Privacy Vault, gestures, PiP and background
  play unchanged

### v1.3
- New MX-style player screen: auto-hiding overlay with back/title/audio/
  subtitle/HW/3-dot top bar, a scrollable row of round tool buttons, blue
  seek bar with current/remaining time, lock, previous/play-pause/next,
  Picture-in-Picture and resize buttons
- Working player tools: Night Mode warm/dim filter, Customise Items
  (show/hide tools, remembered), Shuffle, Loop (off/one/all), Mute,
  Sleep Timer, A-B Repeat, Equalizer (presets + band sliders), Speed,
  Screenshot (saved to Pictures/NSPlayer), Background Play (keeps audio
  playing with a notification when you leave the app), and Screen Rotation
  (auto/portrait/landscape; vertical videos open in portrait, horizontal
  ones in landscape)
- Lock mode hides all controls except the unlock button and disables gestures
- Existing gestures, resume, track selection and Privacy Vault unchanged

### v1.2
- Compact UI matching the reference layout: smaller "Folders" title and chips,
  tighter folder rows (more folders per screen), smaller red new-video badges,
  a perfectly round blue play button, and a denser video list
- Fixed "1 video" (was "1 videos")
- **Privacy Vault**: tap Privacy to create a local account with your Gmail
  address and a password, then hide photos and videos inside the app. Hidden
  files are copied into the app's private storage and can optionally be
  removed from the gallery; restore or permanently delete them any time from
  the vault. The vault locks when you leave it.
  Note: the account is stored **only on your phone** (the Gmail address is
  just a username; there is no server and no real Google sign-in, and the
  password is kept as a salted hash). If you forget the password it cannot be
  recovered, and uninstalling the app deletes the vault contents.

### v1.1
- Redesigned home screen: dark navy theme, big "Folders" title, and
  Music / Privacy / Share / Videos shortcut chips
- Folder list with large grey folder icons, video counts, and red badges
  showing how many videos were added in the last 7 days
- Blue circular resume button to continue the most recently played video
- Video list with rounded thumbnails, duration badges, green "SRT" badge when
  an external .srt subtitle sits next to the video, resume progress bar,
  blue titles for newly added videos, and a 3-dot menu (Play / Details / Share)
- Music chip: browse and play audio files from the device

### v1.0
- First release: folder gallery, Media3 player with gestures, speed and
  track selection, resume, and Picture-in-Picture

## v4.9
- Fix dialogs that showed only Cancel (background photo, sleep guard): plain custom dialogs with visible buttons; converted duplicate-delete, kids PIN, voice, extract-audio, colour pick and mark-all-watched dialogs too.

## v5.0
- Real Playlists screen: Video Playlist chip opens playlist list with counts, create/rename/delete, open a playlist to see and play its videos, remove videos from a playlist; Add To Playlist offers existing playlists plus create-new. No more dead-end empty dialog.
