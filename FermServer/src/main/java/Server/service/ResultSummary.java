package Server.service;

/**
 * 이력 화면 한 줄 (GET /results).
 *
 * @param itemCount  추출된 문단 수
 * @param translated 번역문이 있는지 (LLM 설정 없이 분석했으면 false)
 * @param termCount  결과에 연결된 사전 용어 수
 * @param language   번역 언어 코드 (en, ja, zh, ru). 번역문을 보고 고른다. 번역이 없으면 null
 */
public record ResultSummary(int resultId, int documentId, String fileName, String analyzedAt,
                            int itemCount, boolean translated, int termCount, String language) {

    public ResultSummary(int resultId, int documentId, String fileName, String analyzedAt,
                         int itemCount, boolean translated, int termCount) {
        this(resultId, documentId, fileName, analyzedAt, itemCount, translated, termCount, null);
    }
}