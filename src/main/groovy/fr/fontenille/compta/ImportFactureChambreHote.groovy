package fr.fontenille.compta

import org.apache.ofbiz.base.util.Debug
import org.apache.ofbiz.base.util.FileUtil
import org.apache.commons.io.FileUtils
import org.apache.ofbiz.base.util.StringUtil
import org.apache.ofbiz.base.util.UtilDateTime
import org.apache.ofbiz.entity.GenericValue
import org.apache.ofbiz.entity.condition.EntityConditionBuilder
import org.odftoolkit.odfdom.doc.OdfSpreadsheetDocument
import org.odftoolkit.odfdom.doc.table.OdfTable
import org.odftoolkit.odfdom.doc.table.OdfTableCell
import org.odftoolkit.odfdom.doc.table.OdfTableRow

import java.sql.Timestamp

Map convertToTransaction() {
    List toConvert = parameters.toConvert
    List messages = []
    toConvert.each { Map parsedFile ->
        List transItems = parsedFile.transItems
        if (from('AcctgTransactionItem')
                .where(voucherRef: transItems.first().voucherRef)
                .queryCount() != 0) {
            messages << formatErrorMessage(parsedFile, 'Facture déjà chargé')
            return
        }
        Timestamp entryDate = UtilDateTime.toTimestamp(transItems.first().voucherDate)
        String transId = from('AcctgTransactionPeriodView')
                .where(new EntityConditionBuilder().NOT_EQUAL(statusId: 'ATS_FINALIZED'))
                .filterByDate(UtilDateTime.addDaysToTimestamp(
                        UtilDateTime.getMonthStart(entryDate), 1))
                .queryFirst()?.transId
        if (!transId) {
            messages << formatErrorMessage(parsedFile, "Aucune transaction trouvé pour la date $entryDate")
            return
        }
        try {
            Map serviceResult = dispatcher.runSync('FontImportCreateAcctgTransactionItems',
                    [userLogin: parameters.userLogin,
                     transItems: parsedFile.transItems,
                     entryDate: entryDate,
                     transId: transId])
            messages << formatMessage(parsedFile, "Chargée dans la transation $transId / ${serviceResult.transItemSeqIds}")
        } catch(Exception e) {
            messages << formatErrorMessage(parsedFile, "Erreur dans la creation : " + e.toString())
        }
    }
    return success(information: messages)
}

Map createTransItems() {
    List transItemSeqIds = []
    parameters.transItems.each { transItem ->
        Map serviceResult = run service: 'newAcctgTransactionItem', with: [*: transItem,
                                                                           entryDate: parameters.entryDate,
                                                                           transId: parameters.transId]
        transItemSeqIds << serviceResult.transItemSeqId
        transItem.entries.each { entry ->
            if (entry.accountId == '41100') {
                entry.personalPartyId = '10047'
            }
            run service: 'addGlEntry', with: [*: entry,
                                              transItemSeqId: serviceResult.transItemSeqId]
        }
    }
    return success(transItemSeqIds: transItemSeqIds)
}

Map importZippedInvoice() {
    File tmpDir = new File("/tmp/A${UUID.randomUUID()}")
    File zipped = new File("$tmpDir/${UUID.randomUUID()}.zip")
    FileUtils.writeByteArrayToFile(zipped, (parameters.uploadedFile).array())
    FileUtil.unzipFileToFolder(zipped, tmpDir.getAbsolutePath(), false)
    
    List parsedResult = FileUtil.findFiles('ods', tmpDir.getAbsolutePath(), null, null)
            .collect {
                [*: parseOdsFile(it),
                 fileName: it.getName()]
            }
    tmpDir.delete()

    return parsedResult
            ? success(toConvert: parsedResult)
            : error('Aucun fichier trouvé dans le zip')
}

