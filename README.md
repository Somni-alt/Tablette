# Tablette d'appels

Cette application Android transforme une Samsung Galaxy Tab A11 4G en tablette d'appels vidéo pour un enfant de 4 ou 5 ans qui ne sait pas encore lire. Elle devient le gestionnaire de l'appareil (Device Owner) et verrouille la tablette en mode kiosque : l'enfant peut seulement appeler ses deux parents, ou leur répondre. L'application officielle Signal, installée depuis signal.org, transporte les appels et reste cachée derrière nos écrans ; les parents utilisent l'application Signal normale sur leur téléphone. Tout est gratuit, en dehors de la carte SIM. Le code actuel est un prototype, qui doit d'abord réussir les tests décrits dans `docs/prototype-tests.md`. La version précédente, fondée sur Linphone, reste dans l'historique git.

## Organisation du dépôt

```
tablette/
├─ README.md
├─ CLAUDE.md                     règles pour le travail assisté par une IA
├─ android/                      projet Gradle, un seul module :app
│  └─ app/src/
│     ├─ main/java/fr/tablette/appels/
│     │  ├─ core/                contrats partagés, numéros de téléphone, assemblage (AppGraph)
│     │  ├─ admin/               gestionnaire de l'appareil, kiosque, verrous caméra et micro, mode inscription Signal
│     │  ├─ kiosk/               activité unique, écran d'accueil permanent, rejet des appels téléphoniques
│     │  ├─ call/                pilotage de Signal, notifications, carnet d'adresses, mises à jour de Signal, sonnerie
│     │  ├─ rules/               heures d'appel, pause, limites
│     │  ├─ storage/             contacts, réglages, historique, journal, codes des parents
│     │  └─ ui/                  écrans de l'enfant, mode administrateur, voix
│     └─ test/java/fr/tablette/appels/   tests unitaires (JUnit 4)
└─ docs/
   ├─ architecture.md            architecture et plan par étapes
   ├─ securite.md                mesures de sécurité et tests T0 à T18
   └─ prototype-tests.md         tests de la semaine du prototype
```

## Compiler l'application

La compilation demande trois choses :

- un JDK 17 ou plus récent ;
- le SDK Android avec la plateforme 36 (Android 16) et les outils de compilation (paquet build-tools, qui fournit aussi `apksigner`) ;
- un accès à Internet lors de la première compilation, pour télécharger Gradle et les dépendances.

Le fichier `android/local.properties` indique où se trouve le SDK (`sdk.dir=...`). Android Studio le crée tout seul ; en ligne de commande, la variable d'environnement `ANDROID_HOME` suffit. Ce fichier reste hors du dépôt.

```sh
cd android
./gradlew :app:assembleDebug
```

L'APK de débogage se trouve ensuite dans `android/app/build/outputs/apk/debug/app-debug.apk`. Les tests unitaires se lancent depuis le même dossier avec `./gradlew :app:testDebugUnitTest`.

La version de publication (`assembleRelease`) n'a pas encore de configuration de signature. La clé de signature restera hors du dépôt, sur un support chiffré, comme le demande la section 3.9 de `docs/securite.md`.

## Installer la tablette pour le développement

Ces étapes installent notre application et Signal par câble, puis déclarent notre application gestionnaire de l'appareil. Plus tard, un QR code de provisionnement remplacera une partie de ces étapes. Lisez d'abord la section « Retirer l'application pendant le développement » : sans précaution, seule une réinitialisation d'usine retire l'application.

### Préparer la tablette

1. Désactivez le code PIN de la carte SIM dans un téléphone, puis insérez la carte dans la tablette éteinte. Le numéro de cette carte deviendra le compte Signal de la tablette.
2. Réinitialisez la tablette aux paramètres d'usine si elle a déjà servi.
3. Dans l'assistant de démarrage, connectez la tablette au Wi-Fi, puis passez toutes les étapes de compte : n'ajoutez ni compte Google ni compte Samsung. Android refuse de déclarer un gestionnaire de l'appareil dès qu'un compte existe.
4. Ne définissez aucun code de verrouillage de l'écran. L'application doit désactiver l'écran de verrouillage, ce qu'Android refuse dès qu'un code existe.
5. Coupez les réglages Samsung listés plus bas, dans la section « Réglages Samsung à couper avant le verrouillage ». Une fois l'application lancée, les Réglages sont masqués.
6. Activez les options de développement : dans Réglages, ouvrez « À propos de la tablette », puis « Informations sur le logiciel », et touchez sept fois « Numéro de version ». Activez ensuite le débogage USB dans le menu « Options de développement ».
7. Branchez la tablette à l'ordinateur, acceptez la clé de débogage sur l'écran de la tablette, puis vérifiez qu'elle apparaît :
   ```sh
   adb devices
   ```

