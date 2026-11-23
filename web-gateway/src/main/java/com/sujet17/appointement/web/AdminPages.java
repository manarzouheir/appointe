package com.sujet17.appointement.web;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
@Controller
class AdminPages {
 @GetMapping({"/admin","/admin/dashboard","/admin/patients","/admin/doctors","/admin/appointments","/admin/doctors/new"})
 String page(){return "forward:/admin.html";}
}
