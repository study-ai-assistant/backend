package ru.studyassistant.backend;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.poifs.crypt.EncryptionInfo;
import org.apache.poi.poifs.crypt.EncryptionMode;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import ru.studyassistant.backend.llm.LlmClient;
import ru.studyassistant.backend.material.ProcessingMode;
import ru.studyassistant.backend.material.WordProperties;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;

/** Реальные DOC/DOCX и дочерние JVM; вместо Groq используется заглушка. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.config.import=")
class WordProcessingTests {
    private static final String TEXT = "Алгоритм проверяет входные данные. Ёж изучает математику.";
    @Value("${local.server.port}")
    private int port;
    @MockitoBean
    private LlmClient llm;
    @Autowired
    private WordProperties properties;
    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();

    static Stream<Arguments> formatsAndModes() {
        return Stream.of("doc", "docx").flatMap(format ->
                Stream.of(ProcessingMode.values()).map(mode -> Arguments.of(format, mode)));
    }

    @ParameterizedTest
    @MethodSource("formatsAndModes")
    void processesRussianWordInEveryMode(String format, ProcessingMode mode) throws Exception {
        when(llm.generate(TEXT, mode)).thenReturn("Ответ " + mode);
        var response = upload("lecture." + format.toUpperCase(java.util.Locale.ROOT),
                document(format, TEXT), mode, false);
        assertThat(response.statusCode()).isEqualTo(200);
        var result = json.readTree(response.body());
        assertThat(result.path("mode").asText()).isEqualTo(mode.name());
        assertThat(result.path("result").asText()).isEqualTo("Ответ " + mode);
    }

    @ParameterizedTest
    @MethodSource("formatsAndModes")
    void processesLongWordThroughJobs(String format, ProcessingMode mode) throws Exception {
        when(llm.generateChunk(anyString(), eq(mode))).thenReturn("Часть");
        when(llm.mergeResults(anyString(), eq(mode))).thenReturn("Итог " + mode);
        var response = upload("lecture." + format, document(format, "Algorithms preserve data. ".repeat(500)),
                mode, true);
        assertThat(response.statusCode()).isEqualTo(202);
        String location = response.headers().firstValue("Location").orElseThrow();
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (true) {
            var state = json.readTree(http.send(HttpRequest.newBuilder(uri(location)).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).body());
            if (state.path("status").asText().equals("SUCCEEDED")) {
                assertThat(state.path("result").asText()).isEqualTo("Итог " + mode);
                assertThat(state.path("completedParts").asInt()).isEqualTo(state.path("totalParts").asInt());
                assertThat(state.path("totalParts").asInt()).isGreaterThan(1);
                break;
            }
            assertThat(state.path("status").asText()).isNotEqualTo("FAILED");
            assertThat(System.nanoTime()).isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    @Test
    void preservesParagraphAndTableOrder() throws Exception {
        byte[] bytes;
        try (var doc = new XWPFDocument(); var output = new ByteArrayOutputStream()) {
            doc.createParagraph().createRun().setText("Начало");
            var row = doc.createTable(1, 2).getRow(0);
            row.getCell(0).setText("Термин"); row.getCell(1).setText("Определение");
            doc.createParagraph().createRun().setText("Конец");
            doc.write(output); bytes = output.toByteArray();
        }
        when(llm.generate(anyString(), eq(ProcessingMode.SHORT_SUMMARY))).thenReturn("Ответ");
        assertThat(upload("table.docx", bytes, ProcessingMode.SHORT_SUMMARY, false).statusCode()).isEqualTo(200);
        var capture = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(llm).generate(capture.capture(), eq(ProcessingMode.SHORT_SUMMARY));
        assertThat(capture.getValue()).containsSubsequence("Начало", "Термин", "Определение", "Конец");
    }

    @Test
    void rejectsWrongFormatsAndCorruptDocumentsBeforeLlm() throws Exception {
        for (boolean background : new boolean[] {false, true}) {
            problem(upload("fake.docx", new byte[] {65}, ProcessingMode.SHORT_SUMMARY, background), 415);
            problem(upload("renamed.doc", document("docx", TEXT), ProcessingMode.SHORT_SUMMARY, background), 415);
            problem(upload("renamed.docx", document("doc", TEXT), ProcessingMode.SHORT_SUMMARY, background), 415);
            problem(upload("bad.docx", archive("word/document.xml", "broken".getBytes(StandardCharsets.UTF_8)),
                    ProcessingMode.SHORT_SUMMARY, background), 422);
            problem(upload("archive.docx", archive("notes.txt", new byte[] {65}),
                    ProcessingMode.SHORT_SUMMARY, background), 415);
        }
        verifyNoInteractions(llm);
    }

    @Test
    void rejectsEmptyEncryptedAndOversizedWord() throws Exception {
        for (boolean background : new boolean[] {false, true}) {
            problem(upload("empty.docx", document("docx", ""), ProcessingMode.SHORT_SUMMARY, background), 422);
            problem(upload("locked.docx", encrypted(), ProcessingMode.SHORT_SUMMARY, background), 422);
            problem(upload("long.docx", document("docx", "a".repeat(background ? 24001 : 10001)),
                    ProcessingMode.SHORT_SUMMARY, background), 413);
        }
        verifyNoInteractions(llm);
    }

    @Test
    void rejectsExpandedArchiveLimit() throws Exception {
        byte[] bytes;
        try (var output = new ByteArrayOutputStream(); var zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            for (int i = 0; i < 33 * 128; i++) { zip.write(new byte[8192]); }
            zip.closeEntry(); zip.finish(); bytes = output.toByteArray();
        }
        problem(upload("bomb.docx", bytes, ProcessingMode.SHORT_SUMMARY, false), 413);
        verifyNoInteractions(llm);
    }

    @Test
    void rejectsExternalXmlEntitiesBeforeLlm() throws Exception {
        byte[] bytes;
        try (var source = new java.util.zip.ZipInputStream(
                new java.io.ByteArrayInputStream(document("docx", TEXT)));
             var output = new ByteArrayOutputStream(); var zip = new ZipOutputStream(output)) {
            java.util.zip.ZipEntry entry;
            while ((entry = source.getNextEntry()) != null) {
                byte[] content = source.readAllBytes();
                if (entry.getName().equals("word/document.xml")) {
                    String xml = new String(content, StandardCharsets.UTF_8)
                            .replace("<w:document", "<!DOCTYPE w:document [<!ENTITY xxe SYSTEM "
                                    + "'file:///nonexistent-word-test-secret'>]><w:document")
                            .replace(TEXT, "&xxe;");
                    content = xml.getBytes(StandardCharsets.UTF_8);
                }
                zip.putNextEntry(new ZipEntry(entry.getName())); zip.write(content); zip.closeEntry();
            }
            zip.finish(); bytes = output.toByteArray();
        }
        problem(upload("external.docx", bytes, ProcessingMode.SHORT_SUMMARY, false), 422);
        verifyNoInteractions(llm);
    }

    @Test
    void timesOutWorkerAndRecovers() throws Exception {
        var timeout = properties.getTimeout();
        try {
            properties.setTimeout(Duration.ofMillis(1));
            problem(upload("notes.docx", document("docx", TEXT), ProcessingMode.SHORT_SUMMARY, false), 504);
        } finally { properties.setTimeout(timeout); }
        when(llm.generate(TEXT, ProcessingMode.SHORT_SUMMARY)).thenReturn("Ответ");
        assertThat(upload("notes.docx", document("docx", TEXT), ProcessingMode.SHORT_SUMMARY, false)
                .statusCode()).isEqualTo(200);
    }

    private byte[] document(String format, String text) throws Exception {
        try (var output = new ByteArrayOutputStream()) {
            if (format.equals("docx")) {
                try (var doc = new XWPFDocument()) {
                    doc.createParagraph().createRun().setText(text); doc.write(output);
                }
            } else {
                try (var input = getClass().getResourceAsStream("/word/empty.doc");
                     var doc = new HWPFDocument(input)) {
                    doc.getRange().insertBefore(text); doc.write(output);
                }
            }
            return output.toByteArray();
        }
    }

    private byte[] encrypted() throws Exception {
        try (var filesystem = new POIFSFileSystem(); var output = new ByteArrayOutputStream()) {
            var encryptor = new EncryptionInfo(EncryptionMode.agile).getEncryptor();
            encryptor.confirmPassword("fixture-only");
            try (var data = encryptor.getDataStream(filesystem)) { data.write(document("docx", TEXT)); }
            filesystem.writeFilesystem(output); return output.toByteArray();
        }
    }

    private byte[] archive(String name, byte[] bytes) throws Exception {
        try (var output = new ByteArrayOutputStream(); var zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry(name)); zip.write(bytes); zip.closeEntry(); zip.finish();
            return output.toByteArray();
        }
    }

    private void problem(HttpResponse<String> response, int status) throws Exception {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow())
                .startsWith("application/problem+json");
        var body = json.readTree(response.body());
        assertThat(body.path("status").asInt()).isEqualTo(status);
        assertThat(body.path("detail").asText()).isNotBlank();
    }

    private URI uri(String path) { return URI.create("http://localhost:" + port + path); }
    private HttpResponse<String> upload(String filename, byte[] bytes, ProcessingMode mode, boolean background)
            throws Exception {
        var output = new ByteArrayOutputStream();
        output.write(("--word-boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                + filename + "\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        output.write(bytes);
        output.write(("\r\n--word-boundary\r\nContent-Disposition: form-data; name=\"mode\"\r\n\r\n"
                + mode + "\r\n--word-boundary--\r\n").getBytes(StandardCharsets.UTF_8));
        return http.send(HttpRequest.newBuilder(uri(background ? "/api/v1/jobs/materials"
                : "/api/v1/materials/process")).timeout(Duration.ofSeconds(30))
                .header("Content-Type", "multipart/form-data; boundary=word-boundary")
                .POST(HttpRequest.BodyPublishers.ofByteArray(output.toByteArray())).build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
