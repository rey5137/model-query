package com.rey.modelquery.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** R-ERR-06. Remove a code from this baseline when its guide row gives a concrete action. Never add one. */
class DiagnosticRowsTest {
    private static final Set<String> OLDER = Set.of("""
            MQ1001 MQ1002 MQ1003 MQ1004 MQ1101 MQ1102 MQ1103 MQ1104 MQ1105 MQ1106 MQ1107 MQ1201
            MQ1202 MQ1203 MQ1204 MQ1205 MQ1206 MQ1207 MQ1208 MQ1209 MQ1301 MQ1302 MQ1303 MQ1304
            MQ1305 MQ1306 MQ1307 MQ1308 MQ1309 MQ1310 MQ1311 MQ1312 MQ1313 MQ1314 MQ1315 MQ1316
            MQ1317 MQ1318 MQ1319 MQ1320 MQ1321 MQ1322 MQ1323 MQ1324 MQ1401 MQ1402 MQ1403 MQ1404
            MQ1405 MQ1406 MQ1407 MQ1408 MQ1409 MQ1410 MQ1411 MQ1412 MQ1501 MQ1502 MQ1503 MQ1504
            MQ1505 MQ1506 MQ1507 MQ1508 MQ1509 MQ1510 MQ1511 MQ1512 MQ1513 MQ1514 MQ1601 MQ1602
            MQ1603 MQ1604 MQ1605 MQ1606 MQ1607 MQ1608 MQ1610 MQ1611 MQ1612 MQ1613 MQ1701
            MQ1702 MQ1703 MQ1704 MQ1705 MQ1706 MQ1707 MQ1708 MQ1711 MQ1713 MQ1714 MQ1715 MQ1716
            MQ1801 MQ1802 MQ1803 MQ1805 MQ1806 MQ1807 MQ1808 MQ1809 MQ1901 MQ1902 MQ1903
            MQ1904 MQ1905 MQ1906 MQ1907 MQ1908 MQ1909 MQ1910 MQ1911 MQ1912 MQ2001 MQ2002 MQ2003
            MQ2005 MQ2101 MQ2102 MQ2201 MQ2202 MQ2203 MQ2204 MQ2205 MQ2206 MQ2207 MQ2208 MQ2209
            MQ2210 MQ2211 MQ2212 MQ2213 MQ2214 MQ2215 MQ2216 MQ2301 MQ2501 MQ2502 MQ2503 MQ2601
            MQ2602 MQ2603 MQ2604 MQ2605 MQ2606 MQ2607 MQ2608 MQ2609 MQ2701 MQ2702 MQ2703 MQ3032
            MQ4001 MQ4002 MQ4003 MQ4004 MQ4005 MQ4006 MQ4007 MQ4008 MQ4009 MQ4010 MQ4011 MQ4012
            MQ4013 MQ4014 MQ4015 MQ4018 MQ4019 MQ4020 MQ4022
            """.strip().split("\\s+"));
    private static final Pattern FIX = Pattern.compile(".*\\*\\*Fix\\*\\* [A-Z][a-z]+ .+\\|");

    @Test
    void ac_qa_14_every_runtime_code_has_two_rows_and_a_way_forward() throws IOException {
        var docs = Path.of("..", "docs");
        var glossary = Files.readAllLines(docs.resolve("spec/reference/90-errors-glossary.md"));
        var guide = Files.readAllLines(docs.resolve("site/docs/diagnostics.md"));
        assertThat(Arrays.stream(MqCode.values()).map(MqCode::code)).containsAll(OLDER);
        for (MqCode code : MqCode.values()) {
            var prefix = "| `" + code.code() + "` | ";
            assertThat(glossary).as("glossary for %s", code).filteredOn(row -> row.startsWith(prefix)).hasSize(1);
            var rows = guide.stream().filter(row -> row.startsWith(prefix)).toList();
            assertThat(rows).as("diagnostics for %s", code).hasSize(1);
            if (code == MqCode.MQ1326 || code == MqCode.MQ4016) {
                assertThat(rows.get(0)).contains("filters.md#when-a-right-join-is-refused");
            }
            if (code == MqCode.MQ1609 || code == MqCode.MQ1804) {
                String page = code == MqCode.MQ1609 ? "bulk-writes" : "inserts";
                assertThat(rows.get(0)).contains(page + ".md#when-a-parent-key-cannot-be-copied");
            }
            assertThat(FIX.matcher(rows.get(0)).matches()).as("Add **Fix** and an action for %s, then remove it "
                    + "from OLDER", code).isEqualTo(!OLDER.contains(code.code()));
        }
    }
}
