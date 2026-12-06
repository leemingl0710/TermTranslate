package ui.platform;

import ui.ApiClient;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.util.function.Consumer;

final class MemoPanel extends JPanel {
    private final ApiClient api;
    private final Background background;
    private final JTextArea editor = new JTextArea();
    private final JButton save = new JButton("Save");
    private final JButton delete = new JButton("Delete");
    private final JButton retry = new JButton("Retry");
    private final JLabel status = new JLabel(" ");

    private int resultId;
    private long generation;
    private boolean busy;
    private boolean loaded;
    private boolean exists;
    private String saved = "";

    MemoPanel(ApiClient api, Background background) {
        super(new BorderLayout(8, 8));
        this.api = api;
        this.background = background;
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        editor.setFont(Theme.koreanFont(13));
        editor.setLineWrap(true);
        editor.setWrapStyleWord(true);
        editor.getAccessibleContext().setAccessibleName("Memo");
        add(new JScrollPane(editor), BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT));
        actions.add(save);
        actions.add(delete);
        actions.add(retry);
        actions.add(status);
        add(actions, BorderLayout.SOUTH);
        editor.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { updateControls(); }
            @Override public void removeUpdate(DocumentEvent e) { updateControls(); }
            @Override public void changedUpdate(DocumentEvent e) { updateControls(); }
        });
        save.addActionListener(e -> save());
        delete.addActionListener(e -> delete());
        retry.addActionListener(e -> load());
        showResult(0);
    }

    void showResult(int id) {
        if (id == resultId && id > 0) {
            return;
        }
        generation++;
        resultId = id;
        busy = false;
        loaded = false;
        setMemo(null);
        status.setText(" ");
        if (id > 0) {
            load();
        }
    }

    boolean canSwitchFile() {
        if (busy && loaded) {
            return false;
        }
        return !hasChanges() || JOptionPane.showConfirmDialog(this,
                "Discard your unsaved memo changes?", "Unsaved memo",
                JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION;
    }

    private boolean hasChanges() {
        return loaded && !editor.getText().equals(saved);
    }

    private void updateControls() {
        boolean editable = resultId > 0 && loaded && !busy;
        editor.setEditable(editable);
        String content = editor.getText();
        save.setEnabled(editable && hasChanges() && !content.isBlank()
                && content.codePointCount(0, content.length()) <= 10_000);
        delete.setEnabled(editable && exists);
        retry.setVisible(resultId > 0 && !loaded && !busy);
        save.setToolTipText("Enter up to 10,000 characters.");
    }

    private void setMemo(ApiClient.Memo memo) {
        exists = memo != null;
        saved = exists ? memo.content() : "";
        editor.setText(saved);
        editor.setCaretPosition(0);
        updateControls();
    }

    private void load() {
        int id = resultId;
        run("Loading memo…", () -> api.getMemo(id), memo -> {
            loaded = true;
            setMemo(memo);
            status.setText(exists ? " " : "No memo yet.");
        });
    }

    private void save() {
        int id = resultId;
        String content = editor.getText();
        run("Saving memo…", () -> api.saveMemo(id, content), memo -> {
            setMemo(memo);
            status.setText("Memo saved.");
        });
    }

    private void delete() {
        if (JOptionPane.showConfirmDialog(this, "Delete this memo?", "Delete memo",
                JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) {
            return;
        }
        int id = resultId;
        run("Deleting memo…", () -> {
            api.deleteMemo(id);
            return null;
        }, ignored -> {
            setMemo(null);
            status.setText("Memo deleted.");
        });
    }

    private <T> void run(String message, Background.Task<T> task, Consumer<T> success) {
        long requestGeneration = generation;
        busy = true;
        status.setText(message);
        updateControls();
        background.run(task, value -> {
            if (requestGeneration == generation) {
                busy = false;
                success.accept(value);
                updateControls();
            }
        }, error -> {
            if (requestGeneration == generation) {
                busy = false;
                status.setText(error.getMessage());
                updateControls();
            }
        });
    }
}
