package Server.service;

import Server.db.AnalysisResultDao.Term;
import Server.extract.Item;

import java.util.List;

/**
 * 결과 화면에 필요한 모든 값. 번역·요약 등은 아직 만들어지지 않았으면 null.
 *
 * @param items    추출된 원문 문단 (analysis_results.source_text)
 * @param terms    Translation 카드의 용어 목록 (analysis_terms). 영어가 아닌 번역이면 그 언어의 이름·설명으로 바꿔 보낸다
 * @param language 번역 언어 코드 (en, ja, zh, ru). 번역이 없으면 null
 */
public record ResultDetail(int resultId, int documentId, String fileName, String analyzedAt,
                           List<Item> items, String translatedText, String explanation,
                           String summary, String examQuestions, List<Term> terms, String language) {

    public ResultDetail(int resultId, int documentId, String fileName, String analyzedAt,
                        List<Item> items, String translatedText, String explanation,
                        String summary, String examQuestions, List<Term> terms) {
        this(resultId, documentId, fileName, analyzedAt, items, translatedText, explanation, summary, examQuestions,
                terms, null);
    }
}