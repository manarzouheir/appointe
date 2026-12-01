package com.sujet17.appointement.identity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/internal/accounts")
class Accounts {

    private final JdbcTemplate database;
    private final String internalKey;

    private final BCryptPasswordEncoder encoder =
            new BCryptPasswordEncoder();

    private final String dummyHash =
            encoder.encode("invalid-account");

    Accounts(
            JdbcTemplate database,
            @Value("${app.internal-key}") String internalKey
    ) {
        this.database = database;
        this.internalKey = internalKey;
    }

    record User(
            long id,
            String name,
            String email,
            String role,
            boolean active,
            long sessionVersion
    ) {}

    record Login(String email, String password) {}

    record Registration(
            String name,
            String email,
            String password
    ) {}

    record Status(Boolean active) {}

    record Reset(String password) {}

    private record StoredUser(User user, String hash) {}

    // Création du premier administrateur

    @Bean
    ApplicationRunner initializeAdmin(
            @Value("${app.admin.name}") String name,
            @Value("${app.admin.email}") String adminEmail,
            @Value("${app.admin.password}") String adminPassword
    ) {
        return args -> {

            Integer count = database.queryForObject(
                    """
                    SELECT COUNT(*) FROM accounts
                    WHERE role = 'ADMIN'
                    AND email <> 'admin@demo.test'
                    """,
                    Integer.class
            );

            if (count != null && count > 0) {
                return;
            }

            if (adminEmail.isBlank() || adminPassword.isBlank()) {
                throw new IllegalStateException(
                        "Configurez ADMIN_EMAIL et ADMIN_PASSWORD."
                );
            }

            String address = email(adminEmail);

            if (address.endsWith("@demo.test")) {
                throw new IllegalStateException(
                        "Une adresse de démonstration est interdite."
                );
            }

            if (name.isBlank() || name.strip().length() > 100) {
                throw new IllegalStateException(
                        "Nom administrateur invalide."
                );
            }

            String hash = encoder.encode(
                    password(adminPassword, 12)
            );

            database.update(
                    """
                    INSERT INTO accounts
                    (full_name, email, password_hash, role)
                    VALUES (?, ?, ?, 'ADMIN')
                    """,
                    name.strip(),
                    address,
                    hash
            );
        };
    }

    // Authentification

