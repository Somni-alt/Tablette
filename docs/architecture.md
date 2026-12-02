# Tablette d'appels pour [Prénom] : architecture (version Signal)

Version du 2 décembre 2026. Elle remplace la version Linphone du 1er décembre 2026, abandonnée parce que la famille n'a pas réussi à créer les comptes sip.linphone.org ; cette version reste lisible dans l'historique git. Les mesures de sécurité et les tests sont détaillés dans `securite.md`, qui fait partie de ce document.

---

## 1. Les décisions en bref

- Nous écrivons une seule application, en Kotlin, pour la tablette. Elle gère l'appareil (Device Owner), verrouille le kiosque, affiche l'interface de l'enfant et décide qui peut appeler, et quand.
- L'application officielle Signal transporte les appels. Elle s'installe depuis signal.org, sans compte Google, et reste cachée derrière nos écrans : l'enfant voit seulement son écran d'appel, pendant un appel.
- Les deux parents utilisent l'application Signal normale, sur l'iPhone du père et sur le téléphone Android de la mère. Elle est gratuite, sonne comme un vrai appel et chiffre le son et l'image de bout en bout.
- Nous n'avons aucun serveur à nous. Les appels passent par l'infrastructure de Signal, qui ne voit pas leur contenu.
- La caméra et le micro restent coupés par le système, pour toutes les applications et Signal compris, tant que l'enfant n'a pas touché le gros bouton vert.
- L'interface de l'enfant fonctionne sans savoir lire : photos, pictogrammes, couleurs et voix enregistrées. Des mots simples en gros les accompagnent pour l'aider à apprendre à lire, sans jamais porter seuls une information.
- Aucun appel n'est enregistré. Seul un historique court reste sur la tablette.
- Le logiciel ne coûte rien. La tablette coûte environ 190 à 220 € une seule fois, et la carte SIM 2 € par mois.

---

## 2. Matériel et carte SIM

### 2.1 Achats

| Article | Prix indicatif | Remarque |
|---|---|---|
| Samsung Galaxy Tab A11 4G (SM-X135F, 4 Go et 64 Go) | 150 à 180 € en promotion | 8,7 pouces, 337 g, caméra avant 5 Mpx, bandes 4G B8, B20 et B28, 7 générations de mises à jour promises. Acheter neuve, chez un vendeur français. |
| Coque en mousse EVA avec poignée et béquille | 20 à 30 € | |
| Verre trempé | environ 10 € | |
| Cache coulissant pour la caméra avant | quelques euros | |

La 5G n'apporte rien : un appel vidéo à deux tient largement en 4G, et la 5G traverse encore moins bien les murs. Nous n'achetons pas de tablette de secours au départ, parce que la remise en service d'une tablette neuve prend une heure.

### 2.2 Carte SIM

Le numéro de la carte SIM devient l'identifiant du compte Signal de la tablette. Signal envoie son code d'inscription à ce numéro, par SMS ou par un appel vocal, donc la ligne doit recevoir les SMS : le forfait Free à 2 € convient. Si la tablette ne reçoit pas le SMS, un parent glisse la carte dans un téléphone le temps de lire le code.

La ligne reste active toute l'année, même pendant les périodes chez le père, parce qu'une réinscription de Signal (nouvelle tablette, réinitialisation) passe de nouveau par ce numéro. Chez la mère, où il n'y a pas d'Internet, la carte SIM porte aussi les données, avec l'option Booster si le forfait ne suffit pas. Chez le père, la tablette utilise le Wi-Fi.

La ligne est à ton nom, et son code PIN est désactivé pour que la tablette redémarre seule. La tablette refuse elle-même les appels et SMS classiques, sauf pendant le mode inscription Signal (section 4.3). Le choix de Free reste à confirmer par un essai de réception à l'intérieur chez la mère, une fois qu'elle est informée.

---

## 3. Vue d'ensemble

```
   Tablette (chez le père ou chez la mère)                  Téléphones des parents
 ┌─────────────────────────────────────────┐           ┌──────────────────────────┐
 │ Notre application Kotlin                │           │ Application Signal       │
 │  - gestion de l'appareil (kiosque)      │           │ officielle, gratuite     │
 │  - interface de l'enfant, mode admin    │           │  - iPhone du père        │
 │  - règles d'appel, verrous caméra/micro │           │  - Android de la mère    │
 │        │ lance, répond, raccroche       │           └──────────────────────────┘
 │        ▼                                │                        ▲
 │ Application Signal officielle (cachée)  │ ◄── serveurs ──►       │
 │  - transporte les appels                │     de Signal          │
 └─────────────────────────────────────────┘                        │
          ▲                                                         │
          └────────── son et image chiffrés de bout en bout ────────┘
```

Notre application ne transporte aucun appel. Elle pilote Signal par trois chemins que Signal ouvre à toutes les applications Android : le carnet d'adresses, une activité exportée qui lance un appel vidéo, et ses notifications d'appel. Elle ne se connecte elle-même à Internet que pour télécharger les mises à jour de Signal.

