package dev.helix.duty;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface DutyRunRepository extends JpaRepository<DutyRunEntity, Long> {

	List<DutyRunEntity> findTop20ByDutyIdOrderByIdDesc(long dutyId);

	boolean existsByDutyIdAndStatusIn(long dutyId, Collection<String> statuses);

}
