package com.vyuhra.core.organization;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface OrganizationMembershipRepository extends JpaRepository<OrganizationMembershipEntity, UUID> {

    Optional<OrganizationMembershipEntity> findByOrgIdAndUserIdAndStatus(
            UUID orgId,
            UUID userId,
            MembershipStatus status
    );
}
