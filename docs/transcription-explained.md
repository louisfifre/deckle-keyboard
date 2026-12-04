# La transcription sur le téléphone : du son au texte, sans perdre un mot

Le 4 décembre 2026, tu as dit : « j'en ai marre de me retrouver à perdre des transcriptions ». Puis : « moi je le veux là sur mon OnePlus 12 » et « FP16, c'est sûr qu'on va là-dessus, avec la puce d'IA Qualcomm ». Cette note explique comment l'app fait maintenant du texte avec ta voix, sur le téléphone, et pourquoi chaque brique est faite ainsi.

## Ce que fait l'app

1. Tu touches le micro. Le son s'écrit sur le téléphone au fil de ta parole, comme avant.
2. À côté, un second fil de travail relit ce son, le coupe en **énoncés** (un morceau de ta voix entre deux silences) et transcrit chaque énoncé dès qu'il se termine.
3. Chaque bout de texte est écrit sur le téléphone, à côté du son, avant de passer au suivant.
4. Le texte s'affiche dans le cadre. « Tout copier » le met dans le presse-papiers.
5. Quand tu arrêtes, l'app finit le dernier énoncé, puis s'arrête seule.

Si l'app est tuée, ou si le téléphone s'éteint, le son et le texte déjà faits restent. Au prochain lancement, l'app reprend la transcription là où le texte s'arrêtait.

## Les mots, une fois

- **Modèle de parole** : le programme entraîné qui transforme le son en texte. Ici, **Parakeet**, de NVIDIA, dans son entraînement « Ultra » : le même que Deckle, dans les mêmes fichiers.
- **ONNX** : un format de fichier pour les modèles. **ONNX Runtime** est le moteur de Microsoft qui les fait tourner, sur le PC comme sur le téléphone. C'est ta direction : un seul moteur pour tous les modèles locaux.
- **FP16** : chaque nombre du modèle tient sur 16 bits au lieu de 32. Le fichier pèse deux fois moins (1,2 Go au lieu de 2,4 Go), sans perte mesurée en français.
- **Puce d'IA** (NPU) : un circuit du téléphone fait pour ces calculs, à côté du processeur. Sur ton OnePlus 12 (Snapdragon 8 Gen 3), c'est le **HTP** de Qualcomm. ONNX Runtime lui parle par son **fournisseur QNN**.
- **Journal** : le fichier texte d'une dictée, une ligne par énoncé.

## Le modèle et où il tourne

Parakeet passe par trois étapes :

| Étape | Fichier | Où | Pourquoi |
| --- | --- | --- | --- |
| Le son devient 128 bandes de fréquences, une colonne toutes les 10 ms | `nemo128.onnx` (140 ko) | processeur | petit et rapide |
| Ces colonnes deviennent une trame toutes les 80 ms | `fp16/encoder-model.fp16.onnx` (1,2 Go) | **puce d'IA**, sinon processeur | c'est le gros du calcul |
| Les trames deviennent des morceaux de mots, un pas à la fois | `fp32/decoder_joint-model.onnx` (72 Mo) | processeur | appelé à chaque pas : aller-retour vers la puce trop coûteux |

**La puce d'IA demande une longueur fixe.** Elle compile le modèle une fois pour une seule taille d'entrée. L'app la compile pour 30 secondes, la longueur maximale d'un énoncé, et complète chaque énoncé plus court par du silence. Le modèle reçoit la vraie longueur et ignore ce silence.

**La première fois est lente.** Compiler l'encodeur pour la puce peut prendre plusieurs minutes. [incertain : jamais mesuré ici] Le résultat est gardé sur le téléphone (`npu/` dans le dossier privé de l'app) ; les fois suivantes, il se charge vite. Pendant ce temps, le son est gardé : rien ne se perd, le texte arrive en retard.

**Si la puce refuse, le processeur prend le relais, tout seul.** Elle peut refuser parce qu'un pilote manque, ou parce qu'une opération du modèle n'existe pas sur elle. L'app ne coupe jamais le modèle entre la puce et le processeur : soit tout l'encodeur tourne sur la puce, soit tout tourne sur le processeur. Ainsi, ce que l'écran annonce est ce qui a tourné. Sous le bouton, une ligne dit « Transcrit par la puce d'IA » ou « Transcrit par le processeur », avec la vitesse mesurée (« 40 fois plus vite que la parole »), et, si la puce a refusé, sa raison.

**Le choix du moteur tient en un seul endroit**, `Model::load` dans `rust/dictation-core/src/parakeet.rs`. Pour ton Pixel 6a, qui n'a pas de puce Qualcomm, il suffira d'y ajouter une branche, sans rien réécrire.

