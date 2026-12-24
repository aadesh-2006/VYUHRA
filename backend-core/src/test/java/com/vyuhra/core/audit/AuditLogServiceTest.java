package com.vyuhra.core.audit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuditLogServiceTest {

    @Mock
    private AuditLogRepository auditLogRepository;

    @Test
    void recordsHumanActionWithImmutableDetails() {
        AuditLogService service = new AuditLogService(auditLogRepository);
        when(auditLogRepository.saveAndFlush(any(AuditLogEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        UUID orgId = UUID.randomUUID();
        UUID membershipId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        UUID correlationId = UUID.randomUUID();

        AuditLogEntity saved = service.recordHumanAction(
                orgId, null, membershipId, userId, "https://idp.example.com|sub-1",
                "ORG_CREATED", "ORGANIZATION", targetId, correlationId, Map.of("slug", "acme")
        );

        ArgumentCaptor<AuditLogEntity> captor = ArgumentCaptor.forClass(AuditLogEntity.class);
        verify(auditLogRepository).saveAndFlush(captor.capture());

        AuditLogEntity captured = captor.getValue();
        assertThat(captured.getId()).isNotNull();
        assertThat(captured.getOrgId()).isEqualTo(orgId);
        assertThat(captured.getBrandId()).isNull();
        assertThat(captured.getActorMembershipId()).isEqualTo(membershipId);
        assertThat(captured.getActorUserId()).isEqualTo(userId);
        assertThat(captured.getAction()).isEqualTo("ORG_CREATED");
        assertThat(captured.getDetailsJsonb()).containsEntry("slug", "acme");
        assertThat(saved).isSameAs(captured);
    }

    @Test
    void rejectsNullActorMembershipOrBlankAction() {
        AuditLogService service = new AuditLogService(auditLogRepository);
        UUID orgId = UUID.randomUUID();
        UUID correlationId = UUID.randomUUID();

        assertThatThrownBy(() -> service.recordHumanAction(
                orgId, null, null, UUID.randomUUID(), "sub-1",
                "ORG_CREATED", "ORGANIZATION", orgId, correlationId, Map.of()
        )).isInstanceOf(NullPointerException.class);

        assertThatThrownBy(() -> service.recordSystemAction(
                orgId, null, "SYSTEM", "   ", "ORGANIZATION", orgId, correlationId, Map.of()
        )).isInstanceOf(IllegalArgumentException.class);
    }
}
