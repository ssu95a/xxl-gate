package ru.inversion.edo.xxl.xxi.print;

import java.io.BufferedWriter;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import ru.inversion.datacall.IDataCall;
import ru.inversion.datacall.SQLCallBuilder;
import ru.inversion.tc.TaskContext;

/** Подготовка данных печати 700015 / 49 на Oracle-сессии вызывающей стороны. */
public final class DogPrintRepository {
    private static final long REPORT_TYPE_ID = 700015L;
    private static final long REPORT_ID = 49L;
    private static final String TEMPLATE_PATH_PROPERTY = "MI_0202_AGR_TEXT_TEMPLATE_PATH";
    private static final String REPORT_JAR_PATH_PROPERTY = "MI_0202_AGR_TEXT_REPORT_JAR_PATH";
    private static final int SSC_CODE = 0;
    private static final int MIN_PARAMETERS = 10;
    private static final int CLOB_BUFFER_LENGTH = 16_000;
    private static final String FIELD_END = "\u0012\r\n";
    private static final String ROW_END = "\u000c\r\n";

    private final URL dogXml;
    private final URL configXml;
    private final URL cursorXml;

    public DogPrintRepository(URL dogXml, URL configXml, URL cursorXml) {
        this.dogXml = Objects.requireNonNull(dogXml, "dogXml");
        this.configXml = Objects.requireNonNull(configXml, "configXml");
        this.cursorXml = Objects.requireNonNull(cursorXml, "cursorXml");
    }

    /** Путь spool должен быть свободным. Вызывающая сторона владеет сессией и рабочим каталогом. */
    public PreparedPrint prepare(TaskContext tc, long dogId, Path spool) throws Exception {
        if (tc.getConnection().getAutoCommit()) {
            throw new IllegalStateException("Печать договора требует autoCommit=false");
        }

        calculate(tc, dogId);
        checkReportAccess(tc);
        ReportConfig config = readConfig(tc);
        PrintPaths paths = readPrintPaths(tc, config.template());
        List<String> params = resolveParams(tc, dogId);
        audit(tc, params);

        try (AutoCloseable release = () -> freeResource(tc)) {
            Set<Integer> cursors = install(tc, params);
            writeSpool(tc, spool, config.charset(), cursors);
        }

        return new PreparedPrint(spool, paths.template(), config.charset(), paths.reportJar());
    }

    private void calculate(TaskContext tc, long dogId) throws Exception {
        try (IDataCall call = open(tc, dogXml, "Calculate_Text_Dog")) {
            call.set("IDOGID", dogId);
            call.execute();

            String error = call.get("ERR");
            if (error != null && !error.isBlank() && !"OK".equals(error)) {
                throw new IllegalStateException("Calculate_Text_Dog: " + error);
            }

            Long linkedReportId = call.get("REPORTID");
            String disableChange = call.get("REPORT_DISABLECHANGEID");
            if (Boolean.parseBoolean(disableChange) && linkedReportId != null && linkedReportId != REPORT_ID) {
                throw new IllegalStateException("Замена привязанного макета " + linkedReportId + " на 49 запрещена");
            }
        }
    }

    private void checkReportAccess(TaskContext tc) throws Exception {
        try (IDataCall init = SQLCallBuilder.NEW(tc).url(configXml).name("initPrint")
                .closeAfterExecute(false).build()) {
            init.set("ID_Type", REPORT_TYPE_ID).set("SscCode", SSC_CODE);
            init.execute();

            try (ResultSet reportType = init.get("ApReportType");
                 ResultSet allowed = init.get("ApListReportID");
                 ResultSet userReport = init.get("ApUserReportType");
                 ResultSet userSetup = init.get("ApUserSetup")) {
                if (init.get("BankName") == null) {
                    try (IDataCall lic = open(tc, configXml, "QTRN.Q_LicInfo")) {
                        lic.execute();
                        throw new IllegalStateException("initPrint: " + lic.<String>get("LicInfo"));
                    }
                }
                if (reportType == null || !reportType.next()) {
                    throw new IllegalStateException("initPrint: тип отчёта 700015 отсутствует");
                }
                if (allowed != null) {
                    while (allowed.next()) {
                        if (allowed.getLong("REPORT_ID") == REPORT_ID) {
                            return;
                        }
                    }
                }
                throw new IllegalStateException("initPrint: макет 700015 / 49 недоступен текущему пользователю");
            }
        }
    }

