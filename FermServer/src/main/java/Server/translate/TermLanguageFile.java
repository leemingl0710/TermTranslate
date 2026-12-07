package Server.translate;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * 영어가 아닌 언어(ja, zh, ru)의 용어 이름·설명을 이 PC 의 파일 하나에 저장한다.
 * 팀 DB 에 term_translations 표가 아직 없을 때 쓴다 (표가 생기면 {@link TermLanguageDb} 로 옮겨진다).
 * 팀 DB 의 terms 표에는 한국어·영어·(영어) 설명만 들어가고, 일본어 등으로 분석한 결과의 용어 이름과 설명은 여기에 쌓인다.
 *
 * <pre>{ "ja": { "응력": {"korean":"응력","term":"応力","english":"stress","explanation":"..."} }, ... }</pre>
 */
public final class TermLanguageFile implements TermLanguageStore {

    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .enable(SerializationFeature.INDENT_OUTPUT);
    private static final TypeReference<TreeMap<String, TreeMap<String, Entry>>> TYPE = new TypeReference<>() { };

    private final Path file;

    public TermLanguageFile(Path file) {
        this.file = file.toAbsolutePath().normalize();
    }

    public Path file() {
        return file;
    }

    @Override
    public String describe() {
        return "이 PC 파일 " + file;
    }

    /**
     * 용어들을 저장한다. 같은 한국어 용어가 있으면 새 값으로 바꾸되, 새 값이 비어 있는 칸은 예전 값을 둔다.
     * 영어(en)는 팀 DB 가 맡으므로 저장하지 않는다.
     */
    @Override
    public synchronized void save(String language, List<Entry> entries) {
        String lang = code(language);
        if (lang == null || lang.equals("en") || entries == null || entries.isEmpty()) {
            return;
        }
        TreeMap<String, TreeMap<String, Entry>> all = read();
        TreeMap<String, Entry> section = all.computeIfAbsent(lang, k -> new TreeMap<>());
        for (Entry e : entries) {
            if (e == null || blank(e.korean())) {
                continue;
            }
            String ko = e.korean().strip();
            Entry old = section.get(ko);
            section.put(ko, new Entry(ko,
                    pick(e.term(), old == null ? null : old.term()),
                    pick(e.english(), old == null ? null : old.english()),
                    pick(e.explanation(), old == null ? null : old.explanation())));
        }
        write(all);
    }

    /** 한 언어의 용어 (한국어 가나다순). query 가 한국어·그 언어 이름·영어에 들어간 것만. 비우면 전체. */
    @Override
    public synchronized List<Entry> search(String language, String query) {
        String lang = code(language);
        TreeMap<String, Entry> section = lang == null ? null : read().get(lang);
        if (section == null) {
            return List.of();
        }
        String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        List<Entry> out = new ArrayList<>();
        for (Entry e : section.values()) {
            if (q.isEmpty() || contains(e.korean(), q) || contains(e.term(), q) || contains(e.english(), q)) {
                out.add(e);
            }
        }
        out.sort(Comparator.comparing(Entry::korean));
        return out;
    }

    /** 한 언어의 용어 전체 (한국어 → 항목). 결과 화면 Key Terms 를 그 언어로 바꿀 때 쓴다. */
    @Override
    public synchronized Map<String, Entry> section(String language) {
        String lang = code(language);
        TreeMap<String, Entry> section = lang == null ? null : read().get(lang);
        return section == null ? Map.of() : Map.copyOf(section);
    }

    public Optional<Entry> get(String language, String korean) {
        return korean == null ? Optional.empty() : Optional.ofNullable(section(language).get(korean.strip()));
    }

    private TreeMap<String, TreeMap<String, Entry>> read() {
        if (!Files.isRegularFile(file)) {
            return new TreeMap<>();
        }
        try {
            TreeMap<String, TreeMap<String, Entry>> all = JSON.readValue(file.toFile(), TYPE);
            return all == null ? new TreeMap<>() : all;
        } catch (IOException e) {
            throw new UncheckedIOException("언어별 용어 파일을 읽지 못했습니다: " + file, e);
        }
    }

    /** 임시 파일에 쓴 뒤 바꿔 끼운다 (쓰다가 꺼져도 예전 파일은 남는다). */
    private void write(TreeMap<String, TreeMap<String, Entry>> all) {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            JSON.writeValue(tmp.toFile(), all);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException("언어별 용어 파일을 저장하지 못했습니다: " + file, e);
        }
    }

    private static String code(String language) {
        return language == null || language.isBlank() ? null : language.strip().toLowerCase(Locale.ROOT);
    }

    private static String pick(String fresh, String old) {
        return blank(fresh) ? old : fresh.strip();
    }

    private static boolean contains(String s, String q) {
        return s != null && s.toLowerCase(Locale.ROOT).contains(q);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
