# L'enregistreur : un cœur Rust et une coque Kotlin

Le 30 novembre, tu as demandé une app « native, vraiment native », avec le plus possible du cœur en Rust, bien séparé de chaque système. Sur Android, l'écran est en Kotlin avec Material 3 ; sur Windows, il serait en WinUI. Le soir, tu as demandé de virer tout ce qui est en trop : « je commence à transcrire et il y a un petit encart, là, texte, avec un petit bouton pour copier tout ». L'app fait donc ceci, et rien de plus : un gros bouton rond, au micro, commence et arrête une **dictée** ; le son est écrit sur le téléphone au fil de ta parole, écran verrouillé ; rien n'est perdu si l'app meurt ; un cadre, au-dessus, montrera le texte, avec un bouton qui le copie tout. Il n'y a plus de liste, plus de réécoute, et le son n'est pas un objet que tu gardes.

Le mot « prise » est parti. Une **dictée**, comme dans le glossaire de Deckle, c'est ce que tu dis entre le geste qui la commence et celui qui l'arrête, et le texte qu'elle rend.

## Les mots, une fois

- **Rust** : le langage du cœur. Le même code se compile pour ton PC et pour ton téléphone.
- **Kotlin** : le langage que Google donne pour écrire les apps Android. Il tourne dans la machine Java d'Android, comme le Java, et il appelle directement tout ce qu'Android offre.
- **Crate** : un paquet de code Rust, avec son fichier `Cargo.toml`. **Cargo** est l'outil qui le construit et le teste.
- **Bibliothèque native** (`.so`) : du code compilé pour le processeur du téléphone, que l'app charge au démarrage. Le cœur Rust devient le fichier `libdictation.so`.
- **JNI** (Java Native Interface) : le pont entre Kotlin et une bibliothèque native. Kotlin déclare une fonction sans corps ; Android la cherche dans le `.so` par son nom.
- **NDK** (Native Development Kit) : la part du SDK d'Android qui sert au code natif. Ici, seul son éditeur de liens (`clang`) sert : il assemble le code Rust compilé en un `.so` qu'Android sait charger.
- **ABI** : le type de processeur visé. `arm64-v8a` pour tes téléphones, `x86_64` pour l'émulateur. L'APK porte un `.so` pour chacun.
- **Compose** (Jetpack Compose) : la façon actuelle d'écrire un écran Android en Kotlin. On écrit des fonctions qui décrivent l'écran ; quand une donnée change, Compose redessine ce qui en dépend.
- **Material 3** : le système d'interface de Google. Ses composants (bouton, carte, couleurs, formes) donnent l'allure du téléphone sans travail de design.
- **Couleurs dynamiques** : depuis Android 12, le téléphone tire une palette de ton fond d'écran ; une app qui les prend a les couleurs de ton téléphone.
- **Fréquence d'échantillonnage** : le nombre de mesures du son par seconde. 48 000 est la fréquence habituelle d'un micro de téléphone ; les modèles de dictée lisent 16 000.

## Qui fait quoi

| Rôle | Où | Pourquoi là |
| --- | --- | --- |
| Le format WAV, le nom du fichier d'une dictée, l'écriture du son au fil de l'eau, la réparation d'un fichier coupé | **Rust**, crate `dictation-core` (`rust/dictation-core/src/lib.rs`, 150 lignes) | rien de cela ne dépend d'Android : ce sont des fichiers et des octets. Le même crate servira une app Windows. |
| Le pont entre Kotlin et le cœur | **Rust**, crate `dictation-android` (`rust/dictation-android/src/lib.rs`, 120 lignes) | il ne contient aucune logique : il traduit des valeurs Java en valeurs Rust et retour. Retirer Android, c'est retirer ce crate ; le cœur ne change pas. |
| Le service au premier plan, la notification, le verrou d'éveil | **Kotlin**, `RecordingService.kt` | Android crée ces objets lui-même, à partir de classes Java ou Kotlin nommées dans le manifeste. Rust peut appeler Java, mais il ne peut pas être une classe Java. [établi : JNI sur Android ne sait pas définir de classe] |
| La lecture du micro | **Kotlin**, `RecordingService.kt` | voir plus bas. |
| La permission du micro, l'écran, la copie | **Kotlin**, `MainActivity.kt` | la permission, l'écran et le presse-papiers passent par des classes d'Android. |
| La déclaration des fonctions du cœur | **Kotlin**, `Core.kt` (30 lignes) | c'est la seule porte de Kotlin vers Rust. |

