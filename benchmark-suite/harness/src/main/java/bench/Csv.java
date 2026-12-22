package bench;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Tiny CSV helpers (proper quoting for notes that contain commas/quotes). */
final class Csv {
    private Csv() {
    }

    static String esc(Object v) {
        if (v == null) return "";
        String s = v.toString();
        if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) {
            return '"' + s.replace("\"", "\"\"") + '"';
        }
        return s;
    }

    static String row(Object... cells) {
        StringBuilder sb = new StringBuilder(160);
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(esc(cells[i]));
        }
        return sb.toString();
    }

    /** Milliseconds with 6 decimal places (>= 4 significant decimals for sub-ms values in ns resolution). */
    static String ms(long nanos) {
        return String.format(Locale.ROOT, "%.6f", nanos / 1_000_000.0);
    }

    static String msD(double ms) {
        return String.format(Locale.ROOT, "%.6f", ms);
    }

    static String num(long v) {
        return Long.toString(v);
    }

    static String opt(int v) {
        return v < 0 ? "" : Integer.toString(v);
    }

    static List<String> parseLine(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQ = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inQ) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        cur.append('"');
                        i++;
                    } else {
                        inQ = false;
                    }
                } else {
                    cur.append(c);
                }
            } else {
                if (c == '"') {
                    inQ = true;
                } else if (c == ',') {
                    out.add(cur.toString());
                    cur.setLength(0);
                } else {
                    cur.append(c);
                }
            }
        }
        out.add(cur.toString());
        return out;
    }

    static List<String[]> readAll(Path path) throws IOException {
        List<String[]> rows = new ArrayList<>();
        try (BufferedReader br = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String header = br.readLine();
            if (header == null) return rows;
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isEmpty()) continue;
                List<String> cells = parseLine(line);
                rows.add(cells.toArray(new String[0]));
            }
        }
        return rows;
    }

    static String[] header(Path path) throws IOException {
        try (BufferedReader br = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String h = br.readLine();
            if (h == null) return new String[0];
            return parseLine(h).toArray(new String[0]);
        }
    }

    static BufferedWriter openWriter(Path path, String headerLine) throws IOException {
        if (path.getParent() != null) Files.createDirectories(path.getParent());
        BufferedWriter w = Files.newBufferedWriter(path, StandardCharsets.UTF_8);
        if (headerLine != null) {
            w.write(headerLine);
            w.newLine();
        }
        return w;
    }

    static Path path(String s) {
        return Paths.get(s);
    }
}
