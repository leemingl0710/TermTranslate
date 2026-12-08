package Server.usage;

import com.termtranslator.core.TranslationPipeline;
import com.termtranslator.llm.LlmClient;

import java.util.ArrayList;
import java.util.List;

/**
 * 업로드 한 건(사용자 한 명, 문서 한 개)의 LLM 사용량 기록.
 * 실제 LLM HTTP 요청마다 api_logs 에 한 행: 요청 직전 STARTED → 끝나면 응답 모델 · 토큰 수 · 예상 비용 · 상태로 갱신.
 * 문서는 번역이 끝난 뒤에 저장되므로 document_id 는 저장 후 {@link #attachDocument} 로 채운다.
 *
 * <p>기록 실패(DB 오류 등)는 콘솔에 찍고 넘어간다. 분석은 절대 실패시키지 않는다.
 */
public final class UsageSession implements TranslationPipeline.CallListeners {

    private final ApiUsageLogger logger;
    private final ApiPrices prices;
    private final Integer userId;
    private final List<Long> logIds = new ArrayList<>();

    public UsageSession(ApiUsageLogger logger, ApiPrices prices, Integer userId) {
        this.logger = logger;
        this.prices = prices == null ? ApiPrices.NONE : prices;
        this.userId = userId;
    }

    @Override
    public LlmClient.CallListener forRequest(String requestType) {
        return requestedModel -> {
            Long logId = start(requestType, requestedModel);
            return (status, responseModel, usage) -> {
                if (logId != null) {
                    finish(logId, status, responseModel == null ? requestedModel : responseModel, usage);
                }
            };
        };
    }

    /** 이 분석에서 남긴 행들에 document_id 를 채운다. 저장하지 못한 분석은 부르지 않아 document_id 가 NULL 로 남는다. */
    public void attachDocument(int documentId) {
        List<Long> ids = logIds();
        if (ids.isEmpty()) {
            return;
        }
        try {
            logger.attachDocument(ids, documentId);
        } catch (Exception e) {
            System.out.println("[사용량] api_logs 에 문서 번호를 남기지 못했습니다 (분석 결과는 저장됨): " + e);
        }
    }

    /** 지금까지 넣은 api_logs 행 번호 */
    public synchronized List<Long> logIds() {
        return List.copyOf(logIds);
    }

    private Long start(String requestType, String requestedModel) {
        try {
            long id = logger.start(userId, requestType, requestedModel);
            synchronized (this) {
                logIds.add(id);
            }
            return id;
        } catch (Exception e) {
            System.out.println("[사용량] api_logs 기록 실패 (번역은 계속): " + e);
            return null;
        }
    }

    private void finish(long logId, String status, String model, LlmClient.Usage usage) {
        try {
            LlmClient.Usage u = usage == null ? LlmClient.Usage.UNKNOWN : usage;
            logger.finish(logId, status, model, u, prices.estimateUsd(u));
        } catch (Exception e) {
            System.out.println("[사용량] api_logs 갱신 실패 (번역은 계속): " + e);
        }
    }
}
