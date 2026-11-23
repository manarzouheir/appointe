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
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private final String dummyHash = encoder.encode("invalid-account");

    Accounts(JdbcTemplate database, @Value("${app.internal-key}") String internalKey) {
        this.database = database;
        this.internalKey = internalKey;
    }

    record User(long id, String name, String email, String role, boolean active, long sessionVersion) {}
    record Login(String email, String password) {}
    record Registration(String name, String email, String password) {}
    private record StoredUser(User user, String hash) {}

    @Bean
    ApplicationRunner demoAccounts(@Value("${app.demo}") boolean demo,
                                   @Value("${app.demo-password}") String password) {
        return args -> {
            if (!demo) {
                return;
            }
            String hash = encoder.encode(password);
            if (database.queryForObject("SELECT COUNT(*) FROM accounts WHERE id=1", Integer.class) == 0) database.batchUpdate("INSERT INTO accounts(id,full_name,email,password_hash,role) VALUES (?,?,?,?,?)", List.of(
                new Object[]{1L, "Nora El Mansouri", "patient@demo.test", hash, "PATIENT"},
                new Object[]{2L, "Amine Karim", "dentiste@demo.test", hash, "DENTIST"},
                new Object[]{3L, "Salma Bennani", "salma@demo.test", hash, "DENTIST"},
                new Object[]{4L, "Yassine Idrissi", "yassine@demo.test", hash, "DENTIST"}
            ));
            if (database.queryForObject("SELECT COUNT(*) FROM accounts WHERE id=5", Integer.class) == 0) {
                database.update("INSERT INTO accounts(id,full_name,email,password_hash,role) VALUES (?,?,?,?,?)", 5L, "Administration", "admin@demo.test", hash, "ADMIN");
            }
        };
    }

    @PostMapping("/login")
    User login(@RequestHeader("X-Internal-Key") String key, @RequestBody Login input) {
        authorize(key);
        String email = email(input.email());
        String password = password(input.password(), 1);
        var users = database.query("""
                SELECT id, full_name, email, role, password_hash, active, session_version FROM accounts WHERE email=?
                """, (rs, index) -> new StoredUser(new User(rs.getLong("id"), rs.getString("full_name"),
                    rs.getString("email"), rs.getString("role"), rs.getBoolean("active"), rs.getLong("session_version")), rs.getString("password_hash")), email);
        var account = users.isEmpty() ? null : users.getFirst();
        if (!encoder.matches(password, account == null ? dummyHash : account.hash()) || account == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Identifiants incorrects.");
        }
        if (!account.user().active()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Compte désactivé.");
        return account.user();
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    void register(@RequestHeader("X-Internal-Key") String key, @RequestBody Registration input) {
        authorize(key);
        if (input.name() == null || input.name().isBlank() || input.name().strip().length() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Saisissez un nom de 1 à 100 caractères.");
        }
        try {
            database.update("INSERT INTO accounts(full_name,email,password_hash,role) VALUES (?,?,?,'PATIENT')",
                input.name().strip(), email(input.email()), encoder.encode(password(input.password(), 12)));
        } catch (DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Cette adresse e-mail est déjà utilisée.");
        }
    }

    @GetMapping("/all")
    List<User> all(@RequestHeader("X-Internal-Key") String key, @RequestHeader("X-Role") String role) {
        authorizeAdmin(key, role);
        return database.query("SELECT id,full_name,email,role,active,session_version FROM accounts ORDER BY id",
            (rs, row) -> new User(rs.getLong("id"), rs.getString("full_name"), rs.getString("email"), rs.getString("role"), rs.getBoolean("active"), rs.getLong("session_version")));
    }

    @PostMapping("/doctors")
    @ResponseStatus(HttpStatus.CREATED)
    User createDoctor(@RequestHeader("X-Internal-Key") String key, @RequestHeader("X-Role") String role,
                      @RequestBody Registration input) {
        authorizeAdmin(key, role);
        if (input.name() == null || input.name().isBlank() || input.name().strip().length() > 100)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Nom invalide.");
        String address = email(input.email());
        try {
            database.update("INSERT INTO accounts(full_name,email,password_hash,role) VALUES (?,?,?,'DENTIST')",
                input.name().strip(), address, encoder.encode(password(input.password(), 12)));
        } catch (DuplicateKeyException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Adresse déjà utilisée.");
        }
        return database.queryForObject("SELECT id,full_name,email,role,active,session_version FROM accounts WHERE email=?",
            (rs, row) -> new User(rs.getLong("id"), rs.getString("full_name"), rs.getString("email"), rs.getString("role"), rs.getBoolean("active"), rs.getLong("session_version")), address);
    }

    record Status(Boolean active) {}
    record Reset(String password) {}
    @GetMapping("/{id}/session")
    User session(@RequestHeader("X-Internal-Key") String key,@PathVariable long id) {
        authorize(key);
        return database.query("SELECT id,full_name,email,role,active,session_version FROM accounts WHERE id=?", (rs,n)->new User(rs.getLong("id"),rs.getString("full_name"),rs.getString("email"),rs.getString("role"),rs.getBoolean("active"),rs.getLong("session_version")),id).stream().findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    @PatchMapping("/doctors/{id}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void status(@RequestHeader("X-Internal-Key") String key,@RequestHeader("X-Role") String role,@PathVariable long id,@RequestBody Status input) {
        authorizeAdmin(key,role);
        if(input.active()==null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        if(database.update("UPDATE accounts SET active=?,session_version=session_version+1 WHERE id=? AND role='DENTIST'",input.active(),id)==0) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
    @PutMapping("/doctors/{id}/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reset(@RequestHeader("X-Internal-Key") String key,@RequestHeader("X-Role") String role,@PathVariable long id,@RequestBody Reset input) {
        authorizeAdmin(key,role);
        if(database.update("UPDATE accounts SET password_hash=?,session_version=session_version+1 WHERE id=? AND role='DENTIST'",encoder.encode(password(input.password(),12)),id)==0) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
    private void authorizeAdmin(String key, String role) {
        authorize(key);
        if (!"ADMIN".equals(role)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    private void authorize(String key) {
        if (!MessageDigest.isEqual(internalKey.getBytes(StandardCharsets.UTF_8), key.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    private String email(String email) {
        if (email == null || email.strip().length() > 254 || !email.strip().matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Adresse e-mail invalide.");
        }
        return email.strip().toLowerCase(Locale.ROOT);
    }

    private String password(String password, int minimum) {
        if (password == null || password.length() < minimum ||
                password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Mot de passe invalide (12 caractères minimum à l’inscription, 72 octets maximum).");
        }
        return password;
    }
}
