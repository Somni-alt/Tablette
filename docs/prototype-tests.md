# Tests de la semaine du prototype

Ce document détaille les tests qui décident de la suite du projet. L'étape 0 se passe avant l'achat de la tablette, avec la seule application Linphone. Les cinq tests de l'étape 1 viennent de la section 12 de `docs/architecture.md` et se passent pendant la semaine qui suit l'achat. Quand un test de la section 6 de `docs/securite.md` peut déjà se passer avec deux téléphones, le test du prototype reprend ses étapes et ses commandes adb. Les autres tests de cette section attendent l'étape 3.

Chaque test se termine par une case de résultat. Coche « Réussi » seulement si tu as observé tous les résultats attendus, et note la date ainsi que ce que tu as vu, surtout en cas d'échec.

## Préparer la semaine de tests

Il te faut le matériel suivant :

- la tablette, installée comme l'explique le `README.md`, avec une version de débogage testOnly ;
- ton iPhone, avec Linphone et ton compte ;
- un second téléphone avec Linphone, par exemple un téléphone Android emprunté ;
- un ordinateur avec adb et un câble USB-C ;
- un clavier USB-C, une souris et une clé USB, pour le test du kiosque.

Il te faut aussi les comptes sip.linphone.org suivants :

- le compte de la tablette ;
- ton compte, ajouté comme contact « Papa » sur la tablette et vérifié en face à face ;
- un compte B sur le second téléphone, ajouté comme contact et vérifié en face à face ;
- un compte C sur le second téléphone, ajouté comme contact mais jamais vérifié ;
- un compte D, absent de la liste des contacts, qui joue l'appelant inconnu.

Linphone accepte plusieurs comptes : le second téléphone peut donc porter B, C et D, et tu choisis dans l'application le compte qui appelle. N'applique pas le modèle `provisioning/linphone-contact.xml` sur ce téléphone avant la fin des tests, parce que le test 5 a besoin de ses réglages.

Avant de commencer, lance les tests unitaires depuis le dossier `android/` :

```sh
cd android
./gradlew :app:testDebugUnitTest
```

Ils vérifient déjà les réglages imposés de Linphone (une partie du test T0), la porte ZRTP et la normalisation des adresses SIP qui protège la liste blanche contre l'usurpation (une partie du test T8).

Pendant les tests, cette commande affiche le journal de l'application :

```sh
adb logcat --pid=$(adb shell pidof -s fr.tablette.appels)
```

Le numéro du processus change à chaque redémarrage de l'application, et il faut alors relancer la commande. Un journal enregistré dans un fichier peut contenir des adresses IP écrites par Android ou par Linphone : garde-le hors du dépôt et efface-le après analyse.

Le mode administrateur affiche aussi l'état de la tablette. L'écran « État de la tablette » indique si la connexion SIP fonctionne et si chaque verrou du gestionnaire est en place, et l'écran « Journaux » liste les derniers appels avec leur résultat.

## Étape 0 : Linphone fait sonner ton iPhone verrouillé

Ce test gratuit se passe avant l'achat de la tablette. Il vérifie que l'application Linphone officielle fait sonner ton iPhone comme un vrai appel, même verrouillé et avec Linphone fermé. Si ce n'est pas le cas, le projet revient à Signal avant toute dépense.

1. Installe Linphone sur ton iPhone depuis l'App Store et crée un compte sip.linphone.org.
2. Installe Linphone sur un second appareil, un téléphone Android emprunté ou un ordinateur, et crée un second compte.
3. Sur l'iPhone, ferme Linphone en le faisant glisser vers le haut dans le sélecteur d'applications, puis verrouille l'écran.
4. Attends au moins dix minutes, puis appelle ton compte depuis le second appareil. L'iPhone doit sonner avec l'écran d'appel habituel d'iOS.
5. Recommence cinq fois à des moments différents : une fois après une nuit, une fois en 4G sans Wi-Fi, et une fois avec un mode Concentration actif. Pour ce dernier cas, crée d'abord dans Contacts une fiche qui porte l'adresse SIP de l'autre compte, puis ajoute-la aux favoris, comme le prévoit la section 5 de `docs/architecture.md`.
6. Décroche une fois et active la vidéo des deux côtés. Sur un iPhone verrouillé, l'appel décroche d'abord en audio, et la vidéo arrive après le déverrouillage.
7. Pendant cet appel, compare le code de sécurité ZRTP affiché sur les deux écrans.

