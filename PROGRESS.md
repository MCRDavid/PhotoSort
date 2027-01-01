# Progress log

Newest first. Read this and [docs/DESIGN.md](docs/DESIGN.md) before starting work.

## Status

| Part | State |
| --- | --- |
| Foundations: two apps, build checks, licences | Built, guards tested |
| Stage 1: scan and suggest | Built, passes on the emulator |
| Stage 2: review and corrections | Built, passes on the emulator |
| Stage 3: approved moves and undo | Built, passes on the emulator |
| PhotoSort Updater: models | Built, passes on the emulator |
| PhotoSort Updater: app updates | Built, signing key set, needs a phone to test |
| Workflows: build, emulator, release | Build and emulator run; release not tried |

Not tested anywhere yet: the phone's GPU, real speed, Shizuku installs, and whether the
explicit check catches explicit photos (only harmless samples are used here).

## Log

### 1 January 2027 (face grouping)
- The phone showed one person's group holding friends, cartoons and dogs, and named people joined.
  Cause: faces were linked one to another, so one in-between face joined two whole groups, and
  nothing stopped two named people becoming one.
- Groups now join on average likeness. Named and corrected people never join each other. Small or
  doubtful faces only go to a group they clearly match. Grouping again needs no new face work.
- Seven new tests on made-up vectors: the old code fails four, the new passes all. 10,000 faces
  took 8 s here. Not yet measured on varied real faces; the scan report now has counts for that.
- Found with the one sample face: blur leaves the finder's confidence high (0.90) but ruins the
  face vector (likeness 0.11 to the sharp one). A sharpness check would need faces read again.

### 31 December 2026, one Updater for two apps
- The Updater now lists, installs, switches and updates DownloadSort builds as well as PhotoSort's. Each
  app is matched to its own repository, so PR 8 of one is never taken for PR 8 of the other.
- PhotoSort hears "update ready" only for itself and the Updater, not for DownloadSort.
- PhotoSort itself is unchanged. Models are still PhotoSort's only, until DownloadSort has some.

### 28 December 2026
- Second phone timing (203 photos): 1407 ms each. Similarity now runs on the graphics chip (47 ms
  against 254). The explicit check could not: its steps use five dimensions and treat patches as
  separate photos, which LiteRT's graphics code rejects. scripts/build-explicit-graph.py rewrites
  the steps with the same weights. Answers were identical on 15 test pictures, it is quicker on a
  processor too, and a software graphics chip accepts all of it. Not yet timed on the phone.
- Quick 16-bit way for the explicit check: the numbers that were too big all came from squaring
  inside its 37 normalising steps. First try, dividing all 37 by 8: on the phone every quick answer
  was unusable, because one step works with numbers so small that the chip rounded them to zero.
  Second try: each step has its own scale. The simulation now rounds tiny numbers to zero too, and
  repeats both phone results (the original mostly right, the first try never). With the second try
  53 of 53 pictures match. Not yet tried on the phone.
- Phone, second try: quick mode agrees on 30 of 30 photos and all test pictures, at 146 ms against
  635 on the processor (precise 286). But a night's scan of 14,607 photos ended on "shared", the
  slowest way, because one wrong answer rules a way out for good. 1867 ms each on average, 519 with
  the app open and 1925 in the background, where one processor check took 13 s. Settings now says
  why each quicker way was given up, also for scans already done.
- The reasons: 0.623 against 0.271, 0.337 against 0.787 and 0.575 against 0.195. All three are near
  the limit, where the processor decides anyway. A way is now given up only when it is wrong on a
  score that would have been believed, or far out. Every way gets a fresh start.
- Merged on 31 December, the user's choice: PR 9 (Updater versions) and PR 5 (quick mode). PRs 6, 7
  and 8 build on each other and now include both. The new quick mode rule still needs a phone scan.
- PR 5 phone timing (112 photos): 869 ms each, but 30 of them were also run on the processor to
  prove the chip, which adds about 170 ms to the average.
- Every stage of a scan now shows how far it has got and the time left, on screen and in the
  notification, worked out from the last minute's speed. Settings lists how long each stage took.
- Screens: going back returns to the same place in a list. On a person's screen a tap shows the
  whole photo, and several wrong faces can be taken out at once. Holding a photo shows it full
  screen wherever a tap selects it. Full screen swipes through the photos shown together, and each
  private one stays blurred until asked for.
- Deleting, chosen by the user on 31 December 2026: a photo goes to `.PhotoSort bin` and can be put
  back until the bin is emptied, which asks again. This replaces the rule that nothing is deleted.
