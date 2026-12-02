# Fava Bean

Appli de bureau (GTK4 + libadwaita) pour discuter avec des personnages qui ont chacun leur **soul**.

## Installer

- **Linux** : télécharge `FavaBean-…-linux.tar.gz` dans les Releases, décompresse, puis `./install.sh`.
  Il faut GTK 4 et libadwaita (le script indique la commande pour ta distribution s'ils manquent).
- **Windows** : télécharge `FavaBean-…-windows-setup.exe` dans les Releases et lance-le.

Au premier lancement, mets ta clé Gemini (gratuite : https://aistudio.google.com/apikey) dans *Mon profil*.

## Lancer depuis le code

    pip install -r requirements.txt     # google-genai, python-dotenv
    cp env.example .env                 # ou mets la clé dans Mon profil
    ./main.py

`./install-desktop.sh` ajoute cette version au menu des applications.

## Publier une version

    git tag v0.4.0-linux && git tag v0.4.0-windows && git push --tags

GitHub Actions construit l'archive Linux et l'installateur Windows (MSYS2 + PyInstaller + Inno Setup)
et crée une release pour chacun (`.github/workflows/release.yml`).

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
- Photos et fichiers : bouton +, glisser-déposer ou Ctrl+V d'une image. Le perso voit les images,
  PDF, textes et audios (Gemini), et sait qu'un autre type de fichier a été envoyé.
- Apparence façon iMessage, couleurs vérifiées pour rester lisibles en thème clair et sombre.
- Non-lus (point bleu), « • • • » quand le perso écrit, Distribué / Lu.
- Notifications avec la photo du perso et son message, et un son (`sounds/notification.mp3`,
  désactivable dans le menu). Appli au premier plan : bandeau en bas avec « Voir ».
- Barre des discussions masquable : bouton en haut à gauche ou F9.
- Réactions (❤️ 👍 👎 😂 ‼️ ❓) : maintenir une bulle. Le perso voit tes réactions, et peut lui aussi
  réagir à tes messages, parfois sans rien répondre (ex. 😂 sur un « mdr »).
- Recherche (Ctrl+F) dans les noms et les messages ; Entrée ouvre le premier résultat.
- Clic droit / appui long sur une discussion : épingler en haut, marquer comme non lu.
- Brouillons : un message pas envoyé reste dans le champ (et « Brouillon » dans la liste), même après redémarrage.
- Menu > « Rester actif en arrière-plan » : fermer la fenêtre garde l'appli active (Ctrl+Q pour quitter).
  Sinon, ce qui s'est passé pendant la fermeture est rattrapé au lancement.

## Données

Profil, photo et historiques sauvegardés dans `~/.local/share/fava-bean/` (Windows : `%LOCALAPPDATA%\fava-bean`)
(`profile.json`, `pfp.*`, `chats/`, `state/`, `attachments/`).
