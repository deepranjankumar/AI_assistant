#!/usr/bin/env bash
# Downloads the AI models on this computer, verifies each against its SHA-256, and optionally
# copies them to the phone over USB, so the phone itself never needs to go online.
#
#   scripts/install-models.sh                 download the recommended set (about 3.7 GB)
#   scripts/install-models.sh --all           download every model in the catalog
#   scripts/install-models.sh --only ID ...   download specific models (ids are in tools/models.json)
#   add --push                                also copy them to the connected phone
#
# On the phone itself (Termux, see scripts/phone.sh) the models are downloaded straight into
# Download/DeepranjanAI on the phone, and --push hands them to the app through Termux's own
# connection to the phone.
#
# After --push, open the app: Settings > AI models > "Install copied files". The app verifies the
# checksums again before using anything.
source "$(dirname "$0")/common.sh"
command -v python3 >/dev/null 2>&1 || die "python3 is needed to read tools/models.json."
command -v curl >/dev/null 2>&1 || die "curl is needed to download."

MODE="recommended"; PUSH=0; ONLY=()
while [ $# -gt 0 ]; do
    case "$1" in
        --all) MODE="all" ;;
        --push) PUSH=1 ;;
        --only) MODE="only"; shift; while [ $# -gt 0 ] && [[ "$1" != --* ]]; do ONLY+=("$1"); shift; done; continue ;;
        *) die "Unknown option $1" ;;
    esac
    shift
done

if on_phone && [ -z "${MODELS_DIR:-}" ] && [ -d "$HOME/storage/downloads" ]; then MODELS_DIR="$HOME/storage/downloads/DeepranjanAI"; fi
DEST="${MODELS_DIR:-$ROOT/models}"
mkdir -p "$DEST"
LIST=$(python3 - "$MODE" "${ONLY[@]:-}" <<'PY'
import json, sys
mode, only = sys.argv[1], set(a for a in sys.argv[2:] if a)
for m in json.load(open("tools/models.json"))["models"]:
    if mode == "all" or (mode == "recommended" and m["recommended"]) or (mode == "only" and m["id"] in only):
        for f in m["files"]:
            print(m["id"], f["name"], f["url"], f["sha256"], f["bytes"])
PY
)
[ -n "$LIST" ] || die "No models selected."

FILES=()
while read -r ID NAME URL SHA BYTES; do
    OUT="$DEST/$NAME"
    if [ -f "$OUT" ] && [ "$(sha256_of "$OUT")" = "$SHA" ]; then echo "ok        $NAME (already downloaded and verified)"; FILES+=("$OUT"); continue; fi
    echo "download  $NAME ($((BYTES / 1000000)) MB)"
    curl -L --fail --retry 5 -C - -o "$OUT.part" "$URL"
    GOT=$(sha256_of "$OUT.part")
    if [ "$GOT" != "$SHA" ]; then mv "$OUT.part" "$OUT.rejected"; die "$NAME failed verification. Expected $SHA, got $GOT. The file was set aside as $NAME.rejected and must not be used."; fi
    mv "$OUT.part" "$OUT"
    echo "verified  $NAME"
    FILES+=("$OUT")
done <<< "$LIST"

if [ "$PUSH" = "1" ]; then
    need_adb; adb_one
    TARGET="/sdcard/Android/data/$APP_ID/files/import"
    if on_phone && [ "$DEST" = "$HOME/storage/downloads/DeepranjanAI" ]; then
        # The files are already on this phone's storage: copy them there, without sending 3.7 GB through adb.
        adb shell "mkdir -p $TARGET" >/dev/null 2>&1 || die "Could not reach the app's folder. Open the app once, then run this again."
        for f in "${FILES[@]}"; do
            n=$(basename "$f"); echo "push      $n"
            adb shell "cp '/sdcard/Download/DeepranjanAI/$n' '$TARGET/$n'" || die "Could not copy $n into the app's folder."
        done
        : > "$DEST/.copied-to-app"
        echo
        echo "Copied. In the app: Settings > AI models > Install copied files."
    elif adb shell "ls $TARGET" >/dev/null 2>&1 && adb push "${FILES[0]}" "$TARGET/" >/dev/null 2>&1; then
        for f in "${FILES[@]:1}"; do echo "push      $(basename "$f")"; adb push "$f" "$TARGET/"; done
        echo
        echo "Copied. On the phone: Settings > AI models > Install copied files."
    else
        # Some Android versions do not let a computer write into an app's own folder. Use Downloads instead.
        ALT="/sdcard/Download/DeepranjanAI"
        adb shell "mkdir -p $ALT" || die "Could not write to the phone's storage. Is the phone unlocked and was the app opened once?"
        for f in "${FILES[@]}"; do echo "push      $(basename "$f")"; adb push "$f" "$ALT/"; done
        echo
        echo "Copied to Downloads/DeepranjanAI on the phone."
        echo "On the phone: Settings > AI models > Import from file, and pick each file (keep the file names unchanged;"
        echo "the app recognises them and verifies the checksums). Voice and speaker archives (.tar.bz2) are imported the same way"
        echo "from the Language model section's Import button."
    fi
else
    echo
    echo "Models are in $DEST. Run again with --push to copy them to the phone."
fi