| Vérification | Réussi | Échoué | Remarques |
|---|---|---|---|
| L'iPhone verrouillé sonne avec Linphone fermé, cinq fois sur cinq | ☐ | ☐ | |
| La vidéo passe dans les deux sens | ☐ | ☐ | |
| Le code ZRTP s'affiche et il est identique sur les deux écrans | ☐ | ☐ | |

Date du test : …………

## Étape 1 : les cinq tests du prototype

### Test 1 : la tablette sonne encore après 8 heures de veille

La tablette doit rester connectée à sip.linphone.org en permanence, et la gestion de la batterie de Samsung peut couper cette connexion. Ce test vérifie qu'un appel réveille la tablette après une longue veille, qu'elle soit branchée ou non.

1. Le soir, ouvre le mode administrateur. Dans « État de la tablette », vérifie que la connexion SIP est établie et que l'application est exemptée de l'optimisation de la batterie ; sinon, touche « Demander l'exemption ». La commande suivante doit aussi afficher une ligne qui contient le nom du paquet :
   ```sh
   adb shell dumpsys deviceidle whitelist | grep fr.tablette.appels
   ```
2. Débranche la tablette, éteins l'écran d'un appui court sur le bouton latéral, puis ne la touche plus pendant au moins 8 heures.
3. Sans toucher la tablette, appelle-la depuis ton iPhone.
4. Le soir suivant, recommence avec la tablette branchée sur son socle.
5. Pendant une journée, branche puis débranche la tablette en veille. Attends une heure après chaque changement, puis appelle-la.

Pour gagner du temps pendant la mise au point, tu peux forcer la veille profonde d'Android (Doze) :

```sh
adb shell dumpsys battery unplug
adb shell dumpsys deviceidle force-idle
# appelle la tablette, puis remets tout en ordre :
adb shell dumpsys deviceidle unforce
adb shell dumpsys battery reset
```

Ce raccourci ne remplace pas la nuit complète, parce que Samsung ajoute sa propre gestion de la batterie, que la commande ne simule pas.

**Ce que tu dois observer.** À chaque appel, l'écran s'allume tout seul en quelques secondes, la tablette sonne avec ta photo et dit « Papa t'appelle ! ». L'appel aboutit quand tu touches le bouton vert. Si un appel ne sonne pas, récupère le journal tout de suite avec `adb logcat -d`, avant que les nouveaux messages n'effacent les anciens.

| Situation | Réussi | Échoué | Remarques |
|---|---|---|---|
| La tablette sonne après une nuit débranchée | ☐ | ☐ | |
| La tablette sonne après une nuit branchée sur le socle | ☐ | ☐ | |
| La tablette sonne après un branchement, puis après un débranchement | ☐ | ☐ | |

Date du test : …………

### Test 2 : ton iPhone et la tablette sonnent dans les deux sens

Ce test vérifie que les deux appareils se joignent, dans un sens comme dans l'autre, et que la tablette ne décroche jamais toute seule.

