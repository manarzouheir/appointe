package com.sujet17.appointement.identity;

import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class AccountsTest {
    private static final String KEY = "test-only";
    private static final String EMAIL = "patient@example.test";
    private static final String PASSWORD = "Compte-fictif-21";
    private SingleConnectionDataSource db;
    private Accounts accounts;

    @BeforeEach
    void setup() {
        db = new SingleConnectionDataSource("jdbc:h2:mem:", "sa", "", true);
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(db);
        accounts = new Accounts(new JdbcTemplate(db), KEY);
        accounts.register(KEY, new Accounts.Registration("Patient Test", EMAIL, PASSWORD));
    }

    @AfterEach
    void close() {
        if (db != null) db.destroy();
    }

    @Test
    void connexionValide() {
        var user = accounts.login(KEY, new Accounts.Login(" PATIENT@example.test ", PASSWORD));
        assertEquals(EMAIL, user.email());
        assertEquals("PATIENT", user.role());
    }

    @Test
    void motDePasseIncorrect() {
        var error = assertThrows(ResponseStatusException.class,
            () -> accounts.login(KEY, new Accounts.Login(EMAIL, "incorrect")));
        assertEquals(401, error.getStatusCode().value());
    }

    @Test
    void compteInconnu() {
        var error = assertThrows(ResponseStatusException.class,
            () -> accounts.login(KEY, new Accounts.Login("inconnu@example.test", PASSWORD)));
        assertEquals(401, error.getStatusCode().value());
    }

    @Test
    void inscriptionEnDouble() {
        var error = assertThrows(ResponseStatusException.class,
            () -> accounts.register(KEY, new Accounts.Registration("Autre", EMAIL, PASSWORD)));
        assertEquals(409, error.getStatusCode().value());
    }
}
