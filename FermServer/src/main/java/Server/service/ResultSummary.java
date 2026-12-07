package Server.service;

/** 이력 화면 한 줄 (GET /results). */
public record ResultSummary(
        int resultId,
        int documentId,
        String fileName,
        String analyzedAt,
        int itemCount,
        boolean translated,
        int termCount,
        String category) {

    // 기존 코드와의 호환성 유지
    public ResultSummary(int resultId, int documentId,
                         String fileName, String analyzedAt,
                         int itemCount, boolean translated,
                         int termCount) {

        this(resultId, documentId, fileName, analyzedAt,
             itemCount, translated, termCount, "Uncategorized");
    }
}
