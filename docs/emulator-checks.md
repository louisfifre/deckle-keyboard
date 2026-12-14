# Refaire les vérifications sur l'émulateur, filmées

Une commande refait les quinze vérifications de l'app sur le téléphone simulé, et filme l'écran pendant chacune. Elle sert après chaque changement de l'app : tu vois ce qui s'est passé, sans lancer l'émulateur toi-même.

## La commande

Dans PowerShell, à la racine du dépôt :

```
.\scripts\check-on-emulator.ps1
```

Elle construit l'APK, démarre l'émulateur `phone37` sans fenêtre et toujours avec `-no-audio` (le micro du PC n'est jamais ouvert), installe l'app, fait les vérifications, puis éteint l'émulateur. Compte environ vingt minutes : la longue dictée dure à elle seule près de neuf minutes, parce qu'elle est jouée en temps réel. Elle refuse de tourner si un émulateur tourne déjà : elle ne peut pas savoir s'il a été lancé sans le son du PC. Ferme-le d'abord.

Quatre options : `-SkipBuild` reprend l'APK déjà construit ; `-Only <nom>,<nom>` ne lance que les contrôles nommés ; `-Avd <nom>` prend un autre téléphone simulé ; `-ModelDir <dossier>` pousse le modèle de parole depuis un dossier du PC qui contient ses fichiers (ceux de `MODEL_FILES` dans `rust/dictation-core/src/parakeet.rs`). Sans `-ModelDir`, si l'émulateur n'a pas encore le modèle, le script touche « Télécharger le modèle » et attend que l'app l'ait fait venir : c'est le vrai chemin, mais l'émulateur télécharge lentement (environ 1,5 Mo par seconde le 4 décembre, soit un quart d'heure). Le modèle reste ensuite dans l'émulateur d'une fois sur l'autre.

Ce qu'il faut sur la machine : l'atelier de `docs/workshop-setup.md`, émulateur compris, et la voix française de Windows (« Microsoft Hortense », livrée avec Windows en français). Rien d'autre : la vidéo vient de `screenrecord`, l'enregistreur d'écran d'Android, piloté par `adb`.

## Ce qu'elle laisse

Un dossier `checks/<date et heure>/`, que git ignore. Pour chaque vérification, deux fichiers côte à côte : `<nom>.mp4`, la vidéo de l'écran (540 × 1200, moins d'un mégaoctet), et `<nom>.txt`, le résultat (`PASS` ou `FAIL`) et les mesures. `screen-light-idle.png`, `screen-light-recording.png`, `screen-dark-idle.png` et `screen-dark-recording.png` sont l'écran de l'app en clair et en sombre, au repos et pendant la dictée ; `screen-keyboard-copied-texts.png` et `screen-keyboard-keys-dark.png` sont le clavier, avec ses textes copiés en clair et ses touches en sombre. `logcat.txt` garde le journal de l'app : la source du micro choisie et le nombre de mesures par seconde qu'il donne. Les vidéos n'ont pas de son : l'émulateur n'en a pas.

