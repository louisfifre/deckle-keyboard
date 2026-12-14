# Monter l'atelier Android sur une machine Windows

Ces étapes ont été faites sur le PC le 30 novembre 2026. Elles se refont telles quelles sur `win-serv`. À la fin, une app se construit en ligne de commande, sans ouvrir Android Studio : un agent peut donc la construire.

**Trois mots.** Le **SDK Android** est la boîte à outils de Google pour fabriquer une app : la plateforme (ce qu'Android offre au code), les outils de construction, `adb` (qui parle au téléphone). **Gradle** est l'outil qui construit l'app ; le **wrapper** (`gradlew.bat`) est un petit script du dépôt qui télécharge la bonne version de Gradle tout seul. Un **APK** est le fichier d'une app, qu'on installe sur le téléphone.

Toutes les commandes se tapent dans PowerShell. Ces quatre lignes nomment les dossiers ; elles se tapent en premier dans chaque nouvelle fenêtre :

```
$env:JAVA_HOME = "$(scoop prefix android-studio)\jbr"
$tools = Split-Path $env:SCOOP          # le dossier qui contient Scoop
$sdk = "$tools\android\sdk"
$env:ANDROID_AVD_HOME = "$tools\android\avd"
```

## 1. Android Studio, par Scoop

```
scoop install extras/android-studio
```

Android Studio apporte son propre JDK (le Java qui fait tourner Gradle), dans son sous-dossier `jbr`. Aucun autre JDK n'est nécessaire.

## 2. Le SDK, à côté de Scoop

Le SDK va dans `android\sdk`, à côté du dossier de Scoop. Pourquoi pas dans le dossier par défaut d'Android Studio (`%LOCALAPPDATA%\Android\Sdk`, sur C:) : le SDK et l'émulateur pèsent plus de 12 Go, et C: était plein à 97 %.

1. Télécharger les outils en ligne de commande de Google : la dernière archive `commandlinetools-win-*_latest.zip`, sur la page de téléchargement d'Android Studio, section « Command line tools only ».
2. La décompresser, puis placer son dossier `cmdline-tools` en `$sdk\cmdline-tools\latest`.
3. Installer `adb`, les plateformes et le NDK. PowerShell transmet mal le point-virgule des noms de paquets à `sdkmanager.bat` : on passe donc les noms par un fichier, un par ligne.

```
@('platform-tools', 'platforms;android-36', 'platforms;android-37.2', 'ndk;30.0.16248370') | Set-Content "$env:TEMP\sdk-packages.txt"
& "$sdk\cmdline-tools\latest\bin\sdkmanager.bat" "--package_file=$env:TEMP\sdk-packages.txt"
```

Le **NDK** (Native Development Kit) est la part du SDK qui sert au code natif : ici, son `clang` sert d'éditeur de liens pour le cœur Rust. La plateforme 37.2 sert à compiler, parce que les bibliothèques Compose actuelles l'exigent ; l'app vise toujours Android 16 (36). Les outils de construction (`build-tools`) se téléchargent seuls à la première construction. La licence du SDK est acceptée par ce téléchargement.

## 2 bis. Rust pour Android

Rust est installé par Scoop (`scoop install rust-gnu`), sans `rustup`. Il lui manque la bibliothèque standard de Rust compilée pour les deux processeurs Android : `aarch64` (les téléphones) et `x86_64` (l'émulateur). C'est le composant que `rustup target add` poserait ; on le pose à la main, à la version exacte de `rustc` :

```
$v = (rustc --version).Split(' ')[1]
$sysroot = rustc --print sysroot
foreach ($t in 'aarch64-linux-android', 'x86_64-linux-android') {
  $f = "$env:TEMP\rust-std-$v-$t.tar.xz"
  curl.exe -sSfL -o $f "https://static.rust-lang.org/dist/rust-std-$v-$t.tar.xz"
  # comparer (Get-FileHash $f).Hash avec le fichier .sha256 publié à la même adresse
  tar -xJf $f -C $env:TEMP
  Copy-Item -Recurse "$env:TEMP\rust-std-$v-$t\rust-std-$t\lib\rustlib\$t" "$sysroot\lib\rustlib\"
}
```

Piège : une mise à jour de Rust par Scoop crée un nouveau dossier de version, sans ces deux cibles. Il faut alors refaire ce pas.

## 3. Construire

Dans le dépôt, créer le fichier `local.properties`. Il n'est pas versionné, car il dépend de la machine :

```
"sdk.dir=$($sdk -replace '\\','/')" | Set-Content local.properties
```

Puis :

```
cd rust; cargo test; cd ..
.\gradlew.bat :dictation:assembleDebug
```

`cargo test` vérifie le cœur Rust sur le PC. Gradle construit ensuite ce cœur pour les deux processeurs Android (tâche `buildRust`), puis l'APK.

Cet APK ne contient que du logiciel libre, et transcrit sur le processeur. Pour la puce d'IA d'un téléphone Qualcomm, ajoute `-Pchip=true` à la commande : Gradle prend alors les bibliothèques de Qualcomm, qui sont fermées. `docs/chip-encoder-explained.md` dit pourquoi elles ne viennent que sur demande.

La première fois, le wrapper télécharge Gradle 9.9.3 dans `%USERPROFILE%\.gradle`. L'APK sort dans `dictation\build\outputs\apk\debug\dictation-debug.apk`.

Piège rencontré : un démon Gradle (le processus que Gradle garde en mémoire entre deux constructions) garde les anciens chemins. Après un déplacement du SDK, `.\gradlew.bat --stop` le relance proprement.

## 4. L'émulateur (facultatif)

L'émulateur est un téléphone Android simulé sur le PC. Il sert à essayer l'app sans le téléphone. Il demande que la virtualisation de Windows (WHPX) marche : `& "$sdk\emulator\emulator.exe" -accel-check` le dit.

```
& "$sdk\cmdline-tools\latest\bin\sdkmanager.bat" emulator 'system-images;android-37.0;google_apis;x86_64'
& "$sdk\cmdline-tools\latest\bin\avdmanager.bat" create avd -n phone37 -k 'system-images;android-37.0;google_apis;x86_64' -d pixel_6a
& "$sdk\emulator\emulator.exe" -avd phone37 -no-audio
```

`-no-audio` coupe le son du PC : sans lui, l'émulateur peut écouter le micro du PC, donc la pièce.

## 5. Ouvrir le projet dans Android Studio

Au premier lancement, Android Studio propose d'installer un SDK. Choisir « Custom » et lui donner le dossier `$sdk` : il reprend celui-ci au lieu d'en télécharger un second sur C:.
