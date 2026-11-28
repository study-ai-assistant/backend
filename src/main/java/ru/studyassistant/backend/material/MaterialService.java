package ru.studyassistant.backend.material;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import ru.studyassistant.backend.extraction.TextExtractor;
import ru.studyassistant.backend.llm.LlmClient;

@Service
public class MaterialService {
    private static final long MAX_FILE_SIZE_BYTES = 10 * 1024 * 1024; // 10 МБ
    private static final int MAX_TEXT_LENGTH = 10000;
    private static final Pattern NON_WHITESPACE = Pattern.compile("\\S");

    private static final List<String> ALLOWED_EXTENSIONS = List.of(".txt", ".pdf");

    private final TextExtractor textExtractor;
    private final LlmClient llmClient;

    public MaterialService(TextExtractor textExtractor, LlmClient llmClient) {
        this.textExtractor = textExtractor;
        this.llmClient = llmClient;
    }

    public ProcessingResult process(MultipartFile file, ProcessingMode mode) {
<<<<<<< HEAD
=======
        String text = extract(file, MAX_TEXT_LENGTH);
        return new ProcessingResult(mode, llmClient.generate(text, mode));
    }

    public String extract(MultipartFile file, int maxCharacters) {
        // 1. Проверка расширения файла
>>>>>>> origin/main
        String filename = file.getOriginalFilename();
        if (filename == null || !hasAllowedExtension(filename)) {
            throw new ResponseStatusException(
                    HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "Принят неподдерживаемый формат файла. Ожидаются TXT или PDF."
            );
        }

        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw new ResponseStatusException(
                    HttpStatus.PAYLOAD_TOO_LARGE,
                    "Размер файла превышает максимальный лимит в 10 МБ."
            );
        }

        String text;
<<<<<<< HEAD
        try (InputStream input = file.getInputStream()) {
            text = textExtractor.extract(input, filename);
        } catch (IOException e) {
            throw new ResponseStatusException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "Не удалось извлечь текст. Файл может быть поврежден или защищен паролем."
            );
=======
        try {
            byte[] bytes = file.getBytes();
            boolean pdfContent = new String(bytes, 0, Math.min(bytes.length, 5),
                    StandardCharsets.US_ASCII).equals("%PDF-");
            boolean pdfName = filename.toLowerCase(Locale.ROOT).endsWith(".pdf");
            if (pdfName != pdfContent || (!pdfName && hasBinaryContent(bytes))) {
                throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                        "Содержимое файла не соответствует формату TXT или PDF.");
            }
            if (pdfContent) {
                text = pdfTextExtractor.extract(bytes, maxCharacters);
            } else {
                try (var input = new ByteArrayInputStream(bytes)) {
                    text = textExtractor.extract(input, filename);
                }
                if (text != null && text.codePoints().anyMatch(c -> Character.isISOControl(c)
                        && c != '\n' && c != '\r' && c != '\t')) {
                    throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                            "Файл не содержит обычный текст TXT.");
                }
            }
        } catch (IOException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Не удалось прочитать файл.");
>>>>>>> origin/main
        }

        if (text == null || !NON_WHITESPACE.matcher(text).find()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Файл пуст или не содержит текста."
            );
        }

<<<<<<< HEAD
        if (text.codePointCount(0, text.length()) > MAX_TEXT_LENGTH) {
=======
        // 5. Проверка длины текста (Unicode символы)
        if (text.codePointCount(0, text.length()) > maxCharacters) {
>>>>>>> origin/main
            throw new ResponseStatusException(
                    HttpStatus.PAYLOAD_TOO_LARGE,
                    "Текст в файле превышает максимальную длину в " + maxCharacters + " символов."
            );
        }

<<<<<<< HEAD
        String result = llmClient.generate(text, mode);
        return new ProcessingResult(mode, result);
=======
        return text;
>>>>>>> origin/main
    }

    private boolean hasAllowedExtension(String filename) {
        String lowerFilename = filename.toLowerCase(Locale.ROOT);
        return ALLOWED_EXTENSIONS.stream().anyMatch(lowerFilename::endsWith);
    }
}