- Large collections, after a night's scan of about 14,000 photos ended in a crash:
  - Grouping faces kept every matching pair in memory: 485 MB for one person in 4,000 photos and
    another in 4,000. Now 80 MB, four times as quick, and the same groups in 60 random trials.
    Worth having, but it was not the crash (see below).
  - Suggestions held the database until they were done, so a second change froze the screen (the
    phone's own record of 30 December shows exactly this wait). They are now worked out first and
    saved in one short step, start again when something changes, and never overwrite what the user
    did meanwhile. The user's changes run off the screen's thread.
  - Settings > Last problem also reads Android's report of a crash inside a library: the signal and
    the names of the functions, never its memory, open files or logs. The one from 31 December, 08:36,
    names the cause: the chip's driver crashed in clReleaseContext while LiteRT closed its connection
    to the chip, as it did after every scan. Now one connection and one thread last as long as the
    app, so that call is not made. An emulator has no such chip, so only a phone can prove it.
  - Settings > Last problem says why PhotoSort last stopped, without messages that could name a photo.
  - The scan rests about half the time while Android says the phone is warm.
- The scan says why a part is slower (proving the graphics chip, checking earlier photos again).
  "Show details" opens a live view: the photo just checked, its score, faces and time, and how warm
  the phone is. Hidden to start with, and previews are made only while it is open. Private photos
  are never shown. Time per photo also gives the chip's own time and how often it was checked.
- Fourth phone timing (113 photos): 714 ms each, both big models on the graphics chip. The chip
  test on the phone: explicit check 302 ms the exact way against 696, right on 30 of 30 photos.
  The quick way was wrong on 6 of 30, so scores from the version that used it are worked out
  again once. The chip now starts on the next photos while the processor finishes the last one.
  The screen is never kept on, by the owner's choice; timings show open and background apart.
- Third phone timing (103 photos): 901 ms each. The graphics chip now accepts the explicit check
  but was wrong on a real photo, so the processor took over. A simulation shows why: the quick
  16-bit way overflows (2 of 14 pictures wrong, though all 3 test pictures were right), while the
  exact way agreed on all 14. The explicit check now uses only the exact way, and a wrong answer
  moves on to the next way. Settings has a graphics chip test whose result can be copied.
- The emulator's lock test found a real gap: leaving PhotoSort and coming straight back could skip
  the lock, because Android had only paused the app, not stopped it. It now locks when paused.
- Faster checks on GitHub: pull requests now keep their build cache (before, every run started
  from nothing), tests and lint run beside the APK build, and the models are kept between runs.
- First report from a real phone: a scan estimated 900 minutes. The time per photo and number of
  photos are not known yet. Stopping a scan now still gives suggestions for the photos done, and
  a long scan keeps the phone awake past 12 hours.
- Name ideas now put the known
  place and month before less likely subjects.
- The Updater lists every version of PhotoSort (main, each open pull request by name, releases), says
  which is installed, and switches between them. Test builds carry their name in the version, such
  as 0.1.0-pr-8.24d616f, because every one used to say 0.1.0.
- The Updater can fetch PhotoSort when it is missing. A first version asked for Android's
  "install unknown apps" permission and Play Protect blocked it as harmful on a real phone, so
  that permission is gone and the build now refuses it. With Shizuku the Updater installs in one
  tap; without it, the checked file goes to Downloads for the user to open.
- First phone timing (S23 Ultra, 107 photos): 1476 ms each, of which explicit check 959 and
  similarity 364 on the processor. Why the graphics chip was turned down is not known: the old
  version did not record it. (OpenCL was already declared by LiteRT's own manifest, so that was
  not the cause.) The app now tries three ways of using it, keeps one only if it is right and
  faster, checks it against the processor during scans, and shows the reason if none works.
  Photos are also opened ahead. Not yet timed on the phone.
- The signing key is set up. Both test APKs for pull request 4 were published and checked.
- Added, by request: name ideas for groups and folders (also from what the photos show), making
  your own groups, adding photos most alike first, moving or taking out photos, merging several
  groups, merging any people (most alike first), and grouping a person's photos.
- Subject names checked on 240 public photos: 9 of 10 subjects got a fitting best guess (parachutes
  came out as balloons), and mixed groups scored too low to be named.

### 27 December 2026 (later)
- Both apps compile. Adding INTERNET, or ONNX Runtime 1.29.0, to PhotoSort fails the build as intended.
- Set defaults using 240 public photos (Imagenette, 10 subjects). Group similarity went from 0.80
  to 0.68: at 0.80 only 34 of 120 photos were grouped, at 0.68 it was 87, with no mixed groups.
  For subjects with a folder, the right folder came first every time and 68% passed the strong
  match limit. No subject without a folder passed it. These subjects are far easier to tell
  apart than a real camera roll, so expect lower figures on real photos.
- First emulator run: all five move and undo tests passed. The rest were blocked by the emulator's
  own launcher freezing and covering the apps. The test script now deals with that.
- Second emulator run (stopped early): the Updater's real download, PhotoSort's own checks and all
  four models work. Fixed a real fault it found: place names could not be opened on the phone,
  because the build renames .gz assets.
- Third emulator run: the lock and screenshot block pass. Scans with a location failed on Android 15
  and older, because of a call that needs Android 16. Fixed, and the build now runs Android's lint,
  which catches that kind of fault. Emulator speed was 2.5 s a photo on CPU, mostly the explicit
  check. This says little about the phone.
- Fourth emulator run: the full journey passes on screen (scan, suggestion, approve, confirm, move,
  undo, group, private queue, settings). One scan test failed because the test itself was wrong
  about a photo that stops being private; it now checks the intended behaviour.
- One signing key for both apps and all builds, used only in a separate publish job.

### 27 December 2026
- Checked the four models: all download and match the SHA-256 values in the brief.
- Checked LiteRT 2.5.0, its GPU add-on and OpenCV 5.1.0: none asks for internet access.
- Desktop OpenCV 5.1.0 without ONNX Runtime (like the Android build) runs YuNet and SFace correctly.
- Decisions by the maintainer: public repo, two apps, build all three stages in one go.