### Installer notre application

Installez l'APK, de préférence en version testOnly (voir plus bas), puis déclarez l'application gestionnaire de l'appareil :

```sh
adb install -t android/app/build/outputs/apk/debug/app-debug.apk
adb shell dpm set-device-owner fr.tablette.appels/.admin.KidDeviceAdminReceiver
```

Ne lancez pas encore l'application : installez d'abord Signal, pour que le premier lancement le prépare tout de suite.

### Installer Signal depuis signal.org

La tablette n'a pas de compte Google : Signal s'installe donc à partir de l'APK officiel, que l'application mettra ensuite à jour toute seule.

1. Sur l'ordinateur, ouvrez signal.org/android/apk, téléchargez l'APK et notez l'empreinte SHA-256 du certificat de signature affichée sur la page.
2. Vérifiez que le certificat de l'APK porte bien cette empreinte :
   ```sh
   apksigner verify --print-certs Signal-Android-website-prod-universal-release-<version>.apk
   ```
   La ligne « Signer #1 certificate SHA-256 digest » donne l'empreinte en minuscules et sans deux-points. Au 2 décembre 2026, la page annonce `29:F3:4E:5F:27:F2:11:B4:24:BC:5B:F9:D6:71:62:C0:EA:FB:A2:DA:35:AF:35:C1:64:16:FC:44:62:76:BA:26`, soit `29f34e5f27f211b424bc5bf9d67162c0eafba2da35af35c16416fc446276ba26`. Seule la page fait foi : si les deux empreintes diffèrent, n'installez pas l'APK.
3. Installez l'APK :
   ```sh
   adb install Signal-Android-website-prod-universal-release-<version>.apk
   ```

Cette première installation fonde toute la confiance : les mises à jour automatiques exigent ensuite le même certificat que celui du Signal installé.

### Donner les autorisations par câble

Le gestionnaire de l'appareil ne peut pas accorder lui-même l'accès aux notifications, ni l'autorisation qui permet à l'application de revenir au premier plan après un appel. Ces commandes les donnent une fois pour toutes :

```sh
# Accès aux notifications : indispensable aux appels entrants
adb shell cmd notification allow_listener fr.tablette.appels/fr.tablette.appels.call.SignalNotificationListener
# Superposition : indispensable au retour à notre écran après chaque appel
adb shell appops set fr.tablette.appels SYSTEM_ALERT_WINDOW allow
# Facultatif : statistiques d'utilisation, pour ramener notre écran si Signal reste devant hors d'un appel
adb shell appops set fr.tablette.appels GET_USAGE_STATS allow
# Signal exempté de l'optimisation de batterie : sans Google, sa connexion doit survivre à la veille
adb shell dumpsys deviceidle whitelist +org.thoughtcrime.securesms
```

Sur la Galaxy Tab, vérifiez aussi que Signal ne figure pas dans la liste des « applications en veille » de la gestion de la batterie, qu'il est dans « Applis jamais en veille », et que sa batterie est réglée sur « Non restreinte » (mode maintenance, Réglages > Applications > Signal > Batterie). Restreint, Signal n'affiche plus d'appel que la tablette sache lire : rien ne sonne sur notre écran. Cette commande doit répondre `allow` :

```sh
adb shell cmd appops get org.thoughtcrime.securesms RUN_ANY_IN_BACKGROUND
```

La carte SIM Free reçoit des appels téléphoniques, puisque Signal en a besoin pour vérifier le numéro. Donnez donc aussi à l'application le rôle de filtrage des appels, pour qu'elle refuse tout appel téléphonique entrant en dehors du mode inscription Signal :

```sh
adb shell cmd role add-role-holder android.app.role.CALL_SCREENING fr.tablette.appels
```