| Nom | Ce qui est fait | Ce qui est vérifié |
| --- | --- | --- |
| `screen` | ouvrir l'app en clair, toucher le micro, passer le téléphone en sombre, toucher stop, revenir en clair | le cadre dit qu'il n'a aucun texte, « Tout copier » est désactivé quand il n'y a rien à copier, le bouton s'appelle « Arrêter » pendant la dictée et « Commencer » après, et le service ne tourne plus |
| `keyboard` | choisir le clavier de dictée, ouvrir un champ d'une autre app (la recherche des réglages), couper un mot, toucher le texte copié que la barre propose, ouvrir les textes copiés et en toucher un, toucher effacer, annuler, espace et la barre oblique, toucher le micro de la barre, replier le clavier, changer de clavier, quitter l'app, verrouiller 10 s, revenir, Arrêter | le clavier ne tourne pas tant qu'un autre est choisi ; la barre et ses touches restent au-dessus des boutons qu'Android dessine sous le clavier ; le mot coupé revient dans le champ par la barre, puis par la liste ; effacer retire une lettre, annuler la rend, espace et la barre oblique s'écrivent ; le micro lance la dictée, qui continue clavier replié, sous un autre clavier, app quittée et écran verrouillé ; au retour la barre montre l'arrêt, et le son a été écrit entre les deux touches. Les glissements depuis espace et effacer ne sont pas vérifiés |
| `locked-and-doze` | Commencer, verrouiller l'écran, forcer la veille profonde (Doze) 20 s, déverrouiller, Arrêter | la veille est bien profonde (`IDLE`), et le fichier de la dictée a autant de son que de temps écoulé entre les deux touches |
| `stop-from-notification` | Commencer, 8 s, Arrêter dans la notification | l'en-tête du fichier dit sa vraie longueur, et le service ne tourne plus |
| `suspend-and-resume-locked` | Commencer, 5 s, Pause dans la notification, poser un code PIN, éteindre l'écran et forcer la veille profonde 20 s, rallumer, Reprendre dans la notification sur l'écran verrouillé, 5 s, Arrêter | la notification dit que la dictée est en pause, le micro est rendu au téléphone pendant la suspension, la reprise marche depuis l'écran verrouillé par le code, et le fichier garde le son entendu plus le silence écrit à la suspension, pas le temps suspendu |
| `stop-from-app` | Commencer, 6 s, Arrêter dans l'app | idem |
| `killed-mid-dictation` | Commencer, 10 s, tuer l'app, la rouvrir | le fichier garde les 10 s avec un en-tête à zéro, puis l'en-tête est réparé à la réouverture, au même nombre de mesures par seconde |
| `quick-settings-tile` | ajouter la tuile « Dictée » aux réglages rapides, poser un code PIN, éteindre et rallumer l'écran sur le verrouillage, toucher la tuile, puis la toucher de nouveau, enfin retirer le code | la première touche lance la dictée depuis l'écran verrouillé par le code, la seconde l'arrête, l'écran reste verrouillé tout du long, et le son a été écrit entre les deux |
| `model-download` | retirer le modèle, couper le Wi-Fi et poser une taille limite de 100 Mo pour les gros fichiers sur les données mobiles (un réglage d'Android qu'un constructeur ou un opérateur peut poser), Télécharger le modèle, rallumer le Wi-Fi, couper tout le réseau 20 s, éteindre l'écran et forcer la veille profonde 45 s, tuer l'app 30 s, puis laisser finir ; passé quand le modèle est poussé depuis le PC (`-ModelDir`) | l'écran dit que le gros fichier attend le Wi-Fi, puis qu'il avance ; à la coupure, qu'il attend ; il reprend là où il s'était arrêté, avance écran éteint en veille profonde et app tuée, et le modèle finit entier, chaque fichier à sa taille |
| `dictations-in-a-row` | trois dictées de suite : deux phrases dites par la voix de Windows, puis une dictée où rien n'est dit | chaque arrêt copie son texte et lui seul, et l'écran le montre ; la notification dit que le texte est copié, puis part d'elle-même au bout de quelques secondes ; chaque début vide le cadre ; la dictée où rien n'est dit ne copie rien, et le texte d'avant reste prêt à coller |
| `long-dictation-locked` | jouer comme micro une dictée de près de neuf minutes (voir plus bas), Commencer, éteindre l'écran et forcer la veille profonde pendant toute la dictée, rallumer, Arrêter | la veille était profonde, le texte est complet, il s'affiche, et il garde les mots dits : au plus 1 % de mots manquants et 8 % de mots faux ou manquants, et au moins un énoncé fini sur une pause, donc un paragraphe ; le résultat donne aussi le temps entre l'arrêt et le texte complet, la ligne qui dit où le texte s'est fait et à quelle vitesse, et le texte lui-même |
| `killed-mid-transcription` | la même dictée, Commencer, 150 s, tuer l'app, la rouvrir | avant la réouverture, le texte n'est pas complet ; après, il l'est, il commence par le texte d'avant (rien perdu, rien doublé), il garde les mots dits pendant les 150 s, et une notification dit que le texte de la dictée interrompue est revenu |
| `no-voice-and-microphone-taken` | toucher « Tout copier », Commencer sans dictée jouée (l'émulateur donne du silence), 8 s, simuler un appel et le prendre, raccrocher, Arrêter | la notification dit qu'aucune voix n'est entendue, puis que le micro est pris pendant l'appel, puis ne le dit plus ; à l'arrêt, aucune notification ne dit qu'un texte est prêt, et le texte copié avant reste à l'écran |
| `long-text-copied` | poser dans l'app le texte d'une dictée de trois heures (30 fois le texte de test), toucher « Copier », puis recommencer avec des textes trois et six fois plus longs | le texte de trois heures est copié et le presse-papier le rend entier ; le résultat dit jusqu'où Android accepte la copie |
| `part-missing-told` | poser dans les dictées un son illisible (un en-tête vide), tuer l'app, la rouvrir | une notification dit « Texte pas encore prêt », et le son illisible est gardé ; le script le retire ensuite |

Chaque résultat donne aussi le nombre de mesures par seconde écrit dans l'en-tête : c'est celui que le micro a donné.

## La dictée de test

L'émulateur n'a pas de voix. Le script fabrique donc une dictée avec la voix française de Windows : chaque paragraphe de `scripts/fixtures/long-dictation.fr.txt` (un texte écrit pour l'occasion, 1 086 mots), puis une pause de 0,8 à 45 secondes, à 48 000 mesures par seconde comme le micro d'un téléphone, avec un léger souffle pour que les pauses ne soient pas un silence parfait. Il la pose dans le dossier privé de l'app sous le nom `test-microphone.wav`. Une app de débogage qui trouve ce fichier le joue à la place du micro, au rythme réel ; seul `adb` peut l'y mettre, et le script l'efface à la fin. Tout le reste est le vrai chemin : enregistrement, découpage, transcription, écran.

La voix de synthèse a ses homophones : « ma sûre » pour « ma sœur », « au tout » pour « au bout ». D'où la marge de 8 % de mots faux ; les mots manquants, eux, restent sous 1 %.

L'émulateur n'a pas de puce d'IA, et l'APK que le script construit ne porte pas les bibliothèques de Qualcomm : la transcription y tourne sur le processeur. Le journal de l'app le dit, avec la raison du refus de la puce.

Pendant la veille, la vidéo est noire : l'écran est éteint, il n'y a rien à filmer. La preuve que le son continue est dans le `.txt`.

Le script finit par la liste des résultats et des vidéos ; il rend le code 1 si une vérification échoue.

## Comment il pilote l'app

Il ne connaît pas les coordonnées des boutons : il demande à Android la description de l'écran (`uiautomator dump`) et touche le centre de l'élément dont le texte, ou le nom lu par le lecteur d'écran, est celui cherché : le gros bouton n'a pas de texte, seulement son nom, « Commencer » ou « Arrêter ». Si un texte de l'app change dans `strings.xml`, le script doit changer avec lui.

Il lit les fichiers des dictées dans le dossier privé de l'app (`files/dictations`) par `run-as`, qui marche sur une app de débogage : la taille du fichier donne le son écrit, l'en-tête donne la longueur déclarée et le nombre de mesures par seconde.
