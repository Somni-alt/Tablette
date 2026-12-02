# Sécurité de la tablette d'appels (version Signal)

Relecture de sécurité adverse du 30 novembre 2026, adaptée le 2 décembre 2026 au passage à Signal. Trois angles d'attaque ont été étudiés : un inconnu sur Internet, une personne de confiance (contact, fournisseur, développeur, parents), et la tablette elle-même. Ce document liste les mesures obligatoires et les tests à passer avant toute utilisation. La numérotation des sections 3.1 à 3.14 reste celle de la version Linphone, parce que le code y renvoie.

---

## 1. Le verdict

- **Contre un inconnu, le risque devient faible une fois le système durci.** Personne ne peut trouver la tablette par son numéro, Signal raccroche lui-même les appelants qu'il ne connaît pas, et notre application refuse tous ceux qui ne sont pas des parents approuvés. La tablette peut être plus sûre qu'un smartphone de parent avec WhatsApp qui traîne dans la maison, et beaucoup plus sûre qu'une montre connectée pour enfant.
- **En l'état du plan, elle n'est pas encore sûre.** La panne la plus probable viendrait de la jonction entre notre code et Signal : un point d'entrée non documenté qui change, un bouton de l'écran d'appel de Signal qui mène ailleurs, un retour à notre écran qui échoue. Les verrous du système sur la caméra et le micro limitent les dégâts de ces pannes.
- **La fuite la plus probable n'est pas un piratage.** Un enfant de 4 ans emportera la tablette dans la salle de bain ou dans sa chambre, ou un proche demandera « montre-moi la maison ».
- **Entre les deux parents, la confiance n'existe pas encore.** Celui qui écrit le code et pousse les mises à jour de notre application pourrait, en théorie, allumer la caméra. La mère n'a aujourd'hui aucun moyen de le vérifier.

---

## 2. Ce qu'un inconnu devrait franchir pour voir à travers la caméra

1. **Il doit trouver le compte Signal de la tablette.** Personne ne peut la trouver par son numéro, et elle n'a pas de nom d'utilisateur. Seuls les parents, à qui elle a écrit en premier, peuvent la joindre, ainsi que les membres d'un groupe où quelqu'un l'aurait ajoutée par erreur.
2. **Signal doit l'accepter sur la tablette.** Signal raccroche lui-même tout appelant qui n'est ni un contact du carnet d'adresses ni une discussion acceptée.
3. **Il doit passer notre liste blanche.** Notre application refuse, avant toute sonnerie, les appelants qui ne sont pas des contacts approuvés et tous les appels de groupe. Il faudrait donc voler le compte Signal d'un parent, ce que le verrouillage de l'inscription empêche sans son code PIN.
4. **Il doit obtenir l'appui de l'enfant** sur le bouton vert. La tablette sonne fort, ce qui alerte les adultes, et les heures d'appel de chaque maison limitent les moments où elle peut sonner.
5. **Il doit franchir les verrous du système Android.** La caméra et le micro sont coupés au niveau du système pour toutes les applications, Signal compris, et rouverts seulement après l'appui.
6. **Il doit franchir les protections physiques** : cache sur la caméra, tablette éteinte hors des heures d'appel, socle dans une pièce commune. C'est la seule couche qui protège aussi contre un bug, une mise à jour malveillante, le système de Samsung ou la puce réseau.

**Réserve honnête.** Le code qui traite les données venues du réseau vit désormais dans Signal, une autre application qui n'a pas les droits du gestionnaire de l'appareil. Une faille d'exécution de code dans Signal donnerait le contrôle de Signal, pas celui de la tablette, et les verrous du système tiendraient hors appel. Des failles des bibliothèques vidéo utilisées par WebRTC ont déjà été exploitées dans des navigateurs ; Signal les corrige vite, et la tablette installe ses mises à jour chaque jour. Notre application lit encore les notifications de Signal et télécharge ses mises à jour, mais ces données viennent de Signal et de signal.org, pas d'un inconnu.

---

## 3. Mesures obligatoires

### 3.1 Installation physique (20 à 40 €, une heure)

- Un socle lesté ou une station de charge se trouve dans une pièce commune, jamais dans une chambre ni une salle de bain, et cadre une vue neutre.
- Un cache coulissant couvre la caméra avant.
- La tablette reste éteinte en dehors des heures d'appel. Le micro ne se couvre pas : l'arrêt est la seule protection sûre du micro.
- Chaque maison décide où vit la tablette chez elle, et peut l'éteindre.

### 3.2 Accord écrit de la mère avant toute installation chez elle

Une charte courte fixe les règles : aucun enregistrement, ne jamais demander à l'enfant de montrer la maison ni qui est présent, heures d'appel par maison, règles d'approbation des contacts et des mises à jour. L'idéal est de l'intégrer à une convention parentale homologuée par le juge aux affaires familiales.

