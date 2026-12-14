# Installer l'app Dictée sur ton téléphone

Le fichier à installer est `dictation\build\outputs\apk\debug\dictation-debug.apk`, dans ce dépôt. Deux chemins : le premier est le plus simple, le second sert à chaque nouvelle version.

## Chemin A : copier le fichier sur le téléphone

1. Branche le téléphone au PC en USB. Sur le téléphone, choisis « Transfert de fichiers » dans la notification USB.
2. Copie `dictation-debug.apk` dans le dossier `Download` du téléphone.
3. Sur le téléphone, ouvre l'app Fichiers, puis touche `dictation-debug.apk`.
4. Android dit que cette app ne peut pas installer d'apps. Touche « Paramètres », active « Autoriser cette source », puis reviens.
5. Touche « Installer ».

## Chemin B : par câble, avec adb

`adb` est l'outil qui parle au téléphone depuis le PC. Il faut d'abord ouvrir les options pour développeurs, une seule fois :

1. Ouvre Paramètres › À propos du téléphone (sur le OnePlus : À propos de l'appareil › Version). Touche sept fois « Numéro de build ».
2. Ouvre Paramètres › Système › Options pour les développeurs. Active « Débogage USB ».
3. Branche le téléphone. Il demande d'autoriser ce PC : accepte.
4. Sur le PC, dans PowerShell, à la racine du dépôt :

```
& "$(Split-Path $env:SCOOP)\android\sdk\platform-tools\adb.exe" install -r dictation\build\outputs\apk\debug\dictation-debug.apk
```

`-r` remplace la version déjà installée et garde le son de tes dictées.

## Au premier lancement

1. Mets le téléphone en Wi-Fi. Ouvre « Dictée ». Touche « Télécharger le modèle (1,3 Go) ». Le téléchargement continue même si tu fermes l'app ; sa progression est dans l'app et dans les notifications. Sous la barre, une ligne dit à quelle vitesse il avance, ou pourquoi il attend : sur les données mobiles, le téléphone peut garder le gros fichier pour le Wi-Fi, et l'écran reste alors à 5 % tant qu'un Wi-Fi n'est pas là.
2. Touche le gros bouton rond au micro, en bas.
3. Android demande l'accès au micro : choisis « Pendant l'utilisation de l'appli ». Il demande les notifications : accepte, c'est là que se trouve le bouton « Arrêter ».

Tu peux dicter avant la fin du téléchargement : le son est gardé, et transcrit dès que le modèle est là.

Les réglages de l'app disent où le texte se fait : « Transcribes on: AI chip », « Graphics chip » ou « Processor ».

## Pour la puce d'IA du OnePlus 12 : poser l'encodeur compilé d'avance

La puce demande deux choses. D'abord un APK construit avec elle : `.\gradlew.bat :dictation:assembleDebug -Pchip=true`. Sans cette option, l'APK ne contient pas les bibliothèques de Qualcomm, et l'app transcrit sur le processeur ; `docs/chip-encoder-explained.md` dit pourquoi. Ensuite deux fichiers, sans lesquels l'app transcrit aussi sur le processeur. Ils sont faits sur le PC par la recette de `docs/chip-encoder-explained.md` : `encoder.bin` (1,2 Go) et `encoder.onnx`. Une seule fois, par câble, depuis le dossier qui les contient :

```
adb shell mkdir -p /sdcard/Android/data/local.apps.dictation/files/model/sm8650
adb push encoder.bin encoder.onnx /sdcard/Android/data/local.apps.dictation/files/model/sm8650/
adb shell chmod -R o+rwX /sdcard/Android/data/local.apps.dictation/files/model/sm8650
```

La dernière ligne compte : un dossier créé par `adb` appartient à `adb`, et l'app ne peut pas le lire tant qu'il ne lui est pas ouvert. [établi sur le OnePlus 12 le 11 décembre] Ferme l'app, rouvre-la, dicte une phrase, puis regarde les réglages : « Transcribes on: AI chip ».

Les fichiers restent quand l'app est mise à jour. Une désinstallation les efface, comme le modèle.

## Ce qu'il faut essayer, parce que seul ton téléphone peut le montrer

1. Commence une dictée, verrouille l'écran, mets le téléphone dans ta poche, parle dix minutes, puis arrête. Ouvre l'app : ton texte est dans le cadre, « Tout copier » le copie.
2. Note la ligne sous le bouton : « puce d'IA » ou « processeur », et la vitesse. Si elle dit que la puce a refusé, recopie-moi sa raison.
3. Recommence pendant une heure, puis trois heures.
3. Pendant une dictée, ouvre d'autres apps lourdes (appareil photo, navigateur) : l'enregistrement doit continuer.
4. Sur le OnePlus 12 seulement : si une longue dictée s'arrête seule, ouvre Paramètres › Batterie, trouve « Dictée » et choisis « Pas de restriction ». OxygenOS tue parfois les apps en arrière-plan plus durement qu'Android.

Dis-moi la durée de chaque dictée, la ligne sous le bouton, si un mot manque au texte, et si une dictée s'est arrêtée seule.

## À savoir

- **Construis seulement sur une machine qui a la bonne clé.** Chaque APK est signé par la clé de la machine qui le construit (`.android\debug.keystore` dans ton dossier d'utilisateur). Un APK signé par une autre clé est refusé : il faut désinstaller l'app, et la désinstallation efface le son des dictées, le modèle et l'encodeur de la puce. Depuis le 11 décembre, le PC fixe et le portable ont la même clé, celle de l'app installée sur le OnePlus 12. Une autre machine doit d'abord recevoir une copie de ce fichier.
- **Le son des dictées est dans le dossier privé de l'app** (`files/dictations`), invisible dans l'app. Aucune autre app ne le lit. Il y reste tant que son texte n'est pas complet et copié. Désinstaller l'app l'efface. Les prises faites avant le 30 novembre au soir restent dans `files/takes` : plus rien ne les lit.
- **Une heure de dictée pèse environ 345 Mo** à 48 000 mesures par seconde (son brut, sans compression). Trois heures : environ 1 Go. Un fichier WAV ne dépasse pas 4 Go, soit environ 12 heures.
