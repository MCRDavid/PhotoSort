# Design

## Two apps

| App | Internet | Photos and files | Job |
| --- | --- | --- | --- |
| PhotoSort (`uk.daviduk.photosort`) | **No permission** | All files access | Scan, suggest, review, move |
| PhotoSort Updater (`uk.daviduk.photosort.updater`) | Yes | **No permission** | Download models and app updates, for PhotoSort and DownloadSort |

Android has no way to limit an app to certain sites. Splitting the work means the app
that can read photos cannot go online, and Android itself enforces that. The build
fails if PhotoSort's merged manifest contains `INTERNET` or `ACCESS_NETWORK_STATE`, or
if the Updater's contains any photo or storage permission.

PhotoSort sends the Updater nothing about photos. It asks two fixed questions: "is a
model file ready?" and "is there an update?". The Updater answers only apps signed with
the same key.

The Updater also looks after [DownloadSort](https://github.com/MCRDavid/DownloadSort), the same
author's app for clearing out Downloads. Each app's builds come only from its own repository, because
both number their pull requests from 1. An app that is not installed yet is offered from `main`, or can be
picked from its list of versions. DownloadSort has no models yet, so models are still PhotoSort's only.

## Trust in downloads

1. HTTPS only, using Android's own certificate authorities (not ones added by a user).
2. A fixed list of hosts, checked again at every redirect.
3. Each model has a fixed address (pinned to one commit), size and SHA-256 built into both
   apps. The Updater checks them after download, then PhotoSort checks them again itself.
4. App updates must match the SHA-256 GitHub publishes, be the same app, be signed with the
   same key as the installed app, and not be older.

Certificate pinning is deliberately not used. GitHub and Hugging Face change certificates
without notice, and a stale pin would stop the Updater working, including the update that
would fix it. The hash and signature checks are stronger: they hold even if a site or its
certificate is compromised.

## Sorting

1. Explicit check first. Flagged photos (medium + high at or above the limit) go to the
   private queue. No face detection, names or places. Compared only with private folders.
2. Similarity (SigLIP 2) against every chosen folder: the average of the nearest three
   examples, and the folder average.
3. A photo that strongly matches a private folder also goes to the private queue, before
   any face work.
4. Otherwise faces, date and place add evidence.
5. A small on-device model turns this into a confidence. It is trained on your own sorted
   folders by hiding each photo and seeing whether its real folder is chosen, so confidence
   reflects how well it does on your folders. Corrections are used as extra examples.
6. No strong match: grouped by similarity into proposed new groups.

## Graphics chip

Both big models use the graphics chip only when it proves itself on that phone: right on test
pictures, faster than the processor, and matching it on 30 photos in a row before any answer is
used without a check. After that the processor still checks the first 10 photos of each scan, one
in fifty, and every explicit score near your limit (0.18 to 0.82 when it is 0.5).

One wrong answer that would have been believed rules out that way of using the chip, and the next,
more exact way gets a turn. Near the limit the processor's answer is always the one used, so there
only an answer that is far out counts.
After the last one the processor does everything. If any answers had been used without a check,
the next scan works out every explicit score again. Settings shows which way was used and why,
and can test every way.

The explicit check as published cannot run there, so PhotoSort rearranges its steps on the
phone, keeping the same weights and answers, and keeps the numbers inside it small enough for
the quick 16-bit way: see `scripts/build-explicit-graph.py`. The result must match a
fixed SHA-256. The two chips differ slightly, because the processor rounds to 8 bits as it goes:
by up to 0.015 on 89 public photos. The graphics chip is the more exact one.

## Names and groups

Suggested names use what most of the photos share: a person you named, or a subject; then
the place and month. Subjects ("Beach", "Receipts") come from a fixed list in
`scripts/subjects.txt`. A computer turned each one into a vector with SigLIP 2's text half, and
only those vectors are in the app. A name is used by itself only when it clearly fits;
otherwise it is just offered as an idea. Private photos never get name ideas.

Groups you make, rename, merge or change are kept as they are by later scans. Merged people
are pinned together. The latest decision about a face replaces earlier ones.

## Moves

A move is a rename on the same storage, so the bytes, dates and EXIF do not change. Each
move is written to the log before it happens and confirmed after. Existing files are never
overwritten; a number is added to the name instead. A photo the user
deletes is moved to a hidden folder, `.PhotoSort bin`, in the same way and can be put back. Files
are removed only by Empty bin, after a second question, and only files the user put there.
