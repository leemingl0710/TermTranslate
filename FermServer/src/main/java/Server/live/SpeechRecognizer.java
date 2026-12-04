package Server.live;

import java.io.IOException;

/** 음성 → 한국어 글자. 실제 구현은 {@link SherpaRecognizer}, 테스트에서는 가짜로 바꿔 끼운다. */
@FunctionalInterface
public interface SpeechRecognizer {

    /** 인식 준비가 끝날 때까지 기다린다. 준비하지 못하면 사용자에게 보여 줄 문장으로 LiveException. */
    Stream open(Listener listener) throws LiveException;

    /** 인식 결과를 받는 곳. 인식기의 스레드에서 불린다. */
    interface Listener {
        /** 아직 말하는 중인 문장 (지금까지 들은 전체 글자) */
        void partial(String text);

        /** 끝난 문장 */
        void sentence(String text);
    }

    /** 녹음 하나. 소리는 16kHz · 16bit · 모노 PCM (little endian). */
    interface Stream {
        void write(byte[] pcm) throws IOException;

        /** 남은 소리까지 인식하고 끝낸다. 끝날 때까지 기다린다. */
        void finish();
    }
}
