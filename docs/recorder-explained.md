# L'enregistreur, refait : un cœur Rust et une coque Kotlin

Le 30 novembre, tu as demandé une app « native, vraiment native », avec le plus possible du cœur en Rust, bien séparé de chaque système. Sur Android, l'écran est en Kotlin avec Material 3 ; sur Windows, il serait en WinUI. Cette brique refait l'enregistreur de l'après-midi de cette façon. Elle fait la même chose, et rien de plus : commencer et arrêter une prise, lister les prises, en réécouter une. Le son est écrit sur le téléphone au fil de ta parole, écran verrouillé, et rien n'est perdu si l'app meurt.

## Les mots, une fois

- **Rust** : le langage du cœur. Le même code se compile pour ton PC et pour ton téléphone.
- **Kotlin** : le langage que Google donne pour écrire les apps Android. Il tourne dans la machine Java d'Android, comme le Java, et il appelle directement tout ce qu'Android offre.
- **Crate** : un paquet de code Rust, avec son fichier `Cargo.toml`. **Cargo** est l'outil qui le construit et le teste.
- **Bibliothèque native** (`.so`) : du code compilé pour le processeur du téléphone, que l'app charge au démarrage. Le cœur Rust devient le fichier `libdictation.so`.
- **JNI** (Java Native Interface) : le pont entre Kotlin et une bibliothèque native. Kotlin déclare une fonction sans corps ; Android la cherche dans le `.so` par son nom.
- **NDK** (Native Development Kit) : la part du SDK d'Android qui sert au code natif. Ici, seul son éditeur de liens (`clang`) sert : il assemble le code Rust compilé en un `.so` qu'Android sait charger.
- **ABI** : le type de processeur visé. `arm64-v8a` pour tes téléphones, `x86_64` pour l'émulateur. L'APK porte un `.so` pour chacun.
- **Compose** (Jetpack Compose) : la façon actuelle d'écrire un écran Android en Kotlin. On écrit des fonctions qui décrivent l'écran ; quand une donnée change, Compose redessine ce qui en dépend.
- **Material 3** : le système d'interface de Google. Ses composants (bouton, liste, couleurs, formes) donnent l'allure du téléphone sans travail de design.
- **Couleurs dynamiques** : depuis Android 12, le téléphone tire une palette de ton fond d'écran ; une app qui les prend a les couleurs de ton téléphone.

## Qui fait quoi

| Rôle | Où | Pourquoi là |
| --- | --- | --- |
| Le format WAV, le nom d'une prise, l'écriture du son au fil de l'eau, la réparation d'une prise coupée, la liste des prises | **Rust**, crate `takes` (`rust/takes/src/lib.rs`, 222 lignes) | rien de cela ne dépend d'Android : ce sont des fichiers et des octets. Le même crate servira une app Windows. |
| Le pont entre Kotlin et le cœur | **Rust**, crate `dictation-android` (`rust/dictation-android/src/lib.rs`, 131 lignes) | il ne contient aucune logique : il traduit des valeurs Java en valeurs Rust et retour. Retirer Android, c'est retirer ce crate ; le cœur ne change pas. |
| Le service au premier plan, la notification, le verrou d'éveil | **Kotlin**, `RecordingService.kt` | Android crée ces objets lui-même, à partir de classes Java ou Kotlin nommées dans le manifeste. Rust peut appeler Java, mais il ne peut pas être une classe Java. [établi : JNI sur Android ne sait pas définir de classe] |
| La lecture du micro | **Kotlin**, `RecordingService.kt` | voir plus bas. |
| La permission du micro, l'écran, la réécoute | **Kotlin**, `MainActivity.kt` | la permission et l'écran passent par des classes d'Android. La réécoute utilise `MediaPlayer`, le lecteur d'Android : aucun code à écrire pour lire un WAV. |
| La déclaration des fonctions du cœur | **Kotlin**, `Core.kt` (42 lignes) | c'est la seule porte de Kotlin vers Rust. |

### Pourquoi le micro est lu en Kotlin

