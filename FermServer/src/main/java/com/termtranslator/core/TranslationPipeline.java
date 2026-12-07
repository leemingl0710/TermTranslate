package com.termtranslator.core;

import com.termtranslator.core.Models.*;
import com.termtranslator.llm.LlmClient;
import com.termtranslator.llm.LlmClient.ChatResult;
import com.termtranslator.llm.LlmClient.Message;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

/**
 * 단원 하나를 처리하는 파이프라인.
 *
 *   페이지들 → 묶음(bundleSize 페이지)으로 나눔
 *   묶음마다: 사전 매칭 → [앞 묶음 요약 + 용어 + 본문] 으로 LLM 요청 → 번역/요약/연관/개념설명/묶음요약
 *   마지막: 묶음 요약들 + 단원 전체 용어 → 단원 요약 / 용어 목록 / 체크리스트 / 퀴즈
 *
 * LLM 이 응답하지 않을 때 끝없이 기다리지 않도록 두 가지로 멈춘다 (멈추면 남은 묶음은 실패로 기록):
 *   - 묶음이 연속 maxConsecutiveFailures 번 실패하면 남은 묶음과 단원 요청을 건너뛴다 (LLM 이 죽은 것으로 봄)
 *   - 전체 번역이 totalTimeoutMin 분을 넘으면 남은 묶음과 단원 요청을 건너뛴다.
 *     진행 중인 요청도 남은 시간까지만 기다린다.
 */
public final class TranslationPipeline {

    /**
     * @param maxConsecutiveFailures 이만큼 연속으로 묶음이 실패하면 멈춤 (0 이하면 멈추지 않음)
     * @param totalTimeoutMin        전체 번역 시간 상한(분) (0 이하면 상한 없음)
     */
    public record Options(int bundleSize, double temperature, int maxTokens, String explainLanguage, int quizCount,
                          int maxConsecutiveFailures, int totalTimeoutMin) {

        public static final int DEFAULT_MAX_CONSECUTIVE_FAILURES = 2;
        public static final int DEFAULT_TOTAL_TIMEOUT_MIN = 20;

        /** 멈춤 기준은 기본값 (연속 2번 실패, 20분) */
        public Options(int bundleSize, double temperature, int maxTokens, String explainLanguage, int quizCount) {
            this(bundleSize, temperature, maxTokens, explainLanguage, quizCount,
                    DEFAULT_MAX_CONSECUTIVE_FAILURES, DEFAULT_TOTAL_TIMEOUT_MIN);
        }
    }

    /** 요청 종류 (사용량 기록에 남는 이름). JSON 형식 오류로 다시 요청하면 뒤에 RETRY_SUFFIX 가 붙는다 */
    public static final String REQUEST_BUNDLE = "TRANSLATE_BUNDLE";
    public static final String REQUEST_UNIT = "UNIT_SUMMARY";
    public static final String RETRY_SUFFIX = "_JSON_RETRY";
    /** 번역문에 한국어가 남아 다시 보낸 묶음 요청 (api_logs.request_type: TRANSLATE_BUNDLE_KOREAN_RETRY) */
    public static final String KOREAN_RETRY_SUFFIX = "_KOREAN_RETRY";

    /** 요청 종류마다 LLM HTTP 요청을 알려 줄 곳 (사용량 기록용). null 을 돌려주면 알리지 않는다 */
    @FunctionalInterface
    public interface CallListeners {
        LlmClient.CallListener forRequest(String requestType);
    }

    /** LLM 호출 한 번. 테스트에서는 가짜로 바꿔 끼운다. deadlineMillis 는 clock 과 같은 기준. */
    @FunctionalInterface
    interface Chat {
        ChatResult chat(String model, List<Message> messages, double temperature, int maxTokens, long deadlineMillis,
                        String requestType)
                throws java.io.IOException, InterruptedException;
    }

    private final Chat client;
    private final LongSupplier clock;
    private final TermDictionary dictionary;
    private final Options opt;
    private final Consumer<String> logger;

    public TranslationPipeline(LlmClient client, TermDictionary dictionary, Options options) {
        this(client, dictionary, options, System.out::println);
    }

    /** logger: 진행 상황 한 줄씩 받을 곳 (콘솔 대신 화면에 보여 줄 때 사용) */
    public TranslationPipeline(LlmClient client, TermDictionary dictionary, Options options, Consumer<String> logger) {
        this(client, dictionary, options, logger, null);
    }

