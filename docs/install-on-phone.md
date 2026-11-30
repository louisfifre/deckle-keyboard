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

`-r` remplace la version déjà installée et garde tes prises.

## Au premier lancement

1. Ouvre « Dictée ». Touche « Commencer ».
2. Android demande l'accès au micro : choisis « Pendant l'utilisation de l'appli ». Il demande les notifications : accepte, c'est là que se trouve le bouton « Arrêter ».

## Ce qu'il faut essayer, parce que seul ton téléphone peut le montrer

1. Commence une prise, verrouille l'écran, mets le téléphone dans ta poche, parle dix minutes. Arrête, puis réécoute : tout doit y être.
2. Recommence pendant une heure, puis trois heures.
3. Pendant une prise, ouvre d'autres apps lourdes (appareil photo, navigateur) : la prise doit continuer.
4. Sur le OnePlus 12 seulement : si une longue prise s'arrête seule, ouvre Paramètres › Batterie, trouve « Dictée » et choisis « Pas de restriction ». OxygenOS tue parfois les apps en arrière-plan plus durement qu'Android.

Dis-moi ce que tu as entendu : la durée de chaque prise, et si une prise s'est arrêtée seule.

## À savoir

- **Garde le même PC pour construire.** Chaque APK est signé par une clé de ce PC. Un APK construit sur une autre machine a une autre clé : Android refuse de remplacer l'app, il faut la désinstaller, et la désinstallation efface les prises. Voir la question sur la clé dans le rapport.
- **Les prises sont dans le dossier privé de l'app.** Aucune autre app ne les lit. Désinstaller l'app les efface.
- **Une heure de prise pèse environ 115 Mo** (son brut, sans compression). Trois heures : environ 350 Mo.
