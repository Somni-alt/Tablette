# Tablette d'appels

Cette application Android transforme une Samsung Galaxy Tab A11 4G en tablette d'appels vidéo pour un enfant de 4 ou 5 ans qui ne sait pas encore lire. Elle devient le gestionnaire de l'appareil (Device Owner) et verrouille la tablette en mode kiosque : l'enfant peut seulement appeler les proches que ses parents ont approuvés, ou leur répondre. Les appels passent par linphone-sdk, en SIP sur TLS vers le service gratuit sip.linphone.org, et ZRTP chiffre le son et l'image de bout en bout. Les proches utilisent l'application Linphone officielle sur leur téléphone. Le code actuel est un prototype, qui doit d'abord réussir les tests décrits dans `docs/prototype-tests.md`.

## Organisation du dépôt

```
tablette/
├─ README.md
├─ CLAUDE.md                     règles pour le travail assisté par une IA
├─ android/                      projet Gradle, un seul module :app
│  └─ app/src/
│     ├─ main/java/fr/tablette/appels/
│     │  ├─ core/                contrats partagés, adresses SIP, assemblage (AppGraph)
│     │  ├─ admin/               gestionnaire de l'appareil, kiosque, verrous caméra et micro
│     │  ├─ kiosk/               activité unique, écran d'accueil permanent
│     │  ├─ call/                linphone-sdk, réglages imposés, porte ZRTP, sonnerie
│     │  ├─ rules/               heures d'appel, pause, limites
│     │  ├─ storage/             contacts, réglages, historique, journal, codes des parents
│     │  └─ ui/                  écrans de l'enfant, mode administrateur, voix
│     └─ test/java/fr/tablette/appels/   tests unitaires (JUnit 4)
├─ docs/
│  ├─ architecture.md            architecture et plan par étapes
│  ├─ securite.md                mesures de sécurité et tests T0 à T18
│  ├─ prototype-tests.md         tests de la semaine du prototype
│  └─ dev/linphone-5.5.45-api.txt   méthodes disponibles dans linphone-sdk 5.5.45
└─ provisioning/
   └─ linphone-contact.xml       modèle de configuration des téléphones des proches
```

## Compiler l'application

La compilation demande trois choses :

- un JDK 17 ou plus récent ;
- le SDK Android avec la plateforme 36 (Android 16) et les outils de compilation (paquet build-tools) ;
- un accès à Internet lors de la première compilation, pour télécharger Gradle et les dépendances, dont linphone-sdk depuis download.linphone.org.

Le fichier `android/local.properties` indique où se trouve le SDK (`sdk.dir=...`). Android Studio le crée tout seul ; en ligne de commande, la variable d'environnement `ANDROID_HOME` suffit. Ce fichier reste hors du dépôt.

```sh
cd android
./gradlew :app:assembleDebug
```

L'APK de débogage se trouve ensuite dans `android/app/build/outputs/apk/debug/app-debug.apk`. Les tests unitaires se lancent depuis le même dossier avec `./gradlew :app:testDebugUnitTest`.

La version de publication (`assembleRelease`) n'a pas encore de configuration de signature. La clé de signature restera hors du dépôt, sur un support chiffré, comme le demande la section 3.9 de `docs/securite.md`.

## Installer l'application sur la tablette pour le développement

Ces étapes installent l'application par câble et la déclarent gestionnaire de l'appareil. Plus tard, un QR code de provisionnement les remplacera. Lisez d'abord la section suivante, qui explique comment retirer l'application : sans précaution, seule une réinitialisation d'usine la retire.

1. Réinitialisez la tablette aux paramètres d'usine si elle a déjà servi.
2. Dans l'assistant de démarrage, connectez la tablette au Wi-Fi, puis passez toutes les étapes de compte : n'ajoutez ni compte Google ni compte Samsung. Android refuse de déclarer un gestionnaire de l'appareil dès qu'un compte existe.
3. Ne définissez aucun code de verrouillage de l'écran. L'application doit désactiver l'écran de verrouillage, ce qu'Android refuse dès qu'un code existe.
4. Coupez les réglages Samsung listés plus bas, dans la section « Réglages Samsung à couper avant le verrouillage ». Une fois l'application lancée, les Réglages sont masqués.
5. Activez les options de développement : dans Réglages, ouvrez « À propos de la tablette », puis « Informations sur le logiciel », et touchez sept fois « Numéro de version ». Activez ensuite le débogage USB dans le menu « Options de développement ».
6. Branchez la tablette à l'ordinateur, acceptez la clé de débogage sur l'écran de la tablette, puis vérifiez qu'elle apparaît :
   ```sh
   adb devices
   ```
