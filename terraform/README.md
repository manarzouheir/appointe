# AK Dental | TP Terraform de Salma

## 1. Préparer Windows
Ouvrir PowerShell dans appointe avec Docker Desktop en mode Linux, JDK 21, Maven et Terraform >= 1.7. Si nécessaire, installer Terraform avec `winget install Hashicorp.Terraform`, puis rouvrir PowerShell.

```powershell
docker version
mvn -v
terraform version
cd terraform
```

## 2. Essai Nginx indépendant
```powershell
cd nginx
terraform init
terraform apply
curl.exe -f http://127.0.0.1:18081/
terraform destroy
cd ..
```
Vérifier les deux ressources Nginx avant de confirmer avec yes. Ce dossier possède son propre état.

## 3 à 5. Réseau, configuration et images
Depuis terraform, pour une première installation locale. Arrêter à la première erreur. Générer une clé par environnement et la conserver dans un gestionnaire de secrets pour la réutiliser aux prochaines sessions.

```powershell
$key = New-Object byte[] 32
[Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($key)
$env:TF_VAR_internal_key = [Convert]::ToBase64String($key)
$env:INTERNAL_KEY = $env:TF_VAR_internal_key
cd ..
mvn clean verify
docker compose build
cd terraform
terraform init
terraform workspace select -or-create dev
terraform fmt -check -recursive
terraform validate
terraform plan
terraform apply
terraform output
docker ps --filter name=ak-tf-dev
curl.exe -f http://127.0.0.1:18080/
```
Compose construit les images sans lancer ses conteneurs. Terraform lance les trois services. Si Docker Desktop ne répond pas sous Windows, définir `$env:DOCKER_HOST = "npipe:////./pipe/docker_engine"`.

Pour utiliser Docker Hub à la place de la compilation, définir TF_VAR_owner avec le nom Docker Hub du workflow et TF_VAR_tag avec le SHA complet publié avant le plan. Vérifier les trois tags ak-identity-service, ak-appointment-service et ak-web-gateway. Préférer un SHA unique à latest.

## 6. État et dérive
```powershell
terraform state list
terraform plan
```
Après application, attendre No changes. Pour simuler une dérive sur la démo dev uniquement, supprimer la passerelle sans données avec `docker rm -f ak-tf-dev-web-gateway`. Relancer plan puis apply après avoir vérifié que seule cette passerelle sera recréée. Les deux volumes H2 restent en place.

## 7. Deux environnements
Sélectionner `terraform workspace select -or-create prod`, générer une autre clé et refaire plan puis apply. Ouvrir http://127.0.0.1:28080/. Les comptes démo sont désactivés dans prod. Ce workspace simule la production sur le même ordinateur. Revenir avec `terraform workspace select dev` et restaurer sa clé. Seuls dev et prod sont prévus.

**Attention** — terraform destroy dans le dossier principal efface aussi les deux volumes du workspace sélectionné. Utiliser uniquement des données fictives. Ne jamais publier le state, les plans, les clés ou une capture de docker inspect. Sensitive masque la valeur à l'écran mais le state et Docker peuvent la contenir.

## Soutenance
Capturer le plan initial (9 créations), les trois conteneurs healthy, la page web, le plan sans changement puis la dérive et la liste des workspaces.

- Pourquoi deux volumes ? كل خدمة عندها قاعدة H2 ديالها فـ /data وكتبقى ملي كنبدلو الحاوية.
- Comment les services communiquent-ils ? La passerelle utilise les alias DNS identity-service sur 8081 et appointment-service sur 8082. Seule la passerelle publie un port local.
- Pourquoi wait ? Terraform attend que les contrôles des deux API réussissent avant de lancer la passerelle.
- À quoi sert le state ? كيربط كل ressource فالكود بالمعرّف ديالها فـ Docker. Plan كيقارن الحالة الفعلية مع المطلوب و apply كيطبق التغييرات.
- Pourquoi séparer les noms et ports ? Les workspaces séparent les états mais les conteneurs utilisent le même moteur Docker.
