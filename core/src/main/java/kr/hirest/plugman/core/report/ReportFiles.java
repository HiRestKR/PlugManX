package kr.hirest.plugman.core.report;

import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.util.Files2;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The report folder: {@code <folder>/yyyy-MM-dd/HHmmss-SSS-<op>-<subject>.txt} and {@code .json}, day and time in UTC. Names and
 * lookups are pure; reading, listing and pruning do file work, so they belong on the report lane. Only a file that
 * matches the name pattern in a folder that matches the day pattern is ever listed or deleted.
 */
final class ReportFiles {
    record Names(String id, Path json, Path text) {
    }

    record Entry(String id, Instant at, String subject, Path json) {
    }

    private record Found(Path dir, String stem, Instant at, String id, String subject, String extension, Path file) {
    }

    /**
     * Strict: a day that does not exist (February 31) is refused, not moved to the last day of the month.
     */
    private static final DateTimeFormatter ID = DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss-SSS", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HHmmss-SSS", Locale.ROOT);
    private static final Pattern ID_PATTERN = Pattern.compile("\\d{8}-\\d{6}-\\d{3}");
    private static final Pattern DAY_PATTERN = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final String STEM = "(\\d{2})(\\d{2})(\\d{2})-(\\d{3})-(?:" +
        Arrays.stream(Op.values()).map(op -> op.name().toLowerCase(Locale.ROOT)).collect(Collectors.joining("|")) +
        ")-([\\p{L}\\p{N}_+-]+)";
    private static final Pattern FILE = Pattern.compile(STEM + "\\.(json|txt)");
    /**
     * What a write that never got to its move leaves: our name and the temporary suffix of {@link Files2#writeUnique}.
     */
    private static final Pattern LEFTOVER = Pattern.compile(STEM + "\\.(?:json|txt)" + Files2.UNIQUE_TEMP_SUFFIX.pattern());
    private static final String LEFTOVER_EXTENSION = "tmp";
    /**
     * Korean takes three bytes a character, and file systems count bytes.
     */
    private static final int SUBJECT_BYTES = 48;
    /**
     * A report is some kilobytes; a file of this size is not one of ours and is not read.
     */
    static final int MAX_READ_BYTES = 4 * 1024 * 1024;

    private final Path folder;

    ReportFiles(Path folder) {
        this.folder = folder;
    }

    /**
     * Names in UTC, so that they sort in the order of time whatever the clock of the zone does (a repeated hour, a
     * zone change); the text of the report shows the local time.
     */
    Names names(Instant stamp, Op op, String subject) {
        var utc = stamp.atZone(ZoneOffset.UTC);
        var stem = TIME.format(utc) + "-" + op.name().toLowerCase(Locale.ROOT) + "-" + safe(subject);
        var dir = folder.resolve(DAY.format(utc));
        return new Names(ID.format(utc), dir.resolve(stem + ".json"), dir.resolve(stem + ".txt"));
    }

    /**
     * Whether a report of ours already has this millisecond, in any state: the id is the key of the lookup, so a
     * second report must not share it. A look at one folder; files are not read.
     */
    boolean taken(Instant stamp) {
        var utc = stamp.atZone(ZoneOffset.UTC);
        var dir = folder.resolve(DAY.format(utc));
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return false;
        try (var children = Files.newDirectoryStream(dir, TIME.format(utc) + "-*")) {
            for (var child : children) if (FILE.matcher(child.getFileName().toString()).matches()) return true;
        } catch (IOException | DirectoryIteratorException e) {
            return false;
        }
        return false;
    }

    /**
     * The files of a report that has a {@code .json} file, or empty. Anything but the id format is refused, so the
     * text a user typed can never lead out of the folder. A link or a folder with the name of a report is no report.
     */
    Optional<Names> namesOf(String id) throws IOException {
        if (!ID_PATTERN.matcher(id).matches()) return Optional.empty();
        LocalDateTime when;
        try {
            when = LocalDateTime.parse(id, ID);
        } catch (DateTimeException e) {
            return Optional.empty();
        }
        var dir = folder.resolve(DAY.format(when));
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
        try (var children = Files.newDirectoryStream(dir, TIME.format(when) + "-*.json")) {
            for (var child : children) {
                var name = child.getFileName().toString();
                if (FILE.matcher(name).matches() && Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS))
                    return Optional.of(new Names(id, child, dir.resolve(name.substring(0, name.length() - 5) + ".txt")));
            }
        } catch (NoSuchFileException e) {
            return Optional.empty();
        }
        return Optional.empty();
    }

    /**
     * The text of a report file. A file over {@link #MAX_READ_BYTES} is refused unread.
     */
    static String read(Path file) throws IOException {
        try (var in = Files.newInputStream(file)) {
            var bytes = in.readNBytes(MAX_READ_BYTES + 1);
            if (bytes.length > MAX_READ_BYTES) throw new IOException("over " + MAX_READ_BYTES + " bytes: " + file.getFileName());
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    /**
     * Whether a report filed under {@code filed} (the subject of its file name) can be about the plugin whose
     * {@link #safe} name is {@code name}: the subject is the name, or the name and {@code +n} for n more targets
     * (a cut name may have lost the digits). Names that look the same after {@link #safe} still match, so the caller
     * checks the report itself.
     */
    static boolean filedUnder(String filed, String name) {
        if (filed.equalsIgnoreCase(name)) return true;
        var plus = filed.lastIndexOf('+');
        if (plus <= 0) return false;
        for (var i = plus + 1; i < filed.length(); i++) if (filed.charAt(i) < '0' || filed.charAt(i) > '9') return false;
        return filed.substring(0, plus).equalsIgnoreCase(name);
    }

    /**
     * Every report with a {@code .json} file, newest first.
     */
    List<Entry> list() throws IOException {
        var entries = new ArrayList<Entry>();
        scan(found -> {
            if (found.extension().equals("json")) entries.add(new Entry(found.id(), found.at(), found.subject(), found.file()));
        });
        entries.sort(Comparator.comparing(Entry::at).thenComparing(Entry::id).reversed());
        return entries;
    }

    /**
     * Deletes the oldest reports beyond {@code keepCount} and those older than {@code keepDays}; 0 turns that limit
     * off. A report is its {@code .txt} and its {@code .json} file. Age comes from the file name, because a later
     * rewrite changes the modification time. A day folder is removed only when nothing is left in it. The temporary
     * files of writes that never finished go too; the report lane runs this, so none of them is in use.
     */
    void prune(int keepCount, int keepDays, Instant now) throws IOException {
        var groups = new TreeMap<String, List<Found>>();
        var leftovers = new ArrayList<Found>();
        scan(found -> {
            if (found.extension().equals(LEFTOVER_EXTENSION)) leftovers.add(found);
            else groups.computeIfAbsent(found.dir().getFileName() + "/" + found.stem(), key -> new ArrayList<>()).add(found);
        });
        var cutoff = keepDays > 0 ? now.minus(Duration.ofDays(keepDays)) : null;
        var surplus = keepCount > 0 ? Math.max(0, groups.size() - keepCount) : 0;
        var days = new LinkedHashSet<Path>();
        IOException failure = null;
        for (var found : leftovers) {
            try {
                Files.deleteIfExists(found.file());
                days.add(found.dir());
            } catch (IOException e) {
                if (failure == null) failure = e;
                else failure.addSuppressed(e);
            }
        }
        var index = 0;
        for (var files : groups.values()) {
            var old = index++ < surplus || (cutoff != null && files.getFirst().at().isBefore(cutoff));
            if (!old) continue;
            for (var found : files) {
                try {
                    Files.deleteIfExists(found.file());
                    days.add(found.dir());
                } catch (IOException e) {
                    if (failure == null) failure = e;
                    else failure.addSuppressed(e);
                }
            }
        }
        for (var day : days) {
            try (var rest = Files.newDirectoryStream(day)) {
                if (!rest.iterator().hasNext()) Files.delete(day);
            } catch (NoSuchFileException e) {
                // gone already
            } catch (IOException e) {
                if (failure == null) failure = e;
                else failure.addSuppressed(e);
            }
        }
        if (failure != null) throw failure;
    }

    /**
     * Letters and digits of any language, {@code -}, {@code +} and {@code _}; every other character becomes one
     * {@code _}. Cut to 48 bytes. The date and time before it keep names such as CON or NUL from being device names,
     * and the real name is inside the file.
     */
    static String safe(String name) {
        var out = new StringBuilder();
        var bytes = 0;
        for (var points = Normalizer.normalize(name, Normalizer.Form.NFC).codePoints().iterator(); points.hasNext(); ) {
            int point = points.nextInt();
            var length = point < 0x80 ? 1 : point < 0x800 ? 2 : point < 0x10000 ? 3 : 4;
            if (bytes + length > SUBJECT_BYTES) break;
            var valid = Character.isLetterOrDigit(point) || point == '-' || point == '+' || point == '_';
            if (!valid && !out.isEmpty() && out.charAt(out.length() - 1) == '_') continue;
            out.appendCodePoint(valid ? point : '_');
            bytes += valid ? length : 1;
        }
        var text = out.toString().replaceAll("^_+|_+$", "");
        return text.isEmpty() ? "_" : text;
    }

    private void scan(Consumer<Found> sink) throws IOException {
        if (!Files.isDirectory(folder)) return;
        try (var days = Files.newDirectoryStream(folder)) {
            for (var dir : days) {
                var dayName = dir.getFileName().toString();
                if (!DAY_PATTERN.matcher(dayName).matches() || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) continue;
                LocalDate day;
                try {
                    day = LocalDate.parse(dayName, DAY);
                } catch (DateTimeException e) {
                    continue;
                }
                try (var children = Files.newDirectoryStream(dir)) {
                    for (var child : children) {
                        var found = found(dir, day, child);
                        if (found != null) sink.accept(found);
                    }
                }
            }
        }
    }

    private Found found(Path dir, LocalDate day, Path file) {
        var name = file.getFileName().toString();
        var matcher = FILE.matcher(name);
        var leftover = false;
        if (!matcher.matches()) {
            matcher = LEFTOVER.matcher(name);
            leftover = matcher.matches();
            if (!leftover) return null;
        }
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            var when = LocalDateTime.of(day, LocalTime.of(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)),
                Integer.parseInt(matcher.group(3)), Integer.parseInt(matcher.group(4)) * 1_000_000));
            var extension = leftover ? LEFTOVER_EXTENSION : matcher.group(6);
            return new Found(dir, name.substring(0, name.length() - extension.length() - 1), when.toInstant(ZoneOffset.UTC),
                ID.format(when), matcher.group(5), extension, file);
        } catch (DateTimeException e) {
            return null;
        }
    }
}
