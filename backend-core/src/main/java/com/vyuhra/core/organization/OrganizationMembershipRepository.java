package com.vyuhra.core.organization;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface OrganizationMembershipRepository extends JpaRepository<OrganizationMembershipEntity, UUID> {

    Optional<OrganizationMembershipEntity> findByOrgIdAndUserId(UUID orgId, UUID userId);

    Optional<OrganizationMembershipEntity> findByIdAndOrgId(UUID id, UUID orgId);

    Optional<OrganizationMembershipEntity> findByOrgIdAndUserIdAndStatus(
            UUID orgId,
            UUID userId,
            MembershipStatus status
    );

    Page<OrganizationMembershipEntity> findByOrgIdOrderByCreatedAtAscIdAsc(UUID orgId, Pageable pageable);

    long countByOrgIdAndSystemRoleIdAndStatus(UUID orgId, UUID systemRoleId, MembershipStatus status);
}
