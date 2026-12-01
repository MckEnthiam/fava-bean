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
Icon=user-available-symbolic
Terminal=false
Categories=Network;Chat;
StartupWMClass=io.github.favabean.FavaBean
DESKTOP
update-desktop-database "$(dirname "$DEST")" 2>/dev/null || true
echo "Installé : $DEST"
