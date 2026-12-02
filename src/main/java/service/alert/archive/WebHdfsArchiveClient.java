package service.alert.archive;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@Component
@ConditionalOnExpression("${alert.archive.enabled:false} || ${video.evidence.enabled:false} || ${driver-safety-rating.enabled:false}")
public class WebHdfsArchiveClient {
    private static final Duration IO_TIMEOUT = Duration.ofSeconds(8);
    private static final String REST_PREFIX = "/webhdfs/v1";
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(IO_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json;
    private final URI nameNode;
    private final String user;
    private final String baseDirectory;
    private final Map<String, String> datanodes;
    private final int datanodePort;

    public WebHdfsArchiveClient(AlertArchiveProperties properties, ObjectMapper json) {
        this.json = json;
        nameNode = properties.getWebhdfsUri();
        user = properties.getUser();
        baseDirectory = properties.getDirectory();
        datanodePort = properties.getDatanodePort();
        if (nameNode == null || nameNode.getHost() == null
                || !("http".equals(nameNode.getScheme()) || "https".equals(nameNode.getScheme()))
                || nameNode.getPort() < 1 || nameNode.getRawUserInfo() != null || nameNode.getRawQuery() != null
                || nameNode.getRawFragment() != null
                || !("".equals(nameNode.getPath()) || "/".equals(nameNode.getPath()))) {
            throw new IllegalArgumentException("请配置 WebHDFS NameNode 的 HTTP(S) 主机和端口");
        }
        if (user == null || !user.matches("[A-Za-z0-9_.-]{1,64}")
                || baseDirectory == null || !baseDirectory.matches("(?:/[A-Za-z0-9_-]+)+")) {
            throw new IllegalArgumentException("WebHDFS 账号或归档目录无效");
        }
        if (datanodePort < 1 || datanodePort > 65535 || properties.getDatanodes().isEmpty()
                || properties.getDatanodes().entrySet().stream()
                        .anyMatch(entry -> !validHost(entry.getKey()) || !validHost(entry.getValue()))) {
            throw new IllegalArgumentException("请配置 WebHDFS DataNode 主机映射和端口");
        }
        datanodes = properties.getDatanodes().entrySet().stream().collect(Collectors.toUnmodifiableMap(
                entry -> entry.getKey().toLowerCase(Locale.ROOT),
                entry -> entry.getValue().toLowerCase(Locale.ROOT)));
    }

    public void publish(AlertArchiveQueue.Lease lease, byte[] payload) throws IOException, InterruptedException {
        var batch = lease.batch();
        String directory = baseDirectory + "/date=" + batch.partitionDate();
        publishFile(directory, "batch-" + batch.id() + ".jsonl", lease.token(), payload);
    }

    public void publishAlertBundle(AlertBundlePath path, ArchiveEvent event, String token, byte[] revision)
            throws IOException, InterruptedException {
        var metadata = json.createObjectNode();
        metadata.put("alertId", event.alertId());
        metadata.put("recognitionId", event.recognitionId());
        metadata.put("fleetId", event.fleetId());
        metadata.put("driverId", event.driverId());
        metadata.put("vehicleId", event.vehicleId());
        metadata.put("cameraId", event.cameraId());
        metadata.put("capturedAt", event.capturedAt().toString());
        publishFile(path.directory(), "alert.json", token, json.writeValueAsBytes(metadata));
        publishFile(path.directory() + "/revisions", path.revision(event.revision()), token, revision);
    }

    public void publishBundleVideo(AlertBundlePath path, String token, byte[] payload)
            throws IOException, InterruptedException {
        publishFile(path.directory(), "evidence.mp4", token, payload);
    }

    public byte[] readBundleVideo(AlertBundlePath path, int size) throws IOException, InterruptedException {
        return readBundleVideo(path.directory(), size);
    }

    public byte[] readNumericBundleVideo(AlertBundlePath path, int size) throws IOException, InterruptedException {
        return path.directory().equals(path.legacyDirectory()) ? null : readBundleVideo(path.legacyDirectory(), size);
    }

    private byte[] readBundleVideo(String directory, int size) throws IOException, InterruptedException {
        var bytes = readBundleFile(directory + "/evidence.mp4", size);
        if (bytes != null && bytes.length != size) { throw new IOException("视频证据长度不一致"); }
        return bytes;
    }

    public void publishBundleFrame(AlertBundlePath path, int offset, String token, byte[] payload)
            throws IOException, InterruptedException {
        publishFile(path.directory() + "/keyframes", AlertBundlePath.frameFile(offset), token, payload);
    }

    public byte[] readBundleFrame(AlertBundlePath path, int offset) throws IOException, InterruptedException {
        return readBundleFile(path.directory() + "/keyframes/" + AlertBundlePath.frameFile(offset), 1024 * 1024);
    }

    public byte[] readNumericBundleFrame(AlertBundlePath path, int offset) throws IOException, InterruptedException {
        if (path.directory().equals(path.legacyDirectory())) { return null; }
        return readBundleFile(path.legacyDirectory() + "/keyframes/" + AlertBundlePath.frameFile(offset), 1024 * 1024);
    }

    public void publishBundleManifest(AlertBundlePath path, String token, byte[] payload)
            throws IOException, InterruptedException {
        publishFile(path.directory(), "evidence.json", token, payload);
    }

    private byte[] readBundleFile(String path, int maxSize) throws IOException, InterruptedException {
        var status = requestToNameNode("GET", path, "GETFILESTATUS");
        if (status.statusCode() == 404) { return null; }
        requireStatus(status.statusCode(), 200, "GETFILESTATUS");
        var info = json.readTree(status.body()).path("FileStatus");
        long size = info.path("length").asLong(-1);
        if (size <= 0 || size > maxSize || !"FILE".equals(info.path("type").asText())) {
            throw new IOException("证据文件状态或长度无效");
        }
        return readFile(path, (int) size);
    }

    public byte[] readAlertBatch(String id, LocalDate date) throws IOException, InterruptedException {
        if (!id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
            throw new IllegalArgumentException("无效的告警归档批次");
        }
        String path = baseDirectory + "/date=" + date + "/batch-" + id + ".jsonl";
        var status = requestToNameNode("GET", path, "GETFILESTATUS");
        requireStatus(status.statusCode(), 200, "GETFILESTATUS");
        var info = json.readTree(status.body()).path("FileStatus");
        long size = info.path("length").asLong(-1);
        if (size < 1 || size > 1024 * 1024 || !"FILE".equals(info.path("type").asText())) {
            throw new IOException("告警归档文件状态或长度无效");
        }
        return readFile(path, (int) size);
    }

    public void publishEvidence(String root, long alertId, LocalDate date, String token, byte[] payload)
            throws IOException, InterruptedException {
        publishFile(evidenceDirectory(root, alertId, date), "clip.mp4", token, payload);
    }

    public byte[] readEvidence(String root, long alertId, LocalDate date, int expectedSize)
            throws IOException, InterruptedException {
        String path = evidenceDirectory(root, alertId, date) + "/clip.mp4";
        return readFile(path, expectedSize);
    }

    public byte[] readLegacyEvidenceIfPresent(String root, long alertId, LocalDate date, int size)
            throws IOException, InterruptedException {
        var bytes = readBundleFile(evidenceDirectory(root, alertId, date) + "/clip.mp4", size);
        if (bytes != null && bytes.length != size) { throw new IOException("原视频证据长度不一致"); }
        return bytes;
    }

    private String evidenceDirectory(String root, long alertId, LocalDate date) {
        if (root == null || !root.matches("(?:/[A-Za-z0-9_-]+)+") || alertId <= 0) {
            throw new IllegalArgumentException("HDFS 视频证据目录无效");
        }
        return root + "/date=" + date + "/alert-" + alertId;
    }

    public void publishRatingInput(String root, String batchId, String file, byte[] payload)
            throws IOException, InterruptedException {
        if (!file.matches("cutoff\\.txt|manifest\\.txt|roster\\.tsv|ready\\.ok")) {
            throw new IllegalArgumentException("无效的评级输入文件");
        }
        publishFile(ratingBatch(root, batchId), file, UUID.randomUUID().toString(), payload);
    }

    public byte[] readRatingFile(String root, String batchId, String file, int maxLength)
            throws IOException, InterruptedException {
        if (!file.matches("outcome\\.tsv|stage[12]-job\\.txt|attempts/[a-f0-9-]{36}/scores/part-r-00000")) {
            throw new IllegalArgumentException("无效的评级结果文件");
        }
        String path = ratingBatch(root, batchId) + "/" + file;
        var status = requestToNameNode("GET", path, "GETFILESTATUS");
        if (status.statusCode() == 404) { return null; }
        requireStatus(status.statusCode(), 200, "GETFILESTATUS");
        var info = json.readTree(status.body()).path("FileStatus");
        long size = info.path("length").asLong(-1);
        if (size < 0 || size > maxLength || !"FILE".equals(info.path("type").asText())) {
            throw new IllegalArgumentException("评级结果文件状态或长度无效");
        }
        return size == 0 ? new byte[0] : readFile(path, (int) size);
    }

    private String ratingBatch(String root, String batchId) {
        if (root == null || !root.matches("(?:/[A-Za-z0-9_-]+)+") || !batchId.matches("[a-f0-9-]{36}")) {
            throw new IllegalArgumentException("评级批次 HDFS 路径无效");
        }
        return root + "/batches/" + batchId;
    }

    private void publishFile(String directory, String fileName, String token, byte[] payload)
            throws IOException, InterruptedException {
        String finalPath = directory + "/" + fileName;
        if (verifyIfPresent(finalPath, payload)) { return; }
        if (!booleanResult(requestToNameNode("PUT", directory, "MKDIRS&permission=750"), "MKDIRS")) {
            throw new IOException("WebHDFS 归档分区创建失败");
        }

        String tempPath = directory + "/." + fileName + "-" + token + ".tmp";
        try {
            var location = dataNode(requestToNameNode("PUT", tempPath, "CREATE&overwrite=false&permission=640"), tempPath);
            var upload = HttpRequest.newBuilder(location).timeout(IO_TIMEOUT)
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(payload)).build();
            requireStatus(client.send(upload, HttpResponse.BodyHandlers.discarding()).statusCode(), 201, "CREATE");
            var rename = requestToNameNode("PUT", tempPath, "RENAME&destination=" + encode(finalPath));
            if (!booleanResult(rename, "RENAME") && !verifyIfPresent(finalPath, payload)) {
                throw new IOException("WebHDFS 归档文件发布失败");
            }
        } finally {
            removeTemporary(tempPath);
        }
    }

