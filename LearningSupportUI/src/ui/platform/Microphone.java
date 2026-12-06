package ui.platform;

import javax.sound.sampled.*;
import java.util.ArrayList;
import java.util.List;

/** 마이크 하나. 소리는 서버가 받는 형식(16kHz · 16bit · 모노)으로 읽는다. */
record Microphone(String name, Mixer.Info mixer) {

    static final AudioFormat FORMAT = new AudioFormat(16_000, 16, 1, true, false);
    private static final DataLine.Info LINE = new DataLine.Info(TargetDataLine.class, FORMAT);

    /** 기본 마이크 + 이 PC 에서 쓸 수 있는 마이크 */
    static List<Microphone> list() {
        List<Microphone> found = new ArrayList<>();
        found.add(new Microphone("System default", null));
        for (Mixer.Info info : AudioSystem.getMixerInfo()) {
            if (AudioSystem.getMixer(info).isLineSupported(LINE)) {
                found.add(new Microphone(info.getName(), info));
            }
        }
        return found;
    }

    /** 녹음을 시작한다. 쓸 수 없으면 LineUnavailableException 또는 IllegalArgumentException. */
    TargetDataLine open() throws LineUnavailableException {
        TargetDataLine line = AudioSystem.getTargetDataLine(FORMAT, mixer);
        line.open(FORMAT);
        line.start();
        return line;
    }

    @Override
    public String toString() {
        return name;
    }
}
