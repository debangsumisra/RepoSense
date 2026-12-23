package com.reposense.backend.assistant;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.web.client.RestClientAutoConfiguration;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AssistantProviderTest {

    private static boolean usesGemini(String provider, String geminiKey) {
        MockEnvironment env = new MockEnvironment();
        if (provider != null) {
            env.setProperty(AssistantProvider.PROPERTY, provider);
        }
        if (geminiKey != null) {
            env.setProperty(AssistantProvider.GEMINI_KEY_PROPERTY, geminiKey);
        }
        return AssistantProvider.usesGemini(env);
    }

    @Test
    void autoPicksGeminiOnlyWhenItsKeyIsSet() {
        assertThat(usesGemini(null, null)).isFalse();
        assertThat(usesGemini("auto", "")).isFalse();
        assertThat(usesGemini("auto", "  ")).isFalse();
        assertThat(usesGemini(null, "gk")).isTrue();
        assertThat(usesGemini(" AUTO ", "gk")).isTrue();
    }

    @Test
    void explicitProviderWins() {
        assertThat(usesGemini("gemini", null)).isTrue();
        assertThat(usesGemini("anthropic", "gk")).isFalse();
        assertThatThrownBy(() -> usesGemini("openai", null)).isInstanceOf(IllegalStateException.class);
    }

    /** Real bean wiring; Boot's converters turn "60s" into the Claude timeout Duration. */
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> context.getBeanFactory()
                    .setConversionService(ApplicationConversionService.getSharedInstance()))
            .withConfiguration(AutoConfigurations.of(RestClientAutoConfiguration.class))
            .withUserConfiguration(GeminiEmbeddingClient.class, GeminiAnswerGenerator.class,
                    VoyageEmbeddingClient.class, ClaudeAnswerGenerator.class);

    @Test
    void geminiKeyCreatesOnlyTheGeminiBeans() {
        runner.withPropertyValues("reposense.assistant.gemini.api-key=gk").run(context -> {
            assertThat(context).hasSingleBean(EmbeddingClient.class).hasSingleBean(AnswerGenerator.class);
            assertThat(context.getBean(EmbeddingClient.class)).isInstanceOf(GeminiEmbeddingClient.class);
            assertThat(context.getBean(AnswerGenerator.class)).isInstanceOf(GeminiAnswerGenerator.class);
            assertThat(context.getBean(EmbeddingClient.class).isConfigured()).isTrue();
        });
    }

    @Test
    void withoutGeminiKeyOnlyVoyageAndClaudeAreCreated() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(EmbeddingClient.class).hasSingleBean(AnswerGenerator.class);
            assertThat(context.getBean(EmbeddingClient.class)).isInstanceOf(VoyageEmbeddingClient.class);
            assertThat(context.getBean(AnswerGenerator.class)).isInstanceOf(ClaudeAnswerGenerator.class);
        });
    }
}
