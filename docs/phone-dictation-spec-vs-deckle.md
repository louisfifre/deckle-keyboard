# La spec de la dictée sur téléphone, face à celle de Deckle

Le 30 novembre, tu as dit : « Moi, ce que je veux, c'est du texte à la fin. Je veux pas les enregistrements. » La spec du téléphone avait été écrite sans partir de celle de Deckle : elle faisait des prises un produit, avec une liste et une réécoute. Elle est réécrite à partir de [la spec de Deckle](../../deckle/specs/dictation/deckle-dictation.md). Cette note dit, règle par règle, ce que dit Deckle, ce que dit maintenant le téléphone, et pourquoi quand ça diffère. La spec est en anglais : [specs/dictation/phone-dictation.md](../specs/dictation/phone-dictation.md). Elle reste marquée « non relue ».

Un mot, une fois : un **énoncé**, c'est un morceau de ta voix entre deux silences. C'est l'unité que la dictée transcrit au fil de ta parole.

## Règle par règle

| Sujet | Deckle | Téléphone | Pourquoi la différence |
| --- | --- | --- | --- |
| Le besoin | Lancer l'écoute, ne plus s'en occuper, récupérer tout ce qu'on a dit en un texte bien cadré | Le même, mot pour mot | — |
| Un geste lance, le même arrête | Un raccourci clavier, partout dans Windows | Un geste que le téléphone offre partout, écran verrouillé compris ; lequel reste ouvert | Pas de clavier sur un téléphone |
| On ne te coupe jamais | Ni le temps ni un silence n'arrêtent l'écoute | Pareil, et le verrouillage de l'écran non plus | Le téléphone est dans ta poche, écran verrouillé |
| Seule ta voix compte | Un frottement ou un bruit ne passe pas pour de la parole | Pareil | — |
| La durée | Une heure tient comme deux minutes | Trois heures tiennent comme deux minutes, et la mémoire du téléphone tient | Tu parles des heures, et le téléphone a peu de mémoire |
| Le découpage | La voix est transcrite énoncé par énoncé pendant que tu parles ; une hésitation ne coupe pas une phrase | Pareil, avec le même découpage que Deckle ; un énoncé trop long sans silence est coupé à son moment le plus calme | Le téléphone ne peut pas transcrire un long morceau d'un coup : le découpage est ce qui rend trois heures possibles |
| Changer de sujet | Marqué tout seul ou d'un geste ; le texte garde les séparations | Pareil, sans sortir le téléphone | — |
| Retrouver le fil | Tes derniers mots se lisent d'un coup d'œil, sans cacher ce que tu regardes | Tes derniers mots s'affichent dans la notification de la dictée ; sur l'écran verrouillé, seulement si le réglage du téléphone y montre le contenu des notifications | Sur un téléphone, la notification est ce qui reste visible par-dessus tout ; le réglage protège ce que tu dis des regards |
| Rien n'est perdu | Le son et le texte sont gardés sur la machine, protégés, pendant la dictée ; si elle s'arrête mal, Deckle retranscrit au démarrage suivant | Pareil, sur le téléphone | Le téléphone tue les apps, tombe en panne de batterie ou de place : le cas arrive bien plus souvent, la règle ne change pas |
| Le son, une fois le texte rendu | Supprimé | Supprimé | — |
| Où va le texte | Prêt à coller là où tu veux ; Deckle ne le met nulle part tout seul | Pareil ; la notification te dit qu'il est prêt | — |
| Le micro pris par un autre | Rien | Un appel ou l'assistant prend le micro : la dictée continue, dit que le micro est pris, et t'entend de nouveau quand il revient | Android donne du silence à la dictée pendant ce temps : ces mots-là ne peuvent pas être rattrapés |
| Le son brut | Deckle capte le micro dans son format et convertit lui-même en 16 kHz [établi, lu dans son code] | L'app prend le son le plus brut que le téléphone donne, sans réduction de bruit, sans réglage du volume, sans changer le nombre de mesures par seconde, et fait elle-même ce que la transcription demande | Tu veux ton son à toi, pas un son retravaillé par Android |
| Où se fait la transcription | Sur l'ordinateur | Sur le téléphone ou sur une machine à toi, jamais un service extérieur ; lequel reste ouvert | Le téléphone peut manquer de puissance |
| La réécriture par paliers | Choisie une fois, des paliers par longueur, dans un pli de la page | Pareil, sans la règle du pli | Le pli est un détail de l'écran de Deckle ; sur le téléphone, la place des paliers suit les usages d'Android |
| Les règles communes | Ce qu'on montre est l'état réel ; tout passe sans animations et sans couleurs | Les mêmes, liées à celles de Deckle | — |
| Rien ne sort | Règle du projet Deckle | Rien de ce que tu dis ne quitte le téléphone, sauf pour une machine à toi | Déjà demandé pour le téléphone |