Signal garde sa propre connexion à ses serveurs, qui réveillent la tablette quand un parent appelle. Le son et l'image passent par les relais de Signal, parce que le réglage « Toujours relayer les appels » est activé sur la tablette : chaque maison cache ainsi son adresse IP à l'autre.

---

## 4. Application de la tablette

### 4.1 Socle technique

- Le code utilise Kotlin 2.2, un seul module Gradle, compileSdk et targetSdk 36, et minSdk 34 (Android 14).
- Jetpack Compose dessine l'interface.
- L'application n'ajoute aucune bibliothèque pour les appels : elle utilise la plateforme Android et les bibliothèques déjà présentes (coroutines, kotlinx-serialization).
- La police Andika, conçue pour les lecteurs débutants, affichera les mots ; elle n'est pas encore intégrée.
- Aucune bibliothèque d'analyse ni de statistiques n'entre dans l'application.

### 4.2 Kiosque et verrouillage

L'application est le gestionnaire de l'appareil. Elle démarre seule, reste au premier plan et bloque tout le reste. La liste complète des réglages, ce qu'il ne faut jamais faire et les réglages Samsung à couper se trouvent dans `securite.md` (sections 3.5, 3.8 et 3.12). Voici les points clés :

- le mode verrouillé admet deux paquets, notre application et Signal, pour que l'écran d'appel de Signal puisse s'ouvrir, et il ne laisse aucune fonction système (`LOCK_TASK_FEATURE_NONE`, ou `SYSTEM_INFO` si l'indicateur de caméra d'Android s'affiche) ;
- le menu marche/arrêt revient seulement 2 minutes, depuis le mode administrateur, pour éteindre la tablette (`securite.md` 3.1) ;
- notre écran d'accueil reste permanent, et la tablette démarre directement sur l'application ;
- toutes les autres applications sont masquées, et la caméra et le micro sont refusés à tous les paquets sauf Signal ;
- hors appel, le système coupe la caméra (`setCameraDisabled(true)`) et le micro (`DISALLOW_UNMUTE_MICROPHONE`) pour toutes les applications, Signal compris ;
- les appels et SMS classiques sont bloqués (`DISALLOW_OUTGOING_CALLS`, `DISALLOW_SMS`, rejet automatique des appels entrants par un `CallScreeningService` qui tient le rôle `CALL_SCREENING`), sauf pendant le mode inscription Signal ;
- l'application ne pose jamais `DISALLOW_ADJUST_VOLUME`, `DISALLOW_INSTALL_APPS` (les mises à jour de Signal en ont besoin), `DISALLOW_SHARE_LOCATION`, `DISALLOW_CAMERA_TOGGLE` ni `DISALLOW_MICROPHONE_TOGGLE`.

### 4.3 Moteur d'appel (Signal)

Ce fonctionnement a été vérifié dans le code source de Signal-Android en novembre 2026. Signal ne documente pas ces points d'entrée : une mise à jour peut les changer, et le prototype les teste (section 4.8).

#### Compte Signal de la tablette

La tablette a son propre compte Signal, inscrit avec le numéro de sa carte SIM. Un parent l'inscrit pendant le mode inscription Signal, décrit plus bas, puis applique les réglages suivants, que la section 3.3 de `securite.md` justifie un par un :

- qui peut voir mon numéro : personne ;
- qui peut me trouver par mon numéro : personne ;
- aucun nom d'utilisateur ;
- Stories désactivées ;
- code PIN Signal et verrouillage de l'inscription activés, rappels du code PIN désactivés ;
- notifications des messages désactivées, notifications des appels activées ;
- appels toujours relayés ;
- aucun appareil relié et aucun groupe.

Comme personne ne peut trouver la tablette par son numéro, c'est elle qui écrit en premier à chaque parent, une seule fois, pendant le mode inscription. Le parent accepte cette demande de discussion sur son téléphone, et les deux appareils peuvent ensuite s'appeler.

Signal fait sonner seulement les appelants qu'il a acceptés : les contacts du carnet d'adresses Android, et les discussions acceptées avec partage du profil. Il raccroche lui-même tous les autres. Les appels de groupe échappent à ce contrôle, et notre application les refuse donc tous.

#### Les contacts dans le carnet d'adresses

Notre application garde les contacts approuvés dans le carnet d'adresses local d'Android, avec le nom (`Contact.displayName`) et le numéro (`Contact.phoneNumber`). Elle marque ses propres fiches et ne touche jamais aux autres. Signal découvre ainsi les parents, les traite comme des contacts du système, et ajoute à chaque fiche une ligne « appel vidéo Signal » (type MIME `vnd.android.cursor.item/vnd.org.thoughtcrime.securesms.videocall`, avec le numéro dans `DATA1`). Un contact qui n'a aucun droit d'appel n'entre pas dans le carnet, et Signal ne le connaît donc pas.