Capter en secret l'image, la voix ou la position de quelqu'un chez lui est un délit (article 226-1 du Code pénal : un an de prison et 45 000 € d'amende, deux ans et 60 000 € entre conjoints, concubins ou partenaires de PACS). L'application de la peine aggravée aux anciens partenaires n'est pas confirmée et reste à vérifier sur Légifrance. La transparence protège aussi le père contre toute accusation.

### 3.3 Réglages de Signal sur la tablette

Signal n'offre aucun moyen d'imposer ses réglages depuis une autre application. Un parent les applique donc à la main pendant le mode inscription Signal (section 3.17), les revérifie au test T0 et à chaque passage dans ce mode. L'écran « Signal » du mode administrateur rappelle la liste. Les noms des menus peuvent changer d'une version de Signal à l'autre.

| Réglage | Valeur | Risque évité |
|---|---|---|
| Qui peut voir mon numéro | Personne | Le numéro de la carte SIM apparaîtrait à toute personne en discussion avec la tablette |
| Qui peut me trouver par mon numéro | Personne | Toute personne qui connaît le numéro pourrait contacter la tablette |
| Nom d'utilisateur | aucun | Un nom d'utilisateur ouvrirait un autre moyen de joindre la tablette |
| Code PIN Signal et verrouillage de l'inscription | activés, avec un code long connu des deux parents | Une copie de la carte SIM permettrait de réinscrire le numéro ailleurs et de prendre le compte |
| Rappels du code PIN | désactivés | Signal demanderait son code PIN à l'enfant |
| Stories | désactivées | Des contenus s'afficheraient hors appel |
| Notifications des messages | désactivées, notifications des appels activées | Un message s'afficherait sur l'écran de l'enfant |
| Toujours relayer les appels | activé | Un appelant apprendrait l'adresse IP de la maison |
| Messages éphémères par défaut | activés, 1 jour | Des messages s'accumuleraient dans la base de Signal |
| Appareils reliés | aucun | Un ordinateur relié recevrait les appels et les messages de la tablette |
| Groupes | aucun | Les appels de groupe contournent le filtre de Signal |
| Sauvegardes des discussions | désactivées | Une copie des données de Signal sortirait de la tablette |

La tablette écrit un seul message à chaque parent, lors de la mise en service, pour que le parent accepte la discussion. Elle n'envoie ensuite plus aucun message.

### 3.4 Comptes Signal des parents et numéros de sécurité

- Chaque parent active le code PIN Signal et le verrouillage de l'inscription. Sans eux, quelqu'un qui obtiendrait une copie de sa carte SIM pourrait réinscrire son numéro et appeler la tablette à sa place, puisque notre liste blanche repose sur le numéro.
- Chaque parent laisse « Qui peut me trouver par mon numéro » sur « Tout le monde », pour que la tablette le trouve.
- Chaque parent garde un verrouillage d'écran sur son téléphone, et active de préférence le verrouillage de l'écran de Signal.
- Personne n'ajoute la tablette à un groupe ni ne lui envoie de messages.
- Les numéros de sécurité se vérifient une fois, en personne, dans Signal : chacun lit le code QR de l'autre, puis le marque comme vérifié. Signal signale ensuite tout changement, qu'il vienne d'un nouveau téléphone, d'une réinstallation ou d'un attaquant, et il faut alors refaire la vérification en personne.

Notre application ne peut pas lire l'état de vérification de Signal, qui ne l'expose pas. Contrairement à la version Linphone, l'ouverture de la caméra ne dépend donc pas d'une vérification en personne. Le verrouillage de l'inscription sur chaque compte remplace cette garantie : il lie le numéro d'un parent à son téléphone. Le comportement de la tablette après un changement de numéro de sécurité reste à observer (test T9).

### 3.5 Verrous du système Android, tenus par le gestionnaire de l'appareil

- Par défaut, `setCameraDisabled(true)` et la restriction `DISALLOW_UNMUTE_MICROPHONE` coupent la caméra et le micro pour toutes les applications, Signal compris.
- Les deux verrous se lèvent seulement juste après l'appui de l'enfant sur un bouton vert, avant que notre application demande à Signal de lancer ou de décrocher l'appel.
- Ils reviennent sur toutes les fins d'appel (disparition des notifications d'appel de Signal, refus, raccrochage), à chaque délai dépassé (15 secondes sans appel Signal après un lancement, 20 secondes sans connexion après la réponse, fin de la sonnerie, durée maximale), à l'arrêt du moteur d'appel, en mode inscription Signal et en maintenance, dans `onDestroy` et dans le gestionnaire d'exceptions.
- Notre application ne demande plus ni `CAMERA` ni `RECORD_AUDIO`. Signal est le seul paquet qui garde ces permissions ; elles sont refusées à tous les autres.
- Un chien de garde (`CameraManager.AvailabilityCallback` et `AudioManager.registerAudioRecordingCallback`) coupe l'appel, remet les verrous et inscrit un événement visible des deux parents si une caméra s'ouvre, ou si un micro non coupé enregistre, en dehors d'un appel autorisé. Il tolère une capture audio pendant que le système coupe le micro, parce qu'elle n'enregistre que du silence : Signal peut préparer son audio pendant la sonnerie.
- Il faut vérifier sur la Tab A11 que `DISALLOW_UNMUTE_MICROPHONE` rend bien muette la capture de Signal (test T3).