Sur le découpage : Deckle coupe la voix en énoncés avec un découpeur d'énergie, qui n'est pas un modèle, puis rogne chaque énoncé avec le modèle Silero. [établi, lu dans le code de Deckle] « Le même modèle que Deckle », c'est donc ce couple. La spec dit « le même découpage que Deckle », sans nommer le modèle : si Deckle change, le téléphone suit.

Ce que la spec dit de ne pas faire, sous « Limits » : pas de liste des dictations passées, pas de réécoute. Le son n'existe que pour que rien ne se perde avant que son texte soit rendu.

## Ce que l'app fait aujourd'hui et que la spec ne veut plus

Rien n'est changé dans le code pour l'instant. C'est du travail à faire plus tard :

1. **Les prises sont gardées.** Chaque prise reste sur le téléphone jusqu'à ce que tu la supprimes à la main. La spec veut que le son soit retiré une fois son texte rendu.
2. **La liste des prises.** L'écran liste chaque prise, la plus récente en tête. Elle sort.
3. **La réécoute.** Toucher une prise la joue. Elle sort, avec le lecteur.
4. **La réparation des prises coupées et la liste dans le cœur Rust** (`repair`, `list`). La réparation sert encore : c'est ce qui permet de retranscrire au démarrage suivant. La liste ne sert plus à l'écran, seulement à retrouver une dictée restée sans texte.
5. **Le son en 16 kHz demandé à Android.** L'app demande 16 000 mesures par seconde, et Android rééchantillonne. La spec veut le son au nombre de mesures du micro, converti par l’app.
6. **Le son non protégé.** La spec, comme Deckle, veut le son et le texte gardés protégés, lisibles par toi seul. Aujourd'hui, ce sont des WAV dans le dossier de l'app. [interprétation : le dossier privé d'une app Android n'est lisible que par elle, ce qui couvre peut-être déjà la règle ; à vérifier]
7. **Le mot « prise ».** Il quitte le glossaire de la spec. Il reste dans le code, dans `docs/recorder-explained.md`, dans `docs/emulator-checks.md` et dans la phrase d'`AGENTS.md` qui dit que l'app « ne perd jamais une prise ».
8. **Ce qui manque encore**, et qui était déjà du travail à faire : la transcription, le découpage en énoncés, le texte prêt à coller, les derniers mots dans la notification, le geste unique, la réécriture.

## Ce qui reste à trancher

Quatre questions, dans la spec sous « Open », chacune avec ma recommandation :

1. **Le geste qui lance et arrête de partout.** Je recommande une tuile des réglages rapides : on la tire du haut de n'importe quel écran, verrouillé ou non, et la même touche lance et arrête.
2. **Où se font la transcription et la réécriture.** Je recommande le téléphone, pour dicter en voiture sans réseau ; une machine à toi seulement si les mesures montrent que le téléphone ne suit pas.
3. **Les modèles en 8 bits sur le téléphone**, contre la règle de Deckle (BF16, FP16 ou FP32). Je recommande la règle de Deckle, sauf si la mesure en français ne montre aucune perte dans le texte.
4. **Le téléphone de tous les jours** : le Pixel 6a sous GrapheneOS ou le OnePlus 12.
