package fleet.rating;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.hadoop.conf.Configuration;
import org.apache.hadoop.conf.Configured;
import org.apache.hadoop.fs.FileSystem;
import org.apache.hadoop.fs.FileContext;
import org.apache.hadoop.fs.Options;
import org.apache.hadoop.fs.Path;
import org.apache.hadoop.io.LongWritable;
import org.apache.hadoop.io.NullWritable;
import org.apache.hadoop.io.Text;
import org.apache.hadoop.mapreduce.Job;
import org.apache.hadoop.mapreduce.Mapper;
import org.apache.hadoop.mapreduce.Reducer;
import org.apache.hadoop.mapreduce.lib.input.FileInputFormat;
import org.apache.hadoop.mapreduce.lib.input.MultipleInputs;
import org.apache.hadoop.mapreduce.lib.input.TextInputFormat;
import org.apache.hadoop.mapreduce.lib.output.FileOutputFormat;
import org.apache.hadoop.util.Tool;
import org.apache.hadoop.util.ToolRunner;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class DriverSafetyRatingJob extends Configured implements Tool {
    static boolean countsTowardsRating(String status) {
        return "OPEN".equals(status) || "CONFIRMED".equals(status);
    }
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String CUTOFF = "fleet.rating.cutoff";
    private static final String ROSTER = "fleet.rating.roster";
    private static final String RULE_KEY = "fleet.rating.rule";
    private static final String RULE_V1 = "lifetime-decay-v1";
    private static final String RULE_V2 = "lifetime-decay-v2";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HHmmss-SSS", Locale.ROOT);

    public static void main(String[] args) throws Exception {
        System.exit(ToolRunner.run(new Configuration(), new DriverSafetyRatingJob(), args));
    }

    @Override
    public int run(String[] args) throws Exception {
        if (args.length != 2 || !args[0].matches("/(?:[A-Za-z0-9_-]+/)*batches/[0-9-]{10}/"
                + "(?:full|driver-[A-Za-z0-9_~-]+)-[0-9]{6}-[0-9]{3}")
                || !args[1].matches("(?:/[A-Za-z0-9_-]+)+")) {
            throw new IllegalArgumentException("Expected an HDFS rating batch path and archive root");
        }
        Path batch = new Path(args[0]);
        FileSystem fs = batch.getFileSystem(getConf());
        FileContext filesys = FileContext.getFileContext(fs.getUri(), getConf());
        if (!fs.exists(new Path(batch, "ready.ok"))) { throw new IOException("Rating inputs are incomplete"); }
        if (fs.exists(new Path(batch, "outcome.json"))) { return 0; }

        Path root = batch.getParent().getParent().getParent();
        int next = 1;
        Path work;
        do {
            work = new Path(batch, String.format(Locale.ROOT, "attempt-%03d", next++));
        } while (fs.exists(work));
        fs.mkdirs(work);
        String attempt = work.getName();
        String firstId = "-";
        String secondId = "-";
        try {
            JsonNode request = JSON.readTree(single(fs, new Path(batch, "request.json")));
            String batchId = request.path("batchId").asText();
            String rule = request.path("ruleVersion").asText();
            if (!batchId.matches("[a-f0-9-]{36}") || !(RULE_V1.equals(rule) || RULE_V2.equals(rule))) {
                throw new IOException("Invalid rating request");
            }
            LocalDateTime cutoff = time(request, "dataAsOf");
            Path roster = new Path(batch, "roster.tsv");
            Path taskIntervals = new Path(batch, "task-intervals.tsv");
            if (RULE_V2.equals(rule) && !fs.getFileStatus(taskIntervals).isFile()) {
                throw new IOException("Invalid frozen task intervals");
            }
            getConf().set(CUTOFF, cutoff.toString());
            getConf().set(ROSTER, roster.toString());
            getConf().set(RULE_KEY, rule);
            Path latest = new Path(work, "eligible-alerts");
            Path scores = new Path(work, "scores");
            Path manifest = new Path(batch, "manifest.txt");
            Map<Long, String[]> drivers = roster(fs, roster);
            indexBatch(fs, filesys, root, batchId, batch.toString());
            if (!fs.exists(manifest)) {
                List<String> inputs = prepareInputs(fs, root, batch, args[1], drivers);
                publish(fs, batch, "manifest.txt", String.join("\n", inputs));
            }
            List<String> files = lines(fs, manifest);
            files.removeIf(String::isEmpty);
            Job first = job("Fleet safety latest alert revisions", LatestReducer.class);
            first.setMapperClass(AlertMapper.class);
            if (files.isEmpty()) {
                FileInputFormat.addInputPath(first, manifest);
            } else {
                for (String file : files) {
                    if (!file.matches(java.util.regex.Pattern.quote(root + "/alert-input")
                            + "/[A-Za-z0-9_~-]+/[A-Za-z0-9_~-]+/[0-9-]{10}/alerts-[0-9-]+\\.jsonl")) {
                        throw new IOException("Invalid archive filename in manifest");
                    }
                    FileInputFormat.addInputPath(first, new Path(file));
                }
            }
            FileOutputFormat.setOutputPath(first, latest);
            first.submit();
            firstId = applicationId(first);
            replace(fs, filesys, new Path(batch, "stage1-job.txt"), firstId);
            if (!first.waitForCompletion(true)) { throw new IOException("Latest-alert job failed"); }

            Job second = job("Fleet driver lifetime safety rating", RatingReducer.class);
            MultipleInputs.addInputPath(second, roster, TextInputFormat.class, RosterMapper.class);
            MultipleInputs.addInputPath(second, new Path(latest, "part-r-00000"), TextInputFormat.class, ViolationMapper.class);
            if (RULE_V2.equals(rule)) {
                MultipleInputs.addInputPath(second, taskIntervals, TextInputFormat.class, TaskIntervalMapper.class);
            }
            FileOutputFormat.setOutputPath(second, scores);
            second.submit();
            secondId = applicationId(second);
            replace(fs, filesys, new Path(batch, "stage2-job.txt"), secondId);
            if (!second.waitForCompletion(true)) { throw new IOException("Driver-rating job failed"); }
            publishRatings(fs, filesys, root, scores, drivers, cutoff, batchId, rule);
            outcome(fs, batch, "SUCCEEDED", attempt, firstId, secondId, "");
            return 0;
        } catch (Exception ex) {
            outcome(fs, batch, "FAILED", attempt, firstId, secondId, ex.getClass().getSimpleName());
            throw ex;
        }
    }

    private Job job(String name, Class<? extends Reducer> reducer) throws IOException {
        Job job = Job.getInstance(getConf(), name);
        job.setJarByClass(DriverSafetyRatingJob.class);
        job.setMapOutputKeyClass(LongWritable.class);
        job.setMapOutputValueClass(Text.class);
        job.setOutputKeyClass(NullWritable.class);
        job.setOutputValueClass(Text.class);
        job.setReducerClass(reducer);
        job.setNumReduceTasks(1);
        return job;
    }

    public static final class AlertMapper extends Mapper<LongWritable, Text, LongWritable, Text> {
        @Override
        protected void map(LongWritable offset, Text value, Context ctx) throws IOException, InterruptedException {
            // With no archived alerts, the first job reads the empty manifest as its input.
            if (value.getLength() == 0) { return; }
            JsonNode alert = JSON.readTree(value.toString());
            long id = number(alert, "alertId");
            long revision = number(alert, "revision");
            LocalDateTime cutoff = LocalDateTime.parse(ctx.getConfiguration().get(CUTOFF));
            LocalDateTime recorded = time(alert, "recordedAt");
            LocalDateTime captured = time(alert, "capturedAt");
            if (id <= 0 || revision < 0) { throw new IOException("Invalid alert key"); }
            if (!captured.isAfter(cutoff) && (revision == 0 || !recorded.isAfter(cutoff))) {
                ctx.write(new LongWritable(id), value);
            }
        }
    }

    public static final class LatestReducer extends Reducer<LongWritable, Text, NullWritable, Text> {
        private final Map<Long, LocalDateTime> drivers = new HashMap<>();

        @Override
        protected void setup(Context ctx) throws IOException {
            Path roster = new Path(ctx.getConfiguration().get(ROSTER));
            for (String line : lines(roster.getFileSystem(ctx.getConfiguration()), roster)) {
                String[] row = columns(line, 6);
                if (drivers.put(Long.parseLong(row[0]), LocalDateTime.parse(row[1])) != null) {
                    throw new IOException("Duplicate driver in frozen roster");
                }
            }
        }

        @Override
        protected void reduce(LongWritable id, Iterable<Text> revisions, Context ctx)
                throws IOException, InterruptedException {
            JsonNode latest = null;
            long highest = -1;
            boolean conflicting = false;
            for (Text version : revisions) {
                JsonNode alert = JSON.readTree(version.toString());
                long revision = number(alert, "revision");
                if (revision > highest) {
                    latest = alert;
                    highest = revision;
                    conflicting = false;
                } else if (revision == highest && !alert.equals(latest)) {
                    conflicting = true;
                }
            }
            if (conflicting) { throw new IOException("Conflicting latest versions of an alert"); }
            if (latest == null || !countsTowardsRating(latest.path("status").asText())
                    || latest.path("driverId").isNull()) { return; }
            long driver = number(latest, "driverId");
            LocalDateTime captured = time(latest, "capturedAt");
            LocalDateTime registered = drivers.get(driver);
            if (registered == null || captured.isBefore(registered)) { return; }
            String type = latest.path("recordType").asText();
            if ("SMS_ALERT".equals(type) || "BACKLOG".equals(type)) {
                ctx.write(NullWritable.get(), new Text(driver + "\t" + captured + "\t" + type + "\t" + id));
            }
        }
    }

    public static final class RosterMapper extends Mapper<LongWritable, Text, LongWritable, Text> {
        @Override
        protected void map(LongWritable offset, Text line, Context ctx) throws IOException, InterruptedException {
            String[] row = columns(line.toString(), 6);
            if (!"true".equals(row[2]) && !"false".equals(row[2])) { throw new IOException("Invalid roster history"); }
            ctx.write(new LongWritable(Long.parseLong(row[0])), new Text("R\t" + row[2] + "\t" + row[1]));
        }
    }

    public static final class ViolationMapper extends Mapper<LongWritable, Text, LongWritable, Text> {
        @Override
        protected void map(LongWritable offset, Text line, Context ctx) throws IOException, InterruptedException {
            String[] row = columns(line.toString(), 4);
            ctx.write(new LongWritable(Long.parseLong(row[0])), new Text(row[2] + "\t" + row[1]));
        }
    }

    public static final class TaskIntervalMapper extends Mapper<LongWritable, Text, LongWritable, Text> {
        @Override
        protected void map(LongWritable offset, Text line, Context ctx) throws IOException, InterruptedException {
            String[] row = columns(line.toString(), 3);
            long driver = Long.parseLong(row[0]);
            LocalDateTime start = LocalDateTime.parse(row[1]);
            LocalDateTime end = LocalDateTime.parse(row[2]);
            if (driver <= 0 || !start.isBefore(end)) { throw new IOException("Invalid frozen task interval"); }
            ctx.write(new LongWritable(driver), new Text("T\t" + start + "\t" + end));
        }
    }

    public static final class RatingReducer extends Reducer<LongWritable, Text, NullWritable, Text> {
        @Override
        protected void reduce(LongWritable driver, Iterable<Text> values, Context ctx) throws IOException, InterruptedException {
            LocalDateTime cutoff = LocalDateTime.parse(ctx.getConfiguration().get(CUTOFF));
            boolean rewardsEnabled = RULE_V2.equals(ctx.getConfiguration().get(RULE_KEY));
            String history = null;
            LocalDateTime registeredAt = null;
            List<SafeDrivingRewards.TaskInterval> tasks = new ArrayList<>();
            Set<LocalDate> violations = new HashSet<>();
            long count = 0;
            BigDecimal penalty = BigDecimal.ZERO;
            for (Text value : values) {
                String[] row = value.toString().split("\t", -1);
                if ("R".equals(row[0])) {
                    if (history != null) { throw new IOException("Duplicate driver in frozen roster"); }
                    history = row[1];
                    registeredAt = LocalDateTime.parse(row[2]);
                } else if ("T".equals(row[0])) {
                    tasks.add(new SafeDrivingRewards.TaskInterval(LocalDateTime.parse(row[1]), LocalDateTime.parse(row[2])));
                } else {
                    LocalDateTime captured = LocalDateTime.parse(row[1]);
                    if (rewardsEnabled) { violations.add(captured.toLocalDate()); }
                    double days = Duration.between(captured, cutoff).toMillis() / 86_400_000.0;
                    int basis = "SMS_ALERT".equals(row[0]) ? 8 : 2;
                    penalty = penalty.add(BigDecimal.valueOf(basis * StrictMath.pow(0.5, days / 180)));
                    count++;
                }
            }
            if (history == null) { throw new IOException("Violation has no frozen driver"); }
            SafeDrivingRewards.Result reward = rewardsEnabled
                    ? SafeDrivingRewards.calculate(tasks, violations, registeredAt, cutoff.toLocalDate())
                    : new SafeDrivingRewards.Result(0, 0);
            BigDecimal score = SafeDrivingRewards.score(penalty, reward.bonus());
            String row = driver.get() + "\t" + count + "\t" + score + "\t" + level(score.doubleValue()) + "\t" + history;
            if (rewardsEnabled) { row += "\t" + reward.bonus() + "\t" + reward.progress(); }
            ctx.write(NullWritable.get(), new Text(row));
        }
    }

    static String level(double score) {
        if (score >= 95) { return "S"; }
        if (score >= 85) { return "A"; }
        if (score >= 70) { return "B"; }
        if (score >= 60) { return "C"; }
        return "D";
    }

    private static Map<Long, String[]> roster(FileSystem fs, Path file) throws IOException {
        Map<Long, String[]> result = new HashMap<>();
        for (String line : lines(fs, file)) {
            String[] row = columns(line, 6);
            if (!row[3].matches("[A-Za-z0-9_~-]+") || !row[4].matches("[A-Za-z0-9_~-]+")
                    || Long.parseLong(row[5]) < 0 || result.put(Long.parseLong(row[0]), row) != null) {
                throw new IOException("Invalid frozen roster");
            }
        }
        return result;
    }

    private static List<String> prepareInputs(FileSystem fs, Path root, Path batch, String archiveRoot,
                                               Map<Long, String[]> roster) throws IOException {
        LinkedHashSet<String> files = new LinkedHashSet<>();
        for (String path : lines(fs, new Path(batch, "source-manifest.txt"))) {
            if (path.isEmpty()) { continue; }
            if (!path.matches(java.util.regex.Pattern.quote(archiveRoot)
                    + "/date=[0-9]{4}-[0-9]{2}-[0-9]{2}/batch-[a-f0-9-]{36}\\.jsonl")) {
                throw new IOException("Invalid archived input path");
            }
            Path archive = new Path(path);
            String date = archive.getParent().getName().substring(5);
            Map<Long, List<String>> groups = new HashMap<>();
            for (String line : lines(fs, archive)) {
                JsonNode event = JSON.readTree(line);
                if (event.path("driverId").isNull()) { continue; }
                long driver = number(event, "driverId");
                if (roster.containsKey(driver)) {
                    groups.computeIfAbsent(driver, ignored -> new ArrayList<>()).add(line);
                }
            }
            List<Long> orderedDrivers = new ArrayList<>(groups.keySet());
            orderedDrivers.sort(Long::compare);
            for (Long driver : orderedDrivers) {
                String[] owner = roster.get(driver);
                List<String> group = groups.get(driver);
                JsonNode first = JSON.readTree(group.get(0));
                Path directory = new Path(root, "alert-input/" + owner[3] + "/" + owner[4] + "/" + date);
                String name = String.format(Locale.ROOT, "alerts-%s-%08d-%06d.jsonl",
                        TIME.format(time(first, "recordedAt")), number(first, "alertId"), number(first, "revision"));
                fs.mkdirs(directory);
                publish(fs, directory, name, String.join("\n", group));
                files.add(new Path(directory, name).toString());
            }
        }
        return new ArrayList<>(files);
    }

    private static void publishRatings(FileSystem fs, FileContext context, Path root, Path scores,
                                       Map<Long, String[]> roster, LocalDateTime cutoff, String batchId, String rule)
            throws IOException {
        boolean rewardsEnabled = RULE_V2.equals(rule);
        Map<Long, String[]> results = new HashMap<>();
        for (String line : lines(fs, new Path(scores, "part-r-00000"))) {
            String[] row = columns(line, rewardsEnabled ? 7 : 5);
            long driver = Long.parseLong(row[0]);
            double score = Double.parseDouble(row[2]);
            if (!roster.containsKey(driver) || results.put(driver, row) != null || !row[2].matches("[0-9]{1,3}\\.[0-9]")
                    || score > 100 || Long.parseLong(row[1]) < 0 || !level(score).equals(row[3])
                    || !roster.get(driver)[2].equals(row[4])) {
                throw new IOException("Invalid driver rating output");
            }
            if (rewardsEnabled) { validateReward(row); }
        }
        if (results.size() != roster.size()) { throw new IOException("Rating output does not match roster"); }
        String publishedAt = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).toString();
        for (Map.Entry<Long, String[]> result : results.entrySet()) {
            long driver = result.getKey();
            String[] owner = roster.get(driver);
            String[] row = result.getValue();
            String directory = "drivers/" + owner[3] + "/" + owner[4];
            String filename = "rating-" + TIME.format(cutoff) + ".json";
            String relative = directory + "/history/" + cutoff.toLocalDate() + "/" + filename;
            Path history = new Path(root, relative);
            Path current = new Path(root, directory + "/current.json");
            long inputVersion = Long.parseLong(owner[5]);
            if (!fs.exists(history)) {
                ObjectNode document = JSON.createObjectNode();
                document.put("driverId", driver).put("fleetNo", decoded(owner[3])).put("username", decoded(owner[4]))
                        .put("batchId", batchId).put("score", new BigDecimal(row[2])).put("level", row[3])
                        .put("dataAsOf", cutoff.toString()).put("publishedAt", publishedAt)
                        .put("hasDrivingHistory", Boolean.parseBoolean(row[4])).put("eventCount", Long.parseLong(row[1]))
                        .put("inputVersion", inputVersion).put("ruleVersion", rule).put("historyPath", relative);
                if (rewardsEnabled) {
                    document.put("safeDrivingBonus", Integer.parseInt(row[5]))
                            .put("safeDrivingProgress", Integer.parseInt(row[6]));
                }
                fs.mkdirs(history.getParent());
                publish(fs, history.getParent(), filename, JSON.writeValueAsString(document));
            }
            String content = single(fs, history);
            JsonNode document = JSON.readTree(content);
            if (!batchId.equals(document.path("batchId").asText()) || number(document, "driverId") != driver
                    || !rule.equals(document.path("ruleVersion").asText())) {
                throw new IOException("Rating history filename collision");
            }
            if (fs.exists(current)) {
                JsonNode previous = JSON.readTree(single(fs, current));
                if (number(previous, "driverId") == driver) {
                    long priorVersion = number(previous, "inputVersion");
                    if ((!rewardsEnabled && RULE_V2.equals(previous.path("ruleVersion").asText()))
                            || priorVersion > inputVersion
                            || (priorVersion == inputVersion && !cutoff.isAfter(time(previous, "dataAsOf")))) {
                        continue;
                    }
                }
            }
            replace(fs, context, current, content);
        }
    }

    private static void validateReward(String[] row) throws IOException {
        int bonus = Integer.parseInt(row[5]);
        int progress = Integer.parseInt(row[6]);
        if (bonus < 0 || bonus > SafeDrivingRewards.MAX_BONUS || bonus % SafeDrivingRewards.POINTS_PER_REWARD != 0
                || progress < 0 || progress >= SafeDrivingRewards.DAYS_PER_REWARD) {
            throw new IOException("Invalid safe-driving reward output");
        }
    }

    private static String decoded(String component) {
        return component.startsWith("~")
                ? new String(Base64.getUrlDecoder().decode(component.substring(1)), StandardCharsets.UTF_8) : component;
    }

    private static void indexBatch(FileSystem fs, FileContext context, Path root, String id, String path)
            throws IOException {
        Path index = new Path(root, "batch-index.json");
        ObjectNode entries = fs.exists(index) ? (ObjectNode) JSON.readTree(single(fs, index)) : JSON.createObjectNode();
        if (!entries.has(id)) {
            entries.put(id, path);
            replace(fs, context, index, JSON.writeValueAsString(entries));
        }
    }

    private static void outcome(FileSystem fs, Path batch, String state, String attempt, String first,
                                String second, String error) throws IOException {
        ObjectNode record = JSON.createObjectNode().put("status", state).put("attempt", attempt)
                .put("stage1ApplicationId", first).put("stage2ApplicationId", second).put("error", error);
        publish(fs, batch, "outcome.json", JSON.writeValueAsString(record));
    }

    private static void replace(FileSystem fs, FileContext context, Path destination, String text) throws IOException {
        Path tmp = new Path(destination.getParent(), "." + destination.getName() + "-" + UUID.randomUUID());
        try {
            try (org.apache.hadoop.fs.FSDataOutputStream out = fs.create(tmp, false)) {
                out.write((text + "\n").getBytes(StandardCharsets.UTF_8));
            }
            context.rename(fs.makeQualified(tmp), fs.makeQualified(destination), Options.Rename.OVERWRITE);
        } finally {
            fs.delete(tmp, false);
        }
    }

    private static String applicationId(Job job) {
        return job.getJobID().toString().replaceFirst("^job_", "application_");
    }

    private static long number(JsonNode node, String field) throws IOException {
        JsonNode value = node.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong()) { throw new IOException("Invalid number: " + field); }
        return value.longValue();
    }

    private static LocalDateTime time(JsonNode node, String field) throws IOException {
        JsonNode value = node.path(field);
        if (!value.isTextual()) { throw new IOException("Invalid timestamp: " + field); }
        return LocalDateTime.parse(value.textValue());
    }

    private static String[] columns(String line, int count) throws IOException {
        String[] row = line.split("\t", -1);
        if (row.length != count) { throw new IOException("Invalid tab-delimited rating input"); }
        return row;
    }

    private static List<String> lines(FileSystem fs, Path path) throws IOException {
        List<String> lines = new ArrayList<>();
        try (BufferedReader input = new BufferedReader(new InputStreamReader(fs.open(path), StandardCharsets.UTF_8))) {
            for (String line; (line = input.readLine()) != null;) { lines.add(line); }
        }
        return lines;
    }

    private static String single(FileSystem fs, Path path) throws IOException {
        List<String> content = lines(fs, path);
        if (content.size() != 1) { throw new IOException("Invalid cutoff"); }
        return content.get(0);
    }

    private static void publish(FileSystem fs, Path batch, String file, String text) throws IOException {
        Path tmp = new Path(batch, "." + file + "-" + UUID.randomUUID());
        Path dest = new Path(batch, file);
        if (fs.exists(dest)) {
            String existing = String.join("\n", lines(fs, dest));
            if (!existing.equals(text)) { throw new IOException("Conflicting HDFS rating file " + file); }
            return;
        }
        try {
            try (org.apache.hadoop.fs.FSDataOutputStream out = fs.create(tmp, false)) {
                out.write((text + "\n").getBytes(StandardCharsets.UTF_8));
            }
            if (!fs.rename(tmp, dest)) { throw new IOException("Cannot publish " + file); }
        } finally {
            fs.delete(tmp, false);
        }
    }
}
