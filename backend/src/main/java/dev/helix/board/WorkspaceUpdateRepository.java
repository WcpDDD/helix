package dev.helix.board;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface WorkspaceUpdateRepository extends JpaRepository<WorkspaceUpdateEntity, Long> {

	List<WorkspaceUpdateEntity> findTop200ByProjectIdOrderByAtDesc(Long projectId);

}
