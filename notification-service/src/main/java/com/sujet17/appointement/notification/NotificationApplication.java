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

@org.springframework.scheduling.annotation.EnableScheduling
@SpringBootApplication
@RestController
public class NotificationApplication {
    private final RestClient appointments;
    private final String key;
    private final RestClient identity;
    private final org.springframework.jdbc.core.JdbcTemplate db;
    private final org.springframework.mail.javamail.JavaMailSender mail;
    private final boolean enabled;
    private final String from;
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(NotificationApplication.class);
    record Visit(long id,long patientId,long dentistId,java.time.LocalDateTime startsAt,String status){}
    record Account(String email,boolean active){}

    public NotificationApplication(@Value("${app.appointment-url}") String url,@Value("${app.internal-key}") String key, @Value("${app.identity-url}") String identityUrl, org.springframework.jdbc.core.JdbcTemplate db, org.springframework.mail.javamail.JavaMailSender mail, @Value("${app.mail.enabled}") boolean enabled, @Value("${app.mail.from}") String from){
        this.key=key; this.db=db; this.mail=mail; this.enabled=enabled; this.from=from;
        db.execute("CREATE TABLE IF NOT EXISTS sent_notifications (event_key VARCHAR(200) PRIMARY KEY, sent_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
        var factory=new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(8));
        appointments=RestClient.builder().baseUrl(url).requestFactory(factory).defaultHeader("X-Internal-Key",key).build();
        identity=RestClient.builder().baseUrl(identityUrl).requestFactory(factory).defaultHeader("X-Internal-Key",key).build();
    }
    public static void main(String[] args){SpringApplication.run(NotificationApplication.class,args);}
    @GetMapping("/internal/notifications")
    List<?> reminders(@RequestHeader("X-Internal-Key") String supplied,@RequestHeader("X-User") long user,@RequestHeader("X-Role") String role){
        if(!MessageDigest.isEqual(key.getBytes(StandardCharsets.UTF_8),supplied.getBytes(StandardCharsets.UTF_8))||!"PATIENT".equals(role))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        List<?> result=appointments.get().uri("/internal/reminders").header("X-User",Long.toString(user)).header("X-Role",role).retrieve().body(List.class);
        return result==null?List.of():result;
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=60000, initialDelay=15000)
    public void sendReminders(){
        if(!enabled || from.isBlank()) return;
        try {
            Visit[] visits=appointments.get().uri("/internal/admin/visits").header("X-Role","ADMIN").retrieve().body(Visit[].class);
            if(visits==null)return;
            var now=java.time.LocalDateTime.now(java.time.ZoneId.of("Africa/Casablanca"));
            for(Visit v:visits){
                if(!"CONFIRMED".equals(v.status()) || !v.startsAt().isAfter(now))continue;
                try {
                    long minutes=java.time.Duration.between(now,v.startsAt()).toMinutes();
                    if(minutes<=60)send(v,"1h","Rappel : votre rendez-vous approche");
                    else if(minutes<=1440)send(v,"24h","Rappel : votre rendez-vous dans les prochaines 24 heures");
                }catch(Exception ex){LOG.warn("Notification non envoyée pour le rendez-vous {}",v.id());}
            }
        }catch(Exception ex){LOG.warn("Vérification des rappels indisponible");}
    }
    private void send(Visit v,String type,String subject){
        String event=v.id()+":"+v.startsAt()+":"+type;
        if(db.queryForObject("SELECT COUNT(*) FROM sent_notifications WHERE event_key=?",Integer.class,event)>0)return;
        Account a=identity.get().uri("/internal/accounts/{id}/session",v.patientId()).retrieve().body(Account.class);
        if(a==null||!a.active()||a.email()==null||a.email().endsWith("@demo.test"))return;
        var msg=new org.springframework.mail.SimpleMailMessage();
        msg.setFrom(from);msg.setTo(a.email());msg.setSubject("Appointe - "+subject);
        msg.setText("Bonjour, votre rendez-vous est prévu le "+v.startsAt().format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy à HH:mm"))+" (heure du Maroc). Consultez votre espace Appointe pour les détails.");
        mail.send(msg);
        db.update("INSERT INTO sent_notifications(event_key) VALUES (?)",event);
    }
}
