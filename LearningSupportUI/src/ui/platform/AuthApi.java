package ui.platform;

import ui.ApiClient;
import ui.ApiClient.ApiException;

/** 로그인 화면이 쓰는 서버 기능. 성공하면 서버에 저장된 아이디를 돌려준다. 테스트에서는 가짜로 바꿔 끼운다. */
interface AuthApi {

    String login(String username, String password) throws ApiException;

    String signup(String username, String password) throws ApiException;

    /** 실제 서버(ApiClient)를 쓰는 구현. 토큰은 ApiClient 가 기억한다. */
    static AuthApi of(ApiClient api) {
        return new AuthApi() {
            @Override
            public String login(String username, String password) throws ApiException {
                return api.login(username, password).username();
            }

            @Override
            public String signup(String username, String password) throws ApiException {
                return api.signup(username, password).username();
            }
        };
    }
}
