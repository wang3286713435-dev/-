package com.zhuoyu.delivery.integration.collaboration.uploadnotifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zhuoyu.delivery.core.notification.application.NotificationApplicationService;
import com.zhuoyu.delivery.shared.exception.BusinessException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "NOTIFICATION_TEST_JDBC", matches = "jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/notify_fixture[?].*")
class NotificationMysqlTest {
    @Test
    void mysqlReplayedConcurrentCommitNewestVersionsAndProjectPrivacy() throws Exception {
        var ds = new DriverManagerDataSource(System.getenv("NOTIFICATION_TEST_JDBC"), "fixture",
            System.getenv("NOTIFICATION_TEST_PASSWORD"));
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute(Files.readString(Path.of(System.getenv("NOTIFICATION_TEST_V41"))));
        jdbc.execute("CREATE TABLE data_file_upload_sessions (id CHAR(36) PRIMARY KEY, project_id BIGINT, user_id BIGINT)");
        jdbc.execute("""
            CREATE TABLE data_file_upload_entries (
                id BIGINT PRIMARY KEY, session_id CHAR(36), entry_ordinal INT, state VARCHAR(30),
                target_file_id BIGINT, target_revision_id BIGINT, UNIQUE KEY fixture_entry (session_id, entry_ordinal))
            """);
        jdbc.execute("""
            CREATE TABLE data_file_revisions (
                id BIGINT PRIMARY KEY, project_id BIGINT, file_id BIGINT, uploaded_by BIGINT,
                source_upload_session_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin)
            """);
        var control = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var named = new NamedParameterJdbcTemplate(ds);
        var service = new CollaborationUploadNotifications(named);
        jdbc.update("INSERT INTO data_file_upload_sessions VALUES ('fixture-v1',844,81),('fixture-v2',844,81),"
            + "('other-project',845,81),('other-user',844,82),('bad-binding',844,81)");
        jdbc.update("INSERT INTO data_file_upload_entries VALUES (91,'fixture-v1',1,'AVAILABLE',100,501),"
            + "(92,'fixture-v2',1,'SCANNING',100,502),(93,'other-project',1,'AVAILABLE',102,503),"
            + "(94,'other-user',1,'AVAILABLE',103,504),(95,'bad-binding',1,'AVAILABLE',100,505)");
        jdbc.update("INSERT INTO data_file_revisions VALUES (501,844,100,81,'fixture-v1:91'),"
            + "(502,844,100,81,'fixture-v2:92'),(503,845,102,81,'other-project:93'),"
            + "(504,844,103,82,'other-user:94'),(505,844,100,81,'bad-binding:999')");
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var one = executor.submit(() -> recordAtBarrier(service, control, ready, start));
            var two = executor.submit(() -> recordAtBarrier(service, control, ready, start));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(one.get(8, TimeUnit.SECONDS)).isTrue();
            assertThat(two.get(8, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(service.unreadCount(81L,844L)).isEqualTo(1);
        long id = Long.parseLong(service.list(81L,844L,false,20).items().getFirst().id());
        assertThatThrownBy(() -> service.markRead(82L,844L,id)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.markRead(81L,845L,id)).isInstanceOf(BusinessException.class);
        service.markRead(81L,844L,id);
        var readAt = service.list(81L,844L,false,20).items().getFirst().readAt();
        assertThat(readAt).isNotNull();
        service.markRead(81L,844L,id);
        service.recordAvailable(81L,844L,"fixture-v1",1);
        service.recordAvailable(81L,844L,"fixture-v2",1);
        service.recordAvailable(81L,844L,"bad-binding",1);
        assertThat(service.unreadCount(81L,844L)).isZero();
        assertThat(service.list(81L,844L,false,20).items().getFirst().readAt()).isEqualTo(readAt);
        control.executeWithoutResult(tx -> {
            jdbc.update("UPDATE data_file_upload_entries SET state='AVAILABLE' WHERE id=92");
            service.recordAvailable(81L,844L,"fixture-v2",1);
            tx.setRollbackOnly();
        });
        assertThat(service.unreadCount(81L,844L)).isZero();
        control.executeWithoutResult(tx -> {
            jdbc.update("UPDATE data_file_upload_entries SET state='AVAILABLE' WHERE id=92");
            service.recordAvailable(81L,844L,"fixture-v2",1);
        });
        service.recordAvailable(81L,845L,"other-project",1);
        service.recordAvailable(82L,844L,"other-user",1);
        assertThat(service.list(81L,844L,false,20).items()).hasSize(2);
        assertThat(service.list(81L,844L,false,1).unreadCount()).isEqualTo(1);
        assertThat(service.list(81L,845L,false,20).items()).hasSize(1);
        assertThat(service.list(82L,844L,false,20).items()).hasSize(1);
        var core = new NotificationApplicationService(named);
        assertThat(core.listMyNotifications(81L,false,20).items()).isEmpty();
        assertThat(core.unreadCount(81L).unreadCount()).isZero();
        core.markAllRead(81L);
        assertThat(service.unreadCount(81L,844L)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM core_notifications", Long.class)).isEqualTo(4);
    }

    private static boolean recordAtBarrier(CollaborationUploadNotifications service, TransactionTemplate control,
                                           CountDownLatch ready, CountDownLatch start) throws InterruptedException {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) {
            return false;
        }
        control.executeWithoutResult(tx -> service.recordAvailable(81L,844L,"fixture-v1",1));
        return true;
    }
}
