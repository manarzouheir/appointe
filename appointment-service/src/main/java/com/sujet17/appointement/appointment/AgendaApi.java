package com.sujet17.appointement.appointment;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/internal")
class AgendaApi {
    private final Agenda agenda;
    private final WaitingList waitingList;
    private final byte[] key;
    AgendaApi(Agenda agenda, WaitingList waitingList, @Value("${app.internal-key}") String key) {
        this.agenda = agenda;
        this.waitingList=waitingList;
        this.key = key.getBytes(StandardCharsets.UTF_8);
    }

    record Reservation(long slotId, String patientName) {}
    record Availability(String date, String start, String end) {}
    record WaitRequest(long dentistId, String date) {}
    record WaitConfirm(String patientName) {}

    @ModelAttribute
    void requireKey(@RequestHeader("X-Internal-Key") String provided) {
        if (!MessageDigest.isEqual(key, provided.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    @GetMapping("/admin/visits")
    List<Agenda.Visit> allVisits(@RequestHeader("X-Role") String role) {
        requireRole(role,"ADMIN"); return agenda.allVisits();
    }
    @GetMapping("/reminders")
    List<Agenda.Visit> reminders(@RequestHeader("X-User") long user,@RequestHeader("X-Role") String role) {
        requireRole(role,"PATIENT"); return agenda.upcoming(user);
    }
    @GetMapping("/history")
    List<java.time.LocalDateTime> history(@RequestHeader("X-User") long user,@RequestHeader("X-Role") String role) {
        requireRole(role,"PATIENT"); return agenda.history(user);
    }

    @GetMapping("/dentists/{dentist}/slots")
    List<Agenda.Slot> slots(@PathVariable long dentist, @RequestHeader(value="X-User", required=false) Long user,
                            @RequestParam(required=false) String preference,
                            @RequestParam(defaultValue="false") boolean recommended) {
        return agenda.available(dentist, user, preference, recommended);
    }

    @GetMapping("/visits")
    List<Agenda.Visit> visits(@RequestHeader("X-User") long user, @RequestHeader("X-Role") String role) {
        return agenda.visits(user, role.equals("DENTIST"));
    }

    @PostMapping("/visits")
    @ResponseStatus(HttpStatus.CREATED)
    void reserve(@RequestHeader("X-User") long user, @RequestHeader("X-Role") String role,
                 @RequestBody Reservation reservation) {
        requireRole(role, "PATIENT");
        agenda.reserve(user, reservation.patientName(), reservation.slotId());
    }

    @PutMapping("/visits/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void move(@RequestHeader("X-User") long user, @RequestHeader("X-Role") String role,
              @PathVariable long id, @RequestBody Reservation reservation) {
        requireRole(role, "PATIENT");
        agenda.move(user, id, reservation.slotId());
    }

    @DeleteMapping("/visits/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancel(@RequestHeader("X-User") long user, @RequestHeader("X-Role") String role, @PathVariable long id) {
        requireRole(role, "PATIENT");
        agenda.cancel(user, id);
    }

    @GetMapping("/schedule")
    List<Agenda.Slot> schedule(@RequestHeader("X-User") long user, @RequestHeader("X-Role") String role) {
        requireRole(role, "DENTIST");
        return agenda.schedule(user);
    }

    @PostMapping("/schedule")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Long> addSlots(@RequestHeader("X-User") long user, @RequestHeader("X-Role") String role,
                               @RequestBody Availability availability) {
        requireRole(role, "DENTIST");
        return Map.of("created", agenda.addSlots(user, availability.date(), availability.start(), availability.end()));
    }

    @DeleteMapping("/schedule/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteSlot(@RequestHeader("X-User") long user, @RequestHeader("X-Role") String role, @PathVariable long id) {
        requireRole(role, "DENTIST");
        agenda.deleteSlot(user, id);
    }


    @GetMapping("/dentists/{dentist}/waiting-day")
    Map<String,Object> waitingDay(@PathVariable long dentist,@RequestParam String date) {
        try {return waitingList.day(dentist,java.time.LocalDate.parse(date));}
        catch(java.time.format.DateTimeParseException e){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Date invalide.");}
    }
    @GetMapping("/waiting-list")
    List<Map<String,Object>> waiting(@RequestHeader("X-User") long user,@RequestHeader("X-Role") String role){
        requireRole(role,"PATIENT");return waitingList.entries(user);
    }
    @PostMapping("/waiting-list")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String,Object> joinWaiting(@RequestHeader("X-User") long user,@RequestHeader("X-Role") String role,@RequestBody WaitRequest input) {
        requireRole(role,"PATIENT");
        try{return waitingList.join(user,input.dentistId(),java.time.LocalDate.parse(input.date()));}
        catch(RuntimeException e){
            if(e instanceof java.time.format.DateTimeParseException || e instanceof NullPointerException)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Date invalide.");
            throw e;
        }
    }
    @PostMapping("/waiting-list/{id}/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void confirmWaiting(@RequestHeader("X-User") long user,@RequestHeader("X-Role") String role,@PathVariable long id,@RequestBody WaitConfirm input){
        requireRole(role,"PATIENT");waitingList.confirm(user,id,input.patientName());
    }
    @DeleteMapping("/waiting-list/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancelWaiting(@RequestHeader("X-User") long user,@RequestHeader("X-Role") String role,@PathVariable long id){
        requireRole(role,"PATIENT");waitingList.cancel(user,id);
    }

    private void requireRole(String actual, String expected) {
        if (!actual.equals(expected)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Action inaccessible pour ce rôle.");
        }
    }
}
