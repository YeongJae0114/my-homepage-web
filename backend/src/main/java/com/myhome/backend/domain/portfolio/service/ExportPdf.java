package com.myhome.backend.domain.portfolio.service;

import com.lowagie.text.Document;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Writes data tables to a PDF that is meant to be read back by a program. Every record is one unbroken piece of text:
 * with separately placed table cells, PDF readers guess the layout and mix up rows. Nothing wraps or is cut; each
 * section gets pages as wide as its longest line.
 */
public final class ExportPdf {

	private static final float FONT_SIZE = 8;
	private static final float LINE_HEIGHT = 13;
	private static final float MARGIN = 30;
	private static final float MIN_PAGE_WIDTH = 842;
	private static final float PAGE_HEIGHT = 595;
	/** The PDF format allows no page wider than this. */
	private static final float MAX_PAGE_WIDTH = 14400;

	private ExportPdf() {
	}

	public record Section(String title, List<String> notes, List<String> columns, List<List<String>> rows) {
	}

	public record Export(String title, List<String> guide, List<Section> sections) {
	}

	public static byte[] write(Export export) {
		BaseFont font = loadFont();
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		Document document = new Document();
		PdfWriter writer = PdfWriter.getInstance(document, out);
		document.addTitle(export.title());

		List<String> guide = new ArrayList<>(List.of(export.title(), ""));
		guide.addAll(export.guide());
		writePages(document, writer, font, guide.stream().map(line -> clean(line, font)).toList(), null, List.of());
		for (Section section : export.sections()) {
			List<String> intro = new ArrayList<>(List.of(clean(section.title(), font)));
			section.notes().forEach(note -> intro.add(clean(note, font)));
			if (section.rows().isEmpty()) {
				intro.add("기록 없음");
			}
			int columns = section.columns().size();
			List<String> lines = section.rows().stream().map(row -> line(row, columns, font)).toList();
			writePages(document, writer, font, intro, line(section.columns(), columns, font), lines);
		}
		document.close();
		return out.toByteArray();
	}

	/** A4 pages for reading. "# " starts a new page with a title and "## " is a heading; long lines wrap. */
	public static byte[] writeDocument(String title, List<String> lines) {
		BaseFont font = loadFont();
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		Document document = new Document(PageSize.A4, 50, 50, 50, 50);
		PdfWriter.getInstance(document, out);
		document.addTitle(title);
		document.open();
		boolean first = true;
		for (String line : lines) {
			boolean pageTitle = line.startsWith("# ");
			boolean heading = line.startsWith("## ");
			if (pageTitle && !first) {
				document.newPage();
			}
			first = false;
			float size = pageTitle ? 17 : heading ? 13 : 10.5f;
			Paragraph paragraph = new Paragraph(size * 1.6f, clean(line.replaceFirst("^##? ", ""), font), new Font(font, size));
			paragraph.setSpacingBefore(heading ? 12 : 0);
			document.add(paragraph);
		}
		document.close();
		return out.toByteArray();
	}

	/** The header line is repeated on every page. */
	private static void writePages(
			Document document, PdfWriter writer, BaseFont font, List<String> intro, String header, List<String> lines) {
		float widest = header == null ? 0 : width(header, font);
		for (String line : intro) {
			widest = Math.max(widest, width(line, font));
		}
		for (String line : lines) {
			widest = Math.max(widest, width(line, font));
		}
		float pageWidth = Math.max(MIN_PAGE_WIDTH, widest + 2 * MARGIN);
		if (pageWidth > MAX_PAGE_WIDTH) {
			throw new IllegalStateException("한 줄이 너무 길어 PDF에 담을 수 없습니다: " + intro.get(0));
		}
		document.setPageSize(new Rectangle(pageWidth, PAGE_HEIGHT));

		int perPage = (int) ((PAGE_HEIGHT - 2 * MARGIN) / LINE_HEIGHT);
		int next = 0;
		boolean first = true;
		while (first || next < lines.size()) {
			List<String> page = new ArrayList<>(first ? intro : List.of());
			if (header != null) {
				page.add(header);
			}
			int count = Math.min(lines.size() - next, perPage - page.size());
			page.addAll(lines.subList(next, next + count));
			next += count;
			first = false;
			if (document.isOpen()) {
				document.newPage();
			} else {
				document.open();
			}
			drawPage(writer.getDirectContent(), font, page);
		}
	}

	private static void drawPage(PdfContentByte canvas, BaseFont font, List<String> lines) {
		canvas.beginText();
		canvas.setFontAndSize(font, FONT_SIZE);
		canvas.setLeading(LINE_HEIGHT);
		canvas.setTextMatrix(MARGIN, PAGE_HEIGHT - MARGIN);
		for (String line : lines) {
			canvas.showText(line);
			canvas.newlineText();
		}
		canvas.endText();
	}

	/** Closed on both ends so records stay apart even when a reader joins lines. Not padded into columns: readers take a wide gap for a new text column and split the record. */
	private static String line(List<String> cells, int columns, BaseFont font) {
		if (cells.size() != columns) {
			throw new IllegalStateException("열 개수가 맞지 않습니다: " + cells);
		}
		return cells.stream().map(cell -> cell(cell, font)).collect(Collectors.joining(" | ", "| ", " |"));
	}

	private static float width(String text, BaseFont font) {
		return font.getWidthPoint(text, FONT_SIZE);
	}

	/** A separator typed inside a value would look like one more cell. */
	private static String cell(String text, BaseFont font) {
		return clean(text, font).replace('|', '/');
	}

	/** The PDF library silently drops characters the font lacks (emoji in a memo); write their code instead. */
	private static String clean(String text, BaseFont font) {
		StringBuilder result = new StringBuilder(text.length());
		Normalizer.normalize(text, Normalizer.Form.NFC).codePoints().forEach(code -> {
			if (Character.isWhitespace(code)) {
				result.append(' ');
			} else if (code <= 0xFFFF && font.charExists(code)) {
				result.appendCodePoint(code);
			} else {
				result.append("[U+%04X]".formatted(code));
			}
		});
		return result.toString();
	}

	private static BaseFont loadFont() {
		try (InputStream font = ExportPdf.class.getResourceAsStream("/fonts/NanumGothic-Regular.ttf")) {
			return BaseFont.createFont("NanumGothic-Regular.ttf", BaseFont.IDENTITY_H, BaseFont.EMBEDDED, false,
					font.readAllBytes(), null);
		} catch (IOException exception) {
			throw new UncheckedIOException(exception);
		}
	}
}
