variable "internal_key" {
  type      = string
  sensitive = true
  validation {
    condition     = length(var.internal_key) >= 32
    error_message = "Utiliser une clé aléatoire de 32 caractères minimum."
  }
}
variable "owner" {
  type    = string
  default = ""
}
variable "tag" {
  type    = string
  default = "latest"
}
locals {
  prefix   = "ak-tf-${terraform.workspace}"
  port     = { dev = 18080, prod = 28080 }[terraform.workspace]
  services = { "identity-service" = 8081, "appointment-service" = 8082 }
  common   = ["INTERNAL_KEY=${var.internal_key}", "DEMO_ACCOUNTS=${terraform.workspace == "dev"}"]
}
resource "docker_network" "app" {
  name = local.prefix
}
resource "docker_volume" "h2" {
  for_each = local.services
  name     = "${local.prefix}-${each.key}"
}
resource "docker_image" "app" {
  for_each     = toset(concat(keys(local.services), ["web-gateway"]))
  name         = var.owner == "" ? "ak-dental-${each.key}:latest" : "${var.owner}/ak-${each.key}:${var.tag}"
  keep_locally = true
}
resource "docker_container" "api" {
  for_each = local.services
  name     = "${local.prefix}-${each.key}"
  image    = docker_image.app[each.key].image_id
  env      = concat(local.common, ["INTERNAL_BIND=0.0.0.0", "DATA_DIR=/data"])
  networks_advanced {
    name    = docker_network.app.name
    aliases = [each.key]
  }
  volumes {
    volume_name    = docker_volume.h2[each.key].name
    container_path = "/data"
  }
  healthcheck {
    test     = ["CMD", "nc", "-z", "127.0.0.1", tostring(each.value)]
    interval = "5s"
    retries  = 20
  }
  wait         = true
  wait_timeout = 150
}
resource "docker_container" "gateway" {
  depends_on = [docker_container.api]
  name       = "${local.prefix}-web-gateway"
  image      = docker_image.app["web-gateway"].image_id
  env        = concat(local.common, ["IDENTITY_URL=http://identity-service:8081", "APPOINTMENT_URL=http://appointment-service:8082"])
  networks_advanced {
    name = docker_network.app.name
  }
  ports {
    ip       = "127.0.0.1"
    internal = 8080
    external = local.port
  }
  healthcheck {
    test     = ["CMD", "wget", "-Y", "off", "-qO", "/dev/null", "http://127.0.0.1:8080/"]
    interval = "5s"
    retries  = 20
  }
  wait         = true
  wait_timeout = 150
}
output "url" {
  value = "http://127.0.0.1:${docker_container.gateway.ports[0].external}/"
}
