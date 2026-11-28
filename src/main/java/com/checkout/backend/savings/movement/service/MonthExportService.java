package com.checkout.backend.savings.movement.service;

import com.checkout.backend.savings.budget.BudgetService;
import com.checkout.backend.savings.dto.MovementResponse;
import com.checkout.backend.savings.dto.MovementKind;
import com.checkout.backend.user.model.User;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Exportar el mes: los movimientos en CSV (para Excel o Google Sheets) y el
 * resumen que los fronts convierten en PDF (la web con su vista imprimible, la
 * app con expo-print).
 *
 * El CSV se arma con cuidado porque las descripciones las escribio la persona o
 * llegaron de un correo o WhatsApp: una celda que empieza con =, +, - o @ Excel la
 * ejecuta como formula ("inyeccion de CSV"). A esas se les antepone un apostrofo,
 * que Excel muestra como texto.
 */
@Service
public class MonthExportService {

    /** Mas que suficiente para un mes de una persona; evita una exportacion sin fin. */
    static final int MAX_ROWS = 2000;

    private final MovementService movements;
    private final BudgetService budgets;

    public MonthExportService(MovementService movements, BudgetService budgets) {
        this.movements = movements;
        this.budgets = budgets;
    }

    /** Lo que gasto en una categoria y su presupuesto, si tiene. */
    public record CategoryLine(String category, String name, BigDecimal spent, BigDecimal limit) {
    }

    public record MonthReport(String month, BigDecimal income, BigDecimal expense, BigDecimal net,
                              List<CategoryLine> categories, List<MovementResponse> movements) {
    }

    @Transactional(readOnly = true)
    public MonthReport report(User user, YearMonth month) {
        List<MovementResponse> rows = rows(user, month);
        BigDecimal income = BigDecimal.ZERO;
        BigDecimal expense = BigDecimal.ZERO;
        Map<String, BigDecimal> byCategory = new LinkedHashMap<>();
        for (MovementResponse row : rows) {
            if (row.getKind() == MovementKind.INCOME) {
                income = income.add(row.getAmount());
            } else {
                expense = expense.add(row.getAmount());
                if (row.getCategory() != null) {
                    byCategory.merge(row.getCategory(), row.getAmount(), BigDecimal::add);
                }
            }
        }
        Map<String, BigDecimal> limits = new LinkedHashMap<>();
        budgets.list(user, month).forEach(budget -> limits.put(budget.category().name(), budget.limit()));
        List<CategoryLine> categories = new ArrayList<>();
        byCategory.entrySet().stream()
                .sorted(Map.Entry.<String, BigDecimal>comparingByValue().reversed())
                .forEach(entry -> categories.add(new CategoryLine(entry.getKey(), name(entry.getKey()), entry.getValue(),
                        limits.get(entry.getKey()))));
        return new MonthReport(month.toString(), income, expense, income.subtract(expense), categories, rows);
    }

    /** El CSV, con BOM para que Excel lea bien las tildes. */
    @Transactional(readOnly = true)
    public String csv(User user, YearMonth month) {
        StringBuilder out = new StringBuilder("﻿");
        out.append("Fecha,Tipo,Categoría,Descripción,Monto (S/),Moneda original,Monto original\r\n");
        for (MovementResponse row : rows(user, month)) {
            out.append(row.getDate()).append(',')
                    .append(row.getKind() == MovementKind.INCOME ? "Ingreso" : "Gasto").append(',')
                    .append(cell(row.getCategory() == null ? "" : name(row.getCategory()))).append(',')
                    .append(cell(row.getLabel())).append(',')
                    .append(row.getAmount().toPlainString()).append(',')
                    .append(cell(row.getOriginalCurrency() == null ? "PEN" : row.getOriginalCurrency())).append(',')
                    .append(row.getOriginalAmount() == null ? "" : row.getOriginalAmount().toPlainString())
                    .append("\r\n");
        }
        return out.toString();
    }

    /**
     * Una celda de texto: entre comillas, con las comillas dobladas, y con un
     * apostrofo delante si empieza con algo que Excel tomaria por formula.
     */
    static String cell(String value) {
        if (value == null) {
            return "\"\"";
        }
        String text = value;
        if (!text.isEmpty() && "=+-@\t\r".indexOf(text.charAt(0)) >= 0) {
            text = "'" + text;
        }
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }

    private List<MovementResponse> rows(User user, YearMonth month) {
        return movements.list(user, month.atDay(1), month.atEndOfMonth(), null,
                PageRequest.of(0, MAX_ROWS, Sort.by(Sort.Direction.ASC, "date"))).content();
    }

    private static String name(String category) {
        try {
            return BudgetService.categoryName(category);
        } catch (IllegalArgumentException e) {
            return category;
        }
    }

}