Android ne consulte pas ce filtre pour les numéros du carnet d'adresses, donc pour les parents. L'application refuse leurs appels téléphoniques elle-même, avec la permission « répondre aux appels » que le gestionnaire de l'appareil lui accorde. Si l'écran « État de la tablette » indique que les appels téléphoniques entrants ne sont pas refusés, cette commande la donne :

```sh
adb shell pm grant fr.tablette.appels android.permission.ANSWER_PHONE_CALLS
```

Le gestionnaire de l'appareil accorde normalement à l'application la permission de lancer un appel Signal. Si l'écran « Signal » indique qu'elle manque, cette commande la donne :

```sh
adb shell pm grant fr.tablette.appels android.permission.CALL_PHONE
```

### Lancer l'application

Lancez l'application avec la commande suivante, ou appuyez sur le bouton Accueil :

```sh
adb shell am start -n fr.tablette.appels/.kiosk.MainActivity
```

Au lancement, l'application applique les règles du gestionnaire et se verrouille en mode kiosque. Elle accorde aussi à Signal ses permissions sans dialogue, l'admet dans le mode verrouillé et masque toutes les autres applications.

Sur un émulateur, l'application fonctionne aussi sans être gestionnaire de l'appareil. Elle saute alors les règles du gestionnaire et le note dans le journal Android, sans planter. Les écrans restent testables, mais pas le kiosque ni les verrous de la caméra.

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

Signal reste alors installé et inscrit. Le désinstaller efface son compte sur la tablette : il faudrait ensuite le réinscrire avec la carte SIM et le code PIN Signal, et refaire la vérification des numéros de sécurité avec chaque parent.

Si l'APK installé n'est pas testOnly, la réinitialisation passe par le menu de récupération d'Android (recovery), qui échappe à l'application. Le mode kiosque supprime le menu d'arrêt (le mode administrateur peut le rendre pendant 2 minutes, écran « Éteindre la tablette »), et la commande `adb shell reboot -p` éteint donc la tablette. Sur les tablettes Samsung récentes, ce menu s'ouvre quand on maintient Volume haut et le bouton latéral, tablette éteinte et branchée à un ordinateur ; la combinaison exacte reste à vérifier sur la Tab A11. La réinitialisation efface toute la tablette, compte Signal compris, et il faut ensuite tout réinstaller depuis le début.

En version de débogage, l'application ne coupe ni les données USB ni le débogage, pour qu'ADB reste un chemin de secours. Une version de publication coupe les données USB quand la tablette le permet : ADB disparaît alors, et seul le bouton « Maintenance avec câble USB » du mode administrateur le rallume, le temps d'un dépannage. Le mode maintenance revient seul au kiosque après 10 minutes.

Si le fichier des codes parents (`pins.json`) devient illisible ou disparaît après le premier code, l'application ne repasse jamais en « premier démarrage » : aucun code n'est accepté. La réparation passe par ADB (version de débogage : `adb shell run-as fr.tablette.appels rm files/pins.json files/pins.json.bad files/pins.provisioned`) ou par un nouveau provisionnement. Un fichier d'horaires (`settings.json`) illisible coupe toutes les heures d'appel jusqu'à ce qu'un parent les enregistre de nouveau.

## Premier lancement

### Codes des parents et contacts

1. Ouvrez le mode administrateur : touchez les quatre coins de l'écran dans l'ordre haut gauche, haut droit, bas droit, bas gauche, en moins de six secondes. Rien ne s'affiche à l'écran pour signaler ce geste.
2. Au premier lancement, l'application vous demande de créer le code du parent A, de 6 à 12 chiffres, que vous tapez deux fois. Le second parent ajoutera son propre code dans « Codes parents ».
3. Dans « Contacts », ajoutez chaque parent avec le nom que Signal affichera et que la voix prononcera (par exemple « Papa »), le mot affiché sous sa photo et son numéro de téléphone (par exemple `06 12 34 56 78`). Deux contacts ne peuvent pas porter le même nom.
4. Dans « Signal », touchez « Synchroniser les contacts ». L'application écrit les parents dans le carnet d'adresses de la tablette, où Signal les trouvera.

### Inscrire Signal en mode inscription

