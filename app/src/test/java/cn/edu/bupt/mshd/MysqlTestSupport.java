package cn.edu.bupt.mshd;

import java.util.Locale;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.support.AbstractTestExecutionListener;

class MysqlTestSupport extends AbstractTestExecutionListener {
    @Override
    public void beforeTestClass(TestContext testContext) {
        var ctx = testContext.getApplicationContext();
        resetDatabase(
                ctx.getBean(JdbcTemplate.class),
                ctx.getBean(CourseAuth.class),
                ctx.getBean(DeliverySettings.class));
    }

    static void resetDatabase(JdbcTemplate db, CourseAuth auth, DeliverySettings settings) {
        String schema = db.queryForObject("SELECT DATABASE()", String.class);
        boolean allowNonTest = Boolean.getBoolean("mshd.test.allow-non-test-db");
        if (!allowNonTest && (schema == null || !schema.toLowerCase(Locale.ROOT).contains("test"))) {
            throw new IllegalStateException(
                    "拒绝在非测试数据库上执行清理：" + schema
                            + "（请使用名称包含 test 的隔离测试库，或显式设置 -Dmshd.test.allow-non-test-db=true）");
        }

        db.update("DELETE FROM ingest_correction");
        db.update("DELETE FROM media_asset");
        db.update("UPDATE disaster_record SET current_version_id = NULL, restored_version_id = NULL");
        db.update("DELETE FROM record_version");
        db.update("DELETE FROM disaster_record");
        db.update("DELETE FROM ingest_item");
        db.update("DELETE FROM ingest_batch");
        db.update("DELETE FROM output_batch");
        db.update("DELETE FROM output_request");
        db.update("DELETE FROM restore_job");
        db.update("DELETE FROM backup_job");
        db.update("DELETE FROM practice_event");
        db.update("DELETE FROM dictionary_release");
        db.update("DELETE FROM delivery_policy");
        db.update("DELETE FROM practice_account");

        db.execute("ALTER TABLE disaster_record AUTO_INCREMENT = 1");
        db.execute("ALTER TABLE record_version AUTO_INCREMENT = 1");
        db.execute("ALTER TABLE dictionary_release AUTO_INCREMENT = 2");
        db.execute("ALTER TABLE practice_event AUTO_INCREMENT = 1");
        db.execute("ALTER TABLE backup_job AUTO_INCREMENT = 1");
        db.execute("ALTER TABLE restore_job AUTO_INCREMENT = 1");

        settings.invalidateCache();
        auth.ensureBootstrapAccount();
    }
}
