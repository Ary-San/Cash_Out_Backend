package com.checkout.backend.savings.movement.controller;

import com.checkout.backend.savings.dto.MonthlyFlowsResponse;
import com.checkout.backend.savings.dto.MovementResponse;
import com.checkout.backend.savings.movement.service.MovementService;
import com.checkout.backend.user.service.CurrentUserProvider;
import com.checkout.backend.web.PageResponse;
import java.time.LocalDate;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Ingresos y gastos juntos, solo lectura. Para crear, editar o borrar se usan
 * /incomes y /expenses, que son los que mueven el saldo.
 */
@RestController
@RequestMapping("/movements")
public class MovementController {

    private final MovementService movementService;
    private final CurrentUserProvider currentUser;
    private final com.checkout.backend.savings.movement.service.MonthExportService export;

    public MovementController(MovementService movementService, CurrentUserProvider currentUser,
                              com.checkout.backend.savings.movement.service.MonthExportService export) {
        this.movementService = movementService;
        this.currentUser = currentUser;
        this.export = export;
    }

    /**
     * GET /api/v1/movements/export?month=YYYY-MM: los movimientos del mes en CSV, para
     * abrir en Excel o Google Sheets. Sin month, el mes actual.
     */
    @GetMapping(value = "/export", produces = "text/csv")
    public ResponseEntity<String> export(@RequestParam(required = false) String month) {
        java.time.YearMonth m = month(month);
        return ResponseEntity.ok()
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"cash-out-" + m + ".csv\"")
                .contentType(org.springframework.http.MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .body(export.csv(currentUser.requireCurrentUser(), m));
    }

    /** GET /api/v1/movements/report?month=YYYY-MM: el resumen del mes para armar el PDF. */
    @GetMapping("/report")
    public ResponseEntity<com.checkout.backend.savings.movement.service.MonthExportService.MonthReport> report(
            @RequestParam(required = false) String month) {
        return ResponseEntity.ok(export.report(currentUser.requireCurrentUser(), month(month)));
    }

    private static java.time.YearMonth month(String raw) {
        if (raw == null || raw.isBlank()) {
            return java.time.YearMonth.now(java.time.ZoneId.of("America/Lima"));
        }
        try {
            return java.time.YearMonth.parse(raw.strip());
        } catch (java.time.format.DateTimeParseException e) {
            throw new com.checkout.backend.exceptions.InvalidRequestException("El mes tiene que ser YYYY-MM.");
        }
    }

    /**
     * GET /api/v1/movements?from=&to=&search=&page=&size=&sort=
     *
     * {@code search} busca en la fuente y descripcion de los ingresos y en la
     * descripcion de los gastos. {@code sort} acepta {@code date} o
     * {@code amount}; por defecto, fecha descendente.
     */
    @GetMapping
    public ResponseEntity<PageResponse<MovementResponse>> list(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String search,
            @PageableDefault(size = 20) Pageable pageable) {
        return ResponseEntity.ok(
                movementService.list(currentUser.requireCurrentUser(), from, to, search, pageable));
    }

    /**
     * GET /api/v1/movements/monthly?months=6
     *
     * Ingresos, gastos y ahorro de cada mes hasta el mes en curso, para el
     * grafico del resumen. Sin {@code months}, desde el primer movimiento.
     */
    @GetMapping("/monthly")
    public ResponseEntity<MonthlyFlowsResponse> monthly(@RequestParam(required = false) Integer months) {
        return ResponseEntity.ok(movementService.monthly(currentUser.requireCurrentUser(), months));
    }

}
