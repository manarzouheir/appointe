package com.sujet17.appointement.appointment;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class Agenda {
    private static final ZoneId ZONE = ZoneId.of("Africa/Casablanca");
    private final JdbcTemplate database;

    Agenda(JdbcTemplate database) { this.database = database; }

    record Dentist(long id, String name, String specialty, String city, String initials) {}
    record Slot(long id, long dentistId, LocalDateTime startsAt, boolean booked) {}
    record Visit(long id, long slotId, long dentistId, String dentist, String patient,
                 LocalDateTime startsAt, String status) {}

    private static final String SLOT_QUERY = """
            SELECT s.*, EXISTS(SELECT 1 FROM appointments a WHERE a.active_slot=s.id) AS booked
            FROM slots s
            """;
    private static final String VISIT_QUERY = """
            SELECT a.id,a.slot_id,s.dentist_id,d.name,a.patient_name,a.starts_at,a.status
            FROM appointments a JOIN slots s ON s.id=a.slot_id JOIN dentists d ON d.id=s.dentist_id
            """;

    @Bean
    ApplicationRunner demoAgenda(@Value("${app.demo}") boolean demo) {
        return args -> {
            if (!demo || database.queryForObject("SELECT COUNT(*) FROM dentists", Integer.class) > 0) {
                return;
            }
            database.batchUpdate("INSERT INTO dentists VALUES (?,?,?,?,?)", List.of(
                new Object[]{2L, "Dr Amine Karim", "Médecine générale", "Casablanca", "AK"},
                new Object[]{3L, "Dre Salma Bennani", "Cardiologie", "Rabat", "SB"},
                new Object[]{4L, "Dr Yassine Idrissi", "Dermatologie", "Casablanca", "YI"}
            ));
            for (long dentist = 2; dentist <= 4; dentist++) {
                for (int day = 1; day <= 10; day++) {
                    LocalDate date = LocalDate.now(ZONE).plusDays(day);
                    if (date.getDayOfWeek() != DayOfWeek.SUNDAY) {
                        for (int hour : new int[]{9, 10, 11, 14, 15, 16}) {
                            database.update("INSERT INTO slots(dentist_id,starts_at) VALUES (?,?)",
                                dentist, date.atTime(hour, dentist == 3 ? 30 : 0));
                        }
                    }
                }
            }
        };
    }

    @Transactional
    public Dentist addDoctor(long id, String name, String specialty, String city) {
        if (id <= 0 || name == null || specialty == null || city == null ||
            name.isBlank() || specialty.isBlank() || city.isBlank() ||
            name.strip().length() > 100 || specialty.strip().length() > 100 || city.strip().length() > 100)
            throw error(HttpStatus.BAD_REQUEST, "Profil médecin invalide.");
        String initials = java.util.Arrays.stream(name.strip().split("\\s+"))
            .limit(2).map(word -> word.substring(0, 1).toUpperCase(Locale.ROOT))
            .collect(java.util.stream.Collectors.joining());
        try {
            database.update("INSERT INTO dentists(id,name,specialty,city,initials) VALUES (?,?,?,?,?)",
                id, name.strip(), specialty.strip(), city.strip(), initials);
        } catch (DuplicateKeyException ex) {
            throw error(HttpStatus.CONFLICT, "Ce profil existe déjà.");
        }
        return new Dentist(id, name.strip(), specialty.strip(), city.strip(), initials);
    }

    List<Visit> allVisits() {
        return database.query(VISIT_QUERY + " ORDER BY a.starts_at", (rs, row) -> readVisit(rs));
    }

    List<Visit> upcoming(long patient) {
        LocalDateTime start = now();
        return database.query(VISIT_QUERY + " WHERE a.patient_id=? AND a.status='CONFIRMED' AND a.starts_at>? AND a.starts_at<=? ORDER BY a.starts_at",
            (rs, row) -> readVisit(rs), patient, start, start.plusHours(24));
    }

    List<Dentist> dentists() {
        return database.query("SELECT * FROM dentists ORDER BY id", (rs, row) ->
                new Dentist(rs.getLong("id"), rs.getString("name"), rs.getString("specialty"),
                    rs.getString("city"), rs.getString("initials")));
    }

    List<Slot> available(long dentist, Long patient, String preference, boolean recommended) {
        List<Slot> slots = database.query(SLOT_QUERY + """
                WHERE s.dentist_id=? AND NOT s.retired AND s.starts_at>? AND s.starts_at<?
                AND NOT EXISTS(SELECT 1 FROM appointments a WHERE a.active_slot=s.id)
                AND NOT EXISTS(SELECT 1 FROM appointments a WHERE a.patient_id=? AND a.active_start=s.starts_at)
                ORDER BY s.starts_at
                """, (rs, row) -> readSlot(rs), dentist, now(), now().plusDays(60), patient);
        if (!recommended) {
            return slots;
        }
        String period = preference == null ? "" : preference.toLowerCase(Locale.ROOT);
        List<LocalDateTime> history = patient == null ? List.of() : database.query("""
                SELECT starts_at FROM appointments WHERE patient_id=? AND status='CONFIRMED'
                AND starts_at<? ORDER BY starts_at DESC LIMIT 20
                """, (rs, row) -> rs.getObject(1, LocalDateTime.class), patient, now());
        long mornings = history.stream().filter(date -> date.getHour() < 12).count();
        String habitual = mornings * 2 == history.size() ? "" : mornings * 2 > history.size() ? "matin" : "apres-midi";
        return slots.stream().sorted(Comparator.comparingInt((Slot s) -> {
            String part = s.startsAt().getHour() < 12 ? "matin" : "apres-midi";
            return (part.equals(period) ? -2 : 0) + (part.equals(habitual) ? -1 : 0);
        }).thenComparing(Slot::startsAt)).limit(4).toList();
    }

    List<Slot> schedule(long dentist) {
        return database.query(SLOT_QUERY + " WHERE s.dentist_id=? AND NOT s.retired AND s.starts_at>? ORDER BY s.starts_at",
                (rs, row) -> readSlot(rs), dentist, now());
    }

    List<Visit> visits(long user, boolean dentist) {
        return database.query(VISIT_QUERY + (dentist ? " WHERE s.dentist_id=?" : " WHERE a.patient_id=?")
                + " ORDER BY a.starts_at", (rs, row) -> readVisit(rs), user);
    }

    @Transactional
    public long addSlots(long dentist, String date, String start, String end) {
        try {
            LocalDate day = LocalDate.parse(date == null ? "" : date);
            LocalTime from = LocalTime.parse(start == null ? "" : start);
            LocalTime until = LocalTime.parse(end == null ? "" : end);
            if (!from.isBefore(until) || !halfHour(from) || !halfHour(until)
                    || !day.atTime(from).isAfter(now()) || day.isAfter(now().toLocalDate().plusDays(59))) {
                throw error(HttpStatus.BAD_REQUEST, "Choisissez une date future sur 60 jours et des horaires par demi-heure.");
            }
            return createSlots(dentist, day.atTime(from), day.atTime(until));
        } catch (DateTimeParseException exception) {
            throw error(HttpStatus.BAD_REQUEST, "La date ou l’heure est invalide.");
        }
    }

    private long createSlots(long dentist, LocalDateTime from, LocalDateTime until) {
        if (database.queryForObject("SELECT COUNT(*) FROM dentists WHERE id=?", Integer.class, dentist) == 0) {
            throw error(HttpStatus.NOT_FOUND, "Profil médecin introuvable.");
        }
        long created = 0;
        for (LocalDateTime time = from; time.isBefore(until); time = time.plusMinutes(30)) {
            try {
                int reopened = database.update(
                    "UPDATE slots SET retired=FALSE WHERE dentist_id=? AND starts_at=? AND retired", dentist, time);
                created += reopened == 1 ? reopened
                    : database.update("INSERT INTO slots(dentist_id,starts_at) VALUES (?,?)", dentist, time);
            } catch (DuplicateKeyException ignored) {
                // An existing date and time is left in place.
            }
        }
        return created;
    }

    @Transactional
    public void deleteSlot(long dentist, long slotId) {
        Slot slot = getSlotForUpdate(slotId);
        if (slot.dentistId() != dentist) {
            throw error(HttpStatus.NOT_FOUND, "Créneau introuvable.");
        }
        if (!slot.startsAt().isAfter(now()) || database.queryForObject(
                "SELECT COUNT(*) FROM appointments WHERE active_slot=?", Integer.class, slotId) > 0) {
            throw error(HttpStatus.CONFLICT, "Ce créneau ne peut plus être retiré.");
        }
        database.update("UPDATE slots SET retired=TRUE WHERE id=?", slotId);
    }

    @Transactional
    public void reserve(long patient, String name, long slotId) {
        Slot slot = getSlotForUpdate(slotId);
        ensureAvailable(slot);
        try {
            database.update("INSERT INTO appointments(slot_id,patient_id,patient_name,starts_at) VALUES (?,?,?,?)",
                slotId, patient, name, slot.startsAt());
        } catch (DuplicateKeyException exception) {
            throw error(HttpStatus.CONFLICT, "Ce créneau est occupé ou vous avez déjà un rendez-vous à cette heure.");
        }
    }

    @Transactional
    public void move(long patient, long appointmentId, long slotId) {
        Visit visit = editableVisit(patient, appointmentId);
        if (visit.slotId() == slotId) {
            return;
        }
        Slot slot = getSlotForUpdate(slotId);
        ensureAvailable(slot);
        try {
            database.update("UPDATE appointments SET slot_id=?, starts_at=? WHERE id=?",
                    slotId, slot.startsAt(), appointmentId);
        } catch (DuplicateKeyException exception) {
            throw error(HttpStatus.CONFLICT, "Ce créneau est occupé ou vous avez déjà un rendez-vous à cette heure.");
        }
    }

    @Transactional
    public void cancel(long patient, long appointmentId) {
        editableVisit(patient, appointmentId);
        database.update("UPDATE appointments SET status='CANCELLED' WHERE id=?", appointmentId);
    }

    private Slot getSlotForUpdate(long id) {
        List<Slot> locked = database.query("SELECT * FROM slots WHERE id=? AND NOT retired FOR UPDATE", (rs, row) ->
                new Slot(rs.getLong("id"), rs.getLong("dentist_id"), rs.getObject("starts_at", LocalDateTime.class), false), id);
        if (locked.isEmpty()) {
            throw error(HttpStatus.NOT_FOUND, "Créneau introuvable.");
        }
        return locked.getFirst();
    }

    private Visit editableVisit(long patient, long id) {
        var locked = database.queryForList("SELECT id FROM appointments WHERE id=? AND patient_id=? FOR UPDATE", Long.class, id, patient);
        if (locked.isEmpty()) {
            throw error(HttpStatus.NOT_FOUND, "Rendez-vous introuvable.");
        }
        Visit visit = database.queryForObject(VISIT_QUERY + " WHERE a.id=?", (rs, row) -> readVisit(rs), id);
        if (!visit.startsAt().isAfter(now()) || !visit.status().equals("CONFIRMED")) {
            throw error(HttpStatus.CONFLICT, "Ce rendez-vous ne peut plus être modifié.");
        }
        return visit;
    }

    private void ensureAvailable(Slot slot) {
        if (!slot.startsAt().isAfter(now()) || database.queryForObject(
                "SELECT COUNT(*) FROM appointments WHERE active_slot=?", Integer.class, slot.id()) > 0) {
            throw error(HttpStatus.CONFLICT, "Le créneau n’est plus disponible.");
        }
    }

    private static boolean halfHour(LocalTime time) {
        return time.getMinute() % 30 == 0 && time.getSecond() == 0 && time.getNano() == 0;
    }

    private static Slot readSlot(ResultSet rs) throws SQLException {
        return new Slot(rs.getLong("id"), rs.getLong("dentist_id"),
            rs.getObject("starts_at", LocalDateTime.class), rs.getBoolean("booked"));
    }

    private static Visit readVisit(ResultSet rs) throws SQLException {
        return new Visit(rs.getLong("id"), rs.getLong("slot_id"), rs.getLong("dentist_id"),
            rs.getString("name"), rs.getString("patient_name"),
            rs.getObject("starts_at", LocalDateTime.class), rs.getString("status"));
    }

    private static LocalDateTime now() { return LocalDateTime.now(ZONE); }

    private static ResponseStatusException error(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }
}
