# L'encodeur compilé d'avance : la puce d'IA calcule juste

Le 11 décembre 2026, tu as dit : « il faut qu'on sorte de ONNX et qu'on fasse le chemin le plus logique », puis « go » sur le chemin « .nemo d'Ultra → notre export, dans la forme que Qualcomm attend → convertisseur de Qualcomm → puce ». Le soir même, ta dictée est sortie dans l'app avec, dans les réglages, « Transcribes on: AI chip ». Cette note explique ce qui a changé, pourquoi, et comment refaire les deux fichiers.

## Ce que ça change pour toi

- Sur ton OnePlus 12, l'encodeur tourne sur la puce d'IA et donne le texte du processeur, à 2 % des mots près.
- Une dictée de 63,6 s est transcrite à 29,5 fois le temps réel sur la puce, contre 8,1 sur le processeur. [établi, mesuré le 11 décembre avec le code de l'app, sur ta dictée gardée du 9 décembre 19:45]
- Plus rien ne se compile sur le téléphone : plus d'attente de plusieurs minutes à la première dictée.
- Deux fichiers de plus sont à poser une fois sur le téléphone, par câble. `docs/install-on-phone.md` dit comment.

## Les mots, une fois

- **Encodeur** : la partie du modèle qui fait le gros du calcul. Il transforme l'image du son en trames, une toutes les 80 ms.
- **Largeur** : le nombre de colonnes de l'image du son que l'encodeur prend. La puce n'en accepte qu'une, fixée à la compilation. Une colonne vaut 10 ms.
- **Compiler pour la puce** : traduire l'encodeur dans la forme que la puce exécute. Le fichier obtenu s'appelle un **binaire de contexte** chez Qualcomm.
- **QAIRT** : le kit de Qualcomm qui contient le convertisseur et le compilateur de la puce. Il tourne sur un ordinateur, sous Linux.
- **`.nemo`** : le fichier d'origine du modèle, tel que NVIDIA le publie, avant tout export.

## Ce qui n'allait pas

Avant, le téléphone compilait lui-même l'encodeur, par ONNX Runtime, à partir du fichier ONNX qu'on télécharge. Sur la puce d'IA, le résultat était faux : le texte sortait vide.

- Le premier calcul faux est un produit de matrices de l'attention, dans la première couche. La puce y sortait des valeurs jusqu'à 131 000, alors que ses deux entrées ne peuvent pas donner plus de 4 285. [établi, mesuré le 11 décembre]
- Ce produit, refait sur le PC en 16 bits, est juste. La faute ne vient donc pas du FP16 ni des nombres d'Ultra. [établi]
- Elle vient de la chaîne « export téléchargé + ONNX Runtime 1.29 + compilation sur le téléphone ». Quel maillon exactement : non trouvé. [incertain]

Le même encodeur, exporté par nous depuis le `.nemo` et compilé par les outils de Qualcomm sur le PC, calcule juste sur la même puce. C'est le remède retenu.

## La recette

Elle tient en trois scripts, dans `scripts/chip-encoder/`. Ils tournent dans Ubuntu 22.04 ; sur ton PC fixe, c'est l'Ubuntu de WSL (`wsl -d Ubuntu-22.04 -u root`).

1. `setup.sh` prépare l'atelier, une seule fois : QAIRT 2.40, NeMo, et ce que le convertisseur demande.
2. `export-encoder.py` sort l'encodeur du `.nemo` avec une largeur fixe, 3 008 colonnes pour 30 s. Deux minutes.
3. `compile-for-chip.sh` le convertit en 16 bits, puis le compile pour la puce du Snapdragon 8 Gen 3. Quatre minutes. Il écrit `sm8650/encoder.bin` (1,2 Go) et `sm8650/encoder.onnx` (264 octets).

```
bash setup.sh <zip de QAIRT 2.40.0.251030>
/root/py310/bin/python export-encoder.py <modèle>.nemo 3008 export <encodeur de l'app>.onnx
bash compile-for-chip.sh export out
```

`encoder.onnx` ne contient pas le modèle. C'est une fiche d'un seul nœud qui dit à ONNX Runtime : « le calcul est dans `encoder.bin`, à côté, donne-le à la puce ». L'app garde ainsi un seul moteur.

## Trois choix, et leur raison

**La vraie longueur du son entre dans l'encodeur.** Un énoncé plus court que la largeur est complété par des zéros. Sans sa vraie longueur, l'encodeur lit ces zéros comme du son : sur un son de 9 s complété à 10 s, ses trames ne s'accordent plus qu'à 0,59 avec celles de l'app. Avec la longueur, l'accord est de 0,999999. [établi, mesuré sur le PC] Les recettes publiques (sherpa-onnx, tdavron) n'ont pas cette entrée. La longueur entre comme un nombre décimal, changé en entier dans le graphe, pour que la puce ne reçoive que des décimaux.

**Une seule largeur, 30 s.** Tous les énoncés passent alors par la puce, et le code reste simple. Le prix : chaque énoncé coûte 1,10 s de puce, même court. Avec une largeur de 10 s, un passage coûtait 0,24 s. Le processeur reste plus rapide sous 9 s de son environ. Deux largeurs dans un seul fichier sont possibles d'après la doc de Qualcomm (`weight_sharing_enabled`). [non essayé]

**L'app vérifie la puce à chaque chargement.** Elle fait passer un son connu de 9 s par la puce et compare les trames à celles du processeur. Sous 0,9 d'accord, la puce est refusée, sa raison est gardée, et le processeur prend l'encodeur. Sur ton téléphone, l'accord est de 0,9997.

## Comment l'app le charge

Tout est dans `Model::load`, dans `rust/dictation-core/src/parakeet.rs`.

- Si le dossier du modèle contient `sm8650/encoder.onnx`, la puce d'IA charge celui-là.
- Sinon, l'app fait comme avant : elle compile l'encodeur téléchargé sur le téléphone, à 10 s, et le vérifie de la même façon. Sur ton OnePlus 12, cette voie échoue au contrôle, et le processeur transcrit.
- Dans les deux cas, ce que les réglages affichent (« AI chip », « Graphics chip » ou « Processor ») est ce qui a tourné.

Les bibliothèques de Qualcomm que l'app embarque sont en version 2.42. Elles chargent le fichier compilé par QAIRT 2.40. [établi sur ton téléphone ; la recette publique demandait la même version des deux côtés]

## Les mesures, sur ton OnePlus 12

| Ce qui est mesuré | Résultat |
| --- | --- |
| Accord puce contre processeur, son de contrôle | 0,99968 en moyenne par trame, 0,99945 au plus bas |
| Un passage de 30 s sur la puce | 1,10 s |
| Chargement du fichier | environ 1,5 s |
| Ta dictée de 63,6 s : mots | 223, dont 2 différents et 1 manquant par rapport au processeur |
| Ta dictée de 63,6 s : vitesse | 29,5 fois le temps réel, contre 8,1 sur le processeur |
| Température pendant l'essai | 28,5 °C avant, 29,8 °C après |

## Ce qui n'est pas mesuré

- Quels mots diffèrent du processeur, et lequel des deux a raison.
- La puce pendant un appel ou de la musique. Tu as eu un appel saccadé pendant le premier essai ; la cause n'est pas établie.
- Une dictée d'une heure ou plus : chaleur, batterie.
- La puce graphique : elle calcule toujours faux, et n'est plus essayée que si la puce d'IA refuse.
- Un autre téléphone. Les deux fichiers sont faits pour le Snapdragon 8 Gen 3 seulement.
