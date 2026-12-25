package com.vyuhra.core.identity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

/**
 * JPA entity mapped to core_identity.system_roles.
 * Canonical global roles seeded by Flyway V3.
 */
@Entity
@Table(schema = "core_identity", name = "system_roles")
public class SystemRoleEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "name", nullable = false, updatable = false, length = 64)
    private String name;

    protected SystemRoleEntity() {
    }

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }
}