#### Appel sortant

Quand l'enfant touche le bouton vert, notre application vérifie les règles, lève les verrous de la caméra et du micro, puis ouvre la ligne « appel vidéo » du contact (`ACTION_VIEW` sur `content://com.android.contacts/data/<numéro de ligne>`, avec ce type MIME). L'activité exportée `org.thoughtcrime.securesms.webrtc.VoiceCallShare` de Signal reçoit cette demande et lance aussitôt un appel vidéo. Elle exige la permission `CALL_PHONE`, que le gestionnaire de l'appareil accorde à notre application.

Si Signal n'affiche aucune notification d'appel dans les 15 secondes, l'appel se termine en « Signal indisponible », et les verrous reviennent. Sans Telecom, la sonnerie sortante de Signal n'est qu'une notification permanente au nom du contact, avec l'action « Annuler l'appel » : elle compte comme l'appel en cours, et le bouton rouge comme la durée maximale l'annulent.

#### Appel entrant

Notre service d'écoute des notifications (`SignalNotificationListener`) regarde seulement les notifications de Signal. Pour un appel, Signal publie une notification d'appel standard d'Android (`CallStyle`), qui porte les actions répondre, refuser et raccrocher (`EXTRA_ANSWER_INTENT`, `EXTRA_DECLINE_INTENT`, `EXTRA_HANG_UP_INTENT`) et la personne qui appelle (`EXTRA_CALL_PERSON`). Quand ces informations manquent, l'application se rabat sur les boutons de la notification et sur son titre, qui porte le nom de l'appelant.

L'application reconnaît l'appelant par son seul numéro, tiré de l'adresse `tel:` de la personne ou de la fiche du carnet d'adresses, jamais par son nom. Un appelant inconnu, un appel de groupe ou un appel que les règles refusent reçoit tout de suite le refus de Signal, et rien ne sonne. Un appelant accepté fait sonner notre propre écran plein écran, avec sa photo et « Papa t'appelle ! ».

Quand l'enfant touche le bouton vert, l'application lève d'abord les verrous de la caméra et du micro, puis envoie l'action « répondre » de Signal. Depuis Android 14, elle l'envoie avec l'autorisation explicite de démarrer une activité depuis l'arrière-plan (`MODE_BACKGROUND_ACTIVITY_START_ALLOWED`). Si la notification ne propose pas cette action, l'application ouvre l'écran de sonnerie de Signal par l'intention plein écran ou par l'intention principale de la notification.

Toute autre notification de Signal, message ou appel manqué, disparaît aussitôt, sans que l'application lise son titre ni son texte.

#### Pendant l'appel

L'enfant voit l'écran d'appel de Signal, que le mode verrouillé admet. Notre application suit les notifications d'appel de Signal : quand elles ont toutes disparu, l'appel est fini. Elle remet alors les verrous de la caméra et du micro, puis ramène aussitôt son écran au premier plan, parce que Signal afficherait sinon une conversation.

À la durée maximale, l'application envoie l'action « raccrocher » de Signal et remet les verrous ; une minute avant, la voix prévient « On va bientôt dire au revoir ». Un appel Signal que notre application n'a ni lancé ni accepté, par exemple un appel décroché sur l'écran de sonnerie de Signal, est raccroché tout de suite.

#### Retour au premier plan et autorisations données par câble

Le gestionnaire de l'appareil n'échappe pas aux limites qu'Android impose au démarrage d'une activité depuis l'arrière-plan. Pour ramener son écran après un appel, notre application a besoin de l'autorisation de superposition (`SYSTEM_ALERT_WINDOW`). Le gestionnaire ne peut pas non plus accorder l'accès aux notifications, parce que la méthode `NotificationManager.setNotificationListenerAccessGranted` n'est pas publique. Un parent donne donc une fois, par câble, les autorisations suivantes, avec les commandes du `README.md` :

- l'accès aux notifications, indispensable aux appels entrants ;
- l'autorisation de superposition, indispensable au retour à notre écran ;
- l'accès aux statistiques d'utilisation, facultatif, qui permet à un chien de garde de repérer Signal resté au premier plan hors d'un appel et de ramener notre écran au bout de 2 secondes.

L'écran « Signal » du mode administrateur indique si chacune est en place.

#### Caméra et micro

Notre application ne demande plus ni la caméra ni le micro, puisque Signal seul les utilise. Les verrous du gestionnaire de l'appareil (`setCameraDisabled` et `DISALLOW_UNMUTE_MICROPHONE`) valent pour toutes les applications, Signal compris. Ils se lèvent seulement après l'appui de l'enfant sur un bouton vert, et ils reviennent à chaque fin d'appel, à chaque délai dépassé, dans `onDestroy` et dans le gestionnaire d'exceptions. Un chien de garde vérifie qu'aucune caméra ne s'ouvre et qu'aucun micro n'enregistre de son en dehors d'un appel accepté.

