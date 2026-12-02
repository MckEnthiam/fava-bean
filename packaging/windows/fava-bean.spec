# PyInstaller : construit dist/FavaBean (à lancer dans MSYS2 UCRT64, voir .github/workflows/release.yml)
from pathlib import Path

from PyInstaller.utils.hooks import collect_submodules

root = Path(SPECPATH).resolve().parent.parent

a = Analysis(
    [str(root / "main.py")],
    pathex=[str(root)],
    datas=[
        (str(root / "fava" / "style.css"), "fava"),
        (str(root / "characters"), "characters"),
        (str(root / "sounds"), "sounds"),
        (str(root / "data"), "data"),
    ],
    hiddenimports=["gi.repository.Adw", "gi.repository.Gtk", "gi.repository.Gdk", "gi.repository.GdkPixbuf",
                   "gi.repository.Graphene", "gi.repository.Pango", "cairo", "certifi", "dotenv", "winsound"]
    + collect_submodules("google.genai"),
    hooksconfig={
        "gi": {
            "icons": ["Adwaita"],
            "themes": ["Adwaita"],
            "languages": ["fr"],
            "module-versions": {"Gtk": "4.0", "Gdk": "4.0"},
        },
    },
)
pyz = PYZ(a.pure)
exe = EXE(pyz, a.scripts, [], exclude_binaries=True, name="FavaBean", console=False,
          icon=str(root / "packaging" / "windows" / "fava-bean.ico"))
coll = COLLECT(exe, a.binaries, a.datas, name="FavaBean")
