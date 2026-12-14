package com.sujet17.appointement.web;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

@RestController
@RequestMapping("/api")
class Portal {
    private final RestClient identity;
    private final RestClient appointments;
    private final RestClient doctors;
    private final RestClient assistant;
    private final RestClient notifications;

    Portal(@Value("${app.identity-url}") String identityUrl,
           @Value("${app.appointment-url}") String appointmentUrl,
           @Value("${app.doctor-url}") String doctorUrl,
           @Value("${ASSISTANT_URL:http://127.0.0.1:8083}") String assistantUrl,
           @Value("${NOTIFICATION_URL:http://127.0.0.1:8084}") String notificationUrl,
           @Value("${app.internal-key}") String key) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(8));
        identity = client(factory, identityUrl, key);
        appointments = client(factory, appointmentUrl, key);
        doctors = client(factory, doctorUrl, key);
        notifications = client(factory, notificationUrl, key);
        var aiFactory=new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        aiFactory.setReadTimeout(Duration.ofSeconds(65));
        assistant=client(aiFactory,assistantUrl,key);
    }

    private RestClient client(JdkClientHttpRequestFactory factory, String url, String key) {
        return RestClient.builder().requestFactory(factory).baseUrl(url)
                .defaultHeader("X-Internal-Key", key).build();
    }

    record User(long id, String name, String email, String role, boolean active, long sessionVersion) {}
    record SlotChoice(long slotId) {}
    record Reservation(long slotId, String patientName) {}

    @GetMapping("/session")
    Map<String, Object> session(HttpServletRequest request) {
        User user = currentUser(request);
        var now = LocalDateTime.now(ZoneId.of("Africa/Casablanca"));
        return Map.of("user", user == null ? Map.of() : user, "today", now.toLocalDate(),
                "now", now, "zone", "Africa/Casablanca");
    }

    @PostMapping("/session")
    User login(@RequestHeader("X-Portal-Request") String marker, @RequestBody byte[] input,
               HttpServletRequest request) {
        User user = identity.post().uri("/internal/accounts/login")
                .contentType(MediaType.APPLICATION_JSON).body(input).retrieve().body(User.class);
        HttpSession previous = request.getSession(false);
        if (previous != null) {
            previous.invalidate();
        }
        request.getSession().setAttribute("user", user);
        return user;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    void register(@RequestHeader("X-Portal-Request") String marker, @RequestBody byte[] input) {
        identity.post().uri("/internal/accounts/register").contentType(MediaType.APPLICATION_JSON)
                .body(input).retrieve().toBodilessEntity();
    }

    @DeleteMapping("/session")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(@RequestHeader("X-Portal-Request") String marker, HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
    }

    @PostMapping("/assistant")
    ResponseEntity<byte[]> assistant(@RequestHeader("X-Portal-Request") String marker,@RequestBody byte[] input,HttpServletRequest request){
        User user=requireUser(request);
        if(!"PATIENT".equals(user.role()))throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return assistant.post().uri("/internal/assistant").header("X-User",Long.toString(user.id())).header("X-Role",user.role()).contentType(MediaType.APPLICATION_JSON).body(input).retrieve().toEntity(byte[].class);
    }
    @GetMapping("/dentists")
    java.util.List<Map> dentists(HttpServletRequest request) {
        User viewer=currentUser(request);
        Map[] profiles=doctors.get().uri("/internal/doctors").retrieve().body(Map[].class);
        if(viewer!=null && "ADMIN".equals(viewer.role())) return java.util.Arrays.asList(profiles);
        User[] accounts=identity.get().uri("/internal/accounts/all").header("X-Role","ADMIN").retrieve().body(User[].class);
        var active=java.util.Arrays.stream(accounts).filter(u->u.active()&&"DENTIST".equals(u.role())).map(User::id).collect(java.util.stream.Collectors.toSet());
        return java.util.Arrays.stream(profiles).filter(d->active.contains(Long.parseLong(String.valueOf(d.get("id"))))).toList();
    }

    @GetMapping("/dentists/{id}/slots")
    ResponseEntity<byte[]> slots(@PathVariable long id, @RequestParam(required=false) String preference,
                                 @RequestParam(defaultValue="false") boolean recommended, HttpServletRequest request) {
        String path = UriComponentsBuilder.fromPath("/dentists/{id}/slots")
                .queryParam("recommended", recommended)
                .queryParam("preference", switch (preference == null ? "" : preference) {
                    case "matin", "apres-midi" -> preference;
                    default -> "";
                }).buildAndExpand(id).toUriString();
        return forward(HttpMethod.GET, path, currentUser(request), null);
    }


    @GetMapping("/dentists/{id}/waiting-day")
    ResponseEntity<byte[]> waitingDay(@PathVariable long id,@RequestParam String date,HttpServletRequest request) {
        var uri=UriComponentsBuilder.fromPath("/dentists/{id}/waiting-day").queryParam("date",date).buildAndExpand(id).toUriString();
        return forward(HttpMethod.GET,uri,currentUser(request),null);
    }
    @GetMapping("/waiting-list")
    ResponseEntity<byte[]> waitingList(HttpServletRequest request){
        User user=requireUser(request);
        if(!"PATIENT".equals(user.role()))throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return forward(HttpMethod.GET,"/waiting-list",user,null);
    }
    @PostMapping("/waiting-list")
    ResponseEntity<byte[]> joinWaiting(@RequestHeader("X-Portal-Request") String marker,@RequestBody byte[] body,HttpServletRequest request){
        User user=requireUser(request);
        if(!"PATIENT".equals(user.role()))throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return forward(HttpMethod.POST,"/waiting-list",user,body);
    }
    @PostMapping("/waiting-list/{id}/confirm")
    ResponseEntity<byte[]> confirmWaiting(@RequestHeader("X-Portal-Request") String marker,@PathVariable long id,HttpServletRequest request){
        User user=requireUser(request);
        if(!"PATIENT".equals(user.role()))throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return forward(HttpMethod.POST,"/waiting-list/"+id+"/confirm",user,Map.of("patientName",user.name()));
    }
    @DeleteMapping("/waiting-list/{id}")
    ResponseEntity<byte[]> leaveWaiting(@RequestHeader("X-Portal-Request") String marker,@PathVariable long id,HttpServletRequest request){
        User user=requireUser(request);
        if(!"PATIENT".equals(user.role()))throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return forward(HttpMethod.DELETE,"/waiting-list/"+id,user,null);
    }

    @GetMapping("/notifications")
    ResponseEntity<byte[]> notifications(HttpServletRequest request){
        User user=requireUser(request);
        if(!"PATIENT".equals(user.role()))throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return notifications.get().uri("/internal/notifications").header("X-User",Long.toString(user.id())).header("X-Role",user.role()).retrieve().toEntity(byte[].class);
    }
    @PostMapping("/notifications/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void readNotifications(@RequestHeader("X-Portal-Request") String marker,HttpServletRequest request){
        User user=requireUser(request);
        if(!"PATIENT".equals(user.role()))throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        notifications.post().uri("/internal/notifications/read").header("X-User",Long.toString(user.id())).header("X-Role",user.role()).retrieve().toBodilessEntity();
    }
    @GetMapping("/visits")
    ResponseEntity<byte[]> visits(HttpServletRequest request) {
        return forward(HttpMethod.GET, "/visits", requireUser(request), null);
    }

    @PostMapping("/visits")
    ResponseEntity<byte[]> reserve(@RequestHeader("X-Portal-Request") String marker,
                                   @RequestBody SlotChoice choice, HttpServletRequest request) {
        User user = requireUser(request);
        if (!"PATIENT".equals(user.role())) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return forward(HttpMethod.POST, "/visits", user, new Reservation(choice.slotId(), user.name()));
    }

    @PutMapping("/visits/{id}")
    ResponseEntity<byte[]> move(@RequestHeader("X-Portal-Request") String marker,
                                @PathVariable long id, @RequestBody SlotChoice choice, HttpServletRequest request) {
        User user = requireUser(request);
        return forward(HttpMethod.PUT, "/visits/" + id, user, new Reservation(choice.slotId(), user.name()));
    }

    @DeleteMapping("/visits/{id}")
    ResponseEntity<byte[]> cancel(@RequestHeader("X-Portal-Request") String marker, @PathVariable long id,
                                  HttpServletRequest request) {
        return forward(HttpMethod.DELETE, "/visits/" + id, requireUser(request), null);
    }

    @GetMapping("/schedule")
    ResponseEntity<byte[]> schedule(HttpServletRequest request) {
        return forward(HttpMethod.GET, "/schedule", requireUser(request), null);
    }

    @PostMapping("/schedule")
    ResponseEntity<byte[]> addSlots(@RequestHeader("X-Portal-Request") String marker,
                                    @RequestBody byte[] input, HttpServletRequest request) {
        return forward(HttpMethod.POST, "/schedule", requireUser(request), input);
    }

    @DeleteMapping("/schedule/{id}")
    ResponseEntity<byte[]> removeSlot(@RequestHeader("X-Portal-Request") String marker,
                                      @PathVariable long id, HttpServletRequest request) {
        return forward(HttpMethod.DELETE, "/schedule/" + id, requireUser(request), null);
    }

    private User requireAdmin(HttpServletRequest request) {
        User user = requireUser(request);
        if (!"ADMIN".equals(user.role())) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return user;
    }
    @GetMapping("/admin/accounts")
    ResponseEntity<byte[]> adminAccounts(HttpServletRequest request) {
        requireAdmin(request);
        return identity.get().uri("/internal/accounts/all").header("X-Role","ADMIN").retrieve().toEntity(byte[].class);
    }
    @GetMapping({"/admin/visits","/admin/appointments"})
    ResponseEntity<byte[]> adminVisits(HttpServletRequest request) {
        return forward(HttpMethod.GET,"/admin/visits",requireAdmin(request),null);
    }
    @GetMapping("/admin/patients")
    User[] patients(HttpServletRequest request) {
        requireAdmin(request);
        return java.util.Arrays.stream(identity.get().uri("/internal/accounts/all").header("X-Role","ADMIN").retrieve().body(User[].class)).filter(u->"PATIENT".equals(u.role())).toArray(User[]::new);
    }
    @GetMapping("/admin/doctors")
    User[] doctorAccounts(HttpServletRequest request) {
        requireAdmin(request);
        return java.util.Arrays.stream(identity.get().uri("/internal/accounts/all").header("X-Role","ADMIN").retrieve().body(User[].class)).filter(u->"DENTIST".equals(u.role())).toArray(User[]::new);
    }
    @PatchMapping("/admin/doctors/{id}/status")
    ResponseEntity<Void> doctorStatus(@RequestHeader("X-Portal-Request") String marker,@PathVariable long id,@RequestBody byte[] input,HttpServletRequest request) {
        requireAdmin(request);
        return identity.patch().uri("/internal/accounts/doctors/{id}/status",id).header("X-Role","ADMIN").contentType(MediaType.APPLICATION_JSON).body(input).retrieve().toBodilessEntity();
    }
    @PutMapping("/admin/doctors/{id}/password")
    ResponseEntity<Void> doctorPassword(@RequestHeader("X-Portal-Request") String marker,@PathVariable long id,@RequestBody byte[] input,HttpServletRequest request) {
        requireAdmin(request);
        return identity.put().uri("/internal/accounts/doctors/{id}/password",id).header("X-Role","ADMIN").contentType(MediaType.APPLICATION_JSON).body(input).retrieve().toBodilessEntity();
    }
    @PostMapping("/admin/patients/{id}/password")
    ResponseEntity<byte[]> patientPassword(@RequestHeader("X-Portal-Request") String marker,
            @PathVariable long id, HttpServletRequest request) {
        requireAdmin(request);
        byte[] result = identity.post().uri("/internal/accounts/patients/{id}/password", id)
                .header("X-Role","ADMIN").retrieve().body(byte[].class);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON).body(result);
    }
    record DoctorInput(String name,String email,String password,String specialty,String city,String phone,String address,String description){}
    @PostMapping("/admin/doctors")
    ResponseEntity<?> createDoctor(@RequestHeader("X-Portal-Request") String marker,@RequestBody DoctorInput input,HttpServletRequest request) {
        requireAdmin(request);
        if(input.specialty()==null||input.specialty().isBlank()||input.specialty().length()>100||input.city()==null||input.city().isBlank()||input.city().length()>100)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Spécialité ou ville invalide.");
        if(input.name()==null||input.email()==null||input.password()==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        User account=identity.post().uri("/internal/accounts/doctors").header("X-Role","ADMIN").contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("name",input.name(),"email",input.email(),"password",input.password())).retrieve().body(User.class);
        try {
            return doctors.post().uri("/internal/doctors").header("X-Role","ADMIN").contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("id",account.id(),"name",account.name(),"specialty",input.specialty(),"city",input.city(),"phone",input.phone()==null?"":input.phone(),"address",input.address()==null?"":input.address(),"description",input.description()==null?"":input.description())).retrieve().toEntity(byte[].class);
        } catch (org.springframework.web.client.RestClientException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"Compte créé (ID "+account.id()+"), profil à compléter après rétablissement du service.");
        }
    }
    @PostMapping("/admin/profiles")
    ResponseEntity<byte[]> completeProfile(@RequestHeader("X-Portal-Request") String marker,@RequestBody Map<String,Object> input,HttpServletRequest request) {
        requireAdmin(request);
        User[] accounts=identity.get().uri("/internal/accounts/all").header("X-Role","ADMIN").retrieve().body(User[].class);
        String id=String.valueOf(input.get("id"));
        User account=java.util.Arrays.stream(accounts).filter(u->Long.toString(u.id()).equals(id)&&"DENTIST".equals(u.role())).findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));
        return doctors.post().uri("/internal/doctors").header("X-Role","ADMIN").contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("id",account.id(),"name",account.name(),"specialty",String.valueOf(input.getOrDefault("specialty","")),"city",String.valueOf(input.getOrDefault("city","")),"phone",String.valueOf(input.getOrDefault("phone","")),"address",String.valueOf(input.getOrDefault("address","")),"description",String.valueOf(input.getOrDefault("description","")))).retrieve().toEntity(byte[].class);
    }

    private ResponseEntity<byte[]> forward(HttpMethod method, String path, User user, Object input) {
        var outgoing = appointments.method(method).uri("/internal" + path);
        if (user != null) {
            outgoing.header("X-User", Long.toString(user.id())).header("X-Role", user.role());
        }
        if (input != null) {
            outgoing.contentType(MediaType.APPLICATION_JSON).body(input);
        }
        var response = outgoing.retrieve().toEntity(byte[].class);
        return ResponseEntity.status(response.getStatusCode()).contentType(MediaType.APPLICATION_JSON)
                .body(response.getBody());
    }

    @ExceptionHandler(RestClientResponseException.class)
    ResponseEntity<?> upstreamError(RestClientResponseException exception) {
        if (exception.getStatusCode().is5xxServerError()) {
            return ResponseEntity.status(502).body(Map.of("message", "Un service a rencontré une erreur."));
        }
        return ResponseEntity.status(exception.getStatusCode()).contentType(MediaType.APPLICATION_JSON)
                .body(exception.getResponseBodyAsByteArray());
    }

    @ExceptionHandler(ResourceAccessException.class)
    ResponseEntity<?> unreachable() {
        return ResponseEntity.status(503).body(Map.of("message", "Service indisponible. Réessayez dans un instant."));
    }

    private User currentUser(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if(session==null) return null;
        User user=(User)session.getAttribute("user");
        if(user==null) return null;
        User fresh=identity.get().uri("/internal/accounts/{id}/session",user.id()).retrieve().body(User.class);
        if(fresh==null || !fresh.active() || fresh.sessionVersion()!=user.sessionVersion()){session.invalidate();return null;}
        return fresh;
    }

    private User requireUser(HttpServletRequest request) {
        User user = currentUser(request);
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Connectez-vous pour continuer.");
        }
        return user;
    }
}