    private boolean verifyIfPresent(String path, byte[] payload) throws IOException, InterruptedException {
        var status = requestToNameNode("GET", path, "GETFILESTATUS");
        if (status.statusCode() == 404) { return false; }
        requireStatus(status.statusCode(), 200, "GETFILESTATUS");
        var info = json.readTree(status.body()).path("FileStatus");
        long length = info.path("length").asLong(-1);
        boolean jsonDocument = path.endsWith(".json") || path.endsWith(".jsonl");
        if (!"FILE".equals(info.path("type").asText()) || length < 0
                || (length != payload.length && (!jsonDocument || length > Math.max(payload.length * 4L, 4L * 1024 * 1024)))) {
            throw new IOException("HDFS 同名归档文件类型或长度不一致");
        }
        byte[] existing = length == 0 ? new byte[0] : readFile(path, (int) length);
        if (!Arrays.equals(existing, payload) && (!jsonDocument || !sameJson(path, existing, payload))) {
            throw new IOException("HDFS 同名归档文件内容不一致");
        }
        return true;
    }

    private boolean sameJson(String path, byte[] existing, byte[] payload) throws IOException {
        var reader = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        if (path.endsWith(".json")) {
            return Objects.equals(reader.readTree(existing), reader.readTree(payload));
        }
        var previous = new String(existing, StandardCharsets.UTF_8).lines().toList();
        var next = new String(payload, StandardCharsets.UTF_8).lines().toList();
        if (previous.size() != next.size()) { return false; }
        for (int i = 0; i < previous.size(); i++) {
            if (!Objects.equals(reader.readTree(previous.get(i)), reader.readTree(next.get(i)))) { return false; }
        }
        return true;
    }