#### Mode inscription Signal

Pour inscrire Signal ou changer ses réglages, un parent ouvre le mode inscription depuis le mode administrateur, avec son code. La tablette sort alors du mode verrouillé, autorise les SMS et laisse passer les appels téléphoniques entrants, puisque Signal vérifie le numéro par SMS ou par un appel vocal. Elle ouvre ensuite Signal.

Ce mode s'arrête dès que le parent revient à notre application, et au plus tard après 15 minutes. Le journal d'administration note son ouverture et sa fermeture, et la caméra et le micro restent verrouillés pendant ce temps.

#### Réseau 4G

Signal fournit ses propres relais. La 4G ne demande donc aucun serveur relais de notre part, contrairement à la version Linphone.

#### Vidéo

Signal démarre l'appel avec la caméra avant. La vidéo reste active quand la tablette quitte son socle (décision du 1er décembre 2026). L'écran d'appel de Signal permet pourtant de passer à la caméra arrière, et notre application ne peut pas retirer ce bouton (section 4.8).

#### Sonnerie

Notre écran d'appel entrant s'ouvre par-dessus tout, grâce aux attributs `showWhenLocked` et `turnScreenOn` de l'activité du kiosque. Le prototype doit vérifier que l'écran se réveille même après une longue veille, et que notre écran passe bien devant l'écran de sonnerie de Signal.

### 4.4 Interface de l'enfant

Chaque écran se comprend sans lire. Les mots en gros accompagnent les images, et la voix les prononce pendant qu'ils s'allument, pour relier le son et le mot écrit.

| Écran | Image | Mot affiché | Voix |
|---|---|---|---|
| Accueil | Les photos des contacts, les deux parents au départ | Le prénom sous chaque photo : PAPA, MAMAN | aucune |
| Confirmation | Grande photo, gros bouton vert, petit bouton retour | PAPA, et APPELER sur le bouton vert | « Tu veux appeler Papa ? », enregistrée par un parent |
| Appel sortant | L'écran d'appel de Signal, avec l'image de l'enfant | aucun | La tonalité d'appel de Signal |
| Appel entrant (notre écran) | Grande photo de l'appelant, bouton vert et bouton rouge | PAPA | « Papa t'appelle ! » et la sonnerie |
| En appel | L'écran d'appel de Signal : grande vidéo de l'autre, petite vue de soi, bouton rouge de Signal | aucun | Avertissement une minute avant la durée maximale |
| Fin d'appel | La photo | PAPA | « Au revoir Papa ! » |
| Contact indisponible (heures calmes) | Photo grisée avec une lune | DODO | « Papa dort, on l'appellera demain » |
| Signal indisponible | La photo et un pictogramme d'erreur | aucun | « Ça n'a pas marché. Demande à papa ou maman de t'aider. » |
| Pas de réseau | Nuage barré | aucun | « La tablette n'a pas de réseau » |
| Batterie faible | Prise électrique | aucun | « Branche-moi » |

- Les mots s'affichent en majuscules au départ. Un réglage du mode administrateur permet de passer aux minuscules, ou de couper les mots.
- L'enfant n'utilise qu'un geste, le simple appui. L'interface n'utilise ni appui long ni glissement.
- La tablette ne propose aucun jeu de lecture : les mots restent présents « en passant », et la tablette sert uniquement à appeler.
- L'écran d'appel de Signal est le seul écran étranger que l'enfant voit. Il porte du texte et des petits boutons, et il suffit de lui apprendre le bouton rouge pour raccrocher.

Signal ne dit pas toujours à notre application si le parent a décroché. Un appel sans réponse se termine donc souvent par « Au revoir Papa ! », comme un appel réussi.

### 4.5 Règles d'appel

La tablette applique elle-même toutes les règles :

