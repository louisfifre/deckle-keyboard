# Refaire les vérifications sur l'émulateur, filmées

Une commande refait les cinq vérifications de l'enregistreur sur le téléphone simulé, et filme l'écran pendant chacune. Elle sert après chaque changement de l'app : tu vois ce qui s'est passé, sans lancer l'émulateur toi-même.

## La commande

Dans PowerShell, à la racine du dépôt :

```
.\scripts\check-on-emulator.ps1
```

Elle construit l'APK, démarre l'émulateur `phone37` sans fenêtre et toujours avec `-no-audio` (le micro du PC n'est jamais ouvert), installe l'app, fait les vérifications, puis éteint l'émulateur. Compte environ trois minutes. Elle refuse de tourner si un émulateur tourne déjà : elle ne peut pas savoir s'il a été lancé sans le son du PC. Ferme-le d'abord.

Deux options : `-SkipBuild` reprend l'APK déjà construit ; `-Avd <nom>` prend un autre téléphone simulé.

Ce qu'il faut sur la machine : l'atelier de `docs/workshop-setup.md`, émulateur compris. Rien d'autre : la vidéo vient de `screenrecord`, l'enregistreur d'écran d'Android, piloté par `adb`.

## Ce qu'elle laisse

Un dossier `checks/<date et heure>/`, que git ignore. Pour chaque vérification, deux fichiers côte à côte : `<nom>.mp4`, la vidéo de l'écran (540 × 1200, moins d'un mégaoctet), et `<nom>.txt`, le résultat (`PASS` ou `FAIL`) et les mesures. `logcat.txt` garde le journal de l'app, dont la source du micro choisie. Les vidéos n'ont pas de son : l'émulateur n'en a pas.

| Nom | Ce qui est fait | Ce qui est vérifié |
| --- | --- | --- |
| `locked-and-doze` | Commencer, verrouiller l'écran, forcer la veille profonde (Doze) 20 s, déverrouiller, Arrêter | la veille est bien profonde (`IDLE`), et la prise a autant de son que de temps écoulé entre les deux touches |
| `stop-from-notification` | Commencer, 8 s, Arrêter dans la notification | l'en-tête de la prise dit sa vraie longueur, et le service ne tourne plus |
| `stop-from-app` | Commencer, 6 s, Arrêter dans l'app | idem |
| `killed-mid-take` | Commencer, 10 s, tuer l'app, la rouvrir | le fichier garde les 10 s avec un en-tête à zéro, puis l'en-tête est réparé à la réouverture |
| `playback` | toucher la dernière prise, puis la toucher encore | Android montre un lecteur actif pour l'app, puis plus aucun |

Pendant la veille, la vidéo est noire : l'écran est éteint, il n'y a rien à filmer. La preuve que le son continue est dans le `.txt`.

Le script finit par la liste des résultats et des vidéos ; il rend le code 1 si une vérification échoue.

## Comment il pilote l'app

Il ne connaît pas les coordonnées des boutons : il demande à Android la description de l'écran (`uiautomator dump`) et touche le centre du texte cherché (« Commencer », « Arrêter », une ligne de prise). Si un texte de l'app change dans `strings.xml`, le script doit changer avec lui.

Il lit les prises dans le dossier privé de l'app par `run-as`, qui marche sur une app de débogage : la taille du fichier donne le son écrit, l'en-tête donne la longueur déclarée.
