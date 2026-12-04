package ui.platform;

import ui.ApiClient.AnalysisResult;
import ui.ApiClient.ApiException;
import ui.ApiClient.LiveLine;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 실시간 강의 화면: 마이크로 들은 문장마다 번역(크게)과 원문(작게)을 위아래로 보여 준다.
 * 녹음과 서버 통신은 {@link LiveRecorder} 가 맡는다.
 */
class LiveLecturePage extends JPanel {

    /** BUSY: 시작·일시정지 처리 중, UNSAVED: 요약·저장에 실패해 다시 시도할 수 있음 */
    enum State { READY, BUSY, RECORDING, PAUSED, SUMMARIZING, UNSAVED }

    /** 서버의 제목 길이 제한과 같게 */
    private static final int MAX_TITLE = 200;
    private static final String EMPTY_TEXT =
            "Enter a title and press Start. The English translation will appear here.";

    private final JTextField titleField = new JTextField();
    private final JComboBox<Microphone> micSelector = new JComboBox<>();
    private final JLabel stateLabel = new JLabel();
    private final LevelMeter levelMeter = new LevelMeter();
    private final JButton recordButton = Theme.button("Start", 13, new Dimension(110, 38));
    private final JButton stopButton = Theme.coloredButton("Stop & Summarize", 13, new Dimension(170, 38), Theme.DANGER);
    private final JTextPane transcript = new JTextPane();
    private final JScrollPane scroll = new JScrollPane(transcript);
    private final JButton jumpButton = new JButton("↓ Jump to latest");
    private final JProgressBar progressBar = new JProgressBar();

    private final LiveApi api;
    private final Background background;
    private final Consumer<AnalysisResult> resultHandler;
    private LiveRecorder recorder;
    private final JLabel noticeLabel = new JLabel();

    private final List<LiveLine> lines = new ArrayList<>();
    /** 문장마다 글 상자에서 시작하는 위치. 바뀐 문장부터 뒤만 다시 쓴다. */
    private final List<Integer> offsets = new ArrayList<>();
    private State state = State.READY;
    private String elapsed = "00:00:00";
    /** 맨 아래를 따라가는 중인지. 사용자가 위로 스크롤하면 멈춘다. */
    private boolean following = true;
    private int lastMaximum;
    private int lastVisible;

