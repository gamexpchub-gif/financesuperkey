#!/usr/bin/env bash
# Keeps https://admin.deencircle.online/test/apk on the latest GX Device Tester build by
# PULLING the APK from GitHub Actions — no SSH keys, no GitHub secrets.
#
# One-time install (run as root on the VPS):
#   bash deploy/apk-pull.sh --install
#     • installs GitHub CLI (gh) + unzip
#     • GitHub login in the terminal (shows a code; open the link on any phone/PC)
#     • revokes the old SSH deploy key (no longer used)
#     • installs /usr/local/bin/gx-apk-pull + a cron job (every 5 minutes)
#     • downloads the latest APK right away
#
# Manual update any time:   gx-apk-pull
set -euo pipefail

REPO="gamexpchub-gif/financesuperkey"
ARTIFACT="GX-Device-Tester-APK"
DIR="/var/www/gx-tester"
DEST="$DIR/GX-Device-Tester.apk"
STATE="$DIR/.artifact-id"

if [ "${1:-}" = "--install" ]; then
  export DEBIAN_FRONTEND=noninteractive
  if ! command -v gh >/dev/null 2>&1; then
    echo "== Installing GitHub CLI"
    command -v wget >/dev/null 2>&1 || apt-get install -y -qq wget
    mkdir -p -m 755 /etc/apt/keyrings
    wget -qO /etc/apt/keyrings/githubcli-archive-keyring.gpg https://cli.github.com/packages/githubcli-archive-keyring.gpg
    chmod go+r /etc/apt/keyrings/githubcli-archive-keyring.gpg
    echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/githubcli-archive-keyring.gpg] https://cli.github.com/packages stable main" \
      > /etc/apt/sources.list.d/github-cli.list
    apt-get update -qq
    apt-get install -y -qq gh
  fi
  command -v unzip >/dev/null 2>&1 || apt-get install -y -qq unzip

  if ! gh auth status >/dev/null 2>&1; then
    echo
    echo "== GitHub login: choose 'GitHub.com' → 'HTTPS' → 'Login with a web browser'."
    echo "   Copy the 8-character code it shows, open https://github.com/login/device on"
    echo "   your phone/PC, paste the code and approve. (Nothing secret to paste here.)"
    echo
    gh auth login --hostname github.com --git-protocol https --web
  fi

  echo "== Revoking the old SSH deploy key (not needed any more)"
  rm -f /root/gx_deploy_key /root/gx_deploy_key.pub
  [ -d /home/apkdeploy/.ssh ] && : > /home/apkdeploy/.ssh/authorized_keys || true

  mkdir -p "$DIR"
  install -m 755 "$0" /usr/local/bin/gx-apk-pull
  echo "*/5 * * * * root HOME=/root /usr/local/bin/gx-apk-pull >> /var/log/gx-apk-pull.log 2>&1" > /etc/cron.d/gx-apk-pull
  chmod 644 /etc/cron.d/gx-apk-pull
  echo "== Auto-update installed (every 5 minutes). Downloading the latest APK now…"
  exec /usr/local/bin/gx-apk-pull
fi

# ---- update run ----
ID=$(gh api "repos/$REPO/actions/artifacts?per_page=30&name=$ARTIFACT" \
      --jq '[.artifacts[] | select(.expired == false)] | sort_by(.created_at) | reverse | .[0].id // empty')
if [ -z "$ID" ]; then
  echo "$(date '+%F %T') no APK build found"
  exit 0
fi
if [ -f "$DEST" ] && [ -f "$STATE" ] && [ "$(cat "$STATE")" = "$ID" ]; then
  echo "$(date '+%F %T') already latest (artifact $ID)"
  exit 0
fi
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
curl -fsSL -H "Authorization: Bearer $(gh auth token)" -H "Accept: application/vnd.github+json" \
  -o "$TMP/apk.zip" "https://api.github.com/repos/$REPO/actions/artifacts/$ID/zip"
unzip -o -q "$TMP/apk.zip" -d "$TMP/x"
APK=$(find "$TMP/x" -name '*.apk' | head -n1)
[ -n "$APK" ] || { echo "no .apk inside artifact $ID"; exit 1; }
install -m 644 "$APK" "$DEST.tmp"
mv -f "$DEST.tmp" "$DEST"
echo "$ID" > "$STATE"
echo "$(date '+%F %T') updated → artifact $ID ($(du -h "$DEST" | cut -f1))"
echo "Live: https://admin.deencircle.online/test/apk"