    /** listeners: 요청 종류별 사용량 기록 (null 이면 기록하지 않음) */
    public TranslationPipeline(LlmClient client, TermDictionary dictionary, Options options, Consumer<String> logger,
                               CallListeners listeners) {
        this((model, messages, temperature, maxTokens, deadline, type) -> client.chat(model, messages, temperature,
                        maxTokens, deadline, listeners == null ? null : listeners.forRequest(type)),
                System::currentTimeMillis, dictionary, options, logger);
    }

    /** 테스트용: 가짜 LLM 과 시계(밀리초)를 넣는다. */
    TranslationPipeline(Chat client, LongSupplier clock, TermDictionary dictionary, Options options,
                        Consumer<String> logger) {
        this.client = client;
        this.clock = clock;
        this.dictionary = dictionary;
        this.opt = options;
        this.logger = logger;
    }

    public PipelineResult run(String model, List<Page> pages) throws InterruptedException {
        RunStats stats = new RunStats();
        List<BundleOutput> bundles = new ArrayList<>();
        String previousSummary = "";
        long deadline = opt.totalTimeoutMin() > 0
                ? clock.getAsLong() + opt.totalTimeoutMin() * 60_000L : Long.MAX_VALUE;
        int totalBundles = (pages.size() + opt.bundleSize() - 1) / opt.bundleSize();
        int consecutiveFailures = 0;
        boolean stopped = false;

        for (int i = 0, b = 0; i < pages.size(); i += opt.bundleSize(), b++) {
            List<Page> bundle = pages.subList(i, Math.min(i + opt.bundleSize(), pages.size()));
            List<Integer> numbers = bundle.stream().map(Page::number).toList();
            String text = bundle.stream().map(Page::text).collect(Collectors.joining("\n"));
            List<TermMatch> matched = dictionary.match(text);

            if (!stopped && clock.getAsLong() >= deadline) {
                stopped = true;
                log(model, "번역 시간 상한(" + opt.totalTimeoutMin() + "분) 초과 → 남은 묶음 "
                        + (totalBundles - b) + "개 건너뜀");
            }
            if (stopped) {
                bundles.add(new BundleOutput(numbers, matched, null, true));
                continue;
            }

            log(model, "묶음 페이지 " + numbers + " 처리 중 (사전 용어 " + matched.size() + "개)");
            String prompt = PromptBuilder.bundlePrompt(bundle, matched, previousSummary, opt.explainLanguage());
            BundleResult result = requestJson(model, REQUEST_BUNDLE, prompt, BundleResult::fromJson, stats, deadline);
            result = fixKoreanLeftovers(model, prompt, result, stats, deadline);

            if (result == null) {
                log(model, "  → 응답 실패, 이 묶음은 건너뜀");
                bundles.add(new BundleOutput(numbers, matched, null, true));
                consecutiveFailures++;
                if (opt.maxConsecutiveFailures() > 0 && consecutiveFailures >= opt.maxConsecutiveFailures()) {
                    // LLM 이 응답하지 않는 것으로 보고 남은 묶음과 단원 요청을 하지 않음
                    stopped = true;
                    log(model, "연속 " + consecutiveFailures + "번 실패 → 남은 묶음 " + (totalBundles - b - 1) + "개 건너뜀");
                }
            } else {
                consecutiveFailures = 0;
                bundles.add(new BundleOutput(numbers, matched, result, false));
                if (!result.bundleSummary().isBlank()) previousSummary = result.bundleSummary();
            }
        }

        List<String> summaries = bundles.stream()
                .filter(b -> b.result() != null && !b.result().bundleSummary().isBlank())
                .map(b -> b.result().bundleSummary())
                .toList();
        String allText = pages.stream().map(Page::text).collect(Collectors.joining("\n"));
        List<TermMatch> unitTerms = dictionary.match(allText);

        UnitResult unit = null;
        if (!summaries.isEmpty() && !stopped && clock.getAsLong() < deadline) {
            log(model, "단원 요약 · 용어 목록 · 체크리스트 · 퀴즈 생성 중");
            String prompt = PromptBuilder.unitPrompt(summaries, unitTerms, opt.explainLanguage(), opt.quizCount());
            unit = requestJson(model, REQUEST_UNIT, prompt, UnitResult::fromJson, stats, deadline);
        } else if (!summaries.isEmpty()) {
            log(model, "번역을 중단해 단원 요약 · 체크리스트 · 퀴즈는 만들지 않음");
        }
        return new PipelineResult(model, opt.explainLanguage(), bundles, unit, stats);
    }

