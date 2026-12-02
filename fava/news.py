"""Actualités réelles pour les relances, via les flux RSS de Google News (sans clé ni quota).

Seuls les centres d'intérêt du perso (ex : « jeux de combat ») partent dans la requête.
"""

import email.utils
import random
import ssl
import threading
import time
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET

from gi.repository import GLib

MAX_AGE_DAYS = 7
USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) FavaBean"


def _ssl_context() -> ssl.SSLContext:
    try:  # certificats fournis avec l'appli (version Windows empaquetée)
        import certifi

        return ssl.create_default_context(cafile=certifi.where())
    except ImportError:
        return ssl.create_default_context()


def _fetch(query: str) -> list[dict]:
    q = urllib.parse.quote(f"{query} when:{MAX_AGE_DAYS}d")
    url = f"https://news.google.com/rss/search?q={q}&hl=fr&gl=FR&ceid=FR:fr"
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=15, context=_ssl_context()) as resp:
        root = ET.fromstring(resp.read())
    items = []
    for it in root.findall("./channel/item"):
        title, source = it.findtext("title") or "", it.findtext("source") or ""
        if source and title.endswith(f" - {source}"):
            title = title[: -len(source) - 3]
        try:
            ts = email.utils.parsedate_to_datetime(it.findtext("pubDate")).timestamp()
        except (TypeError, ValueError):
            ts = 0
        if title and time.time() - ts < MAX_AGE_DAYS * 86400:
            items.append({"title": title.strip(), "source": source, "time": ts})
    return items


def pick_headline_async(interests: list[str], seen: list[str], callback) -> None:
    """callback(actu ou None) sur le thread GTK. Évite les titres déjà partagés (seen)."""

    def done(item):
        callback(item)
        return GLib.SOURCE_REMOVE

    def work():
        item = None
        try:
            topics = random.sample(interests, len(interests))
            for topic in topics[:2]:  # au plus 2 essais
                fresh = [i for i in _fetch(topic) if i["title"] not in seen]
                if fresh:
                    fresh.sort(key=lambda i: -i["time"])
                    item = dict(random.choice(fresh[:10]), topic=topic)
                    break
        except Exception as e:  # noqa: BLE001 — pas de réseau, flux cassé… : pas d'actu cette fois
            print(f"[Actus] {e}")
        GLib.idle_add(done, item)

    threading.Thread(target=work, daemon=True).start()