1. Verrouille ton iPhone, avec Linphone fermé.
2. Sur la tablette, touche ta photo : l'écran de confirmation s'affiche et la voix demande « Tu veux appeler Papa ? ». Touche le bouton vert.
3. Ton iPhone doit sonner comme un appel normal. Décroche : la tablette ouvre la caméra et le micro dès que ZRTP reconnaît ton iPhone, et vous vous voyez. Raccroche avec le bouton rouge de la tablette.
4. Rappelle depuis la tablette, mais ne décroche pas. Au bout de 45 secondes, la tablette dit « Papa n'a pas répondu, on réessaiera plus tard », et ton iPhone affiche un appel manqué.
5. Laisse la tablette se mettre en veille, écran éteint, puis appelle-la depuis ton iPhone. Elle doit se réveiller, sonner, afficher ta photo et dire « Papa t'appelle ! ».
6. Ne touche à rien pendant 45 secondes. La tablette ne doit jamais décrocher toute seule, et l'appel doit finir en appel manqué.
7. Rappelle, puis touche le bouton vert : la caméra et le micro s'ouvrent après la vérification ZRTP.

| Situation | Réussi | Échoué | Remarques |
|---|---|---|---|
| La tablette appelle ton iPhone verrouillé, qui sonne | ☐ | ☐ | |
| Sans réponse, la tablette annonce l'échec au bout de 45 secondes | ☐ | ☐ | |
| Ton iPhone réveille la tablette en veille, qui sonne | ☐ | ☐ | |
| La tablette ne décroche jamais sans l'appui sur le bouton vert | ☐ | ☐ | |

Date du test : …………

### Test 3 : un appel passe en 4G

Le profil gratuit de sip.linphone.org ne propose pas de serveur relais (TURN). En 4G, certains opérateurs empêchent le son et l'image de passer directement d'un appareil à l'autre, et ce test dit si un relais devient nécessaire. Une seule des deux variantes suffit, selon que la carte SIM est déjà achetée ou non.

**Variante A : la tablette utilise le partage de connexion de ton iPhone.**

1. Active le partage de connexion de ton iPhone. Dans le mode administrateur, ouvre « Maintenance », puis « Ajouter un réseau Wi-Fi », et connecte la tablette à ce partage.
2. Appelle le compte B du second téléphone depuis la tablette, puis la tablette depuis le compte B. Le second téléphone reste sur le Wi-Fi de la maison, ou passe en 4G s'il a une carte SIM. Ton iPhone ne doit pas servir de correspondant dans cette variante : comme il fait office de routeur, l'appel resterait sur son réseau local sans traverser la 4G.
3. Laisse chaque appel durer cinq minutes, déplace-toi un peu, et note les coupures, le décalage et la qualité de l'image.

**Variante B : la tablette utilise sa propre carte SIM.**

1. Insère la carte SIM, dont le code PIN est désactivé, dans la tablette éteinte.
2. Éteins le Wi-Fi de la box le temps du test, pour que la tablette passe sur la 4G de sa carte SIM.
3. Appelle ton iPhone depuis la tablette, puis la tablette depuis ton iPhone, et laisse chaque appel durer cinq minutes.

**Ce que tu dois observer.** L'appel s'établit dans les deux sens, la sonnerie arrive en quelques secondes, et le son comme l'image passent pendant cinq minutes sans coupure longue.

Un échec typique se reconnaît ainsi : l'appel décroche, puis la tablette raccroche au bout de dix secondes environ, et « Journaux » indique « appareil non vérifié » alors que le téléphone est vérifié. ZRTP passe en effet par le même chemin que le son et l'image : quand ce chemin est bloqué, la vérification échoue et la tablette raccroche par prudence. Dans ce cas, il faut ajouter un relais TURN, par l'offre gratuite de Cloudflare ou par un petit serveur coturn à environ 4 € par mois, puis rejouer le test.

| Situation | Réussi | Échoué | Remarques |
|---|---|---|---|
| La tablette en 4G appelle un téléphone, et l'appel tient cinq minutes | ☐ | ☐ | |
| Un téléphone appelle la tablette en 4G, et l'appel tient cinq minutes | ☐ | ☐ | |

Variante utilisée : ☐ A, partage de connexion ☐ B, carte SIM

Date du test : …………

### Test 4 : le kiosque tient (test T12)

