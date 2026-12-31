# Changelog

## 1.5.7

**Fixed**
- **Some AVI files** (older DivX and Xvid films and shows) played sound without a picture, or ended within a second, so
  the app ran through several episodes and asked whether anyone was still watching. The player had taken the file for
  an MP3; it now reads them as video.
- **A video with no picture**, or one that ends long before it should, is now converted by the server instead of
  playing on as sound or skipping to the next one. If that doesn't work either, the app says so.
- **Sleep timer, "after this item"**: skipping the credits still went on to the next episode, and the "up next" card
  came up for one that wasn't going to play. It now stops at the end of the episode, as it says.
- **After a dropped connection**, or when a video has to be opened another way, it carries on as you had it: the same
  soundtrack and subtitles, speed and subtitle sync, and still paused if it was paused.
- **Conversions use your soundtrack language.** The server sends only one soundtrack when it converts, and it was
  always the server's choice.
- **Pressing next or channel up several times quickly** now moves that many places, not one. The remote's next button
  also goes round from the last live channel to the first.
- **Leaving the app while something is opening** no longer starts it playing behind the TV's home screen.
- **Live TV** keeps trying when the server can't give the channel back straight away, instead of stopping at the first
  refusal.
- **The server no longer shows a video as playing** after it has been stopped, and an old conversion is ended as soon
  as another takes its place.
- **After an "up next" card or a message closes**, the remote goes straight back to the picture or the controls.
- **Smaller ones**: the "up next" card and skip button don't flash up again while the next episode opens; night mode
  is set up again when the number of sound channels changes; choosing a track from another device picks the right one
  when the file has tracks this TV can't play; a scrub preview cut short while downloading is fetched again.

## 1.5.6

**Fixed**
- **Going back to a film from the menus** is one smooth move. The menus fade off the picture that's already playing,
  instead of it cutting to black and starting again. When the TV changes to the film's refresh rate, the picture fades
  out and back in, and the "paused" display no longer comes up in between.

## 1.5.5

**Smoother menus while a film or show plays behind them**
- With "match frame rate" on, the TV stayed at the film's 24 frames a second after you left the player, and the menus
  with it. The TV now goes back to its own rate a moment after you leave, and to the film's when you return. The
  screen may go dark for a moment each time; to keep the film's rate throughout, turn off "smooth menus over video"
  in settings › playback.
- The menus keep their full animations over a video, instead of short ones.

**Changed**
- The smoothness report in the log counts the menus over a video separately, and no longer misses some slow frames.

## 1.5.4

**Smoother, with every animation and effect as it was**
- **Film, TV and other galleries** hitch less as they open and scroll. Posters come in a few at a time from
  where you are, the next ones are made ready before you reach them, and moving the glow and zoom from
  one to another no longer rebuilds the posters.
- **Moving through** libraries, films, shows and episode lists only updates the details of the title you're
  on, not the whole page. For video and music, the clock no longer refreshes the whole screen four times a second.
- **Settings, title pages and other glass panels** are easier on the TV's graphics chip.
- **Updates after this one** can be compiled as they install, so the app is quick from the first start rather
  than once the TV has been idle for a while (Android 9 and later).

**Fixed: playback**
- **A live channel that stops sending** says so after several tries, instead of showing the busy circle for good. Putting on
  something else while it's being tuned in again no longer gets interrupted.
- Play/pause works while a video is still loading, and "repeat all" repeats a queue of one song.
- Songs that repeat are counted by the server each time, and removing what's playing from the queue tells the server it stopped.
- Something that can't be opened no longer leaves the last thing playing behind the message.
- A show's theme plays again when you come straight back to its page.
- Looking for subtitles online waits until you stop at a language before it searches.

**Fixed: screens**
- **The start menu** stays as it was when the server doesn't answer for a moment, and tries again by itself. It used to lose everything but tasks.
- **Libraries keep your place** when the list is brought up to date while you're in it, and don't take the remote away from
  the toolbar. Choosing another list or order starts from its beginning, and a list that can't be loaded says so.