Map parseOdsFile(File odsFile) {
    try {
        OdfSpreadsheetDocument doc = OdfSpreadsheetDocument.loadDocument(odsFile)
        OdfTable table = doc.getTableByName('Compta')

        String voucherRef = StringUtil.removeRegex(odsFile.getName(), '.ods')
        Date voucherDate = getCellVenteDate(table, 'DATE')
        String description = getCellVenteValue(table, 'DESCRIPTION')
        List transItems = []
        // logWarning(" ##  DATE $voucherDate, DESC $description")
        List entries = ['TVA20', 'TVA10', 'TVA55', 'TTC', 'TS'].collect {
            [accountId: ensureAccount(getCellVenteAccount(table, it)),
             amount: getCellVenteAmount(table, it),
             debitCreditEnumId: it == 'TTC' ? 'DEBIT' : 'CREDIT',
             aTypeEnumId: 'AT_GL']
        }
        // logWarning(" ###  Entries " + entries)
        20.times { i ->
            String ht = 'HT' + i
            if (getCellVenteContains(table, ht)) {
                entries << [accountId: ensureAccount(getCellVenteAccount(table, ht)),
                            amount: getCellVenteAmount(table, ht),
                            mapAnalAccounts: [AT_PRESTATION: getCellVenteAnalAccount(table, ht)],
                            debitCreditEnumId: 'CREDIT',
                            aTypeEnumId: 'AT_GL']
                // logWarning(" #### " + entries[entries.size() - 1])
            }
        }
        transItems << [transTypeId: 'Vente',
                       description: description,
                       voucherDate: voucherDate,
                       voucherRef: voucherRef,
                       entryDate: voucherDate,
                       entries: entries.findAll { it.amount }]

        //Banque
        Date voucherBankDate = getCellBanqueDate(table, 'DATE')
        String bankDescription = getCellBanqueValue(table, 'DESCRIPTION')
        entries = ['ARRHES', 'CB payplug', 'ESP', 'CHQ',
                   'CHQ ANCV', 'VIR BPVF', 'VIR CRCA',
                   'Com Booking', 'Com CB Booking',
                   'ROMPU C', 'ROMPU D',
                   'VIR WERO', 'TTC']
                .findAll{
                    getCellBanqueContains(table, it) }
                .collect {
                    [accountId: ensureAccount(getCellBanqueAccount(table, it)),
                     amount: getCellBanqueAmount(table, it),
                     debitCreditEnumId: it == 'TTC' ? 'CREDIT' : 'DEBIT',
                     aTypeEnumId: 'AT_GL'] }
                .findAll { it.amount }
        // logWarning(" ### $entries")
        transItems << [transTypeId: 'Banque',
                       description: bankDescription,
                       voucherDate: voucherBankDate,
                       voucherRef: voucherRef,
                       entryDate: voucherBankDate,
                       entries: entries]
        return success(transItems: transItems)
    } catch (Exception e) {}
    throw new RuntimeException('L\'analyse de la structure du fichier ' + odsFile.getName() + ' a échoué')
}

private static String getCellVenteAccount(OdfTable table, String description) {
    OdfTableCell cell = getCellVenteContains(table, description)
    return nextCellValue(table, cell, 2)
}

private static String getCellVenteAnalAccount(OdfTable table, String description) {
    OdfTableCell cell = getCellVenteContains(table, description)
    return nextCellValue(table, cell, 3)
}

private static String getCellVenteValue(OdfTable table, String description) {
    OdfTableCell cell = getCellVenteContains(table, description)
    return nextCellValue(table, cell, 1)
}

private static Date getCellVenteDate(OdfTable table, String description) {
    OdfTableCell cell = getCellVenteContains(table, description)
    return nextCellDate(table, cell).getTime()
}
private static Double getCellVenteAmount(OdfTable table, String description) {
    OdfTableCell cell = getCellVenteContains(table, description)
    return nextCellAmount(table, cell)
}
private static Double getCellBanqueAmount(OdfTable table, String description) {
    OdfTableCell cell = getCellBanqueContains(table, description)
    return nextCellAmount(table, cell)
}
private static String getCellBanqueAccount(OdfTable table, String description) {
    OdfTableCell cell = getCellBanqueContains(table, description)
    return nextCellValue(table, cell, 2)
}
private static String getCellBanqueValue(OdfTable table, String description) {
    OdfTableCell cell = getCellBanqueContains(table, description)
    return nextCellValue(table, cell, 1)
}

