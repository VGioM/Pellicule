<div align="center">

# 🎞️ Pellicule

**Tes photos et vidéos, bien rangées et faciles à retrouver. Tout est analysé sur le téléphone : rien ne part dans le cloud.**

[![Dernière version](https://img.shields.io/github/v/release/VGioM/Pellicule?label=version&color=e8604c)](../../releases/latest)
![Android 11+](https://img.shields.io/badge/Android-11%2B-3ddc84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7f52ff?logo=kotlin&logoColor=white)
[![Licence GPL-3.0](https://img.shields.io/badge/licence-GPL--3.0-blue)](LICENSE)

<img src="docs/screenshots/1-photos.png" width="200" alt="Chronologie" />
<img src="docs/screenshots/3-recherche.png" width="200" alt="Recherche" />
<img src="docs/screenshots/4-resultats.png" width="200" alt="Recherche « voiture rouge »" />
<img src="docs/screenshots/5-albums.png" width="200" alt="Albums" />


</div>

---

Pensée pour GrapheneOS (et tout Android 11+), en remplacement de Google Photos : la même recherche « intelligente » (« chien sur la plage », « voiture rouge », le nom d'une personne, une ville…), mais avec des modèles d'IA embarqués dans l'appli. Pas de compte, pas de serveur.

## ✨ Fonctions

### Voir
| | |
|---|---|
| 🗓️ **Chronologie** | Toutes les photos et vidéos par jour (« Aujourd'hui », « Hier », « Lundi »…) ou par mois ; pincer pour changer la taille des vignettes ; ascenseur rapide avec la date. |
| ✨ **Souvenirs** | « Il y a 1 an », « Il y a 2 ans »… en haut de la chronologie. |
| 🖼️ **Visionneuse** | Balayer, zoomer (pincer, double toucher), glisser vers le bas pour fermer, diaporama, infos (date, appareil, objectif, réglages, taille, lieu). |
| 🎬 **Vidéos et photos animées** | Lecteur intégré (avance/retour rapide) ; les photos animées des Pixel (« Motion Photos ») se lisent d'un toucher. **Couper une vidéo** : deux poignées sur une bande d'images, la copie garde la date de l'original. |
| 📚 **Albums** | **Tes albums** : rassemble des photos sans les déplacer ni les copier (une photo peut être dans plusieurs albums). Et aussi : favoris, vidéos, captures d'écran, et chaque dossier de photos (appareil photo, téléchargements…) ; un dossier peut être masqué de la chronologie (autocollants d'une messagerie…). |

### Retrouver
| | |
|---|---|
| 🔎 **Recherche par le contenu** | Écris ce que tu cherches, en français : « plage », « chat », « coucher de soleil », « homme en costume », « parapluie »… |
| 🙂 **Personnes** | Les visages sont regroupés automatiquement ; donne-leur un nom, puis cherche-les par ce nom. Même nom sur deux groupes : ils sont réunis. |
| 📍 **Lieux et carte** | Les photos rangées par ville, et **sur une carte du monde** (zoom, photos regroupées par endroit). Base de 65 000 villes et fond de carte inclus dans l'appli : aucune requête en ligne. |
| 🐾 **Choses** | Catégories automatiques : animaux, chiens, chats, nourriture, plages, montagnes, neige, documents, peintures… |
| 💻 **Partage Wi-Fi** | Réglages › Partage Wi-Fi : depuis le navigateur de l'ordinateur (même réseau, code à 6 chiffres), parcours tes photos, télécharge tout, une sélection ou seulement les nouvelles depuis la dernière sauvegarde (zip en qualité d'origine, rangé par album), ou envoie des photos de l'ordinateur vers le téléphone. Connexion chiffrée (HTTPS, TLS 1.3), sans câble ni Internet. |
| 🔤 **Texte dans les photos** | Le texte des documents, captures d'écran, tickets et panneaux est lu sur le téléphone : cherche un mot qui y figure, ou copie le texte depuis les infos de la photo. |
| 📅 **Dates** | « juillet 2026 », « 2025 », un nom de dossier ou de fichier. |

### Ranger
| | |
|---|---|
| ✋ **Sélection** | Appui long, puis glisser pour en prendre une série ; ou toute une journée d'un coup. Partager, favoris, supprimer, ajouter à un album, déplacer ou copier vers un dossier. |
| ✏️ **Retouche** | Recadrer (libre, 1:1, 4:3…), redresser (au demi-degré près, sans coin vide), pivoter, retourner, luminosité, contraste, saturation, chaleur, 7 filtres. Enregistre une copie : l'original reste intact. |
| 🧹 **Nettoyer** | Libère de la place : photos semblables (rafales, doubles prises : la plus nette est gardée), copies exactes, photos floues, grosses vidéos, anciennes captures d'écran. Tu revois tout avant ; rien ne part sans passer par la corbeille. |
| 🗑️ **Corbeille** | Celle d'Android : 30 jours pour changer d'avis, « Annuler » juste après. |
| 🔐 **Dossier verrouillé** | Photos et vidéos chiffrées (AES-256), protégées par un code et ton empreinte, invisibles de la chronologie, des autres applis et des sauvegardes. Se verrouille dès que tu quittes l'appli. |

<div align="center">
<img src="docs/screenshots/2-visionneuse.png" width="200" alt="Visionneuse" />
<img src="docs/screenshots/6-infos.png" width="200" alt="Infos d'une photo" />
<img src="docs/screenshots/7-editeur.png" width="200" alt="Retouche" />
<img src="docs/screenshots/8-sombre.png" width="200" alt="Thème sombre" />

<img src="docs/screenshots/9-nettoyer.png" width="200" alt="Nettoyer" />
<img src="docs/screenshots/10-couper.png" width="200" alt="Couper une vidéo" />

<sub>Photos de démonstration : Wikimedia Commons, licences libres (<a href="docs/screenshots/CREDITS.md">auteurs</a>).</sub>
</div>

## 🔒 Vie privée

- **Aucune photo ni donnée envoyée, aucun compte, aucune publicité, aucun pistage.**
- L'analyse (contenu, visages, lieux) tourne sur le téléphone : quand Pellicule est ouverte, et sinon seulement pendant la charge. Elle peut être désactivée et effacée dans les réglages.
- Internet sert uniquement à vérifier et télécharger les mises à jour de Pellicule (releases GitHub de ce dépôt). Tu peux désactiver la vérification, ou couper l'accès réseau de l'appli dans les réglages de GrapheneOS : tout le reste fonctionne.
- Pellicule accepte l'« accès limité » d'Android 14 (seulement les photos que tu choisis).
- Dossier verrouillé : une clé aléatoire chiffre tout ; elle est protégée par ton code (PBKDF2, 210 000 itérations) et, en option, par une clé du coffre matériel d'Android liée à ton empreinte. **Sans le code, personne (pas même toi) ne peut récupérer le contenu**, et désinstaller Pellicule efface le dossier.
- Par défaut, Android demande une confirmation à chaque suppression ou favori ; Réglages › « Gestion des médias » permet de s'en passer.

## 📥 Installer

Télécharge `Pellicule-x.y.z.apk` dans la [dernière version](../../releases/latest) et ouvre-le sur le téléphone (processeur 64 bits ARM, comme tous les téléphones récents). Ensuite, Pellicule se met à jour toute seule (Réglages › Mises à jour de Pellicule).

L'APK pèse environ 210 Mo : ce sont surtout les modèles d'IA (recherche, lecture du texte, visages), pour que rien ne passe par Internet. Ils sont lus directement dans l'appli, sans être recopiés sur le stockage.

## 🛠️ Compiler

```bash
./gradlew assembleDebug        # appli de test
./gradlew testDebugUnitTest    # tests (tokeniseur CLIP, traduction des recherches, visages, villes, photos animées, chronologie, chiffrement)
./gradlew connectedDebugAndroidTest  # tests sur téléphone ou émulateur : pincer la grille, zoomer et déplacer une photo, couper une vidéo
```

JDK 21, Android SDK 37. Publication : `scripts/release.sh <version> "notes"` (APK signé localement).

## Licence

[GPL-3.0](LICENSE).

Modèles et données inclus, avec leurs licences dans [`licenses/`](licenses) :
- [MobileCLIP](https://github.com/apple/ml-mobileclip) S0 (Apple) : recherche par le contenu ;
- [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) PP-OCRv5 (Apache 2.0) : lecture du texte ;
- [YuNet](https://github.com/opencv/opencv_zoo/tree/main/models/face_detection_yunet) (MIT) et [SFace](https://github.com/opencv/opencv_zoo/tree/main/models/face_recognition_sface) (Apache 2.0), d'OpenCV Zoo : visages ;
- villes de [GeoNames](https://www.geonames.org/) (CC BY 4.0) ;
- fond de carte [Natural Earth](https://www.naturalearthdata.com/) (domaine public).

Bibliothèques : ONNX Runtime, Media3 (ExoPlayer), Coil, OkHttp, AndroidX.
