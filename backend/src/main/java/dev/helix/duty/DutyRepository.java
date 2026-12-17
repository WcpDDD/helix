package dev.helix.duty;

import java.time.Instant;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface DutyRepository extends JpaRepository<DutyEntity, Long> {

	List<DutyEntity> findByProjectIdOrderByIdAsc(long projectId);

	List<DutyEntity> findByEnabledTrueAndNextRunLessThanEqual(Instant now);

}
