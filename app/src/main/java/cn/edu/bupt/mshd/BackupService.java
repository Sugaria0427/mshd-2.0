package cn.edu.bupt.mshd;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Statement;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class BackupService {
    private static final Logger LOG = LoggerFactory.getLogger(BackupService.class);
    private static final DateTimeFormatter FOLDER_FMT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
    private static final String SCHEMA_VERSION = "MSHD-2.0-V3";

    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;
    private final DeliverySettings settings;
    private final AuditService audit;
    private final CourseAuth auth;
    private final Path backupRoot;
    private final String displayBackupDir;
    private final Object backupLock = new Object();

    BackupService(JdbcTemplate db, PlatformTransactionManager manager, ObjectMapper json,
                  DeliverySettings settings, AuditService audit,
                  @Value("${mshd.backup-dir:./backups}") String backupDir, CourseAuth auth) {
        this.db = db;
        this.transactions = new TransactionTemplate(manager);
        this.transactions.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.json = json;
        this.settings = settings;
        this.audit = audit;
        this.auth = auth;
        Path raw = Path.of(backupDir);
        this.backupRoot = raw.toAbsolutePath().normalize();
        this.displayBackupDir = raw.isAbsolute()
                ? "./" + (this.backupRoot.getFileName() == null ? "backups" : this.backupRoot.getFileName().toString())
                : backupDir;
    }

    @Scheduled(
            fixedDelayString = "${mshd.backup-delay-ms:900000}",
            initialDelayString = "${mshd.backup-initial-delay-ms:900000}"
    )
    public void runScheduledBackup() {
        try {
            createBackup("scheduler", "SCHEDULED", "计划全量备份");
        } catch (RuntimeException e) {
            LOG.error("Scheduled backup failed; previous successful backups remain intact", e);
        }
    }

    Map<String, Object> createBackup(String actor, String backupType, String note) {
        synchronized (backupLock) {
            OffsetDateTime startedAt = DeliverySettings.now();
            String safeNote = note == null ? "" : note.strip();
            if (safeNote.length() > 160) {
                throw ApiProblem.invalid("备份备注不能超过 160 字符");
            }
            long jobId = insertBackupJob(backupType, actor, startedAt, backupRoot.toString());
            String folderName = "backup-" + jobId + "-" + startedAt.format(FOLDER_FMT);
            Path targetDir = backupRoot.resolve(folderName).normalize();
            db.update("UPDATE backup_job SET location = ? WHERE backup_id = ?", targetDir.toString(), jobId);

            try {
                if (Files.exists(backupRoot) && !Files.isDirectory(backupRoot)) {
                    throw new IOException("备份根路径不是有效目录：" + backupRoot);
                }
                Files.createDirectories(targetDir.resolve("media"));

                SnapshotData snap = transactions.execute(status -> readSnapshot());
                byte[] snapshotBytes = json.writerWithDefaultPrettyPrinter()
                        .writeValueAsBytes(snap.tables());
                Path snapshotFile = targetDir.resolve("snapshot.json");
                Files.write(snapshotFile, snapshotBytes);
                String snapshotSha = sha256(snapshotBytes);

                long totalBytes = snapshotBytes.length;
                List<Map<String, Object>> mediaManifest = new ArrayList<>();
                Map<Long, String> mediaHashes = new TreeMap<>();
                for (MediaRow media : snap.mediaRows()) {
                    String relPath = "media/" + media.versionId() + ".bin";
                    Path dest = targetDir.resolve(relPath);
                    Files.write(dest, media.content());
                    String fileSha = sha256(media.content());
                    mediaHashes.put(media.versionId(), fileSha);
                    totalBytes += media.content().length;

                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("version_id", media.versionId());
                    entry.put("file_name", media.fileName());
                    entry.put("mime_type", media.mimeType());
                    entry.put("size_bytes", media.content().length);
                    entry.put("sha256", fileSha);
                    entry.put("relative_path", relPath);
                    mediaManifest.add(entry);
                }

                Map<String, Object> tableSummary = new LinkedHashMap<>();
                for (var entry : snap.tables().entrySet()) {
                    byte[] tableBytes = json.writeValueAsBytes(entry.getValue());
                    tableSummary.put(entry.getKey(), Map.of(
                            "row_count", entry.getValue().size(),
                            "sha256", sha256(tableBytes)));
                }

                String bundleChecksum = computeBundleChecksum(snapshotSha, mediaHashes);
                OffsetDateTime finishedAt = DeliverySettings.now();
                Map<String, Object> manifest = new LinkedHashMap<>();
                manifest.put("backup_id", jobId);
                manifest.put("schema_version", SCHEMA_VERSION);
                manifest.put("backup_type", backupType);
                manifest.put("actor", actor);
                manifest.put("note", safeNote);
                manifest.put("created_at", finishedAt.toString());
                manifest.put("snapshot_sha256", snapshotSha);
                manifest.put("bundle_sha256", bundleChecksum);
                manifest.put("tables", tableSummary);
                manifest.put("media_files", mediaManifest);

                byte[] manifestBytes = json.writerWithDefaultPrettyPrinter().writeValueAsBytes(manifest);
                Files.write(targetDir.resolve("manifest.json"), manifestBytes);
                totalBytes += manifestBytes.length;

                int recordCount = snap.tables().get("disaster_record").size();
                int versionCount = snap.tables().get("record_version").size();
                int mediaCount = mediaManifest.size();
                db.update("""
                        UPDATE backup_job
                        SET finished_at = ?, checksum = ?, record_count = ?, version_count = ?,
                            media_count = ?, size_bytes = ?, status = 'SUCCESS', manifest = ?
                        WHERE backup_id = ?
                        """, finishedAt, bundleChecksum, recordCount, versionCount,
                        mediaCount, totalBytes, settings.encode(manifest), jobId);

                audit.record(actor, "BACKUP_CREATE", Long.toString(jobId), null, "SUCCESS",
                        Map.of("backup_type", backupType, "record_count", recordCount,
                                "version_count", versionCount, "media_count", mediaCount,
                                "checksum", bundleChecksum));
                return findBackupJob(jobId);
            } catch (IOException | RuntimeException e) {
                String errMsg = truncate(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), 240);
                db.update("UPDATE backup_job SET finished_at = ?, status = 'FAILED', error_msg = ? WHERE backup_id = ?",
                        DeliverySettings.now(), errMsg, jobId);
                cleanupQuietly(targetDir);
                audit.record(actor, "BACKUP_FAILED", Long.toString(jobId), null, "FAILED",
                        Map.of("backup_type", backupType, "error", errMsg));
                throw new ApiProblem(HttpStatus.INTERNAL_SERVER_ERROR, "BACKUP_FAILED",
                        "备份执行失败（已保留最后一次成功备份）：" + errMsg);
            }
        }
    }

    Map<String, Object> listBackups() {
        var jobs = db.query("""
                SELECT backup_id, backup_type, actor, started_at, finished_at, location, checksum,
                       record_count, version_count, media_count, size_bytes, status, error_msg
                FROM backup_job ORDER BY backup_id DESC LIMIT 50
                """, (r, n) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("backup_id", r.getLong(1));
            row.put("backup_type", r.getString(2));
            row.put("actor", r.getString(3));
            row.put("started_at", formatOffset(r.getObject(4, OffsetDateTime.class)));
            row.put("finished_at", formatOffset(r.getObject(5, OffsetDateTime.class)));
            row.put("location", r.getString(6));
            row.put("checksum", r.getString(7));
            row.put("record_count", r.getInt(8));
            row.put("version_count", r.getInt(9));
            row.put("media_count", r.getInt(10));
            row.put("size_bytes", r.getLong(11));
            row.put("status", r.getString(12));
            row.put("error_msg", r.getString(13));
            return row;
        });

        Map<String, Object> lastSuccess = jobs.stream()
                .filter(j -> "SUCCESS".equals(j.get("status")))
                .findFirst().orElse(null);
        Long latestRpoSeconds = null;
        if (lastSuccess != null && lastSuccess.get("finished_at") != null) {
            OffsetDateTime finished = OffsetDateTime.parse((String) lastSuccess.get("finished_at"));
            latestRpoSeconds = Math.max(0L, Duration.between(finished, DeliverySettings.now()).getSeconds());
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("backup_dir", displayBackupDir);
        out.put("rpo_target_seconds", 900);
        out.put("rto_target_seconds", 7200);
        out.put("latest_rpo_seconds", latestRpoSeconds);
        out.put("last_successful_backup", lastSuccess);
        out.put("backups", jobs);
        return out;
    }

    List<Map<String, Object>> listRestores() {
        return db.query("""
                SELECT restore_id, backup_id, actor, recovery_point, started_at, finished_at,
                       rpo_seconds, rto_ms, verify_result, status, diff_report
                FROM restore_job ORDER BY restore_id DESC LIMIT 50
                """, (r, n) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("restore_id", r.getLong(1));
            row.put("backup_id", r.getLong(2));
            row.put("actor", r.getString(3));
            row.put("recovery_point", formatOffset(r.getObject(4, OffsetDateTime.class)));
            row.put("started_at", formatOffset(r.getObject(5, OffsetDateTime.class)));
            row.put("finished_at", formatOffset(r.getObject(6, OffsetDateTime.class)));
            row.put("rpo_seconds", r.getObject(7));
            row.put("rto_ms", r.getObject(8));
            row.put("verify_result", r.getString(9));
            row.put("status", r.getString(10));
            String diff = r.getString(11);
            row.put("diff_report", diff == null ? List.of() : settings.document(diff));
            return row;
        });
    }

    Map<String, Object> verify(String actor, long backupId) {
        VerificationReport report = inspectBackup(backupId);
        audit.record(actor, "BACKUP_VERIFY", Long.toString(backupId), null,
                report.verified() ? "SUCCESS" : "FAILED",
                Map.of("verified", report.verified(), "diff_count", report.diffs().size()));
        return report.toResponse();
    }

    RestoreOutcome restore(String actor, long backupId) {
        synchronized (backupLock) {
            BackupJobRow job = loadBackupJobRow(backupId);
            if (!"SUCCESS".equals(job.status())) {
                throw RecordWorkflow.conflict("仅允许从状态为 SUCCESS 的备份执行恢复");
            }
            OffsetDateTime startedAt = DeliverySettings.now();
            long nanoStart = System.nanoTime();
            OffsetDateTime recoveryPoint = job.finishedAt();
            long rpoSeconds = recoveryPoint == null ? 0L
                    : Math.max(0L, Duration.between(recoveryPoint, startedAt).getSeconds());

            VerificationReport preCheck = inspectBackup(backupId);
            if (!preCheck.verified()) {
                long rtoMs = Math.max(1L, (System.nanoTime() - nanoStart) / 1_000_000L);
                long restoreId = insertRestoreJob(backupId, actor, recoveryPoint, startedAt,
                        DeliverySettings.now(), rpoSeconds, rtoMs, "FAILED", "ABORTED",
                        settings.encode(preCheck.diffs()));
                audit.record(actor, "RESTORE_FAILED", Long.toString(backupId), null, "FAILED",
                        Map.of("restore_id", restoreId, "diff_count", preCheck.diffs().size()));
                return new RestoreOutcome(false, findRestoreJob(restoreId));
            }

            IdentityReset reset;
            try {
                reset = transactions.execute(status -> {
                    IdentityReset nextIds = applySnapshot(preCheck);
                    List<Map<String, Object>> postDiffs = verifyDatabaseAgainstManifest(preCheck.manifest());
                    if (!postDiffs.isEmpty()) {
                        throw new RestoreVerificationException(postDiffs);
                    }
                    auth.ensureBootstrapAccount();
                    return nextIds;
                });
            } catch (RuntimeException e) {
                long rtoMs = Math.max(1L, (System.nanoTime() - nanoStart) / 1_000_000L);
                List<Map<String, Object>> errDiff = e instanceof RestoreVerificationException verification
                        ? verification.diffs()
                        : List.of(diff("RESTORE", "transaction", "COMMITTED",
                        "ROLLED_BACK", e.getMessage() == null ? "恢复事务回滚" : e.getMessage()));
                long restoreId = insertRestoreJob(backupId, actor, recoveryPoint, startedAt,
                        DeliverySettings.now(), rpoSeconds, rtoMs, "FAILED", "ABORTED",
                        settings.encode(errDiff));
                audit.record(actor, "RESTORE_FAILED", Long.toString(backupId), null, "FAILED",
                        Map.of("restore_id", restoreId, "error", errDiff.get(0).get("message")));
                return new RestoreOutcome(false, findRestoreJob(restoreId));
            }

            settings.invalidateCache();
            if (reset != null) {
                try {
                    restartIdentity("disaster_record", reset.nextRecordId());
                    restartIdentity("record_version", reset.nextVersionId());
                    restartIdentity("dictionary_release", reset.nextDictId());
                } catch (RuntimeException e) {
                    LOG.warn("Snapshot restore committed for backup #{}, but post-commit AUTO_INCREMENT alignment failed",
                            backupId, e);
                }
            }

            long rtoMs = Math.max(1L, (System.nanoTime() - nanoStart) / 1_000_000L);
            long restoreId = insertRestoreJob(backupId, actor, recoveryPoint, startedAt,
                    DeliverySettings.now(), rpoSeconds, rtoMs,
                    "PASSED", "COMPLETED", settings.encode(List.of()));
            audit.record(actor, "RESTORE_RUN", Long.toString(backupId), null, "SUCCESS",
                    Map.of("restore_id", restoreId, "rpo_seconds", rpoSeconds,
                            "rto_ms", rtoMs, "diff_count", 0));
            return new RestoreOutcome(true, findRestoreJob(restoreId));
        }
    }

    private IdentityReset applySnapshot(VerificationReport report) {
        JsonNode tables = report.snapshot();
        db.update("DELETE FROM ingest_correction");
        db.update("DELETE FROM media_asset");
        db.update("UPDATE disaster_record SET current_version_id = NULL, restored_version_id = NULL");
        db.update("DELETE FROM record_version");
        db.update("DELETE FROM disaster_record");
        db.update("DELETE FROM ingest_item");
        db.update("DELETE FROM ingest_batch");
        db.update("DELETE FROM output_batch");
        db.update("DELETE FROM output_request");
        db.update("DELETE FROM dictionary_release");
        db.update("DELETE FROM delivery_policy");
        db.update("DELETE FROM practice_account");

        for (JsonNode row : tables.path("delivery_policy")) {
            db.update("INSERT INTO delivery_policy(policy_id, live_days, active_dict_version) VALUES (?, ?, ?)",
                    row.path("policy_id").asInt(),
                    row.path("live_days").asInt(),
                    nullableLong(row.path("active_dict_version")));
        }

        long maxDictId = 1L;
        for (JsonNode row : tables.path("dictionary_release")) {
            long vid = row.path("version_id").asLong();
            maxDictId = Math.max(maxDictId, vid);
            db.update("INSERT INTO dictionary_release(version_id, published_at, entries, base_version) VALUES (?, ?, ?, ?)",
                    vid, parseOffset(row.path("published_at")), row.path("entries").asText(),
                    nullableLong(row.path("base_version")));
        }

        for (JsonNode row : tables.path("practice_account")) {
            db.update("""
                    INSERT INTO practice_account(username, password_hash, account_role, region_prefix, event_code, enabled, revision)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    row.path("username").asText(),
                    row.path("password_hash").asText(),
                    row.path("account_role").asText(),
                    nullableText(row.path("region_prefix")),
                    nullableText(row.path("event_code")),
                    row.path("enabled").asBoolean(),
                    row.path("revision").asText());
        }

        for (JsonNode row : tables.path("ingest_batch")) {
            db.update("""
                    INSERT INTO ingest_batch(request_no, owner, content_hash, received_at, finished_at, total_count, dictionary_version)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    row.path("request_no").asText(),
                    row.path("owner").asText(),
                    row.path("content_hash").asText(),
                    parseOffset(row.path("received_at")),
                    parseOffset(row.path("finished_at")),
                    row.path("total_count").asInt(),
                    row.path("dictionary_version").asLong(1L));
        }

        for (JsonNode row : tables.path("ingest_item")) {
            db.update("INSERT INTO ingest_item(request_no, line_no, input_json, outcome_json) VALUES (?, ?, ?, ?)",
                    row.path("request_no").asText(),
                    row.path("line_no").asInt(),
                    row.path("input_json").asText(),
                    nullableText(row.path("outcome_json")));
        }

        long maxRecordId = 0L;
        for (JsonNode row : tables.path("disaster_record")) {
            long rid = row.path("record_id").asLong();
            maxRecordId = Math.max(maxRecordId, rid);
            db.update("""
                    INSERT INTO disaster_record(record_id, business_code, current_version_id, last_version_no, archived_at, restored_version_id)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """,
                    rid,
                    row.path("business_code").asText(),
                    nullableLong(row.path("current_version_id")),
                    row.path("last_version_no").asInt(),
                    parseOffset(row.path("archived_at")),
                    nullableLong(row.path("restored_version_id")));
        }

        long maxVersionId = 0L;
        for (JsonNode row : tables.path("record_version")) {
            long vid = row.path("version_id").asLong();
            maxVersionId = Math.max(maxVersionId, vid);
            db.update("""
                    INSERT INTO record_version(version_id, record_id, version_no, effective_at, quality_status, payload)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """,
                    vid,
                    row.path("record_id").asLong(),
                    row.path("version_no").asInt(),
                    parseOffset(row.path("effective_at")),
                    row.path("quality_status").asText(),
                    row.path("payload").asText());
        }

        for (JsonNode row : tables.path("ingest_correction")) {
            db.update("INSERT INTO ingest_correction(request_no, line_no, version_id) VALUES (?, ?, ?)",
                    row.path("request_no").asText(),
                    row.path("line_no").asInt(),
                    row.path("version_id").asLong());
        }

        for (JsonNode mediaRow : report.manifest().path("media_files")) {
            long vid = mediaRow.path("version_id").asLong();
            byte[] content = report.mediaBytes().get(vid);
            db.update("INSERT INTO media_asset(version_id, file_name, mime_type, content) VALUES (?, ?, ?, ?)",
                    vid, mediaRow.path("file_name").asText(), mediaRow.path("mime_type").asText(), content);
        }

        for (JsonNode row : tables.path("output_request")) {
            db.update("INSERT INTO output_request(requester, request_no, filter, created_at) VALUES (?, ?, ?, ?)",
                    row.path("requester").asText(),
                    row.path("request_no").asText(),
                    row.path("filter").asText(),
                    parseOffset(row.path("created_at")));
        }

        for (JsonNode row : tables.path("output_batch")) {
            db.update("""
                    INSERT INTO output_batch(requester, request_no, batch_no, payload, state, attempts, failure_reason, sent_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    row.path("requester").asText(),
                    row.path("request_no").asText(),
                    row.path("batch_no").asInt(),
                    row.path("payload").asText(),
                    row.path("state").asText(),
                    row.path("attempts").asInt(),
                    nullableText(row.path("failure_reason")),
                    parseOffset(row.path("sent_at")));
        }

        return new IdentityReset(
                Math.max(1L, maxRecordId + 1L),
                Math.max(1L, maxVersionId + 1L),
                Math.max(2L, maxDictId + 1L));
    }

    private void restartIdentity(String table, long nextValue) {
        db.execute("ALTER TABLE " + table + " AUTO_INCREMENT = " + nextValue);
    }

    private VerificationReport inspectBackup(long backupId) {
        BackupJobRow job = loadBackupJobRow(backupId);
        List<Map<String, Object>> diffs = new ArrayList<>();
        Path dir = Path.of(job.location());
        if (!Files.isDirectory(dir)) {
            diffs.add(diff("FILESYSTEM", job.location(), "DIRECTORY", "MISSING", "备份目录不存在或已被移除"));
            return new VerificationReport(backupId, false, job.checksum(), null, null, null, Map.of(), diffs);
        }

        Path manifestPath = dir.resolve("manifest.json");
        Path snapshotPath = dir.resolve("snapshot.json");
        if (!Files.isRegularFile(manifestPath)) {
            diffs.add(diff("MANIFEST", "manifest.json", "EXISTS", "MISSING", "缺少清单文件 manifest.json"));
            return new VerificationReport(backupId, false, job.checksum(), null, null, null, Map.of(), diffs);
        }
        if (!Files.isRegularFile(snapshotPath)) {
            diffs.add(diff("SNAPSHOT", "snapshot.json", "EXISTS", "MISSING", "缺少数据快照 snapshot.json"));
            return new VerificationReport(backupId, false, job.checksum(), null, null, null, Map.of(), diffs);
        }

        JsonNode manifest;
        JsonNode snapshot;
        String actualSnapshotSha;
        try {
            manifest = json.readTree(Files.readString(manifestPath, StandardCharsets.UTF_8));
            byte[] snapshotBytes = Files.readAllBytes(snapshotPath);
            actualSnapshotSha = sha256(snapshotBytes);
            snapshot = json.readTree(snapshotBytes);
        } catch (IOException e) {
            diffs.add(diff("PARSE", "manifest/snapshot", "VALID_JSON", "CORRUPTED", "无法解析清单或快照 JSON：" + e.getMessage()));
            return new VerificationReport(backupId, false, job.checksum(), null, null, null, Map.of(), diffs);
        }

        String expectedSnapshotSha = manifest.path("snapshot_sha256").asText("");
        if (!expectedSnapshotSha.equals(actualSnapshotSha)) {
            diffs.add(diff("CHECKSUM", "snapshot.json", expectedSnapshotSha, actualSnapshotSha, "数据快照 SHA-256 校验不匹配，文件可能被篡改或损坏"));
        }

        Map<Long, String> actualMediaHashes = new TreeMap<>();
        Map<Long, byte[]> loadedMedia = new HashMap<>();
        Set<Long> manifestMediaVersionIds = new HashSet<>();
        for (JsonNode m : manifest.path("media_files")) {
            long vid = m.path("version_id").asLong();
            manifestMediaVersionIds.add(vid);
            String rel = m.path("relative_path").asText("");
            Path mediaFile = dir.resolve(rel).normalize();
            if (!mediaFile.startsWith(dir) || !Files.isRegularFile(mediaFile)) {
                diffs.add(diff("MEDIA", rel, "EXISTS", "MISSING", "载体文件缺失：" + m.path("file_name").asText()));
                continue;
            }
            try {
                byte[] bytes = Files.readAllBytes(mediaFile);
                long expectedSize = m.path("size_bytes").asLong(-1L);
                String expectedSha = m.path("sha256").asText("");
                String actualSha = sha256(bytes);
                if (bytes.length != expectedSize) {
                    diffs.add(diff("MEDIA_SIZE", rel, Long.toString(expectedSize), Integer.toString(bytes.length),
                            "载体字节数不一致：" + m.path("file_name").asText()));
                }
                if (!expectedSha.equals(actualSha)) {
                    diffs.add(diff("MEDIA_CHECKSUM", rel, expectedSha, actualSha,
                            "载体文件 SHA-256 校验失败：" + m.path("file_name").asText()));
                }
                actualMediaHashes.put(vid, actualSha);
                loadedMedia.put(vid, bytes);
            } catch (IOException e) {
                diffs.add(diff("MEDIA_IO", rel, "READABLE", "ERROR", "读取载体文件失败：" + e.getMessage()));
            }
        }

        String actualBundleSha = computeBundleChecksum(actualSnapshotSha, actualMediaHashes);
        String expectedBundleSha = job.checksum() == null ? manifest.path("bundle_sha256").asText("") : job.checksum();
        if (!expectedBundleSha.equals(actualBundleSha)) {
            diffs.add(diff("BUNDLE_CHECKSUM", "backup-" + backupId, expectedBundleSha, actualBundleSha, "整包校验摘要不一致"));
        }

        // Verify table row counts and referential integrity inside snapshot
        JsonNode manifestTables = manifest.path("tables");
        manifestTables.fields().forEachRemaining(entry -> {
            String table = entry.getKey();
            int expectedRows = entry.getValue().path("row_count").asInt(-1);
            int actualRows = snapshot.path(table).isArray() ? snapshot.path(table).size() : -1;
            if (expectedRows != actualRows) {
                diffs.add(diff("TABLE_COUNT", table, Integer.toString(expectedRows), Integer.toString(actualRows),
                        "表 " + table + " 行数与清单不一致"));
            }
        });

        Set<Long> recordIds = new HashSet<>();
        for (JsonNode r : snapshot.path("disaster_record")) {
            recordIds.add(r.path("record_id").asLong());
        }
        Set<Long> versionIds = new HashSet<>();
        for (JsonNode v : snapshot.path("record_version")) {
            long vid = v.path("version_id").asLong();
            long rid = v.path("record_id").asLong();
            versionIds.add(vid);
            if (!recordIds.contains(rid)) {
                diffs.add(diff("REFERENTIAL", "record_version:" + vid, "record_id in disaster_record",
                        Long.toString(rid), "版本引用的逻辑记录不存在"));
            }
        }
        for (JsonNode r : snapshot.path("disaster_record")) {
            if (r.hasNonNull("current_version_id") && !versionIds.contains(r.path("current_version_id").asLong())) {
                diffs.add(diff("REFERENTIAL", "disaster_record:" + r.path("record_id").asLong(),
                        "current_version_id in record_version", r.path("current_version_id").asText(),
                        "灾情记录当前版本指针悬空"));
            }
        }
        for (Long mvid : manifestMediaVersionIds) {
            if (!versionIds.contains(mvid)) {
                diffs.add(diff("REFERENTIAL", "media_asset:" + mvid, "version_id in record_version",
                        Long.toString(mvid), "媒体清单引用的版本不存在"));
            }
        }

        return new VerificationReport(backupId, diffs.isEmpty(), expectedBundleSha, actualBundleSha,
                manifest, snapshot, loadedMedia, diffs);
    }

    private List<Map<String, Object>> verifyDatabaseAgainstManifest(JsonNode manifest) {
        List<Map<String, Object>> diffs = new ArrayList<>();
        Map<String, String> tableQueries = new LinkedHashMap<>();
        tableQueries.put("delivery_policy", "SELECT COUNT(*) FROM delivery_policy");
        tableQueries.put("dictionary_release", "SELECT COUNT(*) FROM dictionary_release");
        tableQueries.put("practice_account", "SELECT COUNT(*) FROM practice_account");
        tableQueries.put("ingest_batch", "SELECT COUNT(*) FROM ingest_batch");
        tableQueries.put("ingest_item", "SELECT COUNT(*) FROM ingest_item");
        tableQueries.put("disaster_record", "SELECT COUNT(*) FROM disaster_record");
        tableQueries.put("record_version", "SELECT COUNT(*) FROM record_version");
        tableQueries.put("ingest_correction", "SELECT COUNT(*) FROM ingest_correction");
        tableQueries.put("output_request", "SELECT COUNT(*) FROM output_request");
        tableQueries.put("output_batch", "SELECT COUNT(*) FROM output_batch");

        for (var entry : tableQueries.entrySet()) {
            int expected = manifest.path("tables").path(entry.getKey()).path("row_count").asInt(0);
            Integer actual = db.queryForObject(entry.getValue(), Integer.class);
            int actualCount = actual == null ? 0 : actual;
            if (expected != actualCount) {
                diffs.add(diff("POST_RESTORE_COUNT", entry.getKey(),
                        Integer.toString(expected), Integer.toString(actualCount), "恢复后表记录数不一致"));
            }
        }
        int expectedMedia = manifest.path("media_files").size();
        Integer actualMedia = db.queryForObject("SELECT COUNT(*) FROM media_asset", Integer.class);
        if (expectedMedia != (actualMedia == null ? 0 : actualMedia)) {
            diffs.add(diff("POST_RESTORE_MEDIA", "media_asset",
                    Integer.toString(expectedMedia), String.valueOf(actualMedia), "恢复后媒体资源数量不一致"));
        }
        return diffs;
    }

    private SnapshotData readSnapshot() {
        Map<String, List<Map<String, Object>>> tables = new LinkedHashMap<>();
        tables.put("delivery_policy", db.query(
                "SELECT policy_id, live_days, active_dict_version FROM delivery_policy ORDER BY policy_id",
                (r, n) -> linkedMap("policy_id", r.getInt(1), "live_days", r.getInt(2),
                        "active_dict_version", r.getObject(3) == null ? null : r.getLong(3))));
        tables.put("dictionary_release", db.query(
                "SELECT version_id, published_at, entries, base_version FROM dictionary_release ORDER BY version_id",
                (r, n) -> linkedMap("version_id", r.getLong(1), "published_at", formatOffset(r.getObject(2, OffsetDateTime.class)),
                        "entries", r.getString(3), "base_version", r.getObject(4) == null ? null : r.getLong(4))));
        tables.put("practice_account", db.query(
                "SELECT username, password_hash, account_role, region_prefix, event_code, enabled, revision FROM practice_account ORDER BY username",
                (r, n) -> linkedMap("username", r.getString(1), "password_hash", r.getString(2),
                        "account_role", r.getString(3), "region_prefix", r.getString(4),
                        "event_code", r.getString(5), "enabled", r.getBoolean(6), "revision", r.getString(7))));
        tables.put("ingest_batch", db.query(
                "SELECT request_no, owner, content_hash, received_at, finished_at, total_count, dictionary_version FROM ingest_batch ORDER BY request_no",
                (r, n) -> linkedMap("request_no", r.getString(1), "owner", r.getString(2),
                        "content_hash", r.getString(3), "received_at", formatOffset(r.getObject(4, OffsetDateTime.class)),
                        "finished_at", formatOffset(r.getObject(5, OffsetDateTime.class)),
                        "total_count", r.getInt(6), "dictionary_version", r.getLong(7))));
        tables.put("ingest_item", db.query(
                "SELECT request_no, line_no, input_json, outcome_json FROM ingest_item ORDER BY request_no, line_no",
                (r, n) -> linkedMap("request_no", r.getString(1), "line_no", r.getInt(2),
                        "input_json", r.getString(3), "outcome_json", r.getString(4))));
        tables.put("disaster_record", db.query(
                "SELECT record_id, business_code, current_version_id, last_version_no, archived_at, restored_version_id FROM disaster_record ORDER BY record_id",
                (r, n) -> linkedMap("record_id", r.getLong(1), "business_code", r.getString(2),
                        "current_version_id", r.getObject(3) == null ? null : r.getLong(3),
                        "last_version_no", r.getInt(4), "archived_at", formatOffset(r.getObject(5, OffsetDateTime.class)),
                        "restored_version_id", r.getObject(6) == null ? null : r.getLong(6))));
        tables.put("record_version", db.query(
                "SELECT version_id, record_id, version_no, effective_at, quality_status, payload FROM record_version ORDER BY version_id",
                (r, n) -> linkedMap("version_id", r.getLong(1), "record_id", r.getLong(2),
                        "version_no", r.getInt(3), "effective_at", formatOffset(r.getObject(4, OffsetDateTime.class)),
                        "quality_status", r.getString(5), "payload", r.getString(6))));
        tables.put("ingest_correction", db.query(
                "SELECT request_no, line_no, version_id FROM ingest_correction ORDER BY request_no, line_no",
                (r, n) -> linkedMap("request_no", r.getString(1), "line_no", r.getInt(2), "version_id", r.getLong(3))));
        tables.put("output_request", db.query(
                "SELECT requester, request_no, filter, created_at FROM output_request ORDER BY requester, request_no",
                (r, n) -> linkedMap("requester", r.getString(1), "request_no", r.getString(2),
                        "filter", r.getString(3), "created_at", formatOffset(r.getObject(4, OffsetDateTime.class)))));
        tables.put("output_batch", db.query(
                "SELECT requester, request_no, batch_no, payload, state, attempts, failure_reason, sent_at FROM output_batch ORDER BY requester, request_no, batch_no",
                (r, n) -> linkedMap("requester", r.getString(1), "request_no", r.getString(2),
                        "batch_no", r.getInt(3), "payload", r.getString(4), "state", r.getString(5),
                        "attempts", r.getInt(6), "failure_reason", r.getString(7),
                        "sent_at", formatOffset(r.getObject(8, OffsetDateTime.class)))));

        List<MediaRow> media = db.query(
                "SELECT version_id, file_name, mime_type, content FROM media_asset ORDER BY version_id",
                (r, n) -> new MediaRow(r.getLong(1), r.getString(2), r.getString(3), r.getBytes(4)));
        return new SnapshotData(tables, media);
    }

    private long insertBackupJob(String type, String actor, OffsetDateTime startedAt, String location) {
        var key = new GeneratedKeyHolder();
        db.update(c -> {
            var ps = c.prepareStatement("""
                    INSERT INTO backup_job(backup_type, actor, started_at, location, status)
                    VALUES (?, ?, ?, ?, 'RUNNING')
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, type);
            ps.setString(2, actor);
            ps.setObject(3, startedAt);
            ps.setString(4, location);
            return ps;
        }, key);
        return java.util.Objects.requireNonNull(key.getKey()).longValue();
    }

    private long insertRestoreJob(long backupId, String actor, OffsetDateTime recoveryPoint, OffsetDateTime startedAt,
                                  OffsetDateTime finishedAt, long rpoSeconds, long rtoMs,
                                  String verifyResult, String status, String diffReport) {
        var key = new GeneratedKeyHolder();
        db.update(c -> {
            var ps = c.prepareStatement("""
                    INSERT INTO restore_job(backup_id, actor, recovery_point, started_at, finished_at,
                                            rpo_seconds, rto_ms, verify_result, status, diff_report)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, backupId);
            ps.setString(2, actor);
            ps.setObject(3, recoveryPoint);
            ps.setObject(4, startedAt);
            ps.setObject(5, finishedAt);
            ps.setLong(6, rpoSeconds);
            ps.setLong(7, rtoMs);
            ps.setString(8, verifyResult);
            ps.setString(9, status);
            ps.setString(10, diffReport);
            return ps;
        }, key);
        return java.util.Objects.requireNonNull(key.getKey()).longValue();
    }

    private BackupJobRow loadBackupJobRow(long backupId) {
        return db.query("""
                SELECT backup_id, location, checksum, status, finished_at
                FROM backup_job WHERE backup_id = ?
                """, (r, n) -> new BackupJobRow(r.getLong(1), r.getString(2), r.getString(3),
                r.getString(4), r.getObject(5, OffsetDateTime.class)), backupId)
                .stream().findFirst().orElseThrow(() -> RecordWorkflow.notFound("备份任务不存在：#" + backupId));
    }

    private Map<String, Object> findBackupJob(long backupId) {
        return db.query("""
                SELECT backup_id, backup_type, actor, started_at, finished_at, location, checksum,
                       record_count, version_count, media_count, size_bytes, status, error_msg
                FROM backup_job WHERE backup_id = ?
                """, (r, n) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("backup_id", r.getLong(1));
            row.put("backup_type", r.getString(2));
            row.put("actor", r.getString(3));
            row.put("started_at", formatOffset(r.getObject(4, OffsetDateTime.class)));
            row.put("finished_at", formatOffset(r.getObject(5, OffsetDateTime.class)));
            row.put("location", r.getString(6));
            row.put("checksum", r.getString(7));
            row.put("record_count", r.getInt(8));
            row.put("version_count", r.getInt(9));
            row.put("media_count", r.getInt(10));
            row.put("size_bytes", r.getLong(11));
            row.put("status", r.getString(12));
            row.put("error_msg", r.getString(13));
            return row;
        }, backupId).stream().findFirst().orElseThrow(() -> RecordWorkflow.notFound("备份任务不存在"));
    }

    private Map<String, Object> findRestoreJob(long restoreId) {
        return db.query("""
                SELECT restore_id, backup_id, actor, recovery_point, started_at, finished_at,
                       rpo_seconds, rto_ms, verify_result, status, diff_report
                FROM restore_job WHERE restore_id = ?
                """, (r, n) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("restore_id", r.getLong(1));
            row.put("backup_id", r.getLong(2));
            row.put("actor", r.getString(3));
            row.put("recovery_point", formatOffset(r.getObject(4, OffsetDateTime.class)));
            row.put("started_at", formatOffset(r.getObject(5, OffsetDateTime.class)));
            row.put("finished_at", formatOffset(r.getObject(6, OffsetDateTime.class)));
            row.put("rpo_seconds", r.getObject(7));
            row.put("rto_ms", r.getObject(8));
            row.put("verify_result", r.getString(9));
            row.put("status", r.getString(10));
            String diff = r.getString(11);
            row.put("diff_report", diff == null ? List.of() : settings.document(diff));
            return row;
        }, restoreId).stream().findFirst().orElseThrow(() -> RecordWorkflow.notFound("恢复记录不存在"));
    }

    private static String computeBundleChecksum(String snapshotSha, Map<Long, String> mediaHashes) {
        StringBuilder sb = new StringBuilder("snapshot:").append(snapshotSha).append('\n');
        mediaHashes.forEach((vid, sha) -> sb.append(vid).append(':').append(sha).append('\n'));
        return sha256(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("缺少 SHA-256 算法", e);
        }
    }

    private static Map<String, Object> diff(String category, String item, String expected, String actual, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("category", category);
        m.put("item", item);
        m.put("expected", expected);
        m.put("actual", actual);
        m.put("message", message);
        return m;
    }

    private static Map<String, Object> linkedMap(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static String formatOffset(OffsetDateTime dt) {
        return dt == null ? null : dt.toString();
    }

    private static OffsetDateTime parseOffset(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode() || node.asText().isBlank()) return null;
        return OffsetDateTime.parse(node.asText());
    }

    private static Long nullableLong(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode() ? null : node.asLong();
    }

    private static String nullableText(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode() ? null : node.asText();
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static void cleanupQuietly(Path dir) {
        if (!Files.exists(dir)) return;
        try (var stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Best-effort cleanup of failed backup artifacts.
                }
            });
        } catch (IOException ignored) {
            // Best-effort cleanup.
        }
    }

    private static final class RestoreVerificationException extends RuntimeException {
        private final List<Map<String, Object>> diffs;
        private RestoreVerificationException(List<Map<String, Object>> diffs) {
            super("恢复后数据一致性核验失败");
            this.diffs = diffs;
        }
        private List<Map<String, Object>> diffs() {
            return diffs;
        }
    }

    record RestoreOutcome(boolean restored, Map<String, Object> job) {}
    private record IdentityReset(long nextRecordId, long nextVersionId, long nextDictId) {}
    private record MediaRow(long versionId, String fileName, String mimeType, byte[] content) {}
    private record SnapshotData(Map<String, List<Map<String, Object>>> tables, List<MediaRow> mediaRows) {}
    private record BackupJobRow(long backupId, String location, String checksum, String status, OffsetDateTime finishedAt) {}
    private record VerificationReport(long backupId, boolean verified, String expectedChecksum, String actualChecksum,
                                      JsonNode manifest, JsonNode snapshot, Map<Long, byte[]> mediaBytes,
                                      List<Map<String, Object>> diffs) {
        Map<String, Object> toResponse() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("backup_id", backupId);
            out.put("verified", verified);
            out.put("checked_at", DeliverySettings.now().toString());
            out.put("expected_checksum", expectedChecksum);
            out.put("actual_checksum", actualChecksum);
            out.put("diff_count", diffs.size());
            out.put("diffs", diffs);
            if (manifest != null) {
                out.put("tables", manifest.path("tables"));
                out.put("media_count", manifest.path("media_files").size());
            }
            return out;
        }
    }
}