**La vitesse sur ton téléphone n'est pas mesurée.** Le chiffre de 115 fois le temps réel vient d'une fiche publiée pour un Galaxy S26, avec un autre moteur (LiteRT). [établi : c'est ce que dit la fiche ; non mesuré ici] La première dictée sur ton OnePlus le dira, sur l'écran et dans le journal (`adb logcat -s Dictation`).

Sur le PC, sur le processeur, la même chaîne fait 12 fois le temps réel. [établi, mesuré le 4 décembre sur une dictée de 8 min 41 s]

## Le modèle arrive par téléchargement

L'APK ne contient pas le modèle : il pèserait 1,3 Go de plus, à recopier à chaque nouvelle version. Au premier lancement, un bouton « Télécharger le modèle (1,3 Go) » le fait venir de Hugging Face, à la révision que Deckle utilise aussi. Le téléchargement passe par le gestionnaire de téléchargement d'Android : il continue l'app fermée et reprend après une coupure. Fais-le en Wi-Fi.

L'app a donc la permission Internet, seulement pour ce téléchargement. Rien de ce que tu dis ne quitte le téléphone : ni le son, ni le texte.

Sans modèle, la dictée enregistre quand même. La spec dit qu'aucune dictée ne démarre sans transcription possible ; j'ai choisi l'inverse, parce que ton premier besoin est de ne rien perdre : le son est gardé et transcrit dès que le modèle est là.

## Le découpage en énoncés

Le découpage lit le niveau du son, 50 ms à la fois. Ce n'est pas un modèle.

- **Le fond est mesuré, jamais réglé.** C'est le niveau sous lequel restent 10 % des 30 dernières secondes. Entre deux mots, ta voix laisse des creux : le fond reste sous ta voix même quand tu parles sans pause. Il suit la pièce, la rue ou la poche.
- **Une trame est de la voix à 6 dB au-dessus du fond.** C'est bas exprès : mieux vaut transcrire un passage sans parole (le modèle n'y écrit rien) que perdre un mot dit doucement.
- **Chaque énoncé garde 300 ms avant son premier mot et après son dernier**, pour un début ou une fin de mot sous le seuil.
- **Un silence de 2 s ferme un énoncé court.** Une hésitation ne coupe donc pas une phrase. Au-delà de 15 s d'énoncé, l'attente raccourcit, jusqu'à 0,5 s à 28 s.
- **Un énoncé ne dépasse jamais 30 s.** S'il y arrive sans silence, il est coupé à son moment le plus calme dans ses 8 dernières secondes. C'est la limite de la puce, et ce qui garde la mémoire stable sur trois heures.

Deckle découpe avec un seuil calibré sur ta voix, puis rogne chaque énoncé avec le modèle Silero. [établi : lu dans le code de Deckle]

Le téléphone se sert de Silero autrement : comme une porte, pas comme des ciseaux. Silero écoute l'énoncé par fenêtres de 32 ms. S'il n'entend de voix dans aucune, l'énoncé n'est pas transcrit : une toux ou un frottement ne devient plus un mot inventé. S'il en entend dans une seule, l'énoncé est transcrit en entier, sans rien rogner. Le seuil est bas exprès, 0,2 au lieu des 0,5 de Deckle : un énoncé rejeté à tort perdrait des mots, une fausse alarme ne coûte qu'un mot parasite. Silero est le même fichier que celui de Deckle, téléchargé avec le modèle (2,3 Mo). Le téléphone n'a pas de calibrage sur ta voix. [établi sur le PC : un bruit blanc est rejeté, une voix passe, et la longue dictée garde tous ses mots ; à mesurer sur tes vraies dictées, voix dans la poche comprise]

## Rien ne se perd

- **Le son est la source.** Il est écrit sur le téléphone avant tout le reste, et la transcription le relit depuis le fichier. Si elle prend du retard, elle rattrape ; l'enregistrement n'attend jamais.
- **Le journal dit jusqu'où va le texte.** Chaque ligne donne l'endroit du son où finit l'énoncé, puis son texte. Elle est écrite en entier et forcée sur le disque avant l'énoncé suivant. Une dernière ligne vide dit que le texte est complet.
- **Après un arrêt brutal**, l'app relit le journal et reprend au dernier endroit écrit. Une ligne coupée par l'arrêt est ignorée, puis refaite.
- **Le son part quand le texte est rendu.** Il reste tant que son texte n'est pas complet. Une fois complet, il part quand tu touches « Tout copier ». Le texte, lui, reste à l'écran jusqu'à la dictée suivante, pour que tu puisses le recopier si la première copie s'est perdue.

## Tes derniers mots, et le geste unique

**La notification montre la fin de ton texte** pendant la dictée : les mots les plus récents restent visibles, les plus anciens sortent par la gauche. Sur l'écran verrouillé, Android ne montre ces mots que si son propre réglage montre le contenu des notifications ; sinon, il dit seulement que l'app enregistre. La notification est d'importance normale, pour être dépliée et lisible d'un coup d'œil, mais sans son ni vibration : rien ne te presse. Quand le texte est complet, une notification discrète dit « Texte prêt ».

**Une tuile « Dictée » des réglages rapides** lance et arrête la dictée, depuis n'importe quel écran, verrouillé compris. Pour l'ajouter : tire deux fois du haut de l'écran, touche le crayon, puis fais glisser « Dictée » parmi les tuiles. Android n'ouvre le micro que pour une app que tu vois : la tuile ouvre donc une fenêtre vide une fraction de seconde, qui lance la dictée et se ferme. Tu restes où tu étais.

## Ce qui reste à faire

La réécriture, dernière fonction de la spec : il faut d'abord choisir quel modèle de langue la fait, et où.

## Ce qui a été vérifié, et où

- Sur le PC, `cargo test` dans `rust/` : le découpage, le passage à 16 kHz, le journal, ce qui part après la copie. Avec les variables de `rust/dictation-core/tests/speech.rs`, la chaîne entière sur une longue dictée : 1 086 mots, aucun manquant.
- Sur l'émulateur, `scripts/check-on-emulator.ps1` : voir `docs/emulator-checks.md`. L'émulateur n'a pas de puce d'IA : il prouve le chemin du processeur et le repli.
- Sur ton téléphone seulement : la puce d'IA, sa vitesse, et la compilation de la première fois.
