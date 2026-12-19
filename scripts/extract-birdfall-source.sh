#!/usr/bin/env bash
set -euo pipefail

# Extract the retained source archive into a clean, independently buildable
# Android project directory without touching the reference APK or archive.
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ARCHIVE="${ROOT}/Birdfall-branded-source.zip"
DEST="${ROOT}/birdfall-android"

if [[ ! -f "${ARCHIVE}" ]]; then
  echo "Missing source archive: ${ARCHIVE}" >&2
  exit 1
fi
if [[ -e "${DEST}" ]]; then
  echo "Refusing to overwrite existing directory: ${DEST}" >&2
  exit 1
fi

TMP="$(mktemp -d)"
trap 'rm -rf "${TMP}"' EXIT
unzip -q "${ARCHIVE}" -d "${TMP}"

PROJECT="${TMP}/joyride-0.1.25"
if [[ ! -f "${PROJECT}/settings.gradle.kts" || ! -f "${PROJECT}/app/build.gradle.kts" || ! -x "${PROJECT}/gradlew" ]]; then
  echo "Archive did not contain the expected Android Gradle project." >&2
  exit 1
fi

mkdir -p "${DEST}"
cp -a "${PROJECT}/." "${DEST}/"
echo "Extracted Android project to: ${DEST}"
echo "Project files: $(find "${DEST}" -type f | wc -l | tr -d ' ')"
echo "Reference archive and joyride.apk were not modified."
