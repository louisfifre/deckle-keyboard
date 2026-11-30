# La première brique : un enregistreur qui ne perd rien

Le 30 novembre, tu as perdu une dictée de cinq minutes : la limite d'un outil et le verrouillage du téléphone se sont rencontrés. Cette brique répond à ça, et à rien d'autre. Tu commences une prise, tu verrouilles le téléphone, tu parles aussi longtemps que tu veux. Le son est écrit sur le téléphone au fil de ta parole. Tu retrouves tes prises dans une liste et tu les réécoutes.

Pas encore de transcription, pas encore de lecture à voix haute, aucun travail de design : les composants standard d'Android.

## Ce qui a été vérifié, et où

- **Sur le PC, par des tests** : une prise jamais fermée est réparée avec tout son son ; une prise coupée au milieu d'un échantillon garde tous les échantillons entiers ; la prise en cours n'est pas touchée ; la liste montre la plus récente en premier. [établi : 4 tests verts]
- **Sur un téléphone simulé (émulateur Android 17)** : écran verrouillé, puis veille profonde forcée, l'enregistrement continue (30 s de son pour 30 s écoulées) ; l'app tuée en pleine prise garde tout le son, et l'en-tête est réparé à la réouverture ; l'arrêt marche par le bouton et par la notification ; une prise se réécoute. [établi]
- **Ce que seul ton téléphone peut montrer** : une vraie prise de trois heures, le vrai micro, la façon dont ton téléphone traite la batterie (surtout le OnePlus), le son réel. L'émulateur a enregistré du silence : je ne lui ai pas donné le micro du PC, pour ne pas enregistrer la pièce. [incertain jusqu'à ton essai]

## Les quatre fichiers, et pourquoi

Le code est dans `dictation/src/main/java/local/apps/dictation/`. Il n'utilise aucune bibliothèque en plus d'Android : ni AndroidX, ni Compose.

**Pourquoi aucune bibliothèque.** Les bibliothèques AndroidX servent surtout à faire marcher le même code sur de vieilles versions d'Android. L'app demande Android 14 au minimum, que tes deux téléphones ont : ce qu'il lui faut est déjà dans Android. Moins de code à lire, rien à mettre à jour.

### `RecordingService.kt` : enregistrer écran verrouillé

Un **service au premier plan** est un travail qu'Android garde en vie quand l'app n'est plus à l'écran, à condition qu'il montre une notification. Le service est déclaré de type « micro » dans `AndroidManifest.xml` :

```xml
android:foregroundServiceType="microphone"
```

Cette ligne dit à Android : ce service écoute le micro, laisse-le faire écran éteint. La règle d'Android : il doit démarrer pendant que l'app est à l'écran. C'est le cas : il démarre quand tu touches « Commencer ».

```kotlin
startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
```

Cette ligne passe le service au premier plan et affiche la notification « Enregistre », avec son bouton « Arrêter ».

```kotlin
.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$TAG:recording")
```

Un **wake lock** (verrou d'éveil) empêche le processeur de s'endormir quand l'écran s'éteint. Sans lui, certains téléphones endorment le processeur et des morceaux de son manquent. Il est rendu à l'arrêt de la prise. C'est la seule précaution posée sans l'avoir vu échouer : sur l'émulateur, je n'ai pas pu tester sans. Je l'ai gardée parce que ton besoin entier tient dans « écran verrouillé ». [interprétation]

```kotlin
return START_NOT_STICKY
```

Si Android tue le service, il ne le relance pas. Il ne pourrait pas, de toute façon : le micro ne s'ouvre que si l'app est à l'écran. La prise reste sur le téléphone jusqu'à l'instant de l'arrêt.

### La boucle d'écriture : ne rien perdre

```kotlin
val n = recorder.read(buffer, 0, buffer.size)
out.write(buffer, 0, n)
```

`AudioRecord` donne le son du micro par paquets d'un dixième de seconde. Chaque paquet est écrit tout de suite dans le fichier, sans attendre la fin. Si l'app meurt, tout le son lu jusque-là est déjà sur le téléphone : au pire, le dernier dixième de seconde manque.

```kotlin
MediaRecorder.AudioSource.VOICE_RECOGNITION
```

Android propose plusieurs réglages de micro. Celui-ci est fait pour la reconnaissance de la parole : il évite les traitements qui aident un appel téléphonique mais gênent un modèle. C'est l'usage de ces prises.

### `Wav.kt` : le format du son

Le son est écrit en **WAV** : le son brut, sans compression, 16 000 mesures par seconde, sur un seul canal. C'est la forme exacte que lisent les modèles de dictée comme Parakeet. La brique de transcription lira donc ces mêmes fichiers, sans conversion.

Pourquoi pas un format compressé (M4A, comme la plupart des enregistreurs) : un fichier M4A écrit son sommaire à la fin. Si l'app meurt avant la fin, le fichier entier est illisible. C'est exactement la perte que tu ne veux plus.

Le prix : une heure pèse environ 115 Mo. [établi : 32 000 octets par seconde]

Le seul piège du WAV : son en-tête (les 44 premiers octets) dit la longueur du son, et on ne la connaît qu'à la fin. `Wav.close` l'écrit à l'arrêt. Si l'app a été tuée avant, l'en-tête dit « longueur zéro » :

```kotlin
fun close(file: File)
```

…réécrit la vraie longueur, d'après la taille du fichier. C'est fait à l'ouverture de l'app, pour chaque prise restée ouverte.

Limite du format : un fichier WAV ne dépasse pas 4 Go, soit environ 37 heures. [établi : la longueur tient sur 32 bits]

### `Takes.kt` : les prises

Une prise est un fichier nommé par l'instant où elle commence, par exemple `take-2026-11-30T16-21-31.wav`. Le nom suffit à trier les prises et à afficher leur date : aucune base de données. Les fichiers sont dans le dossier privé de l'app.

### `MainActivity.kt` : l'écran

Un bouton « Commencer / Arrêter », une ligne d'état, la liste des prises (date et durée). Toucher une prise la joue ; la toucher encore l'arrête. La prise en cours ne se joue pas : son en-tête n'a pas encore sa longueur.

Les textes de l'écran sont dans `res/values/strings.xml`, un seul catalogue, et le code les appelle par leur clé.

## Les versions choisies

- **Android 14 minimum** (`minSdk = 34`) : tes deux téléphones l'ont ou plus récent.
- **Cible Android 16** (`targetSdk = 36`). Android 17 existe ; l'app y tourne (essayée sur l'émulateur Android 17). Passer la cible à 17 est un changement d'une ligne, plus tard.
- **Kotlin**, intégré au plugin Android de Gradle 9.5.3.