Deux voies existaient : lire le micro en Rust, par AAudio (l'interface son du NDK), ou le lire en Kotlin par `AudioRecord` et passer chaque paquet au cœur. J'ai pris la seconde, pour trois raisons :

1. **Moins de code.** La boucle `AudioRecord` existait et marchait : une quinzaine de lignes. AAudio en Rust demande soit un crate en plus (`ndk`, sans version depuis 2024), soit des liaisons C écrites à la main.
2. **Le micro est propre à chaque système.** Sur Windows, il se lirait par WASAPI, pas par AAudio. Mettre AAudio dans le cœur l'attacherait à Android ; le laisser dehors garde le cœur commun.
3. **Le prix est petit.** Chaque dixième de seconde (3 200 octets) traverse le pont une fois, soit dix appels par seconde. [interprétation : négligeable pour le processeur ; non mesuré]

### Le son brut du micro

Le 30 novembre, tu as demandé le son brut : « on travaille nous-mêmes le brut ». Une app ne lit pas le micro directement. Elle demande à Android une **source** : un profil qui dit quel traitement Android applique au son avant de le rendre.

```kotlin
val raw = getSystemService(AudioManager::class.java)
    .getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) != null
```

Cette ligne demande au téléphone s'il déclare la source `UNPROCESSED` (« non traité »). La documentation la décrit ainsi : « tuned for unprocessed (raw) sound if available, behaves like DEFAULT otherwise ». [établi, developer.android.com, référence de `MediaRecorder.AudioSource`] Un téléphone qui ne la déclare pas répond `null`. [établi par les règles de compatibilité d'Android, le CDD ; lu par résumé, pas mot à mot]

```kotlin
if (raw) MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
```

Si le téléphone la déclare, l'app la prend. Sinon, l'app garde `VOICE_RECOGNITION`, la source d'avant. Pourquoi pas `UNPROCESSED` quand même : sur un téléphone qui ne la déclare pas, Android la remplace par `DEFAULT`, la source ordinaire, qui peut porter des traitements. `VOICE_RECOGNITION`, elle, doit avoir par défaut la réduction de bruit et le réglage automatique du volume coupés. [établi par le CDD, section 5.4.2 ; lu par résumé] C'est donc la source la plus proche du brut qu'un tel téléphone promet.

Le journal de l'app dit quelle source a servi : `microphone source: UNPROCESSED` ou `VOICE_RECOGNITION`. L'émulateur déclare `UNPROCESSED` [établi, vu au journal le 30 novembre] : le repli n'a donc pas encore tourné.

**Ce que « brut » veut dire sur Android.** Un téléphone qui déclare `UNPROCESSED` promet, par le CDD (section 5.11), un son sans traitement : ni réduction de bruit, ni réglage automatique du volume, ni annulation d'écho, ni filtre ; seul un gain fixe est permis, avec une réponse en fréquence assez plate. [établi pour le principe ; les chiffres exacts lus par résumé, pas mot à mot]

**Ce qui reste entre l'app et le matériel**, même avec `UNPROCESSED` :

