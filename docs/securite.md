# Sécurité de la tablette d'appels (version Linphone)

Relecture de sécurité adverse du 30 novembre 2026. Trois angles d'attaque ont été étudiés : un inconnu sur Internet, une personne de confiance (contact, serveur, fournisseur, développeur, parents), et la tablette elle-même. Ce document liste les mesures obligatoires et les tests à passer avant toute utilisation.

---

## 1. Le verdict

- **Contre un inconnu**, le risque devient faible une fois le système durci. La tablette peut être plus sûre qu'un smartphone de parent avec WhatsApp qui traîne dans la maison, et beaucoup plus sûre qu'une montre connectée pour enfant.
- **En l'état du plan, elle n'est pas encore sûre.** La panne la plus probable viendrait de notre propre code : les réglages par défaut de Linphone sont prévus pour un téléphone, pas pour une caméra posée dans une maison.
- **La fuite la plus probable n'est pas un piratage.** Un enfant de 4 ans emportera la tablette dans la salle de bain ou dans sa chambre, ou un proche demandera « montre-moi la maison ».
- **Entre les deux parents, la confiance n'existe pas encore.** Celui qui écrit le code et pousse les mises à jour pourrait, en théorie, allumer la caméra. La mère n'a aujourd'hui aucun moyen de le vérifier.

---

## 2. Ce qu'un inconnu devrait franchir pour voir à travers la caméra

1. **Connaître l'adresse SIP de la tablette.** C'est un identifiant aléatoire et secret, jamais publié. Sans lui, la tablette est injoignable : elle n'ouvre aucun port et ne fait que se connecter au serveur en TLS.
2. **Passer la liste blanche.** Depuis les correctifs de Flexisip (versions 2.3.5 d'avril 2025 et 2.5.0 d'avril 2026), l'adresse de l'appelant est liée à son mot de passe. Il faudrait donc voler le compte d'un proche. La version réellement installée sur sip.linphone.org n'est pas connue : la liste blanche est un filtre, pas une authentification.
3. **Passer la vérification ZRTP.** L'appareil de l'appelant doit être celui qu'un parent a vérifié en personne. Il faudrait le téléphone réel du proche, ou casser ZRTP, dont la dernière faille connue date de 2016.
4. **Obtenir l'appui de l'enfant** sur le bouton vert. La tablette sonne fort, ce qui alerte les adultes, et les heures d'appel de chaque maison limitent les moments où elle peut sonner.
5. **Franchir les verrous du système Android.** La caméra et le micro sont coupés au niveau du système hors appel, et rouverts seulement après l'appui.
6. **Franchir les protections physiques** : cache sur la caméra, tablette éteinte hors des heures d'appel, socle dans une pièce commune. C'est la seule couche qui protège aussi contre un bug, une mise à jour malveillante, le système de Samsung ou la puce réseau.

**Réserve honnête :** les couches 2 à 5 vivent dans la même application. Une faille grave dans le code d'appel de Linphone, capable d'exécuter du code, les contournerait toutes d'un coup. Il ne resterait que les couches 1 et 6. Les failles publiées jusqu'ici (CVE-2021-33056, CVE-2021-43610, CVE-2021-43611, CVE-2025-0430) font planter le logiciel sans en prendre le contrôle. Séparer l'application en deux (section 3.11) rend la couche 5 résistante à ce cas.

---

## 3. Mesures obligatoires

### 3.1 Installation physique (20 à 40 €, une heure)

- Un socle lesté ou une station de charge dans une pièce commune, jamais dans une chambre ni une salle de bain, cadrant une vue neutre.
- Un cache coulissant sur la caméra avant.
- La tablette éteinte en dehors des heures d'appel. Le micro ne se couvre pas : l'arrêt est la seule protection sûre du micro.
- Chaque maison décide où vit la tablette chez elle, et peut l'éteindre.

### 3.2 Accord écrit de la mère avant toute installation chez elle

Une charte courte : aucun enregistrement, ne jamais demander à l'enfant de montrer la maison ni qui est présent, heures d'appel par maison, règles d'approbation des contacts et des mises à jour. L'idéal est de l'intégrer à une convention parentale homologuée par le juge aux affaires familiales.