### Pourquoi le micro est lu en Kotlin

Deux voies existaient : lire le micro en Rust, par AAudio (l'interface son du NDK), ou le lire en Kotlin par `AudioRecord` et passer chaque paquet au cœur. J'ai pris la seconde, pour trois raisons :

1. **Moins de code.** La boucle `AudioRecord` tient en une quinzaine de lignes. AAudio en Rust demande soit un crate en plus (`ndk`, sans version depuis 2024), soit des liaisons C écrites à la main.
2. **Le micro est propre à chaque système.** Sur Windows, il se lirait par WASAPI, pas par AAudio. Mettre AAudio dans le cœur l'attacherait à Android ; le laisser dehors garde le cœur commun.
3. **Le prix est petit.** Chaque dixième de seconde (9 600 octets à 48 000 mesures par seconde) traverse le pont une fois, soit dix appels par seconde. [interprétation : négligeable pour le processeur ; non mesuré]

### Le son brut du micro

Tu as demandé le son brut : « on travaille nous-mêmes le brut ». Une app ne lit pas le micro directement. Elle demande à Android une **source** : un profil qui dit quel traitement Android applique au son avant de le rendre.

```kotlin
val raw = getSystemService(AudioManager::class.java)
    .getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) != null
```

Cette ligne demande au téléphone s'il déclare la source `UNPROCESSED` (« non traité »). La documentation la décrit ainsi : « tuned for unprocessed (raw) sound if available, behaves like DEFAULT otherwise ». [établi, developer.android.com, référence de `MediaRecorder.AudioSource`] Un téléphone qui ne la déclare pas répond `null`. [établi par les règles de compatibilité d'Android, le CDD ; lu par résumé, pas mot à mot]

```kotlin
.setAudioSource(if (raw) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION)
```

Si le téléphone la déclare, l'app la prend. Sinon, l'app garde `VOICE_RECOGNITION`. Pourquoi pas `UNPROCESSED` quand même : sur un téléphone qui ne la déclare pas, Android la remplace par `DEFAULT`, la source ordinaire, qui peut porter des traitements. `VOICE_RECOGNITION`, elle, doit avoir par défaut la réduction de bruit et le réglage automatique du volume coupés. [établi par le CDD, section 5.4.2 ; lu par résumé] C'est donc la source la plus proche du brut qu'un tel téléphone promet.

### Le son à la fréquence du micro

Avant, l'app demandait 16 000 mesures par seconde, et Android **rééchantillonnait** : il recalculait le son du micro à une autre fréquence avant de le rendre. Maintenant, l'app ne demande aucune fréquence :

```kotlin
AudioRecord.Builder()
    .setAudioSource(...)
    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
    .setBufferSizeInBytes(BUFFER_BYTES)
    .build()
```

Le format dit « 16 bits, un canal », et rien sur la fréquence. La documentation d'Android dit ce qui se passe alors : « The sample rate will depend on the device actually selected for capture and can be queried with getSampleRate() method. » [établi, developer.android.com, référence de `AudioRecord.Builder`] Pour une fréquence non donnée, elle ajoute : « for AudioRecord it is usually the source sample rate ». [établi, référence de `AudioFormat`, `SAMPLE_RATE_UNSPECIFIED`]

```kotlin
val rate = recorder.sampleRate
```

Cette ligne lit la fréquence qu'Android a choisie. L'app la donne au cœur, qui l'écrit dans l'en-tête du fichier. Sur l'émulateur, c'est 48 000. [établi, vu au journal le 30 novembre] Sur ton téléphone, le journal le dira : `recording started: dictation-….wav at 48000 Hz`.

« Usually » veut dire « d'habitude » : la documentation ne promet pas que la fréquence rendue est celle du matériel, ni qu'aucun rééchantillonnage n'a lieu dans le pilote. [incertain : seul un essai sur ton téléphone, avec `dumpsys media.audio_flinger`, montrerait la fréquence du flux d'entrée du pilote]

**La mémoire tampon.** Android garde le son entre deux lectures de l'app dans une mémoire tampon. Avant, sa taille venait de `getMinBufferSize`, qui demande une fréquence, et la documentation interdit d'y passer « non précisée ». L'app réserve donc 192 000 octets, soit au moins une seconde jusqu'à 96 000 mesures par seconde.