    private static PrintPaths readPrintPaths(TaskContext tc, String defaultTemplate) throws SQLException {
        try (var query = tc.getConnection().prepareStatement("""
                SELECT MI_Prp.get_Inf_Property(202, ?, NULL),
                       MI_Prp.get_Inf_Property(202, ?, NULL)
                  FROM dual
                """)) {
            query.setString(1, TEMPLATE_PATH_PROPERTY);
            query.setString(2, REPORT_JAR_PATH_PROPERTY);
            try (var rows = query.executeQuery()) {
                if (!rows.next()) {
                    throw new SQLException("Не удалось прочитать пути файлов печати ВС 202 из MI_Prp");
                }
                String template = rows.getString(1);
                return new PrintPaths(template == null || template.isBlank() ? defaultTemplate : template, rows.getString(2));
            }
        }
    }

    private ReportConfig readConfig(TaskContext tc) throws Exception {
        try (IDataCall call = open(tc, configXml, "AP_SERVER.GetReportConf")) {
            reportParams(call).execute();
            String charset = call.get("Charset_Name");
            if (charset == null || charset.isBlank()) {
                throw new IllegalStateException("AP_SERVER.GetReportConf: не задана кодировка макета 49");
            }
            return new ReportConfig(call.get("Report_Ufs"), Charset.forName(charset));
        }
    }

    private List<String> resolveParams(TaskContext tc, long dogId) throws Exception {
        List<CatalogParam> definitions = readCatalog(tc);
        int size = definitions.isEmpty() ? MIN_PARAMETERS
                : Math.max(MIN_PARAMETERS, definitions.getLast().number());
        String[] params = new String[size];
        params[0] = tc.getSessionID().toString();
        params[1] = Long.toString(dogId);
        String[] resolved = params.clone();

        for (CatalogParam parameter : definitions) {
            int index = parameter.number() - 1;
            if (index < 2) {
                continue;
            }

            String defaultValue = parameter.defaultValue();
            if (defaultValue == null) {
                if (parameter.saved()) {
                    try (IDataCall call = open(tc, configXml, "PREF.Get_PreferenceParam")) {
                        reportParams(call).set("Param_Num", parameter.number()).execute();
                        resolved[index] = call.get("val");
                    }
                }
            } else if (defaultValue.startsWith("&")) {
                try (IDataCall call = open(tc, configXml, "AP_SERVER.CallMacro")) {
                    call.set("macro", defaultValue.substring(1))
                            .set("param", Arrays.asList(params)).execute();
                    resolved[index] = call.get("val");
                }
            } else {
                params[index] = defaultValue;
                resolved[index] = defaultValue;
            }
        }

        return Arrays.asList(resolved);
    }

