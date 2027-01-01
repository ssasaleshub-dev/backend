package com.salescrm.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.salescrm.domain.enumeration.LeadStatus;
import com.salescrm.domain.enumeration.PlatformType;
import com.salescrm.service.dto.LeadDetailedDTO;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;

/** Makes the Excel file of the daily lead backup. Database ids are never written to it. */
final class LeadBackupWorkbook {

    static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_CELL = 32_000; // Excel allows 32,767 characters in a cell
    private static final Pattern CALL_RESULT = Pattern.compile("\\[call outcome:\\s*([^\\]]+)", Pattern.CASE_INSENSITIVE);
    /** Lines the server writes by itself when a lead comes in from a Meta form */
    private static final Pattern FORM_NOTE = Pattern.compile("^(captured via|page id:|campaign:|cgpa/percentage:|cgpa:\\s*$)", Pattern.CASE_INSENSITIVE);

    /** Same names as on the screens (LEAD_STATUSES and LEAD_CATEGORIES in the web app). */
    private static final Map<LeadStatus, String> STATUS = Map.of(
        LeadStatus.CREATED, "New Lead",
        LeadStatus.CONTACTED, "Contacted",
        LeadStatus.QUALIFIED, "Qualified",
        LeadStatus.COUNSELLING_COMPLETED, "Counselling Completed",
        LeadStatus.PROPOSAL_SENT, "Documents Received",
        LeadStatus.NEGOTIATION, "Application Started",
        LeadStatus.CONVERTED, "Admission Confirmed",
        LeadStatus.WON, "Visa Success",
        LeadStatus.LOST, "Lost"
    );
    private static final Map<String, String> CATEGORY = Map.of(
        "WORK_VISA", "Work Visa",
        "STUDY_VISA", "USA Visa",
        "LLB_ADMISSION", "LLB",
        "MBA_ADMISSION", "MBA",
        "MPHARM_ADMISSION", "M.Pharm",
        "MPT_ADMISSION", "MPT",
        "DOMESTIC_COLLEGE_ADMISSION", "Other college",
        "OTHER_VISA", "Other Visa"
    );
    private static final Map<PlatformType, String> PLATFORM = Map.of(
        PlatformType.IG, "Instagram",
        PlatformType.FB, "Facebook",
        PlatformType.WHATSAPP, "WhatsApp",
        PlatformType.OTHER, "Other"
    );

    private record Column(String title, int width, Function<LeadDetailedDTO, Object> value) {}

    private LeadBackupWorkbook() {}

    static Instant receivedAt(LeadDetailedDTO lead) {
        return lead.getCreatedTime() != null ? lead.getCreatedTime() : lead.getCreatedAt();
    }

    static String category(LeadDetailedDTO lead) {
        String type = lead.getVisaType();
        return type == null || type.isBlank() ? "Not set" : CATEGORY.getOrDefault(type.trim().toUpperCase(Locale.ROOT), words(type));
    }

    static byte[] create(List<LeadDetailedDTO> all, List<LeadDetailedDTO> fresh, LocalDate day, Map<String, String> staffNames, Map<Long, String> followUps)
        throws IOException {
        List<Column> columns = columns(staffNames, followUps);
        try (SXSSFWorkbook book = new SXSSFWorkbook(100); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle head = book.createCellStyle();
            Font bold = book.createFont();
            bold.setBold(true);
            bold.setColor(IndexedColors.WHITE.getIndex());
            head.setFont(bold);
            head.setFillForegroundColor(IndexedColors.DARK_GREEN.getIndex());
            head.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            head.setVerticalAlignment(VerticalAlignment.CENTER);
            CellStyle text = book.createCellStyle();
            text.setDataFormat(book.createDataFormat().getFormat("@"));
            text.setVerticalAlignment(VerticalAlignment.TOP);
            CellStyle time = book.createCellStyle();
            time.setDataFormat(book.createDataFormat().getFormat("dd-mmm-yyyy hh:mm AM/PM"));
            time.setAlignment(HorizontalAlignment.LEFT);
            time.setVerticalAlignment(VerticalAlignment.TOP);
            CellStyle number = book.createCellStyle();
            number.setAlignment(HorizontalAlignment.LEFT);
            number.setVerticalAlignment(VerticalAlignment.TOP);

            String date = DateTimeFormatter.ofPattern("dd MMM", Locale.ENGLISH).format(day);
            fill(book.createSheet("All leads"), all, columns, head, text, time, number);
            fill(book.createSheet("New leads " + date), fresh, columns, head, text, time, number);
            book.write(out);
            return out.toByteArray();
        }
    }

    private static void fill(
        Sheet sheet, List<LeadDetailedDTO> leads, List<Column> columns, CellStyle head, CellStyle text, CellStyle time, CellStyle number
    ) {
        Row top = sheet.createRow(0);
        top.setHeightInPoints(22);
        for (int i = 0; i < columns.size(); i++) {
            Cell cell = top.createCell(i);
            cell.setCellValue(columns.get(i).title());
            cell.setCellStyle(head);
            sheet.setColumnWidth(i, columns.get(i).width() * 256);
        }
        int at = 1;
        for (LeadDetailedDTO lead : leads) {
            Row row = sheet.createRow(at++);
            for (int i = 0; i < columns.size(); i++) {
                Object value = columns.get(i).value().apply(lead);
                if (value == null || "".equals(value)) continue;
                Cell cell = row.createCell(i);
                if (value instanceof Instant instant) {
                    cell.setCellValue(instant.atZone(IST).toLocalDateTime());
                    cell.setCellStyle(time);
                } else if (value instanceof Long n) {
                    cell.setCellValue(n);
                    cell.setCellStyle(number);
                } else {
                    cell.setCellValue(clean(value.toString()));
                    cell.setCellStyle(text);
                }
            }
        }
        sheet.createFreezePane(2, 1);
        sheet.setAutoFilter(new CellRangeAddress(0, Math.max(leads.size(), 1), 0, columns.size() - 1));
    }