- **The TV guide** no longer closes the app when a listing has no times, opens at what's on now after a while away, and shows
  a recording set from the hold-OK menu.
- **Search** keeps its results and your place in them when you come back, and no longer gets stuck on the busy circle.
- **A slide show** isn't covered by the screensaver, and holding OK doesn't start and stop it over and over.
- Seasons that can't be loaded, or shows with none, say so instead of showing the busy circle for good.
- "Released" shows the right day in the Americas.
- The message that a saved sign-in has expired can be read; it used to vanish at once. Quick Connect survives a brief loss of network.
- A reminder that came up while the app was locked no longer holds back the ones after it.
- The screensaver looks for pictures again if the server wasn't answering when it came on.

**Privacy**
- **Android's backup** leaves out sign-ins, saved PINs and crash reports. After restoring the app onto another TV, people sign in again.
- Forgetting someone on this TV also forgets their saved lists.

**Added**
- The log says whether Android has compiled the app yet.
- An address copied from a browser (ending in /web/…) works when adding a server.

**Server plugin 1.0.3**
- **Security:** someone with an ordinary account could send a settings list that ran their own script in an administrator's
  dashboard. Update the plugin if other people have accounts on your server.
- A notice's dates no longer move by your time zone's difference from UTC each time the page is saved.

## 1.5.3

**Fixed**
- **A freeze of about ten seconds at the start** of films and shows with 24-bit surround sound, on TVs and
  boxes that accept high-resolution sound but never play it. The app now notices within a few seconds, plays
  the same surround sound in 16-bit, and starts that way from then on. To try high-resolution sound again,
  switch it off and on in settings.
- **Playback that stands still for another reason** is started again as it is, before the server is asked to
  convert anything.

**Added**
- **A smoothness report in the log** you can send from settings › about: for each screen, how many frames
  were late and the longest one. It's only counted in memory, and only leaves the TV when you send the log.

## 1.5.2

**Faster and smoother**
- **Going back to a film or TV library** shows it straight away. Its whole list used to be unpacked again
  first, which froze the screen for a moment on large libraries.
- **Opening and refreshing the start menu and libraries** no longer holds up the picture while the lists
  are saved for next time.
- **Settings and other large glass panels** are drawn once by the graphics chip, instead of being drawn
  by the processor each time their size changes.
- **The screensaver** has the TV to itself: the start menu's ribbons no longer keep moving, unseen, behind it.
- **Posters** load ten at a time instead of five, and lists from the server are a little smaller.

**Cleaned up**
- Unused code and an unused library are gone, and the log now names a screen that was slow to open.

## 1.5.1

**Fixed**
- **Films and shows with a high-quality FLAC soundtrack** (24-bit 5.1, common in Blu-ray copies) play as
  they are. The sound used to jump ahead or playback stopped for several seconds at the start, and then
  the server had to convert the sound to AAC.

## 1.5.0

**New**
- **Trailers and extras:** a title's page has "play trailer", and an extras tab with its
  behind-the-scenes clips, deleted scenes and interviews. Shows have them beside the episodes. Where
  the server has no trailer file but knows of one on YouTube, that opens in the TV's YouTube app.
- **Choose a version:** when the server has a title in more than one file (4K and 1080p, or two
  cuts), pick which one plays. The choice is remembered for that title.
- **Are you still watching?** After three episodes in a row with no button pressed, playback stops to
  ask. With no answer in five minutes it ends there. Change the number, or turn it off, in settings ›
  playback.
- **Control from other devices:** this TV appears under "play on" in the Jellyfin app and website
  while Media Center is open. Send it something to play, pause, seek, change the volume, soundtrack
  or subtitles, move around the menus, or send it a message.
- **Watch together:** Jellyfin's SyncPlay, under Tasks. Start a group or join one, and playing,
  pausing and seeking happen for everyone at once, on any Jellyfin app that has SyncPlay.
- **Even volume in music:** songs play about as loud as each other, using the levels Jellyfin 10.9
  and later measures.