Le mode inscription Signal sort la tablette du kiosque pendant 15 minutes au plus. Il autorise les SMS et les appels téléphoniques entrants, dont Signal a besoin pour vérifier le numéro, puis il ouvre Signal. Ne laissez jamais la tablette sans surveillance pendant ce temps. Si les 15 minutes ne suffisent pas, rouvrez simplement le mode.

1. Dans « Signal », touchez « Inscrire ou régler Signal », puis « Ouvrir Signal ».
2. Choisissez l'inscription avec un numéro de téléphone, et non le rattachement à un autre appareil. Saisissez le numéro de la carte SIM, puis le code reçu par SMS ou par appel vocal. Si la tablette ne reçoit rien, glissez la carte SIM dans un téléphone le temps de lire le code.
3. Créez un code PIN Signal long et aléatoire. Notez-le sur papier pour les deux parents, et jamais dans un fichier du dépôt ni dans un message.
4. Donnez au profil le prénom de l'enfant, sans photo.
5. Appliquez les réglages de confidentialité de la liste ci-dessous.
6. Ouvrez une conversation avec chaque parent, qui apparaît comme contact trouvé par Signal, et envoyez-lui un court message. Personne ne peut trouver la tablette par son numéro : ce premier message permet au parent d'accepter la discussion sur son téléphone.
7. Vérifiez en personne le numéro de sécurité de chaque parent : dans la conversation, touchez son nom, puis « Voir le numéro de sécurité », lisez le code QR de son téléphone et marquez-le comme vérifié. Le parent fait de même de son côté.
8. Appuyez sur le bouton Accueil. La tablette revient à notre application, qui referme le mode inscription et se reverrouille.

L'écran « Signal » doit ensuite afficher OK sur toutes ses lignes : Signal installé, âge de la version, accès aux notifications, retour au premier plan, permission d'appel, et une ligne « Ligne vidéo Signal » trouvée pour chaque parent. Une ligne vidéo introuvable signifie que Signal n'a pas trouvé ce numéro : le parent doit avoir Signal avec ce numéro, et garder « Qui peut me trouver par mon numéro » sur « Tout le monde ».

### Réglages de confidentialité de Signal sur la tablette

Signal ne laisse aucune autre application imposer ses réglages. Appliquez-les à la main, dans les paramètres de Signal, pendant le mode inscription. Les noms des menus peuvent varier selon la version de Signal, et la section 3.3 de `docs/securite.md` explique le rôle de chacun.

- [ ] Qui peut voir mon numéro : Personne
- [ ] Qui peut me trouver par mon numéro : Personne
- [ ] Nom d'utilisateur : aucun
- [ ] Stories : désactivées
- [ ] Code PIN Signal et verrouillage de l'inscription : activés
- [ ] Rappels du code PIN : désactivés
- [ ] Notifications des messages : désactivées, avec l'interrupteur de Signal lui-même
- [ ] Notifications des appels : activées
- [ ] Notifications > Afficher : « Nom seulement » (ou « Nom et message »), jamais « Ni nom ni message », sinon la tablette refuse tous les appels
- [ ] Dans les Réglages d'Android, les notifications de Signal et ses canaux d'appel ne sont jamais bloqués
- [ ] Toujours relayer les appels : activé
- [ ] Messages éphémères par défaut : 1 jour
- [ ] Appareils reliés : aucun
- [ ] Sauvegardes des discussions : désactivées
- [ ] Groupes : aucun

## Côté parents

Chaque parent prépare son téléphone, iPhone ou Android, de la façon suivante :

1. Installez Signal depuis l'App Store ou Google Play, et inscrivez-vous avec votre propre numéro. La mère crée son compte elle-même, sur son propre téléphone.
2. Laissez « Qui peut me trouver par mon numéro » sur « Tout le monde » : c'est ainsi que la tablette vous trouve.
3. Activez le code PIN Signal et le verrouillage de l'inscription. Sans eux, quelqu'un qui obtiendrait une copie de votre carte SIM pourrait réinscrire votre numéro et appeler la tablette à votre place.
4. Acceptez la demande de discussion de la tablette, puis vérifiez son numéro de sécurité en personne.
5. Gardez un verrouillage d'écran sur votre téléphone, et activez de préférence le verrouillage de l'écran de Signal.
6. N'ajoutez jamais la tablette à un groupe, et ne lui envoyez pas de messages : personne ne les lit, et la tablette refuse de toute façon les appels de groupe.
7. N'enregistrez jamais un appel, et ne demandez jamais à l'enfant de montrer la maison.

