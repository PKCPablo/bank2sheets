package bank2sheets.sheets;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * One spreadsheet row to append, in the fixed column order
 * Fecha, Movimientos, Descripción, Categoría.
 *
 * <p>The amount (visible column `Movimientos`) keeps full precision as {@link BigDecimal} and is serialized as a
 * JSON number (a numeric cell), never as a string. Fecha is formatted as ISO
 * {@code yyyy-MM-dd} at write time; the visible row append uses
 * {@code valueInputOption=USER_ENTERED}, so Sheets parses it into a date-typed
 * cell whose display is pinned to {@code dd/mm/yyyy} by the {@code repeatCell}
 * number-format write {@link GoogleSheetsClient} performs before every visible
 * write (locale- and template-independent). Ordering uses the
 * underlying {@link LocalDate}. Descripción and Categoría are
 * apostrophe-escaped so formula-like or number/date-like text stays literal
 * (Sheets hides the marker apostrophe). Categoría is the deterministic
 * classifier's output (first matching rule from the bundled rules file) or the
 * {@code Puntual} fallback, so it is never empty. TransactionId is the internal
 * dedupe value recorded in the hidden {@code _sync} ledger; it is not written
 * to the visible row.
 */
public record SheetRow(
        LocalDate fecha,
        BigDecimal importe,
        String descripcion,
        String transactionId,
        String categoria) {

    /** Column order; matches the spreadsheet header written by {@link GoogleSheetsClient} (must match HEADER_VALUES). */
    List<Object> values() {
        return List.<Object>of(fecha.toString(), importe, literal(descripcion), literal(categoria));
    }

    /** Prefixes a leading apostrophe so Sheets stores the value as literal text (marker is not displayed). */
    private static String literal(String value) {
        return value.isEmpty() ? value : "'" + value;
    }
}