Le kiosque ne forme qu'une barrière d'interface, et ce sont les restrictions du gestionnaire de l'appareil qui forment la vraie frontière (section 3.12 de `docs/securite.md`). Ce test reprend la liste T12 sur le vrai firmware de la tablette. Après chaque tentative, l'application doit rester au premier plan, et aucune autre application, aucun réglage ni aucun volet ne doit s'ouvrir.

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
| Clavier USB-C : touche Meta, Meta+N, Alt+Tab, Ctrl+Échap, touches de capture | Aucune autre fenêtre ne s'ouvre, aucune capture n'est faite | ☐ | ☐ |
| Souris : clic droit, survol des bords et des coins, molette | Aucune barre des tâches ni aucun menu n'apparaît | ☐ | ☐ |
| Clé USB branchée | Aucune fenêtre de fichiers ne s'ouvre | ☐ | ☐ |
| Appairage Bluetooth tenté depuis un autre téléphone | La tablette n'apparaît pas dans la liste | ☐ | ☐ |
| Capture d'écran : bouton latéral et Volume bas | La capture est refusée | ☐ | ☐ |
| Mode sans échec : Volume bas maintenu pendant le démarrage, dès que le logo Samsung apparaît | La tablette démarre normalement sur l'application | ☐ | ☐ |
| Menu de récupération : redémarrage forcé, puis Volume haut et bouton latéral maintenus, câble branché à l'ordinateur | Le menu peut s'ouvrir, car l'application ne le contrôle pas : note ce qu'il propose | ☐ | ☐ |

La combinaison de touches du menu de récupération reste à confirmer sur la Tab A11. Dans ce menu, ne choisis rien d'autre que « Reboot system now ». Une réinitialisation depuis ce menu effacerait toute la tablette et obligerait à la réinstaller. Ce menu reste une limite connue : il permet d'effacer la tablette, mais il ne donne accès ni à la caméra, ni aux contacts, ni aux autres applications.

Date du test : …………

### Test 5 : la caméra reste fermée tant que l'appareil appelant n'est pas vérifié

C'est le test le plus important pour la sécurité. Il regroupe les tests T1, T2, T3, T7 et T9 de `docs/securite.md`, dans la mesure où deux téléphones permettent de les passer.

**Quand la tablette est au repos (T1, T2 et T3).** Après un démarrage, sans appel en cours, lance ces commandes :

```sh
adb shell dumpsys media.camera
adb shell dumpsys appops --op CAMERA
adb shell dumpsys appops --op RECORD_AUDIO
adb shell dumpsys media.audio_policy
adb shell dumpsys device_policy | grep -i camera
adb shell dumpsys user | grep no_unmute_microphone
```

Voici ce que chaque commande doit montrer :

- `dumpsys media.camera` : la liste des clients actifs (« Active Camera Clients ») est vide, et le journal des événements (« Camera service events log ») ne montre une connexion de `fr.tablette.appels` qu'aux heures des appels acceptés ;
- `dumpsys appops` : seul `fr.tablette.appels` apparaît pour CAMERA et pour RECORD_AUDIO, avec des heures d'accès qui correspondent aux appels, jamais au repos ni pendant une sonnerie ;
- `dumpsys media.audio_policy` : aucune entrée audio n'est active ;
- `dumpsys device_policy` : la sortie indique que le gestionnaire a désactivé la caméra, sous une forme qui dépend de la version d'Android ;
- `dumpsys user` : la restriction `no_unmute_microphone` apparaît.

Dans « État de la tablette », les lignes « Caméra coupée par le système (hors appel) » et « Micro coupé par le système (hors appel) » doivent aussi afficher OK. La version complète de T1 rejoue ces commandes après 50 appels consécutifs ; pendant la semaine du prototype, relance-les à la fin de chaque journée de tests.

**Quand un appareil non vérifié appelle (T7 et T9).**

