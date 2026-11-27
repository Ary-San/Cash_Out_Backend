package com.checkout.backend.user.connections;

import com.checkout.backend.assistant.detected.DetectedService;
import com.checkout.backend.assistant.detected.IngestTokenRepository;
import com.checkout.backend.assistant.detected.gmail.GmailConnectionRepository;
import com.checkout.backend.assistant.detected.gmail.GmailService;
import com.checkout.backend.exceptions.ResourceNotFoundException;
import com.checkout.backend.user.model.User;
import com.checkout.backend.whatsapp.WhatsAppLinkRepository;
import com.checkout.backend.whatsapp.WhatsAppService;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Los accesos a la cuenta que no son sesiones: el numero de WhatsApp vinculado,
 * el token del atajo de iPhone y el Gmail conectado.
 *
 * Importan porque sobreviven a todo lo demas: no usan sesion, asi que cambiar la
 * contrasena o cerrar las sesiones no los toca. Si alguien uso un rato tu sesion
 * para vincular su WhatsApp, seguiria leyendo tus finanzas por el asistente. Por
 * eso se listan junto a las sesiones, se pueden quitar uno por uno, y "Cerrar
 * todas las demas" corta WhatsApp y el atajo (Gmail se queda: conectado, lee el
 * correo del propio usuario).
 */
@Service
public class ConnectionService {

    public enum Kind { WHATSAPP, SHORTCUT, GMAIL }

    /**
     * @param detail     el numero tapado, el correo, o que hace
     * @param lastUsedAt la ultima vez que se uso; null si nunca
     */
    public record Connection(Kind kind, String label, String detail, OffsetDateTime since, OffsetDateTime lastUsedAt) {
    }

    private final WhatsAppLinkRepository whatsappLinks;
    private final WhatsAppService whatsapp;
    private final IngestTokenRepository ingestTokens;
    private final DetectedService detected;
    private final GmailConnectionRepository gmailConnections;
    private final GmailService gmail;

    public ConnectionService(WhatsAppLinkRepository whatsappLinks, WhatsAppService whatsapp,
                             IngestTokenRepository ingestTokens, DetectedService detected,
                             GmailConnectionRepository gmailConnections, GmailService gmail) {
        this.whatsappLinks = whatsappLinks;
        this.whatsapp = whatsapp;
        this.ingestTokens = ingestTokens;
        this.detected = detected;
        this.gmailConnections = gmailConnections;
        this.gmail = gmail;
    }

    @Transactional(readOnly = true)
    public List<Connection> list(User user) {
        List<Connection> list = new ArrayList<>();
        whatsappLinks.findByUserId(user.getId()).filter(link -> link.getPhone() != null).ifPresent(link ->
                list.add(new Connection(Kind.WHATSAPP, "WhatsApp", WhatsAppService.mask(link.getPhone()),
                        zoned(link.getLinkedAt() != null ? link.getLinkedAt() : link.getCreatedAt()), zoned(link.getLastBatchAt()))));
        ingestTokens.findByUserId(user.getId()).ifPresent(token ->
                list.add(new Connection(Kind.SHORTCUT, "Atajo de iPhone", "Anota tus pagos con Apple Pay",
                        zoned(token.getCreatedAt()), zoned(token.getLastUsedAt()))));
        gmailConnections.findByUserId(user.getId()).ifPresent(connection ->
                list.add(new Connection(Kind.GMAIL, "Gmail", connection.getEmail(),
                        zoned(connection.getCreatedAt()), zoned(connection.getLastCheckedAt()))));
        return list;
    }

    /** Quita un acceso. */
    @Transactional
    public void close(User user, Kind kind) {
        boolean exists = list(user).stream().anyMatch(connection -> connection.kind() == kind);
        if (!exists) {
            throw new ResourceNotFoundException("Conexión", kind);
        }
        switch (kind) {
            case WHATSAPP -> whatsapp.unlink(user);
            case SHORTCUT -> detected.revokeToken(user);
            case GMAIL -> gmail.disconnect(user);
        }
    }

    /**
     * Lo que corta "Cerrar todas las demas": WhatsApp y el atajo, que podria haber
     * creado quien tuvo la sesion. Devuelve cuantos cerro.
     */
    @Transactional
    public int closeAccessPoints(User user) {
        int closed = 0;
        for (Connection connection : list(user)) {
            if (connection.kind() == Kind.WHATSAPP || connection.kind() == Kind.SHORTCUT) {
                close(user, connection.kind());
                closed++;
            }
        }
        return closed;
    }

    /** Las horas se guardan en la zona del servidor: con su desfase, el front no adivina. */
    private static OffsetDateTime zoned(LocalDateTime time) {
        return time == null ? null : time.atZone(ZoneId.systemDefault()).toOffsetDateTime();
    }

}
