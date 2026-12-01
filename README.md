# Appointement · AK Dental

Plateforme de prise de rendez-vous dentaires en français. Les interfaces reprennent la palette bleue, le logo, la photographie de consultation et les cartes de la référence `cabinetDentaire`. Les comptes et disponibilités livrés sont fictifs.

## Depuis GitHub

Dans IntelliJ IDEA, choisissez **Get from VCS** (ou **File → New → Project from Version Control**) et utilisez l’adresse `https://github.com/manarzouheir/appointe.git`. Sélectionnez un dossier local, puis le JDK 21. Lancez les trois classes indiquées dans la section **Ouvrir les sources dans IntelliJ**.

## Essayer l’archive de démonstration sous Windows

Ces instructions concernent l’archive qui inclut le dossier `services/` avec les trois JAR précompilés.

1. Décompressez l’archive.
2. Avec Java 21 dans le `PATH`, ouvrez `demarrer-windows.bat`.
3. Lorsque les trois services ont démarré, ouvrez http://localhost:8080.
4. Fermez les trois fenêtres Java pour arrêter l’application.

| Espace | Adresse e-mail | Mot de passe |
|---|---|---|
| Patient | `patient@demo.test` | `DemoDental2026!` |
| Dentiste | `dentiste@demo.test` | `DemoDental2026!` |

Le formulaire de connexion peut remplir les identifiants de démonstration. Le compte dentiste correspond à **Dr Amine Karim**. Réservez auprès de ce praticien avec le compte patient pour voir la consultation apparaître dans son agenda. Les deux interfaces restent utilisables dans des sessions distinctes si vous ouvrez une fenêtre de navigation privée pour l’un des comptes.

## Ouvrir les sources dans IntelliJ

Ouvrez le dossier décompressé avec **File → Open**, en choisissant le dossier qui contient le `pom.xml` racine. Sélectionnez le JDK 21 et laissez IntelliJ importer les trois modules Maven. Lancez les classes `IdentityApplication`, `AppointmentApplication` et `GatewayApplication`, puis ouvrez http://localhost:8080. Configurez le même répertoire de travail pour les trois configurations IntelliJ si vous préférez stocker les deux fichiers H2 au même endroit.

Pour compiler avec Maven 3.9 et le JDK 21, exécutez `mvn clean package` à la racine. Les JAR reconstruits se trouvent dans `identity-service/target`, `appointment-service/target` et `web-gateway/target`. Lancez chaque JAR dans son propre terminal avec `java -jar chemin-du-fichier.jar`.

## Architecture

| Processus Spring Boot | Port local | Responsabilité |
|---|---|---|
| `web-gateway` | 8080 | Héberge l’interface, garde la session et transmet les requêtes aux services internes |
| `identity-service` | 8081 | Vérifie les identifiants, crée les comptes patients et associe les rôles. Les mots de passe sont hachés avec BCrypt |
| `appointment-service` | 8082 | Gère les praticiens, les disponibilités, les réservations et les recommandations |

Le navigateur utilise les routes `/api` du portail. Les services communiquent en HTTP et les deux bases H2 sont distinctes. Le service des rendez-vous contrôle les conflits en base et effectue le déplacement d’une réservation en une transaction. Les horaires sont affichés dans le fuseau `Africa/Casablanca`.

### Fonctionnalités

- **Patient** · Filtrer les dentistes par spécialité et ville, sélectionner un créneau, créer un compte, réserver, déplacer ou annuler un rendez-vous.
- **Dentiste** · Consulter les rendez-vous, filtrer l’agenda par date, publier une plage en créneaux de 30 minutes et retirer un créneau libre.
- **Recommandation** · Les suggestions privilégient d’abord le matin ou l’après-midi indiqué par le patient, puis la préférence observée dans ses consultations passées, puis la proximité de la date. Les créneaux déjà pris et ceux qui coïncident avec une autre réservation du patient sont exclus.

Les données sont conservées dans `data/`, ou dans le dossier indiqué par la variable `DATA_DIR`. Les créneaux d’exemple sont créés au premier lancement. Un praticien peut en publier de nouveaux depuis son tableau de bord. Cette livraison couvre les deux espaces demandés. Les confirmations d’action sont affichées dans l’interface. Le module administrateur et les rappels automatiques par e-mail ou SMS restent hors du périmètre de cette version de démonstration.


## PostgreSQL (branche feature/postgresql)

Créer les bases `identity_db`, `doctor_db` et `appointment_db` sur PostgreSQL 17 (localhost:5432). Dans les configurations IntelliJ des trois services, définir `DB_USER` (postgres par défaut pour les tests locaux) et `DB_PASSWORD` (mot de passe local). Les URL peuvent être remplacées via `IDENTITY_DB_URL`, `DOCTOR_DB_URL` et `APPOINTMENT_DB_URL`. En production utiliser des comptes dédiés non superutilisateurs. Pour identity-service définir également `ADMIN_EMAIL` et `ADMIN_PASSWORD`. Démarrer DiscoveryApplication avant les autres services, puis GatewayApplication. Les scripts schema.sql créent les tables automatiquement. Les anciennes données H2 ne sont pas transférées automatiquement. Ne pas committer les secrets.
