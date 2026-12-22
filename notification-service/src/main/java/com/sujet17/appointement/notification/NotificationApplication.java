package com.sujet17.appointement.notification;

import java.util.*;
import java.time.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootApplication
@RestController
public class NotificationApplication {
    private final RestClient appointments;
    private final String key;
    private final JdbcTemplate db;
    public NotificationApplication(@Value("${app.appointment-url}") String url,@Value("${app.internal-key}") String key,JdbcTemplate db){
        this.key=key;this.db=db;
        var factory=new org.springframework.http.client.JdkClientHttpRequestFactory(java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(8));
        appointments=RestClient.builder().baseUrl(url).requestFactory(factory).defaultHeader("X-Internal-Key",key).build();
        db.execute("CREATE TABLE IF NOT EXISTS inbox (patient_id BIGINT, event_key VARCHAR(200), title VARCHAR(100), detail VARCHAR(500), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, seen BOOLEAN DEFAULT FALSE, PRIMARY KEY(patient_id,event_key))");
        db.execute("CREATE TABLE IF NOT EXISTS visit_snapshot (patient_id BIGINT, visit_id BIGINT, signature VARCHAR(200), PRIMARY KEY(patient_id,visit_id))");
    }
    public static void main(String[] args){SpringApplication.run(NotificationApplication.class,args);}
    record Visit(long id,long slotId,String dentist,LocalDateTime startsAt,String status){}
    record Notice(String id,String title,String detail,LocalDateTime createdAt,boolean read){}
    private void authorize(String supplied,String role){
        if(!MessageDigest.isEqual(key.getBytes(StandardCharsets.UTF_8),supplied.getBytes(StandardCharsets.UTF_8))||!"PATIENT".equals(role))throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
    private void add(long user,String id,String title,String detail){
        try{db.update("INSERT INTO inbox(patient_id,event_key,title,detail) VALUES(?,?,?,?)",user,id,title,detail);}
        catch(org.springframework.dao.DuplicateKeyException ignored){}
    }
    @GetMapping("/internal/notifications")
    synchronized List<Notice> inbox(@RequestHeader("X-Internal-Key") String supplied,@RequestHeader("X-User") long user,@RequestHeader("X-Role") String role){
        authorize(supplied,role);
        Visit[] visits=appointments.get().uri("/internal/visits").header("X-User",Long.toString(user)).header("X-Role",role).retrieve().body(Visit[].class);
        var now=LocalDateTime.now(ZoneId.of("Africa/Casablanca"));
        if(visits!=null)for(Visit v:visits){
            String signature=v.slotId()+":"+v.startsAt()+":"+v.status();
            var old=db.queryForList("SELECT signature FROM visit_snapshot WHERE patient_id=? AND visit_id=?",String.class,user,v.id());
            String detail=v.dentist()+" — "+v.startsAt().format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy à HH:mm"));
            String prefix=v.id()+":"+signature;
            if(old.isEmpty()||!old.getFirst().equals(signature)){
                if("CANCELLED".equals(v.status())&&!old.isEmpty())add(user,prefix,"Rendez-vous annulé",detail);
                else if("CONFIRMED".equals(v.status())&&v.startsAt().isAfter(now))add(user,prefix,old.isEmpty()?"Rendez-vous confirmé":"Rendez-vous modifié",detail);
                db.update("""
    INSERT INTO visit_snapshot
        (patient_id, visit_id, signature)
    VALUES (?, ?, ?)
    ON CONFLICT (patient_id, visit_id)
    DO UPDATE SET signature = EXCLUDED.signature
    """, user, v.id(), signature);
            }
            if("CONFIRMED".equals(v.status())&&v.startsAt().isAfter(now)){
                long minutes=Duration.between(now,v.startsAt()).toMinutes();
                if(minutes<=60)add(user,prefix+":1h","Rappel : rendez-vous dans une heure",detail);
                else if(minutes<=1440)add(user,prefix+":24h","Rappel : rendez-vous dans les 24 heures",detail);
            }
        }
        // Synchroniser les offres en attente avec la cloche existante.
        try {
            Map[] waiting=appointments.get().uri("/internal/waiting-list")
                .header("X-User",Long.toString(user)).header("X-Role",role)
                .retrieve().body(Map[].class);
            if(waiting!=null)for(Map w:waiting){
                String status=String.valueOf(w.get("status"));
                Object id=w.get("id");
                if("OFFERED".equals(status)){
                    String detail="Un créneau est libre pour le "+w.get("requested_date")+
                        ". Confirmez votre réservation dans la rubrique Mes rendez-vous (15 minutes maximum).";
                    add(user,"waitlist-offer-"+id,"Créneau disponible !",detail);
                }
            }
        } catch(org.springframework.web.client.RestClientException ignored) {
            // Une panne de la liste d'attente ne doit pas bloquer les rappels existants.
        }
        return db.query("SELECT * FROM inbox WHERE patient_id=? ORDER BY created_at DESC LIMIT 100",(rs,i)->new Notice(rs.getString("event_key"),rs.getString("title"),rs.getString("detail"),rs.getObject("created_at",LocalDateTime.class),rs.getBoolean("seen")),user);
    }
    @PostMapping("/internal/notifications/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void read(@RequestHeader("X-Internal-Key") String supplied,@RequestHeader("X-User") long user,@RequestHeader("X-Role") String role){
        authorize(supplied,role);db.update("UPDATE inbox SET seen=TRUE WHERE patient_id=?",user);
    }
}
