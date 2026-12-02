#!/usr/bin/env bash
# Repairs the /test/apk setup after the first setup run:
#  1. moves nginx backup files (*.bak.*) OUT of nginx's config folders — nginx was loading
#     them as extra sites, which caused "limit_req_zone ... already bound" and a failed test
#  2. makes sure /test/apk is included once in the real admin.deencircle.online site
#  3. tests + reloads nginx
#  4. replaces the deploy key with a new one (the old one was shared) — paste the new key ONLY
#     into the GitHub secret VPS_SSH_KEY
set -euo pipefail
DOMAIN="admin.deencircle.online"
SNIPPET="/etc/nginx/snippets/gx-tester.conf"
BK="/root/nginx-backups"
HERE="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$BK" /etc/nginx/snippets /var/www/gx-tester

echo "== 1) Moving backup files out of nginx folders"
for d in /etc/nginx/sites-enabled /etc/nginx/sites-available /etc/nginx/conf.d; do
  for f in "$d"/*.bak.*; do
    [ -e "$f" ] || [ -L "$f" ] || continue
    mv "$f" "$BK/" && echo "   moved $f -> $BK/"
  done
done

echo "== 2) Installing /test/apk snippet"
cp "$HERE/nginx-gx-tester.conf" "$SNIPPET"
SITE=""
for f in /etc/nginx/sites-enabled/* /etc/nginx/conf.d/*.conf; do
  [ -e "$f" ] || continue
  if grep -q "server_name[^;]*$DOMAIN" "$f"; then SITE="$(readlink -f "$f")"; break; fi
done
if [ -z "$SITE" ]; then
  echo "!! No nginx site found for $DOMAIN — add 'include $SNIPPET;' inside its server block manually."
  exit 1
fi
echo "   site file: $SITE"
if ! grep -q "$SNIPPET" "$SITE"; then
  cp "$SITE" "$BK/$(basename "$SITE").$(date +%s)"
  sed -i "/server_name[^;]*$DOMAIN[^;]*;/a\\    include $SNIPPET;" "$SITE"
  echo "   include added"
else
  echo "   include already present"
fi

echo "== 3) Testing nginx"
nginx -t
systemctl reload nginx
echo "   nginx reloaded"

echo "== 4) New deploy key (old one is revoked)"
id apkdeploy >/dev/null 2>&1 || useradd -m -s /bin/bash apkdeploy
chown apkdeploy:www-data /var/www/gx-tester && chmod 755 /var/www/gx-tester
rm -f /root/gx_deploy_key /root/gx_deploy_key.pub
ssh-keygen -t ed25519 -N "" -C "github-actions-gx-tester" -f /root/gx_deploy_key >/dev/null
install -d -m 700 -o apkdeploy -g apkdeploy /home/apkdeploy/.ssh
printf 'restrict %s\n' "$(cat /root/gx_deploy_key.pub)" > /home/apkdeploy/.ssh/authorized_keys
chown apkdeploy:apkdeploy /home/apkdeploy/.ssh/authorized_keys
chmod 600 /home/apkdeploy/.ssh/authorized_keys

echo "== 5) Check (404 is expected until the APK is uploaded)"
curl -skI --resolve "$DOMAIN:443:127.0.0.1" "https://$DOMAIN/test/apk" | head -3 || true

echo
echo "=================================================================="
echo " Put this NEW key into GitHub secret VPS_SSH_KEY (do not share it):"
echo "   GitHub → repo → Settings → Secrets and variables → Actions"
echo "   (edit VPS_SSH_KEY, or create it; also VPS_HOST = 200.234.32.137)"
echo "------------------------------------------------------------------"
cat /root/gx_deploy_key
echo "------------------------------------------------------------------"
echo " Then: Actions → Build GX Device Tester APK → Run workflow"
echo "=================================================================="
