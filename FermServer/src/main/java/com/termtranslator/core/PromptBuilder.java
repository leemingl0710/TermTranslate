package com.termtranslator.core;

import com.termtranslator.core.Models.Page;
import com.termtranslator.core.Models.TermMatch;

import java.util.List;
import java.util.stream.Collectors;

/**
 * LLM 프롬프트 생성.
 * 지시문은 영어로 작성한다 (중간 크기 오픈 모델은 영어 지시를 더 안정적으로 따름).
 *
 * 번역(translation)과 요약·연결·개념 설명·체크리스트·퀴즈를 모두 explainLanguage (기본 English) 로 만든다
 * → "다국어 번역·설명 지원" 기능 (예: English, Japanese, Chinese (Simplified), Russian).
 * 영어가 아닐 때는 전공용어 뒤에 사전의 영어 표준 용어를 괄호로 붙이게 한다 (예: 応力 (stress)).
 * 그래서 사전에 영어 번역만 있어도 용어를 지키게 할 수 있고, 용어 일치율 검사(영어 용어가 있는지)도 그대로 쓴다.
 * 다음 묶음에 넘기는 bundleSummary 는 문맥 품질을 위해 항상 영어.
 */
public final class PromptBuilder {

    /** 영어로 번역할 때의 시스템 지시문 (다른 언어는 {@link #system(String)}) */
    public static final String SYSTEM = system(null);

    /** 시스템 지시문. language 가 비었거나 English 면 쉬운 영어, 아니면 그 언어로 쉽게 번역한다. */
    public static String system(String language) {
        String target = isEnglish(language) ? "English" : language.trim();
        String easy = isEnglish(language) ? "clear, easy English (CEFR B1-B2: short sentences, common words)"
                : "clear, easy " + target + " (short sentences, common words a university student knows)";
        return "You are a study assistant for international university students who study their major in Korea.\n"
                + "You translate Korean lecture materials into " + easy + ",\n"
                + "while keeping technical terms precise and consistent with the given glossary.\n"
                + "Never leave Korean text in the " + target + " translation.\n"
                + "Always reply with a single valid JSON object and nothing else (no markdown, no code fences).";
    }

    private static final int MAX_UNIT_TERMS = 30;
    /** 묶음 하나에서 받는 새 전공용어 후보 최대 개수 */
    public static final int MAX_NEW_TERMS = 8;

    private PromptBuilder() {}

    private static boolean isEnglish(String lang) {
        return lang == null || lang.isBlank() || lang.trim().equalsIgnoreCase("english");
    }

    private static String langNote(String lang) {
        return isEnglish(lang) ? "easy English" : "easy " + lang.trim();
    }

    /** 번역문 언어 이름 (지시문에 들어감) */
    private static String translationTarget(String lang) {
        return isEnglish(lang) ? "easy ENGLISH" : "easy " + lang.trim().toUpperCase(java.util.Locale.ROOT);
    }

