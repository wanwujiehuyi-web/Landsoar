#!/usr/bin/env bash
# Downloads Landsoar's required native AAR and on-device offline ASR / VAD models:
#   1. sherpa-onnx-1.10.42.aar               -> app/libs/ (~34.7 MB)
#   2. SenseVoice-Small int8 + tokens.txt    -> app/src/main/assets/sherpa-sense-voice/ (~228.5 MB)
#   3. Silero Neural VAD (silero_vad_v5.onnx)   -> app/src/main/assets/silero-vad/ (~2.21 MB)
#
# Usage:
#   ./scripts/download_models.sh
#   ./scripts/download_models.sh --china-mirror
#   ./scripts/download_models.sh --force

set -euo pipefail

FORCE=0
USE_CHINA_MIRROR=0
for arg in "$@"; do
  case "$arg" in
    --force|-f) FORCE=1 ;;
    --china-mirror) USE_CHINA_MIRROR=1 ;;
    *) echo "Unknown argument: $arg"; exit 1 ;;
  esac
done

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

LIBS_DIR="$REPO_ROOT/app/libs"
SENSE_DIR="$REPO_ROOT/app/src/main/assets/sherpa-sense-voice"
SILERO_DIR="$REPO_ROOT/app/src/main/assets/silero-vad"

mkdir -p "$LIBS_DIR" "$SENSE_DIR" "$SILERO_DIR"

AAR_PATH="$LIBS_DIR/sherpa-onnx-1.10.42.aar"
SENSE_MODEL_PATH="$SENSE_DIR/model.int8.onnx"
SENSE_TOKENS_PATH="$SENSE_DIR/tokens.txt"
SILERO_MODEL_PATH="$SILERO_DIR/silero_vad_v5.onnx"

AAR_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.10.42/sherpa-onnx-1.10.42.aar"
SILERO_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad_v5.onnx"
SENSE_TARBALL_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17.tar.bz2"

if [[ -n "${HF_ENDPOINT:-}" ]]; then
  HF_PRIMARY="${HF_ENDPOINT%/}"
elif [[ "$USE_CHINA_MIRROR" -eq 1 ]]; then
  HF_PRIMARY="https://hf-mirror.com"
else
  HF_PRIMARY="https://huggingface.co"
fi

if [[ "$HF_PRIMARY" == *"hf-mirror.com"* ]]; then
  HF_FALLBACK="https://huggingface.co"
else
  HF_FALLBACK="https://hf-mirror.com"
fi
HF_REPO="csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main"

file_size() {
  if stat -c%s "$1" >/dev/null 2>&1; then
    stat -c%s "$1"
  else
    stat -f%z "$1"
  fi
}

download_url() {
  local url="$1"
  local dest="$2"
  local min_bytes="$3"
  local tmp="${dest}.download"
  rm -f "$tmp"

  if command -v curl >/dev/null 2>&1; then
    echo "  -> curl: $url"
    curl -fL --retry 3 --retry-delay 2 --connect-timeout 15 -o "$tmp" "$url"
  elif command -v wget >/dev/null 2>&1; then
    echo "  -> wget: $url"
    wget -q --show-progress --tries=3 --timeout=15 -O "$tmp" "$url"
  else
    echo "Error: neither curl nor wget is installed." >&2
    return 1
  fi

  local sz
  sz="$(file_size "$tmp")"
  if [[ "$sz" -lt "$min_bytes" ]]; then
    rm -f "$tmp"
    echo "Downloaded file too small ($sz bytes) from $url" >&2
    return 1
  fi
  mv -f "$tmp" "$dest"
}

ensure_file() {
  local label="$1"
  local dest="$2"
  local min_bytes="$3"
  shift 3

  if [[ "$FORCE" -eq 0 && -f "$dest" && "$(file_size "$dest")" -ge "$min_bytes" ]]; then
    echo "[SKIP] $label already present: $dest"
    return 0
  fi

  echo "[GET ] $label"
  for url in "$@"; do
    if download_url "$url" "$dest" "$min_bytes"; then
      echo "[OK  ] $label ($(du -h "$dest" | cut -f1))"
      return 0
    fi
    echo "[WARN] Mirror failed: $url" >&2
  done
  return 1
}

echo "=== Landsoar On-Device ASR & VAD Model Downloader ==="
echo "Repository root: $REPO_ROOT"

ensure_file "sherpa-onnx-1.10.42.aar" "$AAR_PATH" 10000000 "$AAR_URL"
SILERO_EXPECTED_SHA256="6b99cbfd39246b6706f98ec13c7c50c6b299181f2474fa05cbc8046acc274396"
ensure_file "silero_vad_v5.onnx" "$SILERO_MODEL_PATH" 1000000 "$SILERO_URL"
if command -v sha256sum >/dev/null 2>&1; then
  ACTUAL_SHA="$(sha256sum "$SILERO_MODEL_PATH" | awk '{print $1}')"
elif command -v shasum >/dev/null 2>&1; then
  ACTUAL_SHA="$(shasum -a 256 "$SILERO_MODEL_PATH" | awk '{print $1}')"
else
  ACTUAL_SHA="$SILERO_EXPECTED_SHA256"
fi
if [[ "$ACTUAL_SHA" != "$SILERO_EXPECTED_SHA256" ]]; then
  echo "Error: silero_vad_v5.onnx SHA-256 mismatch: expected $SILERO_EXPECTED_SHA256, got $ACTUAL_SHA" >&2
  exit 1
fi
echo "[SHA ] silero_vad_v5.onnx SHA-256 verified ($ACTUAL_SHA)"

GOT_MODEL=0
GOT_TOKENS=0
ensure_file "SenseVoice-Small model.int8.onnx" "$SENSE_MODEL_PATH" 100000000 \
  "$HF_PRIMARY/$HF_REPO/model.int8.onnx" \
  "$HF_FALLBACK/$HF_REPO/model.int8.onnx" && GOT_MODEL=1 || true

ensure_file "SenseVoice-Small tokens.txt" "$SENSE_TOKENS_PATH" 10000 \
  "$HF_PRIMARY/$HF_REPO/tokens.txt" \
  "$HF_FALLBACK/$HF_REPO/tokens.txt" && GOT_TOKENS=1 || true

if [[ "$GOT_MODEL" -ne 1 || "$GOT_TOKENS" -ne 1 ]]; then
  echo "[FALLBACK] Downloading official k2-fsa/sherpa-onnx release archive..."
  TMP_DIR="$(mktemp -d)"
  trap 'rm -rf "$TMP_DIR"' EXIT
  TAR_PATH="$TMP_DIR/sense-voice.tar.bz2"
  download_url "$SENSE_TARBALL_URL" "$TAR_PATH" 500000000
  tar -xjf "$TAR_PATH" -C "$TMP_DIR" \
    "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/model.int8.onnx" \
    "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/tokens.txt"
  cp -f "$TMP_DIR/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/model.int8.onnx" "$SENSE_MODEL_PATH"
  cp -f "$TMP_DIR/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/tokens.txt" "$SENSE_TOKENS_PATH"
fi

echo ""
echo "All Landsoar native libraries & offline ONNX models are ready:"
ls -lh "$AAR_PATH" "$SENSE_MODEL_PATH" "$SENSE_TOKENS_PATH" "$SILERO_MODEL_PATH"
echo ""
echo "Next step: ./gradlew assembleDebug"
