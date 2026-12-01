# Tablette d'appels pour [Prénom] : architecture (version Linphone)

Version du 1er décembre 2026. Elle remplace la version précédente (LiveKit, Supabase et application Expo), abandonnée pour son coût et sa complexité. Les mesures de sécurité et les tests sont détaillés dans `securite.md`, qui fait partie de ce document.

---

## 1. Les décisions en bref

- **Une seule application à écrire**, en Kotlin, pour la tablette. Elle gère l'appareil (Device Owner), verrouille le kiosque, affiche l'interface de l'enfant et passe les appels grâce à la brique Linphone (linphone-sdk).
- **Les contacts installent l'application Linphone officielle**, gratuite et open source. Elle sonne comme un vrai appel sur iPhone et sur Android, sans abonnement Apple ni Google.
- **Pas de serveur à nous.** Les appels passent par le service gratuit sip.linphone.org, et la tablette garde elle-même sa configuration.
- **Tout est open source**, du logiciel de la tablette au serveur de Linphone. Les appels sont chiffrés de bout en bout (ZRTP).
- **La caméra ne s'ouvre qu'après l'appui de l'enfant**, et seulement si le téléphone de l'appelant a été vérifié une première fois en personne.
- **L'interface de l'enfant fonctionne sans savoir lire** : photos, pictogrammes, couleurs et voix enregistrées. Des mots simples en gros les accompagnent pour l'aider à apprendre à lire, sans jamais porter seuls une information.
- **Aucun appel n'est enregistré.** Seul un historique court reste sur la tablette.
- **Coût :** environ 190 à 220 € une seule fois, puis rien chaque mois tant que la tablette reste chez le père.

---

## 2. Matériel et carte SIM

### 2.1 Achats

| Article | Prix indicatif | Remarque |
|---|---|---|
| Samsung Galaxy Tab A11 4G (SM-X135F, 4 Go et 64 Go) | 150 à 180 € en promotion | 8,7 pouces, 337 g, caméra avant 5 Mpx, bandes 4G B8, B20 et B28, 7 générations de mises à jour promises. Acheter neuve, chez un vendeur français. |
| Coque en mousse EVA avec poignée et béquille | 20 à 30 € | |
| Verre trempé | environ 10 € | |
| Cache coulissant pour la caméra avant | quelques euros | |

La 5G n'apporte rien : un appel vidéo à deux tient largement en 4G, et la 5G traverse encore moins bien les murs. Pas de tablette de secours au départ : la remise en service d'une tablette neuve prend une heure.

### 2.2 Carte SIM

- Elle ne sert que chez la mère, où il n'y a pas d'Internet. Chez le père, la tablette utilise le Wi-Fi.
- Les comptes Linphone ne demandent pas de numéro de téléphone : une ligne sans voix ni SMS conviendrait. Free n'en propose pas, donc le forfait Free à 2 €, avec l'option Booster pour les données, fera l'affaire.
- Elle est à ton nom, son code PIN est désactivé, et la tablette bloque elle-même les appels et SMS classiques.
- L'opérateur se choisit après un test à l'intérieur chez la mère, une fois qu'elle est informée.

---

## 3. Vue d'ensemble

```
   Tablette (chez le père ou chez la mère)            Téléphones des contacts
 ┌──────────────────────────────────────┐          ┌───────────────────────────┐
 │ Notre application Kotlin             │          │ Application Linphone      │
 │  - gestion de l'appareil (kiosque)   │   TLS    │ officielle, gratuite      │
 │  - interface de l'enfant             │ ◄──────► │  - iPhone : CallKit       │
 │  - règles d'appel, mode admin        │  sip.    │  - Android : FCM          │
 │  - linphone-sdk (appels)             │ linphone │  - config par QR code     │
 └──────────────────────────────────────┘   .org   └───────────────────────────┘
          ▲                                              ▲
          └──────── média chiffré de bout en bout (ZRTP) ┘
```

- La tablette reste connectée en permanence au serveur sip.linphone.org, en TLS, sans ouvrir aucun port.
- Les téléphones des contacts sont réveillés par les notifications que Belledonne envoie à son application officielle.
- Le son et l'image passent directement d'un appareil à l'autre quand c'est possible, sinon par le relais du serveur, toujours chiffrés par ZRTP.

---

## 4. Application de la tablette

### 4.1 Socle technique

