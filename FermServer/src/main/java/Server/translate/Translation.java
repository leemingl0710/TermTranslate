package Server.translate;

import Server.db.AnalysisResultDao.Term;

import java.util.List;

/**
 * 3단계(번역·요약·개념·시험 문제·용어) 결과. analysis_results 의 칸과 1:1 로 대응한다.
 * 만들지 못한 항목은 null 이고, 결과 화면에는 "Not available yet." 으로 보인다.
 *
 * @param translatedText Translation 카드 (translated_text): 페이지별 쉬운 번역
 * @param explanation    Key Concepts 카드 (explanation): 핵심 개념, 개념 설명, 페이지 사이의 연결
 * @param summary        Lecture Summary 카드 (summary): 단원 요약 + 페이지별 3줄 요약
 * @param examQuestions  Exam Preparation 카드 (exam_questions): 복습 퀴즈 + 시험 대비 체크리스트
 * @param terms          자료에 나온 사전 용어. terms 테이블(팀 공용, 영어)에 없으면 추가하고 analysis_terms 로 연결한다.
 *                       영어가 아닌 번역이면 설명은 비워 둔다 (영어 사전에 다른 언어 설명이 섞이지 않게).
 * @param language       번역 언어 코드 (en, ja, zh, ru). null 이면 영어
 * @param localTerms     영어가 아닌 번역일 때 그 언어의 용어 이름·설명 (이 PC 의 {@link TermLanguageStore} 에 저장)
 */
public record Translation(String translatedText, String explanation, String summary,
                          String examQuestions, List<Term> terms,
                          String language, List<TermLanguageStore.Entry> localTerms) {

    public Translation {
        terms = terms == null ? List.of() : List.copyOf(terms);
        localTerms = localTerms == null ? List.of() : List.copyOf(localTerms);
    }

    /** 영어 번역 (언어별 용어 없음). */
    public Translation(String translatedText, String explanation, String summary,
                       String examQuestions, List<Term> terms) {
        this(translatedText, explanation, summary, examQuestions, terms, null, List.of());
    }

    /** 번역을 하지 않았을 때 (설정 없음, LLM 서버 꺼짐 등). 지금까지처럼 모두 null 로 저장된다. */
    public static Translation empty() {
        return new Translation(null, null, null, null, List.of());
    }

    /** 영어가 아닌 언어로 번역했는가 */
    public boolean nonEnglish() {
        return language != null && !language.isBlank() && !language.strip().equalsIgnoreCase("en");
    }
}