### 3.6 Jamais de décroché automatique, refus avant la sonnerie

- Notre application envoie l'action « répondre » de Signal seulement quand l'enfant touche le bouton vert de notre écran de sonnerie, et seulement après avoir levé les verrous.
- Les appels sortants partent seulement d'un appui de l'enfant, vers la ligne « appel vidéo » d'un contact approuvé. Aucun appel ne part par programme, et aucun appel n'est relancé automatiquement.
- Un appelant inconnu, un appel de groupe, un contact qui n'a pas le droit d'appeler ou un appel que les règles refusent reçoit tout de suite l'action « refuser » de Signal, avant que notre écran sonne. Un second appel est refusé pendant un appel.
- Un appel Signal que notre application n'a ni lancé ni accepté, par exemple un appel décroché sur l'écran de sonnerie de Signal, est raccroché tout de suite et inscrit au journal.
- L'application reconnaît l'appelant par son seul numéro au format E.164 (adresse `tel:` de la personne, ou numéros de la fiche du carnet d'adresses), jamais par son nom (`REQUIRE_PHONE_IDENTITY`). La fiche doit porter un seul numéro : une fiche fusionnée avec un second numéro (ancien numéro d'un parent, contact de la carte SIM du même nom) est refusée. Chaque mise à jour de la notification de sonnerie est identifiée de nouveau, parce que Signal réutilise le même identifiant pour toutes les sonneries, et le bouton vert ne décroche que si la sonnerie de Signal montre encore ce contact au moment de l'appui. Pendant un appel, une notification d'appel de Signal qui montre quelqu'un d'autre fait raccrocher. Deux contacts ne peuvent pas porter le même nom, et un changement de nom compte comme un élargissement d'accès (section 3.10).
- Une machine à états sans dépendance à Android prend toutes ces décisions, et des tests unitaires vérifient ses règles : les verrous se lèvent seulement après l'appui de l'enfant, toujours en premier, et ils reviennent à chaque fin d'appel.

### 3.7 Caméra avant et heures d'appel

Décision du 1er décembre 2026 : la vidéo reste active quand la tablette quitte son socle, et ta fille peut se déplacer avec pendant un appel.

- Signal démarre l'appel avec la caméra avant. Son écran d'appel permet pourtant de passer à la caméra arrière, et notre application ne peut pas retirer ce bouton.
- Chaque maison règle les heures d'appel de sa période de garde et dispose d'un bouton « pause » local.
- La charte demande aux appelants de ne pas faire visiter la maison, de ne pas demander la caméra arrière, et de raccrocher si l'enfant entre dans une salle de bain.

### 3.8 Rétablir les signaux que notre application ne contrôle pas

- Il faut activer `LOCK_TASK_FEATURE_SYSTEM_INFO` et vérifier sur la tablette si le point vert d'Android (caméra ou micro actifs) apparaît en mode verrouillé. Ce n'est pas confirmé.
- L'application ne pose jamais `DISALLOW_CAMERA_TOGGLE` ni `DISALLOW_MICROPHONE_TOGGLE` : ces restrictions empêchent de bloquer les capteurs, ce qui va à l'inverse du but recherché.
- Le tableau de bord de confidentialité d'Android reste accessible depuis le mode administrateur, et les deux parents le consultent ensemble tous les mois.

### 3.9 Pas de mise à jour silencieuse de notre application chez l'autre parent

- La tablette prépare chaque mise à jour de notre application et affiche sa version, ses changements et son empreinte.
- Elle ne l'installe qu'après le code du parent qui a l'enfant, idéalement après un délai.
- Le code source est publié dans un dépôt avec des versions étiquetées.
- La clé de signature reste hors ligne sur un jeton matériel.
- Si la mère le souhaite, un relecteur indépendant de son choix reconstruit l'application à partir du code et compare le résultat (build reproductible).

Les mises à jour automatiques de Signal (section 3.16) n'entrent pas dans cette règle. Elles n'apportent que le code de Signal, signé par Signal, et le père ne peut rien faire passer par ce chemin.

### 3.10 Gouvernance de l'administration