    /** 묶음 요청: 쉬운 번역(고른 언어) + 3줄 요약 + 페이지 간 연관 + 개념 설명 + 묶음 요약 + 새 전공용어 후보 */
    public static String bundlePrompt(List<Page> pages, List<TermMatch> terms, String previousSummary, String explainLanguage) {
        String pageNumbers = pages.stream().map(p -> String.valueOf(p.number())).collect(Collectors.joining(", "));
        String lang = langNote(explainLanguage);
        StringBuilder sb = new StringBuilder();

        sb.append("## Task\nProcess the Korean lecture pages below.\n");
        sb.append("Explanation language: ").append(lang).append("\n\n");
        sb.append("For EACH page:\n");
        sb.append("1. \"translation\": Translate the whole page into ").append(translationTarget(explainLanguage))
          .append(". Keep every fact, formula, number, code and example. ")
          .append("Do not skip or shorten content.\n");
        if (!isEnglish(explainLanguage)) {
          sb.append("   After each technical term in the translation, put its standard English term in parentheses, ")
            .append("e.g. a term for 응력 is followed by (stress). Code stays as it is.\n");
        }
        sb.append("2. \"summary\": Exactly 3 short sentences in ").append(lang).append(" with the key points of the page.\n");
        sb.append("3. \"linksToPrevious\": 1-2 sentences in ").append(lang)
          .append(" on how this page uses or builds on concepts from earlier pages ")
          .append("(earlier pages in this set or the previous-section summary). Use \"\" if there is no clear link.\n\n");
        sb.append("For the whole set of pages:\n");
        sb.append("4. \"conceptExplanation\": Explain the main concepts and how they connect, in ").append(lang).append(" (4-8 sentences). ")
          .append("Do not just list definitions; explain why and how the ideas relate to each other.\n");
        sb.append("5. \"bundleSummary\": 3-5 ENGLISH sentences summarizing these pages. It will be used as context for the next pages.\n");
        sb.append("6. \"newTerms\": Up to ").append(MAX_NEW_TERMS)
          .append(" technical terms of this academic subject that appear in these pages ")
          .append("and are NOT in the required terminology list. Each is {\"ko\",\"en\",\"easyExplanation\"}:\n")
          .append("   - \"ko\": the Korean term copied EXACTLY as it is written in the pages (a noun or short noun phrase).\n")
          .append("   - \"en\": the standard English term used in textbooks of this subject.\n")
          .append("   - \"easyExplanation\": ONE short sentence in ").append(lang).append(" explaining the meaning.\n")
          .append(localTermRule(explainLanguage))
          .append("   Include only words a student must learn as subject vocabulary (e.g. 예외 처리, 직렬화, 응력).\n")
          .append("   Do NOT include: everyday words (파일, 방법, 예제, 실습, 내용, 프로그램), names of people, schools or products, ")
          .append("code identifiers (variable, method or class names), numbers, dates, or whole sentences. ")
          .append("Use [] if there is no such term.\n");
        if (!isEnglish(explainLanguage)) {
            sb.append("When you write in ").append(explainLanguage.trim())
              .append(", put the English glossary term in parentheses after each technical term.\n");
        }
        sb.append('\n');

        if (!terms.isEmpty()) {
            sb.append("## Required terminology\n");
            if (isEnglish(explainLanguage)) {
                sb.append("These Korean terms MUST be translated with exactly the given English term:\n");
            } else {
                // "한국어 -> 영어" 만 주면 모델이 "수직응력 (Normal stress)" 처럼 한국어를 그대로 베낀다
                String target = explainLanguage.trim();
                sb.append("Write each Korean term below as the standard ").append(target)
                  .append(" term, then the given English term in parentheses, e.g. \"<").append(target)
                  .append(" term> (English term)\". NEVER copy the Korean term itself into the output.\n");
            }
            for (TermMatch m : terms) {
                sb.append("- ").append(m.term().ko()).append(" -> ");
                if (!isEnglish(explainLanguage)) {
                    sb.append("<").append(explainLanguage.trim()).append(" term> (")
                      .append(m.term().primaryEnglish()).append(")");
                } else {
                    sb.append(m.term().primaryEnglish());
                }
                if (!m.term().description().isBlank()) sb.append("  (meaning: ").append(m.term().description()).append(")");
                sb.append('\n');
            }
            sb.append('\n');
        }

        if (previousSummary != null && !previousSummary.isBlank()) {
            sb.append("## Summary of the previous section\n").append(previousSummary.trim()).append("\n\n");
        }

        sb.append("## Pages\n");
        for (Page p : pages) {
            sb.append("=== PAGE ").append(p.number()).append(" ===\n").append(p.text().trim()).append("\n\n");
        }

        sb.append("## Output format\n");
        sb.append("{\"pages\":[{\"page\":1,\"translation\":\"...\",\"summary\":[\"...\",\"...\",\"...\"],\"linksToPrevious\":\"...\"}],");
        sb.append("\"conceptExplanation\":\"...\",\"bundleSummary\":\"...\",");
        sb.append("\"newTerms\":[{\"ko\":\"...\",\"en\":\"...\",\"easyExplanation\":\"...\"").append(localTermField(explainLanguage)).append("}]}\n");
        sb.append("Return one object in \"pages\" for every page number: ").append(pageNumbers).append(".\n");
        return sb.toString();
    }

