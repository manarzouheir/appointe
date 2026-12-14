package com.sujet17.appointement.appointment;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.client.RestClient;
import org.springframework.http.client.JdkClientHttpRequestFactory;

@Service
class Agenda {

    private static final ZoneId ZONE =
            ZoneId.of("Africa/Casablanca");

    private final JdbcTemplate database;
    private final WaitingList waitingList;
    private final RestClient doctors;
    private final RestClient identity;

    Agenda(
            JdbcTemplate database,
            WaitingList waitingList,
            @Value("${app.doctor-url}") String url,
            @Value("${app.identity-url}") String identityUrl,
            @Value("${app.internal-key}") String key
    ) {
        this.database = database;
        this.waitingList = waitingList;

        var factory = new JdkClientHttpRequestFactory(
                java.net.http.HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(3))
                        .build()
        );

        factory.setReadTimeout(Duration.ofSeconds(5));

        this.doctors = RestClient.builder()
                .baseUrl(url)
                .requestFactory(factory)
                .defaultHeader("X-Internal-Key", key)
                .build();
        this.identity=RestClient.builder().baseUrl(identityUrl).requestFactory(factory).defaultHeader("X-Internal-Key",key).build();
    }

    record Account(boolean active, String role) {}
    private boolean activeDoctor(long id) {
        try {
            Account account=identity.get().uri("/internal/accounts/{id}/session",id).retrieve().body(Account.class);
            return account!=null && account.active() && "DENTIST".equals(account.role());
        } catch (org.springframework.web.client.HttpClientErrorException.NotFound e) { return false; }
    }

    private Dentist doctor(long id) {
        return doctors.get()
                .uri("/internal/doctors/{id}", id)
                .retrieve()
                .body(Dentist.class);
    }

    record Dentist(
            long id,
            String name,
            String specialty,
            String city,
            String initials
    ) {}

    record Slot(
            long id,
            long dentistId,
            LocalDateTime startsAt,
            boolean booked
    ) {}

    record Visit(
            long id,
            long patientId,
            long slotId,
            long dentistId,
            String dentist,
            String patient,
            LocalDateTime startsAt,
            String status
    ) {}

    private static final String SLOT_QUERY = """
            SELECT s.*,
            EXISTS(
                SELECT 1 FROM appointments a
                WHERE a.active_slot = s.id
            ) AS booked
            FROM slots s
            """;

    private static final String VISIT_QUERY = """
            SELECT a.id, a.patient_id, a.slot_id, s.dentist_id,
                   a.patient_name, a.starts_at, a.status
            FROM appointments a
            JOIN slots s ON s.id = a.slot_id
            """;

    // Liste de tous les rendez-vous

    List<Visit> allVisits() {
        return database.query(
                VISIT_QUERY + " ORDER BY a.starts_at",
                (rs, row) -> readVisit(rs)
        );
    }

    // Rendez-vous des prochaines 24 heures

    List<Visit> upcoming(long patient) {
        return database.query(
                VISIT_QUERY + """
                    WHERE a.patient_id = ?
                    AND a.status = 'CONFIRMED'
                    AND a.starts_at > ?
                    AND a.starts_at <= ?
                    ORDER BY a.starts_at
                    """,
                (rs, row) -> readVisit(rs),
                patient,
                now(),
                now().plusHours(24)
        );
    }

    // Historique du patient

    List<LocalDateTime> history(long patient) {
        return database.query(
                """
                SELECT starts_at FROM appointments
                WHERE patient_id = ?
                AND status = 'CONFIRMED'
                AND starts_at < ?
                ORDER BY starts_at DESC
                LIMIT 20
                """,
                (rs, row) ->
                        rs.getObject(1, LocalDateTime.class),
                patient,
                now()
        );
    }

    private void ensureDefaultSlots(long dentist) {
        doctor(dentist);
        LocalDate day=now().toLocalDate();
        database.update("""
            INSERT INTO slots (dentist_id, starts_at)
            SELECT ?, t FROM generate_series(CAST(? AS timestamp), CAST(? AS timestamp), interval '30 minutes') AS g(t)
            WHERE CAST(t AS time) >= TIME '09:00' AND CAST(t AS time) < TIME '19:00'
            ON CONFLICT (dentist_id, starts_at) DO NOTHING
            """,dentist,day.atStartOfDay(),day.plusDays(59).atTime(18,30));
    }

    // Créneaux disponibles

    List<Slot> available(
            long dentist,
            Long patient,
            String preference,
            boolean recommended
    ) {
        if (!activeDoctor(dentist)) return List.of();
        ensureDefaultSlots(dentist);
        return database.query(
                SLOT_QUERY + """
                    WHERE s.dentist_id = ?
                    AND NOT s.retired
                    AND s.starts_at > ?
                    AND s.starts_at < ?
                    AND NOT EXISTS (
                        SELECT 1 FROM appointments a
                        WHERE a.active_slot = s.id
                    )
                    AND NOT EXISTS (
                        SELECT 1 FROM waiting_list w WHERE w.offered_slot_id=s.id AND w.status='OFFERED'
                    )
                    AND NOT EXISTS (
                        SELECT 1 FROM appointments a
                        WHERE a.patient_id = ?
                        AND a.active_start = s.starts_at
                    )
                    ORDER BY s.starts_at
                    """,
                (rs, row) -> readSlot(rs),
                dentist,
                now(),
                now().plusDays(60),
                patient
        );
    }

    // Planning du médecin

    List<Slot> schedule(long dentist) {
        ensureDefaultSlots(dentist);
        return database.query(
                SLOT_QUERY + """
                    WHERE s.dentist_id = ?
                    AND NOT s.retired
                    AND s.starts_at > ?
                    ORDER BY s.starts_at
                    """,
                (rs, row) -> readSlot(rs),
                dentist,
                now()
        );
    }

    // Rendez-vous du patient ou du médecin

    List<Visit> visits(long user, boolean dentist) {
        return database.query(
                VISIT_QUERY
                        + (dentist
                        ? " WHERE s.dentist_id = ?"
                        : " WHERE a.patient_id = ?")
                        + " ORDER BY a.starts_at",
                (rs, row) -> readVisit(rs),
                user
        );
    }

    // Ajout des disponibilités par le médecin

    @Transactional
    public long addSlots(
            long dentist,
            String date,
            String start,
            String end
    ) {
        try {
            LocalDate day = LocalDate.parse(
                    date == null ? "" : date
            );

            LocalTime from = LocalTime.parse(
                    start == null ? "" : start
            );

            LocalTime until = LocalTime.parse(
                    end == null ? "" : end
            );

            if (!from.isBefore(until)
                    || !halfHour(from)
                    || !halfHour(until)
                    || !day.atTime(from).isAfter(now())
                    || day.isAfter(
                    now().toLocalDate().plusDays(59)
            )) {

                throw error(
                        HttpStatus.BAD_REQUEST,
                        "Choisissez une date future sur 60 jours "
                                + "et des horaires par demi-heure."
                );
            }

            return createSlots(
                    dentist,
                    day.atTime(from),
                    day.atTime(until)
            );

        } catch (DateTimeParseException exception) {
            throw error(
                    HttpStatus.BAD_REQUEST,
                    "La date ou l'heure est invalide."
            );
        }
    }

    // Création des créneaux de 30 minutes

    private long createSlots(
            long dentist,
            LocalDateTime from,
            LocalDateTime until
    ) {
        doctor(dentist);

        long created = 0;

        for (LocalDateTime time = from;
             time.isBefore(until);
             time = time.plusMinutes(30)) {

            created += database.update("""
                    INSERT INTO slots (dentist_id, starts_at)
                    VALUES (?, ?)
                    ON CONFLICT (dentist_id, starts_at)
                    DO UPDATE SET retired = FALSE WHERE slots.retired
                    """, dentist, time);
        }

        return created;
    }

    // Suppression d'un créneau

    @Transactional
    public void deleteSlot(long dentist, long slotId) {

        Slot slot = getSlotForUpdate(slotId);

        if (slot.dentistId() != dentist) {
            throw error(
                    HttpStatus.NOT_FOUND,
                    "Créneau introuvable."
            );
        }

        if (!slot.startsAt().isAfter(now())
                || database.queryForObject("SELECT count(*) FROM waiting_list WHERE offered_slot_id=? AND status='OFFERED'",Integer.class,slot.id())>0
                || database.queryForObject(
                """
                SELECT COUNT(*) FROM appointments
                WHERE active_slot = ?
                """,
                Integer.class,
                slotId
        ) > 0) {

            throw error(
                    HttpStatus.CONFLICT,
                    "Ce créneau ne peut plus être retiré."
            );
        }

        if (database.queryForObject("SELECT count(*) FROM waiting_list WHERE offered_slot_id=? AND status='OFFERED'",Integer.class,slotId)>0)
            throw error(HttpStatus.CONFLICT,"Ce créneau est proposé à un patient en attente.");
        database.update(
                "UPDATE slots SET retired = TRUE WHERE id = ?",
                slotId
        );
    }

    // Réservation d'un rendez-vous

    @Transactional
    public void reserve(
            long patient,
            String name,
            long slotId
    ) {
        Slot slot = getSlotForUpdate(slotId);

        ensureAvailable(slot);

        try {
            database.update(
                    """
                    INSERT INTO appointments
                    (slot_id, patient_id, patient_name, starts_at)
                    VALUES (?, ?, ?, ?)
                    """,
                    slotId,
                    patient,
                    name,
                    slot.startsAt()
            );

        } catch (DuplicateKeyException exception) {
            throw error(
                    HttpStatus.CONFLICT,
                    "Ce créneau est occupé ou vous avez "
                            + "déjà un rendez-vous à cette heure."
            );
        }
    }

    // Modification d'un rendez-vous

    @Transactional
    public void move(
            long patient,
            long appointmentId,
            long slotId
    ) {
        Visit visit = editableVisit(patient, appointmentId);

        if (visit.slotId() == slotId) {
            return;
        }

        Slot slot = getSlotForUpdate(slotId);

        ensureAvailable(slot);

        try {
            database.update(
                    """
                    UPDATE appointments
                    SET slot_id = ?, starts_at = ?
                    WHERE id = ?
                    """,
                    slotId,
                    slot.startsAt(),
                    appointmentId
            );
            waitingList.offer(visit.slotId());

        } catch (DuplicateKeyException exception) {
            throw error(
                    HttpStatus.CONFLICT,
                    "Ce créneau est occupé ou vous avez "
                            + "déjà un rendez-vous à cette heure."
            );
        }
    }

    // Annulation d'un rendez-vous

    @Transactional
    public void cancel(
            long patient,
            long appointmentId
    ) {
        Visit visit=editableVisit(patient, appointmentId);

        database.update(
                """
                UPDATE appointments
                SET status = 'CANCELLED'
                WHERE id = ?
                """,
                appointmentId
        );
        waitingList.offer(visit.slotId());
    }

    // Verrouillage du créneau pendant la réservation

    private Slot getSlotForUpdate(long id) {

        List<Slot> locked = database.query(
                """
                SELECT * FROM slots
                WHERE id = ?
                AND NOT retired
                FOR UPDATE
                """,
                (rs, row) -> new Slot(
                        rs.getLong("id"),
                        rs.getLong("dentist_id"),
                        rs.getObject(
                                "starts_at",
                                LocalDateTime.class
                        ),
                        false
                ),
                id
        );

        if (locked.isEmpty()) {
            throw error(
                    HttpStatus.NOT_FOUND,
                    "Créneau introuvable."
            );
        }

        return locked.getFirst();
    }

    // Vérification du rendez-vous avant modification

    private Visit editableVisit(long patient, long id) {

        var locked = database.queryForList(
                """
                SELECT id FROM appointments
                WHERE id = ?
                AND patient_id = ?
                FOR UPDATE
                """,
                Long.class,
                id,
                patient
        );

        if (locked.isEmpty()) {
            throw error(
                    HttpStatus.NOT_FOUND,
                    "Rendez-vous introuvable."
            );
        }

        Visit visit = database.queryForObject(
                VISIT_QUERY + " WHERE a.id = ?",
                (rs, row) -> readVisit(rs),
                id
        );

        if (!visit.startsAt().isAfter(now())
                || !visit.status().equals("CONFIRMED")) {

            throw error(
                    HttpStatus.CONFLICT,
                    "Ce rendez-vous ne peut plus être modifié."
            );
        }

        return visit;
    }

    // Vérification de la disponibilité

    private void ensureAvailable(Slot slot) {
        if (!activeDoctor(slot.dentistId())) throw error(HttpStatus.CONFLICT, "Ce médecin est indisponible.");

        if (!slot.startsAt().isAfter(now())
                || database.queryForObject("SELECT count(*) FROM waiting_list WHERE offered_slot_id=? AND status='OFFERED'",Integer.class,slot.id())>0
                || database.queryForObject(
                """
                SELECT COUNT(*) FROM appointments
                WHERE active_slot = ?
                """,
                Integer.class,
                slot.id()
        ) > 0) {

            throw error(
                    HttpStatus.CONFLICT,
                    "Le créneau n'est plus disponible."
            );
        }
    }

    private static boolean halfHour(LocalTime time) {
        return time.getMinute() % 30 == 0
                && time.getSecond() == 0
                && time.getNano() == 0;
    }

    private static Slot readSlot(ResultSet rs)
            throws SQLException {

        return new Slot(
                rs.getLong("id"),
                rs.getLong("dentist_id"),
                rs.getObject(
                        "starts_at",
                        LocalDateTime.class
                ),
                rs.getBoolean("booked")
        );
    }

    private Visit readVisit(ResultSet rs)
            throws SQLException {

        return new Visit(
                rs.getLong("id"),
                rs.getLong("patient_id"),
                rs.getLong("slot_id"),
                rs.getLong("dentist_id"),
                doctor(rs.getLong("dentist_id")).name(),
                rs.getString("patient_name"),
                rs.getObject(
                        "starts_at",
                        LocalDateTime.class
                ),
                rs.getString("status")
        );
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZONE);
    }

    private static ResponseStatusException error(
            HttpStatus status,
            String message
    ) {
        return new ResponseStatusException(status, message);
    }
}