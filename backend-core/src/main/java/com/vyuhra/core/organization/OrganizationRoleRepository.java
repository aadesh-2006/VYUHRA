package com.vyuhra.core.organization;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface OrganizationRoleRepository extends JpaRepository<OrganizationRoleEntity, UUID> {

    Optional<OrganizationRoleEntity> findByIdAndOrgId(UUID id, UUID orgId);
}
