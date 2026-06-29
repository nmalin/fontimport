    package fr.fontenille.compta;

import java.io.File;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import org.apache.ofbiz.base.util.UtilDateTime;
import org.junit.Test;
import org.odftoolkit.odfdom.doc.OdfSpreadsheetDocument;
import org.odftoolkit.odfdom.doc.table.OdfTable;
import org.odftoolkit.odfdom.doc.table.OdfTableCell;
import org.odftoolkit.odfdom.doc.table.OdfTableRow;


public class ImportOdsTest {
    @Test
    public void testChargementFacture() throws Exception {

        OdfSpreadsheetDocument doc = OdfSpreadsheetDocument.loadDocument(new File("/tmp/FACT.ods"));
            OdfTable table = doc.getTableByName("Compta");

            // Iterate rows and cells
//            displayRange(table, 0, 20, 4, 8);
        String voucherRef = getCellVenteValue(table, "REF");
        System.out.println(" Ref " + voucherRef);
        Date voucherDate = getCellVenteDate(table, "DATE");
            System.out.println(" Date " + UtilDateTime.toDateString(voucherDate, "YYYY-MM-dd HH:mm:ss"));
        String description = getCellVenteValue(table, "DESCRIPTION");
        System.out.println(" Description " + description);
        List<String> entryAccounts = List.of("TVA20", "TVA10", "TVA55", "TTC", "TS");
        List<Map> entries = new LinkedList<>();
        for (String looked: entryAccounts) {
            entries.add(Map.of(
                    "accountId", getCellVenteAccount(table, looked),
                    "amount", getCellVenteAmount(table, looked),
                    "debitCreditEnumId", looked.equals("TTC") ? "DEBIT" : "CREDIT",
                    "aTypeEnumId", "AT_GL"));
        }
        for (int i = 1; i < 20; i++) {
            String ht = "HT" + i;
            if (getCellVenteContains(table, ht) != null) {
                entries.add(Map.of(
                        "accountId", getCellVenteAccount(table, ht),
                        "amount", getCellVenteAmount(table, ht),
                        "mapAnalAccounts", Map.of("PRODUIT",
                                getCellVenteAnalAccount(table, ht)),
                        "debitCreditEnumId", "CREDIT",
                        "aTypeEnumId", "AT_GL"));
            }
        }

        //Banque
        entryAccounts = List.of("ARRHES","CB","ESP","CHQ","CHQ ANCV","VIR","TTC");
        for (String looked: entryAccounts) {
            entries.add(Map.of(
                    "accountId", getCellBanqueAccount(table, looked),
                    "amount", getCellBanqueAmount(table, looked),
                    "debitCreditEnumId", looked.equals("TTC") ? "CREDIT" : "DEBIT",
                    "aTypeEnumId", "AT_GL"));
        }
        System.out.println(" ENTRIES: " + entries);
    }

    private String getCellVenteAccount(OdfTable table, String description) {
        OdfTableCell cell = getCellVenteContains(table, description);
        return nextCellValue(table, cell, 2);
    }

    private String getCellVenteAnalAccount(OdfTable table, String description) {
        OdfTableCell cell = getCellVenteContains(table, description);
        return nextCellValue(table, cell, 3);
    }

    private String getCellVenteValue(OdfTable table, String description) {
        OdfTableCell cell = getCellVenteContains(table, description);
        return nextCellValue(table, cell, 1);
    }

    private Date getCellVenteDate(OdfTable table, String description) {
        OdfTableCell cell = getCellVenteContains(table, description);
        return nextCellDate(table, cell).getTime();
    }
    private Double getCellVenteAmount(OdfTable table, String description) {
        OdfTableCell cell = getCellVenteContains(table, description);
        return nextCellAmount(table, cell);
    }
    private Double getCellBanqueAmount(OdfTable table, String description) {
        OdfTableCell cell = getCellBanqueContains(table, description);
        return nextCellAmount(table, cell);
    }
    private String getCellBanqueAccount(OdfTable table, String description) {
        OdfTableCell cell = getCellBanqueContains(table, description);
        return nextCellValue(table, cell, 2);
    }

    private String nextCellValue(OdfTable table, OdfTableCell cell, int decallage) {
        return table.getCellByPosition(cell.getColumnIndex() + decallage , cell.getRowIndex()).getStringValue();
    }
    private OdfTableCell nextCell(OdfTable table, OdfTableCell cell, int decallage) {
        return table.getCellByPosition(cell.getColumnIndex() + decallage , cell.getRowIndex());
    }
    private Double nextCellAmount(OdfTable table, OdfTableCell cell) {
        String value = nextCellValue(table, cell, 1);
        return value != null ? nextCell(table, cell, 1).getCurrencyValue() : null;
    }
    private Calendar nextCellDate(OdfTable table, OdfTableCell cell) {
        String value = nextCellValue(table, cell, 1);
        return value != null ? nextCell(table, cell, 1).getDateValue() : null;
    }

    private void displayRange(OdfTable table,  int i, int i1, int i2, int i3) {
            for (int rowIdx = i; rowIdx < i1; rowIdx++) {
                System.out.print(rowIdx + ":");
                OdfTableRow row = table.getRowByIndex(rowIdx);
        for (int cellIdx = i2; cellIdx < i3; cellIdx++) {
//
                OdfTableCell cell = row.getCellByIndex(cellIdx);
                System.out.print(cell.getStringValue() + "\t");
            }
        System.out.println();
        }

//        }
    }

    public OdfTableCell getCellVenteContains(OdfTable table, String looked) {
        return getCellContains(table, looked, 0, 3);
    }
    public OdfTableCell getCellBanqueContains(OdfTable table, String looked) {
        return getCellContains(table, looked, 4, 8);
    }
    public OdfTableCell getCellContains(OdfTable table, String looked, int colStart, int colEnd) {
        String lookedString = looked.replaceAll("\\s", "");
        for (int rowIdx = 2; rowIdx < 20; rowIdx++) {
            OdfTableRow row = table.getRowByIndex(rowIdx);

            for (int cellIdx = colStart; cellIdx < colEnd; cellIdx++) {
                OdfTableCell cell = row.getCellByIndex(cellIdx);
                if (lookedString
                        .equalsIgnoreCase(cell.getStringValue()
                                .replaceAll("\\s", ""))) {
                    return cell;
                }
            }
        }
        return null;
    }
}
