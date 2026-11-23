package com.sujet17.appointement.notification;
import java.util.List;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@SpringBootApplication
@RestController
public class NotificationApplication {
    private final RestClient appointments;
    private final String key;
    public NotificationApplication(@Value("${app.appointment-url}") String url,@Value("${app.internal-key}") String key){
        this.key=key;
        var factory=new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(8));
        appointments=RestClient.builder().baseUrl(url).requestFactory(factory).defaultHeader("X-Internal-Key",key).build();
    }
    public static void main(String[] args){SpringApplication.run(NotificationApplication.class,args);}
    @GetMapping("/internal/notifications")
    List<?> reminders(@RequestHeader("X-Internal-Key") String supplied,@RequestHeader("X-User") long user,@RequestHeader("X-Role") String role){
        if(!MessageDigest.isEqual(key.getBytes(StandardCharsets.UTF_8),supplied.getBytes(StandardCharsets.UTF_8))||!"PATIENT".equals(role))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        List<?> result=appointments.get().uri("/internal/reminders").header("X-User",Long.toString(user)).header("X-Role",role).retrieve().body(List.class);
        return result==null?List.of():result;
    }
}