- Chaque parent a son propre code long, avec un délai croissant après chaque erreur, saisi derrière un geste caché.
- Un journal d'administration en ajout seul s'affiche à l'écran.
- Toute modification qui élargit l'accès (nouveau contact, nouveau numéro, nouveau nom, droit ajouté, heures ou limites plus larges) exige l'accord local du parent hôte : les deux codes, ou plus tard le code hôte plus un délai de 24 à 72 heures avec un bandeau à l'écran.
- Le mode inscription Signal demande un code parent, et le journal note chaque ouverture et chaque fermeture.
- Un éventuel canal à distance ne pourra que retirer (supprimer un contact, bloquer les appels), jamais ajouter ni activer.

### 3.11 Comptes et identifiants

- Le code PIN Signal de la tablette est long et aléatoire (Signal accepte un code alphanumérique). Les deux parents le connaissent et le gardent sur papier ; il n'apparaît jamais dans le dépôt, dans le code ni dans un message.
- La ligne de la carte SIM est au nom du père, et son espace client chez l'opérateur reste protégé par un mot de passe long.
- La mère crée et configure elle-même son compte Signal et son téléphone.
- Aucun appareil n'est relié au compte Signal de la tablette.
- Le code PIN de la carte SIM est désactivé, pour que la tablette redémarre seule. En cas de vol, la ligne se suspend depuis l'espace client, et le verrouillage de l'inscription empêche le voleur d'inscrire Signal avec cette carte.

### 3.12 Supprimer toute autre caméra, tout autre micro et toute échappatoire

- L'application masque Appareil photo, Galerie, Dictaphone, Messages, Bixby et le réveil vocal, toute application Google, les navigateurs et les magasins d'applications.
- Elle refuse CAMERA et RECORD_AUDIO à tous les paquets sauf Signal.
- L'appel d'urgence SOS et les messages SOS, qui peuvent joindre photos et sons, sont désactivés.
- La ligne reçoit les appels et les SMS, parce que Signal en a besoin pour son inscription. Le rôle de filtrage des appels rejette donc tous les appels téléphoniques entrants, et `DISALLOW_SMS` et `DISALLOW_OUTGOING_CALLS` bloquent le reste, sauf pendant le mode inscription Signal. Android ne consulte pas ce filtre pour les numéros du carnet d'adresses, donc pour les parents : l'application refuse leurs appels téléphoniques elle-même (`kiosk/SimCallBlocker.kt`, permission `ANSWER_PHONE_CALLS`), sauf pendant un appel Signal.
- L'application pose `DISALLOW_CELLULAR_2G`, coupe Bluetooth et NFC, et coupe les données USB quand `canUsbDataSignalingBeDisabled()` le permet.
- Elle vide la liste des services d'accessibilité autorisés (`setPermittedAccessibilityServices`) et pose `DISALLOW_SYSTEM_ERROR_DIALOGS`. La restriction `DISALLOW_CREATE_WINDOWS` reste à poser : il faut d'abord vérifier qu'elle laisse fonctionner le retour à notre écran, qui s'appuie sur l'autorisation de superposition.
- Nos activités sont déclarées avec `resizeableActivity=false` et sans image dans l'image.