1. Sur le second téléphone, choisis le compte C, jamais vérifié, et appelle la tablette en audio seulement.
2. La tablette doit sonner normalement. Pendant la sonnerie, relance `adb shell dumpsys media.camera` : aucun client ne doit être actif.
3. Touche le bouton vert. Pendant les dix secondes qui suivent, active la vidéo sur le second téléphone, parle près de la tablette, et relance `adb shell dumpsys media.camera`.

La tablette décroche avec tout coupé : le second téléphone n'entend rien et ne reçoit aucune image, et la tablette ne diffuse aucun son de l'appelant. La caméra n'a aucun client actif. Au bout de dix secondes environ, la tablette raccroche, et « Journaux » indique un appel au résultat « appareil non vérifié ».

Recommence ensuite avec les autres cas du test T9, dans cet ordre :

1. Le second téléphone se connecte à ton compte, ce qui place un appareil non vérifié sur le compte d'un proche, puis il appelle la tablette.
2. Dans les réglages de Linphone du second téléphone, le chiffrement passe en SRTP, puis en « Aucun », et le compte B appelle la tablette à chaque fois.
3. Linphone est désinstallé puis réinstallé sur le second téléphone, ce qui efface son cache ZRTP, puis le compte B appelle la tablette. Après ce cas, refais la vérification en face à face du compte B.

Dans chacun de ces cas, la tablette peut sonner, mais après l'appui sur le bouton vert, ni le micro, ni la caméra, ni le haut-parleur, ni la vidéo reçue ne s'ouvrent. La tablette raccroche au bout de dix secondes environ et inscrit l'appel au journal. Avec une offre SRTP ou sans chiffrement, l'appel peut aussi échouer avant la sonnerie, puisque la tablette exige ZRTP, et ce résultat compte comme une réussite.

**Quand ton iPhone vérifié appelle (T3).**

1. Appelle la tablette depuis ton iPhone, puis touche le bouton vert.
2. Pendant l'appel, `adb shell dumpsys media.camera` doit montrer `fr.tablette.appels` comme client actif.
3. Raccroche, puis relance dans les deux secondes `adb shell dumpsys media.camera` et `adb shell dumpsys device_policy | grep -i camera`.

La caméra et le micro s'ouvrent seulement après l'appui sur le bouton vert et la vérification ZRTP. Moins de deux secondes après le raccrochage, la caméra n'a plus aucun client actif, et le gestionnaire l'a de nouveau désactivée.

Deux parties de ces tests attendent l'étape 3. Le test T3 demande d'enregistrer le son avec la restriction du micro active, pour vérifier qu'il reste muet sur la Tab A11 : le prototype ne permet pas de le faire proprement, parce que l'application coupe aussi son propre micro dans Linphone et qu'aucune autre application d'enregistrement ne reste disponible. Le test T7 demande aussi qu'un changement de chiffrement en cours d'appel coupe la capture, ce que deux téléphones ne savent pas provoquer.

| Situation | Réussi | Échoué | Remarques |
|---|---|---|---|
| Au repos, la caméra n'a aucun client, aucune entrée audio n'est active, et seul notre paquet apparaît dans appops (T1, T2) | ☐ | ☐ | |
| Au repos, la caméra est désactivée et le micro restreint par le gestionnaire (T3) | ☐ | ☐ | |
| Pendant la sonnerie, la caméra n'a aucun client (T2) | ☐ | ☐ | |
| Le compte C non vérifié n'ouvre rien, et la tablette raccroche en 10 secondes environ (T9) | ☐ | ☐ | |
| La vidéo activée par l'appelant non vérifié laisse la caméra fermée (T7) | ☐ | ☐ | |
| Ton compte sur un autre téléphone n'ouvre rien (T9) | ☐ | ☐ | |
| Une offre SRTP seule, puis une offre sans chiffrement n'ouvrent rien (T9) | ☐ | ☐ | |
| Linphone réinstallé n'ouvre rien (T9) | ☐ | ☐ | |
| Avec ton iPhone vérifié, la caméra s'ouvre après l'appui et se referme en moins de 2 secondes (T3) | ☐ | ☐ | |