- **Heures d'appel par maison.** Chaque parent règle les heures de sa période de garde, sieste et nuit comprises. Hors de ces heures, rien ne sonne et les photos sont grisées.
- **Pause locale.** Un bouton du mode administrateur met les appels en pause (30 minutes, 1 heure, ou jusqu'à une heure précise).
- **Droits par contact.** Chaque contact peut appeler l'enfant, être appelé par l'enfant, ou les deux.
- **Limites.** Un appel dure au plus 20 minutes par exemple, avec un avertissement vocal ; l'enfant fait au plus 3 tentatives en 10 minutes vers le même contact ; un second appel est refusé pendant un appel.

### 4.6 Mode administrateur

On y accède par un geste caché suivi d'un code. Chaque parent a son propre code long, avec un délai croissant après chaque erreur.

On y fait les choses suivantes :

- ajouter, modifier ou retirer un contact : nom (écrit dans le carnet d'adresses et affiché par Signal), mot affiché, numéro de téléphone, droits, et plus tard photo et annonces vocales (« Tu veux appeler… ? » et « … t'appelle ! ») ;
- consulter l'écran « Signal » : version et âge de Signal, autorisations, ligne « appel vidéo » trouvée pour chaque contact ;
- ouvrir le mode inscription Signal ;
- synchroniser les contacts avec le carnet d'adresses ;
- régler les heures d'appel, les durées et les limites ;
- activer la pause ;
- choisir l'affichage des mots (majuscules, minuscules, aucun) ;
- ajouter un réseau Wi-Fi ;
- consulter l'historique des appels et le journal d'administration ;
- approuver une mise à jour de notre application ;
- ouvrir le tableau de bord de confidentialité d'Android ;
- passer en mode maintenance (sortie temporaire du kiosque).

Toute modification qui élargit l'accès (nouveau contact, nouveau numéro, nouveau nom, droit ajouté, heures plus larges) demande aussi le code de l'autre parent, une fois que la mère a le sien. Les détails sont dans `securite.md`, section 3.10.

### 4.7 Mises à jour

#### Notre application

- L'application télécharge chaque nouvelle version depuis les versions publiées du dépôt, ou on l'installe par câble.
- Elle affiche la version, les changements et l'empreinte, et elle ne s'installe qu'après le code du parent qui a l'enfant.
- L'installation se fait sans écran (session `PackageInstaller`), dans un processus séparé.
- Après 3 plantages en 10 minutes, l'application démarrera une version minimale (image fixe, mode administrateur, installateur), pour qu'une mauvaise version ne bloque jamais la tablette ; ce mode sans échec reste à écrire.
- La clé de signature reste hors ligne, sur un support chiffré, avec deux sauvegardes. Si elle est perdue, il faut réinstaller la tablette.
- La vérification des développeurs qu'Android impose à partir de 2027 exige d'enregistrer le paquet : le compte gratuit de « distribution limitée » suffit, et l'installation par câble reste toujours possible.

#### Signal

Une version de Signal cesse de fonctionner au bout de 90 jours au plus, et plus tôt si les serveurs de Signal la jugent trop ancienne. Notre application met donc Signal à jour toute seule, une fois par jour, en suivant ces étapes :

1. elle lit `https://updates.signal.org/android/latest.json`, qui donne l'adresse de l'APK, son numéro de version et son empreinte SHA-256 ;
2. elle attend que la tablette soit en charge sur un réseau non facturé, sauf si la version installée a plus de 45 jours ;
3. elle refuse toute version qui n'est pas strictement plus récente que celle installée ;
4. elle télécharge l'APK en HTTPS, vérifie son empreinte SHA-256, puis vérifie que son certificat de signature est identique à celui du Signal déjà installé ;
5. elle l'installe sans aucun écran, par une session `PackageInstaller`, ce que son statut de gestionnaire de l'appareil permet.

Elle n'installe jamais Signal pour la première fois depuis le réseau. La confiance repose sur la première installation par câble, faite après avoir comparé le certificat de l'APK à l'empreinte publiée sur signal.org/android/apk. L'écran « Signal » du mode administrateur affiche une alerte quand la version installée a plus de 60 jours ou qu'une installation a échoué.

Cette mise à jour silencieuse ne contredit pas la règle qui interdit les mises à jour silencieuses chez l'autre parent (`securite.md` 3.9). Elle n'apporte que le code de Signal, signé par Signal, et le père ne peut rien faire passer par ce chemin.

### 4.8 Limites de la solution Signal

**Les points d'entrée de Signal ne sont pas documentés.** L'activité `VoiceCallShare`, la ligne « appel vidéo » du carnet d'adresses et la forme des notifications d'appel viennent du code de Signal, pas d'une interface publique. Une version de Signal peut les changer, et la mise à jour quotidienne l'installerait sans prévenir. L'application détecte la panne (appels en « Signal indisponible », lignes rouges de l'écran « Signal »), mais elle ne peut pas la réparer seule : il faut alors corriger notre code.

**L'enfant voit l'écran d'appel de Signal.** Cet écran propose des boutons que nous ne contrôlons pas : passer à la caméra arrière, couper le son ou l'image, et peut-être revenir à une conversation. Le prototype passe chaque bouton en revue (test 3 de `prototype-tests.md` et test T11 de `securite.md`), et le chien de garde ramène notre écran quand Signal reste devant hors d'un appel.

**Une version de Signal expire au bout de 90 jours.** Si la tablette reste longtemps hors ligne, ou si les mises à jour échouent, Signal cesse de fonctionner et plus aucun appel ne passe. L'alerte des 60 jours laisse le temps d'installer une version vérifiée par câble.

**Les appels de groupe contournent le filtre de Signal.** Notre application les refuse tous, et personne ne doit ajouter la tablette à un groupe.

**Les conditions d'utilisation de Signal demandent 13 ans au moins.** Le compte de la tablette appartient donc au parent titulaire de la ligne, qui s'en sert pour faire appeler sa fille, sous sa responsabilité.

