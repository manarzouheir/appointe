package com.sujet17.appointement.doctor;

import java.util.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@SpringBootApplication
@RestController
@RequestMapping("/internal/doctors")
public class DoctorApplication {

    private final JdbcTemplate db;
    private final String key;

    public DoctorApplication(
            JdbcTemplate db,
            @Value("${app.internal-key}") String key
    ) {
        this.db = db;
        this.key = key;
    }

    public static void main(String[] args) {
        SpringApplication.run(DoctorApplication.class, args);
    }

    record Doctor(
            long id,
            String name,
            String specialty,
            String city,
            String initials, String phone, String address, String description
    ) {}

    // Sécurité des communications internes

    @ModelAttribute
    void authorize(
            @RequestHeader("X-Internal-Key") String supplied
    ) {
        if (!MessageDigest.isEqual(
                key.getBytes(StandardCharsets.UTF_8),
                supplied.getBytes(StandardCharsets.UTF_8)
        )) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN
            );
        }
    }

    // Liste des médecins

    @GetMapping
    List<Doctor> list() {
        return db.query(
                "SELECT * FROM doctors ORDER BY id",
                (rs, i) -> new Doctor(
                        rs.getLong("id"),
                        rs.getString("name"),
                        rs.getString("specialty"),
                        rs.getString("city"),
                        rs.getString("initials"), rs.getString("phone"), rs.getString("address"), rs.getString("description")
                )
        );
    }

    // Recherche d'un médecin par identifiant

    @GetMapping("/{id}")
    Doctor get(@PathVariable long id) {
        return db.query(
                "SELECT * FROM doctors WHERE id = ?",
                (rs, i) -> new Doctor(
                        rs.getLong("id"),
                        rs.getString("name"),
                        rs.getString("specialty"),
                        rs.getString("city"),
                        rs.getString("initials"), rs.getString("phone"), rs.getString("address"), rs.getString("description")
                ),
                id
        ).stream().findFirst().orElseThrow(
                () -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Médecin introuvable."
                )
        );
    }

    // Création d'un médecin par l'administrateur

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Doctor create(
            @RequestHeader("X-Role") String role,
            @RequestBody Doctor input
    ) {

        if (!"ADMIN".equals(role)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN
            );
        }

        if (input.id() <= 0
                || !valid(input.name())
                || !valid(input.specialty())
                || !valid(input.city())) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Profil invalide."
            );
        }

        String name = input.name().strip();

        String initials = Arrays.stream(name.split("\\s+"))
                .limit(2)
                .map(s -> s.substring(0, 1)
                        .toUpperCase(Locale.ROOT))
                .collect(
                        java.util.stream.Collectors.joining()
                );

        Doctor doctor = new Doctor(
                input.id(),
                name,
                input.specialty().strip(),
                input.city().strip(),
                initials, clean(input.phone(),30), clean(input.address(),250), clean(input.description(),1000)
        );

        try {
            db.update(
                    """
                    INSERT INTO doctors
                    (id, name, specialty, city, initials, phone, address, description)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (id) DO UPDATE SET name=EXCLUDED.name, specialty=EXCLUDED.specialty, city=EXCLUDED.city, initials=EXCLUDED.initials, phone=EXCLUDED.phone, address=EXCLUDED.address, description=EXCLUDED.description
                    """,
                    doctor.id(),
                    doctor.name(),
                    doctor.specialty(),
                    doctor.city(),
                    doctor.initials(), doctor.phone(), doctor.address(), doctor.description()
            );
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Profil existant."
            );
        }

        return doctor;
    }

    // Validation des données

    private static String clean(String value,int max) { if(value==null)return ""; if(value.strip().length()>max)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Champ trop long."); return value.strip(); }

    private static boolean valid(String value) {
        return value != null
                && !value.isBlank()
                && value.strip().length() <= 100;
    }
}