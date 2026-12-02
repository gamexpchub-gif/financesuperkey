#!/usr/bin/env bash
# One-time setup on the VPS (run as root):
#   bash setup-apk-hosting.sh
# • creates a restricted "apkdeploy" user that can only write the APK folder
# • creates /var/www/gx-tester and the nginx snippet for /test/apk
# • adds the snippet to the admin.deencircle.online nginx site and reloads nginx
# • prints the private deploy key to paste into GitHub → Settings → Secrets → VPS_SSH_KEY
set -euo pipefail

DOMAIN="admin.deencircle.online"
WEBDIR="/var/www/gx-tester"
SNIPPET="/etc/nginx/snippets/gx-tester.conf"
REPO_RAW="https://raw.githubusercontent.com/gamexpchub-gif/financesuperkey/claude/confident-dijkstra-3vpxg7/deploy/nginx-gx-tester.conf"

id apkdeploy >/dev/null 2>&1 || useradd -m -s /bin/bash apkdeploy
mkdir -p "$WEBDIR"
chown apkdeploy:www-data "$WEBDIR"
chmod 755 "$WEBDIR"

# Deploy key (only for the apkdeploy user)
install -d -m 700 -o apkdeploy -g apkdeploy /home/apkdeploy/.ssh
if [ ! -f /root/gx_deploy_key ]; then
  ssh-keygen -t ed25519 -N "" -C "github-actions-gx-tester" -f /root/gx_deploy_key >/dev/null
fi
grep -qf /root/gx_deploy_key.pub /home/apkdeploy/.ssh/authorized_keys 2>/dev/null || \
  printf 'restrict %s\n' "$(cat /root/gx_deploy_key.pub)" >> /home/apkdeploy/.ssh/authorized_keys
chown apkdeploy:apkdeploy /home/apkdeploy/.ssh/authorized_keys
chmod 600 /home/apkdeploy/.ssh/authorized_keys

# nginx snippet
mkdir -p /etc/nginx/snippets
if [ -f "$(dirname "$0")/nginx-gx-tester.conf" ]; then
  cp "$(dirname "$0")/nginx-gx-tester.conf" "$SNIPPET"
else
  curl -fsSL "$REPO_RAW" -o "$SNIPPET"
fi

# Include the snippet in the server block(s) for the domain (only once)
SITE=$(grep -rl "server_name[^;]*$DOMAIN" /etc/nginx/sites-enabled/ /etc/nginx/conf.d/ 2>/dev/null | grep -v '\.bak\.' | head -n1 || true)
if [ -z "$SITE" ]; then
  echo "!! Could not find an nginx server block for $DOMAIN."
  echo "   Add this line inside it manually:  include $SNIPPET;"
else
  SITE=$(readlink -f "$SITE")
  if ! grep -q "$SNIPPET" "$SITE"; then
    mkdir -p /root/nginx-backups
    cp "$SITE" "/root/nginx-backups/$(basename "$SITE").$(date +%s)"   # never inside nginx folders
    # insert after every 'server_name ... DOMAIN ...;' line (covers the :80 and :443 blocks)
    sed -i "/server_name[^;]*$DOMAIN[^;]*;/a\\    include $SNIPPET;" "$SITE"
  fi
  echo "nginx site: $SITE"
fi
nginx -t
systemctl reload nginx

echo
echo "=================================================================="
echo " Done. Now add 2 secrets in GitHub (repo → Settings → Secrets and"
echo " variables → Actions → New repository secret):"
echo
echo "   VPS_HOST    = $(curl -fsS4 https://ifconfig.me 2>/dev/null || hostname -I | awk '{print $1}')"
echo "   VPS_SSH_KEY = (everything between the lines below)"
echo "------------------------------------------------------------------"
cat /root/gx_deploy_key
echo "------------------------------------------------------------------"
echo " Then re-run the 'Build GX Device Tester APK' workflow. The APK will"
echo " be live at: https://$DOMAIN/test/apk"
echo "=================================================================="
