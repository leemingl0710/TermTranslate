package ui.platform;

import ui.ApiClient;
import ui.ApiClient.ApiException;
import ui.ApiClient.TermEntry;

import java.util.List;

/** 용어 사전 화면이 쓰는 서버 기능. 테스트에서는 가짜로 바꿔 끼운다. */
interface TermApi {

    /** unverifiedOnly 면 자동으로 들어와 확인 전인 용어만. */
    List<TermEntry> search(String query, boolean unverifiedOnly) throws ApiException;

    TermEntry add(String korean, String english, String explanation) throws ApiException;

    TermEntry update(int termId, String korean, String english, String explanation) throws ApiException;

    /** 자동으로 들어간 용어를 그대로 승인한다. */
    TermEntry approve(int termId) throws ApiException;

    void delete(int termId) throws ApiException;

    /**
     * 로그인한 사용자가 관리자인지 (추가·수정·삭제·승인 가능). 화면을 맞추는 데만 쓰고,
     * 관리자가 아니면 서버도 403 으로 거절한다.
     */
    boolean isAdmin();

    /**
     * 일본어·중국어·러시아어 용어 (서버 PC 에 저장된 것, 읽기만). language: ja, zh, ru.
     * 언어별 용어를 모르는 구현(테스트용 가짜 등)은 빈 목록.
     */
    default List<TermEntry> searchLanguage(String language, String query) throws ApiException {
        return List.of();
    }

    /** 실제 서버(ApiClient)를 쓰는 구현. */
    static TermApi of(ApiClient api) {
        return new TermApi() {
            @Override
            public List<TermEntry> search(String query, boolean unverifiedOnly) throws ApiException {
                return api.searchTerms(query, unverifiedOnly);
            }

            @Override
            public List<TermEntry> searchLanguage(String language, String query) throws ApiException {
                return api.searchTerms(query, language);
            }

            @Override
            public TermEntry approve(int termId) throws ApiException {
                return api.approveTerm(termId);
            }

            @Override
            public TermEntry add(String korean, String english, String explanation) throws ApiException {
                return api.addTerm(korean, english, explanation);
            }

            @Override
            public TermEntry update(int termId, String korean, String english, String explanation)
                    throws ApiException {
                return api.updateTerm(termId, korean, english, explanation);
            }

            @Override
            public void delete(int termId) throws ApiException {
                api.deleteTerm(termId);
            }

            @Override
            public boolean isAdmin() {
                return api.isAdmin();
            }
        };
    }
}
