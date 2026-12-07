package fu.se184491.loadmaster_be.service.billing;

import com.itextpdf.text.*;
import com.itextpdf.text.pdf.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Shared generator for bilingual (Vietnamese / English) LoadMaster invoice PDFs
 * using bundled NotoSans Unicode fonts and brand styling.
 */
@Slf4j
public final class InvoicePdfGenerator {

    private static final String FONT_REGULAR_PATH = "fonts/NotoSans-Regular.ttf";
    private static final String FONT_BOLD_PATH = "fonts/NotoSans-Bold.ttf";
    private static final String LOGO_PATH = "images/loadmaster-logo.png";

    private static final BaseColor BRAND_BLUE = new BaseColor(0, 102, 255);
    private static final BaseColor DARK_TEXT = new BaseColor(15, 23, 42);
    private static final BaseColor MUTED_TEXT = new BaseColor(100, 116, 139);
    private static final BaseColor BORDER_COLOR = new BaseColor(210, 220, 230);
    private static final BaseColor HEADER_BG = new BaseColor(241, 245, 249);
    private static final BaseColor PAID_BG = new BaseColor(220, 252, 231);
    private static final BaseColor PAID_TEXT = new BaseColor(22, 101, 52);

    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DT_FORMAT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");

    private static volatile BaseFont cachedRegular;
    private static volatile BaseFont cachedBold;

    private InvoicePdfGenerator() {}

    public record InvoicePdfData(
            String invoiceNumber,
            String transactionRef,
            LocalDateTime issuedAt,
            String paymentMethod,
            String companyName,
            String companyCode,
            String taxCode,
            String billingEmail,
            String representativeName,
            String itemDescription,
            String billingPeriodText,
            BigDecimal totalAmountVnd,
            String websiteUrl
    ) {}

