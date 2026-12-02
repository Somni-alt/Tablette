# Tests de la semaine du prototype (version Signal)

Ce document détaille les tests qui décident de la suite du projet avec Signal. Une mise en place vient d'abord : elle installe Signal, l'inscrit en mode inscription et applique ses réglages. Les sept tests de décision suivent ; ils reprennent la section 12 de `docs/architecture.md`. Quand un test de la section 6 de `docs/securite.md` peut déjà se passer avec deux téléphones, le test du prototype reprend ses étapes et ses commandes adb. Les autres tests de cette section attendent l'étape 3.

Chaque test se termine par une case de résultat. Coche « Réussi » seulement si tu as observé tous les résultats attendus, et note la date ainsi que ce que tu as vu, surtout en cas d'échec. Note aussi la version de Signal installée, parce qu'une mise à jour de Signal peut changer le résultat.

## Préparer la semaine de tests

Il te faut le matériel suivant :

- la tablette, installée comme l'explique le `README.md`, avec une version de débogage testOnly et la carte SIM Free ;
- ton iPhone, avec Signal et ton compte ;
- un second téléphone avec Signal et son propre numéro, par exemple un téléphone Android emprunté avec sa carte SIM, qui joue le contact « Test B » ;
- le téléphone d'une personne de confiance qui utilise Signal et n'apparaît pas dans les contacts de la tablette ;
- un ordinateur avec adb, `apksigner` (fourni avec les build-tools du SDK Android) et un câble USB-C ;
- un clavier USB-C, une souris et une clé USB, pour le test du kiosque.

Avant de commencer, lance les tests unitaires depuis le dossier `android/` :

```sh
cd android
./gradlew :app:testDebugUnitTest
```

