#!/usr/bin/env bash
# Downloads the four models for tests, using the addresses and SHA-256 values in ModelFiles.kt.
# A file that does not match is removed. Models are never committed.
# Usage: scripts/fetch-models.sh <folder>
set -euo pipefail
dir=${1:-models}; mkdir -p "$dir"
python3 - "$(dirname "$0")/../core/src/main/kotlin/uk/daviduk/photosort/core/ModelFiles.kt" <<'P' | while read -r name url sha; do
import re, sys
s = open(sys.argv[1]).read()
s = s.replace('$ZOO', re.search(r'ZOO = "([^"]+)"', s).group(1))
names = re.findall(r'"([\w.-]+\.(?:tflite|onnx))"', s)
urls = re.findall(r'"(https://[^"]+\.(?:tflite|onnx)[^"]*)"', s)
shas = re.findall(r'"([0-9a-f]{64})"', s)
if not len(names) == len(urls) == len(shas) == 4: sys.exit(f"ModelFiles.kt has changed shape: {len(names)} {len(urls)} {len(shas)}")
for row in zip(names, urls, shas): print(*row)
P
  if echo "$sha  $dir/$name" | sha256sum -c --status 2>/dev/null; then echo "Have $name"; continue; fi
  curl -sSfL --proto '=https' --proto-redir '=https' --retry 5 --retry-all-errors -o "$dir/$name.part" "$url"
  if ! echo "$sha  $dir/$name.part" | sha256sum -c --status; then rm -f "$dir/$name.part"; echo "$name does not match its SHA-256" >&2; exit 1; fi
  mv "$dir/$name.part" "$dir/$name"; echo "Fetched $name"
done
