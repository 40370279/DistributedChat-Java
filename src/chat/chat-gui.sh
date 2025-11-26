#!/usr/bin/env bash
# Run the GUI node. Works from project root OR from src/chat.
# Usage:
#   ./chat-gui.sh <port>
#   ./chat-gui.sh <port> <join-ip> <join-port>

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"

# Detect project root (if script lives in src/chat, go two levels up)
if [[ "$SCRIPT_DIR" == */src/chat ]]; then
  ROOT="${SCRIPT_DIR%/src/chat}"
else
  ROOT="$SCRIPT_DIR"
fi

SRC="$ROOT/src"
BIN="$ROOT/bin"

[ -z "${1:-}" ] && { echo "Usage: $0 <port> [join-ip] [join-port]"; exit 1; }

# Always rebuild so classes match sources
rm -rf "$BIN"
mkdir -p "$BIN"
javac -d "$BIN" $(find "$SRC" -name "*.java")

if [ $# -eq 1 ]; then
  exec java -cp "$BIN" chat.ChatGuiNode "$1"
else
  exec java -cp "$BIN" chat.ChatGuiNode "$1" "$2" "$3"
fi
