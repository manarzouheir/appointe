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
    private final RestClient ollama;
    private final String model;
    public AssistantApplication(@Value("${app.appointment-url}") String url, @Value("${app.internal-key}") String key, @Value("${OLLAMA_URL:http://127.0.0.1:11434}") String ollamaUrl, @Value("${OLLAMA_MODEL:qwen2.5:3b}") String model) {
        this.key=key; this.model=model;
        var aiFactory=new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        aiFactory.setReadTimeout(Duration.ofSeconds(45));
        ollama=RestClient.builder().baseUrl(ollamaUrl).requestFactory(aiFactory).build();
        var factory=new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(8));
        appointments=RestClient.builder().baseUrl(url).requestFactory(factory).defaultHeader("X-Internal-Key",key).build();
    }
    public static void main(String[] args){SpringApplication.run(AssistantApplication.class,args);}
    record Question(long doctorId,String message){}
    record Answer(String reply,List<Slot> slots,boolean ai){}
    record Generated(String response){}
    record Slot(long id,long dentistId,java.time.LocalDateTime startsAt,boolean booked){}
    @PostMapping("/internal/assistant")
    Answer answer(@RequestHeader("X-Internal-Key") String supplied,@RequestHeader("X-User") long user,
                  @RequestHeader("X-Role") String role,@RequestBody Question question){
        if(!MessageDigest.isEqual(key.getBytes(StandardCharsets.UTF_8),supplied.getBytes(StandardCharsets.UTF_8)) || !"PATIENT".equals(role))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if(question.doctorId()<=0 || question.message()==null || question.message().isBlank() || question.message().length()>1000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Choisissez un médecin et saisissez votre préférence.");
        String message=Normalizer.normalize(question.message().toLowerCase(Locale.ROOT),Normalizer.Form.NFD).replaceAll("\\p{M}","");
        String preference=message.contains("apres-midi")||message.contains("apres midi")||message.contains("soir")?"apres-midi":message.contains("matin")?"matin":"";
        Slot[] available=appointments.get().uri("/internal/dentists/{id}/slots",question.doctorId())
            .header("X-User",Long.toString(user)).retrieve().body(Slot[].class);
        var today=java.time.LocalDate.now();
        java.time.LocalDate target=null;
        if(message.contains("apres-demain")||message.contains("apres demain"))target=today.plusDays(2);
        else if(message.contains("demain"))target=today.plusDays(1);
        else if(message.contains("aujourd"))target=today;
        var iso=java.util.regex.Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}\\b").matcher(message);
        if(iso.find())try{target=java.time.LocalDate.parse(iso.group());}catch(java.time.DateTimeException ex){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Date invalide.");}
        if(target==null){
            String[] days={"lundi","mardi","mercredi","jeudi","vendredi","samedi","dimanche"};
            for(int i=0;i<days.length;i++)if(message.contains(days[i])){target=today.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.of(i+1)));break;}
        }
        var hour=java.util.regex.Pattern.compile("(\\d{1,2})\\s*(?:h|:)(?:\\s*(\\d{2}))?").matcher(message);
        java.time.LocalTime requested=null;
        if(hour.find())try{requested=java.time.LocalTime.of(Integer.parseInt(hour.group(1)),hour.group(2)==null?0:Integer.parseInt(hour.group(2)));}catch(java.time.DateTimeException ex){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Heure invalide.");}
        final var date=target; final var clock=requested;
        boolean after=message.contains("apres"),before=message.contains("avant");
        List<Slot> slots=available==null?List.of():Arrays.stream(available)
            .filter(x->!x.booked()&&x.startsAt().isAfter(java.time.LocalDateTime.now()))
            .filter(x->date==null||x.startsAt().toLocalDate().equals(date))
            .filter(x->preference.isEmpty()||(preference.equals("matin")?x.startsAt().getHour()<12:x.startsAt().getHour()>=12))
            .filter(x->clock==null||(after?!x.startsAt().toLocalTime().isBefore(clock):before?!x.startsAt().toLocalTime().isAfter(clock):x.startsAt().toLocalTime().equals(clock)))
            .sorted(Comparator.comparing(Slot::startsAt)).limit(4).toList();
        return new Answer(slots.isEmpty()?"Aucun créneau correspondant.":"Voici les créneaux disponibles.",slots,false);
    }
}
