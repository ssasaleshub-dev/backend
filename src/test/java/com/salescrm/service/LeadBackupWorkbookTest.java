package com.salescrm.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.salescrm.domain.enumeration.LeadStatus;
import com.salescrm.domain.enumeration.PlatformType;
import com.salescrm.service.dto.LeadDetailedDTO;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class LeadBackupWorkbookTest {

    private static LeadDetailedDTO lead() {
        LeadDetailedDTO l = new LeadDetailedDTO();
        l.setId(987654L);
        l.setLeadNumber(1001L);
        l.setCustomerName("=Asha");
        l.setPhoneNumber("+919000000001");
        l.setCreatedTime(Instant.parse("2026-12-23T18:29:00Z"));
        l.setStatus(LeadStatus.PROPOSAL_SENT);
        l.setLeadQuality(com.salescrm.domain.enumeration.LeadQuality.HOT);
        l.setPlatform(PlatformType.IG);
        l.setVisaType("STUDY_VISA");
        l.setAssignedTo("Ravi1");
        l.setNotes("Page ID: 555 | [2026-12-23 10:00 · ravi1] [Call Outcome: Not answered] no reply | Wants\u0001 May intake");
        l.setMetaFormResponses("[{\"key\":\"a\",\"label\":\"Your degree?\",\"value\":\"completed_ug\"}]");
        return l;
    }

    private static String cell(Sheet sheet, int row, String title) {
        for (var c : sheet.getRow(0)) {
            if (c.getStringCellValue().equals(title)) {
                var cell = sheet.getRow(row).getCell(c.getColumnIndex(), Row.MissingCellPolicy.CREATE_NULL_AS_BLANK);
                return switch (cell.getCellType()) {
                    case NUMERIC -> title.equals("Received on") ? cell.getLocalDateTimeCellValue().toString() : String.valueOf((long) cell.getNumericCellValue());
                    default -> cell.getStringCellValue();
                };
            }
        }
        throw new AssertionError("No column " + title);
    }

    @Test
    void writesLeadsTheWayTheScreensShowThem() throws Exception {
        byte[] file = LeadBackupWorkbook.create(List.of(lead()), List.of(), LocalDate.of(2026, 12, 23), Map.of("ravi1", "Ravi K"), Map.of(987654L, "1. 24 Dec 2026 - Call after 5"));
        try (XSSFWorkbook book = new XSSFWorkbook(new ByteArrayInputStream(file))) {
            Sheet all = book.getSheet("All leads");
            assertThat(cell(all, 1, "Lead No")).isEqualTo("1001");
            assertThat(cell(all, 1, "Name")).isEqualTo("=Asha");
            assertThat(cell(all, 1, "Phone")).isEqualTo("+919000000001");
            assertThat(cell(all, 1, "Received on")).isEqualTo("2026-12-23T23:59");
            assertThat(cell(all, 1, "Category")).isEqualTo("USA Visa");
            assertThat(cell(all, 1, "Lead status")).isEqualTo("Documents Received");
            assertThat(cell(all, 1, "Call status")).isEqualTo("RNR");
            assertThat(cell(all, 1, "Lead quality")).isEqualTo("Hot");
            assertThat(cell(all, 1, "Responsible person")).isEqualTo("Ravi K");
            assertThat(cell(all, 1, "Follow-ups")).isEqualTo("1. 24 Dec 2026 - Call after 5");
            assertThat(cell(all, 1, "Notes")).isEqualTo("[2026-12-23 10:00 · ravi1] [Call Outcome: Not answered] no reply\nWants May intake");
            assertThat(cell(all, 1, "Form answers")).isEqualTo("Your degree?: completed ug");
            for (var c : all.getRow(1)) assertThat(c.toString()).doesNotContain("987654");
            assertThat(book.getSheet("New leads 23 Dec").getLastRowNum()).isZero();
        }
    }

    @Test
    void emptyLeadAndVeryLongNoteDoNotBreakTheFile() throws Exception {
        LeadDetailedDTO longNote = lead();
        longNote.setNotes("x".repeat(50_000));
        byte[] file = LeadBackupWorkbook.create(List.of(new LeadDetailedDTO(), longNote), List.of(longNote), LocalDate.of(2026, 1, 1), Map.of(), Map.of());
        try (XSSFWorkbook book = new XSSFWorkbook(new ByteArrayInputStream(file))) {
            assertThat(cell(book.getSheet("All leads"), 1, "Responsible person")).isEqualTo("Unassigned");
            assertThat(cell(book.getSheet("All leads"), 2, "Notes")).hasSize(32_001);
            assertThat(cell(book.getSheet("All leads"), 2, "Responsible person")).isEqualTo("Ravi1");
        }
    }
}
