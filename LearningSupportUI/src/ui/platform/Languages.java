package ui.platform;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/** 번역 언어 목록 (업로드·이력·용어 사전 화면이 같이 쓴다). 첫 번째(English)가 기본값. */
final class Languages {

    /** 화면 이름 → 서버 코드 (ApiServer 의 lang). */
    static final String[][] ALL = {
            {"English", "en"}, {"日本語", "ja"}, {"中文", "zh"}, {"Русский", "ru"}};

    private Languages() {
    }

    /** 코드 → 화면 이름. 모르는 코드나 null 이면 null. */
    static String label(String code) {
        for (String[] l : ALL) {
            if (l[1].equals(code)) {
                return l[0];
            }
        }
        return null;
    }

    /**
     * 체크 목록 한 줄: "title  [v] English  [ ] 日本語 ...". 한 ButtonGroup 이라 하나만 고를 수 있고 English 가 기본.
     * boxes 에 ALL 순서대로 체크 상자를 넣는다. onChange 는 다른 언어를 골랐을 때 불린다.
     */
    static JPanel checkRow(String title, List<JCheckBox> boxes, Runnable onChange) {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 5));
        panel.setBackground(Theme.BACKGROUND);
        panel.add(new JLabel(title));
        ButtonGroup group = new ButtonGroup();
        for (String[] lang : ALL) {
            JCheckBox box = new JCheckBox(lang[0]);
            box.setName("lang-" + lang[1]);
            box.setFont(Theme.koreanFont(14));
            box.setBackground(Theme.BACKGROUND);
            box.setFocusPainted(false);
            group.add(box);
            boxes.add(box);
            panel.add(box);
        }
        boxes.get(0).setSelected(true);
        // 기본값을 고른 뒤에 붙인다 (화면을 만들 때 onChange 가 불리지 않게)
        if (onChange != null) {
            for (JCheckBox box : boxes) {
                box.addItemListener(e -> {
                    if (e.getStateChange() == java.awt.event.ItemEvent.SELECTED) {
                        onChange.run();
                    }
                });
            }
        }
        return panel;
    }

    /** 고른 언어 코드. */
    static String selected(List<JCheckBox> boxes) {
        for (int i = 0; i < boxes.size() && i < ALL.length; i++) {
            if (boxes.get(i).isSelected()) {
                return ALL[i][1];
            }
        }
        return ALL[0][1];
    }

    /** 코드로 고른다. 모르는 코드는 무시한다. */
    static void select(List<JCheckBox> boxes, String code) {
        for (int i = 0; i < boxes.size() && i < ALL.length; i++) {
            if (ALL[i][1].equals(code)) {
                boxes.get(i).setSelected(true);
            }
        }
    }

    static List<String> codes() {
        List<String> out = new ArrayList<>();
        for (String[] l : ALL) {
            out.add(l[1]);
        }
        return out;
    }
}
