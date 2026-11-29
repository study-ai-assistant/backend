package ru.studyassistant.backend.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;

class GroundedTermsTests {
    @Test
    void rejectsInventedDefinitionAndAQuoteAboutAnotherSubject() {
        String source = "Ожидание квоты учитывается отдельно. Лимит — 40 запросов в минуту. "
                + "Клиент получает идентификатор задания и отдельно проверяет статус.";
        String answer = """
                [{"term":"Квота","quote":"Квота учитывает время ожидания."},
                 {"term":"Квота","quote":"Ожидание квоты учитывается отдельно."},
                 {"term":"Квота","quote":"Лимит — 40 запросов в минуту."},
                 {"term":"идентификатор задания","quote":"идентификатор задания и отдельно проверяет статус."}]
                """;
        assertThat(GroundedTerms.extract(source, answer, true)).isEqualTo("[]");
        assertThat(GroundedTerms.extract(source, answer, false)).contains("нет определений");
    }

    @Test
    void preservesExplicitDefinitionAndItsNumbersWithoutNewGeneration() {
        String source = "Квота — 40 запросов за минуту. Ожидание квоты учитывается отдельно.";
        String answer = """
                [{"term":"Квота","quote":"Квота — 40 запросов за минуту."}]
                """;
        assertThat(GroundedTerms.extract(source, answer, false)).isEqualTo("Квота — 40 запросов за минуту.");
    }

    @Test
    void rejectsChangedNumbersAndWordPrefix() {
        String source = "Квотами ограничивают число запросов. Лимит — 40 запросов.";
        String answer = """
                [{"term":"Квота","quote":"Квотами ограничивают число запросов."},
                 {"term":"Лимит","quote":"Лимит — 30 запросов."}]
                """;
        assertThat(GroundedTerms.extract(source, answer, true)).isEqualTo("[]");
    }

    @Test
    void toleratesWhitespaceAndCapitalizationButDoesNotAddFacts() {
        String source = "Словарь\nОчередь\u00a0хранит задания\nв порядке поступления.";
        String answer = """
                [{"term":"Очередь","quote":"Очередь хранит задания в порядке поступления."}]
                """;
        assertThat(GroundedTerms.extract(source, answer, false))
                .isEqualTo("Очередь — хранит задания в порядке поступления.");
    }

    @Test
    void deduplicatesValidatedChunksAndKeepsFirstDefinition() {
        String chunk = GroundedTerms.extract("Инвариант — сохраняемое условие.", """
                [{"term":"Инвариант","quote":"Инвариант — сохраняемое условие."}]
                """, true);
        assertThat(GroundedTerms.merge("Часть 1:\n" + chunk + "\n\nЧасть 2:\n" + chunk))
                .isEqualTo("Инвариант — сохраняемое условие.");
        assertThat(GroundedTerms.merge("Часть 1:\n[]\n\nЧасть 2:\n[]")).contains("нет определений");
    }

    @Test
    void malformedModelResponseFailsSafelyInsteadOfInventingDefinitions() {
        assertThatThrownBy(() -> GroundedTerms.extract("Текст", "не JSON", false))
                .isInstanceOf(LlmUnavailableException.class).hasMessageNotContaining("не JSON");
        assertThatThrownBy(() -> GroundedTerms.extract("Текст", "[{\"term\":10}]", false))
                .isInstanceOf(LlmUnavailableException.class);
    }
}
