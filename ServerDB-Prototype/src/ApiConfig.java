public class ApiConfig {

    public static String getModel() {
        String model = System.getenv("AI_MODEL");
        return model == null || model.isBlank() ? "gpt-4.1-mini" : model.strip();
    }

    public static String getApiKey() {

        String apiKey = System.getenv("AI_API_KEY");

        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException(
                "AI_API_KEY 환경변수가 설정되지 않았습니다."
            );
        }

        return apiKey.strip();
    }
}
