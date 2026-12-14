package com.sujet17.appointement.appointment;

import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** Attente FIFO par medecin et par jour ; les offres expirent apres 15 minutes. */
@Service
public class WaitingList {
    private static final ZoneId ZONE = ZoneId.of("Africa/Casablanca");
    private final JdbcTemplate db;
    WaitingList(JdbcTemplate db) { this.db=db; }
    private LocalDateTime now(){return LocalDateTime.now(ZONE);}
    private ResponseStatusException conflict(String msg){return new ResponseStatusException(HttpStatus.CONFLICT,msg);}

    /** Un jour est complet s'il existe des creneaux futurs, mais aucun n'est libre. */
    @Transactional
    public Map<String,Object> join(long patient,long dentist,LocalDate date) {
        LocalDateTime now=now();
        if(date==null || date.isBefore(now.toLocalDate()) || date.isAfter(now.toLocalDate().plusDays(59)))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Date hors de la periode de reservation.");
        // Verrouillage de tous les creneaux du jour : serialise inscriptions et reservations.
        List<Long> ids=db.queryForList("""
            SELECT id FROM slots WHERE dentist_id=? AND starts_at::date=? AND starts_at>?
            AND NOT retired ORDER BY id FOR UPDATE
            """,Long.class,dentist,date,now);
        if(ids.isEmpty()) throw conflict("Aucun horaire futur pour ce medecin a cette date.");
        Integer free=db.queryForObject("""
            SELECT COUNT(*) FROM slots s WHERE s.dentist_id=? AND s.starts_at::date=?
             AND s.starts_at>? AND NOT s.retired
             AND NOT EXISTS(SELECT 1 FROM appointments a WHERE a.active_slot=s.id)
             AND NOT EXISTS(SELECT 1 FROM waiting_list w WHERE w.offered_slot_id=s.id AND w.status='OFFERED')
            """,Integer.class,dentist,date,now);
        if(free!=null&&free>0) throw conflict("Ce jour a encore des creneaux libres.");
        List<Long> existing=db.queryForList("""
            SELECT id FROM waiting_list WHERE patient_id=? AND dentist_id=? AND requested_date=?
            AND status IN ('WAITING','OFFERED')
            """,Long.class,patient,dentist,date);
        if(!existing.isEmpty()) return Map.of("id",existing.getFirst(),"status","WAITING","message","Vous etes deja inscrit(e).");
        Long id=db.queryForObject("""
            INSERT INTO waiting_list(patient_id,dentist_id,requested_date) VALUES(?,?,?) RETURNING id
            """,Long.class,patient,dentist,date);
        return Map.of("id",id,"status","WAITING","message","Inscription a la liste d'attente confirmee.");
    }

    public List<Map<String,Object>> entries(long patient){
        return db.queryForList("""
            SELECT w.id,w.patient_id,w.dentist_id,w.requested_date,w.status,
              w.offered_slot_id,w.expires_at,w.created_at,s.starts_at,
              (SELECT count(*) FROM waiting_list p WHERE p.dentist_id=w.dentist_id
                 AND p.requested_date=w.requested_date AND p.status='WAITING'
                 AND (p.created_at,p.id)<(w.created_at,w.id)) + 1 AS position
            FROM waiting_list w LEFT JOIN slots s ON s.id=w.offered_slot_id
            WHERE w.patient_id=? ORDER BY w.created_at DESC
            """,patient);
    }

    public Map<String,Object> day(long dentist,LocalDate date) {
        LocalDateTime now=now();
        if(date==null||date.isBefore(now.toLocalDate())||date.isAfter(now.toLocalDate().plusDays(59)))
            return Map.of("full",false,"hasSlots",false);
        List<Map<String,Object>> rows=db.queryForList("""
            SELECT count(*) AS total,
              count(*) FILTER (WHERE NOT EXISTS
                (SELECT 1 FROM appointments a WHERE a.active_slot=s.id)
                AND NOT EXISTS (SELECT 1 FROM waiting_list w
                  WHERE w.offered_slot_id=s.id AND w.status='OFFERED')) AS free
            FROM slots s WHERE s.dentist_id=? AND s.starts_at::date=?
                AND s.starts_at>? AND NOT s.retired
            """,dentist,date,now);
        long total=((Number)rows.getFirst().get("total")).longValue();
        long free=((Number)rows.getFirst().get("free")).longValue();
        return Map.of("full",total>0&&free==0,"hasSlots",total>0,"free",free);
    }

