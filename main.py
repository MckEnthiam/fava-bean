#!/usr/bin/env python3
"""Fava Bean : lance l'application de bureau."""

import sys
from pathlib import Path

import gi

gi.require_version("Gtk", "4.0")
gi.require_version("Adw", "1")

sys.path.insert(0, str(Path(__file__).resolve().parent))

from fava.app import FavaBeanApp  # noqa: E402

if __name__ == "__main__":
    sys.exit(FavaBeanApp().run(sys.argv))
