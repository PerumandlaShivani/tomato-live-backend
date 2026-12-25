#!/bin/sh
# Lightweight Maven Wrapper (only-script) launcher for POSIX shells.
set -eu

SCRIPT_DIR="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
PROPS="$SCRIPT_DIR/.mvn/wrapper/maven-wrapper.properties"

if [ ! -f "$PROPS" ]; then
  echo "Error: $PROPS not found." >&2
  exit 1
fi

DISTRIBUTION_URL="$(grep '^distributionUrl=' "$PROPS" | cut -d= -f2- | tr -d '\r')"
ARCHIVE_NAME="$(basename "$DISTRIBUTION_URL")"
MAVEN_DIR_NAME="${ARCHIVE_NAME%-bin.zip}"
MAVEN_USER_HOME="${MAVEN_USER_HOME:-$HOME/.m2}"
DIST_DIR="$MAVEN_USER_HOME/wrapper/dists/$MAVEN_DIR_NAME"
MVN_BIN="$DIST_DIR/$MAVEN_DIR_NAME/bin/mvn"

if [ ! -x "$MVN_BIN" ]; then
  mkdir -p "$DIST_DIR"
  TMP_ZIP="$DIST_DIR/$ARCHIVE_NAME"
  if command -v curl >/dev/null 2>&1; then
    curl -fsSL "$DISTRIBUTION_URL" -o "$TMP_ZIP"
  elif command -v wget >/dev/null 2>&1; then
    wget -q "$DISTRIBUTION_URL" -O "$TMP_ZIP"
  else
    echo "Error: curl or wget is required to download Maven." >&2
    exit 1
  fi
  if command -v unzip >/dev/null 2>&1; then
    unzip -q -o "$TMP_ZIP" -d "$DIST_DIR"
  else
    echo "Error: unzip is required to extract Maven." >&2
    exit 1
  fi
  rm -f "$TMP_ZIP"
  chmod +x "$MVN_BIN"
fi

exec "$MVN_BIN" "$@"
