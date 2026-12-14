#!/usr/bin/env bash
# helm run --key MUSE_LOGS_KEY -- tools/logs.sh list
# helm run --key MUSE_LOGS_KEY -- tools/logs.sh get ABC123DEF0
set -euo pipefail
if [[ -z "${MUSE_LOGS_KEY:-}" && -f "$HOME/.config/muse/logs-key" ]]; then
  MUSE_LOGS_KEY=$(<"$HOME/.config/muse/logs-key")
fi
: "${MUSE_LOGS_KEY:?Run with helm run --key MUSE_LOGS_KEY -- tools/logs.sh}"
site=https://muse-huddle.haseebullahbutt-muse.workers.dev/logs
read_logs() {
  printf 'Authorization: Bearer %s\n' "$MUSE_LOGS_KEY" | curl --fail --silent --show-error --header @- "$@"
}
case "${1:-list}" in
  list) read_logs "$site" | python3 -m json.tool ;;
  get)
    code=${2^^}
    [[ "$code" =~ ^[A-F0-9]{10}$ ]] || { echo 'Use the 10 characters shown in Muse.' >&2; exit 2; }
    read_logs "$site/$code" --output "Muse-$code.zip" --remove-on-error
    echo "Saved Muse-$code.zip"
    ;;
  *) echo 'Use list or get CODE.' >&2; exit 2 ;;
esac