1. **Le micro et son préampli.** La forme du micro, son boîtier et le gain analogique sont du matériel : aucun logiciel ne les retire.
2. **Le pilote du fabricant** (la HAL audio). C'est lui qui tient la promesse « non traité ». Android ne la vérifie pas sur ton téléphone ; il fait confiance au fabricant, que les tests de compatibilité de Google contrôlent. [interprétation]
3. **Le choix du micro.** Un téléphone a deux ou trois micros. Le pilote choisit lequel, ou lesquels, donnent le son mono que l'app demande. [interprétation]
4. **La conversion en 16 000 mesures par seconde.** Le micro tourne d'habitude à 48 000. L'app demande 16 000, la forme que lisent les modèles de dictée : Android rééchantillonne. C'est un calcul, pas un effet sur la voix. [interprétation : la fréquence réelle du micro n'est pas lue par l'app]
5. **Le partage du micro.** Depuis Android 10, si une app prioritaire (l'assistant, un appel, une app au premier plan) prend le micro, l'app qui enregistrait continue mais reçoit du silence. [établi, developer.android.com, « Sharing audio input »]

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

**Le jeton d'une prise.** Une prise en cours est un objet Rust (`Recording`) qui tient le fichier ouvert. Kotlin ne peut pas tenir un objet Rust ; il tient un nombre, le **jeton** (`handle`) : l'adresse de l'objet, que `start` rend et que `append`, `path` et `finish` reprennent. `finish` rend l'objet à Rust, qui le libère ; le jeton n'est plus valable après. Ce sont les seules lignes `unsafe` du code Rust, et chacune dit pourquoi elle est sûre.

**Les erreurs.** Si le disque refuse, le cœur rend une erreur Rust (`io::Error`). La colle la lance côté Kotlin comme une `IOException`, que `RecordingService` attrape : il garde tout le son déjà écrit, montre « Le micro n'a pas pu s'ouvrir… » et s'arrête. Une panique Rust (une erreur de programmation) ne traverse jamais le pont : `jni` la rattrape et la change en exception Java.

**La liste.** `list` rend une seule chaîne de texte, une ligne par prise : chemin, début, durée, séparés par des tabulations. `Core.takes` la découpe en objets Kotlin. Un texte traverse le pont plus simplement qu'un tableau d'objets.

## Le cœur, `rust/takes`

```rust
let mut file = OpenOptions::new().write(true).create_new(true).open(&path)?;
file.write_all(&wav::header(0))?;
```

Une prise commence par un fichier neuf et son en-tête, qui dit « longueur zéro ». `create_new` refuse d'ouvrir un fichier qui existe déjà : deux prises commencées dans la même seconde ne s'écrasent jamais. L'ancien code l'aurait écrasée ; c'est la seule différence de comportement, et elle protège ton son.

```rust
pub fn append(&mut self, sound: &[u8]) -> io::Result<()> {
    self.file.write_all(sound)
}
```

Chaque paquet va droit dans le fichier, sans mémoire tampon entre les deux. Si l'app meurt, tout le son reçu jusque-là est sur le téléphone : au pire, le dernier dixième de seconde manque.

```rust
let data_size = file.metadata()?.len().saturating_sub(HEADER_SIZE) & !1;
```

C'est le cœur de la réparation (`wav::close`). La longueur du son est la taille du fichier moins les 44 octets d'en-tête ; `& !1` la ramène à un nombre pair, pour ne garder que des échantillons entiers (un échantillon fait 2 octets). Puis l'en-tête est réécrit avec cette longueur.

`repair` ferme ainsi chaque prise restée ouverte, sauf celle en cours. L'écran l'appelle à chaque retour au premier plan.

Le reste ne change pas depuis la première brique : WAV à 16 000 mesures par seconde, 16 bits, un canal, la forme exacte que lisent les modèles de dictée ; une heure pèse environ 115 Mo ; un WAV ne dépasse pas 4 Go, soit environ 37 heures. Le nom d'une prise est l'instant de son début (`take-2026-11-30T16-21-31.wav`), et le nom suffit à trier et à dater : aucune base de données.

Les tests sont dans `rust/takes/tests/takes.rs` : sept, un par promesse (prise jamais finie réparée avec tout son son, prise en cours laissée telle quelle, prise coupée au milieu d'un échantillon, liste du plus récent au plus ancien, prise finie fermée, pas d'écrasement, nom lu et relu). Ils passent par `cargo test` sur le PC, sans téléphone.

## La coque Kotlin

### `RecordingService.kt`

Il ne change presque pas : service au premier plan de type micro, notification avec « Arrêter », verrou d'éveil, `START_NOT_STICKY`. Seule la boucle change :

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

`MaterialExpressiveTheme` est le thème de la dernière version de Material 3 (« Expressive », stable dans `material3` 1.5.0). On lui donne les couleurs dynamiques du téléphone, claires ou sombres selon son réglage. Aucune couleur n'est choisie par nous.

L'écran est un `Scaffold` (le cadre de page de Material 3, qui laisse la place des barres du système), avec un `Button` sur toute la largeur, une ligne d'état (`Text`), et une liste (`LazyColumn`) de `ListItem`, un par prise. Toucher une prise la joue ; la toucher encore l'arrête.

```kotlin
private var version by mutableIntStateOf(0)
```

Compose redessine ce qui lit une donnée « observable » quand elle change. `version` en est une : elle monte à chaque retour de l'app et à chaque début ou fin de prise, et l'écran relit alors l'état et la liste.

Les textes restent dans `res/values/strings.xml`, un seul catalogue, lus par leur clé (`stringResource`).

## Comment l'APK est construit

`.\gradlew.bat :dictation:assembleDebug` fait tout :

1. La tâche `buildRust` lance `cargo build --release` pour `aarch64-linux-android` et `x86_64-linux-android`. L'éditeur de liens est le `clang` du NDK, donné à cargo par une variable de ce seul processus (`CARGO_TARGET_..._LINKER`). Aucun outil en plus : `cargo-ndk` n'a pas servi.
2. Elle copie chaque `libdictation.so` dans `dictation/build/rustJniLibs/<ABI>/`, d'où Gradle le met dans l'APK.
3. Gradle compile le Kotlin et assemble l'APK.

Le `.so` pèse environ 560 Ko pour les téléphones, 600 Ko pour l'émulateur. Ce chemin ne marche que depuis Windows : la tâche nomme le dossier `windows-x86_64` du NDK.

## Ce qui a été vérifié, et où

- **Sur le PC, par des tests** : les sept tests du cœur passent (`cargo test`). [établi]
- **Sur un téléphone simulé (émulateur Android 17), le 30 novembre au soir** [établi pour chaque ligne] :
  - écran verrouillé, puis veille profonde forcée (Android a répondu « deep idle ») : 30,1 s de son écrites pour 30,05 s écoulées ;
  - arrêt par le bouton « Arrêter » de la notification : la prise est fermée (son en-tête dit sa vraie longueur, 48,9 s) et le service ne tourne plus ;
  - arrêt par le bouton de l'app : la prise est fermée et arrive en tête de liste ;
  - app tuée en pleine prise après 10 s : le fichier garde exactement 10,00 s de son, en-tête à zéro ; à la réouverture, l'en-tête est réparé et les 10,00 s sont toutes là ;
  - toucher une prise la joue (Android montre un lecteur actif pour l'app), la toucher encore l'arrête ;
  - aucune erreur dans le journal ;
  - l'écran en clair et en sombre suit les couleurs du système ;
  - les trois prises faites l'après-midi par l'ancien enregistreur Kotlin sont listées et lues par le cœur Rust : le format n'a pas changé.
- **Refaites et filmées par un script, le 30 novembre à 21 h**, avec la source `UNPROCESSED` : les cinq vérifications passent (verrou et veille profonde, arrêt par la notification, arrêt par l'app, app tuée, réécoute). Pour les refaire : `docs/emulator-checks.md`. [établi]
- **Ce que seul ton téléphone peut montrer** : une vraie prise de trois heures, le vrai micro, la façon dont ton téléphone traite la batterie, les couleurs que ton téléphone donne à l'app. L'émulateur a tourné son coupé (`-no-audio`), sans le micro du PC : il a enregistré du silence. [incertain jusqu'à un essai sur ton téléphone]

La date de chaque prise s'affiche dans la langue du téléphone : en anglais sur l'émulateur, en français sur le tien.

## Les versions choisies

- **Android 14 minimum** (`minSdk = 34`), **cible Android 16** (`targetSdk = 36`), comme avant.
- **Compilé contre Android 37.2** (`compileSdk`). Les bibliothèques Compose actuelles l'exigent. Compiler contre une version ne change pas le comportement de l'app ; seule la cible le fait.
- **Compose** par la BOM 2026.11.01 (une liste de versions qui vont ensemble), soit `material3` 1.5.0, et `activity-compose` 1.13.0. C'est ce que la documentation de Google donne aujourd'hui, et Google y écrit que Compose remplace l'ancien système d'écrans. [établi, developer.android.com, lu le 30 novembre]
- **Kotlin 2.2.10**, celui qu'intègre le plugin Android de Gradle 9.5.3, et le plugin Compose de la même version.
- **Rust 1.99.1** (Scoop), crate `jni` 0.22.4, NDK 30.0.16248370.