    private static List<CatalogParam> readCatalog(TaskContext tc) throws SQLException {
        List<CatalogParam> definitions = new ArrayList<>();
        try (var query = tc.getConnection().prepareStatement("""
                SELECT IPARAMNUM, CPARAMDEFAULT, SAVE
                  FROM AP_REPORT_CAT_PARAM
                 WHERE REPORT_TYPE_ID = ? AND REPORT_ID = ?
                 ORDER BY IPARAMNUM
                """)) {
            query.setLong(1, REPORT_TYPE_ID);
            query.setLong(2, REPORT_ID);
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    int number = rows.getInt("IPARAMNUM");
                    if (number <= 0) {
                        throw new SQLException("AP_REPORT_CAT_PARAM: недопустимый IPARAMNUM=" + number);
                    }
                    definitions.add(new CatalogParam(
                            number, rows.getString("CPARAMDEFAULT"), "Y".equals(rows.getString("SAVE"))));
                }
            }
        }
        return definitions;
    }

    private void audit(TaskContext tc, List<String> params) throws Exception {
        try (IDataCall call = open(tc, configXml, "AP_SERVER.AuditReport")) {
            reportParams(call).set("param", params).execute();
            String notice = call.get("notice");
            if (notice != null && !notice.isEmpty()) {
                throw new IllegalStateException("AP_SERVER.AuditReport: " + notice);
            }
        }
    }

    private Set<Integer> install(TaskContext tc, List<String> params) throws Exception {
        Set<Integer> cursors = new HashSet<>();
        try (IDataCall call = SQLCallBuilder.NEW(tc).url(cursorXml).name("AP_SERVER.InstallReport")
                .closeAfterExecute(false).build()) {
            reportParams(call).set("Report_Sort", null).set("param", params).execute();
            try (ResultSet roles = call.get("cursor_role")) {
                if (roles != null) {
                    while (roles.next()) {
                        cursors.add(roles.getInt("CURSOR_NUM"));
                    }
                }
            }
        }
        return cursors;
    }

    private void writeSpool(TaskContext tc, Path spool, Charset charset, Set<Integer> cursors) throws Exception {
        try (IDataCall next = open(tc, cursorXml, "AP_SERVER.GetNextPart")) {
            if (cursors.isEmpty() || !nextPart(next)) {
                throw new IllegalStateException("AP_SERVER.GetNextPart: нет данных для макета 700015 / 49");
            }

            try (BufferedWriter writer = Files.newBufferedWriter(
                    spool, charset, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                writer.write("\u0012" + ROW_END);
                Integer previousPart = null;
                do {
                    int part = next.<Integer>get("Part");
                    int columns = next.<Integer>get("PCnt");
                    List<?> values = next.get("PVal");
                    if (columns <= 0 || values == null || values.size() % columns != 0) {
                        throw new SQLException("AP_SERVER.GetNextPart: некорректный блок CURSOR" + part);
                    }
                    if (part > 0 && !Integer.valueOf(part).equals(previousPart)) {
                        if (!cursors.contains(part)) {
                            throw new SQLException("AP_SERVER.GetNextPart: неизвестный CURSOR" + part);
                        }
                        writer.write("CURSOR" + part + "\r\n");
                        previousPart = part;
                    }

                    writeRows(tc, writer, columns, values);
                } while (nextPart(next));
            }
        }
    }

    private static boolean nextPart(IDataCall call) throws Exception {
        call.execute();
        Integer ok = call.get("Ok");
        if (Integer.valueOf(1).equals(ok)) {
            return true;
        }
        if (Integer.valueOf(0).equals(ok)) {
            return false;
        }
        throw new SQLException("AP_SERVER.GetNextPart: неожиданный Ok=" + ok);
    }

    private void writeRows(TaskContext tc, BufferedWriter writer, int columns, List<?> values) throws Exception {
        int rows = values.size() / columns;
        for (int row = 0; row < rows; row++) {
            for (int col = 0; col < columns; col++) {
                String value = (String) values.get(row + col * rows);
                if (value != null) {
                    if (rows == 1 && value.startsWith("<CLOB:")) {
                        writeClob(tc, writer, col + 1);
                    } else {
                        writer.write(value);
                    }
                }
                writer.write(FIELD_END);
            }
            writer.write(ROW_END);
        }
    }

    private void writeClob(TaskContext tc, BufferedWriter writer, int column) throws Exception {
        try (IDataCall call = open(tc, cursorXml, "AP_SERVER.GetClobVal")) {
            int position = 1;
            int length = CLOB_BUFFER_LENGTH;
            call.set("colnum", column);
            while (true) {
                call.set("pfrom", position).set("buflen", length).execute();
                String chunk = call.get("buffer");
                if (chunk == null || chunk.isEmpty()) {
                    return;
                }
                writer.write(chunk);
                if (chunk.length() < CLOB_BUFFER_LENGTH) {
                    return;
                }
                Integer nextPosition = call.get("pfrom_ok");
                Integer nextLength = call.get("buflen_ok");
                if (nextPosition == null || nextPosition <= position || nextLength == null || nextLength <= 0) {
                    throw new SQLException("AP_SERVER.GetClobVal: позиция чтения не продвинулась, col=" + column);
                }
                position = nextPosition;
                length = nextLength;
            }
        }
    }

    private void freeResource(TaskContext tc) throws Exception {
        try (IDataCall call = open(tc, cursorXml, "AP_SERVER.FreeResource")) {
            call.execute();
        }
    }

    private static IDataCall reportParams(IDataCall call) {
        return call.set("Report_Type_ID", REPORT_TYPE_ID).set("Report_ID", REPORT_ID);
    }

    private static IDataCall open(TaskContext tc, URL xml, String name) throws Exception {
        return SQLCallBuilder.NEW(tc).url(xml).name(name).build();
    }

    public record PreparedPrint(Path spool, String templateName, Charset charset, String reportJarPath) {}

    private record ReportConfig(String template, Charset charset) {}

    private record PrintPaths(String template, String reportJar) {}

    private record CatalogParam(int number, String defaultValue, boolean saved) {}
}