    private static List<Column> columns(Map<String, String> staffNames, Map<Long, String> followUps) {
        return List.of(
            new Column("Lead No", 10, LeadDetailedDTO::getLeadNumber),
            new Column("Name", 26, LeadDetailedDTO::getCustomerName),
            new Column("Phone", 18, LeadDetailedDTO::getPhoneNumber),
            new Column("Email", 30, LeadDetailedDTO::getEmail),
            new Column("City", 18, LeadDetailedDTO::getCity),
            new Column("Received on", 22, LeadBackupWorkbook::receivedAt),
            new Column("Category", 15, LeadBackupWorkbook::category),
            new Column("Lead status", 23, l -> l.getStatus() == null ? STATUS.get(LeadStatus.CREATED) : STATUS.get(l.getStatus())),
            new Column("Call status", 20, l -> callStatus(l.getNotes())),
            new Column("Lead quality", 14, l -> l.getLeadQuality() == null ? "" : l.getLeadQuality().getLabel()),
            new Column("Responsible person", 20, l -> owner(l.getAssignedTo(), staffNames)),
            new Column("Source", 16, l -> l.getSource() == null ? "" : l.getSource().getLabel()),
            new Column("Platform", 14, l -> l.getPlatform() == null ? "" : PLATFORM.get(l.getPlatform())),
            new Column("Campaign", 34, LeadDetailedDTO::getCampaignName),
            new Column("Ad set", 26, LeadDetailedDTO::getAdSetName),
            new Column("Ad", 26, LeadDetailedDTO::getAdName),
            new Column("Age", 14, l -> words(l.getAge())),
            new Column("Education", 24, l -> words(l.getEducationalQualification())),
            new Column("Marks / CGPA", 15, LeadDetailedDTO::getStudentPercentage),
            new Column("Working now", 14, l -> words(l.getAreYouWorking())),
            new Column("Budget", 18, l -> words(l.getClientBudget())),
            new Column("Payment status", 16, l -> sentence(l.getPaymentStatus())),
            new Column("Payment details", 26, LeadDetailedDTO::getPaymentDetails),
            new Column("Closing date", 18, l -> words(l.getClosingDate())),
            new Column("Follow-ups", 50, l -> l.getId() == null ? "" : followUps.get(l.getId())),
            new Column("Notes", 60, l -> notes(l.getNotes())),
            new Column("Form answers", 60, l -> answers(l.getMetaFormResponses()))
        );
    }

    private static String owner(String login, Map<String, String> names) {
        return login == null || login.isBlank() ? "Unassigned" : names.getOrDefault(login.trim().toLowerCase(Locale.ROOT), login);
    }

    /** The result of the last call; the texts are the ones the web app saves in the notes. */
    static String callStatus(String notes) {
        if (notes == null) return "";
        String last = "";
        Matcher m = CALL_RESULT.matcher(notes);
        while (m.find()) last = m.group(1).trim();
        String key = last.toLowerCase(Locale.ROOT);
        if (key.startsWith("callback requested")) return "Call back later";
        return switch (key) {
            case "not answered", "ringing / no answer" -> "RNR";
            case "highly interested candidate" -> "Interested";
            case "not interested / lost" -> "Not interested";
            case "busy / declined" -> "Busy";
            case "switched off / not reachable" -> "Switched off";
            case "connected", "connected & qualified", "connected & spoke with candidate", "spoke to the customer" -> "Spoke to customer";
            default -> last;
        };
    }

    /** One note per line, without the lines the server added by itself. */
    static String notes(String notes) {
        if (notes == null) return "";
        List<String> lines = new ArrayList<>();
        for (String part : notes.split("\\s*\\|\\s*")) {
            String line = part.trim();
            if (!line.isEmpty() && !FORM_NOTE.matcher(line).find()) lines.add(line);
        }
        return String.join("\n", lines);
    }

    /** "Question: answer", one per line. */
    static String answers(String json) {
        if (json == null || json.isBlank()) return "";
        List<String> lines = new ArrayList<>();
        try {
            for (JsonNode answer : JSON.readTree(json)) {
                String value = words(answer.path("value").asText(""));
                String label = answer.path("label").asText(answer.path("key").asText(""));
                if (!value.isEmpty()) lines.add(label + ": " + value);
            }
        } catch (IOException e) {
            return json;
        }
        return String.join("\n", lines);
    }

    private static String words(String value) {
        return value == null ? "" : value.trim().replace('_', ' ');
    }

    private static String sentence(String value) {
        String text = words(value).toLowerCase(Locale.ROOT);
        return text.isEmpty() ? "" : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    private static String clean(String value) {
        String text = value.replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]", "");
        return text.length() > MAX_CELL ? text.substring(0, MAX_CELL) + "…" : text;
    }
}