7. Installez l'APK, puis déclarez l'application gestionnaire de l'appareil :
   ```sh
   adb install android/app/build/outputs/apk/debug/app-debug.apk
   adb shell dpm set-device-owner fr.tablette.appels/.admin.KidDeviceAdminReceiver
   ```
   Sur une tablette avec carte SIM, donnez aussi à l'application le rôle de filtrage des appels : elle refuse alors tout appel téléphonique entrant (l'écran « État de la tablette » du mode administrateur le vérifie, et propose aussi de le demander) :
   ```sh
   adb shell cmd role add-role-holder android.app.role.CALL_SCREENING fr.tablette.appels
   ```
8. Lancez l'application avec la commande suivante, ou appuyez sur le bouton Accueil :
   ```sh
   adb shell am start -n fr.tablette.appels/.kiosk.MainActivity
   ```
   Au lancement, l'application applique les règles du gestionnaire et se verrouille en mode kiosque.

Sur un émulateur, l'application fonctionne aussi sans être gestionnaire de l'appareil. Elle saute alors les règles du gestionnaire et le note dans le journal Android, sans planter. Les écrans et les appels restent testables, mais pas le kiosque.

### Retirer l'application pendant le développement

> **Attention.** La commande `adb shell dpm remove-active-admin` ne retire le gestionnaire de l'appareil que si l'APK installé est marqué « testOnly ». Dans le cas contraire, seule une réinitialisation d'usine retire l'application, qui interdit justement la réinitialisation depuis les Réglages.

La commande `./gradlew :app:assembleDebug` ne produit pas un APK testOnly. Android Studio en produit un quand on lance l'application depuis l'IDE. En ligne de commande, le paramètre `-Pandroid.injected.testOnly=true` donne le même résultat, et `adb install` demande alors l'option `-t`. Pendant toute la phase de développement, installez de préférence cette version :

```sh
cd android
./gradlew :app:assembleDebug -Pandroid.injected.testOnly=true
adb install -t app/build/outputs/apk/debug/app-debug.apk
adb shell dpm set-device-owner fr.tablette.appels/.admin.KidDeviceAdminReceiver
```

Ces deux commandes retirent ensuite l'application :

```sh
adb shell dpm remove-active-admin fr.tablette.appels/.admin.KidDeviceAdminReceiver
adb uninstall fr.tablette.appels
```

Si l'APK installé n'est pas testOnly, la réinitialisation passe par le menu de récupération d'Android (recovery), qui échappe à l'application. Le mode kiosque supprime le menu d'arrêt (le mode administrateur peut le rendre pendant 2 minutes, écran « Éteindre la tablette »), et la commande `adb shell reboot -p` éteint donc la tablette. Sur les tablettes Samsung récentes, ce menu s'ouvre quand on maintient Volume haut et le bouton latéral, tablette éteinte et branchée à un ordinateur ; la combinaison exacte reste à vérifier sur la Tab A11. La réinitialisation efface toute la tablette, qu'il faut ensuite réinstaller depuis le début.

En version de débogage, l'application ne coupe ni les données USB ni le débogage, pour qu'ADB reste un chemin de secours. Une version de publication coupe les données USB quand la tablette le permet : ADB disparaît alors, et seul le bouton « Maintenance avec câble USB » du mode administrateur le rallume, le temps d'un dépannage. Le mode maintenance revient seul au kiosque après 10 minutes.

Si le fichier des codes parents (`pins.json`) devient illisible ou disparaît après le premier code, l'application ne repasse jamais en « premier démarrage » : aucun code n'est accepté. La réparation passe par ADB (version de débogage : `adb shell run-as fr.tablette.appels rm files/pins.json files/pins.json.bad files/pins.provisioned`) ou par un nouveau provisionnement. Un fichier d'horaires (`settings.json`) illisible coupe toutes les heures d'appel jusqu'à ce qu'un parent les enregistre de nouveau.

## Premier lancement

Avant le premier lancement, créez le compte sip.linphone.org de la tablette. Il utilise une adresse e-mail dédiée que les deux parents connaîtront, un identifiant aléatoire et un mot de passe aléatoire de plus de 20 caractères.

