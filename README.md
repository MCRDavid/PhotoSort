# PhotoSort

An Android app that sorts photos into folders, on the phone, with your review before any move.

- All processing happens on the phone. PhotoSort has **no internet permission**.
- A separate small app, PhotoSort Updater, downloads the models and updates. It cannot see your photos.
- Every move is logged and can be undone. A photo you delete goes to PhotoSort's own bin and can be put back until you empty the bin. PhotoSort never deletes one by itself.

See [docs/DESIGN.md](docs/DESIGN.md) for how it works and [PROGRESS.md](PROGRESS.md) for its state.

Licence: GPL-3.0. Models and reused code keep their own licences, see [licences](licences).
