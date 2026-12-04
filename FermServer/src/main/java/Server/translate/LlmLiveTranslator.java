package Server.translate;

import Server.extract.Item;
import Server.live.LiveTranslator;
import Server.usage.UsageSession;
import com.termtranslator.core.Json;
import com.termtranslator.core.JsonText;
import com.termtranslator.core.Models.BundleOutput;
import com.termtranslator.core.Models.BundleResult;
import com.termtranslator.core.Models.PageResult;
import com.termtranslator.core.Models.PipelineResult;
import com.termtranslator.core.Models.Quiz;
import com.termtranslator.core.Models.TermEntry;
import com.termtranslator.core.Models.TermMatch;
import com.termtranslator.core.Models.UnitResult;
import com.termtranslator.core.PromptBuilder;
import com.termtranslator.core.RunStats;
import com.termtranslator.core.TermDictionary;
import com.termtranslator.core.TranslationPipeline;
import com.termtranslator.llm.LlmClient.Message;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 강의 하나의 실시간 번역과 마지막 요약. {@link LlmTranslator} 와 같은 LLM 설정·용어 사전을 쓴다.
 * 요약은 이미 만든 번역문을 넣어 LLM 을 한 번만 부른다 (다시 번역하지 않음).
 */
public final class LlmLiveTranslator implements LiveTranslator {

    static final String REQUEST_LIVE = "LIVE_TRANSLATE";
    private static final long TRANSLATE_TIMEOUT_MS = 30_000;
    private static final long SUMMARY_TIMEOUT_MS = 5 * 60_000;

    private static final String SYSTEM = """
            You translate a live Korean university lecture for international students.
            Write clear, easy English (short sentences, common words) and keep technical terms precise.
            The text comes from speech recognition: word spacing is wrong and some words are misheard.
            First correct the Korean (spacing, and words that are clearly misheard), then translate the corrected text.
            Do not add or drop information. Never leave Korean text in the translation.
            Always reply with a single valid JSON object and nothing else.""";

    private final LlmTranslator base;
    private final TermDictionary dictionary;
    private final UsageSession usage;

    public LlmLiveTranslator(LlmTranslator base, UsageSession usage) {
        this.base = base;
        this.dictionary = base.dictionary("[실시간 번역] ");
        this.usage = usage;
    }

    @Override
    public List<Sentence> translate(List<String> sentences, List<String> context)
            throws IOException, InterruptedException {
        StringBuilder sb = new StringBuilder();
        List<TermMatch> terms = matchSpoken(sentences);
        if (!terms.isEmpty()) {
            sb.append("Required terminology:\n");
            terms.forEach(m -> sb.append("- ").append(m.term().ko()).append(" -> ")
                    .append(m.term().primaryEnglish()).append('\n'));
        }
        if (!context.isEmpty()) {
            sb.append("\nEarlier sentences (context only, do not translate):\n")
                    .append(String.join("\n", context)).append('\n');
        }
        sb.append("\nTranslate these ").append(sentences.size()).append(" sentences:\n");
        for (int i = 0; i < sentences.size(); i++) {
            sb.append(i + 1).append(". ").append(sentences.get(i)).append('\n');
        }
        sb.append("\nOutput format: {\"sentences\":[{\"korean\":\"corrected Korean\",\"english\":\"...\"}]} with exactly ").append(sentences.size())
                .append(" items in the same order.");

        List<Sentence> result = Json.objList(ask(REQUEST_LIVE, SYSTEM, sb.toString(), TRANSLATE_TIMEOUT_MS),
                "sentences").stream().map(m -> new Sentence(Json.str(m, "korean"), Json.str(m, "english"))).toList();
        if (result.size() != sentences.size()
                || result.stream().anyMatch(s -> s.korean().isBlank() || s.english().isBlank())) {
            throw new IOException("번역 응답이 문장 " + sentences.size() + "개와 맞지 않습니다");
        }
        return result;
    }

    /** 인식된 글은 띄어쓰기가 틀려서 ("자료 구조 를") 붙여 쓴 글에서도 용어를 찾는다. */
    private List<TermMatch> matchSpoken(List<String> sentences) {
        String text = String.join("\n", sentences);
        return dictionary.match(text + "\n" + text.replace(" ", ""));
    }

    @Override
    public Translation summarize(List<Item> items, Map<Integer, String> translations) throws InterruptedException {
        List<TermMatch> terms = dictionary.match(items.stream().map(Item::content).collect(Collectors.joining("\n")));
        UnitResult unit = null;
        for (int attempt = 1; attempt <= 2 && unit == null; attempt++) {
            try {
                unit = toUnit(ask(TranslationPipeline.REQUEST_UNIT, PromptBuilder.SYSTEM,
                        PromptBuilder.unitPrompt(List.copyOf(translations.values()), terms,
                                base.options.explainLanguage(), base.options.quizCount()), SUMMARY_TIMEOUT_MS));
            } catch (IOException | RuntimeException e) {
                System.out.println("[실시간 번역] 요약 실패 (시도 " + attempt + "): " + e.getMessage());
            }
        }
        List<PageResult> pages = new ArrayList<>();
        translations.forEach((page, text) -> pages.add(new PageResult(page, text, List.of(), "")));
        BundleOutput bundle = new BundleOutput(List.copyOf(translations.keySet()), terms,
                new BundleResult(pages, "", ""), false);
        return LlmTranslator.toTranslation(new PipelineResult(base.model, base.options.explainLanguage(),
                List.of(bundle), unit, new RunStats()), terms);
    }

    @Override
    public void saved(int documentId) {
        if (usage != null) {
            usage.attachDocument(documentId);
        }
    }

    private Map<String, Object> ask(String requestType, String system, String prompt, long timeoutMs)
            throws IOException, InterruptedException {
        String content = base.client.chat(base.model, List.of(Message.system(system), Message.user(prompt)),
                base.options.temperature(), base.options.maxTokens(), System.currentTimeMillis() + timeoutMs,
                usage == null ? null : usage.forRequest(requestType)).content();
        return Json.parseObject(JsonText.extract(content));
    }

    private static UnitResult toUnit(Map<String, Object> m) throws IOException {
        String summary = Json.str(m, "unitSummary");
        if (summary.isBlank()) {
            throw new IOException("\"unitSummary\" 가 비어 있음");
        }
        List<TermEntry> terms = Json.objList(m, "terms").stream().map(t -> new TermEntry(
                Json.str(t, "ko"), Json.str(t, "en"), Json.str(t, "easyExplanation"))).toList();
        List<Quiz> quizzes = Json.objList(m, "quizzes").stream().map(q -> new Quiz(Json.str(q, "question"),
                Json.strList(q, "options"), Json.str(q, "answer"), Json.str(q, "explanation"))).toList();
        return new UnitResult(summary, Json.strList(m, "keyConcepts"), terms, Json.strList(m, "checklist"), quizzes);
    }
}
