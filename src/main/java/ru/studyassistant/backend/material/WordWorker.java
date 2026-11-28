package ru.studyassistant.backend.material;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;

/** Изолированный разбор Word: без Spring, ключей, выполнения макросов и внешних запросов. */
public final class WordWorker {
    private static final long MAX_EXPANDED_BYTES = 32L * 1024 * 1024;
    private WordWorker() { }

    public static void main(String[] args) throws IOException {
        int status = 200;
        String text;
        try {
            text = parse(Path.of(args[0]), args[2]);
            if (text.codePointCount(0, text.length()) > Integer.parseInt(args[3])) {
                throw new Problem(413, "Текст Word превышает лимит символов этого маршрута.");
            }
            if (text.codePoints().noneMatch(c -> !Character.isWhitespace(c) && !Character.isSpaceChar(c))) {
                throw new Problem(422, "Документ Word не содержит извлекаемого текста. OCR не поддерживается.");
            }
        } catch (Problem problem) {
            status = problem.status;
            text = problem.getMessage();
        } catch (EncryptedDocumentException exception) {
            status = 422;
            text = "Документ Word защищён паролем. Снимите защиту и загрузите снова.";
        } catch (IOException | RuntimeException exception) {
            status = 422;
            text = "Документ Word повреждён, имеет неподдерживаемую версию или не может быть прочитан.";
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        try (var output = new DataOutputStream(Files.newOutputStream(Path.of(args[1])))) {
            output.writeInt(status);
            output.writeInt(bytes.length);
            output.write(bytes);
        }
    }

    private static String parse(Path path, String extension) throws IOException {
        byte[] signature;
        try (var input = Files.newInputStream(path)) { signature = input.readNBytes(8); }
        boolean ole = java.util.Arrays.equals(signature,
                new byte[] {(byte) 0xd0, (byte) 0xcf, 0x11, (byte) 0xe0, (byte) 0xa1, (byte) 0xb1, 0x1a, (byte) 0xe1});
        if (ole) {
            try (var filesystem = new POIFSFileSystem(path.toFile(), true)) {
                if (filesystem.getRoot().hasEntry("EncryptedPackage")) {
                    throw new EncryptedDocumentException("Encrypted package");
                }
                if (!extension.equals("doc") || !filesystem.getRoot().hasEntry("WordDocument")) {
                    throw wrongFormat();
                }
                try (var extractor = new WordExtractor(filesystem)) { return normalize(extractor.getText()); }
            }
        }
        if (!extension.equals("docx") || signature.length < 4 || signature[0] != 'P' || signature[1] != 'K') {
            throw wrongFormat();
        }
        checkArchive(path);
        ZipSecureFile.setMaxEntrySize(MAX_EXPANDED_BYTES);
        ZipSecureFile.setMaxTextSize(MAX_EXPANDED_BYTES);
        try (var input = Files.newInputStream(path); var document = new XWPFDocument(input)) {
            if (!document.getPackagePart().getContentType().equals(
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml")) {
                throw wrongFormat();
            }
            try (var extractor = new XWPFWordExtractor(document)) { return normalize(extractor.getText()); }
        }
    }

    private static void checkArchive(Path path) throws IOException {
        try (var zip = new ZipFile(path.toFile())) {
            if (zip.getEntry("word/document.xml") == null) { throw wrongFormat(); }
            long total = 0;
            int count = 0;
            var entries = zip.entries();
            byte[] buffer = new byte[8192];
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (++count > 1000) { throw archiveLimit(); }
                try (var input = zip.getInputStream(entry)) {
                    int length;
                    while ((length = input.read(buffer)) != -1) {
                        total += length;
                        if (total > MAX_EXPANDED_BYTES) { throw archiveLimit(); }
                    }
                }
            }
        }
    }

    private static String normalize(String value) {
        return value.replace('\u0007', '\t').replace('\u000b', '\n').replace('\u000c', '\n')
                .replace("\r\n", "\n").replace('\r', '\n').strip();
    }
    private static Problem wrongFormat() {
        return new Problem(415, "Содержимое файла не соответствует формату DOC или DOCX.");
    }
    private static Problem archiveLimit() {
        return new Problem(413, "DOCX превышает лимит распакованных данных (32 МиБ) или числа записей (1000).");
    }
    private static final class Problem extends IOException {
        private final int status;
        private Problem(int status, String message) { super(message); this.status = status; }
    }
}
