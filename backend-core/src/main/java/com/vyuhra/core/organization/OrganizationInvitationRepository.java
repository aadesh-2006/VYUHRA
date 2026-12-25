package com.vyuhra.core.organization;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrganizationInvitationRepository extends JpaRepository<OrganizationInvitationEntity, UUID> {

    Optional<OrganizationInvitationEntity> findByIdAndOrgId(UUID id, UUID orgId);

    List<OrganizationInvitationEntity> findByOrgIdAndEmailHashAndStatusOrderByCreatedAtDesc(
            UUID orgId,
            String emailHash,
            InvitationStatus status
    );

    List<OrganizationInvitationEntity> findByEmailHashAndStatusAndExpiresAtAfterOrderByCreatedAtDescIdDesc(
            String emailHash,
            InvitationStatus status,
            Instant now
    );
}
