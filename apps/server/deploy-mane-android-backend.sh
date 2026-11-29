#!/usr/bin/env bash
set -euo pipefail
umask 077

revision=${1:-}
if [[ $# != 1 || ! "$revision" =~ ^[0-9a-f]{40}$ ]]; then
  echo 'Usage: bash deploy-mane-android-backend.sh COMMIT_SHA' >&2
  exit 2
fi

case "$(hostname -s):$(id -un)" in
  oracle-cloud-core:ubuntu) node=staging-a ;;
  unipro-tp-li:disnana) node=staging-b ;;
  *) echo 'Run as the Android auth service user on staging-a or staging-b.' >&2; exit 1 ;;
esac

unit=mane-android-auth.service
install_dir="$HOME/.local/share/mane-android-auth"
dropin_dir="$HOME/.config/systemd/user/$unit.d"
dropin="$dropin_dir/99-v8-backend.conf"
candidate="$install_dir/mane-android-auth-${revision:0:12}"
source_repo="$HOME/mane-receipt-prepare-00eb981/source"
origin=http://127.0.0.1:8081

mkdir -p -- "$install_dir"
exec 9>"$install_dir/v8-backend.lock"
flock -n 9 || { echo 'Another Android backend update is running.' >&2; exit 1; }

status() {
  curl -sS --max-time 3 -o /dev/null -w '%{http_code}' "$@"
}

running_binary() {
  local pid
  pid=$(systemctl --user show -p MainPID --value "$unit") || return 1
  [[ "$pid" =~ ^[1-9][0-9]*$ ]] || return 1
  readlink -- "/proc/$pid/exe"
}

history_ready() {
  [[ $(status -H 'Content-Type: application/json' -d '{}' "$origin/v1/credits/history") == 401 ]]
}

if [[ $(running_binary) == "$candidate" ]] && history_ready; then
  printf '%s already active at %s\n' "$node" "$revision"
  exit 0
fi
work=$(mktemp -d "$install_dir/.build.XXXXXXXX")
rollback=0
restore_override() {
  if [[ -f "$work/previous.conf" ]]; then
    mv -T -- "$work/previous.conf" "$dropin"
  else
    rm -f -- "$dropin"
  fi
}

cleanup() {
  local exit_status=$?
  trap - EXIT HUP INT TERM
  if (( rollback )); then
    if restore_override && systemctl --user daemon-reload && systemctl --user restart "$unit"; then
      restored=0
      for attempt in {1..12}; do
        if [[ $(running_binary) == "$previous" ]] && [[ $(status "$origin/v1/me") == 401 ]]; then
          printf '%s rolled back to %s\n' "$node" "$previous" >&2
          restored=1
          break
        fi
        sleep 1
      done
      (( restored )) || echo 'Rollback health check failed. Check systemctl --user status.' >&2
    else
      echo 'Automatic rollback failed. Check systemctl --user status.' >&2
    fi
  fi
  rm -rf -- "$work"
  exit "$exit_status"
}
trap cleanup EXIT
trap 'exit 130' HUP INT TERM

if ! git -C "$source_repo" cat-file -e "$revision^{commit}" 2>/dev/null; then
  GIT_TERMINAL_PROMPT=0 git -C "$source_repo" fetch --no-tags \
    https://github.com/disnana/DisnanaMoneyManagement.git "$revision"
fi
git -C "$source_repo" archive "$revision" apps/server | tar -xf - -C "$work"
(
  cd "$work/apps/server"
  CGO_ENABLED=0 go build -mod=readonly -buildvcs=false -trimpath -o "$work/auth" ./cmd/mane-android-auth
)

pid=$(systemctl --user show -p MainPID --value "$unit")
previous=$(running_binary)
[[ -x "$previous" && $(status "$origin/v1/me") == 401 ]]
write_override() {
  printf '[Service]\nExecStart=\nExecStart=%%h/.local/share/mane-android-auth/%s\n' "$1"
}
if [[ -e "$dropin" || -L "$dropin" ]]; then
  if [[ ! -f "$dropin" || -L "$dropin" || "${previous%/*}" != "$install_dir" ||
    ! "${previous##*/}" =~ ^mane-android-auth-[0-9a-f]{12}$ ]] ||
    ! cmp -s -- "$dropin" <(write_override "${previous##*/}"); then
    echo 'Existing Android backend override does not match the running managed binary.' >&2
    exit 1
  fi
  ln -- "$dropin" "$work/previous.conf"
fi
receipt_status=$(status "$origin/v1/ai/receipt-config")
[[ "$receipt_status" == 401 || "$receipt_status" == 404 ]]
timeout 60s python3 - "$pid" "$node" "$work/auth" "$receipt_status" <<'PY'
import os
import sys
from pathlib import Path

pid, node, binary, receipt_status = sys.argv[1:]
proc = Path("/proc") / pid
env = dict(part.split(b"=", 1) for part in (proc / "environ").read_bytes().split(b"\0") if part)
if (
    env.get(b"MANE_NODE_ID") != os.fsencode(node)
    or env.get(b"MANE_AUTH_STAGING") != b"1"
    or env.get(b"MANE_SCYLLA_KEYSPACE") != b"mane_staging"
    or env.get(b"MANE_ANDROID_SHARED_SESSIONS") != b"1"
    or not env.get(b"MANE_SCYLLA_HOSTS")
    or (env.get(b"MANE_RECEIPT_ENABLED") == b"1") != (receipt_status == "401")
):
    raise SystemExit("Unexpected environment for the running Android auth service.")
os.chdir(proc / "cwd")
os.execve(binary, [binary, "--check-config"], env)
PY
[[ $(systemctl --user show -p MainPID --value "$unit") == "$pid" ]]

install -m 700 -- "$work/auth" "$work/install-ready"
mv -T -- "$work/install-ready" "$candidate"
mkdir -p -- "$dropin_dir"
write_override "${candidate##*/}" > "$work/override.conf"
if [[ -f "$work/previous.conf" ]]; then
  [[ "$dropin" -ef "$work/previous.conf" ]]
  mv -T -- "$work/override.conf" "$dropin"
else
  ln -- "$work/override.conf" "$dropin"
fi
rollback=1
systemctl --user daemon-reload
systemctl --user restart "$unit"
for attempt in {1..12}; do
  if [[ $(running_binary) == "$candidate" ]] &&
    [[ $(status "$origin/v1/me") == 401 ]] &&
    [[ $(status "$origin/v1/ai/receipt-config") == "$receipt_status" ]] &&
    history_ready; then
    rollback=0
    printf '%s OK %s — /v1/me 401, receipt-config %s, credit-history 401\n' "$node" "$revision" "$receipt_status"
    exit 0
  fi
  sleep 1
done
echo 'The new Android auth service did not pass its health checks.' >&2
exit 1