    /** 단원 요청: 단원 핵심 요약 + 핵심 개념 + 용어 목록 + 시험 대비 체크리스트 + 자동 퀴즈 */
    public static String unitPrompt(List<String> bundleSummaries, List<TermMatch> terms, String explainLanguage, int quizCount) {
        String lang = langNote(explainLanguage);
        StringBuilder sb = new StringBuilder();
        sb.append("## Task\nBelow are summaries of consecutive sections of one lecture unit, in order.\n");
        sb.append("Explanation language: ").append(lang).append("\n");
        sb.append("1. \"unitSummary\": Summarize the whole unit in ").append(lang).append(" (5-8 sentences), showing how the sections connect.\n");
        sb.append("2. \"keyConcepts\": The 5-10 most important concepts of the unit, each as a short phrase in ").append(lang).append(".\n");
        sb.append("3. \"terms\": For every glossary term below, give {\"ko\",\"en\",\"easyExplanation\"}. ");
        sb.append("easyExplanation is ONE short sentence in ").append(lang).append(" explaining the meaning in the context of this unit. ");
        sb.append("Keep \"ko\" and \"en\" exactly as given.\n");
        sb.append(localTermRule(explainLanguage));
        sb.append("4. \"checklist\": 8-12 self-check items for exam review in ").append(lang);
        sb.append(isEnglish(explainLanguage)
                ? ", each starting with \"I can\" (e.g. \"I can explain the difference between stress and strain.\").\n"
                : ", each written as \"I can ...\" statement in that language.\n");
        if (quizCount > 0) {
            sb.append("5. \"quizzes\": ").append(quizCount).append(" multiple-choice review questions in ").append(lang)
              .append(". Each has \"question\", exactly 4 \"options\", \"answer\" (copy the correct option text exactly) ")
              .append("and a 1-2 sentence \"explanation\". Test understanding of concepts, not memorization of wording.\n");
        }
        sb.append('\n');

        sb.append("## Section summaries\n");
        for (int i = 0; i < bundleSummaries.size(); i++) {
            sb.append(i + 1).append(". ").append(bundleSummaries.get(i).trim()).append('\n');
        }
        sb.append('\n');

        if (!terms.isEmpty()) {
            sb.append("## Glossary terms\n");
            terms.stream().limit(MAX_UNIT_TERMS).forEach(m -> {
                sb.append("- ko: ").append(m.term().ko()).append(" | en: ").append(m.term().primaryEnglish());
                if (!m.term().description().isBlank()) sb.append(" | meaning: ").append(m.term().description());
                sb.append('\n');
            });
            sb.append('\n');
        }

        sb.append("## Output format\n");
        sb.append("{\"unitSummary\":\"...\",\"keyConcepts\":[\"...\"],");
        sb.append("\"terms\":[{\"ko\":\"...\",\"en\":\"...\",\"easyExplanation\":\"...\"").append(localTermField(explainLanguage))
          .append("}],\"checklist\":[\"I can ...\"]");
        if (quizCount > 0) {
            sb.append(",\"quizzes\":[{\"question\":\"...\",\"options\":[\"...\",\"...\",\"...\",\"...\"],\"answer\":\"...\",\"explanation\":\"...\"}]");
        }
        sb.append("}\n");
        return sb.toString();
    }

    /**
     * 번역문에 한국어가 남았을 때 다시 보내는 묶음 요청: 원래 요청 + 남은 한국어 예시와 고칠 점.
     * @param leftovers 번역문에 남아 있던 한국어 낱말 몇 개
     */
    public static String koreanLeftoverRetry(String bundlePrompt, String explainLanguage, List<String> leftovers) {
        String target = isEnglish(explainLanguage) ? "English" : explainLanguage.trim();
        return bundlePrompt + "\n## Correction\n"
                + "A previous answer left Korean words untranslated, for example: " + String.join(", ", leftovers) + ".\n"
                + "Write EVERY sentence and every technical term in " + target
                + " (\"translation\", \"summary\", \"linksToPrevious\", \"conceptExplanation\"). "
                + (isEnglish(explainLanguage) ? "" : "Keep the English term in parentheses after each technical term. ")
                + "Do not write any Korean, except Korean text inside quoted strings in program code.\n";
    }

    /** 영어가 아닌 언어면 용어마다 그 언어의 이름("term")도 받는다 (언어별 용어 사전에 쓴다). */
    private static String localTermRule(String explainLanguage) {
        if (isEnglish(explainLanguage)) {
            return "";
        }
        String target = explainLanguage.trim();
        return "   - \"term\": the standard " + target + " term used in textbooks of this subject, written in "
                + target + " (not Korean, not English).\n";
    }

    private static String localTermField(String explainLanguage) {
        return isEnglish(explainLanguage) ? "" : ",\"term\":\"...\"";
    }

    public static String jsonRetryMessage() {
        return "Your previous reply was not a valid JSON object in the required format. "
                + "Reply again with ONLY the JSON object, no other text.";
    }
}