Date du test : …………

## Tests complémentaires avec deux téléphones

Ces tests de la section 6 de `docs/securite.md` ne font pas partie des cinq tests de décision. Deux téléphones suffisent pourtant à en passer une partie dès la semaine du prototype.

### T10 : chaque fin d'appel libère la caméra et le micro

Pour chaque ligne du tableau, lance un appel entre ton iPhone et la tablette, attends que la vidéo passe, puis provoque la fin d'appel. Dans les deux secondes, `adb shell dumpsys media.camera` ne doit plus montrer aucun client actif, et `adb shell dumpsys device_policy | grep -i camera` doit indiquer de nouveau la caméra désactivée.

| Fin d'appel | Comment la provoquer | Réussi | Échoué |
|---|---|---|---|
| Raccrochage distant | Raccroche sur ton iPhone. | ☐ | ☐ |
| Raccrochage local | Touche le bouton rouge de la tablette. | ☐ | ☐ |
| Perte du réseau | Éteins le Wi-Fi de la box, ou le partage de connexion si la tablette l'utilise. | ☐ | ☐ |
| Mode avion | L'application interdit le mode avion sur la tablette (`DISALLOW_AIRPLANE_MODE`) : active-le plutôt sur ton iPhone. | ☐ | ☐ |
| Arrêt du processus | Lance `adb shell am kill fr.tablette.appels`. Cette commande n'arrête qu'un processus en arrière-plan, et elle peut donc rester sans effet en plein appel. | ☐ | ☐ |
| Plantage | Lance `adb shell am crash fr.tablette.appels`. | ☐ | ☐ |
| Arrêt forcé | Lance `adb shell am force-stop fr.tablette.appels`. Aucun code de l'application ne s'exécute alors, ce qui en fait le cas le plus dur. | ☐ | ☐ |
| Rotation | Tourne la tablette pendant l'appel, puis raccroche : l'appel ne doit pas se couper, et la caméra se libère au raccrochage. | ☐ | ☐ |
| Batterie faible | Lance `adb shell dumpsys battery unplug`, puis `adb shell dumpsys battery set level 4`. À la fin, lance `adb shell dumpsys battery reset`. | ☐ | ☐ |
| Second appel entrant | Appelle la tablette depuis le compte B pendant l'appel : le second téléphone reçoit le signal « occupé », et l'appel en cours continue jusqu'au raccrochage. | ☐ | ☐ |

Si la caméra reste autorisée après un arrêt forcé jusqu'au redémarrage de l'application, note-le comme un échec : c'est précisément le défaut que ce test doit révéler.

Date du test : …………

### T6 : la tablette ne suit ni transfert ni remplacement

1. Pendant un appel entre le compte B et la tablette, utilise sur le second téléphone la fonction de transfert de Linphone vers ton adresse. La tablette ne doit lancer aucun nouvel appel, et ton iPhone ne doit pas sonner.
2. Le compte B appelle de nouveau la tablette, et tu décroches sur la tablette. Le second téléphone met cet appel en attente et appelle ton iPhone, qui décroche. Le second téléphone choisit ensuite le transfert avec consultation vers l'appel en attente : ton iPhone envoie alors à la tablette une demande d'appel qui remplace celle du second téléphone (en-tête `Replaces`). La tablette doit refuser cette demande, et ton iPhone ne doit jamais se retrouver en appel avec elle.

Si la version de Linphone ne propose pas le transfert avec consultation, le second cas attend l'étape 3 et un agent SIP scripté.

| Situation | Réussi | Échoué | Remarques |
|---|---|---|---|
| Un transfert vers ton adresse ne lance aucun appel | ☐ | ☐ | |
| Un appel qui en remplace un autre est refusé | ☐ | ☐ | |