    private byte[] readFile(String path, int expectedSize) throws IOException, InterruptedException {
        var location = dataNode(requestToNameNode("GET", path, "OPEN&length=" + (expectedSize + 1)), path);
        var read = HttpRequest.newBuilder(location).timeout(IO_TIMEOUT).GET().build();
        var response = client.send(read, HttpResponse.BodyHandlers.ofByteArray());
        requireStatus(response.statusCode(), 200, "OPEN");
        if (response.body().length != expectedSize) {
            throw new IOException("HDFS 文件内容长度不一致");
        }
        return response.body();
    }

    private HttpResponse<byte[]> requestToNameNode(String method, String path, String query)
            throws IOException, InterruptedException {
        URI uri;
        try {
            String encodedPath = new URI(null, null, REST_PREFIX + path, null).toASCIIString();
            uri = nameNode.resolve(encodedPath + "?op=" + query + "&user.name=" + encode(user));
        } catch (URISyntaxException ex) {
            throw new IOException("HDFS 归档路径无效", ex);
        }
        var request = HttpRequest.newBuilder(uri).timeout(IO_TIMEOUT)
                .method(method, HttpRequest.BodyPublishers.noBody()).build();
        return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private URI dataNode(HttpResponse<byte[]> response, String path) throws IOException {
        requireStatus(response.statusCode(), 307, "DataNode redirect");
        URI target;
        try {
            target = URI.create(response.headers().firstValue("Location").orElseThrow());
        } catch (RuntimeException exception) {
            throw new IOException("WebHDFS 缺少有效的 DataNode 地址", exception);
        }
        if (target.getHost() == null || !nameNode.getScheme().equals(target.getScheme())
                || target.getPort() != datanodePort || target.getRawUserInfo() != null
                || target.getRawFragment() != null || !Objects.equals(target.getPath(), REST_PREFIX + path)
                || target.getRawQuery() == null) {
            throw new IOException("WebHDFS 返回不受信任的 DataNode 地址");
        }
        String host = target.getHost().toLowerCase(Locale.ROOT);
        String address = datanodes.get(host);
        if (address == null && datanodes.containsValue(host)) { address = host; }
        if (address == null) { throw new IOException("WebHDFS DataNode 不在配置映射中"); }
        // 只替换已经验证的目标主机，保留服务端创建的操作参数。
        return URI.create(target.getScheme() + "://" + address + ":" + datanodePort
                + target.getRawPath() + "?" + target.getRawQuery());
    }

    private boolean booleanResult(HttpResponse<byte[]> response, String operation) throws IOException {
        requireStatus(response.statusCode(), 200, operation);
        return json.readTree(response.body()).path("boolean").asBoolean();
    }

    private void removeTemporary(String path) {
        try {
            requestToNameNode("DELETE", path, "DELETE&recursive=false");
        } catch (IOException exception) {
            log.warn("清理 HDFS 临时归档文件失败，异常类型={}", exception.getClass().getSimpleName());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean validHost(String host) { return host != null && host.matches("[A-Za-z0-9.-]+"); }

    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }

    private static void requireStatus(int status, int expected, String operation) throws IOException {
        if (status != expected) { throw new IOException("WebHDFS " + operation + " 返回 HTTP " + status); }
    }
}