**Ce que ça change dans le fichier.** À 48 000 mesures par seconde, le son pèse trois fois plus qu'à 16 000 : 96 000 octets par seconde, environ 345 Mo par heure, 1 Go pour trois heures. Un WAV ne dépasse pas 4 Go, soit environ 12 heures à 48 000.

**Ce que ça change pour le cœur.** Il ne connaît plus de fréquence fixe. Il reçoit celle du micro au début de la dictée et l'écrit dans l'en-tête. La réparation ne réécrit plus que les deux champs de longueur de l'en-tête : la fréquence écrite au début reste. Le cœur ne convertit rien : la conversion en 16 000, que les modèles de dictée demandent, viendra avec la transcription.

**Ce qui reste entre l'app et le matériel**, même avec `UNPROCESSED` et sans fréquence demandée :

1. **Le micro et son préampli.** La forme du micro, son boîtier et le gain analogique sont du matériel : aucun logiciel ne les retire.
2. **Le pilote du fabricant** (la HAL audio). C'est lui qui tient la promesse « non traité ». Android ne la vérifie pas sur ton téléphone ; il fait confiance au fabricant, que les tests de compatibilité de Google contrôlent. [interprétation]
3. **Le choix du micro.** Un téléphone a deux ou trois micros. Le pilote choisit lequel, ou lesquels, donnent le son mono que l'app demande. [interprétation]
4. **Le partage du micro.** Depuis Android 10, si une app prioritaire (l'assistant, un appel, une app au premier plan) prend le micro, l'app qui enregistrait continue mais reçoit du silence. [établi, developer.android.com, « Sharing audio input »]

## Ce que devient le son d'une dictée

Aujourd'hui, aucune transcription n'existe. Rien ne peut donc rendre de texte, et la spec veut que rien de ce que tu dis ne soit perdu avant que son texte existe. Le fichier d'une dictée **reste donc sur le téléphone**, dans le dossier privé de l'app (`files/dictations`), fermé et complet, invisible dans l'app. L'app ne le montre pas, ne le rejoue pas, ne le supprime pas. Quand la transcription existera, elle lira ce fichier, rendra son texte, puis le supprimera, comme Deckle.

Les prises d'avant restent dans `files/takes` : plus rien ne les lit.

## Comment Kotlin et Rust se parlent

Dans `Core.kt`, Kotlin charge la bibliothèque et déclare les fonctions du cœur, sans corps :

```kotlin
init { System.loadLibrary("dictation") }
```

Cette ligne charge `libdictation.so` la première fois que Kotlin touche à `Core`. Android choisit le fichier du bon processeur dans l'APK.

```kotlin
external fun append(handle: Long, sound: ByteArray, length: Int)
```

`external` dit : le corps de cette fonction est dans une bibliothèque native. Android le cherche sous le nom `Java_local_apps_dictation_Core_append`.

Côté Rust, la colle porte ce nom :

```rust
#[jni_mangle("local.apps.dictation.Core")]
pub fn append<'l>(mut env: EnvUnowned<'l>, _this: JObject<'l>, handle: jlong, sound: JByteArray<'l>, length: jint) {
```

`#[jni_mangle(...)]` fabrique le nom qu'Android cherche. La fonction copie les octets du tableau Java dans un tableau Rust, puis appelle `Recording::append` du cœur. Le crate `jni` (0.22.4) fait la traduction.

**Le jeton d'une dictée.** Une dictée en cours est un objet Rust (`Recording`) qui tient le fichier ouvert. Kotlin ne peut pas tenir un objet Rust ; il tient un nombre, le **jeton** (`handle`) : l'adresse de l'objet, que `start` rend et que `append`, `path` et `finish` reprennent. `finish` rend l'objet à Rust, qui le libère ; le jeton n'est plus valable après. Ce sont les seules lignes `unsafe` du code Rust, et chacune dit pourquoi elle est sûre.

**Les erreurs.** Si le disque refuse, le cœur rend une erreur Rust (`io::Error`). La colle la lance côté Kotlin comme une `IOException`, que `RecordingService` attrape : il garde tout le son déjà écrit, montre « Le micro n'a pas pu s'ouvrir. Le son est gardé jusqu'à cet instant. » et s'arrête. Une panique Rust (une erreur de programmation) ne traverse jamais le pont : `jni` la rattrape et la change en exception Java.

## Le cœur, `rust/dictation-core`

```rust
let mut file = OpenOptions::new().write(true).create_new(true).open(&path)?;
file.write_all(&wav::header(sample_rate, 0))?;
```

Une dictée commence par un fichier neuf et son en-tête, qui dit la fréquence du micro et « longueur zéro ». `create_new` refuse d'ouvrir un fichier qui existe déjà : deux dictées commencées dans la même seconde ne s'écrasent jamais.

```rust
pub fn append(&mut self, sound: &[u8]) -> io::Result<()> {
    self.file.write_all(sound)
}
```

Chaque paquet va droit dans le fichier, sans mémoire tampon entre les deux. Si l'app meurt, tout le son reçu jusque-là est sur le téléphone : au pire, le dernier dixième de seconde manque.

```rust
let data_size = file.metadata()?.len().saturating_sub(HEADER_SIZE) & !1;
```

C'est le cœur de la réparation (`wav::close`). La longueur du son est la taille du fichier moins les 44 octets d'en-tête ; `& !1` la ramène à un nombre pair, pour ne garder que des échantillons entiers (un échantillon fait 2 octets). Puis les deux champs de longueur de l'en-tête sont réécrits ; la fréquence n'est pas touchée.

`repair` ferme ainsi chaque fichier de dictée resté ouvert, sauf celui en cours. Il ne touche qu'aux fichiers dont le nom est celui d'une dictée. L'écran l'appelle à chaque retour au premier plan, pour que le son soit complet quand la transcription le lira.

Le nom d'un fichier est l'instant où la dictée commence (`dictation-2026-11-30T16-21-31.wav`). La liste des fichiers et leur durée ne servaient qu'à l'écran : elles sont parties du cœur.

Les tests sont dans `rust/dictation-core/tests/dictation_core.rs` : sept, un par promesse (dictée jamais finie réparée avec tout son son et sa fréquence, dictée en cours laissée telle quelle, autres fichiers laissés tels quels, dictée coupée au milieu d'un échantillon, dictée finie fermée avec sa fréquence et sa longueur, pas d'écrasement, nom donné par l'instant du début). Ils écrivent à 48 000 : un cœur qui retomberait sur une fréquence fixe les ferait échouer. Ils passent par `cargo test` sur le PC, sans téléphone.

## La coque Kotlin

### `RecordingService.kt`

Service au premier plan de type micro, notification avec « Arrêter », verrou d'éveil, `START_NOT_STICKY`. Il ouvre le micro d'abord, lit sa fréquence, puis crée le fichier avec elle. La boucle :

```kotlin
val n = recorder.read(buffer, 0, buffer.size)
Core.append(handle, buffer, n)
```

Kotlin lit un dixième de seconde du micro, puis le donne au cœur, qui l'écrit.

### `MainActivity.kt` : l'écran en Compose et Material 3

```kotlin
MaterialExpressiveTheme(
    colorScheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
) { Screen() }
```

`MaterialExpressiveTheme` est le thème de la dernière version de Material 3 (« Expressive », dans `material3` 1.5.0). On lui donne les couleurs dynamiques du téléphone, claires ou sombres selon son réglage. Aucune couleur n'est choisie par nous.

Le 30 novembre au soir, tu as jugé le premier écran mauvais, et tu l'as décrit : « c'est un gros bouton avec un micro dessus […] un tiers presque, au milieu, gros, rond », en bas ; au-dessus, un cadre qui prend le reste ; le cadre « plus noir ou plus blanc » que le fond, « pas plus gris ». L'écran est refait ainsi, à partir des pages de m3.material.io lues dans un navigateur.

L'écran, de haut en bas, dans un `Scaffold` (le cadre de page de Material 3, qui laisse la place des barres du système) :

1. **Le cadre du texte**, qui prend toute la place que le bouton laisse. En tête : « Texte » et un bouton texte (`TextButton`) « Tout copier ». Dessous, le texte, en style `bodyLarge` : « Body styles are used for longer passages of text in your app ». [établi, m3.material.io, Typography › Applying type]
2. **Une ligne d'état** : « Touche le micro pour dicter. » ou « Enregistre. Tu peux verrouiller l'écran. » Elle lit si le service enregistre, donc elle dit l'état réel, en mots : il se lit sans les couleurs et sans les animations, comme le veut la spec.
3. **Le gros bouton rond au micro**, centré en bas.

**Les couleurs du cadre et du fond.** Tu pensais que Material l'avait prévu : c'est le cas. La page des rôles de couleur donne cinq « surface containers », du plus bas au plus haut, et dit qu'ils servent à « creating hierarchy and nested containers ». [établi, m3.material.io, Color › Color roles] Le fond de l'app prend le rôle par défaut, `surfaceContainer` (« Default container color »), un gris. Le cadre prend le plus bas, `surfaceContainerLowest` : blanc en clair, presque noir en sombre. Le cadre va donc à l'extrême dans les deux thèmes, et le fond reste gris. Le texte prend `onSurface`, fait pour « any surface or surface container color ». Ce sont des rôles : les couleurs dynamiques du téléphone les remplissent, aucune couleur n'est inventée.

**Pourquoi le cadre n'est pas une carte.** Il prend une hauteur fixe, le reste de l'écran, donc un long texte doit défiler dedans. Material 3 l'interdit à une carte sur téléphone : « On a mobile device, cards can't internally scroll, as it could cause two scroll bars to be displayed ». [établi, m3.material.io, Cards › Guidelines] Le cadre est donc une simple `Surface`, la brique de base de Material, à coins `large`, et c'est son texte qui défile.

**Pourquoi le bouton est un bouton-icône, et pas un FAB.** Le FAB (le bouton flottant de l'action principale) ne fait au plus que 96 dp, et Material le met d'habitude en bas à droite : « In compact and medium breakpoints, the best place for the FAB is typically the lower right corner of a screen », avec « a medium FAB for mobile layouts ». [établi, m3.material.io, FAB › Guidelines] Tu voulais un tiers de l'écran, au milieu. Le bouton-icône d'Expressive a une taille « Extra large - 136dp » ; sur un téléphone de 412 dp de large, c'est un tiers. [établi, m3.material.io, Icon buttons › Guidelines] Il est plein (`FilledIconButton`), car « use the filled style for visual impact and key actions that require high emphasis ». La même page prend presque ton cas pour exemple : « The main action should be the most visually prominent, whether through color or size, like starting and stopping a timer ».

**Pourquoi en bas.** C'est l'exemple de Material lui-même. La page « Applying M3 Expressive » montre Aura, une app de respiration à une seule action : « The button's large size and low placement makes it easy to reach when holding a phone », et « The rounded button form reinforces it as a distinct, touchable control ». [établi, m3.material.io, Usability › Applying M3 Expressive] La page des écrans compacts dit aussi de mettre ce qu'on touche « near the bottom of a compact window so they're easy to reach », avec des marges de 16 dp. [établi, m3.material.io, Breakpoints › Compact]

**Comment le bouton dit son état.** Au repos, il est rond avec le micro. Pendant la dictée, il devient carré, aux coins arrondis, avec le signe stop. Le carré vient des boutons-icônes à bascule de Material : « toggle icon buttons also change the resting shape from round (unselected) to square (selected) ». [établi, m3.material.io, Icon buttons › Specs] C'est une interprétation : notre bouton n'est pas une bascule au sens de Material, mais il en a les deux états. L'état passe donc par trois choses à la fois : la forme, l'icône et la ligne d'état ; la couleur seule ne porte rien. Pour un lecteur d'écran, son nom dit l'action qu'il fera : « Commencer » ou « Arrêter », comme le demande la page d'accessibilité : « The accessibility label for icon buttons describes the action the button is executing ». [établi, m3.material.io, Icon buttons › Accessibility] Il fait 136 dp, bien plus que les 48 dp minimum de zone de toucher.

**L'icône du micro.** Elle est un seul fichier de l'app, `res/drawable/mic.xml`, le tracé de l'icône « mic » de Material, et `stop.xml` pour le stop. Pas de bibliothèque d'icônes en plus pour deux dessins. L'exemple de Google Jetchat (`compose-samples`) fait de même : son bouton micro dessine `R.drawable.ic_mic`.

**Rien à gauche ni à droite du bouton.** Tu y voyais peut-être des options. Aujourd'hui, l'app n'a aucun réglage réel : y mettre un bouton serait mettre un bouton qui ne fait rien. La place reste libre pour le jour où un réglage existe.

Aujourd'hui, rien n'écrit de texte. Le cadre est vide et le dit : « Aucun texte. La transcription n'est pas encore dans l'app. » Rien de faux n'y est mis. « Tout copier » est désactivé tant qu'il n'y a rien à copier : `enabled = text.isNotEmpty()`. Quand il copie, il passe par le presse-papiers d'Android (`ClipboardManager`). L'app n'affiche aucun message après la copie : depuis Android 13, le téléphone montre lui-même ce qui a été copié, et Google recommande de ne pas doubler ce message. [établi, developer.android.com, guide « Copy and paste »]

Les textes restent dans `res/values/strings.xml`, un seul catalogue, lus par leur clé (`stringResource`).

Pages lues dans le navigateur le 30 novembre : Color › Color roles ; FAB › Overview et Guidelines ; Icon buttons › Specs, Guidelines et Accessibility ; Layout › Scaffold › Panes ; Breakpoints › Compact ; Usability › Applying M3 Expressive ; Typography › Applying type. Non lues : la page des formes (le choix des coins `large` du cadre n'y a pas été vérifié) et la page des contrastes de couleur.

## Comment l'APK est construit

`.\gradlew.bat :dictation:assembleDebug` fait tout :

1. La tâche `buildRust` lance `cargo build --release` pour `aarch64-linux-android` et `x86_64-linux-android`. L'éditeur de liens est le `clang` du NDK, donné à cargo par une variable de ce seul processus (`CARGO_TARGET_..._LINKER`). Aucun outil en plus : `cargo-ndk` n'a pas servi.
2. Elle copie chaque `libdictation.so` dans `dictation/build/rustJniLibs/<ABI>/`, d'où Gradle le met dans l'APK.
3. Gradle compile le Kotlin et assemble l'APK.

Ce chemin ne marche que depuis Windows : la tâche nomme le dossier `windows-x86_64` du NDK.

## Ce qui a été vérifié, et où

- **Sur le PC, par des tests** : les sept tests du cœur passent (`cargo test`). [établi]
- **Sur un téléphone simulé (émulateur Android 17), le 30 novembre à 22 h 30, filmé par le script** [établi pour chaque ligne] :
  - l'écran en clair et en sombre, au repos et pendant la dictée : le cadre dit qu'il n'a aucun texte, « Tout copier » est désactivé, le bouton s'appelle « Arrêter » pendant la dictée et « Commencer » après ;
  - écran verrouillé, puis veille profonde forcée (Android a répondu « deep idle ») : 27 s de son écrites pour 27,05 s écoulées ;
  - arrêt par le bouton « Arrêter » de la notification : l'en-tête dit la vraie longueur (12,3 s) et le service ne tourne plus ;
  - arrêt par le bouton de l'app : idem (8,1 s) ;
  - app tuée en pleine dictée après 10 s : le fichier garde 9,9 s de son, en-tête à zéro ; à la réouverture, l'en-tête est réparé, toujours à 48 000 ;
  - chaque fichier est à 48 000 mesures par seconde, la source est `UNPROCESSED`, et le journal n'a aucune erreur.
  Pour les refaire : `docs/emulator-checks.md`.
- **Vu à l'œil** : les quatre captures de l'écran, en grand, et la vidéo `screen.mp4` image par image, une par seconde : le bouton passe du rond au micro au carré au stop, puis revient.
- **Jamais vu** : la copie d'un vrai texte (il n'y en a pas encore), un long texte qui défile dans le cadre, le bouton pressé (sa forme change sous le doigt), et les autres vidéos image par image.
- **Ce que seul ton téléphone peut montrer** : une vraie dictée de trois heures, le vrai micro et sa fréquence, la façon dont ton téléphone traite la batterie, les couleurs que ton téléphone donne à l'app. L'émulateur a tourné son coupé (`-no-audio`), sans le micro du PC : il a enregistré du silence. [incertain jusqu'à un essai sur ton téléphone]

## Les versions choisies

- **Android 14 minimum** (`minSdk = 34`), **cible Android 16** (`targetSdk = 36`), comme avant.
- **Compilé contre Android 37.2** (`compileSdk`). Les bibliothèques Compose actuelles l'exigent. Compiler contre une version ne change pas le comportement de l'app ; seule la cible le fait.
- **Compose** par la BOM 2026.11.01 (une liste de versions qui vont ensemble), soit `material3` 1.5.0, et `activity-compose` 1.13.0.
- **Kotlin 2.2.10**, celui qu'intègre le plugin Android de Gradle 9.5.3, et le plugin Compose de la même version.
- **Rust 1.99.1** (Scoop), crate `jni` 0.22.4, NDK 30.0.16248370.