    public static byte[] generate(InvoicePdfData data) {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Document document = new Document(PageSize.A4, 36, 36, 36, 36);
            PdfWriter.getInstance(document, out);
            document.open();

            BaseFont regularBase = getRegularBaseFont();
            BaseFont boldBase = getBoldBaseFont();

            Font titleFont = new Font(boldBase, 16, Font.NORMAL, BRAND_BLUE);
            Font brandFont = new Font(boldBase, 13, Font.NORMAL, DARK_TEXT);
            Font sectionFont = new Font(boldBase, 9.5f, Font.NORMAL, BRAND_BLUE);
            Font boldFont = new Font(boldBase, 9.5f, Font.NORMAL, DARK_TEXT);
            Font normalFont = new Font(regularBase, 9.5f, Font.NORMAL, DARK_TEXT);
            Font mutedFont = new Font(regularBase, 8.5f, Font.NORMAL, MUTED_TEXT);
            Font amountTotalFont = new Font(boldBase, 12, Font.NORMAL, BRAND_BLUE);
            Font paidFont = new Font(boldBase, 9.5f, Font.NORMAL, PAID_TEXT);

            LocalDateTime issuedAt = data.issuedAt() != null ? data.issuedAt() : LocalDateTime.now(VN_ZONE);
            String issuedText = issuedAt.format(DT_FORMAT) + " (GMT+7)";

            // 1. Header Table (Logo + Brand left | Invoice title & metadata right)
            PdfPTable headerTable = new PdfPTable(2);
            headerTable.setWidthPercentage(100);
            headerTable.setWidths(new float[]{52f, 48f});
            headerTable.setSpacingAfter(14f);

            PdfPCell brandCell = new PdfPCell();
            brandCell.setBorder(Rectangle.BOTTOM);
            brandCell.setBorderColorBottom(BRAND_BLUE);
            brandCell.setBorderWidthBottom(1.8f);
            brandCell.setPaddingBottom(10f);
            brandCell.setVerticalAlignment(Element.ALIGN_MIDDLE);

            Image logo = loadLogo();
            if (logo != null) {
                logo.scaleToFit(110f, 34f);
                logo.setSpacingAfter(4f);
                brandCell.addElement(logo);
            }
            Paragraph brandP = new Paragraph("LOADMASTER PLATFORM", brandFont);
            brandCell.addElement(brandP);
            Paragraph subBrandP = new Paragraph("3D Vehicle Loading & Fleet Optimization SaaS", mutedFont);
            brandCell.addElement(subBrandP);
            headerTable.addCell(brandCell);

            PdfPCell metaCell = new PdfPCell();
            metaCell.setBorder(Rectangle.BOTTOM);
            metaCell.setBorderColorBottom(BRAND_BLUE);
            metaCell.setBorderWidthBottom(1.8f);
            metaCell.setPaddingBottom(10f);
            metaCell.setHorizontalAlignment(Element.ALIGN_RIGHT);
            metaCell.setVerticalAlignment(Element.ALIGN_MIDDLE);

            Paragraph invTitle = new Paragraph("HÓA ĐƠN THANH TOÁN", titleFont);
            invTitle.setAlignment(Element.ALIGN_RIGHT);
            metaCell.addElement(invTitle);

            Paragraph invSub = new Paragraph("PAYMENT INVOICE", mutedFont);
            invSub.setAlignment(Element.ALIGN_RIGHT);
            invSub.setSpacingAfter(4f);
            metaCell.addElement(invSub);

            String invNo = hasText(data.invoiceNumber()) ? data.invoiceNumber() : data.transactionRef();
            Paragraph invNoP = new Paragraph("Số hóa đơn / Invoice No: " + safe(invNo, "N/A"), boldFont);
            invNoP.setAlignment(Element.ALIGN_RIGHT);
            metaCell.addElement(invNoP);

            Paragraph dateP = new Paragraph("Ngày xuất / Issued At: " + issuedText, mutedFont);
            dateP.setAlignment(Element.ALIGN_RIGHT);
            metaCell.addElement(dateP);
            headerTable.addCell(metaCell);

            document.add(headerTable);

            // 2. Two-column Info Table (Provider vs Billed To)
            PdfPTable infoTable = new PdfPTable(2);
            infoTable.setWidthPercentage(100);
            infoTable.setWidths(new float[]{48f, 52f});
            infoTable.setSpacingAfter(16f);

            PdfPCell providerCell = createBoxCell(false);
            providerCell.addElement(sectionHeading("ĐƠN VỊ CUNG CẤP / PROVIDER", sectionFont));
            providerCell.addElement(new Paragraph("LoadMaster Logistics Technology", boldFont));
            if (hasText(data.websiteUrl())) {
                providerCell.addElement(new Paragraph("Website: " + data.websiteUrl(), normalFont));
            }
            providerCell.addElement(new Paragraph("Email hỗ trợ / Support: support@loadmaster.vn", normalFont));
            providerCell.addElement(new Paragraph("Phương thức / Gateway: " + safe(data.paymentMethod(), "VNPay"), normalFont));
            providerCell.addElement(new Paragraph("Mã giao dịch / Txn Ref: " + safe(data.transactionRef(), "N/A"), mutedFont));
            infoTable.addCell(providerCell);

            PdfPCell clientCell = createBoxCell(false);
            clientCell.addElement(sectionHeading("KHÁCH HÀNG / BILLED TO", sectionFont));
            clientCell.addElement(new Paragraph(safe(data.companyName(), "Doanh nghiệp khách hàng"), boldFont));
            if (hasText(data.companyCode())) {
                clientCell.addElement(new Paragraph("Mã công ty / Company Code: " + data.companyCode(), normalFont));
            }
            if (hasText(data.taxCode())) {
                clientCell.addElement(new Paragraph("Mã số thuế / Tax Code: " + data.taxCode(), normalFont));
            }
            if (hasText(data.billingEmail())) {
                clientCell.addElement(new Paragraph("Email thanh toán / Billing Email: " + data.billingEmail(), normalFont));
            }
            if (hasText(data.representativeName())) {
                clientCell.addElement(new Paragraph("Người đại diện / Representative: " + data.representativeName(), normalFont));
            }
            infoTable.addCell(clientCell);

            document.add(infoTable);

            // 3. Line Items Table
            PdfPTable itemsTable = new PdfPTable(4);
            itemsTable.setWidthPercentage(100);
            itemsTable.setWidths(new float[]{8f, 44f, 26f, 22f});
            itemsTable.setSpacingAfter(12f);

            addTableHeader(itemsTable, "STT", boldFont, Element.ALIGN_CENTER);
            addTableHeader(itemsTable, "Mô tả dịch vụ / Description", boldFont, Element.ALIGN_LEFT);
            addTableHeader(itemsTable, "Chu kỳ / Kỳ hạn", boldFont, Element.ALIGN_CENTER);
            addTableHeader(itemsTable, "Thành tiền (VNĐ)", boldFont, Element.ALIGN_RIGHT);

            String formattedAmount = String.format("%,.0f VNĐ", data.totalAmountVnd() != null ? data.totalAmountVnd() : BigDecimal.ZERO);
            addItemCell(itemsTable, "1", normalFont, Element.ALIGN_CENTER);
            addItemCell(itemsTable, safe(data.itemDescription(), "Dịch vụ nền tảng LoadMaster"), boldFont, Element.ALIGN_LEFT);
            addItemCell(itemsTable, safe(data.billingPeriodText(), "Theo gói / On-demand"), normalFont, Element.ALIGN_CENTER);
            addItemCell(itemsTable, formattedAmount, boldFont, Element.ALIGN_RIGHT);

            document.add(itemsTable);

            // 4. Summary & Payment Status Box
            PdfPTable summaryTable = new PdfPTable(2);
            summaryTable.setWidthPercentage(100);
            summaryTable.setWidths(new float[]{55f, 45f});
            summaryTable.setSpacingAfter(20f);

            PdfPCell statusCell = new PdfPCell();
            statusCell.setBorder(Rectangle.NO_BORDER);
            statusCell.setVerticalAlignment(Element.ALIGN_MIDDLE);
            PdfPTable badge = new PdfPTable(1);
            badge.setWidthPercentage(65);
            badge.setHorizontalAlignment(Element.ALIGN_LEFT);
            PdfPCell badgeCell = new PdfPCell(new Phrase("TRẠNG THÁI: ĐÃ THANH TOÁN (PAID)", paidFont));
            badgeCell.setBackgroundColor(PAID_BG);
            badgeCell.setBorderColor(PAID_TEXT);
            badgeCell.setBorderWidth(0.8f);
            badgeCell.setPadding(7f);
            badgeCell.setHorizontalAlignment(Element.ALIGN_CENTER);
            badge.addCell(badgeCell);
            statusCell.addElement(badge);
            Paragraph paidTimeP = new Paragraph("Thời gian ghi nhận / Paid At: " + issuedText, mutedFont);
            paidTimeP.setSpacingBefore(6f);
            statusCell.addElement(paidTimeP);
            summaryTable.addCell(statusCell);

            PdfPCell totalCell = new PdfPCell();
            totalCell.setBackgroundColor(HEADER_BG);
            totalCell.setBorderColor(BORDER_COLOR);
            totalCell.setPadding(10f);
            Paragraph totalLabel = new Paragraph("TỔNG THANH TOÁN / TOTAL PAID", sectionFont);
            totalLabel.setAlignment(Element.ALIGN_RIGHT);
            totalCell.addElement(totalLabel);
            Paragraph totalVal = new Paragraph(formattedAmount, amountTotalFont);
            totalVal.setAlignment(Element.ALIGN_RIGHT);
            totalVal.setSpacingBefore(4f);
            totalCell.addElement(totalVal);
            summaryTable.addCell(totalCell);

            document.add(summaryTable);

            // 5. Footer
            Paragraph footerTitle = new Paragraph("Cảm ơn Quý doanh nghiệp đã tin tưởng sử dụng dịch vụ LoadMaster Platform!", boldFont);
            footerTitle.setSpacingBefore(12f);
            document.add(footerTitle);

            Paragraph footerNote = new Paragraph(
                    "Đây là hóa đơn điện tử được tạo tự động từ hệ thống LoadMaster. Vui lòng lưu giữ tệp PDF này để đối soát khi cần thiết.",
                    mutedFont
            );
            footerNote.setSpacingBefore(3f);
            document.add(footerNote);

            document.close();
            return out.toByteArray();
        } catch (Exception e) {
            log.error("Failed to generate invoice PDF for ref={}", data != null ? data.transactionRef() : null, e);
            return new byte[0];
        }
    }

    private static Paragraph sectionHeading(String text, Font font) {
        Paragraph p = new Paragraph(text, font);
        p.setSpacingAfter(4f);
        return p;
    }

    private static PdfPCell createBoxCell(boolean shaded) {
        PdfPCell cell = new PdfPCell();
        cell.setBorderColor(BORDER_COLOR);
        cell.setBorderWidth(0.7f);
        cell.setPadding(10f);
        if (shaded) {
            cell.setBackgroundColor(HEADER_BG);
        }
        return cell;
    }

    private static void addTableHeader(PdfPTable table, String text, Font font, int align) {
        PdfPCell cell = new PdfPCell(new Phrase(text, font));
        cell.setBackgroundColor(HEADER_BG);
        cell.setBorderColor(BORDER_COLOR);
        cell.setPadding(8f);
        cell.setHorizontalAlignment(align);
        cell.setVerticalAlignment(Element.ALIGN_MIDDLE);
        table.addCell(cell);
    }

    private static void addItemCell(PdfPTable table, String text, Font font, int align) {
        PdfPCell cell = new PdfPCell(new Phrase(text, font));
        cell.setBorderColor(BORDER_COLOR);
        cell.setPadding(8f);
        cell.setHorizontalAlignment(align);
        cell.setVerticalAlignment(Element.ALIGN_MIDDLE);
        table.addCell(cell);
    }

    private static Image loadLogo() {
        try {
            ClassPathResource res = new ClassPathResource(LOGO_PATH);
            if (!res.exists()) return null;
            try (InputStream in = res.getInputStream()) {
                return Image.getInstance(in.readAllBytes());
            }
        } catch (Exception e) {
            log.debug("Could not load logo for invoice PDF: {}", e.getMessage());
            return null;
        }
    }

    private static BaseFont getRegularBaseFont() throws DocumentException, IOException {
        if (cachedRegular == null) {
            cachedRegular = loadBaseFont(FONT_REGULAR_PATH);
        }
        return cachedRegular;
    }

    private static BaseFont getBoldBaseFont() throws DocumentException, IOException {
        if (cachedBold == null) {
            cachedBold = loadBaseFont(FONT_BOLD_PATH);
        }
        return cachedBold;
    }

    private static BaseFont loadBaseFont(String classpathLocation) throws DocumentException, IOException {
        try (InputStream in = new ClassPathResource(classpathLocation).getInputStream()) {
            byte[] bytes = in.readAllBytes();
            return BaseFont.createFont(classpathLocation, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, true, bytes, null);
        }
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    private static String safe(String s, String fallback) {
        return hasText(s) ? s.trim() : fallback;
    }
}
