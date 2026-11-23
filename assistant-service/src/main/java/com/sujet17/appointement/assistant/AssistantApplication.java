package com.sujet17.appointement.assistant;
import java.util.*;
import java.text.Normalizer;
import java.net.http.HttpClient;
import java.time.Duration;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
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
public class AssistantApplication {
    private final RestClient appointments;
    private final String key;
    public AssistantApplication(@Value("${app.appointment-url}") String url, @Value("${app.internal-key}") String key) {
        this.key=key;
        var factory=new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(8));
        appointments=RestClient.builder().baseUrl(url).requestFactory(factory).defaultHeader("X-Internal-Key",key).build();
    }
    public static void main(String[] args){SpringApplication.run(AssistantApplication.class,args);}
    record Question(long doctorId,String message){}
    record Answer(String reply,List<?> slots){}
    @PostMapping("/internal/assistant")
    Answer answer(@RequestHeader("X-Internal-Key") String supplied,@RequestHeader("X-User") long user,
                  @RequestHeader("X-Role") String role,@RequestBody Question question){
        if(!MessageDigest.isEqual(key.getBytes(StandardCharsets.UTF_8),supplied.getBytes(StandardCharsets.UTF_8)) || !"PATIENT".equals(role))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if(question.doctorId()<=0 || question.message()==null || question.message().isBlank() || question.message().length()>1000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Choisissez un médecin et saisissez votre préférence.");
        String message=Normalizer.normalize(question.message().toLowerCase(Locale.ROOT),Normalizer.Form.NFD).replaceAll("\\p{M}","");
        String preference=message.contains("apres-midi")||message.contains("apres midi")||message.contains("soir")?"apres-midi":message.contains("matin")?"matin":"";
        List<?> slots=appointments.get().uri("/internal/dentists/{id}/slots?recommended=true&preference={preference}",question.doctorId(),preference)
            .header("X-User",Long.toString(user)).retrieve().body(List.class);
        if(slots==null||slots.isEmpty()) return new Answer("Aucun créneau disponible pour ce médecin.",List.of());
        return new Answer("Voici les créneaux disponibles classés selon vos préférences et votre historique. Vérifiez puis confirmez votre choix.",slots);
    }
}