    /** 번역문에 남은 한글이 이 글자 수 이상이면 한 번 다시 요청한다 (낱말 한두 개는 그냥 둔다). */
    static final int MAX_KOREAN_LEFTOVER = 8;
    private static final java.util.regex.Pattern HANGUL_WORD = java.util.regex.Pattern.compile("[가-힣]+");
    /** 코드 속 문자열("안녕") 은 번역하지 않으므로 세지 않는다. */
    private static final java.util.regex.Pattern QUOTED = java.util.regex.Pattern.compile("\"[^\"\\n]*\"");

    /** 번역문(페이지 translation)에 남은 한국어 낱말들. 따옴표 속 문자열은 뺀다. */
    static List<String> koreanLeftovers(BundleResult r) {
        List<String> words = new ArrayList<>();
        if (r == null) return words;
        for (var page : r.pages()) {
            if (page.translation() == null) continue;
            var m = HANGUL_WORD.matcher(QUOTED.matcher(page.translation()).replaceAll(""));
            while (m.find()) words.add(m.group());
        }
        return words;
    }

    static int hangulCount(List<String> words) {
        return words.stream().mapToInt(String::length).sum();
    }

    /**
     * 번역문에 한국어가 많이 남았으면 (모델이 용어를 한국어 그대로 베끼는 경우) 남은 낱말을 알려 주고 한 번 다시 요청한다.
     * 다시 받은 것이 한국어가 더 적을 때만 바꾼다.
     */
    private BundleResult fixKoreanLeftovers(String model, String prompt, BundleResult result, RunStats stats,
                                            long deadline) throws InterruptedException {
        List<String> leftovers = koreanLeftovers(result);
        int before = hangulCount(leftovers);
        if (before < MAX_KOREAN_LEFTOVER || clock.getAsLong() >= deadline) {
            return result;
        }
        List<String> examples = leftovers.stream().distinct().limit(8).toList();
        log(model, "  → 번역문에 한국어가 " + before + "자 남음 " + examples + " → 다시 요청");
        BundleResult retry = requestJson(model, REQUEST_BUNDLE + KOREAN_RETRY_SUFFIX,
                PromptBuilder.koreanLeftoverRetry(prompt, opt.explainLanguage(), examples),
                BundleResult::fromJson, stats, deadline);
        int after = hangulCount(koreanLeftovers(retry));
        if (retry != null && after < before) {
            log(model, "  → 다시 받은 번역의 한국어 " + after + "자, 이것을 씀");
            return retry;
        }
        log(model, "  → 다시 받아도 나아지지 않아 처음 번역을 씀");
        return result;
    }

    /** JSON 응답 요청. 형식이 깨지면 한 번 다시 요청한다. 끝내 실패하면 null. */
    private <T> T requestJson(String model, String requestType, String userPrompt, Function<Map<String, Object>, T> mapper, RunStats stats,
                              long deadline) throws InterruptedException {
        List<Message> messages = new ArrayList<>();
        messages.add(Message.system(PromptBuilder.system(opt.explainLanguage())));
        messages.add(Message.user(userPrompt));
        stats.jsonRequests++;

        for (int attempt = 1; attempt <= 2; attempt++) {
            if (attempt > 1 && clock.getAsLong() >= deadline) {
                log(model, "  → 번역 시간 상한이 지나 JSON 재요청은 하지 않음");
                break;
            }
            ChatResult res;
            try {
                res = client.chat(model, messages, opt.temperature(), opt.maxTokens(), deadline,
                        attempt == 1 ? requestType : requestType + RETRY_SUFFIX);
            } catch (java.io.IOException e) {
                log(model, "  → API 호출 실패: " + e.getMessage());
                stats.jsonFailed++;
                return null;
            }
            stats.calls++;
            stats.totalLatencyMs += res.latencyMs();
            stats.promptTokens += res.promptTokens();
            stats.completionTokens += res.completionTokens();

            try {
                T parsed = mapper.apply(Json.parseObject(JsonText.extract(res.content())));
                if (attempt == 1) stats.jsonFirstTryOk++;
                return parsed;
            } catch (RuntimeException e) {
                log(model, "  → JSON 형식 오류 (시도 " + attempt + "): " + e.getMessage());
                messages.add(Message.assistant(res.content()));
                messages.add(Message.user(PromptBuilder.jsonRetryMessage()));
            }
        }
        stats.jsonFailed++;
        return null;
    }

    private void log(String model, String msg) {
        logger.accept("[" + model + "] " + msg);
    }
}