Capter en secret l'image, la voix ou la position de quelqu'un chez lui est un délit (article 226-1 du Code pénal : un an de prison et 45 000 € d'amende, deux ans et 60 000 € entre conjoints, concubins ou partenaires de PACS). L'application de la peine aggravée aux anciens partenaires n'est pas confirmée : à vérifier sur Légifrance. La transparence protège aussi le père contre toute accusation.

### 3.3 Réglages de Linphone imposés dans le code

Ces réglages sont écrits en dur, et vérifiés à chaque démarrage. Si l'un diffère, l'application refuse de se connecter.

| Réglage | Valeur | Risque évité |
|---|---|---|
| `media_encryption` | `zrtp`, avec `media_encryption_mandatory=1` | Appel non chiffré (par défaut, le chiffrement n'est pas obligatoire) |
| `[sip] auto_accept_refer` | `0` | Par défaut, un transfert d'appel lance tout seul un nouvel appel vers n'importe quelle adresse |
| `auto_answer_replacing_calls` | `0` | Par défaut, un appel « de remplacement » est décroché sans appui |
| `incoming_calls_early_media` | `0` | Son ou image avant le décroché |
| `video automatically_accept` et `automatically_initiate` | `0` | Vidéo ajoutée en cours d'appel sans contrôle (l'application officielle met `1`) |
| clé `[app] auto_answer` | absente | Décroché automatique ; ignorer aussi `answer-after` |
| aperçu vidéo | éteint hors appel accepté | Caméra allumée pendant la sonnerie |
| `max_calls` | `1` | Second appel en parallèle |
| transport | TLS seulement, `verify_server_certs=1`, `verify_server_cn=1` | Interception réseau |
| fonctions inutiles | messagerie, présence, messagerie vocale, conférence, LIME, transfert de fichiers désactivés | Surface d'attaque |
| URI de provisionnement | aucune | Reconfiguration à distance |
| User-Agent | générique | Révélation de la version du logiciel |

Ne jamais copier le code ni les fichiers de configuration de l'application officielle linphone-android. Elle contient du code de décroché automatique qu'un assistant IA pourrait reprendre.

### 3.4 Vérification ZRTP stricte, en échec fermé

- Décrocher avec tout coupé : micro, caméra, haut-parleur et vidéo reçue.
- Attendre ZRTP, puis ouvrir seulement si cet appel précis est chiffré par ZRTP, avec un code de sécurité (SAS) déjà vérifié et aucune incohérence de cache.
- Sinon, raccrocher en 10 secondes environ et l'inscrire au journal.
- Revérifier à chaque changement d'état de l'appel (mise à jour, reprise, changement de chiffrement) et tout couper au moindre changement.
- Ne jamais reprendre l'état de chiffrement d'un appel précédent.
- La vérification d'un nouvel appareil se fait seulement en personne, en mode administrateur, jamais pendant un appel.

L'adresse de l'appelant n'est pas une preuve d'identité : la faille « SIPConfusion » (NDSS 2026) a montré qu'on pouvait la falsifier sur le serveur de Linphone avant les correctifs. Seule la vérification ZRTP faite en personne authentifie un appareil.

### 3.5 Verrous du système Android, tenus par le gestionnaire de l'appareil

- Par défaut : `setCameraDisabled(true)` et la restriction `DISALLOW_UNMUTE_MICROPHONE`.
- Levés seulement après l'appui de l'enfant, ou quand l'enfant lance l'appel.
- Remis en place sur toutes les fins d'appel, dans `onDestroy` et dans le gestionnaire d'exceptions.
- Un chien de garde (`CameraManager.AvailabilityCallback` et `AudioManager.registerAudioRecordingCallback`) coupe l'appel, recoupe la caméra et inscrit un événement visible des deux parents si la caméra ou le micro servent en dehors d'un appel.
- À vérifier sur la Tab A11 : `DISALLOW_UNMUTE_MICROPHONE` rend-il bien muette la capture d'un appel VoIP ?

### 3.6 Jamais de décroché automatique

- Vérifier la liste blanche et un jeton « l'enfant a appuyé » sur chaque appel, entrant et sortant, à chaque état.
- Les appels sortants ne partent que d'un appui de l'enfant, vers une adresse de la liste, jamais par programme.
- Terminer tout appel issu d'un transfert, et refuser tout appel qui demande à en remplacer un autre.
- Refuser les appelants inconnus avant la sonnerie, avec le même code qu'une tablette éteinte (par exemple 480), pour ne pas révéler qu'elle est en ligne.

### 3.7 Caméra avant et heures d'appel

Décision du 1er décembre 2026 : la vidéo reste active quand la tablette quitte son socle, et ta fille peut se déplacer avec pendant un appel.

- Caméra avant seulement, changement de caméra impossible.
- Chaque maison règle les heures d'appel de sa période de garde et dispose d'un bouton « pause » local.
- La charte demande aux appelants de ne pas faire visiter la maison et de raccrocher si l'enfant entre dans une salle de bain.

### 3.8 Rétablir les signaux que notre application ne contrôle pas

- Activer `LOCK_TASK_FEATURE_SYSTEM_INFO` et vérifier sur la tablette si le point vert d'Android (caméra ou micro actifs) apparaît en mode verrouillé. Ce n'est pas confirmé.
- Ne jamais poser `DISALLOW_CAMERA_TOGGLE` ni `DISALLOW_MICROPHONE_TOGGLE` : elles empêchent de bloquer les capteurs, c'est l'inverse du but recherché.
- Rendre le tableau de bord de confidentialité d'Android accessible depuis le mode administrateur, et le consulter tous les mois à deux.

### 3.9 Pas de mise à jour silencieuse chez l'autre parent

- La tablette prépare chaque mise à jour et affiche sa version, ses changements et son empreinte.
- Elle ne s'installe qu'après le code du parent qui a l'enfant, idéalement après un délai.
- Le code source est publié dans un dépôt avec des versions étiquetées.
- La clé de signature reste hors ligne sur un jeton matériel.
- Si la mère le souhaite, un relecteur indépendant de son choix reconstruit l'application à partir du code et compare le résultat (build reproductible).

### 3.10 Gouvernance de l'administration

- Chaque parent a son propre code long, avec un délai croissant après chaque erreur, saisi derrière un geste caché.
- Un journal d'administration en ajout seul s'affiche à l'écran.
- Toute modification qui élargit l'accès (nouveau contact, nouvelle vérification ZRTP, nouvelles heures) exige l'accord local du parent hôte : les deux codes, ou le code hôte plus un délai de 24 à 72 heures avec un bandeau à l'écran.
- Un éventuel canal à distance ne peut que retirer (supprimer un contact, bloquer les appels), jamais ajouter ni activer.

### 3.11 Comptes et identifiants

- Identifiants aléatoires et mots de passe aléatoires de plus de 20 caractères pour chaque compte, jamais publiés.
- Le compte de la tablette utilise une adresse e-mail dédiée, avec une double authentification forte, accessible aux deux parents.
- Les QR codes de configuration se remettent en personne, en provisionnement unique, puis sont supprimés.
- La mère crée et configure elle-même son compte Linphone et son téléphone.
- Aucune URL de configuration permanente sur le téléphone d'un contact.
- Les contacts ne doivent jamais ouvrir un lien `linphone-config:` : l'application Android l'applique sans demander confirmation.

### 3.12 Supprimer toute autre caméra, tout autre micro et toute échappatoire

- Masquer Appareil photo, Galerie, Dictaphone, Bixby et le réveil vocal, toute application Google, les navigateurs et les magasins d'applications.
- Refuser CAMERA et RECORD_AUDIO à tous les autres paquets.
- Désactiver l'appel d'urgence SOS et les messages SOS, qui peuvent joindre photos et sons.
- Utiliser une ligne sans voix ni SMS chez la mère.
- Poser `DISALLOW_CELLULAR_2G`, couper Bluetooth et NFC, et couper les données USB quand `canUsbDataSignalingBeDisabled()` le permet.
- `setPermittedAccessibilityServices(liste vide)`, `DISALLOW_CREATE_WINDOWS` et `DISALLOW_SYSTEM_ERROR_DIALOGS`.
- Déclarer nos activités avec `resizeableActivity=false` et sans image dans l'image.

Des contournements de kiosque récents existent sur les tablettes Samsung : CVE-2025-21032 (One UI Home, corrigée en septembre 2025), CVE-2026-21009 (épinglage d'application, avril 2026), CVE-2025-26428 (LockTaskController, mai 2025). Le kiosque est une barrière d'interface ; les restrictions du gestionnaire sont la vraie frontière.

### 3.13 Ne rien stocker et prévoir la perte

- Aucun enregistrement d'appel, aucune capture vidéo, aucun fichier de journal dans les versions finales, historique très court, `FLAG_SECURE` et `setScreenCaptureDisabled`.
- Procédure en cas de perte : changer tout de suite le mot de passe SIP de la tablette, prévenir les contacts, revérifier en personne la nouvelle tablette.

### 3.14 Mises à jour et chaîne d'approvisionnement

- Mises à jour du système automatiques la nuit.
- Alerte si le niveau de correctif de sécurité a plus de 90 jours.
- Reconstruire l'application à chaque version de linphone-sdk, en suivant gitlab.linphone.org (aucun avis de sécurité n'est publié sur GitHub).
- Épingler la version exacte du SDK et activer la vérification des dépendances Gradle.
- Ne jamais lancer l'assistant IA en mode d'approbation automatique.
- Des règles de CI font échouer la compilation sur les motifs interdits : caméra ou micro ouverts hors du flux d'appel, décroché hors d'un gestionnaire d'appui, `ServerSocket`, clés de décroché automatique.

### 3.15 Phase 2, avant de s'y fier sur la durée

- **Séparer l'application en deux :** une application minimale de gestion de l'appareil, qui ne traite jamais de données réseau, et une application d'appel séparée qui détient la caméra et le micro. Une faille dans Linphone ne donnerait plus le contrôle de l'appareil.
- **Optionnel :** un serveur SIP privé avec une liste blanche côté serveur, pour que les appels d'inconnus n'atteignent jamais la tablette. Il doit être administré à deux ou par un tiers neutre, jamais par un seul parent. Compter environ 5 € par mois.
- **Épinglage du certificat TLS** avec une clé de secours.

---

## 4. Risques résiduels

| Risque | Probabilité | Gravité | Ce qui le réduit |
|---|---|---|---|
| L'enfant emporte la tablette dans une chambre ou une salle de bain, ou un proche demande à voir la maison, ou l'appel est filmé par l'enregistreur d'écran du téléphone distant | Élevée (la vidéo reste active hors du socle, décision du 1er décembre 2026) | Élevée | Charte et consignes aux appelants, caméra avant seulement, heures d'appel, pause locale, journal visible des deux parents |
| Un bug de notre code ou un réglage par défaut de Linphone ouvre le micro ou la caméra sans appui | Moyenne en l'état, faible après les mesures | Élevée | Sections 3.3 à 3.6, tests T0 à T11 rejoués après chaque mise à jour |
| Un parent abuse de ses droits pour regarder chez l'autre, ou l'autre le craint | Faible pour l'abus, moyenne pour la méfiance | Critique | Sections 3.2, 3.8, 3.9 et 3.10, contrôles physiques détenus par chaque maison |
| Le téléphone d'un proche est volé déverrouillé : l'appareil vérifié passe le contrôle ZRTP | Faible | Élevée pendant l'appel | La tablette n'envoie sa vidéo qu'après avoir reçu quelques secondes de vidéo de l'appelant, heures d'appel, révocation rapide, verrouillage d'écran des proches |
| Contournement du kiosque par l'enfant, un visiteur ou un voleur, dans un délai de correctif pouvant atteindre trois mois | Moyenne | Faible à moyenne si les restrictions tiennent | Restrictions comme vraie frontière, mises à jour automatiques, tests T12 après chaque mise à jour |
| Le compte d'un proche est volé, ou son application est piégée par un lien `linphone-config:` | Faible | Gêne et métadonnées avec la vérification stricte, exposition totale sans | Vérification ZRTP stricte, mots de passe longs, double authentification des e-mails, contacts informés |
| Chaîne d'approvisionnement : outil IA, dépendance ou machine de développement compromis produisant une mise à jour signée piégée | Faible | Critique | Dépendances épinglées, pas d'approbation automatique, clé matérielle, mises à jour approuvées par le parent hôte avec délai |
| Faille d'exécution de code dans Linphone exploitée par quelqu'un qui connaît l'adresse | Très faible (aucune connue) | Critique | Adresse secrète, mises à jour rapides, fonctions inutiles coupées, décodage H.264 par le matériel, application séparée en deux |
| Métadonnées : Belledonne voit qui appelle et quand, ainsi que les adresses IP ; un appelant connecté peut apprendre l'adresse IP du domicile | Certaine pour l'opérateur, faible pour un inconnu | Faible | Opérateur neutre, relais TURN si l'adresse doit rester confidentielle |
| Appel d'urgence ou message SOS déclenché par l'enfant | Faible à moyenne avec une ligne voix, très faible sans | Moyenne | Ligne sans voix, SOS désactivé et revérifié après chaque mise à jour |
| Tablette perdue ou volée | Faible | Moyenne | Rien de stocké, procédure de perte |
| Compromission du système Samsung, de la puce réseau, ou attaquant étatique | Très faible | Critique | Seulement l'arrêt, le cache et les mises à jour rapides ; à dire clairement à l'autre parent |

---

## 5. Confiance entre les deux parents

Point de départ honnête : tel que conçu, le système vaut exactement la confiance qu'on accorde au père, et la mère ne peut rien vérifier. Une application qui gère l'appareil et reçoit des mises à jour silencieuses peut allumer la caméra quand son auteur le décide. Le mode kiosque cache l'indicateur de caméra d'Android, et le voyant affiché par l'application est produit par le même code qu'il est censé surveiller. Les mêmes règles s'appliquent dans les deux maisons, ce qui protège aussi le père.

1. **L'accord d'abord**, par écrit, avant toute installation chez elle. Elle peut refuser ou poser des conditions.
2. **Des contrôles physiques qu'elle détient** sans avoir à faire confiance à personne : l'emplacement de la tablette chez elle, l'arrêt hors des heures d'appel, le cache de la caméra, et la carte SIM chez elle, dont le retrait coupe tout réseau.
3. **Aucun changement de code chez elle sans elle :** mises à jour approuvées avec son code, code source public, relecteur indépendant si elle le souhaite.
4. **Des engagements écrits dans la charte et imposés par le système**, donc vérifiables : caméra et micro seulement après un appui, jamais de décroché automatique, aucun port ouvert ni canal de commande entrant, canal à distance limité au retrait.
5. **Une visibilité qui ne dépend pas de l'honnêteté de l'application :** indicateur d'Android rétabli si possible, tableau de bord de confidentialité, journaux visibles et photographiables.
6. **Chaque maison gouverne son espace :** heures d'appel, pause, accord local pour tout élargissement.
7. **Comptes séparés :** la mère crée son propre compte Linphone et configure elle-même son téléphone. Un éventuel serveur privé serait administré à deux ou par un tiers neutre.
8. **Règles de comportement pour tous les appelants :** pas d'enregistrement, ne jamais demander à voir la maison, appels dans une pièce commune.

Ce qu'il faut pouvoir lui dire honnêtement : « Contre les inconnus, c'est bien protégé. Contre moi, tu es protégée par ce que tu contrôles physiquement, par le fait que rien ne change sur la tablette chez toi sans ton code, et si tu veux par un relecteur que tu choisis. Contre une attaque au niveau de Samsung ou d'un État, seul l'arrêt de la tablette nous protège tous les deux. »

---

## 6. Tests avant utilisation

- **T0 Configuration effective :** au démarrage, vérifier toutes les valeurs de la section 3.3 (test unitaire et sur l'appareil).
- **T1 Caméra au repos :** après le démarrage et après 50 appels consécutifs, `adb shell dumpsys media.camera` ne montre aucun client au repos. Lancer aussi `cmd media.camera watch` pendant une journée de test.
- **T2 Journal des permissions :** `adb shell dumpsys appops --op CAMERA` et `--op RECORD_AUDIO` ne montrent que notre paquet, aux heures des appels, jamais au repos ni pendant la sonnerie. `dumpsys media.audio_policy` ne montre aucune entrée audio active au repos.
- **T3 Verrous système :** au repos, la caméra est désactivée et la restriction du micro est active. Les deux se lèvent seulement après l'appui, et reviennent en moins de 2 secondes après chaque fin d'appel. Enregistrer avec la restriction active et vérifier le silence sur la Tab A11.
- **T4 Capture réseau :** sur le point d'accès Wi-Fi, puis en 4G via un partage de connexion, aucun paquet RTP ne sort pendant 60 secondes de sonnerie, ni après le raccrochage.
- **T5 Appel forgé :** avec un agent SIP scripté (SIPp ou un second linphone-sdk) depuis un compte de test, envoyer une demande de média anticipé et un en-tête `Call-Info: <x>;answer-after=0`. Résultat attendu : sonnerie seulement, ni décroché ni média.
- **T6 Transfert et remplacement :** un transfert en cours d'appel vers une troisième adresse ne lance aucun nouvel appel. Un appel avec `Replaces` correspondant à l'appel en cours est refusé.
- **T7 Vidéo ajoutée en cours d'appel :** tant que la vérification n'est pas passée, aucune caméra ne s'ouvre et aucun paquet vidéo ne part. Une fois passée, tout changement de chiffrement coupe la capture.
- **T8 Usurpation :** un appel d'un compte hors liste qui met une adresse de la liste dans l'en-tête From, le nom affiché ou `P-Preferred-Identity`, avec paramètres, caractères échappés, `anonymous.invalid` et en-têtes en double. Résultat attendu : refus silencieux avant la sonnerie, avec le même code qu'une tablette éteinte.
- **T9 Identité :** un téléphone non vérifié connecté au compte d'un proche, une réinstallation de Linphone (cache ZRTP perdu), une offre SDES seule, une offre non chiffrée. Dans tous les cas, ça sonne, mais après l'appui : ni micro, ni caméra, ni haut-parleur, ni vidéo reçue, raccrochage en 10 secondes environ et entrée au journal.
- **T10 Fins d'appel :** chaque façon de terminer libère caméra et micro en moins de 2 secondes : raccrochage distant ou local, perte du réseau, mode avion, `adb shell am kill`, `am crash` en plein appel, rotation, batterie faible, second appel entrant.
- **T11 Caméra avant :** seule la caméra avant s'ouvre, et le changement de caméra est impossible.
- **T12 Échappatoires du kiosque** sur le vrai firmware : bouton latéral 1, 2, 3 et 5 fois puis maintenu ; volume haut et bas pendant 3 secondes ; tous les glissements depuis les bords et les coins ; gestes à plusieurs doigts ; panneau Edge ; volet de notifications ; clavier USB-C (touche Meta, Meta+N, Alt+Tab, Ctrl+Échap, touches de capture) et souris ; clé USB ; tentative d'appairage Bluetooth ; tentative de mode sans échec ; menu de récupération.
- **T13 Autres écoutes :** `dumpsys voiceinteraction` ne montre aucun mot d'activation, aucun autre paquet n'a CAMERA ni RECORD_AUDIO, l'appel d'urgence SOS et les messages SOS sont coupés (tester sans SIM ou en mode avion, ne jamais composer le 112).
- **T14 Administration :** les essais de code déclenchent un délai croissant. Ajouter un contact ou vérifier un appareil sans l'accord du parent hôte échoue. Chaque changement apparaît dans le journal et le bandeau. Une mise à jour non approuvée est refusée.
- **T15 Signaux indépendants :** avec `LOCK_TASK_FEATURE_SYSTEM_INFO`, noter honnêtement si le point vert d'Android apparaît pendant un appel. Le tableau de bord de confidentialité ne montre la caméra et le micro qu'aux heures d'appel.
- **T16 Stockage :** dans une version de débogage, le dossier de l'application ne contient ni enregistrement ni capture. Exercice de perte : changer le mot de passe SIP, vérifier que l'ancienne tablette ne se connecte plus, revérifier la nouvelle en personne.
- **T17 Réseau :** la connexion TLS à sip.linphone.org échoue proprement derrière un proxy d'interception. Aucun repli vers SIP en UDP ou en TCP. Avec la 2G désactivée, la tablette ne descend jamais en 2G.
- **T18 Recette commune :** passer T1 à T15 devant la mère, ou devant le relecteur qu'elle choisit, avant que la tablette n'aille chez elle. Rejouer T0 à T17 après chaque mise à jour du système, de l'application ou de linphone-sdk.
