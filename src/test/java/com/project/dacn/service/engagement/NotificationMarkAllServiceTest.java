package com.project.dacn.service.engagement;

import com.project.dacn.dto.response.engagement.NotificationCountResponse;
import com.project.dacn.repository.engagement.NotificationInboxQueries;
import com.project.dacn.repository.engagement.NotificationInboxQueries.MutationState;
import com.project.dacn.repository.engagement.NotificationInboxQueries.Projection;
import com.project.dacn.repository.engagement.NotificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Revision rules for the owned bulk READ mutation, without a database. */
@ExtendWith(MockitoExtension.class)
class NotificationMarkAllServiceTest {

    @Mock
    private NotificationInboxQueries queries;

    @Mock
    private NotificationRepository repository;

    @Mock
    private PlatformTransactionManager transactionManager;

    private NotificationInboxService service;

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenAnswer(invocation -> new SimpleTransactionStatus());
        service = new NotificationInboxService(queries, repository, transactionManager);
    }

    @Test
    void markAllReadAdvancesRevisionOnceWhenRowsChanged() {
        when(queries.lockProjection("USR_1")).thenReturn(new Projection(1L, 10L, true));
        when(queries.markAllRead(1L, true)).thenReturn(2);
        when(queries.incrementInboxRevision(1L)).thenReturn(11L);
        when(queries.mutationState(1L, true)).thenReturn(new MutationState(0L, 11L));

        NotificationCountResponse response = service.markAll("USR_1");

        assertThat(response.unreadCount()).isZero();
        assertThat(response.revision()).isEqualTo(11L);
        verify(queries).markAllRead(1L, true);
        verify(queries).incrementInboxRevision(1L);
    }

    @Test
    void markAllReadLeavesRevisionUntouchedWhenNoRowChanged() {
        when(queries.lockProjection("USR_1")).thenReturn(new Projection(1L, 10L, false));
        when(queries.markAllRead(1L, false)).thenReturn(0);
        when(queries.mutationState(1L, false)).thenReturn(new MutationState(0L, 10L));

        NotificationCountResponse response = service.markAll("USR_1");

        assertThat(response.revision()).isEqualTo(10L);
        verify(queries, never()).incrementInboxRevision(anyLong());
    }

    @Test
    void markAllReadUsesEligibilityFromLockedProjection() {
        when(queries.lockProjection("USR_1")).thenReturn(new Projection(1L, 10L, false));
        when(queries.markAllRead(1L, false)).thenReturn(1);
        when(queries.incrementInboxRevision(1L)).thenReturn(11L);
        when(queries.mutationState(1L, false)).thenReturn(new MutationState(0L, 11L));

        service.markAll("USR_1");

        verify(queries).markAllRead(1L, false);
    }
}
