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
    private final boolean demo;

    Portal(@Value("${app.identity-url}") String identityUrl,
           @Value("${app.appointment-url}") String appointmentUrl,
           @Value("${app.internal-key}") String key,
           @Value("${app.demo}") boolean demo,
           @Value("${app.demo-password}") String demoPassword) {
        this.demo = demo && "DemoDental2026!".equals(demoPassword);
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(8));
        identity = client(factory, identityUrl, key);
        appointments = client(factory, appointmentUrl, key);
    }

    private RestClient client(JdkClientHttpRequestFactory factory, String url, String key) {
        return RestClient.builder().requestFactory(factory).baseUrl(url)
                .defaultHeader("X-Internal-Key", key).build();
    }

    record User(long id, String name, String email, String role) {}
    record SlotChoice(long slotId) {}
    record Reservation(long slotId, String patientName) {}

    @GetMapping("/session")
    Map<String, Object> session(HttpServletRequest request) {
        User user = currentUser(request);
        var now = LocalDateTime.now(ZoneId.of("Africa/Casablanca"));
        return Map.of("user", user == null ? Map.of() : user, "today", now.toLocalDate(),
                "now", now, "zone", "Africa/Casablanca", "demo", demo);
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

    @GetMapping("/dentists")
    ResponseEntity<byte[]> dentists() {
        return forward(HttpMethod.GET, "/dentists", null, null);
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

    @GetMapping("/visits")
    ResponseEntity<byte[]> visits(HttpServletRequest request) {
        return forward(HttpMethod.GET, "/visits", requireUser(request), null);
    }

    @PostMapping("/visits")
    ResponseEntity<byte[]> reserve(@RequestHeader("X-Portal-Request") String marker,
                                   @RequestBody SlotChoice choice, HttpServletRequest request) {
        User user = requireUser(request);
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
        return session == null ? null : (User) session.getAttribute("user");
    }

    private User requireUser(HttpServletRequest request) {
        User user = currentUser(request);
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Connectez-vous pour continuer.");
        }
        return user;
    }
}