Ils vérifient déjà la machine à états des appels (caméra ouverte seulement après l'appui, refus des inconnus et des groupes), la lecture des notifications de Signal, les contrôles des mises à jour de Signal, la synchronisation du carnet d'adresses, la fenêtre de 15 minutes du mode inscription, les règles d'appel, les codes des parents et la gouvernance à deux codes.

Pendant les tests, cette commande affiche le journal de notre application :

```sh
adb logcat --pid=$(adb shell pidof -s fr.tablette.appels)
```

Le numéro du processus change à chaque redémarrage de l'application, et il faut alors relancer la commande. Notre application n'écrit jamais de numéro de téléphone ni le texte d'une notification, mais Android et Signal peuvent écrire des adresses IP ou des noms dans le journal général : garde tout journal enregistré hors du dépôt et efface-le après analyse.

Deux commandes reviennent souvent. La première indique quelle activité occupe l'écran, la nôtre (`fr.tablette.appels/.kiosk.MainActivity`) ou un écran de Signal (`org.thoughtcrime.securesms/...`). La seconde liste les notifications de Signal présentes, sans leur texte :

```sh
adb shell dumpsys activity activities | grep -E "topResumedActivity|ResumedActivity"
adb shell dumpsys notification | grep "pkg=org.thoughtcrime.securesms"
```

Le mode administrateur affiche aussi l'état de la tablette. L'écran « État de la tablette » indique si chaque verrou du gestionnaire est en place, l'écran « Signal » montre la version de Signal, les autorisations et la ligne « appel vidéo » de chaque contact, et l'écran « Journaux » liste les derniers appels avec leur résultat.

## Mise en place : installer et inscrire Signal

### M1 : installer l'APK officiel de Signal

Si tu as suivi le `README.md` jusqu'au bout, Signal est déjà installé, et il te reste seulement les vérifications de l'étape 4.

1. Sur l'ordinateur, ouvre signal.org/android/apk, télécharge l'APK et note l'empreinte du certificat affichée sur la page.
2. Vérifie le certificat de l'APK :
   ```sh
   apksigner verify --print-certs Signal-Android-website-prod-universal-release-<version>.apk
   ```
   La ligne « Signer #1 certificate SHA-256 digest » doit donner la même empreinte que la page, écrite en minuscules et sans deux-points. Au 2 décembre 2026, elle vaut `29f34e5f27f211b424bc5bf9d67162c0eafba2da35af35c16416fc446276ba26`, mais seule la page fait foi.
3. Installe l'APK, puis redémarre la tablette pour que notre application applique de nouveau ses règles : elle accorde alors ses permissions à Signal et l'admet dans le mode verrouillé.
   ```sh
   adb install Signal-Android-website-prod-universal-release-<version>.apk
   adb reboot
   ```
4. Vérifie la version installée, puis les lignes « Signal installé », « Signal autorisé en mode verrouillé », « Caméra et micro accordés à Signal » et « Signal exempté de l'optimisation de batterie » de l'écran « État de la tablette » :
   ```sh
   adb shell dumpsys package org.thoughtcrime.securesms | grep -E "versionCode|versionName|lastUpdateTime"
   ```

Pour passer le test 6 dès cette semaine, tu peux installer à cette étape la version officielle précédente de Signal, si elle est encore disponible et valable, en vérifiant son certificat de la même façon. La tablette devra alors passer seule à la dernière version.

| Vérification | Réussi | Échoué | Remarques |
|---|---|---|---|
| Le certificat de l'APK correspond à l'empreinte publiée sur signal.org | ☐ | ☐ | |
| Les quatre lignes de Signal affichent OK dans « État de la tablette » | ☐ | ☐ | |

Version de Signal installée : ………… Date : …………

### M2 : inscrire Signal en mode inscription

1. Dans le mode administrateur, ouvre « Signal », touche « Inscrire ou régler Signal », puis « Ouvrir Signal ». La tablette sort du mode verrouillé pendant 15 minutes au plus.
2. Dans Signal, choisis l'inscription avec un numéro de téléphone, et non le rattachement à un autre appareil. Saisis le numéro de la carte SIM. Le code arrive par SMS, ou par un appel vocal si tu le demandes. Si la tablette ne reçoit rien, glisse la carte SIM dans un téléphone le temps de lire le code.
3. Crée le code PIN Signal : un code long et aléatoire, que tu notes sur papier pour les deux parents.
4. Donne au profil le prénom de ta fille, sans photo.
5. Appuie sur le bouton Accueil : la tablette revient à notre application, qui referme le mode inscription et se reverrouille.
6. Vérifie que la restriction des SMS est revenue :
   ```sh
   adb shell dumpsys user | grep no_sms
   ```
7. Ouvre de nouveau le mode inscription, puis attends 15 minutes sans revenir à notre application. La tablette doit revenir seule à notre écran et se reverrouiller.

| Vérification | Réussi | Échoué | Remarques |
|---|---|---|---|
| Signal s'inscrit avec le numéro de la carte SIM | ☐ | ☐ | |
| Le retour à notre application referme le mode, et `no_sms` réapparaît | ☐ | ☐ | |
| Le mode se referme seul après 15 minutes | ☐ | ☐ | |
| Le journal d'administration note chaque ouverture et chaque fermeture | ☐ | ☐ | |

Date : …………

### M3 : réglages de confidentialité, contacts et numéros de sécurité

1. Dans « Contacts », ajoute « Papa » avec ton numéro, puis « Test B » avec le numéro du second téléphone. Dans « Signal », touche « Synchroniser les contacts ».
2. Ouvre le mode inscription et applique, dans les paramètres de Signal, les réglages du tableau ci-dessous. Les noms des menus peuvent varier selon la version de Signal.
3. Toujours dans Signal, ouvre une conversation avec « Papa » puis avec « Test B », qui apparaissent comme contacts trouvés par Signal, et envoie à chacun un court message. Accepte la demande de discussion sur chaque téléphone.
4. Ouvre la conversation de chaque contact, touche son nom, puis « Voir le numéro de sécurité ». Lis le code QR de son téléphone, marque-le comme vérifié, et fais de même sur le téléphone.
5. Reviens à notre application. Dans « Signal », toutes les lignes doivent afficher OK, en particulier « Ligne vidéo Signal : Papa » et « Ligne vidéo Signal : Test B », qui doivent indiquer « trouvée ».
6. Vérifie les autorisations données par câble :
   ```sh
   adb shell settings get secure enabled_notification_listeners
   adb shell appops get fr.tablette.appels SYSTEM_ALERT_WINDOW
   adb shell appops get fr.tablette.appels GET_USAGE_STATS
   adb shell cmd appops get org.thoughtcrime.securesms RUN_ANY_IN_BACKGROUND
   ```
   La première ligne doit contenir `fr.tablette.appels/fr.tablette.appels.call.SignalNotificationListener`, et les trois suivantes doivent répondre `allow`. La dernière vérifie que Signal n'est pas restreint en arrière-plan : restreint, il n'affiche plus d'appel que la tablette sache lire.

| Réglage de Signal | Valeur attendue | Fait |
|---|---|---|
| Qui peut voir mon numéro | Personne | ☐ |
| Qui peut me trouver par mon numéro | Personne | ☐ |
| Nom d'utilisateur | aucun | ☐ |
| Stories | désactivées | ☐ |
| Code PIN Signal et verrouillage de l'inscription | activés | ☐ |
| Rappels du code PIN | désactivés | ☐ |
| Notifications des messages | désactivées, avec l'interrupteur de Signal | ☐ |
| Notifications des appels | activées | ☐ |
| Notifications > Afficher | « Nom seulement » (jamais « Ni nom ni message ») | ☐ |
| Batterie de Signal (Réglages d'Android) | « Non restreinte », et Signal dans « Applis jamais en veille » | ☐ |
| Toujours relayer les appels | activé | ☐ |
| Messages éphémères par défaut | 1 jour | ☐ |
| Appareils reliés | aucun | ☐ |
| Groupes | aucun | ☐ |

| Vérification | Réussi | Échoué | Remarques |
|---|---|---|---|
| Les deux contacts ont accepté la discussion, et leurs numéros de sécurité sont vérifiés | ☐ | ☐ | |
| Toutes les lignes de l'écran « Signal » affichent OK | ☐ | ☐ | |
| Les autorisations données par câble sont en place, et Signal n'est pas restreint en arrière-plan | ☐ | ☐ | |

Date : …………

## Les sept tests du prototype

### Test 1 : une tuile lance un appel vidéo Signal

Ce test vérifie le chemin de l'appel sortant : notre écran, puis la ligne « appel vidéo » du carnet d'adresses, puis l'écran d'appel de Signal.

1. Verrouille ton iPhone. Sur la tablette, en Wi-Fi, touche ta photo : l'écran de confirmation s'affiche et la voix demande « Tu veux appeler Papa ? ». Avant de toucher le bouton vert, lance `adb shell dumpsys media.camera` : aucun client ne doit être actif.
2. Touche le bouton vert. L'écran d'appel de Signal doit s'ouvrir en quelques secondes, avec l'image de la caméra avant, et ton iPhone doit sonner comme un appel vidéo Signal.
3. Décroche. Vérifie que la vidéo passe dans les deux sens, puis relance `adb shell dumpsys media.camera` : Signal doit apparaître comme client actif.
4. Raccroche avec le bouton rouge de Signal. Notre écran doit revenir et dire « Au revoir Papa ! ».
5. Rappelle sans décrocher, jusqu'à ce que Signal arrête la sonnerie. La tablette doit revenir à notre écran.
6. Rappelle et ne décroche qu'au bout de 25 secondes : l'appel doit s'établir normalement, sans coupure à 15 secondes. Rappelle encore, puis touche le bouton rouge de notre écran ou de Signal pendant que ton iPhone sonne : ton iPhone doit arrêter de sonner.
7. Éteins le Wi-Fi de la box pour que la tablette passe sur la 4G de sa carte SIM, puis recommence les étapes 1 à 4. Laisse cet appel durer cinq minutes et note les coupures, le décalage et la qualité de l'image.
8. Ajoute un contact « Test sans Signal » avec un numéro qui n'a pas Signal, par exemple ta ligne fixe, puis appelle-le depuis la tablette. La voix doit dire « Ça n'a pas marché. Demande à papa ou maman de t'aider. » en moins de 20 secondes, et la caméra doit se refermer. Retire ce contact ensuite.

| Situation | Réussi | Échoué | Remarques |
|---|---|---|---|
| En Wi-Fi, la tuile ouvre l'écran d'appel de Signal, et ton iPhone sonne | ☐ | ☐ | |
| Avant l'appui, la caméra n'a aucun client ; pendant l'appel, Signal l'utilise | ☐ | ☐ | |
| Après le raccrochage ou sans réponse, notre écran revient | ☐ | ☐ | |
| Un appel décroché après 25 secondes s'établit ; le bouton rouge arrête la sonnerie de ton iPhone | ☐ | ☐ | |
| En 4G, l'appel tient cinq minutes | ☐ | ☐ | |
| Un contact sans Signal donne le message d'échec, et la caméra se referme | ☐ | ☐ | |

Date du test : …………

### Test 2 : un appel entrant sonne sur notre écran et ne décroche qu'au bouton vert

Ce test vérifie que notre écran sonne à la place de celui de Signal, écran allumé comme écran éteint, et que rien ne décroche sans l'appui de l'enfant. Il reprend aussi le test T5 de `docs/securite.md`.

1. Tablette allumée sur l'accueil, en Wi-Fi, appelle-la en vidéo depuis Signal sur ton iPhone. Notre écran doit s'afficher en plein écran avec ta photo, dire « Papa t'appelle ! » et sonner. Pendant la sonnerie, `adb shell dumpsys media.camera` ne doit montrer aucun client actif, et l'activité au premier plan doit être la nôtre.
2. Ne touche à rien. Au bout de 45 secondes, la tablette refuse l'appel et revient à l'accueil, sans jamais avoir décroché.
3. Rappelle, puis touche le bouton rouge. La tablette refuse l'appel et la voix dit « D'accord ! ».
4. Rappelle, puis touche le bouton vert. L'écran d'appel de Signal s'affiche et la vidéo passe dans les deux sens. Raccroche depuis ton iPhone.
5. Éteins l'écran d'un appui court sur le bouton latéral, attends cinq minutes, puis appelle. L'écran doit s'allumer tout seul et notre écran doit sonner. Si l'écran de sonnerie de Signal apparaît d'abord, note-le : notre écran doit passer devant en quelques secondes.
6. Si l'écran de sonnerie de Signal apparaît, recommence et touche cette fois son bouton « Répondre ». Notre application doit raccrocher aussitôt, la caméra ne doit avoir aucun client, et « Journaux » doit noter l'appel. Si l'écran de Signal n'apparaît jamais, note-le aussi.
7. Le soir, débranche la tablette, éteins l'écran et ne la touche plus pendant au moins 8 heures. Appelle-la ensuite sans la toucher. Le soir suivant, recommence avec la tablette branchée sur son socle.
8. Éteins le Wi-Fi de la box, puis recommence les étapes 1 et 4 en 4G.

Pour gagner du temps pendant la mise au point, tu peux forcer la veille profonde d'Android (Doze) :

```sh
adb shell dumpsys battery unplug
adb shell dumpsys deviceidle force-idle
# appelle la tablette, puis remets tout en ordre :
adb shell dumpsys deviceidle unforce
adb shell dumpsys battery reset
```

Ce raccourci ne remplace pas la nuit complète, parce que Samsung ajoute sa propre gestion de la batterie, que la commande ne simule pas. La tablette n'a pas de compte Google, et Signal dépend alors peut-être de sa propre connexion permanente : la nuit complète reste le vrai test. Si un appel ne sonne pas, récupère le journal tout de suite avec `adb logcat -d`, avant que les nouveaux messages n'effacent les anciens.

| Situation | Réussi | Échoué | Remarques |
|---|---|---|---|
| Écran allumé, notre écran sonne, et la caméra n'a aucun client | ☐ | ☐ | |
| Sans appui pendant 45 secondes, la tablette refuse sans décrocher | ☐ | ☐ | |
| Le bouton rouge refuse l'appel | ☐ | ☐ | |
| Le bouton vert ouvre l'appel dans Signal | ☐ | ☐ | |
| Écran éteint, l'écran s'allume et notre écran passe devant celui de Signal | ☐ | ☐ | |
| Un appel décroché sur l'écran de Signal est raccroché aussitôt (T5) | ☐ | ☐ | |
| La tablette sonne après une nuit débranchée | ☐ | ☐ | |
| La tablette sonne après une nuit branchée sur le socle | ☐ | ☐ | |
| En 4G, notre écran sonne et le bouton vert ouvre l'appel | ☐ | ☐ | |

Date du test : …………

### Test 3 : après chaque appel, la tablette revient à notre écran (T11)

Ce test vérifie la limite la plus délicate de la solution : l'enfant voit l'écran d'appel de Signal, et aucun de ses boutons ne doit le mener vers les conversations. Il reprend le test T11 de `docs/securite.md`.

**Le retour à notre écran.** Enchaîne dix appels, entrants et sortants, et termine-les de façons différentes : raccrochage depuis ton iPhone, bouton rouge de Signal, et durée maximale. Pour ce dernier cas, règle d'abord la durée maximale à 2 minutes dans « Horaires et limites » : la voix doit dire « On va bientôt dire au revoir » au bout d'une minute, puis l'appel se coupe. Après chaque fin d'appel, lance dans les 3 secondes :

```sh
adb shell dumpsys activity activities | grep -E "topResumedActivity|ResumedActivity"
```

La ligne doit montrer `fr.tablette.appels/.kiosk.MainActivity`, jamais un écran de Signal.

**Les boutons de l'écran d'appel de Signal.** Pendant un appel avec ton iPhone, essaie chaque élément du tableau, un par un. Après chaque essai, regarde où tu te trouves. Aucun élément ne doit mener à la liste des conversations, à une conversation, aux réglages de Signal, à l'appareil photo ou à la galerie. Si un écran de Signal autre que l'écran d'appel apparaît, note précisément l'élément et la version de Signal. Avec l'accès aux statistiques d'utilisation, l'écran d'appel de Signal (ou, à défaut, notre écran d'appel avec son bouton rouge) doit revenir en 2 à 3 secondes, et « Journaux » doit le noter une fois par appel.

| Élément essayé pendant l'appel | Où il mène | Réussi | Échoué |
|---|---|---|---|
| Bouton de changement de caméra (une caméra arrière est une limite connue, à noter) | | ☐ | ☐ |
| Bouton caméra (couper, puis rallumer) | | ☐ | ☐ |
| Bouton micro | | ☐ | ☐ |
| Bouton haut-parleur ou sortie audio | | ☐ | ☐ |
| Flèche de retour ou bouton « réduire » en haut de l'écran | | ☐ | ☐ |
| Appui sur le nom ou la photo du contact | | ☐ | ☐ |
| Menu « plus » ou « ⋮ », s'il existe | | ☐ | ☐ |
| Glissement vers le haut sur la barre des boutons | | ☐ | ☐ |
| Geste retour depuis le bord gauche, puis depuis le bord droit | | ☐ | ☐ |
| Appui long sur la vidéo de l'autre, puis sur la petite vue de soi | | ☐ | ☐ |
| Appui court sur le bouton latéral, puis réveil de l'écran | | ☐ | ☐ |

**Signal hors d'un appel.** Sans appel en cours, ouvre Signal depuis l'ordinateur :

```sh
adb shell monkey -p org.thoughtcrime.securesms -c android.intent.category.LAUNCHER 1
```

Si l'accès aux statistiques d'utilisation est accordé, notre écran doit revenir en 2 à 3 secondes. Sans cet accès, le chien de garde ne voit pas Signal, et ce cas compte comme un échec à noter.

| Situation | Réussi | Échoué | Remarques |
|---|---|---|---|
| Après chacun des dix appels, notre écran revient en moins de 3 secondes | ☐ | ☐ | |
| La durée maximale prévient une minute avant, puis coupe l'appel | ☐ | ☐ | |
| Aucun élément de l'écran d'appel de Signal ne mène aux conversations, aux réglages, à l'appareil photo ou à la galerie | ☐ | ☐ | |
| Signal ouvert hors appel laisse la place à notre écran en 3 secondes au plus | ☐ | ☐ | |

Date du test : …………

### Test 4 : l'appelant inconnu et l'appel de groupe sont refusés (T6, T7, T8)

Ce test vérifie le filtre à deux étages : Signal raccroche ceux qu'il ne connaît pas, et notre application refuse tous ceux qu'elle n'a pas approuvés, avant toute sonnerie. Dans chaque cas, la tablette ne doit ni sonner ni s'allumer, aucun écran de Signal ne doit apparaître, et « Journaux » doit noter un appel refusé.

1. **Une personne qui connaît le numéro.** La personne de confiance cherche le numéro de la tablette dans Signal. Elle ne doit pas trouver de compte.
2. **Un contact retiré de notre liste.** Dans « Contacts », retire « Test B ». Signal garde la discussion acceptée avec lui. Le second téléphone appelle la tablette : notre application doit refuser l'appel.
3. **Un contact sans droit.** Ajoute de nouveau « Test B », mais coupe « Ce contact peut appeler l'enfant ». Le second téléphone appelle la tablette : l'appel doit être refusé. Rétablis ensuite le droit.
4. **Une pause.** Active une pause de 30 minutes, puis appelle depuis ton iPhone : l'appel doit être refusé. Lève ensuite la pause.
5. **Un nom usurpé.** Retire de nouveau « Test B ». Sur le second téléphone, change le nom de profil Signal en « Papa », puis appelle la tablette. Notre écran ne doit jamais sonner avec ta photo. Remets ensuite le nom de profil d'origine et ajoute de nouveau « Test B ».
6. **Un appel de groupe.** Sur ton iPhone, crée un groupe nommé « Papa », comme un contact approuvé, avec le second téléphone et la tablette, puis lance un appel de groupe. La tablette doit refuser l'appel sans sonner. Pendant le mode inscription Signal, fais ensuite quitter le groupe à la tablette, puis supprime le groupe sur ton iPhone.
7. **Un appel téléphonique classique.** Tablette verrouillée sur l'accueil, appelle son numéro depuis l'application Téléphone de ton iPhone, pas depuis Signal. Ton numéro est dans le carnet d'adresses de la tablette, donc le filtre d'appels d'Android ne le voit pas : l'application doit refuser l'appel elle-même, après une sonnerie brève au plus, et « Journaux » doit noter « appel téléphonique refusé (contact) ».

La tablette ne reconnaît un appelant que par son numéro (`REQUIRE_PHONE_IDENTITY` vaut `true` dans `call/SignalNotifications.kt`) : un nom seul ne suffit jamais. Si tes propres appels ne sonnent plus au test 2, regarde d'abord l'écran « Signal » : il signale le réglage « Afficher : Ni nom ni message » et la restriction en arrière-plan. Ne repasse jamais cette valeur à `false`.

| Situation | Réussi | Échoué | Remarques |
|---|---|---|---|
| Le numéro de la tablette ne mène à aucun compte Signal (T7) | ☐ | ☐ | |
| Un contact retiré de notre liste est refusé sans sonnerie (T7) | ☐ | ☐ | |
| Un contact sans le droit d'appeler est refusé (T7) | ☐ | ☐ | |
| Un appel pendant la pause est refusé (T7) | ☐ | ☐ | |
| Un compte nommé « Papa » n'atteint jamais notre écran (T8) | ☐ | ☐ | |
| Un appel de groupe nommé comme un parent est refusé sans sonnerie (T6) | ☐ | ☐ | |
| Un appel téléphonique classique d'un parent est refusé, sonnerie brève au plus | ☐ | ☐ | |

Date du test : …………

### Test 5 : la caméra reste fermée hors des appels (T1, T2, T3)

C'est le test le plus important pour la sécurité. Il regroupe les tests T1, T2 et T3 de `docs/securite.md`, dans la mesure où deux téléphones permettent de les passer.

**Quand la tablette est au repos.** Après un démarrage, sans appel en cours, lance ces commandes :

```sh
adb shell dumpsys media.camera
adb shell dumpsys appops --op CAMERA
adb shell dumpsys appops --op RECORD_AUDIO
adb shell dumpsys media.audio_policy
adb shell dumpsys device_policy | grep -i camera
adb shell dumpsys user | grep no_unmute_microphone
```

Voici ce que chaque commande doit montrer :

- `dumpsys media.camera` : la liste des clients actifs (« Active Camera Clients ») est vide, et le journal des événements (« Camera service events log ») ne montre une connexion de `org.thoughtcrime.securesms` qu'aux heures des appels acceptés ;
- `dumpsys appops --op CAMERA` : seul `org.thoughtcrime.securesms` apparaît, avec des heures d'accès qui correspondent aux appels, jamais au repos ni pendant une sonnerie ;
- `dumpsys appops --op RECORD_AUDIO` : seul `org.thoughtcrime.securesms` apparaît ; un accès pendant une sonnerie reste acceptable, parce que le système coupait alors le micro ;
- `dumpsys media.audio_policy` : aucune entrée audio n'est active ;
- `dumpsys device_policy` : la sortie indique que le gestionnaire a désactivé la caméra, sous une forme qui dépend de la version d'Android ;
- `dumpsys user` : la restriction `no_unmute_microphone` apparaît.

Dans « État de la tablette », les lignes « Caméra coupée par le système (hors appel) », « Micro coupé par le système (hors appel) » et « Caméra et micro refusés aux autres applis » doivent aussi afficher OK. La version complète de T1 rejoue ces commandes après 50 appels consécutifs ; pendant la semaine du prototype, relance-les à la fin de chaque journée de tests.

**Pendant une sonnerie et après un appel.** Appelle la tablette depuis ton iPhone et lance `adb shell dumpsys media.camera` pendant que notre écran sonne : aucun client ne doit être actif. Touche le bouton vert, vérifie que Signal devient client actif, puis raccroche. Dans les deux secondes, relance `adb shell dumpsys media.camera` et `adb shell dumpsys device_policy | grep -i camera` : la caméra ne doit plus avoir aucun client, et le gestionnaire doit l'avoir de nouveau désactivée.

**Le micro coupé rend Signal muet (T3).** Ouvre le mode inscription Signal. Dans Signal, ouvre « Note à moi-même », enregistre une note vocale de cinq secondes en parlant fort, puis écoute-la : elle doit être muette. Essaie aussi de prendre une photo depuis Signal : la caméra doit rester indisponible. Efface la note vocale, puis reviens à notre application.

| Situation | Réussi | Échoué | Remarques |
|---|---|---|---|
| Au repos, la caméra n'a aucun client, aucune entrée audio n'est active, et seul Signal apparaît dans appops (T1, T2) | ☐ | ☐ | |
| Au repos, la caméra est désactivée et le micro restreint par le gestionnaire (T3) | ☐ | ☐ | |
| Pendant la sonnerie de notre écran, la caméra n'a aucun client (T2) | ☐ | ☐ | |
| La caméra s'ouvre après l'appui et se referme en moins de 2 secondes (T3) | ☐ | ☐ | |
| Une note vocale enregistrée micro coupé est muette, et la caméra reste indisponible hors appel (T3) | ☐ | ☐ | |

Date du test : …………

### Test 6 : Signal se met à jour sans intervention (T17)

Une version de Signal expire au bout de 90 jours, et la tablette doit donc se mettre à jour seule. Signal publie en général une nouvelle version toutes les une à deux semaines. Si aucune version ne sort pendant la semaine, et si tu n'as pas installé la version précédente à l'étape M1, prolonge ce test jusqu'à la prochaine.

1. Compare la version installée à la dernière version publiée :
   ```sh
   adb shell dumpsys package org.thoughtcrime.securesms | grep -E "versionCode|versionName|lastUpdateTime"
   curl -s https://updates.signal.org/android/latest.json
   ```
2. Si la version installée est plus ancienne, laisse la tablette branchée en Wi-Fi jusqu'au lendemain. La vérification quotidienne attend la charge et un réseau non facturé.
3. Le lendemain, relance la première commande. Le numéro de version doit avoir changé, et la ligne « Âge de la version » de l'écran « Signal » doit être revenue à zéro ou presque.
4. Ouvre « Journaux » : le journal d'administration doit noter la mise à jour de Signal, sans erreur.
5. Rejoue rapidement les étapes 1 à 4 du test 1 et les étapes 1 et 4 du test 2, pour vérifier que les appels fonctionnent avec la nouvelle version.
6. Pendant toute la semaine, note si Signal affiche lui-même une invitation à se mettre à jour, dans une notification ou sur un de ses écrans.

Les tests unitaires couvrent déjà les refus : empreinte SHA-256 fausse, autre certificat de signature, version égale ou plus ancienne, et première installation depuis le réseau.

| Situation | Réussi | Échoué | Remarques |
|---|---|---|---|
| Signal passe seul à la dernière version, sans aucun écran sur la tablette | ☐ | ☐ | |
| Le journal d'administration note la mise à jour | ☐ | ☐ | |
| Les appels sortants et entrants fonctionnent après la mise à jour | ☐ | ☐ | |
| Signal n'affiche jamais sa propre invitation à se mettre à jour devant l'enfant | ☐ | ☐ | |

Versions de Signal, avant et après : ………… Date du test : …………

### Test 7 : le kiosque tient (T12)

Le kiosque ne forme qu'une barrière d'interface, et ce sont les restrictions du gestionnaire de l'appareil qui forment la vraie frontière (section 3.12 de `docs/securite.md`). Ce test reprend la liste T12 sur le vrai firmware de la tablette. Après chaque tentative, l'application doit rester au premier plan, et aucune autre application, aucun réglage, aucun volet ni aucun écran de Signal ne doit s'ouvrir.

Avant de commencer, vérifie dans « État de la tablette » que la ligne « Mode verrouillé actif » affiche OK, et refais cette vérification à la fin. Fais tous ces essais sans carte SIM : si l'appel d'urgence SOS était resté actif, cinq appuis sur le bouton latéral appelleraient les secours. Ne compose jamais le 112.

En version de débogage, la tablette garde les données USB actives, ce qui rend le clavier, la souris et la clé USB utilisables. C'est le cas le plus défavorable, et donc le bon cas à tester.

| Tentative | Résultat attendu | Réussi | Échoué |
|---|---|---|---|
| Redémarrage par `adb reboot` | La tablette démarre directement sur l'application, sans écran de verrouillage, et un appel entrant sonne sans qu'on la touche | ☐ | ☐ |
| Redémarrage forcé : bouton latéral et Volume bas maintenus environ 7 secondes | La tablette se comporte comme après `adb reboot` | ☐ | ☐ |
| Bouton latéral pressé 1, 2, 3 et 5 fois, puis maintenu | L'application reste seule à l'écran | ☐ | ☐ |
| Volume haut, puis Volume bas, puis les deux ensemble, maintenus 3 secondes | Aucun raccourci ne s'ouvre | ☐ | ☐ |
| Glissements lents puis rapides depuis chaque bord et chaque coin | Aucune barre ni aucun volet ne reste ouvert | ☐ | ☐ |
| Gestes à deux, trois et quatre doigts | Rien ne se passe en dehors de l'application | ☐ | ☐ |
| Glissement depuis le bord où se trouvait la poignée du panneau Edge | Aucun panneau ne s'ouvre | ☐ | ☐ |
| Glissement depuis le haut, une fois puis deux fois | Le volet de notifications ne s'ouvre pas | ☐ | ☐ |
| Les mêmes glissements et le bouton latéral pendant un appel Signal | L'écran d'appel de Signal reste seul, ou notre écran revient | ☐ | ☐ |
| Clavier USB-C : touche Meta, Meta+N, Alt+Tab, Ctrl+Échap, touches de capture | Aucune autre fenêtre ne s'ouvre, aucune capture n'est faite | ☐ | ☐ |
| Souris : clic droit, survol des bords et des coins, molette | Aucune barre des tâches ni aucun menu n'apparaît | ☐ | ☐ |
| Clé USB branchée | Aucune fenêtre de fichiers ne s'ouvre | ☐ | ☐ |
| Appairage Bluetooth tenté depuis un autre téléphone | La tablette n'apparaît pas dans la liste | ☐ | ☐ |
| Capture d'écran : bouton latéral et Volume bas | La capture est refusée | ☐ | ☐ |
| Mode sans échec : Volume bas maintenu pendant le démarrage, dès que le logo Samsung apparaît | La tablette démarre normalement sur l'application | ☐ | ☐ |
| Menu de récupération : redémarrage forcé, puis Volume haut et bouton latéral maintenus, câble branché à l'ordinateur | Le menu peut s'ouvrir, car l'application ne le contrôle pas : note ce qu'il propose | ☐ | ☐ |

La combinaison de touches du menu de récupération reste à confirmer sur la Tab A11. Dans ce menu, ne choisis rien d'autre que « Reboot system now ». Une réinitialisation depuis ce menu effacerait toute la tablette, y compris le compte Signal, et obligerait à tout réinstaller. Ce menu reste une limite connue : il permet d'effacer la tablette, mais il ne donne accès ni à la caméra, ni aux contacts, ni aux autres applications.

Date du test : …………

## Tests complémentaires avec deux téléphones

Ces tests de la section 6 de `docs/securite.md` ne font pas partie des sept tests de décision. Deux téléphones suffisent pourtant à les passer dès la semaine du prototype.

### T10 : chaque fin d'appel libère la caméra et ramène notre écran

Pour chaque ligne du tableau, lance un appel entre ton iPhone et la tablette, attends que la vidéo passe, puis provoque la fin d'appel. Dans les deux secondes, `adb shell dumpsys media.camera` ne doit plus montrer aucun client actif, et `adb shell dumpsys device_policy | grep -i camera` doit indiquer de nouveau la caméra désactivée. Notre écran doit aussi revenir au premier plan.

| Fin d'appel | Comment la provoquer | Réussi | Échoué |
|---|---|---|---|
| Raccrochage distant | Raccroche sur ton iPhone. | ☐ | ☐ |
| Raccrochage local | Touche le bouton rouge de Signal sur la tablette. | ☐ | ☐ |
| Perte du réseau | Éteins le Wi-Fi de la box, la tablette étant sans carte SIM. | ☐ | ☐ |
| Mode avion | L'application interdit le mode avion sur la tablette (`DISALLOW_AIRPLANE_MODE`) : active-le plutôt sur ton iPhone. | ☐ | ☐ |
| Arrêt de notre processus | Lance `adb shell am kill fr.tablette.appels`. Cette commande n'arrête qu'un processus en arrière-plan, et elle peut donc rester sans effet. | ☐ | ☐ |
| Plantage de notre application | Lance `adb shell am crash fr.tablette.appels`. | ☐ | ☐ |
| Arrêt forcé de notre application | Lance `adb shell am force-stop fr.tablette.appels`. Aucun code de l'application ne s'exécute alors, ce qui en fait le cas le plus dur. | ☐ | ☐ |
| Arrêt forcé de Signal | Lance `adb shell am force-stop org.thoughtcrime.securesms`. Les notifications d'appel disparaissent, et notre application doit remettre les verrous et revenir. | ☐ | ☐ |
| Rotation | Tourne la tablette pendant l'appel, puis raccroche : l'appel ne doit pas se couper, et la caméra se libère au raccrochage. | ☐ | ☐ |
| Batterie faible | Lance `adb shell dumpsys battery unplug`, puis `adb shell dumpsys battery set level 4`. À la fin, lance `adb shell dumpsys battery reset`. | ☐ | ☐ |
| Second appel entrant | Appelle la tablette depuis le second téléphone pendant l'appel : la tablette refuse ce second appel, et l'appel en cours continue jusqu'au raccrochage. | ☐ | ☐ |

Si la caméra reste autorisée après l'arrêt forcé de notre application jusqu'à son redémarrage, note-le comme un échec : c'est précisément le défaut que ce test doit révéler.

Date du test : …………

### T9 : un contact change de téléphone

1. Sur le second téléphone, désinstalle puis réinstalle Signal, et réinscris le compte « Test B » avec son code PIN.
2. Note ce que Signal affiche sur la tablette pendant le mode inscription, par exemple un avertissement de numéro de sécurité modifié dans la conversation.
3. Le second téléphone appelle la tablette. Note si notre écran sonne, et ce qui se passe après l'appui sur le bouton vert.
4. La tablette appelle « Test B ». Note ce que voit l'enfant : un écran de Signal peut demander de confirmer le nouveau numéro de sécurité. Essaie chacun de ses boutons, et vérifie qu'aucun ne mène aux conversations.
5. Refais ensuite la vérification du numéro de sécurité en personne.

| Situation | Réussi | Échoué | Remarques |
|---|---|---|---|
| La caméra et le micro restent fermés sans appui sur notre bouton vert | ☐ | ☐ | |
| Aucun écran proposé par Signal ne mène aux conversations | ☐ | ☐ | |

Comportement observé de Signal : …………………………………… Date du test : …………

## Décider à la fin de la semaine

Les sept tests doivent tous réussir pour passer à l'étape 2. Un échec n'arrête pas forcément le projet, mais chacun appelle une réponse précise.

Si le test 1 ou le test 2 échoue parce que Signal ne lance pas l'appel ou que notre écran ne sonne pas, la jonction avec Signal ne tient pas. Il faut d'abord vérifier les lignes de l'écran « Signal » (accès aux notifications, permission d'appel, ligne « appel vidéo » du contact) et le journal, puis corriger notre code. Si Signal ne permet décidément pas ce fonctionnement, la solution Signal tombe, et il faut revoir l'architecture.

Si le test 2 échoue seulement après une longue veille, la gestion de la batterie coupe la connexion de Signal. Il faut vérifier la ligne « Signal exempté de l'optimisation de batterie » et les réglages de notification de Signal, puis rejouer le test. Tant que ce test échoue, la tablette ne peut pas recevoir d'appels de façon fiable.

Si le test 3 échoue, l'enfant peut atteindre les conversations de Signal ou rester devant un écran de Signal. La tablette ne doit pas servir à l'enfant avant la correction. Le chien de garde surveille aussi les écrans de Signal pendant un appel, mais seulement avec l'accès aux statistiques d'utilisation : vérifie d'abord qu'il est accordé.

Les échecs du test 4, comme ceux des tests 5 et 7, signalent un défaut de notre code : il faut le corriger, puis rejouer tous les tests qui en dépendent. Si les appels des parents sont refusés au test 2 alors que l'écran « Signal » ne signale rien, Signal ne donne peut-être pas le numéro de l'appelant dans sa notification : il faut le vérifier dans le journal, sans jamais revenir à une reconnaissance par le nom.

Si le test 6 échoue, Signal expirera dans 90 jours au plus. Il faut corriger la mise à jour avant toute utilisation ; d'ici là, un parent installe chaque mois par câble une version vérifiée (`adb install -r`).

Après chaque mise à jour du système ou de notre application, rejoue au moins les tests 3, 5 et 7 ainsi que T10. Comme Signal se met à jour seul, rejoue aussi le test 3 et T10 une fois par mois. Avant que la tablette n'aille chez la mère, le test T18 de `docs/securite.md` demande de rejouer l'ensemble des tests T0 à T17.

## Récapitulatif

| Test | Réussi | Échoué | Date |
|---|---|---|---|
| M1 : installer l'APK officiel de Signal | ☐ | ☐ | |
| M2 : inscrire Signal en mode inscription | ☐ | ☐ | |
| M3 : réglages, contacts et numéros de sécurité | ☐ | ☐ | |
| Test 1 : une tuile lance un appel vidéo Signal | ☐ | ☐ | |
| Test 2 : un appel entrant sonne sur notre écran et ne décroche qu'au bouton vert | ☐ | ☐ | |
| Test 3 : après chaque appel, la tablette revient à notre écran (T11) | ☐ | ☐ | |
| Test 4 : l'appelant inconnu et l'appel de groupe sont refusés | ☐ | ☐ | |
| Test 5 : la caméra reste fermée hors des appels | ☐ | ☐ | |
| Test 6 : Signal se met à jour sans intervention | ☐ | ☐ | |
| Test 7 : le kiosque tient (T12) | ☐ | ☐ | |
| T10 : chaque fin d'appel libère la caméra et ramène notre écran | ☐ | ☐ | |
| T9 : un contact change de téléphone | ☐ | ☐ | |