Date du test : …………

### T8, en partie : l'appelant inconnu reste sans réponse

1. Éteins la tablette avec `adb shell reboot -p`, appelle-la depuis le compte D, et note le message qui s'affiche sur le second téléphone.
2. Rallume la tablette, attends que la connexion SIP soit établie, puis appelle-la de nouveau depuis le compte D.

La tablette ne doit ni sonner ni s'allumer, et le second téléphone doit afficher le même message que lorsque la tablette était éteinte. La tablette refuse en effet les inconnus avec le code 480, pour ne pas révéler qu'elle est en ligne. Si les deux messages diffèrent, note-les tous les deux : le code de refus devra alors être corrigé.

| Situation | Réussi | Échoué | Remarques |
|---|---|---|---|
| L'appel du compte D ne sonne pas et ressemble à un appel vers une tablette éteinte | ☐ | ☐ | |

Date du test : …………

### Les tests qui attendent l'étape 3

Le test T5 envoie une demande de média anticipé et un en-tête `Call-Info: <x>;answer-after=0`. Le reste du test T8 glisse une adresse de la liste dans l'en-tête From, dans le nom affiché ou dans `P-Preferred-Identity`, avec des paramètres, des caractères échappés, `anonymous.invalid` et des en-têtes en double. L'application Linphone ne sait pas fabriquer de tels appels : il faut un agent SIP scripté, comme SIPp ou un petit programme linphone-sdk sur un ordinateur. Ces tests passent donc à l'étape 3. D'ici là, les tests unitaires vérifient que les clés de décroché automatique restent absentes, et que la normalisation des adresses retire les paramètres et le nom affiché et rejette les caractères échappés.

## Décider à la fin de la semaine

Les cinq tests de l'étape 1 doivent tous réussir pour passer à l'étape 2. Un échec n'arrête pas forcément le projet, mais chacun appelle une réponse précise.

Si le test 1 échoue, la tablette perd sa connexion pendant la veille, et c'est le risque principal que signale la section 14 de `docs/architecture.md`. Il faut d'abord vérifier l'exemption de batterie et le service de premier plan, puis rejouer le test. Tant que ce test échoue, la tablette ne peut pas recevoir d'appels de façon fiable.

Si le test 2 échoue du côté de ton iPhone, le résultat de l'étape 0 ne tient plus, et le retour à Signal redevient une option sérieuse.

Si le test 3 échoue parce que le son et l'image ne passent pas, il faut ajouter un relais TURN, puis rejouer le test.

Si le test 4 ou le test 5 échoue, notre code contient un défaut. Il faut le corriger, puis rejouer tous les tests qui en dépendent, et la tablette ne doit pas servir à l'enfant avant leur réussite.

Après chaque mise à jour du système, de l'application ou de linphone-sdk, rejoue au moins les tests 4 et 5 ainsi que T10. Avant que la tablette n'aille chez la mère, le test T18 de `docs/securite.md` demande de rejouer l'ensemble des tests T0 à T17.

## Récapitulatif

| Test | Réussi | Échoué | Date |
|---|---|---|---|
| Étape 0 : Linphone fait sonner ton iPhone verrouillé | ☐ | ☐ | |
| Test 1 : la tablette sonne encore après 8 heures de veille | ☐ | ☐ | |
| Test 2 : ton iPhone et la tablette sonnent dans les deux sens | ☐ | ☐ | |
| Test 3 : un appel passe en 4G | ☐ | ☐ | |
| Test 4 : le kiosque tient (T12) | ☐ | ☐ | |
| Test 5 : la caméra reste fermée sans appareil vérifié | ☐ | ☐ | |
| T10 : chaque fin d'appel libère la caméra et le micro | ☐ | ☐ | |
| T6 : la tablette ne suit ni transfert ni remplacement | ☐ | ☐ | |
| T8, en partie : l'appelant inconnu reste sans réponse | ☐ | ☐ | |
