import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * A single-file program setting the Quarkus Platform column in the table of the release notes index.
 * See {@link #USAGE} for the exact behavior.
 * <p>
 * Run it from the Quarkus CXF source tree using
 * {@code java .agents/skills/relnotes-platform-versions/UpdatePlatformVersions.java}.
 * No dependencies besides the Java standard library are required.
 *
 * @since 4.0.1
 */
final class UpdatePlatformVersions {

    private static final String USAGE = """
            Usage: java UpdatePlatformVersions.java [--dry-run] [<release>... | --since <period>]

            Set the Quarkus Platform column in the table of the release notes index.

            For each selected Quarkus CXF release listed in docs/modules/ROOT/pages/release-notes/index.adoc,
            the Quarkus Platform cell is set to the lowest final Quarkus Platform version
            whose io.quarkus.platform:quarkus-cxf-bom manages exactly that version of io.quarkiverse.cxf:quarkus-cxf.
            The cell is emptied if no final version of quarkus-cxf-bom manages that release.
            The BOMs are read from Maven Central.
            Platform pre-releases (CR, Beta, ...) are ignored.

            Rows are left untouched if

            * they have no single release version in the first column (e.g. the aggregated release notes),
            * their release is older than the oldest release managed by any quarkus-cxf-bom.

            The program has to be run from the Quarkus CXF source tree.

            Arguments:
              <release>         a Quarkus CXF release to process, e.g. 3.33.2; default: all releases in the table
              --since <period>  process only releases whose Release date is not older than <number>d (days),
                                <number>w (weeks) or <number>m (months), e.g. 6w or 3m
              --dry-run         report the changes without writing the file
              -h, --help        show this help message and exit
            """;

    private static final String BOM_URL = "https://repo1.maven.org/maven2/io/quarkus/platform/quarkus-cxf-bom";
    private static final Path INDEX_ADOC = Path.of("docs/modules/ROOT/pages/release-notes/index.adoc");

    private static final String RELEASE_COLUMN = "Quarkus CXF";
    private static final String DATE_COLUMN = "Release date";
    private static final String PLATFORM_COLUMN = "Quarkus Platform";

    private static final Pattern FINAL_VERSION = Pattern.compile("\\d+(\\.\\d+)*(\\.Final)?");
    private static final Pattern RELEASE = Pattern.compile("\\d+\\.\\d+\\.\\d+");
    /* 3.33.2 | 3.33.2 LTS | xref:release-notes/3.33.2.adoc[3.33.2 LTS] */
    private static final Pattern RELEASE_CELL = Pattern.compile("(?:xref:[^\\[\\]]+\\[)?(" + RELEASE + ")(?: LTS)?\\]?");
    private static final Pattern PERIOD = Pattern.compile("(\\d{1,4})([dwm])");

    /** Orders final versions, such as 3.33.4, 3.33.4.1 or 3.2.0.Final */
    private static final Comparator<String> VERSION_ORDER = Comparator.comparing(UpdatePlatformVersions::versionKey,
            Arrays::compare);

    private static final int MAX_ATTEMPTS = 3;
    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(30))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /** An error to report to the user without a stack trace. */
    private static final class Failure extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int exitCode;

        private Failure(String message, int exitCode) {
            super(message);
            this.exitCode = exitCode;
        }

        private static Failure error(String message) {
            return new Failure(message, 1);
        }

        private static Failure usage(String message) {
            return new Failure(message + "; pass --help to see the usage", 2);
        }
    }

    /** The parsed command line arguments; {@code cutoff} is the oldest Release date selected by {@code --since}. */
    private record Options(List<String> releases, Optional<LocalDate> cutoff, boolean dryRun, boolean help) {
    }

    /** A table row describing a single Quarkus CXF release. */
    private record Row(int lineIndex, String release, Optional<LocalDate> date, String platform) {
    }

    /** The release rows of the table along with the index of the Quarkus Platform column. */
    private record Table(int platformColumn, List<Row> rows) {
    }

    /**
     * Updates the release notes index and prints a report to the standard output.
     * Exits with {@code 1} if the update fails and with {@code 2} if the arguments are invalid.
     *
     * @param args the command line arguments as described in {@link #USAGE}
     * @since 4.0.1
     */
    public static void main(String[] args) {
        try {
            run(parseOptions(args, LocalDate.now()));
        } catch (Failure e) {
            System.err.println("ERROR: " + e.getMessage());
            System.exit(e.exitCode);
        }
    }

    private static void run(Options options) {
        if (options.help()) {
            System.out.print(USAGE);
            return;
        }
        final Path indexAdoc = findIndexAdoc();
        final String[] lines = readLines(indexAdoc);
        final Table table = parseTable(lines);
        final List<Row> selected = select(table.rows(), options);
        if (selected.isEmpty()) {
            System.out.println("No releases selected");
            return;
        }

        final Map<String, String> firstPlatform = firstPlatformByRelease();
        final String oldestManaged = firstPlatform.keySet().stream()
                .filter(release -> FINAL_VERSION.matcher(release).matches())
                .min(VERSION_ORDER)
                .orElseThrow(() -> Failure.error("No quarkus-cxf-bom managing a final Quarkus CXF release found"));

        final List<String> changed = new ArrayList<>();
        final List<String> unavailable = new ArrayList<>();
        final List<String> tooOld = new ArrayList<>();
        for (Row row : selected) {
            final String expected = firstPlatform.getOrDefault(row.release(), "");
            if (expected.isEmpty() && VERSION_ORDER.compare(row.release(), oldestManaged) < 0) {
                tooOld.add(row.release());
                continue;
            }
            if (expected.isEmpty()) {
                unavailable.add(row.release());
            }
            if (!expected.equals(row.platform())) {
                changed.add(row.release() + ": " + orEmptyLabel(row.platform()) + " -> " + orEmptyLabel(expected));
                lines[row.lineIndex()] = withCell(lines[row.lineIndex()], table.platformColumn(), expected);
            }
        }

        if (!changed.isEmpty() && !options.dryRun()) {
            try {
                Files.writeString(indexAdoc, String.join("", lines));
            } catch (IOException e) {
                throw Failure.error("Could not write " + indexAdoc + ": " + e);
            }
        }

        System.out.println("Selected releases: " + selected.size());
        System.out.println((options.dryRun() ? "Would change" : "Changed") + " (" + changed.size()
                + "), format <release>: <old Platform> -> <new Platform>:");
        changed.forEach(change -> System.out.println("  " + change));
        if (!unavailable.isEmpty()) {
            System.out.println("Not available in any final Quarkus Platform release (" + unavailable.size() + "): "
                    + String.join(", ", unavailable));
        }
        if (!tooOld.isEmpty()) {
            System.out.println("Left alone, because older than " + oldestManaged
                    + ", the oldest release managed by any quarkus-cxf-bom (" + tooOld.size() + "): "
                    + String.join(", ", tooOld));
        }
    }

    private static Options parseOptions(String[] args, LocalDate today) {
        final List<String> releases = new ArrayList<>();
        Optional<LocalDate> cutoff = Optional.empty();
        boolean dryRun = false;
        boolean help = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "-h", "--help" -> help = true;
                case "--dry-run" -> dryRun = true;
                case "--since" -> {
                    if (++i == args.length) {
                        throw Failure.usage("--since requires a period, e.g. 6w");
                    }
                    cutoff = Optional.of(cutoffDate(args[i], today));
                }
                default -> {
                    if (!RELEASE.matcher(args[i]).matches()) {
                        throw Failure.usage("Unexpected argument '" + args[i] + "'");
                    }
                    releases.add(args[i]);
                }
            }
        }
        if (!releases.isEmpty() && cutoff.isPresent()) {
            throw Failure.usage("<release> and --since are mutually exclusive");
        }
        return new Options(List.copyOf(releases), cutoff, dryRun, help);
    }

    /** Returns the date lying the given period, such as 10d, 6w or 3m, before {@code today}. */
    private static LocalDate cutoffDate(String period, LocalDate today) {
        final Matcher m = PERIOD.matcher(period);
        if (!m.matches()) {
            throw Failure.usage("Invalid period '" + period + "': expected <number>d, <number>w or <number>m, e.g. 6w");
        }
        final int count = Integer.parseInt(m.group(1));
        return switch (m.group(2)) {
            case "d" -> today.minusDays(count);
            case "w" -> today.minusWeeks(count);
            default -> today.minusMonths(count);
        };
    }

    /** Finds the release notes index in the current directory or in the nearest of its ancestors. */
    private static Path findIndexAdoc() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            final Path candidate = dir.resolve(INDEX_ADOC);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        throw Failure.error("Could not find " + INDEX_ADOC + " in the current directory or any of its ancestors;"
                + " run this program from the Quarkus CXF source tree");
    }

    /** Returns the lines of the given file including their line terminators. */
    private static String[] readLines(Path file) {
        try {
            return Files.readString(file).split("(?<=\n)");
        } catch (IOException e) {
            throw Failure.error("Could not read " + file + ": " + e);
        }
    }

    /** Finds the release table and its rows having a single release version in the first column. */
    private static Table parseTable(String[] lines) {
        final int headerIndex = IntStream.range(0, lines.length)
                .filter(i -> cellsOf(lines[i]).filter(cells -> cells.contains(PLATFORM_COLUMN)).isPresent())
                .findFirst()
                .orElseThrow(() -> Failure.error("No table header containing '" + PLATFORM_COLUMN + "' found"));
        final List<String> header = cellsOf(lines[headerIndex]).orElseThrow();
        final int releaseColumn = header.indexOf(RELEASE_COLUMN);
        final int dateColumn = header.indexOf(DATE_COLUMN);
        if (releaseColumn < 0 || dateColumn < 0) {
            throw Failure.error("Line " + (headerIndex + 1) + ": expected a table header containing '" + RELEASE_COLUMN
                    + "' and '" + DATE_COLUMN + "'");
        }
        final int platformColumn = header.indexOf(PLATFORM_COLUMN);

        final List<Row> rows = new ArrayList<>();
        for (int i = headerIndex + 1; i < lines.length && !lines[i].startsWith("|==="); i++) {
            if (lines[i].isBlank()) {
                continue;
            }
            final int lineNumber = i + 1;
            final List<String> cells = cellsOf(lines[i])
                    .filter(c -> c.size() == header.size())
                    .orElseThrow(() -> Failure.error("Line " + lineNumber + ": expected a single line table row with "
                            + header.size() + " cells"));
            final Matcher release = RELEASE_CELL.matcher(cells.get(releaseColumn));
            if (!release.matches()) {
                continue;
            }
            final Optional<LocalDate> date;
            try {
                date = Optional.of(cells.get(dateColumn)).filter(cell -> !cell.isEmpty()).map(LocalDate::parse);
            } catch (DateTimeParseException e) {
                throw Failure.error("Line " + lineNumber + ": " + e.getMessage());
            }
            rows.add(new Row(i, release.group(1), date, cells.get(platformColumn)));
        }
        return new Table(platformColumn, List.copyOf(rows));
    }

    /** Returns the stripped cells of a single line table row or an empty {@link Optional} if the line is no table row. */
    private static Optional<List<String>> cellsOf(String line) {
        final String body = line.stripTrailing();
        if (!body.startsWith("|") || body.startsWith("|===")) {
            return Optional.empty();
        }
        return Optional.of(Arrays.stream(body.split("\\|", -1)).skip(1).map(String::strip).toList());
    }

    /** Returns the given table row with the content of the given cell replaced. */
    private static String withCell(String line, int column, String value) {
        final String body = line.replaceFirst("[\r\n]+$", "");
        final String eol = line.substring(body.length());
        final String[] parts = body.split("\\|", -1);
        final boolean last = column + 1 == parts.length - 1;
        if (value.isEmpty()) {
            parts[column + 1] = last ? "" : " ";
        } else {
            parts[column + 1] = last ? " " + value : " " + value + " ";
        }
        return String.join("|", parts) + eol;
    }

    private static List<Row> select(List<Row> rows, Options options) {
        if (!options.releases().isEmpty()) {
            final List<String> missing = options.releases().stream()
                    .filter(release -> rows.stream().noneMatch(row -> row.release().equals(release)))
                    .distinct()
                    .sorted(VERSION_ORDER)
                    .toList();
            if (!missing.isEmpty()) {
                throw Failure.error("Not in the release notes table: " + String.join(", ", missing));
            }
            return rows.stream().filter(row -> options.releases().contains(row.release())).toList();
        }
        return options.cutoff()
                .map(cutoff -> rows.stream().filter(row -> row.date().filter(d -> !d.isBefore(cutoff)).isPresent()).toList())
                .orElse(rows);
    }

    private static String orEmptyLabel(String value) {
        return value.isEmpty() ? "(empty)" : value;
    }

    private static int[] versionKey(String version) {
        final String numeric = version.endsWith(".Final") ? version.substring(0, version.length() - ".Final".length())
                : version;
        return Arrays.stream(numeric.split("\\.")).mapToInt(Integer::parseInt).toArray();
    }

    /** Maps each Quarkus CXF version to the lowest final Quarkus Platform version managing it. */
    private static Map<String, String> firstPlatformByRelease() {
        final List<String> platformVersions = finalPlatformVersions();
        final ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            final List<Future<Optional<String>>> releases = platformVersions.stream()
                    .map(platformVersion -> executor.submit(() -> managedQuarkusCxfVersion(platformVersion)))
                    .toList();
            final Map<String, String> result = new HashMap<>();
            for (int i = 0; i < releases.size(); i++) {
                final String platformVersion = platformVersions.get(i);
                releases.get(i).get().ifPresent(release -> result.putIfAbsent(release, platformVersion));
            }
            return Map.copyOf(result);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Failure failure) {
                throw failure;
            }
            throw new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw Failure.error("Interrupted");
        } finally {
            executor.shutdownNow();
        }
    }

    /** Returns the final versions of quarkus-cxf-bom available in Maven Central in ascending order. */
    private static List<String> finalPlatformVersions() {
        final String url = BOM_URL + "/maven-metadata.xml";
        return descendants(parseXml(fetch(url), url), "versioning", "versions", "version")
                .map(version -> version.getTextContent().strip())
                .filter(version -> FINAL_VERSION.matcher(version).matches())
                .sorted(VERSION_ORDER)
                .toList();
    }

    /** Returns the version of io.quarkiverse.cxf:quarkus-cxf managed by the given version of quarkus-cxf-bom. */
    private static Optional<String> managedQuarkusCxfVersion(String platformVersion) {
        final String url = BOM_URL + "/" + platformVersion + "/quarkus-cxf-bom-" + platformVersion + ".pom";
        final Optional<String> result = descendants(parseXml(fetch(url), url), "dependencyManagement", "dependencies",
                "dependency")
                .filter(dependency -> "io.quarkiverse.cxf".equals(childText(dependency, "groupId"))
                        && "quarkus-cxf".equals(childText(dependency, "artifactId")))
                .map(dependency -> childText(dependency, "version"))
                .findFirst();
        if (result.filter(version -> version.isEmpty() || version.contains("${")).isPresent()) {
            throw Failure.error("Unexpected quarkus-cxf version '" + result.get() + "' in " + url);
        }
        return result;
    }

    /** Downloads the given URL, retrying transient failures. */
    private static byte[] fetch(String url) {
        final HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).build();
        String problem = "";
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            try {
                Thread.sleep(attempt * 1000L);
                final HttpResponse<byte[]> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofByteArray());
                if (response.statusCode() == 200) {
                    return response.body();
                }
                problem = "HTTP status " + response.statusCode();
                if (response.statusCode() < 500) {
                    break;
                }
            } catch (IOException e) {
                problem = e.toString();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                problem = "interrupted";
                break;
            }
        }
        throw Failure.error("Could not download " + url + ": " + problem);
    }

    /** Parses the given XML document without namespace awareness and returns its root element. */
    private static Element parseXml(byte[] xml, String url) {
        try {
            final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            final DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(null);
            return builder.parse(new ByteArrayInputStream(xml)).getDocumentElement();
        } catch (ParserConfigurationException | SAXException | IOException e) {
            throw Failure.error("Could not parse " + url + ": " + e);
        }
    }

    /** Returns the elements reachable from {@code root} by descending through child elements having the given names. */
    private static Stream<Element> descendants(Element root, String... path) {
        Stream<Element> result = Stream.of(root);
        for (String name : path) {
            result = result.flatMap(parent -> children(parent, name));
        }
        return result;
    }

    private static Stream<Element> children(Element parent, String name) {
        final NodeList nodes = parent.getChildNodes();
        return IntStream.range(0, nodes.getLength())
                .mapToObj(nodes::item)
                .filter(node -> node instanceof Element && name.equals(node.getNodeName()))
                .map(Element.class::cast);
    }

    private static String childText(Element parent, String name) {
        return children(parent, name).findFirst().map(child -> child.getTextContent().strip()).orElse("");
    }
}