    @PostMapping("/login")
    User login(
            @RequestHeader("X-Internal-Key") String key,
            @RequestBody Login input
    ) {
        authorize(key);

        String address = email(input.email());
        String secret = password(input.password(), 1);

        var users = database.query(
                """
                SELECT id, full_name, email, role,
                       password_hash, active, session_version
                FROM accounts
                WHERE email = ?
                """,
                (rs, index) -> new StoredUser(
                        new User(
                                rs.getLong("id"),
                                rs.getString("full_name"),
                                rs.getString("email"),
                                rs.getString("role"),
                                rs.getBoolean("active"),
                                rs.getLong("session_version")
                        ),
                        rs.getString("password_hash")
                ),
                address
        );

        var account = users.isEmpty() ? null : users.getFirst();

        if (!encoder.matches(
                secret,
                account == null ? dummyHash : account.hash()
        ) || account == null) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Identifiants incorrects."
            );
        }

        if (!account.user().active()
                || account.user().email().endsWith("@demo.test")) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Compte désactivé."
            );
        }

        return account.user();
    }

    // Inscription des patients

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    void register(
            @RequestHeader("X-Internal-Key") String key,
            @RequestBody Registration input
    ) {
        authorize(key);

        validateName(input.name());

        String address = email(input.email());

        rejectDemoEmail(address);

        try {
            database.update(
                    """
                    INSERT INTO accounts
                    (full_name, email, password_hash, role)
                    VALUES (?, ?, ?, 'PATIENT')
                    """,
                    input.name().strip(),
                    address,
                    encoder.encode(password(input.password(), 12))
            );
        } catch (DuplicateKeyException ex) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Cette adresse e-mail est déjà utilisée."
            );
        }
    }

    // Liste des comptes

    @GetMapping("/all")
    List<User> all(
            @RequestHeader("X-Internal-Key") String key,
            @RequestHeader("X-Role") String role
    ) {
        authorizeAdmin(key, role);

        return database.query(
                """
                SELECT id, full_name, email, role,
                       active, session_version
                FROM accounts
                WHERE email NOT LIKE '%@demo.test'
                ORDER BY id
                """,
                (rs, row) -> new User(
                        rs.getLong("id"),
                        rs.getString("full_name"),
                        rs.getString("email"),
                        rs.getString("role"),
                        rs.getBoolean("active"),
                        rs.getLong("session_version")
                )
        );
    }

    // Création des médecins par l'administrateur

    @PostMapping("/doctors")
    @ResponseStatus(HttpStatus.CREATED)
    User createDoctor(
            @RequestHeader("X-Internal-Key") String key,
            @RequestHeader("X-Role") String role,
            @RequestBody Registration input
    ) {
        authorizeAdmin(key, role);

        validateName(input.name());

        String address = email(input.email());

        rejectDemoEmail(address);

        try {
            database.update(
                    """
                    INSERT INTO accounts
                    (full_name, email, password_hash, role)
                    VALUES (?, ?, ?, 'DENTIST')
                    """,
                    input.name().strip(),
                    address,
                    encoder.encode(password(input.password(), 12))
            );
        } catch (DuplicateKeyException ex) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Adresse déjà utilisée."
            );
        }

        return database.queryForObject(
                """
                SELECT id, full_name, email, role,
                       active, session_version
                FROM accounts WHERE email = ?
                """,
                (rs, row) -> new User(
                        rs.getLong("id"),
                        rs.getString("full_name"),
                        rs.getString("email"),
                        rs.getString("role"),
                        rs.getBoolean("active"),
                        rs.getLong("session_version")
                ),
                address
        );
    }

    // Vérification de session

    @GetMapping("/{id}/session")
    User session(
            @RequestHeader("X-Internal-Key") String key,
            @PathVariable long id
    ) {
        authorize(key);

        return database.query(
                """
                SELECT id, full_name, email, role,
                       active, session_version
                FROM accounts
                WHERE id = ?
                AND email NOT LIKE '%@demo.test'
                """,
                (rs, row) -> new User(
                        rs.getLong("id"),
                        rs.getString("full_name"),
                        rs.getString("email"),
                        rs.getString("role"),
                        rs.getBoolean("active"),
                        rs.getLong("session_version")
                ),
                id
        ).stream().findFirst().orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND)
        );
    }

    // Activation et désactivation des médecins

    @PatchMapping("/doctors/{id}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void status(
            @RequestHeader("X-Internal-Key") String key,
            @RequestHeader("X-Role") String role,
            @PathVariable long id,
            @RequestBody Status input
    ) {
        authorizeAdmin(key, role);

        if (input.active() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }

        int updated = database.update(
                """
                UPDATE accounts
                SET active = ?,
                    session_version = session_version + 1
                WHERE id = ?
                AND role = 'DENTIST'
                AND email NOT LIKE '%@demo.test'
                """,
                input.active(),
                id
        );

        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    // Réinitialisation du mot de passe

    @PutMapping("/doctors/{id}/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reset(
            @RequestHeader("X-Internal-Key") String key,
            @RequestHeader("X-Role") String role,
            @PathVariable long id,
            @RequestBody Reset input
    ) {
        authorizeAdmin(key, role);

        int updated = database.update(
                """
                UPDATE accounts
                SET password_hash = ?,
                    session_version = session_version + 1
                WHERE id = ?
                AND role = 'DENTIST'
                AND email NOT LIKE '%@demo.test'
                """,
                encoder.encode(password(input.password(), 12)),
                id
        );

        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    @PostMapping("/patients/{id}/password")
    java.util.Map<String,String> resetPatient(
            @RequestHeader("X-Internal-Key") String key,
            @RequestHeader("X-Role") String role,
            @PathVariable long id) {
        authorizeAdmin(key, role);
        byte[] random = new byte[24];
        new java.security.SecureRandom().nextBytes(random);
        String secret = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        int updated = database.update("""
                UPDATE accounts SET password_hash = ?, session_version = session_version + 1
                WHERE id = ? AND role = 'PATIENT' AND email NOT LIKE '%@demo.test'
                """, encoder.encode(secret), id);
        if (updated == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return java.util.Map.of("password", secret);
    }

    // Sécurité et validation

    private void authorizeAdmin(String key, String role) {
        authorize(key);

        if (!"ADMIN".equals(role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    private void authorize(String key) {
        if (!MessageDigest.isEqual(
                internalKey.getBytes(StandardCharsets.UTF_8),
                key.getBytes(StandardCharsets.UTF_8)
        )) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    private void validateName(String name) {
        if (name == null
                || name.isBlank()
                || name.strip().length() > 100) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Nom invalide."
            );
        }
    }

    private void rejectDemoEmail(String address) {
        if (address.endsWith("@demo.test")) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Adresse de démonstration interdite."
            );
        }
    }

    private String email(String email) {
        if (email == null
                || email.strip().length() > 254
                || !email.strip().matches(
                "[^\\s@]+@[^\\s@]+\\.[^\\s@]+"
        )) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Adresse e-mail invalide."
            );
        }

        return email.strip().toLowerCase(Locale.ROOT);
    }

    private String password(String password, int minimum) {
        if (password == null
                || password.length() < minimum
                || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Mot de passe invalide."
            );
        }

        return password;
    }
}