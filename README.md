# Fava Bean

Appli de bureau (GTK4 + libadwaita) pour discuter avec des personnages qui ont chacun leur **soul**.

## Lancer

    pip install -r requirements.txt     # google-genai, python-dotenv
    cp env.example .env                 # puis mets ta GEMINI_API_KEY
    ./main.py

`./install-desktop.sh` ajoute Fava Bean au menu des applications.

## Personnages

Un dossier par personnage dans `characters/` :

    characters/ethiam/
      soul.md          # le texte qui dicte le comportement (system prompt)
      character.toml   # name, description, model, surnom, relance_hours, interests, [[routine]]
      pfp.png          # photo de profil (optionnelle : .png .jpg .webp .gif)

On peut les créer et modifier depuis l'appli (bouton +, ou menu ⋮ > Modifier le personnage)
ou directement à la main dans le dossier. Dans un soul, une ligne de réponse = une bulle.

## Vraie vie

- **Routine** (`[[routine]]` dans `character.toml`, ou dans l'appli) : pendant une activité le perso
  est absent. S'il discutait récemment, il prévient en partant ; à son retour il dit « re » et répond
  aux messages reçus entre-temps. Son statut s'affiche dans l'en-tête (clic = routine complète).
- **Relance** (`relance_hours`) : s'il est dispo et que personne n'écrit, il écrit de lui-même, de façon
  variée : teaser (« tu devineras jamais… »), anecdote, question, pensée, vraie actu, et seulement
  parfois une réaction au silence.
- **Actus** (`interests`) : les relances « actu » prennent un vrai titre récent (moins de 7 jours) sur
  Google News (flux RSS, sans clé) lié à ses centres d'intérêt, et le perso le partage à sa façon.
- **Réponse ciblée** façon iMessage : maintenir une bulle appuyée > Répondre.
- Non-lus (pastille bleue), « écrit… », accusés Envoyé / Vu, notifications du bureau.
- Menu > « Rester actif en arrière-plan » : fermer la fenêtre garde l'appli active (Ctrl+Q pour quitter).
  Sinon, ce qui s'est passé pendant la fermeture est rattrapé au lancement.

## Données

Profil, photo et historiques sauvegardés dans `~/.local/share/fava-bean/`
(`profile.json`, `pfp.*`, `chats/<personnage>.json`, `state/<personnage>.json`).