private static Date getCellBanqueDate(OdfTable table, String description) {
    OdfTableCell cell = getCellBanqueContains(table, description)
    return nextCellDate(table, cell).getTime()
}

private static String nextCellValue(OdfTable table, OdfTableCell cell, int decallage) {
    return table.getCellByPosition(cell.getColumnIndex() + decallage , cell.getRowIndex()).getStringValue()
}

private static OdfTableCell nextCell(OdfTable table, OdfTableCell cell, int decallage) {
    return table.getCellByPosition(cell.getColumnIndex() + decallage , cell.getRowIndex())
}

private static Double nextCellAmount(OdfTable table, OdfTableCell cell) {
    String value = nextCellValue(table, cell, 1)
    return value ? nextCell(table, cell, 1).getCurrencyValue() : null
}

private static Calendar nextCellDate(OdfTable table, OdfTableCell cell) {
    String value = nextCellValue(table, cell, 1)
    return value ? nextCell(table, cell, 1).getDateValue() : null
}


static OdfTableCell getCellVenteContains(OdfTable table, String looked) {
    return getCellContains(table, looked, 0, 3)
}

static OdfTableCell getCellBanqueContains(OdfTable table, String looked) {
    return getCellContains(table, looked, 4, 6)
}

static OdfTableCell getCellContains(OdfTable table, String looked, int colStart, int colEnd) {
    String lookedString = looked.replaceAll('\\s', '')
    OdfTableCell cell = null
    30.times {rowIdx ->
        if (cell) return
        // Debug.logWarning(" ####        --> appel ${rowIdx}", "EEEEEEEE")
        OdfTableRow row = table.getRowByIndex(rowIdx)
        // Debug.logWarning(" ####        --> appel suite", "EEEEEEEE")
        for (int cellIdx = colStart; cellIdx < colEnd; cellIdx++) {
        // Debug.logWarning(" ####        --> appel ${rowIdx} - $cellIdx ", "EEEEEEEE")
            OdfTableCell cellToScan = row.getCellByIndex(cellIdx)
            // Debug.logWarning(" #### looked $looked -> $rowIdx - $cellIdx -> " + cellToScan.getStringValue() , "EEEEEEEE")
            if (lookedString
                    .equalsIgnoreCase(cellToScan.getStringValue()
                            .replaceAll('\\s', ''))) {
                cell = cellToScan
                // Debug.logWarning(" ####        --> OK", "EEEEEEEE")
                break
            }
        }
    }
    return cell
}

static Map formatErrorMessage(Map parsed, String message) {
    return formatMessage(parsed, message, 'error')
}

static Map formatMessage(Map parsed, String message, level='success') {
    return [*: parsed,
            message: message,
            level: level]
}

String ensureAccount(String accountIdToCheck) {
    if (!accountIdToCheck) {
        return ""
    }
    GenericValue account = from('NGlAccount').where(accountId: accountIdToCheck).cache().queryFirst()
    if (!account) {
        account = from('NGlAccount').where(new EntityConditionBuilder().LIKE(accountId: accountIdToCheck + '%')).cache().queryFirst()
    }
    if (!account) {
        account = from('NGlAccount').where(accountId: accountIdToCheck.substring(0, accountIdToCheck.size() - 1)).cache().queryFirst()
    }
    if (!account) {
        account = from('NGlAccount').where(accountId: accountIdToCheck.substring(0, accountIdToCheck.size() - 2)).cache().queryFirst()
    }
    return account.accountId ?: ""
}