Faites ensuite un appel d'essai dans chaque sens. Sur un iPhone verrouillé, l'appel décroche d'abord dans l'écran d'appel d'iOS, et la vidéo apparaît après le déverrouillage.

## Réglages Samsung à couper avant le verrouillage

L'application ne peut pas couper elle-même certaines fonctions de Samsung, qui permettent de sortir du kiosque ou d'envoyer des photos et des sons. Coupez-les à la main avant de déclarer le gestionnaire de l'appareil, parce que les Réglages sont masqués ensuite. Les noms des menus changent selon la version de One UI, et les chemins entre parenthèses servent seulement de repère.

Il faut couper les fonctions suivantes :

- l'appel d'urgence SOS et les messages SOS (Sécurité et urgence) ;
- les panneaux Edge (Affichage) ;
- la barre des tâches (Affichage) ;
- les options multi-fenêtres de Labs (Fonctions avancées, puis Labs) ;
- le raccourci d'accessibilité des touches de volume (Accessibilité, puis Paramètres avancés).

Après chaque mise à jour du système, vérifiez que ces fonctions sont restées coupées (test T13 de `docs/securite.md`). Le mode maintenance, dans le mode administrateur, rouvre les Réglages le temps de cette vérification.

## Mises à jour de Signal

Une version de Signal cesse de fonctionner au bout de 90 jours au plus. L'application vérifie donc une fois par jour `https://updates.signal.org/android/latest.json`, de préférence quand la tablette est en charge sur le Wi-Fi. Elle télécharge la nouvelle version, contrôle son empreinte SHA-256 et son certificat de signature, refuse tout retour à une version plus ancienne, puis l'installe sans aucun écran. L'écran « Signal » affiche une alerte si la version installée a plus de 60 jours ou si une installation a échoué.

En cas de panne prolongée de ces mises à jour, un parent installe par câble une version vérifiée comme à l'installation, avec `adb install -r`.

## Ce que le prototype ne fait pas encore

Le prototype sert à valider les tests de `docs/prototype-tests.md`. Plusieurs fonctions prévues dans `docs/architecture.md` manquent donc encore :

- les photos des contacts et les annonces vocales enregistrées dans le mode administrateur : un cercle de couleur avec l'initiale remplace la photo, et la synthèse vocale lit les phrases ;
- le provisionnement de la tablette par QR code, puisque l'installation passe par adb ;
- les mises à jour signées de notre application, que le parent qui a l'enfant approuve avec son code ;
- le mode sans échec, qui démarre une version minimale après trois plantages ;
- la séparation en deux applications, l'une pour la gestion de l'appareil et l'autre pour le pilotage de Signal ;
- la variante de l'accord du parent hôte avec un délai de 24 à 72 heures et un bandeau (section 3.10 de `docs/securite.md`), puisque seule la règle des deux codes existe ;
- des heures d'appel différentes selon les jours dans le mode administrateur, qui applique une seule plage à toute la semaine ;
- la police Andika pour les mots affichés ;
- la restriction `DISALLOW_DEBUGGING_FEATURES`, que le prototype laisse de côté pour garder ADB comme chemin de secours ;
- la restriction `DISALLOW_CREATE_WINDOWS`, que demande la section 3.12 de `docs/securite.md` et qu'il reste à tester avec le retour au premier plan après un appel ;
- la reconnaissance des appelants par leur seul numéro, que le test 4 du prototype doit permettre d'activer.

## Pour aller plus loin

Le document `docs/architecture.md` décrit les choix techniques, le fonctionnement avec Signal et ses limites, l'interface de l'enfant, les règles d'appel et le plan par étapes. Le document `docs/securite.md` liste les mesures obligatoires, ce qu'il ne faut jamais faire et les tests T0 à T18. Le document `docs/prototype-tests.md` détaille les tests de la semaine du prototype, avec les commandes adb à lancer et une case de résultat pour chacun.