- Kotlin 2.x, un seul module Gradle au départ, targetSdk 36.
- Jetpack Compose pour l'interface.
- linphone-sdk pour Android : dépôt Maven `https://download.linphone.org/maven_repository`, artefact `org.linphone:linphone-sdk-android`, version exacte épinglée. Licence AGPLv3 : gratuite tant que l'application n'est pas distribuée hors de la famille.
- Police Andika pour les mots affichés, conçue pour les lecteurs débutants.
- Aucune bibliothèque d'analyse ni de statistiques.

### 4.2 Kiosque et verrouillage

L'application est le gestionnaire de l'appareil. Elle démarre seule, reste au premier plan et bloque tout le reste. La liste complète des réglages, ce qu'il ne faut jamais faire et les réglages Samsung à couper sont dans `securite.md` (sections 3.5, 3.8 et 3.12). Les points clés :

- mode verrouillé sans aucune fonction système (`LOCK_TASK_FEATURE_NONE`, ou `SYSTEM_INFO` si l'indicateur de caméra d'Android s'affiche) ; le menu marche/arrêt n'est rendu que 2 minutes, depuis le mode administrateur, pour éteindre la tablette (`securite.md` 3.1) ;
- écran d'accueil permanent, démarrage direct sur l'application ;
- toutes les autres applications masquées, caméra et micro refusés à tous les autres paquets ;
- caméra coupée au niveau du système (`setCameraDisabled(true)`) et micro coupé (`DISALLOW_UNMUTE_MICROPHONE`) hors appel ;
- appels et SMS classiques bloqués (`DISALLOW_OUTGOING_CALLS`, `DISALLOW_SMS`, rejet automatique des appels entrants par un `CallScreeningService` qui tient le rôle `CALL_SCREENING`) ;
- jamais `DISALLOW_ADJUST_VOLUME`, `DISALLOW_INSTALL_APPS`, `DISALLOW_SHARE_LOCATION`, `DISALLOW_CAMERA_TOGGLE` ni `DISALLOW_MICROPHONE_TOGGLE`.

### 4.3 Moteur d'appel (linphone-sdk)

**Compte :** un compte sip.linphone.org pour la tablette, créé par e-mail sur une adresse dédiée que les deux parents connaîtront, avec un identifiant aléatoire et un mot de passe aléatoire de plus de 20 caractères.

**Connexion permanente :** un service de premier plan de type `systemExempted` (autorisé pour un gestionnaire d'appareil) maintient l'enregistrement TLS. Il démarre depuis l'activité d'accueil, jamais depuis `BOOT_COMPLETED`. Il se reconnecte à chaque changement de réseau. La tablette est exemptée de l'optimisation de batterie et reste sur son socle de charge.

**Réglages imposés :** ceux de la section 3.3 de `securite.md`, écrits en dur et vérifiés à chaque démarrage. Les points essentiels :
- ZRTP obligatoire ;
- jamais de suivi automatique d'un transfert, jamais de décroché automatique ;
- pas de média avant le décroché ;
- vidéo jamais acceptée automatiquement ;
- un seul appel à la fois ;
- TLS avec vérification du certificat ;
- messagerie, présence et conférence désactivées ;
- aucun port d'écoute (`LC_SIP_TRANSPORT_DONTBIND`).

**Liste blanche :** à l'arrivée d'un appel, l'application compare l'adresse SIP complète (identifiant@sip.linphone.org) à la liste. Un appelant inconnu est refusé avant la sonnerie, avec le même code qu'une tablette éteinte (480).

**Vérification de l'appareil (ZRTP) :** l'appel décroche avec tout coupé. Caméra, micro, haut-parleur et vidéo reçue ne s'ouvrent que si ZRTP confirme un appareil déjà vérifié en personne, sans incohérence de cache. Sinon, raccrochage en 10 secondes environ. Les noms d'API exacts (code de sécurité vérifié, indicateur d'incohérence de cache) sont à confirmer dans la version épinglée du SDK.

**Sonnerie :** une notification d'appel plein écran (`CallStyle.forIncomingCall`) vers l'activité du kiosque, déclarée avec `showWhenLocked` et `turnScreenOn`. Le prototype doit valider que l'écran se réveille, même après une longue veille.

**Réseau 4G :** le profil par défaut de sip.linphone.org n'a pas de serveur relais (TURN). Si les appels ne passent pas en 4G, on ajoute un relais : Cloudflare propose une offre gratuite, ou un petit serveur coturn coûte environ 4 € par mois.

**Vidéo :** caméra avant seulement, résolution limitée en 4G, changement de caméra impossible. La vidéo reste active quand la tablette quitte son socle (décision du 1er décembre 2026).

### 4.4 Interface de l'enfant

Chaque écran se comprend sans lire. Les mots en gros accompagnent les images, et la voix les prononce pendant qu'ils s'allument, pour relier le son et le mot écrit.

| Écran | Image | Mot affiché | Voix |
|---|---|---|---|
| Accueil | Jusqu'à six photos | Le prénom sous chaque photo : PAPA, MAMAN, MAMIE… | — |
| Confirmation | Grande photo, gros bouton vert, petit bouton retour | PAPA, et APPELER sur le bouton vert | « Tu veux appeler Papa ? », enregistrée par un parent |
| Appel sortant | La photo qui pulse | PAPA | Tonalité d'appel |
| Appel entrant | Grande photo de l'appelant, bouton vert et bouton rouge | PAPA | « Papa t'appelle ! » et la sonnerie |
| En appel | Grande vidéo de l'autre, petite vue de soi, gros pictogramme « caméra allumée », un seul gros bouton rouge | — | Avertissement avant la durée maximale |
| Pas de réponse | La photo | PAPA | « Papa n'a pas répondu, on réessaiera plus tard » |
| Contact indisponible (heures calmes) | Photo grisée avec une lune | DODO | « Papa dort, on l'appellera demain » |
| Pas de réseau | Nuage barré | — | « La tablette n'a pas de réseau » |
| Batterie faible | Prise électrique | — | « Branche-moi » |

- Les mots s'affichent en majuscules au départ. Un réglage du mode administrateur permet de passer aux minuscules, ou de couper les mots.
- Un seul geste : le simple appui. Pas d'appui long, pas de glissement.
- Pas de jeu de lecture : les mots restent présents « en passant », la tablette sert uniquement à appeler.

### 4.5 Règles d'appel

Toutes les règles sont appliquées par la tablette elle-même :

- **Heures d'appel par maison :** chaque parent règle les heures de sa période de garde, sieste et nuit comprises. Hors de ces heures, rien ne sonne et les photos sont grisées.
- **Pause locale :** un bouton dans le mode administrateur met les appels en pause (30 minutes, 1 heure, jusqu'à une heure précise).
- **Droits par contact :** peut appeler l'enfant, peut être appelé par l'enfant, ou les deux.
- **Limites :** durée maximale d'un appel (par exemple 20 minutes, avec un avertissement vocal), nombre de tentatives (par exemple 3 en 10 minutes vers le même contact), un seul appel à la fois.

### 4.6 Mode administrateur

On y accède par un geste caché suivi d'un code. Chaque parent a son propre code long, avec un délai croissant après chaque erreur.

Ce qu'on y fait :
- ajouter, modifier ou retirer un contact : adresse SIP, prénom, photo prise avec la tablette, deux annonces vocales enregistrées (« Tu veux appeler… ? » et « … t'appelle ! ») ;
- vérifier le téléphone d'un contact : un appel de vérification en face à face, où chacun lit le code ZRTP affiché, puis on marque l'appareil comme vérifié ;
- régler les heures d'appel, les durées et les limites ;
- activer la pause ;
- choisir l'affichage des mots (majuscules, minuscules, aucun) ;
- ajouter un réseau Wi-Fi ;
- consulter l'historique des appels et le journal d'administration ;
- approuver une mise à jour ;
- ouvrir le tableau de bord de confidentialité d'Android ;
- passer en mode maintenance (sortie temporaire du kiosque).

Toute modification qui élargit l'accès (nouveau contact, nouvelle vérification, nouvelles heures) demande l'accord du parent qui a l'enfant, une fois la mère administratrice. Les détails sont dans `securite.md`, section 3.10.

### 4.7 Mises à jour

- L'application télécharge chaque nouvelle version depuis les versions publiées du dépôt, ou on l'installe par câble.
- Elle affiche la version, les changements et l'empreinte, et ne s'installe qu'après le code du parent qui a l'enfant.
- L'installation est silencieuse (session `PackageInstaller`), dans un processus séparé.
- **Mode sans échec :** après 3 plantages en 10 minutes, l'application démarre une version minimale (image fixe, mode administrateur, installateur), pour qu'une mauvaise version ne bloque jamais la tablette.
- La clé de signature reste hors ligne, sur un support chiffré, avec deux sauvegardes. Si elle est perdue, il faut réinstaller la tablette.
- La vérification des développeurs qu'Android impose à partir de 2027 exige d'enregistrer le paquet : le compte gratuit de « distribution limitée » suffit, et l'installation par câble reste toujours possible.

---

## 5. Côté contacts : l'application Linphone

1. Le contact installe l'application Linphone depuis l'App Store ou Google Play. Elle est gratuite et disponible en français.
2. Il crée son compte sip.linphone.org dans l'application. La mère crée le sien elle-même, sur son propre téléphone.
3. Un parent lui fait scanner, en personne, un QR code de configuration à usage unique. Ce QR masque la messagerie, les réunions, les enregistrements et les réglages, et rend ZRTP obligatoire. Les clés exactes sont à vérifier sur la version de l'application.
4. Le parent ajoute l'adresse du contact sur la tablette, avec sa photo et ses annonces vocales.
5. Appel de vérification en face à face : chacun lit le code ZRTP, et le parent marque l'appareil comme vérifié sur la tablette.
6. Sur iPhone, créer une fiche « [Prénom] (tablette) » dans les contacts avec l'adresse de la tablette, et l'ajouter aux favoris, pour que les modes Concentration et Ne pas déranger laissent passer l'appel.
7. Un appel d'essai dans chaque sens.

Consignes à donner aux contacts : ne jamais ouvrir un lien `linphone-config:`, garder un verrouillage d'écran sur son téléphone, prévenir tout de suite en cas de perte, et ne jamais enregistrer un appel ni demander à voir la maison.

Sur un iPhone verrouillé, l'appel décroche d'abord en audio, et la vidéo arrive après le déverrouillage.

---

## 6. Déroulés

### 6.1 L'enfant appelle

1. Elle touche une photo active. L'écran de confirmation s'affiche et la voix demande « Tu veux appeler Papa ? ».
2. Elle touche le bouton vert. L'application vérifie les heures d'appel, la pause, les droits et la limite de tentatives.
3. L'application lance l'appel vers l'adresse SIP du contact. Caméra et micro restent coupés.
4. Le téléphone du contact sonne. Il décroche.
5. ZRTP s'établit. Si l'appareil est vérifié et sans incohérence, la tablette ouvre caméra et micro. Sinon, elle raccroche.
6. Fin par le bouton rouge, par l'autre côté ou par la durée maximale. Caméra et micro sont recoupés au niveau du système.
7. Sans réponse en 45 secondes, la tablette dit « Papa n'a pas répondu, on réessaiera plus tard ». Le contact voit un appel manqué dans Linphone.

### 6.2 Un contact appelle

1. Le contact appelle l'adresse de la tablette depuis Linphone.
2. La tablette vérifie la liste blanche, les heures d'appel, la pause et les droits. En cas de refus, l'appel est rejeté sans sonner.
3. La tablette se réveille et sonne, avec la photo, le prénom et « Papa t'appelle ! ».
4. Elle touche le bouton vert. Rien ne décroche jamais tout seul.
5. ZRTP s'établit, puis la caméra et le micro s'ouvrent si l'appareil est vérifié.
6. Bouton rouge ou 45 secondes sans réponse : l'appel est refusé ou manqué.

### 6.3 Autres situations

- **Occupé :** un second appelant reçoit le signal « occupé ».
- **Appelant inconnu :** refusé avant la sonnerie, comme si la tablette était éteinte.
- **Téléphone d'un contact non vérifié** (nouveau téléphone, réinstallation) : la tablette sonne, mais raccroche sans ouvrir caméra ni micro, et l'inscrit au journal. Il faut refaire la vérification en personne.
- **Tablette perdue ou volée :** changer tout de suite le mot de passe du compte SIP de la tablette, prévenir les contacts, puis vérifier en personne la nouvelle tablette. Rien n'est stocké sur la tablette en dehors des contacts, des photos et des annonces.

---

## 7. Données stockées

Tout reste sur la tablette, dans le stockage chiffré d'Android :
- la liste des contacts, leurs photos et leurs annonces vocales ;
- les réglages et les heures d'appel ;
- un historique des appels court (qui, quand, combien de temps) ;
- le journal d'administration, en ajout seul.

Jamais d'enregistrement d'appel, de capture vidéo, d'adresse IP, de nom de réseau Wi-Fi ni d'identifiant d'antenne. Belledonne, qui exploite sip.linphone.org, voit qui appelle la tablette et quand : c'est un opérateur neutre, mais il faut le savoir.

---

## 8. Gouvernance à deux parents

Le détail est dans `securite.md`, section 5. En résumé :

- la tablette n'entre pas chez la mère avant son accord écrit et la recette commune des tests ;
- chacun a son code, et le parent qui a l'enfant approuve tout élargissement et toute mise à jour chez lui ;
- chaque maison détient ses contrôles physiques : emplacement, arrêt, cache de la caméra, carte SIM ;
- le code source est consultable, et la mère peut le faire relire par quelqu'un qu'elle choisit ;
- les mêmes règles s'appliquent dans les deux maisons.

---

## 9. Géolocalisation

Elle est reportée. Elle demande un canal à distance que cette version n'a pas, et elle ne peut fonctionner chez la mère qu'avec son accord écrit ou une décision du juge. On la construira après l'accord de la mère et l'avis d'un avocat, selon les règles déjà définies : pendant la propre garde du parent qui demande, une position à la demande, un indicateur visible, chaque demande notifiée à l'autre parent, effacement après 7 jours.

---

## 10. Mise en service d'une tablette

1. Mettre la SIM dans un téléphone, désactiver son code PIN, puis l'insérer dans la tablette éteinte. Cette étape est facultative tant que la tablette reste en Wi-Fi.
2. Allumer la tablette et la réinitialiser si elle a déjà servi. Ne se connecter à aucun compte Google ni Samsung.
3. Avant tout verrouillage, couper dans les réglages Samsung l'appel d'urgence SOS, les messages SOS, les panneaux Edge, la barre des tâches, les options multi-fenêtres et le raccourci d'accessibilité des touches de volume.
4. Activer les options de développement et le débogage USB.
5. Installer l'application par câble (`adb install`), puis la déclarer gestionnaire de l'appareil (`adb shell dpm set-device-owner <paquet>/.admin.KidDeviceAdminReceiver`). Plus tard, un QR code de provisionnement remplacera cette étape.
6. Au premier lancement, l'application applique toutes les règles. Le parent crée son code administrateur et saisit le compte SIP de la tablette.
7. Ajouter les contacts, leurs photos et leurs annonces, puis faire les vérifications en face à face.
8. Passer les tests de `securite.md` (section 6).
9. Mettre la coque, le cache de la caméra et le verre trempé, et poser la tablette sur son socle dans la pièce commune.

---

## 11. Organisation du dépôt

```
tablette/
├─ CLAUDE.md               règles du projet
├─ android/                application Kotlin, module :app
│  └─ app/src/main/java/<paquet>/
│     ├─ admin/            gestionnaire de l'appareil, règles, intégrité
│     ├─ kiosk/            activité d'accueil, démarrage, mode maintenance
│     ├─ call/             linphone-sdk, connexion, liste blanche, vérification ZRTP, sonnerie
│     ├─ rules/            heures d'appel, pause, limites
│     ├─ ui/               accueil, confirmation, sonnerie, appel, écrans d'état
│     ├─ settings/         mode administrateur, contacts, enregistrement des annonces
│     ├─ update/           mises à jour et mode sans échec
│     └─ storage/          contacts, réglages, historique, journal
├─ provisioning/           modèle XML de configuration des contacts
├─ docs/                   architecture, sécurité, guide famille, charte, présentation pour la mère
└─ tools/                  publication des versions, vérification de la configuration
```

**Règles à écrire dans CLAUDE.md :**
- les appels interdits des sections 3.8 et 3.12 de `securite.md` (et 4.2 ci-dessus) ;
- les réglages Linphone imposés de la section 3.3, et l'interdiction de copier le code de l'application officielle linphone-android ;
- jamais de décroché automatique, caméra et micro seulement après l'appui ;
- aucun texte qui porte seul une information sur l'écran de l'enfant ;
- aucun enregistrement, aucune adresse IP, aucun nom de Wi-Fi dans les données ;
- ne jamais lancer l'assistant en mode d'approbation automatique.

---

## 12. Plan par étapes

### Étape 0 : test gratuit, avant même d'acheter la tablette

Installer Linphone sur ton iPhone et sur un autre appareil (un téléphone Android emprunté, ou Linphone sur un ordinateur). Créer deux comptes sip.linphone.org et vérifier trois choses :
- ton iPhone sonne quand il est verrouillé et que Linphone est fermé ;
- la vidéo passe dans les deux sens ;
- la vérification ZRTP s'affiche.

Si ton iPhone ne sonne pas de façon fiable, on revient à Signal avant d'avoir dépensé quoi que ce soit.

### Étape 1 : prototype, une semaine après l'achat

Une application minimale sur la tablette, avec cinq tests qui décident de la suite :
1. La tablette reste connectée et sonne après 8 heures de veille, écran éteint, débranchée puis branchée.
2. Ton iPhone sonne quand la tablette l'appelle, et la tablette sonne quand tu l'appelles.
3. Un appel passe en 4G, en partageant la connexion de ton téléphone ou avec la carte SIM.
4. Le kiosque tient : redémarrage, boutons, gestes depuis les bords.
5. La caméra reste fermée tant que l'appareil appelant n'est pas vérifié.

### Étape 2 : première version, environ 3 à 5 semaines

Le kiosque complet, l'interface de l'enfant avec les mots en gros, le mode administrateur, les règles d'appel, la configuration des contacts. Utilisation chez toi, en Wi-Fi.

### Étape 3 : sécurité, environ 2 semaines

Les mesures et les tests T0 à T17 de `securite.md`, la mise à jour approuvée par code et le mode sans échec.

### Étape 4 : présentation à la mère

Au plus tôt, dès que les appels fonctionnent, parce que ta fille en parlera chez elle. La mère crée son compte, choisit ses règles, puis vous faites la recette commune (test T18). Choix de l'opérateur après un test à l'intérieur chez elle.

### Étape 5 : plus tard, si besoin

- Séparer l'application en deux (gestion de l'appareil d'un côté, appels de l'autre).
- Un serveur SIP privé, administré à deux ou par un tiers neutre.
- Une alerte « tablette hors ligne » envoyée aux deux parents.
- La géolocalisation, dans les conditions de la section 9.

---

## 13. Coûts

| Poste | Coût |
|---|---|
| Tablette, coque, verre trempé, cache de caméra | environ 190 à 220 €, une fois |
| Comptes sip.linphone.org, application Linphone, linphone-sdk | 0 € |
| Abonnement Apple ou Google | 0 € |
| Chez le père, en Wi-Fi | 0 € par mois |
| Chez la mère, forfait SIM | environ 5 à 8 € par mois |
| Relais réseau pour la 4G, seulement si nécessaire | 0 € (Cloudflare) ou environ 4 € par mois (coturn) |

---

## 14. Risques principaux

- **Service gratuit sans garantie :** Belledonne peut changer les règles de sip.linphone.org. Les solutions de repli sont l'offre payante linphone.pro, un serveur privé (mais l'iPhone ne sonnerait plus avec l'application officielle), ou Signal.
- **La sonnerie de la tablette** dépend d'une connexion permanente, que la gestion de batterie de Samsung peut couper. Le prototype le vérifie, et le socle de charge réduit le risque.
- **Les appels en 4G** peuvent nécessiter un relais réseau.
- **Notre propre code**, écrit avec un assistant IA, reste le risque technique principal. Les réglages imposés et les tests le maîtrisent.
- **La confiance entre les parents :** voir la section 8 et `securite.md`.
- **L'installation chez les grands-parents** demande un peu d'accompagnement : création du compte, QR code et vérification en personne.

---

## 15. Décisions et vérifications en attente

**Décisions qui te reviennent :**
1. La première liste de contacts (six au maximum) et les droits de chacun.
2. Les heures d'appel, la durée maximale et la limite de tentatives à proposer à la mère.
3. Qui enregistre les annonces vocales : toi (recommandé), ou chaque contact.
4. Le moment où tu présentes le projet à la mère.

**Points à vérifier :**
- la sonnerie de Linphone sur ton iPhone verrouillé (étape 0) ;
- la stabilité de la connexion de la tablette et le réveil de l'écran (étape 1) ;
- les appels en 4G et le besoin d'un relais ;
- les noms d'API ZRTP dans la version épinglée de linphone-sdk ;
- les clés exactes du QR de configuration de l'application Linphone ;
- l'affichage de l'indicateur de caméra d'Android en mode verrouillé ;
- l'efficacité de `DISALLOW_UNMUTE_MICROPHONE` sur un appel VoIP ;
- les conditions d'utilisation actuelles de sip.linphone.org, y compris un éventuel âge minimum.