**Trois autorisations dépendent d'une commande par câble.** Une réinitialisation, et peut-être une mise à jour du système, peut les retirer. L'écran « Signal » le montre, et il suffit alors de relancer les commandes du `README.md`.

---

## 5. Côté contacts : l'application Signal

Les contacts sont les deux parents. Chacun suit ces étapes :

1. Il installe Signal depuis l'App Store ou Google Play. L'application est gratuite et disponible en français. Il s'inscrit avec son propre numéro ; la mère crée son compte elle-même, sur son propre téléphone.
2. Il laisse le réglage « Qui peut me trouver par mon numéro » sur « Tout le monde », pour que la tablette le trouve.
3. Il active le code PIN Signal et le verrouillage de l'inscription, pour que personne ne puisse réinscrire son numéro sur un autre téléphone.
4. Un parent ajoute le contact dans le mode administrateur de la tablette, avec son nom et son numéro, puis synchronise les contacts.
5. Pendant le mode inscription Signal, la tablette lui écrit un premier message, et il accepte la demande de discussion sur son téléphone.
6. En personne, les deux appareils comparent leur numéro de sécurité dans Signal (lecture du code QR), et chacun le marque comme vérifié.
7. Un appel d'essai a lieu dans chaque sens.

Il faut donner ces consignes aux contacts : ne jamais ajouter la tablette à un groupe, ne pas lui envoyer de messages (personne ne les lit), garder un verrouillage d'écran sur son téléphone, prévenir tout de suite en cas de perte, ne jamais enregistrer un appel ni demander à voir la maison.

Sur un iPhone verrouillé, l'appel décroche d'abord dans l'écran d'appel d'iOS, et la vidéo apparaît après le déverrouillage.

---

## 6. Déroulés

### 6.1 L'enfant appelle

1. Elle touche une photo active. L'écran de confirmation s'affiche et la voix demande « Tu veux appeler Papa ? ».
2. Elle touche le bouton vert. L'application vérifie les heures d'appel, la pause, les droits et la limite de tentatives.
3. L'application lève les verrous de la caméra et du micro, puis demande à Signal de lancer un appel vidéo vers la ligne du contact. L'écran d'appel de Signal s'affiche.
4. Le téléphone du parent sonne, et il décroche.
5. L'appel se termine par le bouton rouge de Signal, par l'autre côté ou par la durée maximale. Dès que Signal retire ses notifications d'appel, l'application remet les verrous, revient à son écran et dit « Au revoir Papa ! ».
6. Si Signal ne montre aucun appel dans les 15 secondes, la voix dit « Ça n'a pas marché. Demande à papa ou maman de t'aider. », et les verrous reviennent.
7. Sans réponse, Signal arrête lui-même la sonnerie, et le parent voit un appel manqué dans Signal.

### 6.2 Un parent appelle

1. Le parent appelle la tablette en vidéo depuis Signal.
2. Signal sur la tablette accepte l'appel parce que le parent est un contact du système, puis publie sa notification d'appel.
3. Notre application reconnaît l'appelant et vérifie les heures d'appel, la pause et les droits. En cas de refus, elle envoie le refus de Signal, et rien ne sonne.
4. Notre écran se réveille et sonne, avec la photo, le prénom et « Papa t'appelle ! ».
5. Elle touche le bouton vert. L'application lève les verrous, puis envoie l'action « répondre » de Signal, dont l'écran d'appel s'affiche. Rien ne décroche jamais tout seul.
6. Si elle touche le bouton rouge, ou si personne ne répond pendant 45 secondes, l'application refuse l'appel.
7. La fin d'appel suit le même chemin qu'en 6.1.

### 6.3 Autres situations

