#!/usr/bin/env bash
# Ajoute Fava Bean au menu des applications (pour l'utilisateur courant).
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
DEST="$HOME/.local/share/applications/io.github.favabean.FavaBean.desktop"
mkdir -p "$(dirname "$DEST")"
cat > "$DEST" <<DESKTOP
[Desktop Entry]
Type=Application
Name=Fava Bean
Comment=Discute avec tes personnages
Exec=python3 "$DIR/main.py"
Path=$DIR
Icon=$HOME/.local/share/icons/hicolor/scalable/apps/io.github.favabean.FavaBean.svg
Terminal=false
Categories=Network;Chat;
StartupWMClass=io.github.favabean.FavaBean
X-GNOME-UsesNotifications=true
DESKTOP
ICONS="$HOME/.local/share/icons/hicolor"
mkdir -p "$ICONS/scalable/apps"
cp "$DIR/data/io.github.favabean.FavaBean.svg" "$ICONS/scalable/apps/"
for size in 48 128 256; do
  mkdir -p "$ICONS/${size}x${size}/apps"
  python3 -W ignore -c "import gi,sys; gi.require_version('GdkPixbuf','2.0'); from gi.repository import GdkPixbuf
GdkPixbuf.Pixbuf.new_from_file_at_size(sys.argv[1], $size, $size).savev(sys.argv[2], 'png', [], [])" \
    "$DIR/data/io.github.favabean.FavaBean.svg" "$ICONS/${size}x${size}/apps/io.github.favabean.FavaBean.png"
done
touch "$ICONS"
gtk-update-icon-cache -q "$HOME/.local/share/icons/hicolor" 2>/dev/null || true
update-desktop-database "$(dirname "$DEST")" 2>/dev/null || true
echo "Installé : $DEST"
