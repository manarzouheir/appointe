resource "docker_image" "nginx" {
  name         = "nginx:alpine"
  keep_locally = true
}
resource "docker_container" "demo" {
  name  = "ak-tf-nginx"
  image = docker_image.nginx.image_id
  ports {
    ip       = "127.0.0.1"
    internal = 80
    external = 18081
  }
}
