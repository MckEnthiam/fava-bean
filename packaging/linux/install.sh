#!/usr/bin/env bash
# Installe Fava Bean pour l'utilisateur courant (pas besoin de sudo).
set -euo pipefail
SRC="$(cd "$(dirname "$0")" && pwd)"
APP="${XDG_DATA_HOME:-$HOME/.local/share}/fava-bean-app"
BIN="$HOME/.local/bin"
APPS="${XDG_DATA_HOME:-$HOME/.local/share}/applications"
ICONS="${XDG_DATA_HOME:-$HOME/.local/share}/icons/hicolor"
ID=io.github.favabean.FavaBean

if ! python3 -c "import sys; assert sys.version_info >= (3, 11)
import gi; gi.require_version('Gtk', '4.0'); gi.require_version('Adw', '1')
from gi.repository import Gtk, Adw" 2>/dev/null; then
  echo "Il manque Python 3.11+, GTK 4 ou libadwaita. Installe-les puis relance ce script :"
  echo "  Fedora        : sudo dnf install python3-gobject gtk4 libadwaita"
  echo "  Ubuntu/Debian : sudo apt install python3-gi python3-venv gir1.2-gtk-4.0 gir1.2-adw-1"
  echo "  Arch          : sudo pacman -S python-gobject gtk4 libadwaita"
  exit 1
fi

echo "Installation dans $APP…"
rm -rf "$APP"
mkdir -p "$APP" "$BIN" "$APPS"
cp -r "$SRC/fava" "$SRC/characters" "$SRC/sounds" "$SRC/data" "$SRC/main.py" "$SRC/requirements.txt" \
      "$SRC/uninstall.sh" "$APP/"
touch "$APP/INSTALLED"

python3 -m venv --system-site-packages "$APP/venv"
"$APP/venv/bin/pip" install --quiet --disable-pip-version-check -r "$APP/requirements.txt"

cat > "$BIN/fava-bean" <<LAUNCH
#!/bin/sh
exec "$APP/venv/bin/python" "$APP/main.py" "\$@"
LAUNCH
chmod +x "$BIN/fava-bean"

mkdir -p "$ICONS/scalable/apps"
cp "$APP/data/$ID.svg" "$ICONS/scalable/apps/"
cat > "$APPS/$ID.desktop" <<DESKTOP
[Desktop Entry]
Type=Application
Name=Fava Bean
Comment=Discute avec tes personnages
Exec=$BIN/fava-bean
Icon=$ICONS/scalable/apps/$ID.svg
Terminal=false
Categories=Network;Chat;
StartupWMClass=$ID
X-GNOME-UsesNotifications=true
DESKTOP
update-desktop-database "$APPS" 2>/dev/null || true

echo "Fava Bean est installé : cherche-le dans le menu des applications (ou lance « fava-bean »)."
