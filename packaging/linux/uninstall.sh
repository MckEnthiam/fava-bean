#!/usr/bin/env bash
# Désinstalle Fava Bean. Tes conversations (~/.local/share/fava-bean) sont gardées.
set -euo pipefail
D="${XDG_DATA_HOME:-$HOME/.local/share}"
ID=io.github.favabean.FavaBean
rm -rf "$D/fava-bean-app" "$HOME/.local/bin/fava-bean" "$D/applications/$ID.desktop" \
       "$D/icons/hicolor/scalable/apps/$ID.svg"
echo "Fava Bean est désinstallé. Tes conversations sont toujours dans $D/fava-bean."