- **Occupé.** Un second appel est refusé pendant un appel.
- **Appelant inconnu.** Signal raccroche lui-même s'il ne connaît pas l'appelant ; sinon notre application refuse l'appel avant toute sonnerie.
- **Appel de groupe.** Notre application le refuse tout de suite.
- **Nouveau téléphone d'un parent.** Signal signale un changement du numéro de sécurité, et il faut refaire la vérification en personne. Le comportement exact de la tablette dans ce cas reste à observer (test T9 de `securite.md`).
- **Tablette perdue ou volée.** Il faut demander à Free une nouvelle carte SIM avec le même numéro, inscrire Signal sur la nouvelle tablette avec le code PIN Signal (ce qui déconnecte l'ancienne), prévenir les parents, puis vérifier en personne le nouveau numéro de sécurité. En attendant, la ligne peut être suspendue depuis l'espace client Free.

---

## 7. Données stockées

Notre application garde ses données sur la tablette, dans le stockage chiffré d'Android :

- la liste des contacts, leurs photos et leurs annonces vocales ;
- les réglages et les heures d'appel ;
- un historique des appels court (qui, quand, combien de temps), qui désigne les contacts par leur identifiant ;
- le journal d'administration, en ajout seul.

Le carnet d'adresses d'Android contient aussi le nom et le numéro des parents, pour que Signal les trouve. Signal garde sa propre base de données chiffrée : ses contacts, son historique d'appels, et les messages qui arriveraient malgré la consigne. Les messages éphémères, activés par défaut sur la tablette, les effacent d'eux-mêmes.

Rien n'enregistre jamais un appel, une capture vidéo, une adresse IP, un nom de réseau Wi-Fi ni un identifiant d'antenne. D'après ses réponses publiées aux réquisitions judiciaires, Signal ne peut fournir que la date de création d'un compte et la date de sa dernière connexion. L'opérateur de la carte SIM voit en revanche la consommation de la ligne, et donc les moments où la tablette sert chez la mère : il faut le lui dire.

---

## 8. Gouvernance à deux parents

Le détail est dans `securite.md`, section 5. En résumé :

- la tablette n'entre pas chez la mère avant son accord écrit et la recette commune des tests ;
- chacun a son code, et le parent qui a l'enfant approuve tout élargissement et toute mise à jour de notre application chez lui ;
- les deux parents connaissent le code PIN Signal de la tablette ;
- chaque maison détient ses contrôles physiques : emplacement, arrêt, cache de la caméra, carte SIM ;
- le code source est consultable, et la mère peut le faire relire par quelqu'un qu'elle choisit ;
- les mêmes règles s'appliquent dans les deux maisons.

---

## 9. Géolocalisation

Elle est reportée. Elle demande un canal à distance que cette version n'a pas, et elle ne peut fonctionner chez la mère qu'avec son accord écrit ou une décision du juge. On la construira après l'accord de la mère et l'avis d'un avocat, selon les règles déjà définies : pendant la propre garde du parent qui demande, une position à la demande, un indicateur visible, chaque demande notifiée à l'autre parent, effacement après 7 jours.

---

## 10. Mise en service d'une tablette

1. Mettre la SIM dans un téléphone, désactiver son code PIN, puis l'insérer dans la tablette éteinte.
2. Allumer la tablette et la réinitialiser si elle a déjà servi. Ne se connecter à aucun compte Google ni Samsung, et ne définir aucun code de verrouillage.
3. Avant tout verrouillage, couper dans les réglages Samsung l'appel d'urgence SOS, les messages SOS, les panneaux Edge, la barre des tâches, les options multi-fenêtres et le raccourci d'accessibilité des touches de volume.
4. Activer les options de développement et le débogage USB.
5. Installer notre application par câble (`adb install`), puis la déclarer gestionnaire de l'appareil (`adb shell dpm set-device-owner fr.tablette.appels/.admin.KidDeviceAdminReceiver`). Plus tard, un QR code de provisionnement remplacera cette étape.
6. Télécharger l'APK de Signal sur signal.org/android/apk, comparer son certificat à l'empreinte publiée, puis l'installer par câble.
7. Donner par câble le rôle de filtrage des appels, l'accès aux notifications, l'autorisation de superposition et, si on le souhaite, l'accès aux statistiques d'utilisation.
8. Au premier lancement, l'application applique toutes les règles. Le parent crée son code administrateur et ajoute les contacts (nom et numéro).
9. Dans le mode inscription Signal, inscrire Signal avec le numéro de la carte SIM, appliquer les réglages de la section 4.3, écrire un premier message à chaque parent, puis vérifier les numéros de sécurité en personne.
10. Passer les tests de `securite.md` (section 6).
11. Mettre la coque, le cache de la caméra et le verre trempé, et poser la tablette sur son socle dans la pièce commune.

Le `README.md` donne toutes les commandes de ces étapes.

---

## 11. Organisation du dépôt

```
tablette/
├─ CLAUDE.md               règles du projet pour le travail assisté par une IA
├─ README.md               compilation, installation, inscription de Signal
├─ android/                application Kotlin, module :app
│  └─ app/src/main/java/fr/tablette/appels/
│     ├─ core/             contrats partagés, numéros de téléphone, assemblage
│     ├─ admin/            gestionnaire de l'appareil, kiosque, verrous, mode inscription Signal
│     ├─ kiosk/            activité d'accueil, rejet des appels téléphoniques
│     ├─ call/             pilotage de Signal, notifications, carnet d'adresses, mises à jour, sonnerie
│     ├─ rules/            heures d'appel, pause, limites
│     ├─ storage/          contacts, réglages, historique, journal, codes des parents
│     └─ ui/               écrans de l'enfant, mode administrateur, voix
└─ docs/                   architecture, sécurité, tests du prototype
```

Le fichier CLAUDE.md doit contenir les règles suivantes :

- les réglages interdits des sections 3.8 et 3.12 de `securite.md` (et de la section 4.2 ci-dessus) ;
- jamais de décroché automatique, caméra et micro seulement après l'appui de l'enfant, verrous remis sur toutes les fins d'appel ;
- jamais l'écran principal de Signal devant l'enfant, refus des inconnus et des groupes, mises à jour de Signal vérifiées, limite de temps du mode inscription ;
- aucun texte qui porte seul une information sur l'écran de l'enfant ;
- aucun enregistrement, aucune adresse IP, aucun nom de Wi-Fi, aucun numéro de téléphone dans les journaux ;
- aucune nouvelle dépendance, et jamais l'assistant en mode d'approbation automatique.

---

## 12. Plan par étapes

### Étape 1 : prototype Signal, une semaine

L'application installe Signal, l'inscrit en mode inscription et passe les sept tests de `prototype-tests.md`. Ces tests décident de la suite : une tuile lance un appel Signal, un appel entrant sonne sur notre écran et ne décroche qu'au bouton vert, la tablette revient toujours à notre écran, les inconnus et les groupes sont refusés, la caméra reste fermée hors appel, Signal se met à jour seul, et le kiosque tient.

### Étape 2 : première version, environ 3 à 5 semaines

Cette étape apporte les photos et les annonces vocales enregistrées, des heures d'appel différentes selon les jours, la police Andika et les finitions du mode administrateur. La tablette sert chez toi, en Wi-Fi.

### Étape 3 : sécurité, environ 2 semaines

Cette étape couvre les mesures et les tests T0 à T17 de `securite.md`, la mise à jour de notre application approuvée par code et le mode sans échec.

### Étape 4 : présentation à la mère

Elle a lieu au plus tôt, dès que les appels fonctionnent, parce que ta fille en parlera chez elle. La mère installe Signal, choisit ses règles, puis vous faites la recette commune (test T18). Le choix de l'opérateur se confirme après un essai à l'intérieur chez elle.

### Étape 5 : plus tard, si besoin

- Séparer notre application en deux (gestion de l'appareil d'un côté, pilotage de Signal de l'autre).
- Envoyer aux deux parents une alerte « tablette hors ligne ».
- Construire la géolocalisation, dans les conditions de la section 9.

---

## 13. Coûts

| Poste | Coût |
|---|---|
| Tablette, coque, verre trempé, cache de caméra | environ 190 à 220 €, une fois |
| Signal, notre application, les outils de développement | 0 € |
| Abonnement Apple ou Google | 0 € |
| Forfait Free à 2 €, toute l'année (le numéro porte le compte Signal) | 2 € par mois |
| Option de données Booster, chez la mère seulement | prix à vérifier sur l'offre du moment |
| Chez le père, en Wi-Fi | 0 € de plus |

---

## 14. Risques principaux

- **Signal peut changer sans prévenir.** Une version peut casser le lancement des appels, la lecture des notifications ou le retour à notre écran, et la mise à jour quotidienne l'installerait sans attendre. L'écran « Signal » et le journal le montrent, et il faut alors corriger notre code.
- **L'écran d'appel de Signal échappe à notre contrôle.** Un de ses boutons peut mener à une conversation ou à la caméra arrière. Le test T11 le vérifie après les mises à jour de Signal.
- **La sonnerie de la tablette dépend de la connexion de Signal**, que la gestion de batterie de Samsung peut couper, d'autant que la tablette n'a pas de compte Google. Le prototype le vérifie, et le socle de charge réduit le risque.
- **Une version de Signal expire au bout de 90 jours.** Les mises à jour automatiques et l'alerte des 60 jours couvrent ce risque.
- **Notre propre code**, écrit avec un assistant IA, reste un risque technique important. La machine à états testée, les verrous du système et les tests le maîtrisent.
- **La confiance entre les parents** se traite dans la section 8 et dans `securite.md`.

---

## 15. Décisions et vérifications en attente

Ces décisions te reviennent :

1. Les heures d'appel, la durée maximale et la limite de tentatives à proposer à la mère.
2. La personne qui enregistre les annonces vocales : toi (recommandé), ou chaque parent pour sa propre voix.
3. Le moment où tu présentes le projet à la mère.

Il reste à vérifier les points suivants :

- la sonnerie de la tablette après une longue veille, sans compte Google (prototype, test 2) ;
- le passage de notre écran devant l'écran de sonnerie de Signal, écran allumé et écran éteint ;
- le retour à notre écran après chaque appel, et chaque bouton de l'écran d'appel de Signal (prototype, test 3) ;
- le comportement de la tablette quand le numéro de sécurité d'un parent change ;
- l'efficacité de `DISALLOW_UNMUTE_MICROPHONE` sur la capture de Signal ;
- l'invitation à se mettre à jour que la version de Signal téléchargée sur signal.org affiche peut-être d'elle-même ;
- l'empreinte du certificat de Signal publiée sur signal.org/android/apk ;
- l'inscription de Signal sur une tablette comme appareil principal ;
- la réception des SMS et des appels vocaux par la Tab A11 avec la carte Free ;
- l'affichage de l'indicateur de caméra d'Android en mode verrouillé ;
- les conditions d'utilisation actuelles de Signal.