De son côté, chaque proche installe l'application Linphone officielle et crée lui-même son compte sip.linphone.org. Un parent applique ensuite, en personne, le modèle `provisioning/linphone-contact.xml` sur son téléphone. Les commentaires de ce fichier décrivent les précautions à prendre.

1. Ouvrez le mode administrateur : touchez les quatre coins de l'écran dans l'ordre haut gauche, haut droit, bas droit, bas gauche, en moins de six secondes. Rien ne s'affiche à l'écran pour signaler ce geste.
2. Au premier lancement, l'application vous demande de créer le code du parent A, de 6 à 12 chiffres, que vous tapez deux fois. Le second parent ajoutera son propre code dans « Second code parent ».
3. Dans « Compte SIP », saisissez l'identifiant et le mot de passe du compte de la tablette. Le domaine sip.linphone.org est déjà rempli, et l'écran indique ensuite si la connexion est établie.
4. Dans « Contacts », ajoutez chaque proche avec son adresse SIP complète, par exemple `sip:prenom123@sip.linphone.org`, le prénom que la voix prononcera et le mot affiché sous sa photo. La tablette compare l'adresse complète, donc un identifiant sans domaine ne suffit pas.
5. Dans « Vérifier un contact », vérifiez chaque téléphone en face à face. Le proche se tient à côté de vous avec son téléphone, la tablette l'appelle, et chacun lit à voix haute le code affiché sur son propre écran. Si les deux codes sont identiques, touchez « Codes identiques » sur la tablette ; le proche confirme aussi le code dans Linphone.

Tant qu'un téléphone n'est pas vérifié, la tablette sonne quand il appelle, mais après l'appui de l'enfant, elle raccroche au bout de dix secondes environ, sans jamais ouvrir la caméra ni le micro. Une réinstallation de Linphone ou un nouveau téléphone obligent à refaire la vérification en personne.

## Réglages Samsung à couper avant le verrouillage

L'application ne peut pas couper elle-même certaines fonctions de Samsung, qui permettent de sortir du kiosque ou d'envoyer des photos et des sons. Coupez-les à la main avant de déclarer le gestionnaire de l'appareil, parce que les Réglages sont masqués ensuite. Les noms des menus changent selon la version de One UI, et les chemins entre parenthèses servent seulement de repère.

Il faut couper les fonctions suivantes :

- l'appel d'urgence SOS et les messages SOS (Sécurité et urgence) ;
- les panneaux Edge (Affichage) ;
- la barre des tâches (Affichage) ;
- les options multi-fenêtres de Labs (Fonctions avancées, puis Labs) ;
- le raccourci d'accessibilité des touches de volume (Accessibilité, puis Paramètres avancés).

Après chaque mise à jour du système, vérifiez que ces fonctions sont restées coupées (test T13 de `docs/securite.md`). Le mode maintenance, dans le mode administrateur, rouvre les Réglages le temps de cette vérification.

## Ce que le prototype ne fait pas encore

Le prototype sert à valider les cinq tests de l'étape 1. Plusieurs fonctions prévues dans `docs/architecture.md` manquent donc encore :

- les photos des contacts et les annonces vocales enregistrées dans le mode administrateur : un cercle de couleur avec l'initiale remplace la photo, et la synthèse vocale lit les phrases ;
- le provisionnement de la tablette par QR code, puisque l'installation passe par adb ;
- les mises à jour signées, que le parent qui a l'enfant approuve avec son code ;
- le mode sans échec, qui démarre une version minimale après trois plantages ;
- la séparation en deux applications, l'une pour la gestion de l'appareil et l'autre pour les appels ;
- l'accord du parent hôte pour tout élargissement d'accès (section 3.10 de `docs/securite.md`) ;
- des heures d'appel différentes selon les jours, puisqu'une seule plage s'applique à toute la semaine ;
- la police Andika pour les mots affichés ;
- la restriction `DISALLOW_DEBUGGING_FEATURES`, que le prototype laisse de côté pour garder ADB comme chemin de secours ;
- la restriction `DISALLOW_CREATE_WINDOWS`, que demande la section 3.12 de `docs/securite.md` et qu'il reste à tester.

## Pour aller plus loin

Le document `docs/architecture.md` décrit les choix techniques, l'interface de l'enfant, les règles d'appel et le plan par étapes. Le document `docs/securite.md` liste les mesures obligatoires, ce qu'il ne faut jamais faire et les tests T0 à T18. Le document `docs/prototype-tests.md` détaille les tests de la semaine du prototype, avec les commandes adb à lancer et une case de résultat pour chacun.
