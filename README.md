# Drift X5 · app Android et Windows maison

App Android et Windows libre pour piloter une caméra **Drift X5** (et X5 Mini), sans compte ni serveur tiers.
Elle utilise l'[API publique de Drift](https://driftinnovation.com/blogs/support/apis-guideline-of-drift-devices) :
tout se passe entre le téléphone et la caméra, sur le réseau local.

## Fonctions

- **Connexion** : détection automatique (annonce UDP de la caméra et test du Wi-Fi de la caméra), adresse manuelle, mémorisation de la dernière caméra.
- **Configuration Wi-Fi de la caméra** : QR code `17|SSID|mot de passe|rtsp` à montrer à la caméra, ou fichier `fmcam.conf` à copier sur la carte SD (IP fixe possible).
- **Live** : aperçu en direct (RTSP, RTSP via TCP, ou flux H.264 brut sur le port 8001), état (batterie, carte SD, durée d'enregistrement), enregistrement, photo, zoom numérique, enregistrement avec nom de fichier.
- **Réglages** : exposition, filtre, champ de vision, résolution, cadence et débit (vidéo et flux), micro, voyant LED, incrustation de la date, miniatures, langue, mise à l'heure, réinitialisation, redémarrage, extinction.
- **Galerie** : liste des photos et vidéos de la carte SD, miniatures, visionneuse, lecture vidéo, téléchargement dans la galerie du téléphone (dossier `DriftX5`), suppression (une ou plusieurs).
- **Diffusion** : streaming RTMP (YouTube, Twitch, serveur perso) lancé depuis la caméra.
- **Haut-parleur** : lecture d'un son par la caméra (fichier sur la carte SD, fichier en ligne ou flux RTSP).
- **Console** : envoi de n'importe quelle commande et affichage de la réponse brute, journal copiable (utile pour le diagnostic).

## Confidentialité

- Seule l'adresse de la caméra est contactée. Aucune statistique, aucune publicité, aucun compte.
- L'app force son trafic sur le Wi-Fi pour joindre la caméra même quand ce Wi-Fi n'a pas Internet.
- Le seul accès éventuel à Internet : la détection de la taille d'un fichier audio distant, quand tu en indiques un.

## Installer

**Windows** : télécharge `DriftX5-Windows-x.y.z.zip` dans **Releases**, décompresse-le où tu veux, puis lance
`DriftX5\DriftX5.exe`. Rien à installer (le moteur vidéo VLC est inclus). Windows 10 ou 11, 64 bits.
Au premier lancement, SmartScreen peut afficher « Windows a protégé votre ordinateur » : clique sur
« Informations complémentaires » puis « Exécuter quand même ».

**Android** :
Télécharge l'APK dans **Releases** (ou dans l'onglet **Actions** → dernière compilation → `DriftX5-apk`),
puis ouvre-le sur le téléphone (autoriser l'installation depuis cette source). Android 8.0 minimum.

## Se connecter

**Mode 1 · Wi-Fi de la caméra** : active le Wi-Fi de la X5, connecte le téléphone au réseau `X5-xxxxx-5G`
(mot de passe par défaut `1234567890`), puis appuie sur **Rechercher**. Adresse habituelle : `192.168.42.1`.

**Mode 2 · La caméra rejoint ton Wi-Fi** : dans l'écran de connexion, saisis ton Wi-Fi puis montre le QR code
à la caméra en veille (ou copie `fmcam.conf` à la racine de la carte SD). La caméra s'annonce ensuite toute seule.

Si l'aperçu reste noir, change la **source de l'aperçu** dans l'onglet Live (RTSP ↔ H.264 brut).

## Compiler

Le dépôt se compile automatiquement à chaque push (GitHub Actions). En local : Android Studio, ou
`gradle assembleRelease` avec Gradle 8.14 et JDK 17.

Publier une version : crée une release (onglet Releases, nouveau tag `v1.x.y`) ; la compilation y joint l'APK automatiquement.

Pour que les mises à jour s'installent par-dessus l'ancienne version, l'APK doit toujours être signé avec la même clé :
renseigne les secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` et `KEY_PASSWORD` du dépôt.

## Licence

MIT. Projet indépendant, non affilié à Drift Innovation.
