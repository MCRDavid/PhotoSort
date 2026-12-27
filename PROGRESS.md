# Progress log

Newest first. Read this and [docs/DESIGN.md](docs/DESIGN.md) before starting work.

## Status

| Part | State |
| --- | --- |
| Foundations: two apps, build checks, licences | In progress |
| Stage 1: scan and suggest | To do |
| Stage 2: review and corrections | To do |
| Stage 3: approved moves and undo | To do |
| PhotoSort Updater | To do |
| Emulator tests in GitHub Actions | To do |

## Log

### 27 December 2026
- Checked the four models: all download and match the SHA-256 values in the brief.
- Checked LiteRT 2.5.0, its GPU add-on and OpenCV 5.1.0: none asks for internet access.
- Desktop OpenCV 5.1.0 without ONNX Runtime (like the Android build) runs YuNet and SFace correctly.
- Decisions by the maintainer: public repo, two apps, build all three stages in one go.