    /** Appele dans la meme transaction que l'annulation ou le deplacement. */
    public void offer(long slotId){
        List<Map<String,Object>> list=db.queryForList("""
            SELECT s.dentist_id,s.starts_at FROM slots s WHERE s.id=? AND NOT s.retired AND s.starts_at>?
            """,slotId,now());
        if(list.isEmpty())return;
        Map<String,Object> slot=list.getFirst();
        if(db.queryForObject("SELECT count(*) FROM appointments WHERE active_slot=?",Integer.class,slotId)>0)return;
        if(db.queryForObject("SELECT count(*) FROM waiting_list WHERE offered_slot_id=? AND status='OFFERED'",Integer.class,slotId)>0)return;
        List<Long> eligible=db.queryForList("""
            SELECT w.id FROM waiting_list w WHERE w.dentist_id=? AND w.requested_date=?
             AND w.status='WAITING'
             AND NOT EXISTS(SELECT 1 FROM appointments a WHERE a.patient_id=w.patient_id
                AND a.active_start=?)
             ORDER BY w.created_at,w.id LIMIT 1 FOR UPDATE OF w
            """,Long.class,slot.get("dentist_id"),((java.sql.Timestamp)slot.get("starts_at")).toLocalDateTime().toLocalDate(),slot.get("starts_at"));
        if(!eligible.isEmpty()) db.update("""
             UPDATE waiting_list SET status='OFFERED',offered_slot_id=?,
             expires_at=CURRENT_TIMESTAMP+interval '15 minutes' WHERE id=?
             """,slotId,eligible.getFirst());
    }

    @Transactional
    public void confirm(long patient,long id,String name){
        List<Map<String,Object>> offers=db.queryForList("""
            SELECT w.offered_slot_id,s.starts_at FROM waiting_list w
            JOIN slots s ON s.id=w.offered_slot_id
            WHERE w.id=? AND w.patient_id=? AND w.status='OFFERED'
              AND w.expires_at>CURRENT_TIMESTAMP AND s.starts_at>? AND NOT s.retired
            """,id,patient,now());
        if(offers.isEmpty())throw conflict("Cette offre est expiree ou indisponible.");
        long slotId=((Number)offers.getFirst().get("offered_slot_id")).longValue();
        db.queryForList("SELECT id FROM slots WHERE id=? FOR UPDATE",Long.class,slotId);
        offers=db.queryForList("""
            SELECT w.offered_slot_id,s.starts_at FROM waiting_list w
            JOIN slots s ON s.id=w.offered_slot_id
            WHERE w.id=? AND w.patient_id=? AND w.status='OFFERED'
              AND w.expires_at>CURRENT_TIMESTAMP AND s.starts_at>? AND NOT s.retired
            FOR UPDATE OF w
            """,id,patient,now());
        if(offers.isEmpty())throw conflict("Cette offre vient d'expirer.");
        // Les contraintes uniques des rendez-vous restent la protection finale.
        if(db.queryForObject("SELECT count(*) FROM appointments WHERE active_slot=?",Integer.class,slotId)>0)
            throw conflict("Ce creneau est deja reserve.");
        try{
            db.update("INSERT INTO appointments(slot_id,patient_id,patient_name,starts_at) VALUES(?,?,?,?)",
                slotId,patient,name,offers.getFirst().get("starts_at"));
        }catch(org.springframework.dao.DuplicateKeyException e){throw conflict("Un rendez-vous existe deja a cette heure.");}
        db.update("UPDATE waiting_list SET status='CONFIRMED' WHERE id=? AND patient_id=?",id,patient);
    }

    @Transactional
    public void cancel(long patient,long id){
        List<Map<String,Object>> items=db.queryForList("""
            SELECT status,offered_slot_id FROM waiting_list WHERE id=? AND patient_id=?
              AND status IN ('WAITING','OFFERED')
            """,id,patient);
        if(items.isEmpty())throw conflict("Cette inscription ne peut plus etre annulee.");
        Object slot=items.getFirst().get("offered_slot_id");
        if(slot!=null)db.queryForList("SELECT id FROM slots WHERE id=? FOR UPDATE",Long.class,((Number)slot).longValue());
        items=db.queryForList("""
            SELECT status,offered_slot_id FROM waiting_list WHERE id=? AND patient_id=?
              AND status IN ('WAITING','OFFERED') FOR UPDATE
            """,id,patient);
        if(items.isEmpty())throw conflict("Cette inscription ne peut plus etre annulee.");
        db.update("UPDATE waiting_list SET status='CANCELLED' WHERE id=?",id);
        if(slot!=null)offer(((Number)slot).longValue());
    }

    @Scheduled(fixedDelay=15000)
    @Transactional
    public void expireOffers(){
        List<Long> expired=db.queryForList("""
            SELECT offered_slot_id FROM waiting_list WHERE status='OFFERED'
            AND expires_at<=CURRENT_TIMESTAMP AND offered_slot_id IS NOT NULL
            ORDER BY id FOR UPDATE
            """,Long.class);
        if(expired.isEmpty())return;
        db.update("UPDATE waiting_list SET status='EXPIRED' WHERE status='OFFERED' AND expires_at<=CURRENT_TIMESTAMP");
        for(Long slot:expired)offer(slot);
    }
}
