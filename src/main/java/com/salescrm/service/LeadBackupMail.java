package com.salescrm.service;

import com.salescrm.service.dto.LeadDetailedDTO;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.web.util.HtmlUtils;

/** The text of the daily lead backup email, in the same green design as the other SSA Saleshub emails (see CrmEmailServiceImpl). */
final class LeadBackupMail {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);
    private static final String LABEL = "padding:10px 0;color:#64748b;font-size:13px;border-bottom:1px solid #f1f5f9;";
    private static final String VALUE = "padding:10px 0;font-weight:700;border-bottom:1px solid #f1f5f9;text-align:right;";
    private static final String TEXT = "<p style='color:#475569;font-size:14px;line-height:1.5;margin:0 0 8px;'>";
    private static final String TABLE = "<table width='100%' cellpadding='0' cellspacing='0' border='0' style='margin:12px 0 22px;'>";

    private LeadBackupMail() {}

    static String html(LocalDate day, int total, List<LeadDetailedDTO> fresh) {
        StringBuilder categories = new StringBuilder();
        byCategory(fresh).forEach((name, count) -> categories.append(row(HtmlUtils.htmlEscape(name), String.valueOf(count), "#0f172a", 14)));

        return (
            "<!DOCTYPE html><html lang='en'><head><meta charset='UTF-8'>" +
            "<meta name='viewport' content='width=device-width,initial-scale=1.0'>" +
            "<meta name='format-detection' content='telephone=no'>" +
            "<title>SSA Saleshub - Daily Lead Backup</title>" +
            "<style>@media only screen and (max-width: 600px) {" +
            ".email-wrapper { padding: 12px 6px !important; }" +
            ".email-card { width: 100% !important; max-width: 100% !important; border-radius: 12px !important; }" +
            ".header-box { padding: 14px 16px !important; }" +
            ".brand-title { font-size: 16px !important; }" +
            ".brand-sub { font-size: 10px !important; }" +
            ".body-box { padding: 20px 16px !important; }" +
            ".cta-btn { display: block !important; width: 100% !important; box-sizing: border-box !important; text-align: center !important; padding: 12px 18px !important; }" +
            ".footer-box { padding: 16px 14px !important; }" +
            "}</style></head>" +
            "<body style='margin:0;padding:0;background-color:#f8fafc;font-family:Arial,Helvetica,sans-serif;color:#222222;-webkit-font-smoothing:antialiased;'>" +
            "<table width='100%' cellpadding='0' cellspacing='0' border='0' bgcolor='#f8fafc' class='email-wrapper' style='padding:24px 10px;margin:0 auto;width:100% !important;'><tr><td align='center'>" +
            "<table width='100%' cellpadding='0' cellspacing='0' border='0' class='email-card' style='max-width:560px;margin:0 auto;background:#ffffff;border-radius:16px;overflow:hidden;border:1px solid #e2e8f0;box-shadow:0 4px 20px rgba(0,0,0,0.04);'>" +
            // Brand header
            "<tr><td class='header-box' style='background:linear-gradient(135deg, #064e3b 0%, #047857 55%, #059669 100%);border-bottom:3px solid #facc15;padding:16px 20px;'>" +
            "<table cellpadding='0' cellspacing='0' border='0' width='100%'><tr>" +
            "<td style='vertical-align:middle;width:40px;min-width:40px;'><img src='https://ssasaleshub.cloud/brand-logo.jpg' width='38' height='38' alt='SSA Logo' style='display:block;border-radius:10px;border:1.5px solid rgba(250,204,21,0.6);box-shadow:0 2px 8px rgba(0,0,0,0.25);' /></td>" +
            "<td style='vertical-align:middle;padding-left:12px;'>" +
            "<div class='brand-title' style='color:#ffffff;font-size:17px;font-weight:800;letter-spacing:-0.2px;line-height:1.2;white-space:nowrap;'>SSA Saleshub</div>" +
            "<div class='brand-sub' style='color:#fef08a;font-size:11px;font-weight:500;margin-top:2px;white-space:nowrap;'>Daily Lead Backup</div>" +
            "</td></tr></table></td></tr>" +
            // Body
            "<tr><td class='body-box' style='padding:26px 24px 22px;'>" +
            "<h2 style='margin:0 0 6px;color:#065f46;font-size:20px;font-weight:700;letter-spacing:-0.3px;'>Daily Lead Backup</h2>" +
            TEXT + "Hello,</p>" +
            TEXT + "Your lead backup is attached to this email as an Excel file.</p>" +
            TABLE +
            row("Date", DAY.format(day), "#047857", 14) +
            row("All leads", String.valueOf(total), "#0f172a", 15) +
            row("New leads", String.valueOf(fresh.size()), "#0f172a", 15) +
            "</table>" +
            (categories.isEmpty()
                    ? ""
                    : "<h3 style='margin:0;color:#065f46;font-size:15px;font-weight:700;'>New leads by category</h3>" + TABLE + categories + "</table>") +
            TEXT + "The file has two sheets: all leads, and the new leads of this day.</p>" +
            "<div style='text-align:center;margin:24px 0 18px;'>" +
            "<a href='https://ssasaleshub.cloud/leads' class='cta-btn' style='display:inline-block;background:linear-gradient(135deg, #059669 0%, #047857 100%);color:#ffffff;padding:12px 30px;border-radius:8px;text-decoration:none;font-size:14px;font-weight:700;letter-spacing:0.3px;'>Open Leads in CRM &rarr;</a></div>" +
            "<p style='color:#64748b;font-size:12px;line-height:1.5;margin:16px 0 0;text-align:center;'>This file has customer details. Please do not forward it.</p>" +
            "</td></tr>" +
            // Brand footer
            "<tr><td class='footer-box' style='background:#f8fafc;padding:18px 24px;text-align:center;border-top:1px solid #e2e8f0;'>" +
            "<p style='margin:0;color:#64748b;font-size:12px;line-height:1.6;'>&copy; " + LocalDate.now(LeadBackupWorkbook.IST).getYear() + " SSA Saleshub" +
            "&nbsp;&bull;&nbsp; <a href='https://ssasaleshub.cloud' style='color:#059669;font-weight:600;text-decoration:none;'>ssasaleshub.cloud</a></p>" +
            "<p style='margin:4px 0 0;color:#94a3b8;font-size:11px;'>This is an automated lead backup email. Please do not reply.</p>" +
            "</td></tr></table></td></tr></table></body></html>"
        );
    }

    /** The same content for mail apps that do not show HTML. */
    static String text(LocalDate day, int total, List<LeadDetailedDTO> fresh) {
        StringBuilder sb = new StringBuilder("SSA Saleshub - Daily Lead Backup\n\nHello,\n\nYour lead backup is attached to this email as an Excel file.\n\n");
        sb.append("Date: ").append(DAY.format(day)).append("\nAll leads: ").append(total).append("\nNew leads: ").append(fresh.size()).append('\n');
        if (!fresh.isEmpty()) {
            sb.append("\nNew leads by category\n");
            byCategory(fresh).forEach((name, count) -> sb.append(name).append(": ").append(count).append('\n'));
        }
        return sb
            .append("\nThe file has two sheets: all leads, and the new leads of this day.\n")
            .append("This file has customer details. Please do not forward it.\n\nhttps://ssasaleshub.cloud/leads\n")
            .toString();
    }

    private static Map<String, Integer> byCategory(List<LeadDetailedDTO> fresh) {
        Map<String, Integer> counts = new TreeMap<>();
        fresh.forEach(l -> counts.merge(LeadBackupWorkbook.category(l), 1, Integer::sum));
        return counts;
    }

    private static String row(String label, String value, String color, int size) {
        return "<tr><td style='" + LABEL + "'>" + label + "</td><td style='" + VALUE + "color:" + color + ";font-size:" + size + "px;'>" + value + "</td></tr>";
    }
}