- **Theme songs:** a show's or film's theme plays quietly on its page, where the server has one.
- **Playlists:** add anything to an existing playlist from the hold-OK menu, and move or remove what's
  in one from its page.
- **Instant mix** from a song, album, artist, genre or playlist.
- **Suggestions** on the Movies and TV Shows rows: what's like the titles you watched last, leaving
  out what you've seen.
- **Audiobooks:** a row of their own on the start menu, with titles, authors, chapters, your place
  kept, and a listening speed that's remembered.
- **PIN for a user:** four digits asked for before anyone can open Media Center as you on this TV.
  Set it in settings › account.
- **Program reminders:** choose "remind me" on a program in the guide, and a pop-up offers to switch
  to it when it's about to start. Media Center has to be open.
- **Spanish, French and German:** the app follows the TV's language, or pick one in settings › general.
- **Screen readers:** TalkBack now reads the start menu, both guides, settings, pictures and player
  buttons.

## 1.4.1

**Fixed**
- **The Christmas screensaver shows only Christmas titles:** it picked up any film tagged
  "christmas" or "holiday", and plenty of ordinary films carry those tags. Some are tagged for a
  single scene, and "holiday" usually means a vacation. Now a title counts if it's in a collection
  with Christmas in its name (such as the Library Organizer's "Christmas Movies"), has Christmas or
  Xmas in its title, or is in the Christmas genre. A "christmas" tag counts only when the title is
  also in a Christmas or Holiday genre. The screensaver also needed 18 Christmas titles (6 for the
  artwork style) before it stopped mixing in everything else; 8 (or 3) is now enough, and the
  mosaic repeats them.

## 1.4.0

- **Continue watching on the TV's home screen:** films and episodes you're part way through, and
  the next episode of shows you're watching, now appear in the TV's own "Continue watching" (or
  "Play Next") row, for whoever is signed in. Choosing one there opens Media Center and carries on
  playing it. Something you remove from the row stays off it until you watch it some more. Android 8
  and later; turn it off in settings › general › continue watching on the home screen.

- **Smoother screensaver on TV boxes:** both styles now take far less drawing per frame, so a box
  with a modest graphics chip keeps up where it used to drop frames. Its shading had been drawn
  over the whole screen three times every frame, though it only shows at the edges; it's now drawn
  only where it shows. Each cover on the mosaic was drawn four times every frame (a dark tile, the
  picture, its sheen and its rim); its rounded corners, sheen and rim are now put on the picture
  once as it loads. They look the same. Measured on an emulator set up to be limited by its
  graphics like a TV box, the mosaic went from about 10 to 26 frames a second and the artwork
  style from about 13 to 23. On ordinary graphics the mosaic holds a steady 60, waiting on the
  graphics chip for 0.3 ms a frame instead of 12.

**Fixed**
- **Servers found on the network can be reached:** a server that doesn't know its own network
  address announces itself as 127.0.0.1, which on the TV means the TV itself, so picking it failed.
  The app now uses the address the server answered from.
- **The welcome screen offers the server it found:** it meant to put the cursor on a server found on
  the network but left it in the address box, scrolled down past the heading.
- **"Optimize for this TV":** the settings button under "done" was cut off by the bottom of the panel.
  The two buttons now sit side by side.
- **Screensaver details were dimmed:** the year, rating and genres under a title sat beneath the
  screensaver's dark edges, so they came out grey on bright pictures. They're now drawn over them.
- **Holiday films stay out of a music or pictures screensaver:** set to music, the screensaver still
  mixed in Christmas films in December, cropped into square album tiles. Holidays now bring only
  their snow, leaves or hearts and greeting there.
- **The mosaic no longer changes all at once:** every ten minutes, when new covers arrived, every
  cover on the wall changed together. New covers now come in one at a time, like the rest.
- **The mosaic's rows each have their own order:** every row ran through the covers in the same
  sequence, so the wall looked patterned.
- **The server hears once that a video stopped:** reaching the end of a queue told it twice.

## 1.3.0

**Screensaver**
- **Seasons and holidays:** set to automatic, the screensaver dresses for the time of year. December
  brings snow and your Christmas films, Halloween brings falling leaves and horror, Valentine's Day
  brings drifting hearts and romance, and New Year brings confetti, each with a greeting under the
  date. In between there's a light touch of the season: snow in winter, blossom in spring, fireflies
  in summer, leaves in autumn. Seasons follow the hemisphere of the TV's country; south of the
  equator, Christmas has twinkling gold lights instead of snow. You can also keep one season or
  holiday, have holidays only, or switch it off (settings › general › seasons + holidays).
  Holiday films are found by their tags, genres and names; where the library has only a few, they
  come round more often among everything else.
- **Mosaic style:** a tilted wall of covers drifting slowly across the screen, a cover changing
  now and then, in the spirit of Media Center's own (settings › general › screensaver style).
- **More to show:** films only, shows only, music (artists' pictures with their logos, or album
  covers in the mosaic) or everything, besides the choices there were. Under each title, its year,
  rating and genres (settings › general › screensaver details).
- **Easier to read:** the time, date and details are white with a soft shadow, so they read over
  bright and snowy pictures.

**Fixed**
- **No more going round the same sixty pictures:** the screensaver picked its pictures once and
  repeated them all evening. It now fetches a fresh batch each time it reaches the end.
- **No black screens:** a picture that wouldn't load faded to black and stayed there for the
  whole picture time. It's now skipped.
- **Kinder to TVs left on:** the time and the title used to sit in exactly the same place for hours,
  a risk for OLED and plasma screens. They now wander slowly and change sides every 12 minutes.

## Server plugin 1.0.2

- **Sound uploads work from any browser:** the plugin's page turned away .ogg sounds uploaded from
  Firefox, which labels them "video/ogg", so the sounds never reached the TVs. The plugin now works
  out what a file is from the file itself, whatever the browser calls it. FLAC sounds are accepted
  too, and the page's error messages no longer show stray quotes.

## 1.2.0

Fixes from a review of the whole app, tested on Android 6, 14 and 16 against Jellyfin 12.4, and
the libraries brought up to date.

**Fixed**
- **Saved sign-ins kept when the server is away:** choosing someone on "who's watching" while the
  server was off, asleep or not yet on the network deleted their saved sign-in and asked for their
  password. Now it says the server didn't answer and keeps them signed in. The sign-in is only
  dropped when the server itself turns it down.
- **Servers can't be deleted by accident:** holding OK on a saved server on "choose a server"
  removed it, and everyone signed in on it, at once. It now opens a menu (open, or remove from
  this TV), as holding OK does everywhere else.
- **Play next episode carries on into the next season:** an episode's queue stopped at the end of
  its season, so Up Next never offered the next season's first episode.
- **A plugin removed from the server is let go:** when the Media Center plugin was taken off a
  server, the TV kept its locked settings, colours and branding for good. It now notices the
  plugin is gone and unlocks them.
- **Video the TV can't decode plays as-is:** files only the app's own decoder can play (AV1 on
  older boxes, MPEG-2) were always converted by the server, even with video decoding set to the
  app's own decoder. The server is now told what that decoder plays, sized to what the box's
  processor keeps up with.
- **DVD and DVB subtitles:** a film with a DVD (VobSub) or DVB subtitle switched on was converted
  by the server, picture and all, just to burn the subtitle in. The app now draws them itself.
- **Picture subtitles in the right place:** Blu-ray, DVD and DVB subtitles were placed against the
  whole screen, so on a 4:3 or letterboxed film they came out stretched and in the wrong place.
  They now sit on the picture, at their own size.
- **Back on the screensaver** (Android 16): it could act on the screen underneath (or leave the
  app) instead of only waking the screensaver.
- **The welcome screen's buttons** ("next", "try the demo") were pushed off the bottom of the
  screen when a server was found on the network. The panel now scrolls to them.
- **Frame-rate switching** could start playback again behind the TV's home screen when Home was
  pressed while the TV was changing mode, or after you'd paused.
- **Skip buttons from the previous video:** after moving to the next video, a slow server could
  still deliver the previous video's intro and credits marks.
- **Clearer messages when a server can't be reached:** no more raw network errors, a server still
  starting up says so, Quick Connect being turned off on the server says so, and "doesn't trust
  the server's certificate" only shows for certificate problems.
- **The server's dashboard** showed every TV as Media Center 0.1.0; it now shows the app's real
  version.
- **Updates:** the app now offers the highest version on GitHub (not the most recently published
  one), and won't install a download its release has no checksum for.
- **Watched and favourites** changed on a details page now show in the lists you came from
  straight away; a search that couldn't reach the server no longer says "No matches."; a list
  that fails to refresh keeps showing what it had; trickplay previews that failed to load are
  tried again; and the details page stays on the section you chose as cast and similar titles
  arrive.
- **Wallpaper colours** now reach the last few places that stayed blue: genre tiles, the
  visualizer, the play button's glow, progress bars, the shade over video behind the menus and
  ticks in lists.

**Changed**
- Choices in settings are in order: next episode countdown, skip jumps ahead and subtitle size.
- Saving the queue as a playlist works for videos as well as songs, and the queue counts episodes
  and titles rather than calling everything songs.
- Updated Kotlin, the Android build tools, Ktor, Coil, kotlinx.serialization and AndroidX
  libraries. Compose stays on 1.12, the last version that runs on Android 6.

## 1.1.0

**Fixed**
- **Hold OK menus:** holding OK opened the menu and then chose its first option at once. The press
  that opens the menu no longer counts: move with up and down, and press OK again to choose.
- **Player menus:** after closing the subtitle, audio or playback menu, nothing in the controls
  was selected until they were closed and opened again. The cursor now goes back to the button
  that opened the menu.

**New in the player**
- **Up Next in the last seconds:** the next episode's card now comes up in an episode's last 30
  seconds and counts down to its end (settings › playback › up next appears: 15 seconds to 2
  minutes, or at the end as before). Back puts it away for that episode.
- **Find subtitles online:** "find subtitles online…" in the subtitle menu searches through your
  server for the video, in the language you pick. Choose one and it's downloaded, added to the
  video and switched on, carrying on from the same moment. Needs a subtitle plugin on the server
  (such as OpenSubtitles) and, for non-administrators, "Allow subtitle management".
- **Back hides the skip button:** Back puts away the skip intro (or credits, advert, recap)
  button; that part plays on, and the button doesn't come back for it.
- **Skip options renamed:** intro, credits, adverts, and recaps + previews.

**New everywhere else**
- **Wallpapers:** Media Center glow, aurora, horizon, bokeh or plain, in Media Center blue,
  midnight, teal, emerald, violet, crimson, sunset amber or graphite (settings › general).
  Menus, panels, tiles and the focus highlight follow the colour.
- **More sizes** (settings › general): font size 85–140%, interface size 80–130% and artwork size
  85–125%, all in 5% steps; player controls small, medium, large or extra large. Above 100%, the
  rows of covers don't all fit on screen, so they slide up and down to keep the one you're on in
  view.
- **Close** on the start menu asks: minimize (back to the TV's home, with the app kept as it is)
  or shut down (playback stopped and the app closed completely).
- **Quicker switching:** switching to another user or server keeps what the last person had
  loaded in a compressed file; switching back to them opens their start menu and lists at once,
  then catches up with the server. Only switching does this; a fresh start loads everything new.

## 1.0.0

Everything since 0.9.7, the first public release.

**New in the player**
- **Match frame rate:** the TV switches to the film's own rate (23.976, 24, 25, 50 Hz…) while it
  plays, so pans don't judder, and back afterwards.
- **Styled subtitles:** ASS/SSA subtitles (common with anime) with their own fonts, colours,
  positions and animations.
- **Chapters:** marks on the progress bar; skip next and previous go chapter by chapter.
- **Playback panel** (the gear in the controls): sound and subtitle sync, speed, night mode.
- **Night mode:** evens out loud explosions and quiet dialogue.
- **Quick info bar:** Up shows the time, when it ends, the picture and sound format, the bitrate,
  and whether it's playing as-is or converted.
- **Remembers your choices per show:** pick a soundtrack or subtitles once and the rest of the
  show's episodes follow.
- **Live TV mini guide:** OK brings up what's on now and next on each channel, without leaving
  the picture.
- **The app's own video decoder** (FFmpeg, with dav1d for AV1) where the TV has none: AV1 on older
  boxes, MPEG-2 and more. Choose it first in settings › codecs › video decoding if you like.

**New everywhere else**
- **Updates itself** from GitHub, after Android asks you to confirm.
- **Hold OK for options** on anything: play or resume, shuffle, add to queue, play next, more info,
  go to series or album, mark watched, favorites, record.
- **Screensaver:** your server's backdrops with each title's logo, a slow zoom and cross-fades,
  and the time. Music keeps playing and a paused video stays put; any button brings you back. It
  can also be the TV's own screensaver.
- **Music:** a visualizer that moves with the music, and lyrics from Jellyfin that follow along.
- **Voice search**, and "search Media Center for…" from the Assistant.
- **Library lists everywhere:** every Movies and TV Shows tile (continue watching, recently added,
  favorites, next up, collections) opens with the library's view, list, sort and search. New
  lists: watched, continue watching, next up, years, parental ratings, and video type (SD, HD,
  Full HD, 4K / UHD, 3D, DVD, Blu-ray, ISO); sort by bitrate and by last played.
- **Collections** have their own tile in Movies, with a shelf of covers.
- **Slide shows** pan and zoom a different way for each picture.
- **Media Center server plugin** (optional): the server can set and lock the app's settings (for
  everyone or per user), show notices, announce updates, and brand the app with its own chime,
  sounds, logo, intro title, backdrop and accent colour.

**Changed**
- The start menu has no Search row: every row has its own search tile, and search finds pictures
  and home videos too. The movie guide tile is gone.
- Changing season keeps you on the season bar instead of dropping into the episodes.
- Back in the player closes what's open in one press.
- Smoother start menu.

**Fixed**
- Trickplay previews (they need the server sign-in) and live TV that stopped after a few minutes
  (it now tunes in again by itself).
- Settings sections below the first few couldn't be reached at some interface sizes.

## 0.9.7 — first public release

Media Center for Jellyfin: an Android TV client for Jellyfin in the style of Windows 7 Media Center.

**Look and feel**
- Startup animation after Media Center's own: a cut from black to the blue, the logo zooming back
  into focus, a glint and a lens flare, then the start menu settling in. Four other styles in
  settings (ribbons, light swirl, glass, aurora).
- Start menu with Media Center's rows and tiles in its order, in its style of tile art.
- The app's own interface sounds and startup chime.
- Animated ribbons behind the start menu, Aero glass, the clock at the top centre.

**Playback**
- Plays almost everything as-is: hardware decoders first, FFmpeg for DTS, TrueHD and similar,
  passthrough of Dolby Digital, Dolby Digital Plus, DTS, TrueHD and Atmos to a receiver, HDR and
  Dolby Vision where the TV supports them, high-resolution audio (FLAC and other lossless formats).
- Gentle fallbacks when something fails: plain output, then compatible stereo, then the server
  converting only the sound, then a full conversion.
- Optimize for this TV: detects the screen, decoders, sound output, connection and memory, and
  sets playback to suit.
- Player controls: OK to pause, Left/Right to replay and skip without the controls, info when
  paused, optional subtitles on replay and Down for subtitles.
- Skip intro and credits, next-episode countdown, trickplay previews, sleep timer.

**Everything else**
- Galleries with pivots, series and album pages, people, collections, search.
- Live TV guide, recordings and scheduling; picture slide shows; music with a queue.
- Finds servers on your network; several servers and users; Quick Connect.
- Tuned to stay smooth on 2 GB TV boxes; runs on Android 6.0 and later.