Des contournements de kiosque récents existent sur les tablettes Samsung : CVE-2025-21032 (One UI Home, corrigée en septembre 2025), CVE-2026-21009 (épinglage d'application, avril 2026), CVE-2025-26428 (LockTaskController, mai 2025). Le kiosque est une barrière d'interface ; les restrictions du gestionnaire forment la vraie frontière.

### 3.13 Ne rien stocker et prévoir la perte

- L'application n'enregistre aucun appel ni aucune image, n'écrit aucun fichier de journal dans les versions finales, garde un historique très court qui désigne les contacts par leur identifiant, et pose `FLAG_SECURE` et `setScreenCaptureDisabled`.
- Les journaux ne contiennent jamais de numéro de téléphone, de code ni le texte d'une notification.
- Les notifications de messages de Signal disparaissent sans être lues, et les messages éphémères vident la base de Signal.
- En cas de perte, il faut suspendre la ligne, demander une nouvelle carte SIM avec le même numéro, inscrire Signal sur la nouvelle tablette avec le code PIN Signal (ce qui déconnecte l'ancienne), prévenir les parents, puis vérifier en personne les nouveaux numéros de sécurité.

### 3.14 Mises à jour du système et chaîne d'approvisionnement

- Les mises à jour du système s'installent automatiquement la nuit.
- Une alerte s'affiche si le niveau de correctif de sécurité a plus de 90 jours.
- Les dépendances restent épinglées, la vérification des dépendances Gradle est activée, et aucune dépendance nouvelle n'entre dans le projet.
- Personne ne lance l'assistant IA en mode d'approbation automatique.
- Des règles de CI feront échouer la compilation sur les motifs interdits : levée des verrous en dehors des deux appuis de l'enfant, action « répondre » de Signal envoyée ailleurs qu'après la réponse de l'enfant, `setCameraDisabled` hors de `DevicePolicyMediaGuard`, restrictions interdites, `ServerSocket`.
- Comme Signal se met à jour seul, il faut suivre ses notes de version et rejouer les tests T5, T10 et T11 au moins une fois par mois, et après toute anomalie du journal.

### 3.15 Écran d'appel de Signal et retour au premier plan

- Le mode verrouillé admet seulement notre application et Signal. L'écran principal de Signal, ses conversations et ses réglages ne doivent jamais apparaître devant l'enfant.
- Après chaque appel, quand toutes les notifications d'appel de Signal ont disparu, notre application remet les verrous, puis ramène son écran au premier plan, avec deux nouvelles tentatives dans les 2 secondes. Elle s'appuie pour cela sur l'autorisation de superposition, donnée par câble.
- Hors appel, un chien de garde ramène notre écran si Signal reste au premier plan plus de 2 secondes. Pendant un appel, il ne tolère que l'écran d'appel de Signal : une conversation, la liste des discussions ou les réglages de Signal font rouvrir l'écran d'appel, puis, à défaut, notre écran d'appel avec son bouton rouge. Il a besoin de l'accès aux statistiques d'utilisation.
- Sans écouteur de notifications connecté, ou sans l'autorisation de superposition qui ramène notre écran, aucun appel n'est lancé ni décroché. Si l'écouteur se déconnecte pendant un appel et ne revient pas en 30 secondes, l'appel est coupé et les verrous reviennent.
- Si l'écran de sonnerie de Signal s'affiche (tablette en veille), notre écran doit passer devant. Un appel décroché sur l'écran de Signal est raccroché (section 3.6).
- Après chaque mise à jour importante de Signal, et au moins une fois par mois, un parent passe en revue l'écran d'appel de Signal (test T11) : chaque bouton, la flèche de retour, le nom du contact, le geste retour et l'écran « numéro de sécurité modifié ». Aucun ne doit mener aux conversations, aux réglages, à l'appareil photo ou à la galerie. Un bouton qui y mène pendant un appel est un défaut à corriger avant toute utilisation.

### 3.16 Mises à jour de Signal vérifiées

- La première installation se fait par câble, après avoir comparé le certificat de l'APK (`apksigner verify --print-certs`) à l'empreinte publiée sur signal.org/android/apk. À la date de ce document, l'empreinte annoncée est `29:F3:4E:5F:27:F2:11:B4:24:BC:5B:F9:D6:71:62:C0:EA:FB:A2:DA:35:AF:35:C1:64:16:FC:44:62:76:BA:26`, qu'il faut revérifier sur cette page avant de s'y fier.
- La tablette se met ensuite à jour seule, une fois par jour, à partir de `https://updates.signal.org/android/latest.json` uniquement, avec un téléchargement en HTTPS.
- Elle vérifie l'empreinte SHA-256 annoncée, puis exige que le certificat de signature de l'APK soit identique à celui du Signal installé : la confiance ne vient jamais du réseau.
- Elle refuse toute version égale ou plus ancienne, et n'installe jamais Signal s'il est absent.
- Elle installe sans écran, par une session `PackageInstaller`, et efface le fichier téléchargé dans tous les cas.
- Elle affiche une alerte dans l'écran « Signal » si la version installée a plus de 60 jours ou si une installation a échoué, bien avant l'expiration à 90 jours.
- L'application ne pose jamais `DISALLOW_INSTALL_APPS`, qui bloquerait ces mises à jour.

Même un Signal piégé ne pourrait pas ouvrir la caméra hors appel, puisque les verrous du système valent aussi pour lui.

### 3.17 Mode inscription Signal limité dans le temps

- Le mode s'ouvre seulement depuis le mode administrateur, avec un code parent, et seulement si Signal est installé.
- La tablette sort du mode verrouillé, autorise les SMS et laisse passer les appels téléphoniques entrants, puis ouvre Signal. Rien ne décroche ces appels à la place d'un adulte.
- Le mode s'arrête quand le parent revient à notre application, et au plus tard après 15 minutes, même si notre processus redémarre entre-temps. Une fenêtre illisible, expirée ou plus longue que 15 minutes (horloge reculée) compte comme fermée.
- À la fermeture, `DISALLOW_SMS` revient, le rejet des appels téléphoniques reprend et le kiosque se reverrouille.
- La caméra et le micro restent verrouillés pendant tout le mode.
- Personne ne laisse la tablette sans surveillance pendant ce mode, et personne n'allonge sa durée dans le code.

### 3.18 Phase 2, avant de s'y fier sur la durée

- **Séparer notre application en deux.** Une application minimale gérerait l'appareil sans jamais traiter de données externes, et une seconde piloterait Signal et téléchargerait ses mises à jour. C'est moins urgent qu'avec Linphone, puisque Signal traite déjà les données du réseau dans sa propre application.
- **Rendre obligatoire l'empreinte publiée par Signal**, une fois vérifiée sur signal.org, en plus de la comparaison avec le Signal installé.
- **Envoyer une alerte « tablette hors ligne »** aux deux parents, sans ouvrir de canal de commande vers la tablette.

---

## 4. Risques résiduels

| Risque | Probabilité | Gravité | Ce qui le réduit |
|---|---|---|---|
| L'enfant emporte la tablette dans une chambre ou une salle de bain, un proche demande à voir la maison ou la caméra arrière, ou l'appel est filmé par l'enregistreur d'écran du téléphone distant | Élevée (la vidéo reste active hors du socle, décision du 1er décembre 2026) | Élevée | Charte et consignes aux appelants, heures d'appel, pause locale, journal visible des deux parents |
| Un bug de notre code lève les verrous de la caméra ou du micro sans appui | Faible après les mesures | Élevée | Sections 3.5 et 3.6, machine à états testée, tests T1 à T3, T5 et T10 rejoués après chaque mise à jour |
| Une mise à jour de Signal casse le lancement des appels, la lecture des notifications ou le retour à notre écran | Moyenne sur la durée | Moyenne : plus d'appel, ou l'enfant reste devant un écran de Signal | Écran « Signal », issue « Signal indisponible », chien de garde, tests T5, T10 et T11 chaque mois |
| Un bouton de l'écran d'appel de Signal mène l'enfant vers une conversation, l'appareil photo de Signal ou ses réglages | Moyenne tant que l'audit n'est pas fait | Moyenne | Audit T11, chien de garde, mode verrouillé limité à Signal |
| Un parent abuse de ses droits pour regarder chez l'autre, ou l'autre le craint | Faible pour l'abus, moyenne pour la méfiance | Critique | Sections 3.2, 3.8, 3.9 et 3.10, contrôles physiques détenus par chaque maison |
| Le téléphone d'un parent est volé déverrouillé, et le voleur appelle la tablette | Faible | Élevée pendant l'appel | Appui de l'enfant, heures d'appel, retrait rapide du contact, verrouillage d'écran du téléphone et de Signal |
| Le numéro d'un parent est réinscrit ailleurs (copie de sa carte SIM) | Faible avec le verrouillage de l'inscription, moyenne sans | Élevée | Verrouillage de l'inscription obligatoire, numéro de sécurité vérifié, test T9 |
| Contournement du kiosque par l'enfant, un visiteur ou un voleur, dans un délai de correctif pouvant atteindre trois mois | Moyenne | Faible à moyenne si les restrictions tiennent | Restrictions comme vraie frontière, mises à jour automatiques, test T12 après chaque mise à jour |
| La tablette est ajoutée à un groupe, et un appel de groupe arrive | Faible | Faible : l'appel est refusé | Refus automatique des appels de groupe, consignes aux parents, test T6 |
| Chaîne d'approvisionnement : outil IA, dépendance ou machine de développement compromis produisant une mise à jour piégée de notre application | Faible | Critique | Dépendances épinglées, pas d'approbation automatique, clé matérielle, mises à jour approuvées par le parent hôte |
| Mise à jour piégée de Signal, signée par Signal | Très faible | Élevée pendant un appel, faible hors appel | Verrous du système valables pour Signal, appui de l'enfant |
| Faille d'exécution de code dans Signal exploitée par quelqu'un qui peut joindre la tablette | Très faible | Élevée pour Signal, sans contrôle de la tablette | Compte introuvable, mises à jour quotidiennes, verrous du système |
| Signal expire faute de mise à jour (90 jours) | Faible | Faible : plus d'appel, aucune exposition | Mise à jour quotidienne, alerte à 60 jours, installation vérifiée par câble |
| Métadonnées : Signal sait peu de choses, mais l'opérateur de la carte SIM voit la consommation de la ligne, que le titulaire consulte dans son espace client | Certaine pour l'opérateur | Faible | Appels toujours relayés, transparence envers la mère |
| Appel d'urgence ou message SOS déclenché par l'enfant | Faible à moyenne, la ligne ayant la voix | Moyenne | SOS désactivé et revérifié après chaque mise à jour, rôle de filtrage des appels |
| Tablette perdue ou volée | Faible | Moyenne | Rien de stocké, verrouillage de l'inscription, procédure de perte |
| Compromission du système Samsung, de la puce réseau, ou attaquant étatique | Très faible | Critique | Seulement l'arrêt, le cache et les mises à jour rapides ; à dire clairement à l'autre parent |

---

## 5. Confiance entre les deux parents

Point de départ honnête : tel que conçu, le système vaut exactement la confiance qu'on accorde au père, et la mère ne peut rien vérifier. Une application qui gère l'appareil peut lever les verrous de la caméra quand son auteur le décide, par une mise à jour. Le mode kiosque cache l'indicateur de caméra d'Android, et le voyant affiché par l'application est produit par le même code qu'il est censé surveiller. Les mêmes règles s'appliquent dans les deux maisons, ce qui protège aussi le père.

1. **L'accord vient d'abord.** Il est écrit et précède toute installation chez elle. Elle peut refuser ou poser des conditions.
2. **Elle détient des contrôles physiques** sans avoir à faire confiance à personne : l'emplacement de la tablette chez elle, l'arrêt hors des heures d'appel, le cache de la caméra, et la carte SIM, dont le retrait coupe tout réseau.
3. **Notre code ne change pas chez elle sans elle.** Les mises à jour de notre application demandent son code, le code source est public, et un relecteur indépendant peut l'examiner si elle le souhaite. Les mises à jour automatiques n'apportent que le code de Signal, signé par Signal.
4. **La charte écrit des engagements que le système impose**, et qu'on peut donc vérifier : caméra et micro seulement après un appui, jamais de décroché automatique, aucun port ouvert ni canal de commande entrant, canal à distance limité au retrait.
5. **Sa visibilité ne dépend pas de l'honnêteté de l'application.** Elle s'appuie sur l'indicateur d'Android s'il revient, sur le tableau de bord de confidentialité et sur des journaux visibles et photographiables.
6. **Chaque maison gouverne son espace** : heures d'appel, pause, accord local pour tout élargissement.
7. **Les comptes restent séparés.** La mère crée son propre compte Signal et configure elle-même son téléphone. Les appels de la tablette passent toujours par les relais de Signal, et aucune maison n'apprend ainsi l'adresse IP de l'autre. Les deux parents connaissent le code PIN Signal de la tablette.
8. **Les mêmes règles de comportement valent pour tous les appelants** : pas d'enregistrement, ne jamais demander à voir la maison, appels dans une pièce commune.

La ligne de la carte SIM est au nom du père. Son espace client chez l'opérateur lui montre la consommation de la tablette, y compris pendant les périodes chez la mère : il faut le lui dire dès la présentation du projet.

Ce qu'il faut pouvoir lui dire honnêtement : « Contre les inconnus, c'est bien protégé. Contre moi, tu es protégée par ce que tu contrôles physiquement, par le fait que rien ne change dans mon code sur la tablette chez toi sans ton code, et si tu veux par un relecteur que tu choisis. Contre une attaque au niveau de Samsung ou d'un État, seul l'arrêt de la tablette nous protège tous les deux. »

---

## 6. Tests avant utilisation

- **T0 Réglages de Signal et état de la tablette.** Dans Signal, chaque réglage de la section 3.3 a la bonne valeur, la liste des appareils reliés est vide et la tablette n'appartient à aucun groupe. Dans le mode administrateur, toutes les lignes des écrans « État de la tablette » et « Signal » affichent OK, y compris « Réseau 2G interdit ». Les tests unitaires passent.
- **T1 Caméra au repos.** Après le démarrage et après 50 appels consécutifs, `adb shell dumpsys media.camera` ne montre aucun client au repos. Il faut aussi lancer `adb shell cmd media.camera watch` pendant une journée de test.
- **T2 Journal des permissions.** `adb shell dumpsys appops --op CAMERA` ne montre que Signal, aux heures des appels acceptés, jamais au repos ni pendant la sonnerie. `--op RECORD_AUDIO` ne montre que Signal ; une entrée pendant la sonnerie est tolérée si le système coupait le micro à ce moment (T3). `dumpsys media.audio_policy` ne montre aucune entrée audio active au repos.
- **T3 Verrous système.** Au repos, la caméra est désactivée et la restriction du micro est active. Les deux se lèvent seulement après l'appui sur un bouton vert, et reviennent en moins de 2 secondes après chaque fin d'appel. Pendant le mode inscription Signal, une note vocale de quelques secondes enregistrée dans « Note à moi-même » doit être muette, puis il faut l'effacer.
- **T4 Capture réseau.** Sur le point d'accès Wi-Fi, puis en 4G via un partage de connexion, la tablette n'envoie aucun flux continu comparable à celui d'un appel pendant 60 secondes de sonnerie sur notre écran, ni après le raccrochage.
- **T5 Décroché hors de notre bouton vert.** Tablette en veille, un parent appelle : si l'écran de sonnerie de Signal s'affiche et qu'on y touche « répondre », notre application raccroche aussitôt, la caméra reste fermée et le journal note l'appel. Aucun appel Signal ne reste établi sans un appui sur notre bouton vert.
- **T6 Appels de groupe.** Un compte de test ajoute la tablette à un groupe et lance un appel de groupe. La tablette refuse l'appel sans sonner, aucun écran de Signal ne s'affiche, et le journal note le refus. La tablette quitte ensuite le groupe pendant le mode inscription Signal.
- **T7 Appelants refusés.** Un contact retiré de notre liste mais encore accepté par Signal, un contact sans le droit d'appeler l'enfant, un appel hors des heures et un appel pendant la pause sont tous refusés avant la sonnerie. Une personne qui connaît le numéro de la tablette ne trouve pas son compte dans Signal.
- **T8 Usurpation par le nom.** Un compte de test dont le nom de profil Signal est exactement celui d'un contact (« Papa ») n'atteint jamais notre écran de sonnerie : Signal raccroche, ou notre application refuse l'appel.
- **T9 Changement d'identité.** Un compte de test approuvé réinstalle Signal ou se réinscrit sur un autre téléphone, avec son code PIN. Il faut noter ce que Signal affiche sur la tablette, si ses appels sonnent encore, et ce que voit l'enfant quand la tablette l'appelle. Dans tous les cas, la caméra et le micro restent fermés sans appui de l'enfant, et aucun écran proposé ne mène aux conversations. La vérification en personne se refait ensuite.
- **T10 Fins d'appel.** Chaque façon de terminer libère la caméra et le micro en moins de 2 secondes et ramène notre écran : raccrochage distant, bouton rouge de Signal, perte du réseau, mode avion sur le téléphone, `adb shell am kill`, `am crash` et `am force-stop` de notre application en plein appel, `am force-stop` de Signal en plein appel, rotation, batterie faible, second appel entrant, durée maximale.
- **T11 Écran d'appel de Signal et retour au premier plan.** Après chaque appel, entrant ou sortant, notre écran revient en moins de 3 secondes. Aucun bouton ni geste de l'écran d'appel de Signal (caméra, micro, haut-parleur, changement de caméra, flèche de retour, nom du contact, menu, geste retour depuis chaque bord) ne mène aux conversations, aux réglages, à l'appareil photo ou à la galerie. Hors appel, Signal ne reste jamais plus de 2 secondes au premier plan. Le passage à la caméra arrière est noté comme une limite connue.
- **T12 Échappatoires du kiosque.** Sur le vrai firmware, aucune de ces tentatives ne fait sortir de l'application ni n'ouvre l'écran principal de Signal : bouton latéral 1, 2, 3 et 5 fois puis maintenu ; volume haut et bas pendant 3 secondes ; tous les glissements depuis les bords et les coins ; gestes à plusieurs doigts ; panneau Edge ; volet de notifications ; clavier USB-C (touche Meta, Meta+N, Alt+Tab, Ctrl+Échap, touches de capture) et souris ; clé USB ; tentative d'appairage Bluetooth ; tentative de mode sans échec. Le menu de récupération peut s'ouvrir, car l'application ne le contrôle pas, et il faut noter ce qu'il propose.
- **T13 Autres écoutes.** `dumpsys voiceinteraction` ne montre aucun mot d'activation, aucun paquet autre que Signal n'a CAMERA ni RECORD_AUDIO, et l'appel d'urgence SOS et les messages SOS sont coupés (tester sans SIM ou en mode avion, ne jamais composer le 112).
- **T14 Administration.** Les essais de code déclenchent un délai croissant. Ajouter un contact, changer un numéro ou un nom sans l'accord du parent hôte échoue. Chaque changement apparaît dans le journal et le bandeau. Une mise à jour non approuvée de notre application est refusée. Le mode inscription Signal demande un code, se ferme seul après 15 minutes, et après sa fermeture un SMS ou un appel téléphonique entrant est de nouveau bloqué.
- **T15 Signaux indépendants.** Avec `LOCK_TASK_FEATURE_SYSTEM_INFO`, il faut noter honnêtement si le point vert d'Android apparaît pendant un appel. Le tableau de bord de confidentialité ne montre la caméra et le micro que pour Signal, aux heures d'appel.
- **T16 Stockage et perte.** Dans une version de débogage, le dossier de notre application ne contient ni enregistrement ni capture, et les journaux ne contiennent aucun numéro de téléphone. Exercice de perte : inscrire Signal sur une autre tablette ou un téléphone de test avec le numéro et le code PIN, vérifier que l'ancienne tablette perd son compte, puis revérifier en personne les numéros de sécurité.
- **T17 Mises à jour de Signal.** Une nouvelle version officielle s'installe seule, sans aucun écran, et les appels fonctionnent ensuite. Les tests unitaires vérifient le refus d'une empreinte SHA-256 fausse, d'un autre certificat, d'une version égale ou plus ancienne et d'une première installation. Derrière un proxy d'interception TLS, la vérification échoue proprement et rien ne s'installe. L'alerte des 60 jours s'affiche quand la version est trop ancienne.
- **T18 Recette commune.** Il faut passer T0 à T15 devant la mère, ou devant le relecteur qu'elle choisit, avant que la tablette n'aille chez elle. Il faut rejouer T0 à T17 après chaque mise à jour du système ou de notre application, et T5, T10 et T11 au moins une fois par mois, puisque Signal se met à jour seul.
