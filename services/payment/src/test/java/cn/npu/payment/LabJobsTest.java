package cn.npu.payment;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LabJobsTest {
    @Test
    void rejectsUnauthorizedAndUnknownJobsBeforeOpeningSession() {
        var source = mock(DataSource.class);
        var jobs =
            new LabJobs(source, "fixture", mock(Outbox.class), mock(ReconcileJob.class), mock(ChannelFollowup.class));
        assertEquals(403,
            assertThrows(ResponseStatusException.class, () -> jobs.run("retry", "")).getStatusCode().value());
        assertEquals(404,
            assertThrows(ResponseStatusException.class, () -> jobs.run("other", "fixture")).getStatusCode().value());
        verifyNoInteractions(source);
    }

    @Test
    void busyReplicaSkipsAndExceptionalJobReleasesItsOwnLock() throws Exception {
        var source = mock(DataSource.class);
        var connection = mock(Connection.class);
        when(source.getConnection()).thenReturn(connection);
        when(connection.getCatalog()).thenReturn("lab_test");
        var acquire = mock(PreparedStatement.class);
        var release = mock(PreparedStatement.class);
        when(connection.prepareStatement("SELECT GET_LOCK(?,0)")).thenReturn(acquire);
        when(connection.prepareStatement("SELECT RELEASE_LOCK(?)")).thenReturn(release);
        var row = mock(ResultSet.class);
        when(acquire.executeQuery()).thenReturn(row);
        when(row.next()).thenReturn(true);
        when(row.getObject(1)).thenReturn(1);
        when(row.getInt(1)).thenReturn(0, 1, 1, 1);
        var outbox = mock(Outbox.class);
        var check = mock(ReconcileJob.class);
        var followup = mock(ChannelFollowup.class);
        var jobs = new LabJobs(source, "local", outbox, check, followup);
        assertFalse(jobs.run("retry", "local").get("executed"));
        verifyNoInteractions(outbox);
        verify(release, never()).execute();
        doThrow(IllegalStateException.class).when(outbox).deliver();
        assertThrows(IllegalStateException.class, () -> jobs.run("retry", "local"));
        verify(release).execute();
        assertTrue(jobs.run("followup", "local").get("executed"));
        assertTrue(jobs.run("reconcile", "local").get("executed"));
        verify(followup).poll();
        verify(check).inspect();
        verify(release, times(3)).execute();
    }
}
