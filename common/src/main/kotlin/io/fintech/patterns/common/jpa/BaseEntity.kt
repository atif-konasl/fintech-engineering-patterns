package io.fintech.patterns.common.jpa

import jakarta.persistence.Column
import jakarta.persistence.Id
import jakarta.persistence.MappedSuperclass
import org.hibernate.Hibernate
import java.util.UUID

/**
 * Proxy-safe base entity using a client-generated UUID primary key.
 *
 * Avoids Kotlin `data class` pitfalls with Hibernate:
 * - Stable [hashCode] across transient, managed, and detached entity states.
 * - Proxy-aware [equals] using [Hibernate.getClass] without initializing lazy associations.
 */
@MappedSuperclass
abstract class BaseEntity(
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    val id: UUID = UUID.randomUUID(),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || Hibernate.getClass(this) != Hibernate.getClass(other)) return false
        other as BaseEntity
        return id == other.id
    }

    override fun hashCode(): Int = id.hashCode()

    override fun toString(): String = "${javaClass.simpleName}(id=$id)"
}