    LiveLecturePage(LiveApi api, List<Microphone> microphones, Background background,
                    Consumer<AnalysisResult> resultHandler) {
        super(new BorderLayout(15, 15));
        this.api = api;
        this.background = background;
        this.resultHandler = resultHandler;
        setBackground(Theme.BACKGROUND);
        setBorder(BorderFactory.createEmptyBorder(20, 25, 20, 25));
        microphones.forEach(micSelector::addItem);

        JPanel top = new JPanel(new BorderLayout(0, 15));
        top.setBackground(Theme.BACKGROUND);
        top.add(Theme.header("Live Lecture", 25,
                "Listen in Korean, read in English. A summary is made when you stop.", 13), BorderLayout.NORTH);
        top.add(createControls(), BorderLayout.CENTER);
        add(top, BorderLayout.NORTH);
        add(createTranscript(), BorderLayout.CENTER);
        add(createFooter(), BorderLayout.SOUTH);

        recordButton.addActionListener(e -> {
            switch (state) {
                case READY -> start();
                case RECORDING -> pause();
                case PAUSED -> resume();
                default -> { }
            }
        });
        stopButton.addActionListener(e -> stop());
        titleField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                updateButtons();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                updateButtons();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
            }
        });
        reset();
    }

    /** 저장하지 않은 강의가 있는지 (로그아웃을 막는다). */
    boolean isRunning() {
        return state != State.READY;
    }

    /** 로그인이 풀렸을 때: 녹음을 멈추고 화면을 비운다. 지금까지의 내용은 서버가 저장한다. */
    void abandon() {
        if (recorder != null) {
            recorder.abandon();
        }
        reset();
    }

    // ---------------- 버튼 ----------------

    private void start() {
        Microphone mic = (Microphone) micSelector.getSelectedItem();
        String title = title();
        setState(State.BUSY);
        Events events = new Events();
        background.run(() -> LiveRecorder.start(api, title, mic, events), started -> {
            if (state != State.BUSY) {
                started.abandon();   // 기다리는 동안 로그인이 풀림
                return;
            }
            recorder = started;
            events.owner = started;
            setState(State.RECORDING);
        }, e -> {
            setState(State.READY);
            showNotice(e.getMessage());
        });
    }

    private void pause() {
        LiveRecorder current = recorder;
        setState(State.BUSY);
        background.run(() -> {
            current.pause();
            return null;
        }, done -> moveTo(current, State.PAUSED), e -> moveTo(current, State.PAUSED));
    }

    private void resume() {
        LiveRecorder current = recorder;
        Microphone mic = (Microphone) micSelector.getSelectedItem();
        setState(State.BUSY);
        background.run(() -> {
            current.resume(mic);
            return null;
        }, done -> moveTo(current, State.RECORDING), e -> {
            moveTo(current, State.PAUSED);
            showNotice(e.getMessage());
        });
    }

    private void stop() {
        LiveRecorder current = recorder;
        String title = title();
        showNotice(null);
        setState(State.SUMMARIZING);
        background.run(() -> current.stop(title), result -> {
            if (recorder == current) {
                reset();
                resultHandler.accept(result);
            }
        }, e -> {
            if (recorder != current) {
                return;
            }
            // 400: 인식된 말이 없음, 404: 서버가 이미 저장함 → 다시 시도할 것이 없다
            if (e instanceof ApiException a && (a.getStatus() == 400 || a.getStatus() == 404)) {
                reset();
            } else {
                setState(State.UNSAVED);
            }
            showNotice(e.getMessage());
        });
    }

    private void moveTo(LiveRecorder current, State next) {
        if (recorder == current) {
            setState(next);
        }
    }

    private String title() {
        return titleField.getText().strip();
    }

    /** 녹음 스레드의 소식을 화면 스레드로 옮긴다. 이미 끝난 녹음의 소식은 버린다. */
    private final class Events implements LiveRecorder.Listener {
        private LiveRecorder owner;

        private void show(Runnable action) {
            SwingUtilities.invokeLater(() -> {
                if (owner != null && owner == recorder) {
                    action.run();
                }
            });
        }

        @Override
        public void level(double level) {
            show(() -> levelMeter.setLevel(level));
        }

        @Override
        public void elapsed(long seconds) {
            show(() -> {
                elapsed = String.format("%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
                updateStateLabel();
            });
        }

        @Override
        public void lines(List<LiveLine> changed) {
            show(() -> changed.forEach(line -> setLine(line.index(), line)));
        }

        @Override
        public void notice(String message) {
            show(() -> showNotice(message));
        }

        @Override
        public void failed(String message) {
            show(() -> {
                if (state == State.RECORDING) {
                    pause();
                }
                showNotice(message);
            });
        }
    }

    // ---------------- 상태 ----------------

    private void setState(State newState) {
        state = newState;
        boolean active = state == State.RECORDING || state == State.PAUSED;
        recordButton.setText(switch (state) {
            case RECORDING -> "Pause";
            case PAUSED -> "Resume";
            default -> "Start";
        });
        recordButton.setVisible(active || state == State.READY);
        stopButton.setText(state == State.UNSAVED ? "Try saving again" : "Stop & Summarize");
        stopButton.setVisible(active || state == State.UNSAVED);
        micSelector.setEnabled(state == State.READY || state == State.PAUSED);
        titleField.setEnabled(state != State.SUMMARIZING && state != State.BUSY);
        progressBar.setVisible(state == State.SUMMARIZING || state == State.BUSY);
        updateButtons();
        updateStateLabel();
    }

    /** 제목이 있어야 시작하고 저장할 수 있다. */
    private void updateButtons() {
        boolean titled = !title().isEmpty() && title().length() <= MAX_TITLE;
        recordButton.setEnabled(titled || state != State.READY);
        stopButton.setEnabled(titled);
    }

    private void showNotice(String message) {
        noticeLabel.setText(message);
    }

    /** index 번째 문장을 넣거나 바꾼다 (index 가 문장 수와 같으면 새 문장). */
    private void setLine(int index, LiveLine line) {
        if (lines.isEmpty()) {
            transcript.setText("");
        }
        if (index == lines.size()) {
            lines.add(line);
            offsets.add(transcript.getDocument().getLength());
        } else {
            lines.set(index, line);
        }
        StyledDocument doc = transcript.getStyledDocument();
        try {
            doc.remove(offsets.get(index), doc.getLength() - offsets.get(index));
        } catch (BadLocationException e) {
            throw new IllegalStateException(e);
        }
        for (int i = index; i < lines.size(); i++) {
            offsets.set(i, doc.getLength());
            write(lines.get(i));
        }
    }

    /** 처음 상태로: 글을 지우고 시작을 기다린다. */
    private void reset() {
        recorder = null;
        titleField.setText("");
        showNotice(null);
        lines.clear();
        offsets.clear();
        following = true;
        transcript.setText("");
        append(EMPTY_TEXT, 15, Theme.MUTED, false, 10);
        elapsed = "00:00:00";
        levelMeter.setLevel(0);
        setState(State.READY);
    }

    // ---------------- 화면 구성 ----------------

    private JPanel createControls() {
        titleField.setFont(Theme.koreanFont(14));
        micSelector.setFont(Theme.koreanFont(13));
        stateLabel.setFont(Theme.font(Font.BOLD, 15));

        JPanel micPanel = new JPanel(new BorderLayout(8, 0));
        micPanel.setOpaque(false);
        micPanel.add(new JLabel("Microphone:"), BorderLayout.WEST);
        micPanel.add(micSelector, BorderLayout.CENTER);

        JPanel settings = new JPanel(new BorderLayout(8, 0));
        settings.setOpaque(false);
        settings.add(new JLabel("Title:"), BorderLayout.WEST);
        settings.add(titleField, BorderLayout.CENTER);
        settings.add(micPanel, BorderLayout.EAST);

        JPanel status = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 8));
        status.setOpaque(false);
        status.add(stateLabel);
        status.add(Box.createHorizontalStrut(15));
        status.add(levelMeter);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.setOpaque(false);
        buttons.add(recordButton);
        buttons.add(stopButton);

        JPanel recording = new JPanel(new BorderLayout());
        recording.setOpaque(false);
        recording.setPreferredSize(new Dimension(0, 40));
        recording.add(status, BorderLayout.WEST);
        recording.add(buttons, BorderLayout.EAST);

        JPanel card = new JPanel(new BorderLayout(0, 12));
        card.setBackground(Theme.CARD);
        card.setBorder(Theme.cardBorder(12, 15));
        card.add(settings, BorderLayout.NORTH);
        card.add(recording, BorderLayout.CENTER);
        return card;
    }

    private JScrollPane createTranscript() {
        transcript.setEditable(false);
        transcript.setBackground(Theme.CARD);
        transcript.setBorder(BorderFactory.createEmptyBorder(5, 20, 15, 20));
        // 글이 바뀔 때 커서를 따라 저절로 스크롤되지 않게 (스크롤은 아래에서 직접 맞춘다)
        ((DefaultCaret) transcript.getCaret()).setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
        scroll.setBorder(BorderFactory.createLineBorder(Theme.BORDER));

        JScrollBar bar = scroll.getVerticalScrollBar();
        bar.addAdjustmentListener(e -> {
            int maximum = bar.getMaximum();
            int visible = bar.getVisibleAmount();
            if (maximum != lastMaximum || visible != lastVisible) {
                // 글이 늘었거나 창 크기가 바뀜
                lastMaximum = maximum;
                lastVisible = visible;
                if (following) {
                    bar.setValue(maximum);
                }
            } else {
                // 사용자가 스크롤함
                following = bar.getValue() + visible >= maximum - 20;
            }
            jumpButton.setVisible(!following);
        });
        jumpButton.addActionListener(e -> bar.setValue(bar.getMaximum()));
        return scroll;
    }

    private JPanel createFooter() {
        jumpButton.setVisible(false);
        progressBar.setIndeterminate(true);
        progressBar.setPreferredSize(new Dimension(300, 20));

        JPanel footer = new JPanel(new BorderLayout());
        footer.setBackground(Theme.BACKGROUND);
        footer.setPreferredSize(new Dimension(0, 30));
        noticeLabel.setFont(Theme.koreanFont(13));
        noticeLabel.setForeground(Theme.WARNING);
        footer.add(progressBar, BorderLayout.WEST);
        footer.add(noticeLabel, BorderLayout.CENTER);
        footer.add(jumpButton, BorderLayout.EAST);
        return footer;
    }

    private void updateStateLabel() {
        stateLabel.setText(switch (state) {
            case READY -> "Ready";
            case RECORDING -> "● REC  " + elapsed;
            case PAUSED -> "Paused  " + elapsed;
            case BUSY -> "Please wait...";
            case SUMMARIZING -> "Making your summary...";
            case UNSAVED -> "Not saved yet";
        });
        stateLabel.setForeground(state == State.RECORDING ? Theme.DANGER : Theme.MUTED);
    }

    // ---------------- 문장 쓰기 ----------------

    private void write(LiveLine line) {
        append(line.time(), 11, Theme.MUTED, false, 16);
        if (line.english() != null) {
            append(line.english(), 19, Theme.TITLE, false, 2);
        } else {
            append(line.failed() ? "(Not translated)" : line.listening() ? "Listening..." : "Translating...", 19, Theme.MUTED, true, 2);
        }
        append(line.korean(), 14, Theme.MUTED, false, 3);
    }

    private void append(String text, int size, Color color, boolean italic, int spaceAbove) {
        SimpleAttributeSet style = new SimpleAttributeSet();
        StyleConstants.setFontFamily(style, Theme.koreanFont(size).getFamily());
        StyleConstants.setFontSize(style, size);
        StyleConstants.setForeground(style, color);
        StyleConstants.setItalic(style, italic);
        StyleConstants.setSpaceAbove(style, spaceAbove);
        StyledDocument doc = transcript.getStyledDocument();
        int start = doc.getLength();
        try {
            doc.insertString(start, text + "\n", style);
        } catch (BadLocationException e) {
            throw new IllegalStateException(e);
        }
        doc.setParagraphAttributes(start, text.length(), style, false);
    }

    /** 마이크 음량 막대. */
    private static final class LevelMeter extends JComponent {
        private static final int BARS = 14;
        private double level;

        LevelMeter() {
            setPreferredSize(new Dimension(BARS * 8, 18));
        }

        void setLevel(double level) {
            this.level = level;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            for (int i = 0; i < BARS; i++) {
                g.setColor(i < Math.round(level * BARS) ? Theme.SUCCESS : Theme.BORDER);
                g.fillRect(i * 8, 1, 5, 16);
            }
        }
    }

    // ---------------- 테스트용 ----------------

    JTextField titleField() {
        return titleField;
    }

    JButton recordButton() {
        return recordButton;
    }
}
