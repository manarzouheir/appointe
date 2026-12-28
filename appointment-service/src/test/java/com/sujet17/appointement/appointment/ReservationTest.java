package com.sujet17.appointement.appointment;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {"app.demo=false", "spring.datasource.url=jdbc:h2:mem:reservation"})
@Transactional
class ReservationTest {
    @Autowired Agenda agenda;
    @Autowired JdbcTemplate db;

    @Test
    void refuseDeuxPatientsSurLeMemeCreneau() {
        db.update("INSERT INTO dentists VALUES (101,'Test','Dentaire','Rabat','T')");
        db.update("INSERT INTO slots(dentist_id,starts_at) VALUES (101,DATEADD('DAY',7,CURRENT_TIMESTAMP))");
        long slot = db.queryForObject("SELECT id FROM slots WHERE dentist_id=101", Long.class);
        agenda.reserve(1, "Patient A", slot);

        var refusal = assertThrows(ResponseStatusException.class,
            () -> agenda.reserve(2, "Patient B", slot));

        assertEquals(HttpStatus.CONFLICT, refusal.getStatusCode());
        assertEquals(1L, db.queryForObject(
            "SELECT patient_id FROM appointments WHERE active_slot=?", Long.class, slot));
    }
}
